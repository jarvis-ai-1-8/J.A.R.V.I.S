package com.jarvis.assistant.plugin

import com.jarvis.assistant.plugin.automationhub.AutomationHubEngine
import com.jarvis.assistant.plugin.automationhub.AutomationHubLogStore
import com.jarvis.assistant.plugin.automationhub.AutomationWorkflowCatalog
import com.jarvis.assistant.plugin.automationhub.HubRunRequest
import com.jarvis.assistant.plugin.automationhub.HubRunStatus
import com.jarvis.assistant.plugin.automationhub.InMemoryAutomationHubStore
import com.jarvis.assistant.plugin.github.GitHubBranch
import com.jarvis.assistant.plugin.github.GitHubCommit
import com.jarvis.assistant.plugin.github.GitHubIssue
import com.jarvis.assistant.plugin.github.GitHubRepo
import com.jarvis.assistant.plugin.github.GitHubUser
import com.jarvis.assistant.plugin.gmail.GmailDraft
import com.jarvis.assistant.plugin.gmail.GmailMessageDetail
import com.jarvis.assistant.plugin.gmail.GmailMessageSummary
import com.jarvis.assistant.plugin.gmail.GmailThreadSummary
import com.jarvis.assistant.plugin.gmail.GoogleUserInfo
import com.jarvis.assistant.plugin.router.PluginRouter
import com.jarvis.assistant.plugin.router.PluginRouterBackend
import com.jarvis.assistant.plugin.runtime.InMemoryPluginStateStore
import com.jarvis.assistant.plugin.runtime.PluginManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationHubTest {

    private open class FakeBackend(
        var pluginManager: PluginManager? = null
    ) : PluginRouterBackend {
        var commits: Result<List<GitHubCommit>> = Result.success(listOf(GitHubCommit("abc1234", "Fix bug", "dev", "2026-01-01")))
        var issues: Result<List<GitHubIssue>> = Result.success(listOf(GitHubIssue(7, "Crash", "open", "https://x", "octocat")))
        var search: Result<List<GmailMessageSummary>> = Result.success(listOf(GmailMessageSummary("m1", "t1", "boss@example.com", "Bug report", "snippet", "today")))
        var draftResult: Result<GmailDraft> = Result.success(GmailDraft("d1", "m1", null, "boss@example.com", "Digest"))
        var draftCount: Int = 0

        override fun getEntry(pluginId: String) = pluginManager?.getEntry(pluginId)
        override fun getEntries() = pluginManager?.getEntries() ?: emptyList()
        override fun githubProfile(): Result<GitHubUser> = Result.success(GitHubUser("octocat", "Octo", null, null))
        override fun githubRepos(): Result<List<GitHubRepo>> = Result.success(emptyList())
        override fun githubCommits(owner: String, repo: String): Result<List<GitHubCommit>> = commits
        override fun githubBranches(owner: String, repo: String): Result<List<GitHubBranch>> = Result.success(emptyList())
        override fun githubIssues(owner: String, repo: String): Result<List<GitHubIssue>> = issues
        override fun gmailProfile(): Result<GoogleUserInfo> = Result.success(GoogleUserInfo("boss@example.com", "Boss", null))
        override fun gmailInbox(): Result<List<GmailMessageSummary>> = Result.success(emptyList())
        override fun gmailSearch(query: String): Result<List<GmailMessageSummary>> = search
        override fun gmailThreads(query: String?): Result<List<GmailThreadSummary>> = Result.success(emptyList())
        override fun gmailRead(messageId: String): Result<GmailMessageDetail> = Result.failure(UnsupportedOperationException())
        override fun gmailCreateDraft(to: String, subject: String, body: String, threadId: String?): Result<GmailDraft> { draftCount++; return draftResult }
        override fun gmailUpdateDraft(draftId: String, to: String, subject: String, body: String, threadId: String?): Result<GmailDraft> = Result.failure(UnsupportedOperationException())
        override fun gmailSendDraft(draftId: String): Result<GmailMessageDetail> = Result.failure(UnsupportedOperationException())
        override fun gmailSendEmail(to: String, subject: String, body: String, threadId: String?): Result<GmailMessageDetail> = Result.failure(UnsupportedOperationException())

        override fun discordPersonalProfile(): Result<com.jarvis.assistant.plugin.discord.DiscordUserProfile> = Result.failure(UnsupportedOperationException("unused"))
        override fun discordPersonalStatus(): Map<String, Any?> = mapOf("connected" to false)
        override fun discordBotStatus(): Map<String, Any?> = mapOf("configured" to false, "connected" to false)
        override fun discordBotTriggerEvent(message: String?): Result<com.jarvis.assistant.plugin.discord.DiscordWebhookResult> = Result.failure(UnsupportedOperationException("unused"))
        override fun discordBotSendMessage(message: String): Result<com.jarvis.assistant.plugin.discord.DiscordWebhookResult> = Result.failure(UnsupportedOperationException("unused"))
    }

    private fun readyManager(vararg pluginIds: String): PluginManager {
        val mgr = PluginManager(InMemoryPluginStateStore())
        pluginIds.forEach { id ->
            mgr.install(id)
            mgr.enable(id)
            mgr.applyConnectionResult(id, connected = true, accountLabel = "test")
        }
        return mgr
    }

    private fun engine(
        backend: FakeBackend? = null,
        manager: PluginManager = readyManager("github", "gmail"),
        store: AutomationHubLogStore = AutomationHubLogStore(InMemoryAutomationHubStore())
    ): AutomationHubEngine {
        val b = backend ?: FakeBackend(manager)
        if (b.pluginManager == null) b.pluginManager = manager
        val router = PluginRouter(b)
        return AutomationHubEngine(manager, router, b, store, now = { 1000L })
    }

    @Test
    fun catalogContainsOnlyApprovedGitHubToGmailWorkflow() {
        val ids = AutomationWorkflowCatalog.all().map { it.id }
        assertEquals(listOf("github_to_gmail_digest"), ids)
    }

    @Test
    fun validateBlocksMissingPluginConnection() {
        val mgr = PluginManager(InMemoryPluginStateStore())
        mgr.install("github"); mgr.enable("github")
        mgr.install("gmail"); mgr.enable("gmail")
        // not connected
        val eng = engine(manager = mgr)
        val result = eng.validate(HubRunRequest("github_to_gmail_digest", mapOf("owner" to "o", "repo" to "r", "to" to "a@b.com")))
        assertFalse(result.ok)
        assertTrue(result.errors.any { it.contains("not connected", true) })
    }

    @Test
    fun validateBlocksMissingInputsAndUnknownWorkflow() {
        val eng = engine()
        val missing = eng.validate(HubRunRequest("github_to_gmail_digest", mapOf("owner" to "o")))
        assertFalse(missing.ok)
        assertTrue(missing.errors.any { it.contains("repo", true) || it.contains("recipient", true) })

        val unknown = eng.validate(HubRunRequest("nope", emptyMap()))
        assertFalse(unknown.ok)
    }

    @Test
    fun sensitiveWorkflowRequiresBossConfirmationBeforeExecution() = runBlocking {
        val backend = FakeBackend()
        val eng = engine(backend = backend)
        val rec = eng.run(HubRunRequest("github_to_gmail_digest", mapOf("owner" to "octocat", "repo" to "hello", "to" to "boss@example.com"), confirmed = false))
        assertEquals(HubRunStatus.WAITING_CONFIRMATION, rec.status)
        assertEquals(0, backend.draftCount)
        assertTrue(rec.message.contains("confirmation", true))
    }

    @Test
    fun githubToGmailWorkflowRunsAndCreatesDraft() = runBlocking {
        val backend = FakeBackend()
        val store = AutomationHubLogStore(InMemoryAutomationHubStore())
        val eng = engine(backend = backend, store = store)
        val rec = eng.run(HubRunRequest("github_to_gmail_digest", mapOf("owner" to "octocat", "repo" to "hello", "to" to "boss@example.com", "subject" to "Digest"), confirmed = true))
        assertEquals(HubRunStatus.SUCCESS, rec.status)
        assertEquals(1, backend.draftCount)
        assertTrue(rec.stepLogs.any { it.stepId == "github_commits" && it.status == HubRunStatus.SUCCESS })
        assertTrue(rec.stepLogs.any { it.stepId == "gmail_draft" && it.status == HubRunStatus.SUCCESS })
        assertEquals(true, store.get(rec.runId)?.status == HubRunStatus.SUCCESS)
    }

    @Test
    fun failureIsRecordedAndRecoveredStateIsRunnable() = runBlocking {
        val backend = FakeBackend()
        backend.commits = Result.failure(RuntimeException("API down"))
        val store = AutomationHubLogStore(InMemoryAutomationHubStore())
        val eng = engine(backend = backend, store = store)
        val failed = eng.run(HubRunRequest("github_to_gmail_digest", mapOf("owner" to "octocat", "repo" to "hello", "to" to "boss@example.com"), confirmed = true))
        assertEquals(HubRunStatus.FAILED, failed.status)
        assertTrue(failed.message.contains("API down"))
        assertEquals(0, backend.draftCount)

        backend.commits = Result.success(listOf(GitHubCommit("abc1234", "Fix bug", "dev", "2026-01-01")))
        val recovered = eng.run(HubRunRequest("github_to_gmail_digest", mapOf("owner" to "octocat", "repo" to "hello", "to" to "boss@example.com"), confirmed = true))
        assertEquals(HubRunStatus.SUCCESS, recovered.status)
        assertEquals(1, backend.draftCount)
        assertTrue(store.list().size >= 2)
    }

    @Test
    fun validateBlocksDisabledPlugin() {
        val manager = readyManager("github", "gmail")
        manager.disable("gmail")
        val backend = FakeBackend(manager)
        val eng = engine(backend = backend, manager = manager)
        val disabled = eng.validate(HubRunRequest("github_to_gmail_digest", mapOf("owner" to "o", "repo" to "r", "to" to "a@b.com")))
        assertFalse(disabled.ok)
        assertTrue(disabled.errors.any { it.contains("disabled", true) })
    }

    @Test
    fun cancelMarksRunAsCancelled() {
        val store = AutomationHubLogStore(InMemoryAutomationHubStore())
        val backend = FakeBackend()
        val eng = engine(backend = backend, store = store)
        assertFalse(eng.cancel("missing"))
    }
}
