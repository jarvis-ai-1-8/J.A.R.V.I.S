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
            PluginActions.GITHUB_CLI,
            PluginActions.GITHUB_GET_REPO,
            PluginActions.GITHUB_SEARCH_REPOS,
            PluginActions.GITHUB_CREATE_REPO,
            PluginActions.GITHUB_LIST_CONTENTS,
            PluginActions.GITHUB_GET_FILE,
            PluginActions.GITHUB_PUT_FILE,
            PluginActions.GITHUB_CREATE_ISSUE,
            PluginActions.GITHUB_COMMENT_ISSUE,
            PluginActions.GITHUB_UPDATE_ISSUE,
            PluginActions.GITHUB_LIST_PRS,
            PluginActions.GITHUB_GET_PR,
            PluginActions.GITHUB_CREATE_PR,
            PluginActions.GITHUB_COMMENT_PR,
            PluginActions.GITHUB_MERGE_PR,
            PluginActions.GITHUB_LIST_WORKFLOWS,
            PluginActions.GITHUB_LIST_WORKFLOW_RUNS,
            PluginActions.GITHUB_RERUN_WORKFLOW,
            PluginActions.GITHUB_CANCEL_WORKFLOW,
            PluginActions.GITHUB_LIST_RELEASES,
            PluginActions.GITHUB_CREATE_RELEASE,
            PluginActions.GITHUB_LIST_NOTIFICATIONS,
            PluginActions.GITHUB_LIST_STARRED,
            PluginActions.GITHUB_LIST_ORGS,
            PluginActions.GITHUB_LIST_DEPENDABOT_ALERTS,
            PluginActions.GITHUB_LIST_CODE_SCANNING_ALERTS,
            PluginActions.GITHUB_LIST_SECRET_SCANNING_ALERTS,
            PluginActions.GITHUB_RATE_LIMIT -> executeGitHub(intent, confirmed)

            PluginActions.GMAIL_PROFILE,
            PluginActions.GMAIL_LIST_INBOX,
            PluginActions.GMAIL_SEARCH,
            PluginActions.GMAIL_READ_MESSAGE,
            PluginActions.GMAIL_LIST_THREADS,
            PluginActions.GMAIL_CREATE_DRAFT,
            PluginActions.GMAIL_UPDATE_DRAFT,
            PluginActions.GMAIL_SEND_DRAFT,
            PluginActions.GMAIL_SEND_EMAIL -> executeGmail(intent, confirmed)

            PluginActions.DISCORD_STATUS,
            PluginActions.DISCORD_PERSONAL_PROFILE,
            PluginActions.DISCORD_BOT_STATUS,
            PluginActions.DISCORD_BOT_TRIGGER_EVENT,
            PluginActions.DISCORD_BOT_SEND_MESSAGE -> executeDiscord(intent, confirmed)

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

        fun owner(): String? = intent.args["owner"]
        fun repoName(): String? = intent.args["repo_name"] ?: intent.args["repo"]?.substringAfter('/')
        fun needRepo(): Pair<String, String>? {
            val o = owner() ?: return null
            val r = repoName() ?: return null
            return o to r
        }
        fun confirm(prompt: String): PluginExecutionResult? = if (confirmed) null else PluginExecutionResult(
            PluginExecutionStatus.NEEDS_CONFIRMATION, "github", intent.action, prompt,
            requiresConfirmation = true, confirmationPrompt = prompt
        )

        return when (intent.action) {
            PluginActions.GITHUB_PROFILE -> backend.githubProfile().fold(
                onSuccess = { user -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "GitHub profile: ${user.login}${user.name?.let { " ($it)" } ?: ""}", mapOf("login" to user.login, "name" to user.name, "url" to user.htmlUrl)) },
                onFailure = { e -> githubError(intent.action, e) }
            )
            PluginActions.GITHUB_LIST_REPOS -> backend.githubRepos().fold(
                onSuccess = { repos -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${repos.size} repositories.", mapOf("repos" to repos.take(30).map { mapOf("full_name" to it.fullName, "private" to it.privateRepo, "description" to it.description, "default_branch" to it.defaultBranch, "url" to it.htmlUrl) })) },
                onFailure = { e -> githubError(intent.action, e) }
            )
            PluginActions.GITHUB_LIST_COMMITS, PluginActions.GITHUB_REPO_SUMMARY -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                backend.githubCommits(o, r).fold(
                    onSuccess = { list -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Latest ${list.size} commits for $o/$r.", mapOf("owner" to o, "repo" to r, "commits" to list.take(20).map { mapOf("sha" to it.sha.take(7), "message" to it.message, "author" to it.authorName, "date" to it.date) })) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_LIST_BRANCHES -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                backend.githubBranches(o, r).fold(
                    onSuccess = { list -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${list.size} branches for $o/$r.", mapOf("branches" to list.take(50).map { mapOf("name" to it.name, "protected" to it.protected) })) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_LIST_ISSUES -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                backend.githubIssues(o, r).fold(
                    onSuccess = { list -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${list.size} open issues for $o/$r.", mapOf("issues" to list.take(30).map { mapOf("number" to it.number, "title" to it.title, "state" to it.state, "url" to it.htmlUrl) })) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_GET_REPO -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                backend.githubGetRepo(o, r).fold(
                    onSuccess = { d -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Repository $o/$r: ${d.description ?: "no description"}", mapOf("full_name" to d.fullName, "description" to d.description, "private" to d.privateRepo, "default_branch" to d.defaultBranch, "language" to d.language, "stars" to d.stargazersCount, "forks" to d.forksCount, "open_issues" to d.openIssuesCount, "url" to d.htmlUrl)) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_SEARCH_REPOS -> {
                val q = intent.args["query"] ?: intent.args["q"] ?: return missingArg(intent, "query")
                backend.githubSearchRepos(q).fold(
                    onSuccess = { repos -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${repos.size} repositories for query.", mapOf("query" to q, "repos" to repos.take(30).map { mapOf("full_name" to it.fullName, "private" to it.privateRepo, "description" to it.description, "url" to it.htmlUrl) })) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_CREATE_REPO -> {
                val name = intent.args["name"] ?: intent.args["repo_name"] ?: return missingArg(intent, "name")
                val privateRepo = intent.args["private"]?.toBooleanStrictOrNull() ?: true
                confirm("Create GitHub repository '$name' (private=$privateRepo)?")?.let { return it }
                backend.githubCreateRepo(name, intent.args["description"], privateRepo).fold(
                    onSuccess = { repo -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Repository created: ${repo.fullName}", mapOf("full_name" to repo.fullName, "url" to repo.htmlUrl, "private" to repo.privateRepo)) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_LIST_CONTENTS -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                val path = intent.args["path"] ?: ""
                backend.githubListContents(o, r, path, intent.args["ref"]).fold(
                    onSuccess = { items -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${items.size} items in $o/$r/${path}", mapOf("path" to path, "items" to items.take(100).map { mapOf("name" to it.name, "path" to it.path, "type" to it.type, "size" to it.size, "sha" to it.sha) })) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_GET_FILE -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                val path = intent.args["path"] ?: return missingArg(intent, "path")
                backend.githubGetFile(o, r, path, intent.args["ref"]).fold(
                    onSuccess = { item -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Fetched file $path from $o/$r.", mapOf("path" to item.path, "name" to item.name, "sha" to item.sha, "size" to item.size, "encoding" to item.encoding, "content_base64" to item.contentBase64, "url" to item.htmlUrl)) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_PUT_FILE -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                val path = intent.args["path"] ?: return missingArg(intent, "path")
                val message = intent.args["message"] ?: return missingArg(intent, "message")
                val content = intent.args["content_base64"] ?: return missingArg(intent, "content_base64")
                confirm("Commit file change to $o/$r:$path?")?.let { return it }
                backend.githubPutFile(o, r, path, message, content, intent.args["branch"], intent.args["sha"]).fold(
                    onSuccess = { res -> PluginExecutionResult(if (res.ok) PluginExecutionStatus.SUCCESS else PluginExecutionStatus.ERROR, "github", intent.action, res.message, res.data) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_CREATE_ISSUE -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                val title = intent.args["title"] ?: return missingArg(intent, "title")
                confirm("Create issue in $o/$r: \"$title\"?")?.let { return it }
                backend.githubCreateIssue(o, r, title, intent.args["body"]).fold(
                    onSuccess = { issue -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Issue #${issue.number} created.", mapOf("number" to issue.number, "title" to issue.title, "url" to issue.htmlUrl)) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_COMMENT_ISSUE, PluginActions.GITHUB_COMMENT_PR -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                val number = intent.args["number"]?.toIntOrNull() ?: intent.args["issue_number"]?.toIntOrNull() ?: return missingArg(intent, "number")
                val body = intent.args["body"] ?: intent.args["comment"] ?: return missingArg(intent, "body")
                confirm("Post comment to $o/$r #$number?")?.let { return it }
                val call = if (intent.action == PluginActions.GITHUB_COMMENT_PR) backend.githubCommentPullRequest(o, r, number, body) else backend.githubCommentIssue(o, r, number, body)
                call.fold(
                    onSuccess = { res -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, res.message, res.data) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_UPDATE_ISSUE -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                val number = intent.args["number"]?.toIntOrNull() ?: return missingArg(intent, "number")
                val state = intent.args["state"]
                if (state == "closed") confirm("Close issue $o/$r #$number?")?.let { return it }
                backend.githubUpdateIssue(o, r, number, intent.args["title"], intent.args["body"], state).fold(
                    onSuccess = { issue -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Issue #${issue.number} updated.", mapOf("number" to issue.number, "state" to issue.state, "url" to issue.htmlUrl)) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_LIST_PRS -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                val state = intent.args["state"] ?: "open"
                backend.githubListPullRequests(o, r, state).fold(
                    onSuccess = { list -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${list.size} $state pull requests for $o/$r.", mapOf("pull_requests" to list.take(30).map { mapOf("number" to it.number, "title" to it.title, "state" to it.state, "user" to it.userLogin, "head" to it.headRef, "base" to it.baseRef, "draft" to it.draft, "url" to it.htmlUrl) })) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_GET_PR -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                val number = intent.args["number"]?.toIntOrNull() ?: return missingArg(intent, "number")
                backend.githubGetPullRequest(o, r, number).fold(
                    onSuccess = { pr -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "PR #${pr.number}: ${pr.title}", mapOf("number" to pr.number, "title" to pr.title, "state" to pr.state, "head" to pr.headRef, "base" to pr.baseRef, "merged" to pr.merged, "draft" to pr.draft, "url" to pr.htmlUrl)) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_CREATE_PR -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                val title = intent.args["title"] ?: return missingArg(intent, "title")
                val head = intent.args["head"] ?: return missingArg(intent, "head")
                val base = intent.args["base"] ?: return missingArg(intent, "base")
                confirm("Create pull request in $o/$r ($head -> $base)?")?.let { return it }
                backend.githubCreatePullRequest(o, r, title, head, base, intent.args["body"], intent.args["draft"]?.toBooleanStrictOrNull() ?: false).fold(
                    onSuccess = { pr -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Pull request #${pr.number} created.", mapOf("number" to pr.number, "url" to pr.htmlUrl)) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_MERGE_PR -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                val number = intent.args["number"]?.toIntOrNull() ?: return missingArg(intent, "number")
                val method = intent.args["method"] ?: "merge"
                confirm("Merge pull request #$number in $o/$r using '$method'? This may affect the target branch.")?.let { return it }
                backend.githubMergePullRequest(o, r, number, method).fold(
                    onSuccess = { res -> PluginExecutionResult(if (res.ok) PluginExecutionStatus.SUCCESS else PluginExecutionStatus.ERROR, "github", intent.action, res.message, res.data) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_LIST_WORKFLOWS -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                backend.githubListWorkflows(o, r).fold(
                    onSuccess = { list -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${list.size} workflows for $o/$r.", mapOf("workflows" to list.take(50).map { mapOf("id" to it.id, "name" to it.name, "state" to it.state, "path" to it.path, "url" to it.htmlUrl) })) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_LIST_WORKFLOW_RUNS -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                backend.githubListWorkflowRuns(o, r).fold(
                    onSuccess = { list -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${list.size} workflow runs for $o/$r.", mapOf("runs" to list.take(30).map { mapOf("id" to it.id, "name" to it.name, "status" to it.status, "conclusion" to it.conclusion, "branch" to it.headBranch, "event" to it.event, "url" to it.htmlUrl) })) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_RERUN_WORKFLOW -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                val runId = intent.args["run_id"]?.toLongOrNull() ?: return missingArg(intent, "run_id")
                confirm("Rerun workflow run $runId in $o/$r?")?.let { return it }
                backend.githubRerunWorkflow(o, r, runId).fold(
                    onSuccess = { res -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, res.message, res.data) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_CANCEL_WORKFLOW -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                val runId = intent.args["run_id"]?.toLongOrNull() ?: return missingArg(intent, "run_id")
                confirm("Cancel workflow run $runId in $o/$r?")?.let { return it }
                backend.githubCancelWorkflow(o, r, runId).fold(
                    onSuccess = { res -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, res.message, res.data) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_LIST_RELEASES -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                backend.githubListReleases(o, r).fold(
                    onSuccess = { list -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${list.size} releases for $o/$r.", mapOf("releases" to list.take(30).map { mapOf("id" to it.id, "tag" to it.tagName, "name" to it.name, "draft" to it.draft, "prerelease" to it.prerelease, "url" to it.htmlUrl) })) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_CREATE_RELEASE -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                val tag = intent.args["tag_name"] ?: intent.args["tag"] ?: return missingArg(intent, "tag_name")
                confirm("Create release '$tag' in $o/$r?")?.let { return it }
                backend.githubCreateRelease(o, r, tag, intent.args["name"], intent.args["body"], intent.args["draft"]?.toBooleanStrictOrNull() ?: false, intent.args["prerelease"]?.toBooleanStrictOrNull() ?: false).fold(
                    onSuccess = { rel -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Release ${rel.tagName} created.", mapOf("id" to rel.id, "tag" to rel.tagName, "url" to rel.htmlUrl)) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_LIST_NOTIFICATIONS -> backend.githubListNotifications().fold(
                onSuccess = { list -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${list.size} notifications.", mapOf("notifications" to list.take(50).map { mapOf("id" to it.id, "title" to it.title, "repo" to it.repositoryFullName, "type" to it.type, "reason" to it.reason, "unread" to it.unread) })) },
                onFailure = { e -> githubError(intent.action, e) }
            )
            PluginActions.GITHUB_LIST_STARRED -> backend.githubListStarred().fold(
                onSuccess = { repos -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${repos.size} starred repositories.", mapOf("repos" to repos.take(50).map { mapOf("full_name" to it.fullName, "description" to it.description, "url" to it.htmlUrl) })) },
                onFailure = { e -> githubError(intent.action, e) }
            )
            PluginActions.GITHUB_LIST_ORGS -> backend.githubListOrgs().fold(
                onSuccess = { orgs -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${orgs.size} organizations.", mapOf("organizations" to orgs.take(50).map { mapOf("login" to it.login, "description" to it.description, "url" to it.htmlUrl) })) },
                onFailure = { e -> githubError(intent.action, e) }
            )
            PluginActions.GITHUB_LIST_DEPENDABOT_ALERTS -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                backend.githubListDependabotAlerts(o, r).fold(
                    onSuccess = { list -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${list.size} Dependabot alerts for $o/$r.", mapOf("alerts" to list.take(50).map { mapOf("number" to it.number, "state" to it.state, "severity" to it.severity, "summary" to it.summary, "package" to it.packageName, "ecosystem" to it.ecosystem, "url" to it.htmlUrl) })) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_LIST_CODE_SCANNING_ALERTS -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                backend.githubListCodeScanningAlerts(o, r).fold(
                    onSuccess = { list -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${list.size} code scanning alerts for $o/$r.", mapOf("alerts" to list.take(50).map { mapOf("number" to it.number, "state" to it.state, "severity" to it.severity, "summary" to it.summary, "url" to it.htmlUrl) })) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_LIST_SECRET_SCANNING_ALERTS -> {
                val (o, r) = needRepo() ?: return missingArg(intent, "owner/repo_name")
                backend.githubListSecretScanningAlerts(o, r).fold(
                    onSuccess = { list -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "Found ${list.size} secret scanning alerts for $o/$r.", mapOf("alerts" to list.take(50).map { mapOf("number" to it.number, "state" to it.state, "summary" to it.summary, "url" to it.htmlUrl) })) },
                    onFailure = { e -> githubError(intent.action, e) }
                )
            }
            PluginActions.GITHUB_RATE_LIMIT -> backend.githubRateLimit().fold(
                onSuccess = { data -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "github", intent.action, "GitHub API rate limit fetched.", data) },
                onFailure = { e -> githubError(intent.action, e) }
            )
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


    private fun msgMap(m: GmailMessageSummary): Map<String, Any?> =
        mapOf("id" to m.id, "thread_id" to m.threadId, "from" to m.from, "subject" to m.subject, "snippet" to m.snippet, "date" to m.date)

    private fun missingArg(intent: PluginIntent, name: String): PluginExecutionResult =
        PluginExecutionResult(PluginExecutionStatus.INVALID_REQUEST, intent.pluginId, intent.action, "Missing required argument: $name")

    private fun githubError(action: String, e: Throwable): PluginExecutionResult =
        PluginExecutionResult(PluginExecutionStatus.ERROR, "github", action, e.message ?: "GitHub request failed.")


    private fun executeDiscord(intent: PluginIntent, confirmed: Boolean): PluginExecutionResult {
        val entry = backend.getEntry("discord")
            ?: return PluginExecutionResult(PluginExecutionStatus.NOT_FOUND, "discord", intent.action, "Discord plugin not found.")
        if (!entry.state.isInstalled()) {
            return PluginExecutionResult(PluginExecutionStatus.NOT_INSTALLED, "discord", intent.action, "Discord is not installed.")
        }
        if (!entry.state.isEnabled()) {
            return PluginExecutionResult(PluginExecutionStatus.DISABLED, "discord", intent.action, "Discord is installed but disabled.")
        }

        val personal = backend.discordPersonalStatus()
        val bot = backend.discordBotStatus()
        val personalConnected = personal["connected"] == true
        val botConnected = bot["connected"] == true

        fun needsPersonal(): PluginExecutionResult? {
            if (personalConnected) return null
            return PluginExecutionResult(
                PluginExecutionStatus.DISCONNECTED, "discord", intent.action,
                "Discord personal account is not connected. Open Discord Plugin and sign in."
            )
        }
        fun needsBot(): PluginExecutionResult? {
            if (botConnected) return null
            val configured = bot["configured"] == true
            val msg = if (configured) {
                "BotGhost webhook is configured but not verified. Open Discord Plugin and run Test & Connect."
            } else {
                "BotGhost webhook is not configured. Open Discord Plugin to configure it."
            }
            return PluginExecutionResult(PluginExecutionStatus.DISCONNECTED, "discord", intent.action, msg)
        }

        return when (intent.action) {
            PluginActions.DISCORD_STATUS -> {
                val msg = buildString {
                    append("Discord personal: ")
                    append(if (personalConnected) "connected" else "not connected")
                    append(". BotGhost: ")
                    append(
                        when {
                            botConnected -> "connected"
                            bot["configured"] == true -> "configured (not verified)"
                            else -> "not configured"
                        }
                    )
                    append('.')
                }
                PluginExecutionResult(
                    PluginExecutionStatus.SUCCESS, "discord", intent.action, msg,
                    mapOf("personal" to personal, "botghost" to bot)
                )
            }
            PluginActions.DISCORD_PERSONAL_PROFILE -> {
                needsPersonal()?.let { return it }
                backend.discordPersonalProfile().fold(
                    onSuccess = { p ->
                        PluginExecutionResult(
                            PluginExecutionStatus.SUCCESS, "discord", intent.action,
                            "Discord account: ${p.displayName()} (${p.id})",
                            mapOf("id" to p.id, "username" to p.username, "global_name" to p.globalName)
                        )
                    },
                    onFailure = { e -> PluginExecutionResult(PluginExecutionStatus.ERROR, "discord", intent.action, e.message ?: "Could not read Discord profile.") }
                )
            }
            PluginActions.DISCORD_BOT_STATUS -> {
                val configured = bot["configured"] == true
                val msg = if (configured) "BotGhost: ${bot["last_status"]}" else "BotGhost webhook is not configured."
                PluginExecutionResult(PluginExecutionStatus.SUCCESS, "discord", intent.action, msg, bot)
            }
            PluginActions.DISCORD_BOT_TRIGGER_EVENT -> {
                needsBot()?.let { return it }
                if (!confirmed) {
                    val prompt = "Boss confirmation required: trigger the configured BotGhost Discord event. Reply with explicit confirmation before sending."
                    return PluginExecutionResult(
                        PluginExecutionStatus.NEEDS_CONFIRMATION, "discord", intent.action, prompt,
                        requiresConfirmation = true, confirmationPrompt = prompt,
                        data = mapOf("event" to "configured_botghost_webhook")
                    )
                }
                backend.discordBotTriggerEvent(intent.args["message"]).fold(
                    onSuccess = { r -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "discord", intent.action, r.message, mapOf("http_status" to r.statusCode)) },
                    onFailure = { e -> PluginExecutionResult(PluginExecutionStatus.ERROR, "discord", intent.action, e.message ?: "BotGhost event failed.") }
                )
            }
            PluginActions.DISCORD_BOT_SEND_MESSAGE -> {
                needsBot()?.let { return it }
                val message = intent.args["message"]?.trim().orEmpty()
                if (message.isBlank()) return missingArg(intent, "message")
                if (!confirmed) {
                    val preview = message.take(120)
                    val prompt = "Boss confirmation required: send this Discord message via the configured BotGhost webhook: \"$preview\". Reply with explicit confirmation before sending."
                    return PluginExecutionResult(
                        PluginExecutionStatus.NEEDS_CONFIRMATION, "discord", intent.action, prompt,
                        requiresConfirmation = true, confirmationPrompt = prompt,
                        data = mapOf("message_preview" to preview)
                    )
                }
                backend.discordBotSendMessage(message).fold(
                    onSuccess = { r -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "discord", intent.action, r.message, mapOf("http_status" to r.statusCode)) },
                    onFailure = { e -> PluginExecutionResult(PluginExecutionStatus.ERROR, "discord", intent.action, e.message ?: "BotGhost send failed.") }
                )
            }
            PluginActions.DISCORD_BOT_BACKEND_STATUS -> {
                val st = backend.discordBotBackendStatus()
                val paired = st["paired"] == true
                val msg = if (paired) "Discord bot backend: ${st["status"]}" else "Discord bot backend is not paired."
                PluginExecutionResult(PluginExecutionStatus.SUCCESS, "discord", intent.action, msg, st)
            }
            PluginActions.DISCORD_BOT_LIST_GUILDS -> {
                if (backend.discordBotBackendStatus()["paired"] != true) {
                    return PluginExecutionResult(PluginExecutionStatus.DISCONNECTED, "discord", intent.action, "Discord bot backend is not paired. Pair the backend in Discord Plugin settings.")
                }
                backend.discordBotListGuilds().fold(
                    onSuccess = { r -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "discord", intent.action, r.message, r.data) },
                    onFailure = { e -> PluginExecutionResult(PluginExecutionStatus.ERROR, "discord", intent.action, e.message ?: "Could not list guilds.") }
                )
            }
            PluginActions.DISCORD_BOT_LIST_CHANNELS -> {
                if (backend.discordBotBackendStatus()["paired"] != true) {
                    return PluginExecutionResult(PluginExecutionStatus.DISCONNECTED, "discord", intent.action, "Discord bot backend is not paired. Pair the backend in Discord Plugin settings.")
                }
                val guildId = intent.args["guild_id"]?.trim().orEmpty()
                if (guildId.isBlank()) return missingArg(intent, "guild_id")
                backend.discordBotListChannels(guildId).fold(
                    onSuccess = { r -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "discord", intent.action, r.message, r.data) },
                    onFailure = { e -> PluginExecutionResult(PluginExecutionStatus.ERROR, "discord", intent.action, e.message ?: "Could not list channels.") }
                )
            }
            PluginActions.DISCORD_BOT_SEND_CHANNEL_MESSAGE -> {
                if (backend.discordBotBackendStatus()["paired"] != true) {
                    return PluginExecutionResult(PluginExecutionStatus.DISCONNECTED, "discord", intent.action, "Discord bot backend is not paired. Pair the backend in Discord Plugin settings.")
                }
                val channelId = intent.args["channel_id"]?.trim().orEmpty()
                val message = intent.args["message"]?.trim().orEmpty()
                if (channelId.isBlank()) return missingArg(intent, "channel_id")
                if (message.isBlank()) return missingArg(intent, "message")
                if (!confirmed) {
                    val preview = message.take(120)
                    val prompt = "Boss confirmation required: send this Discord bot message to channel $channelId: \"$preview\". Reply with explicit confirmation before sending."
                    return PluginExecutionResult(PluginExecutionStatus.NEEDS_CONFIRMATION, "discord", intent.action, prompt, requiresConfirmation = true, confirmationPrompt = prompt, data = mapOf("channel_id" to channelId, "message_preview" to preview))
                }
                backend.discordBotSendChannelMessage(intent.args["guild_id"], channelId, message).fold(
                    onSuccess = { r -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "discord", intent.action, r.message, r.data) },
                    onFailure = { e -> PluginExecutionResult(PluginExecutionStatus.ERROR, "discord", intent.action, e.message ?: "Could not send message.") }
                )
            }
            PluginActions.DISCORD_BOT_READ_MESSAGES -> {
                if (backend.discordBotBackendStatus()["paired"] != true) {
                    return PluginExecutionResult(PluginExecutionStatus.DISCONNECTED, "discord", intent.action, "Discord bot backend is not paired. Pair the backend in Discord Plugin settings.")
                }
                val channelId = intent.args["channel_id"]?.trim().orEmpty()
                if (channelId.isBlank()) return missingArg(intent, "channel_id")
                val limit = intent.args["limit"]?.toIntOrNull()?.coerceIn(1, 20) ?: 10
                backend.discordBotReadMessages(intent.args["guild_id"], channelId, limit).fold(
                    onSuccess = { r -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "discord", intent.action, r.message, r.data) },
                    onFailure = { e -> PluginExecutionResult(PluginExecutionStatus.ERROR, "discord", intent.action, e.message ?: "Could not read messages.") }
                )
            }
            PluginActions.DISCORD_BOT_REPLY_MESSAGE -> {
                if (backend.discordBotBackendStatus()["paired"] != true) {
                    return PluginExecutionResult(PluginExecutionStatus.DISCONNECTED, "discord", intent.action, "Discord bot backend is not paired. Pair the backend in Discord Plugin settings.")
                }
                val channelId = intent.args["channel_id"]?.trim().orEmpty()
                val messageId = intent.args["message_id"]?.trim().orEmpty()
                val message = intent.args["message"]?.trim().orEmpty()
                if (channelId.isBlank()) return missingArg(intent, "channel_id")
                if (messageId.isBlank()) return missingArg(intent, "message_id")
                if (message.isBlank()) return missingArg(intent, "message")
                if (!confirmed) {
                    val prompt = "Boss confirmation required: reply to Discord message $messageId in channel $channelId. Reply with explicit confirmation before sending."
                    return PluginExecutionResult(PluginExecutionStatus.NEEDS_CONFIRMATION, "discord", intent.action, prompt, requiresConfirmation = true, confirmationPrompt = prompt)
                }
                backend.discordBotReplyMessage(intent.args["guild_id"], channelId, messageId, message).fold(
                    onSuccess = { r -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "discord", intent.action, r.message, r.data) },
                    onFailure = { e -> PluginExecutionResult(PluginExecutionStatus.ERROR, "discord", intent.action, e.message ?: "Could not reply.") }
                )
            }
            PluginActions.DISCORD_BOT_ADD_REACTION, PluginActions.DISCORD_BOT_REMOVE_REACTION -> {
                if (backend.discordBotBackendStatus()["paired"] != true) {
                    return PluginExecutionResult(PluginExecutionStatus.DISCONNECTED, "discord", intent.action, "Discord bot backend is not paired. Pair the backend in Discord Plugin settings.")
                }
                val channelId = intent.args["channel_id"]?.trim().orEmpty()
                val messageId = intent.args["message_id"]?.trim().orEmpty()
                val emoji = intent.args["emoji"]?.trim().orEmpty()
                if (channelId.isBlank()) return missingArg(intent, "channel_id")
                if (messageId.isBlank()) return missingArg(intent, "message_id")
                if (emoji.isBlank()) return missingArg(intent, "emoji")
                if (!confirmed) {
                    val prompt = "Boss confirmation required: ${if (intent.action == PluginActions.DISCORD_BOT_ADD_REACTION) "add" else "remove"} Discord reaction $emoji on message $messageId. Reply with explicit confirmation before proceeding."
                    return PluginExecutionResult(PluginExecutionStatus.NEEDS_CONFIRMATION, "discord", intent.action, prompt, requiresConfirmation = true, confirmationPrompt = prompt)
                }
                val call = if (intent.action == PluginActions.DISCORD_BOT_ADD_REACTION)
                    backend.discordBotAddReaction(intent.args["guild_id"], channelId, messageId, emoji)
                else backend.discordBotRemoveReaction(intent.args["guild_id"], channelId, messageId, emoji)
                call.fold(
                    onSuccess = { r -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "discord", intent.action, r.message, r.data) },
                    onFailure = { e -> PluginExecutionResult(PluginExecutionStatus.ERROR, "discord", intent.action, e.message ?: "Reaction action failed.") }
                )
            }
            PluginActions.DISCORD_BOT_VOICE_JOIN, PluginActions.DISCORD_BOT_VOICE_MOVE -> {
                if (backend.discordBotBackendStatus()["paired"] != true) {
                    return PluginExecutionResult(PluginExecutionStatus.DISCONNECTED, "discord", intent.action, "Discord bot backend is not paired. Pair the backend in Discord Plugin settings.")
                }
                val guildId = intent.args["guild_id"]?.trim().orEmpty()
                val channelId = intent.args["channel_id"]?.trim().orEmpty()
                if (guildId.isBlank()) return missingArg(intent, "guild_id")
                if (channelId.isBlank()) return missingArg(intent, "channel_id")
                if (!confirmed) {
                    val prompt = "Boss confirmation required: ${if (intent.action == PluginActions.DISCORD_BOT_VOICE_JOIN) "join" else "move to"} Discord voice channel $channelId. Reply with explicit confirmation before proceeding."
                    return PluginExecutionResult(PluginExecutionStatus.NEEDS_CONFIRMATION, "discord", intent.action, prompt, requiresConfirmation = true, confirmationPrompt = prompt)
                }
                val call = if (intent.action == PluginActions.DISCORD_BOT_VOICE_JOIN)
                    backend.discordBotVoiceJoin(guildId, channelId) else backend.discordBotVoiceMove(guildId, channelId)
                call.fold(
                    onSuccess = { r -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "discord", intent.action, r.message, r.data) },
                    onFailure = { e -> PluginExecutionResult(PluginExecutionStatus.ERROR, "discord", intent.action, e.message ?: "Voice action failed.") }
                )
            }
            PluginActions.DISCORD_BOT_VOICE_LEAVE -> {
                if (backend.discordBotBackendStatus()["paired"] != true) {
                    return PluginExecutionResult(PluginExecutionStatus.DISCONNECTED, "discord", intent.action, "Discord bot backend is not paired. Pair the backend in Discord Plugin settings.")
                }
                val guildId = intent.args["guild_id"]?.trim().orEmpty()
                if (guildId.isBlank()) return missingArg(intent, "guild_id")
                if (!confirmed) {
                    val prompt = "Boss confirmation required: leave Discord voice channel in guild $guildId. Reply with explicit confirmation before proceeding."
                    return PluginExecutionResult(PluginExecutionStatus.NEEDS_CONFIRMATION, "discord", intent.action, prompt, requiresConfirmation = true, confirmationPrompt = prompt)
                }
                backend.discordBotVoiceLeave(guildId).fold(
                    onSuccess = { r -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "discord", intent.action, r.message, r.data) },
                    onFailure = { e -> PluginExecutionResult(PluginExecutionStatus.ERROR, "discord", intent.action, e.message ?: "Voice leave failed.") }
                )
            }
            PluginActions.DISCORD_BOT_VOICE_STATUS -> {
                if (backend.discordBotBackendStatus()["paired"] != true) {
                    return PluginExecutionResult(PluginExecutionStatus.DISCONNECTED, "discord", intent.action, "Discord bot backend is not paired. Pair the backend in Discord Plugin settings.")
                }
                backend.discordBotVoiceStatus(intent.args["guild_id"]).fold(
                    onSuccess = { r -> PluginExecutionResult(PluginExecutionStatus.SUCCESS, "discord", intent.action, r.message, r.data) },
                    onFailure = { e -> PluginExecutionResult(PluginExecutionStatus.ERROR, "discord", intent.action, e.message ?: "Voice status failed.") }
                )
            }
            else -> PluginExecutionResult(PluginExecutionStatus.NOT_FOUND, "discord", intent.action, "Unsupported Discord action.")
        }
    }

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
