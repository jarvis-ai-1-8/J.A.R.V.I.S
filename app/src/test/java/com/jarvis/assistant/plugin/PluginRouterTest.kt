package com.jarvis.assistant.plugin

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
import com.jarvis.assistant.plugin.model.PluginCapability
import com.jarvis.assistant.plugin.model.PluginConnectionState
import com.jarvis.assistant.plugin.model.PluginDefinition
import com.jarvis.assistant.plugin.model.PluginEnableState
import com.jarvis.assistant.plugin.model.PluginEntry
import com.jarvis.assistant.plugin.model.PluginInstallState
import com.jarvis.assistant.plugin.model.PluginState
import com.jarvis.assistant.plugin.router.PluginActions
import com.jarvis.assistant.plugin.router.PluginIntent
import com.jarvis.assistant.plugin.router.PluginIntentParser
import com.jarvis.assistant.plugin.router.PluginRouter
import com.jarvis.assistant.plugin.router.PluginRouterBackend
import com.jarvis.assistant.plugin.router.PluginExecutionStatus
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginRouterTest {

    private fun def(id: String, name: String, requiresConnection: Boolean = true) = PluginDefinition(
        id = id, name = name, description = "", provider = "test", version = "1.0.0",
        capabilities = listOf(PluginCapability("${id}.cap", "cap", "desc")),
        requiresConnection = requiresConnection
    )

    private fun entry(id: String, name: String, installed: Boolean, enabled: Boolean, connected: Boolean): PluginEntry {
        return PluginEntry(
            definition = def(id, name),
            state = PluginState(
                pluginId = id,
                installState = if (installed) PluginInstallState.INSTALLED else PluginInstallState.AVAILABLE,
                enableState = if (enabled) PluginEnableState.ENABLED else PluginEnableState.DISABLED,
                connectionState = when {
                    !installed -> PluginConnectionState.DISCONNECTED
                    connected -> PluginConnectionState.CONNECTED
                    else -> PluginConnectionState.DISCONNECTED
                }
            )
        )
    }

    private open class FakeBackend(
        var pluginEntries: List<PluginEntry> = emptyList(),
        var repos: Result<List<GitHubRepo>> = Result.success(emptyList()),
        var commits: Result<List<GitHubCommit>> = Result.success(emptyList()),
        var inbox: Result<List<GmailMessageSummary>> = Result.success(emptyList()),
        var search: Result<List<GmailMessageSummary>> = Result.success(emptyList()),
        var sendResult: Result<GmailMessageDetail> = Result.success(GmailMessageDetail("m1", "t1", "a", "b", "s", "snip", "body", "date")),
        var sentCount: Int = 0
    ) : PluginRouterBackend {
        override fun getEntry(pluginId: String): PluginEntry? = pluginEntries.find { it.definition.id == pluginId }
        override fun getEntries(): List<PluginEntry> = pluginEntries
        override fun githubProfile(): Result<GitHubUser> = Result.success(GitHubUser("octocat", "Octo", null, null))
        override fun githubRepos(): Result<List<GitHubRepo>> = repos
        override fun githubCommits(owner: String, repo: String): Result<List<GitHubCommit>> = commits
        override fun githubBranches(owner: String, repo: String): Result<List<GitHubBranch>> = Result.success(listOf(GitHubBranch("main", true)))
        override fun githubIssues(owner: String, repo: String): Result<List<GitHubIssue>> = Result.success(listOf(GitHubIssue(1, "Bug", "open", "u", "octocat")))
        override fun gmailProfile(): Result<GoogleUserInfo> = Result.success(GoogleUserInfo("boss@example.com", "Boss", null))
        override fun gmailInbox(): Result<List<GmailMessageSummary>> = inbox
        override fun gmailSearch(query: String): Result<List<GmailMessageSummary>> = search
        override fun gmailThreads(query: String?): Result<List<GmailThreadSummary>> = Result.success(listOf(GmailThreadSummary("t1", "snippet", "h1")))
        override fun gmailRead(messageId: String): Result<GmailMessageDetail> = Result.success(GmailMessageDetail(messageId, "t1", "from@x.com", "me@x.com", "Subject", "snip", "body", "date"))
        override fun gmailCreateDraft(to: String, subject: String, body: String, threadId: String?): Result<GmailDraft> = Result.success(GmailDraft("d1", "m1", threadId, to, subject))
        override fun gmailUpdateDraft(draftId: String, to: String, subject: String, body: String, threadId: String?): Result<GmailDraft> = Result.success(GmailDraft(draftId, "m1", threadId, to, subject))
        override fun gmailSendDraft(draftId: String): Result<GmailMessageDetail> { sentCount++; return sendResult }
        override fun gmailSendEmail(to: String, subject: String, body: String, threadId: String?): Result<GmailMessageDetail> { sentCount++; return sendResult }
    }

    @Test
    fun intentParserMatchesGitHubAndGmailExamples() {
        val p = PluginIntentParser()
        assertEquals(PluginActions.GITHUB_LIST_COMMITS, p.parse("Check my latest GitHub commits")?.action)
        assertEquals(PluginActions.GMAIL_SEARCH, p.parse("Find unread Gmail messages")?.action)
        assertEquals("is:unread", p.parse("Find unread Gmail messages")?.args?.get("query"))
        assertEquals(PluginActions.GMAIL_LIST_INBOX, p.parse("Summarize my inbox")?.action)
        assertEquals(PluginActions.GMAIL_CREATE_DRAFT, p.parse("Draft an email")?.action)
        assertEquals(PluginActions.GMAIL_SEND_EMAIL, p.parse("Send an email")?.action)
        assertEquals("plugin.multi.github_gmail_compare", p.parse("Compare GitHub commits with tasks mentioned in Gmail")?.action)
    }

    @Test
    fun routerBlocksWhenPluginNotInstalled() = runBlocking {
        val router = PluginRouter(FakeBackend(pluginEntries = listOf(entry("github", "GitHub", installed = false, enabled = false, connected = false))))
        val res = router.execute(PluginIntent(action = PluginActions.GITHUB_LIST_REPOS, pluginId = "github"))
        assertEquals(PluginExecutionStatus.NOT_INSTALLED, res.status)
    }

    @Test
    fun routerBlocksWhenPluginDisabled() = runBlocking {
        val router = PluginRouter(FakeBackend(pluginEntries = listOf(entry("gmail", "Gmail", installed = true, enabled = false, connected = true))))
        val res = router.execute(PluginIntent(action = PluginActions.GMAIL_LIST_INBOX, pluginId = "gmail"))
        assertEquals(PluginExecutionStatus.DISABLED, res.status)
    }

    @Test
    fun routerBlocksWhenDisconnected() = runBlocking {
        val router = PluginRouter(FakeBackend(pluginEntries = listOf(entry("github", "GitHub", installed = true, enabled = true, connected = false))))
        val res = router.execute(PluginIntent(action = PluginActions.GITHUB_LIST_REPOS, pluginId = "github"))
        assertEquals(PluginExecutionStatus.DISCONNECTED, res.status)
    }

    @Test
    fun routerExecutesGitHubCapabilityWhenReady() = runBlocking {
        val backend = FakeBackend(
            pluginEntries = listOf(entry("github", "GitHub", installed = true, enabled = true, connected = true)),
            repos = Result.success(listOf(GitHubRepo(1, "repo1", "octocat/repo1", false, "https://github.com/octocat/repo1", "desc", "main")))
        )
        val router = PluginRouter(backend)
        val res = router.execute(PluginIntent(action = PluginActions.GITHUB_LIST_REPOS, pluginId = "github"))
        assertEquals(PluginExecutionStatus.SUCCESS, res.status)
        assertTrue(res.message.contains("1 repositories"))
    }

    @Test
    fun sendEmailRequiresExplicitBossConfirmation() = runBlocking {
        val backend = FakeBackend(pluginEntries = listOf(entry("gmail", "Gmail", installed = true, enabled = true, connected = true)))
        val router = PluginRouter(backend)
        val res = router.execute(PluginIntent(action = PluginActions.GMAIL_SEND_EMAIL, pluginId = "gmail", args = mapOf("to" to "a@b.com", "subject" to "Hi", "body" to "Hello")), confirmed = false)
        assertEquals(PluginExecutionStatus.NEEDS_CONFIRMATION, res.status)
        assertTrue(res.requiresConfirmation)
        assertTrue(res.confirmationPrompt!!.contains("Boss confirmation required"))
        assertEquals(0, backend.sentCount)
    }

    @Test
    fun sendEmailExecutesOnlyAfterConfirmation() = runBlocking {
        val backend = FakeBackend(pluginEntries = listOf(entry("gmail", "Gmail", installed = true, enabled = true, connected = true)))
        val router = PluginRouter(backend)
        val res = router.execute(PluginIntent(action = PluginActions.GMAIL_SEND_EMAIL, pluginId = "gmail", args = mapOf("to" to "a@b.com", "subject" to "Hi", "body" to "Hello")), confirmed = true)
        assertEquals(PluginExecutionStatus.SUCCESS, res.status)
        assertEquals(1, backend.sentCount)
    }

    @Test
    fun multiPluginCompareReturnsBothResults() = runBlocking {
        val backend = FakeBackend(
            pluginEntries = listOf(
                entry("github", "GitHub", installed = true, enabled = true, connected = true),
                entry("gmail", "Gmail", installed = true, enabled = true, connected = true)
            ),
            commits = Result.success(listOf(GitHubCommit("abc1234", "Fix bug", "dev", "2026-01-01"))),
            search = Result.success(listOf(GmailMessageSummary("m1", "t1", "boss@example.com", "Bug report", "fix bug", "today")))
        )
        val router = PluginRouter(backend)
        val res = router.execute(PluginIntent(action = "plugin.multi.github_gmail_compare", args = mapOf("owner" to "octocat", "repo_name" to "repo1", "query" to "bug")))
        assertEquals(PluginExecutionStatus.SUCCESS, res.status)
        assertNotNull(res.data["github_commits"])
        assertNotNull(res.data["gmail_messages"])
    }

    @Test
    fun failureAndTimeoutHandled() = runBlocking {
        val backend = FakeBackend(
            pluginEntries = listOf(entry("github", "GitHub", installed = true, enabled = true, connected = true)),
            repos = Result.failure(RuntimeException("API down"))
        )
        val router = PluginRouter(backend)
        val res = router.execute(PluginIntent(action = PluginActions.GITHUB_LIST_REPOS, pluginId = "github"))
        assertEquals(PluginExecutionStatus.ERROR, res.status)
        assertTrue(res.message.contains("API down"))

        // timeout mapping
        val timeoutBackend = object : FakeBackend(pluginEntries = listOf(entry("github", "GitHub", installed = true, enabled = true, connected = true))) {
            override fun githubRepos(): Result<List<GitHubRepo>> {
                throw java.util.concurrent.TimeoutException("timed out")
            }
        }
        val timeoutRouter = PluginRouter(timeoutBackend)
        val timeout = timeoutRouter.execute(PluginIntent(action = PluginActions.GITHUB_LIST_REPOS, pluginId = "github"))
        assertEquals(PluginExecutionStatus.TIMEOUT, timeout.status)
    }

}

