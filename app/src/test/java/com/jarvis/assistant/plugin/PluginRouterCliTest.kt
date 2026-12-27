package com.jarvis.assistant.plugin

import com.jarvis.assistant.plugin.github.GitHubBranch
import com.jarvis.assistant.plugin.github.GitHubCliAuthStatus
import com.jarvis.assistant.plugin.github.GitHubCliCommand
import com.jarvis.assistant.plugin.github.GitHubCliExecution
import com.jarvis.assistant.plugin.github.GitHubCliRuntimeInfo
import com.jarvis.assistant.plugin.github.GitHubCliTimeoutException
import com.jarvis.assistant.plugin.github.GitHubCliUnauthorizedException
import com.jarvis.assistant.plugin.github.GitHubCommit
import com.jarvis.assistant.plugin.github.GitHubIssue
import com.jarvis.assistant.plugin.github.GitHubRepo
import com.jarvis.assistant.plugin.github.GitHubUser
import com.jarvis.assistant.plugin.gmail.GmailDraft
import com.jarvis.assistant.plugin.gmail.GmailMessageDetail
import com.jarvis.assistant.plugin.gmail.GmailMessageSummary
import com.jarvis.assistant.plugin.gmail.GmailThreadSummary
import com.jarvis.assistant.plugin.gmail.GoogleUserInfo
import com.jarvis.assistant.plugin.model.PluginCapability
import com.jarvis.assistant.plugin.model.PluginConnectionState
import com.jarvis.assistant.plugin.model.PluginDefinition
import com.jarvis.assistant.plugin.model.PluginEnableState
import com.jarvis.assistant.plugin.model.PluginEntry
import com.jarvis.assistant.plugin.model.PluginInstallState
import com.jarvis.assistant.plugin.model.PluginState
import com.jarvis.assistant.plugin.router.PluginActions
import com.jarvis.assistant.plugin.router.PluginExecutionStatus
import com.jarvis.assistant.plugin.router.PluginIntent
import com.jarvis.assistant.plugin.router.PluginRouter
import com.jarvis.assistant.plugin.router.PluginRouterBackend
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginRouterCliTest {

    private class CliFakeBackend(        connected: Boolean = true,
        var cliResult: Result<GitHubCliExecution>? = null,
        var authStatusResult: Result<GitHubCliAuthStatus> = Result.success(
            GitHubCliAuthStatus(host = "github.com", login = "octocat", authenticated = true)
        )
    ) : PluginRouterBackend {
        private val backendEntries = listOf(
            PluginEntry(
                definition = PluginDefinition(
                    id = "github", name = "GitHub", description = "", provider = "test",
                    version = "1.0.0",
                    capabilities = listOf(PluginCapability("github.cli", "GitHub CLI", "desc")),
                    requiresConnection = true
                ),
                state = PluginState(
                    pluginId = "github",
                    installState = PluginInstallState.INSTALLED,
                    enableState = PluginEnableState.ENABLED,
                    connectionState = if (connected) PluginConnectionState.CONNECTED else PluginConnectionState.DISCONNECTED
                )
            )
        )
        val executed = mutableListOf<Pair<GitHubCliCommand, Boolean>>()
        var authStatusCalls = 0

        override fun getEntry(pluginId: String): PluginEntry? = backendEntries.find { it.definition.id == pluginId }
        override fun getEntries(): List<PluginEntry> = backendEntries
        override fun githubProfile(): Result<GitHubUser> = Result.success(GitHubUser("octocat", null, null, null))
        override fun githubRepos(): Result<List<GitHubRepo>> = Result.success(emptyList())
        override fun githubCommits(owner: String, repo: String): Result<List<GitHubCommit>> = Result.success(emptyList())
        override fun githubBranches(owner: String, repo: String): Result<List<GitHubBranch>> = Result.success(emptyList())
        override fun githubIssues(owner: String, repo: String): Result<List<GitHubIssue>> = Result.success(emptyList())
        override fun githubCliRuntimeInfo(): GitHubCliRuntimeInfo = GitHubCliRuntimeInfo(
            available = true, binaryPath = "/fake/libgh_cli.so", version = "2.105.0", abi = "arm64-v8a", error = null
        )
        override suspend fun githubCliAuthStatus(): Result<GitHubCliAuthStatus> {
            authStatusCalls += 1
            return authStatusResult
        }
        override suspend fun githubCliExecute(command: GitHubCliCommand, confirmed: Boolean): Result<GitHubCliExecution> {
            executed += command to confirmed
            return cliResult ?: Result.success(GitHubCliExecution(command, 0, "[]", ""))
        }
        override fun gmailProfile(): Result<GoogleUserInfo> = Result.success(GoogleUserInfo("a@b.com", "A", null))
        override fun gmailInbox(): Result<List<GmailMessageSummary>> = Result.success(emptyList())
        override fun gmailSearch(query: String): Result<List<GmailMessageSummary>> = Result.success(emptyList())
        override fun gmailThreads(query: String?): Result<List<GmailThreadSummary>> = Result.success(emptyList())
        override fun gmailRead(messageId: String): Result<GmailMessageDetail> = Result.failure(IllegalStateException("unused"))
        override fun gmailCreateDraft(to: String, subject: String, body: String, threadId: String?): Result<GmailDraft> = Result.failure(IllegalStateException("unused"))
        override fun gmailUpdateDraft(draftId: String, to: String, subject: String, body: String, threadId: String?): Result<GmailDraft> = Result.failure(IllegalStateException("unused"))
        override fun gmailSendDraft(draftId: String): Result<GmailMessageDetail> = Result.failure(IllegalStateException("unused"))
        override fun gmailSendEmail(to: String, subject: String, body: String, threadId: String?): Result<GmailMessageDetail> = Result.failure(IllegalStateException("unused"))

        override fun discordPersonalProfile(): Result<com.jarvis.assistant.plugin.discord.DiscordUserProfile> = Result.failure(UnsupportedOperationException("unused"))
        override fun discordPersonalStatus(): Map<String, Any?> = mapOf("connected" to false)
        override fun discordBotStatus(): Map<String, Any?> = mapOf("configured" to false, "connected" to false)
        override fun discordBotTriggerEvent(message: String?): Result<com.jarvis.assistant.plugin.discord.DiscordWebhookResult> = Result.failure(UnsupportedOperationException("unused"))
        override fun discordBotSendMessage(message: String): Result<com.jarvis.assistant.plugin.discord.DiscordWebhookResult> = Result.failure(UnsupportedOperationException("unused"))
    }

    @Test
    fun cliReadOperationExecutesStructuredCommandAndReturnsData() = runBlocking {
        val backend = CliFakeBackend()
        backend.cliResult = Result.success(
            GitHubCliExecution(
                command = com.jarvis.assistant.plugin.github.GitHubCliCommandParser.parse(
                    mapOf(
                        "group" to "issue", "operation" to "list",
                        "owner" to "octocat", "repo" to "hello"
                    )
                ).getOrThrow(),
                exitCode = 0,
                stdout = "[{\"number\":1}]",
                stderr = ""
            )
        )
        val router = PluginRouter(backend)
        val result = router.execute(
            PluginIntent(
                action = PluginActions.GITHUB_CLI,
                pluginId = "github",
                args = mapOf(
                    "group" to "issue", "operation" to "list",
                    "owner" to "octocat", "repo" to "hello"
                )
            )
        )
        assertEquals(PluginExecutionStatus.SUCCESS, result.status)
        assertEquals("issue", result.data["group"])
        assertEquals("list", result.data["operation"])
        assertEquals(0, result.data["exit_code"])
        assertEquals("[{\"number\":1}]", result.data["stdout"])
        assertEquals(1, backend.executed.size)
        assertFalse(backend.executed.single().second)
    }

    @Test
    fun cliMutationRequiresExplicitConfirmationBeforeBackendExecution() = runBlocking {
        val backend = CliFakeBackend()
        val router = PluginRouter(backend)
        val intent = PluginIntent(
            action = PluginActions.GITHUB_CLI,
            pluginId = "github",
            args = mapOf(
                "group" to "issue", "operation" to "create",
                "owner" to "octocat", "repo" to "hello", "title" to "Bug"
            )
        )
        val blocked = router.execute(intent, confirmed = false)
        assertEquals(PluginExecutionStatus.NEEDS_CONFIRMATION, blocked.status)
        assertTrue(blocked.requiresConfirmation)
        assertTrue(blocked.confirmationPrompt!!.contains("Boss confirmation required"))
        assertTrue(backend.executed.isEmpty())

        val allowed = router.execute(intent, confirmed = true)
        assertEquals(PluginExecutionStatus.SUCCESS, allowed.status)
        assertEquals(1, backend.executed.size)
        assertTrue(backend.executed.single().second)
    }

    @Test
    fun cliInvalidArgumentsAreRejectedBeforeBackendOrPluginAccess() = runBlocking {
        val backend = CliFakeBackend(connected = false)
        val router = PluginRouter(backend)
        val invalid = listOf(
            mapOf("group" to "api", "operation" to "get", "endpoint" to "https://evil.example/user"),
            mapOf("group" to "repo", "operation" to "view", "owner" to "--flag", "repo" to "hello"),
            mapOf("group" to "shell", "operation" to "exec")
        )
        for (args in invalid) {
            val result = router.execute(PluginIntent(PluginActions.GITHUB_CLI, "github", args))
            assertEquals("Expected invalid request for $args", PluginExecutionStatus.INVALID_REQUEST, result.status)
        }
        assertTrue(backend.executed.isEmpty())
    }

    @Test
    fun cliAuthLoginRoutesToBrowserDeviceFlowWithoutStartingCli() = runBlocking {
        val backend = CliFakeBackend(connected = false)
        val router = PluginRouter(backend)
        val result = router.execute(
            PluginIntent(
                action = PluginActions.GITHUB_CLI,
                pluginId = "github",
                args = mapOf("group" to "auth", "operation" to "login")
            )
        )
        assertEquals(PluginExecutionStatus.SUCCESS, result.status)
        assertEquals("browser_device_login", result.data["flow"])
        assertTrue(result.message.contains("browser device flow"))
        assertTrue(backend.executed.isEmpty())
    }

    @Test
    fun cliAuthStatusAndFailureMappingsUseRouterStatuses() = runBlocking {
        val backend = CliFakeBackend()
        val router = PluginRouter(backend)
        val statusIntent = PluginIntent(
            action = PluginActions.GITHUB_CLI,
            pluginId = "github",
            args = mapOf("group" to "auth", "operation" to "status")
        )
        val status = router.execute(statusIntent)
        assertEquals(PluginExecutionStatus.SUCCESS, status.status)
        assertEquals("octocat", status.data["login"])
        assertEquals(1, backend.authStatusCalls)
        assertTrue(backend.executed.isEmpty())

        val readArgs = mapOf("group" to "repo", "operation" to "list")
        backend.cliResult = Result.failure(GitHubCliUnauthorizedException())
        val unauthorized = router.execute(PluginIntent(PluginActions.GITHUB_CLI, "github", readArgs))
        assertEquals(PluginExecutionStatus.DISCONNECTED, unauthorized.status)

        backend.cliResult = Result.failure(GitHubCliTimeoutException(5000))
        val timeout = router.execute(PluginIntent(PluginActions.GITHUB_CLI, "github", readArgs))
        assertEquals(PluginExecutionStatus.TIMEOUT, timeout.status)
    }

    @Test
    fun cliBlockedWhenPluginDisconnected() = runBlocking {
        val backend = CliFakeBackend(connected = false)
        val router = PluginRouter(backend)
        val result = router.execute(
            PluginIntent(
                action = PluginActions.GITHUB_CLI,
                pluginId = "github",
                args = mapOf("group" to "repo", "operation" to "list")
            )
        )
        assertEquals(PluginExecutionStatus.DISCONNECTED, result.status)
        assertTrue(backend.executed.isEmpty())
    }
}
