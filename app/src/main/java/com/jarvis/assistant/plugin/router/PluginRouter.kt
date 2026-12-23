package com.jarvis.assistant.plugin.router

import android.content.Context
import com.jarvis.assistant.plugin.github.GitHubCliCommand
import com.jarvis.assistant.plugin.github.GitHubCliCommandParser
import com.jarvis.assistant.plugin.github.GitHubCliConfirmationRequiredException
import com.jarvis.assistant.plugin.github.GitHubCliGroup
import com.jarvis.assistant.plugin.github.GitHubCliNotConnectedException
import com.jarvis.assistant.plugin.github.GitHubCliTimeoutException
import com.jarvis.assistant.plugin.github.GitHubCliUnauthorizedException
import com.jarvis.assistant.plugin.gmail.GmailMessageSummary
import com.jarvis.assistant.plugin.model.PluginConnectionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList

class PluginRouter(
    private val backend: PluginRouterBackend,
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    constructor(context: Context) : this(DefaultPluginRouterBackend(context))

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 30_000L
        private const val MAX_HISTORY = 100
        private const val MAX_CLI_OUTPUT_CHARS = 16_000
        private const val MAX_CLI_ERROR_CHARS = 2_000
        private val history = CopyOnWriteArrayList<PluginExecutionRecord>()

        fun getHistory(): List<PluginExecutionRecord> = history.toList()

        fun clearHistory() {
            history.clear()
        }
    }

    private val parser = PluginIntentParser()

    fun parseIntent(text: String): PluginIntent? = parser.parse(text)

    suspend fun routeText(text: String, confirmed: Boolean = false): PluginExecutionResult {
        val intent = parser.parse(text) ?: return PluginExecutionResult(
            status = PluginExecutionStatus.NOT_FOUND,
            pluginId = null,
            action = "unknown",
            message = "No plugin intent matched."
        )
        return execute(intent, confirmed)
    }

    suspend fun execute(intent: PluginIntent, confirmed: Boolean = false, timeoutMs: Long = DEFAULT_TIMEOUT_MS): PluginExecutionResult {
        val result = try {
            withTimeout(timeoutMs) {
                withContext(Dispatchers.IO) {
                    executeInternal(intent, confirmed)
                }
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            PluginExecutionResult(PluginExecutionStatus.TIMEOUT, intent.pluginId, intent.action, "Plugin action timed out.")
        } catch (e: java.util.concurrent.TimeoutException) {
            PluginExecutionResult(PluginExecutionStatus.TIMEOUT, intent.pluginId, intent.action, "Plugin action timed out.")
        } catch (e: kotlinx.coroutines.CancellationException) {
            PluginExecutionResult(PluginExecutionStatus.CANCELLED, intent.pluginId, intent.action, "Plugin action cancelled.")
        } catch (e: Exception) {
            PluginExecutionResult(PluginExecutionStatus.ERROR, intent.pluginId, intent.action, e.message ?: "Plugin action failed.")
        }
        record(intent, result)
        return result
    }

    private suspend fun executeInternal(intent: PluginIntent, confirmed: Boolean): PluginExecutionResult {
        return when (intent.action) {
            PluginActions.PLUGIN_LIST -> listPlugins()
            PluginActions.PLUGIN_STATUS -> pluginStatus(intent.args["plugin_id"])

            PluginActions.GITHUB_PROFILE,
            PluginActions.GITHUB_LIST_REPOS,
            PluginActions.GITHUB_LIST_COMMITS,
            PluginActions.GITHUB_LIST_BRANCHES,
            PluginActions.GITHUB_LIST_ISSUES,
            PluginActions.GITHUB_REPO_SUMMARY,
            PluginActions.GITHUB_CLI -> executeGitHub(intent, confirmed)

            PluginActions.GMAIL_PROFILE,
            PluginActions.GMAIL_LIST_INBOX,
            PluginActions.GMAIL_SEARCH,
            PluginActions.GMAIL_READ_MESSAGE,
            PluginActions.GMAIL_LIST_THREADS,
            PluginActions.GMAIL_CREATE_DRAFT,
            PluginActions.GMAIL_UPDATE_DRAFT,
            PluginActions.GMAIL_SEND_DRAFT,
            PluginActions.GMAIL_SEND_EMAIL -> executeGmail(intent, confirmed)

            "plugin.multi.github_gmail_compare" -> executeMultiCompare(intent)

            else -> PluginExecutionResult(PluginExecutionStatus.NOT_FOUND, intent.pluginId, intent.action, "Unsupported plugin action: ${intent.action}")
        }
    }

    private fun listPlugins(): PluginExecutionResult {
        val entries = backend.getEntries().map {
            mapOf(
                "id" to it.definition.id,
                "name" to it.definition.name,
                "installed" to it.state.isInstalled(),
                "enabled" to it.state.isEnabled(),
                "connection" to it.state.connectionState.name
            )
        }
        return PluginExecutionResult(PluginExecutionStatus.SUCCESS, null, PluginActions.PLUGIN_LIST, "Found ${entries.size} plugins.", mapOf("plugins" to entries))
    }

    private fun pluginStatus(pluginId: String?): PluginExecutionResult {
        val id = pluginId ?: return PluginExecutionResult(PluginExecutionStatus.INVALID_REQUEST, null, PluginActions.PLUGIN_STATUS, "plugin_id is required.")
        val entry = backend.getEntry(id) ?: return PluginExecutionResult(PluginExecutionStatus.NOT_FOUND, id, PluginActions.PLUGIN_STATUS, "Plugin not found: $id")
        return PluginExecutionResult(
            PluginExecutionStatus.SUCCESS, id, PluginActions.PLUGIN_STATUS,
            "${entry.definition.name}: ${entry.state.statusLabel()}",
            mapOf("installed" to entry.state.isInstalled(), "enabled" to entry.state.isEnabled(), "connection" to entry.state.connectionState.name)
        )
    }

    private fun ensureReady(pluginId: String): PluginExecutionResult? {
        val entry = backend.getEntry(pluginId)
            ?: return PluginExecutionResult(PluginExecutionStatus.NOT_FOUND, pluginId, "", "Plugin not found: $pluginId")
        if (!entry.state.isInstalled()) {
            return PluginExecutionResult(PluginExecutionStatus.NOT_INSTALLED, pluginId, "", "${entry.definition.name} is not installed.")
        }
        if (!entry.state.isEnabled()) {
            return PluginExecutionResult(PluginExecutionStatus.DISABLED, pluginId, "", "${entry.definition.name} is installed but disabled.")
        }
        if (entry.definition.requiresConnection && entry.state.connectionState != PluginConnectionState.CONNECTED) {
            return PluginExecutionResult(PluginExecutionStatus.DISCONNECTED, pluginId, "", "${entry.definition.name} is not connected. Connect it in Plugin Center first.")
        }
        return null
    }

    private suspend fun executeGitHub(intent: PluginIntent, confirmed: Boolean): PluginExecutionResult {
        if (intent.action == PluginActions.GITHUB_CLI) {
            return executeGitHubCli(intent, confirmed)
        }
        ensureReady("github")?.let { return it.copy(action = intent.action) }

        return when (intent.action) {
            PluginActions.GITHUB_PROFILE -> backend.githubProfile().fold(
                onSuccess = { user -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "GitHub profile: ${user.login}${user.name?.let { " ($it)" } ?: ""}", mapOf("login" to user.login, "name" to user.name, "url" to user.htmlUrl)) },
                onFailure = { e -> githubError(intent.action, e) }
            )
            PluginActions.GITHUB_LIST_REPOS -> backend.githubRepos().fold(
                onSuccess = { repos -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${repos.size} repositories.", mapOf("repos" to repos.take(20).map { mapOf("full_name" to it.fullName, "private" to it.privateRepo, "description" to it.description, "default_branch" to it.defaultBranch, "url" to it.htmlUrl) })) },
                onFailure = { e -> githubError(intent.action, e) }
            )
            PluginActions.GITHUB_LIST_COMMITS, PluginActions.GITHUB_REPO_SUMMARY -> {
                val owner = intent.args["owner"] ?: return missingArg(intent, "owner")
                val repo = intent.args["repo_name"] ?: intent.args["repo"]?.substringAfter('/') ?: return missingArg(intent, "repo_name")
                backend.githubCommits(owner, repo).fold(
                    onSuccess = { list -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Latest ${list.size} commits for $owner/$repo.", mapOf("owner" to owner, "repo" to repo, "commits" to list.take(10).map { mapOf("sha" to it.sha.take(7), "message" to it.message, "author" to it.authorName, "date" to it.date) })) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_LIST_BRANCHES -> {
                val owner = intent.args["owner"] ?: return missingArg(intent, "owner")
                val repo = intent.args["repo_name"] ?: return missingArg(intent, "repo_name")
                backend.githubBranches(owner, repo).fold(
                    onSuccess = { list -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${list.size} branches for $owner/$repo.", mapOf("branches" to list.take(30).map { mapOf("name" to it.name, "protected" to it.protected) })) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_LIST_ISSUES -> {
                val owner = intent.args["owner"] ?: return missingArg(intent, "owner")
                val repo = intent.args["repo_name"] ?: return missingArg(intent, "repo_name")
                backend.githubIssues(owner, repo).fold(
                    onSuccess = { list -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${list.size} open issues for $owner/$repo.", mapOf("issues" to list.take(20).map { mapOf("number" to it.number, "title" to it.title, "state" to it.state, "url" to it.htmlUrl) })) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            else -> PluginExecutionResult(PluginExecutionStatus.NOT_FOUND, "github", intent.action, "Unsupported GitHub action.")
        }
    }

    private suspend fun executeGitHubCli(intent: PluginIntent, confirmed: Boolean): PluginExecutionResult {
        val command = GitHubCliCommandParser.parse(intent.args).getOrElse { e ->
            return PluginExecutionResult(
                PluginExecutionStatus.INVALID_REQUEST,
                "github",
                intent.action,
                e.message ?: "Invalid GitHub CLI request."
            )
        }

        if (command.group == GitHubCliGroup.AUTH && command.operation == "login") {
            return PluginExecutionResult(
                PluginExecutionStatus.SUCCESS,
                "github",
                intent.action,
                "GitHub sign-in uses the in-app browser device flow, not a CLI credential file. Open GitHub Plugin and tap Continue with GitHub; the CLI shares that encrypted session.",
                mapOf("flow" to "browser_device_login")
            )
        }

        ensureReady("github")?.let { return it.copy(action = intent.action) }

        if (command.group == GitHubCliGroup.AUTH && command.operation == "status") {
            return backend.githubCliAuthStatus().fold(
                onSuccess = { status ->
                    PluginExecutionResult(
                        PluginExecutionStatus.SUCCESS,
                        "github",
                        intent.action,
                        "GitHub CLI authenticated as @${status.login} on ${status.host}.",
                        mapOf(
                            "group" to "auth",
                            "operation" to "status",
                            "host" to status.host,
                            "login" to status.login,
                            "authenticated" to status.authenticated
                        )
                    )
                },
                onFailure = { e -> cliError(intent.action, e) }
            )
        }

        if (command.requiresConfirmation && !confirmed) {
            val prompt = command.confirmationPrompt()
            return PluginExecutionResult(
                PluginExecutionStatus.NEEDS_CONFIRMATION,
                "github",
                intent.action,
                prompt,
                data = mapOf(
                    "group" to command.group.name.lowercase(),
                    "operation" to command.operation
                ),
                requiresConfirmation = true,
                confirmationPrompt = prompt
            )
        }

        return backend.githubCliExecute(command, confirmed).fold(
            onSuccess = { exec -> cliExecutionResult(intent.action, command, exec) },
            onFailure = { e -> cliError(intent.action, e) }
        )
    }

    private fun cliExecutionResult(
        action: String,
        command: GitHubCliCommand,
        exec: com.jarvis.assistant.plugin.github.GitHubCliExecution
    ): PluginExecutionResult {
        val groupName = command.group.name.lowercase()
        val summary = "GitHub CLI $groupName ${command.operation}"
        val truncated = exec.truncated || exec.stdout.length > MAX_CLI_OUTPUT_CHARS
        val data = mapOf(
            "group" to groupName,
            "operation" to command.operation,
            "exit_code" to exec.exitCode,
            "stdout" to exec.stdout.take(MAX_CLI_OUTPUT_CHARS),
            "stderr" to exec.stderr.take(MAX_CLI_ERROR_CHARS),
            "truncated" to truncated
        )
        return if (exec.exitCode == 0) {
            PluginExecutionResult(
                PluginExecutionStatus.SUCCESS,
                "github",
                action,
                "$summary completed.",
                data
            )
        } else {
            val detail = exec.stderr.ifBlank { exec.stdout }
                .lineSequence()
                .firstOrNull { it.isNotBlank() }
                ?.take(MAX_CLI_ERROR_CHARS)
            val message = if (detail.isNullOrBlank()) {
                "$summary failed (exit ${exec.exitCode})."
            } else {
                "$summary failed (exit ${exec.exitCode}). $detail"
            }
            PluginExecutionResult(
                PluginExecutionStatus.ERROR,
                "github",
                action,
                message,
                data
            )
        }
    }

    private fun cliError(action: String, e: Throwable): PluginExecutionResult = when (e) {
        is GitHubCliNotConnectedException, is GitHubCliUnauthorizedException ->
            PluginExecutionResult(PluginExecutionStatus.DISCONNECTED, "github", action, e.message ?: "GitHub is not connected.")
        is GitHubCliTimeoutException ->
            PluginExecutionResult(PluginExecutionStatus.TIMEOUT, "github", action, e.message ?: "GitHub CLI command timed out.")
        is GitHubCliConfirmationRequiredException -> {
            val prompt = e.command.confirmationPrompt()
            PluginExecutionResult(
                PluginExecutionStatus.NEEDS_CONFIRMATION,
                "github",
                action,
                prompt,
                requiresConfirmation = true,
                confirmationPrompt = prompt
            )
        }
        else -> PluginExecutionResult(PluginExecutionStatus.ERROR, "github", action, e.message ?: "GitHub CLI command failed.")
    }

    private fun executeGmail(intent: PluginIntent, confirmed: Boolean): PluginExecutionResult {
        ensureReady("gmail")?.let { return it.copy(action = intent.action) }

        val isSensitiveSend = intent.action == PluginActions.GMAIL_SEND_EMAIL || intent.action == PluginActions.GMAIL_SEND_DRAFT
        if (isSensitiveSend && !confirmed) {
            val to = intent.args["to"].orEmpty()
            val subject = intent.args["subject"].orEmpty()
            val prompt = "Boss confirmation required: send email" +
                (if (to.isNotBlank()) " to $to" else "") +
                (if (subject.isNotBlank()) " with subject \"$subject\"" else "") +
                ". Reply with explicit confirmation before sending."
            return PluginExecutionResult(
                status = PluginExecutionStatus.NEEDS_CONFIRMATION,
                pluginId = "gmail",
                action = intent.action,
                message = prompt,
                requiresConfirmation = true,
                confirmationPrompt = prompt,
                data = mapOf("to" to to, "subject" to subject)
            )
        }

        return when (intent.action) {
            PluginActions.GMAIL_PROFILE -> backend.gmailProfile().fold(
                onSuccess = { user -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "gmail", intent.action, "Gmail profile: ${user.email}${user.name?.let { " ($it)" } ?: ""}", mapOf("email" to user.email, "name" to user.name)) },
                onFailure = { e -> gmailError(intent.action, e) }
            )
            PluginActions.GMAIL_LIST_INBOX -> backend.gmailInbox().fold(
                onSuccess = { msgs -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "gmail", intent.action, "Found ${msgs.size} inbox messages.", mapOf("messages" to msgs.take(10).map { msgMap(it) })) },
                onFailure = { e -> gmailError(intent.action, e) }
            )
            PluginActions.GMAIL_SEARCH -> {
                val query = intent.args["query"]?.takeIf { it.isNotBlank() } ?: "is:unread"
                backend.gmailSearch(query).fold(
                    onSuccess = { msgs -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "gmail", intent.action, "Found ${msgs.size} messages for query \"$query\".", mapOf("query" to query, "messages" to msgs.take(10).map { msgMap(it) })) },
                    onFailure = { e -> gmailError(intent.action, e) }
                )
            }
            PluginActions.GMAIL_LIST_THREADS -> {
                val query = intent.args["query"]
                backend.gmailThreads(query).fold(
                    onSuccess = { threads -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "gmail", intent.action, "Found ${threads.size} threads.", mapOf("threads" to threads.take(10).map { mapOf("id" to it.id, "snippet" to it.snippet) })) },
                    onFailure = { e -> gmailError(intent.action, e) }
                )
            }
            PluginActions.GMAIL_READ_MESSAGE -> {
                val id = intent.args["message_id"] ?: return missingArg(intent, "message_id")
                backend.gmailRead(id).fold(
                    onSuccess = { msg -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "gmail", intent.action, "Message: ${msg.subject}", mapOf("id" to msg.id, "thread_id" to msg.threadId, "from" to msg.from, "to" to msg.to, "subject" to msg.subject, "date" to msg.date, "body" to msg.bodyText.take(2000), "snippet" to msg.snippet)) },
                    onFailure = { e -> gmailError(intent.action, e) }
                )
            }
            PluginActions.GMAIL_CREATE_DRAFT -> {
                val to = intent.args["to"] ?: return missingArg(intent, "to")
                val subject = intent.args["subject"] ?: ""
                val body = intent.args["body"] ?: ""
                backend.gmailCreateDraft(to, subject, body, intent.args["thread_id"]).fold(
                    onSuccess = { draft -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "gmail", intent.action, "Draft created (id: ${draft.id}).", mapOf("draft_id" to draft.id, "message_id" to draft.messageId, "to" to draft.to, "subject" to draft.subject)) },
                    onFailure = { e -> gmailError(intent.action, e) }
                )
            }
            PluginActions.GMAIL_UPDATE_DRAFT -> {
                val draftId = intent.args["draft_id"] ?: return missingArg(intent, "draft_id")
                val to = intent.args["to"] ?: return missingArg(intent, "to")
                val subject = intent.args["subject"] ?: ""
                val body = intent.args["body"] ?: ""
                backend.gmailUpdateDraft(draftId, to, subject, body, intent.args["thread_id"]).fold(
                    onSuccess = { draft -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "gmail", intent.action, "Draft updated (id: ${draft.id}).", mapOf("draft_id" to draft.id, "to" to draft.to, "subject" to draft.subject)) },
                    onFailure = { e -> gmailError(intent.action, e) }
                )
            }
            PluginActions.GMAIL_SEND_DRAFT -> {
                val draftId = intent.args["draft_id"] ?: return missingArg(intent, "draft_id")
                backend.gmailSendDraft(draftId).fold(
                    onSuccess = { sent -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "gmail", intent.action, "Draft sent (message id: ${sent.id}).", mapOf("message_id" to sent.id, "thread_id" to sent.threadId)) },
                    onFailure = { e -> gmailError(intent.action, e) }
                )
            }
            PluginActions.GMAIL_SEND_EMAIL -> {
                val to = intent.args["to"] ?: return missingArg(intent, "to")
                val subject = intent.args["subject"] ?: ""
                val body = intent.args["body"] ?: ""
                backend.gmailSendEmail(to, subject, body, intent.args["thread_id"]).fold(
                    onSuccess = { sent -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "gmail", intent.action, "Email sent to $to (message id: ${sent.id}).", mapOf("message_id" to sent.id, "thread_id" to sent.threadId, "to" to to)) },
                    onFailure = { e -> gmailError(intent.action, e) }
                )
            }
            else -> PluginExecutionResult(PluginExecutionStatus.NOT_FOUND, "gmail", intent.action, "Unsupported Gmail action.")
        }
    }

    private fun executeMultiCompare(intent: PluginIntent): PluginExecutionResult {
        val githubReady = ensureReady("github")
        val gmailReady = ensureReady("gmail")
        val results = mutableMapOf<String, Any?>()
        val notes = mutableListOf<String>()

        if (githubReady != null) {
            notes.add("GitHub: ${githubReady.message}")
        } else {
            val owner = intent.args["owner"]
            val repo = intent.args["repo_name"]
            if (owner != null && repo != null) {
                val commits = backend.githubCommits(owner, repo)
                commits.onSuccess { list ->
                    results["github_commits"] = list.take(10).map { mapOf("sha" to it.sha.take(7), "message" to it.message, "author" to it.authorName) }
                    notes.add("Loaded ${list.size} GitHub commits from $owner/$repo.")
                }.onFailure { e -> notes.add("GitHub error: ${e.message}") }
            } else {
                val repos = backend.githubRepos()
                repos.onSuccess { list ->
                    results["github_repos"] = list.take(5).map { mapOf("full_name" to it.fullName, "description" to it.description) }
                    notes.add("Loaded ${list.size} GitHub repos (specify owner/repo for commits).")
                }.onFailure { e -> notes.add("GitHub error: ${e.message}") }
            }
        }

        if (gmailReady != null) {
            notes.add("Gmail: ${gmailReady.message}")
        } else {
            val q = intent.args["query"] ?: "in:inbox newer_than:7d"
            val msgs = backend.gmailSearch(q)
            msgs.onSuccess { list ->
                results["gmail_messages"] = list.take(10).map { msgMap(it) }
                notes.add("Loaded ${list.size} Gmail messages for query \"$q\".")
            }.onFailure { e -> notes.add("Gmail error: ${e.message}") }
        }

        val status = when {
            results.isEmpty() -> PluginExecutionStatus.ERROR
            else -> PluginExecutionStatus.SUCCESS
        }
        return PluginExecutionResult(status, null, intent.action, notes.joinToString(" "), results)
    }

    private fun msgMap(m: GmailMessageSummary): Map<String, Any?> =
        mapOf("id" to m.id, "thread_id" to m.threadId, "from" to m.from, "subject" to m.subject, "snippet" to m.snippet, "date" to m.date)

    private fun missingArg(intent: PluginIntent, name: String): PluginExecutionResult =
        PluginExecutionResult(PluginExecutionStatus.INVALID_REQUEST, intent.pluginId, intent.action, "Missing required argument: $name")

    private fun githubError(action: String, e: Throwable): PluginExecutionResult =
        PluginExecutionResult(PluginExecutionStatus.ERROR, "github", action, e.message ?: "GitHub request failed.")


    private fun gmailError(action: String, e: Throwable): PluginExecutionResult =
        PluginExecutionResult(PluginExecutionStatus.ERROR, "gmail", action, e.message ?: "Gmail request failed.")

    private fun record(intent: PluginIntent, result: PluginExecutionResult) {
        val rec = PluginExecutionRecord(
            timestampMs = now(),
            pluginId = result.pluginId ?: intent.pluginId,
            action = intent.action,
            status = result.status,
            summary = result.message.take(300)
        )
        history.add(rec)
        while (history.size > MAX_HISTORY) {
            history.removeAt(0)
        }
    }
}
