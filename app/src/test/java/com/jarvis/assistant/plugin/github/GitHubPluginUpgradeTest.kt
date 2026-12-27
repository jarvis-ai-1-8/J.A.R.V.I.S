package com.jarvis.assistant.plugin.github

import com.jarvis.assistant.plugin.model.PluginConnectionState
import com.jarvis.assistant.plugin.model.PluginEnableState
import com.jarvis.assistant.plugin.model.PluginEntry
import com.jarvis.assistant.plugin.model.PluginInstallState
import com.jarvis.assistant.plugin.model.PluginState
import com.jarvis.assistant.plugin.catalog.PluginCatalog
import com.jarvis.assistant.plugin.router.PluginActions
import com.jarvis.assistant.plugin.router.PluginExecutionStatus
import com.jarvis.assistant.plugin.router.PluginIntent
import com.jarvis.assistant.plugin.router.PluginIntentParser
import com.jarvis.assistant.plugin.router.PluginRouter
import com.jarvis.assistant.plugin.router.PluginRouterBackend
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPluginUpgradeTest {

    @Test
    fun parserRoutesExpandedGitHubIntents() {
        val p = PluginIntentParser()
        assertEquals(PluginActions.GITHUB_LIST_PRS, p.parse("Show open pull requests for octo/demo")?.action)
        assertEquals(PluginActions.GITHUB_LIST_WORKFLOW_RUNS, p.parse("Show failed GitHub Actions runs for octo/demo")?.action)
        assertEquals(PluginActions.GITHUB_LIST_RELEASES, p.parse("Show releases for octo/demo")?.action)
        assertEquals(PluginActions.GITHUB_LIST_NOTIFICATIONS, p.parse("Show my GitHub notifications")?.action)
        assertEquals(PluginActions.GITHUB_LIST_STARRED, p.parse("Find my starred repositories")?.action)
        assertEquals(PluginActions.GITHUB_LIST_ORGS, p.parse("Show my GitHub organizations")?.action)
        assertEquals(PluginActions.GITHUB_LIST_DEPENDABOT_ALERTS, p.parse("Show Dependabot alerts for octo/demo")?.action)
        assertEquals(PluginActions.GITHUB_SEARCH_REPOS, p.parse("Search GitHub repositories for kotlin")?.action)
        assertEquals(PluginActions.GITHUB_CREATE_REPO, p.parse("Create a private repository named MyProject")?.action)
        assertEquals(PluginActions.GITHUB_CREATE_PR, p.parse("Create a pull request for octo/demo")?.action)
        assertEquals(PluginActions.GITHUB_MERGE_PR, p.parse("Merge the approved pull request for octo/demo")?.action)
        assertEquals(PluginActions.GITHUB_RERUN_WORKFLOW, p.parse("Rerun the failed workflow for octo/demo")?.action)
    }

    @Test
    fun parserMarksMutatingGitHubActionsAsConfirmationRequired() {
        val p = PluginIntentParser()
        assertTrue(p.parse("Create a private repository named MyProject")?.requiresConfirmation == true)
        assertTrue(p.parse("Create a pull request for octo/demo")?.requiresConfirmation == true)
        assertTrue(p.parse("Merge the approved pull request for octo/demo")?.requiresConfirmation == true)
        assertTrue(p.parse("Rerun the failed workflow for octo/demo")?.requiresConfirmation == true)
    }

    @Test
    fun routerRequiresConfirmationBeforeMergePr() = runBlocking {
        val backend = FakeGitHubBackend()
        val router = PluginRouter(backend)
        val result = router.execute(
            PluginIntent(
                action = PluginActions.GITHUB_MERGE_PR,
                pluginId = "github",
                args = mapOf("owner" to "octo", "repo_name" to "demo", "number" to "7", "method" to "squash")
            ),
            confirmed = false
        )
        assertEquals(PluginExecutionStatus.NEEDS_CONFIRMATION, result.status)
        assertEquals(0, backend.mergeCalls)
    }

    @Test
    fun routerMergesPrWhenConfirmed() = runBlocking {
        val backend = FakeGitHubBackend()
        val router = PluginRouter(backend)
        val result = router.execute(
            PluginIntent(
                action = PluginActions.GITHUB_MERGE_PR,
                pluginId = "github",
                args = mapOf("owner" to "octo", "repo_name" to "demo", "number" to "7", "method" to "squash")
            ),
            confirmed = true
        )
        assertEquals(PluginExecutionStatus.SUCCESS, result.status)
        assertEquals(1, backend.mergeCalls)
    }

    @Test
    fun routerListsPullRequests() = runBlocking {
        val backend = FakeGitHubBackend()
        val router = PluginRouter(backend)
        val result = router.execute(
            PluginIntent(
                action = PluginActions.GITHUB_LIST_PRS,
                pluginId = "github",
                args = mapOf("owner" to "octo", "repo_name" to "demo", "state" to "open")
            )
        )
        assertEquals(PluginExecutionStatus.SUCCESS, result.status)
        @Suppress("UNCHECKED_CAST")
        val prs = result.data["pull_requests"] as List<Map<String, Any?>>
        assertEquals(1, prs.size)
        assertEquals(12, prs[0]["number"])
    }

    @Test
    fun routerListsNotifications() = runBlocking {
        val backend = FakeGitHubBackend()
        val router = PluginRouter(backend)
        val result = router.execute(PluginIntent(action = PluginActions.GITHUB_LIST_NOTIFICATIONS, pluginId = "github"))
        assertEquals(PluginExecutionStatus.SUCCESS, result.status)
    }

    @Test
    fun routerReturnsMissingRepoArgForRepoScopedAction() = runBlocking {
        val backend = FakeGitHubBackend()
        val router = PluginRouter(backend)
        val result = router.execute(PluginIntent(action = PluginActions.GITHUB_LIST_WORKFLOW_RUNS, pluginId = "github"))
        assertEquals(PluginExecutionStatus.INVALID_REQUEST, result.status)
        assertTrue(result.message.contains("owner/repo_name"))
    }

    private class FakeGitHubBackend : PluginRouterBackend {
        var mergeCalls: Int = 0

        override fun getEntry(pluginId: String): PluginEntry? {
            if (pluginId != "github") return null
            val def = PluginCatalog.findById("github") ?: return null
            return PluginEntry(
                def,
                PluginState(
                    pluginId = "github",
                    installState = PluginInstallState.INSTALLED,
                    enableState = PluginEnableState.ENABLED,
                    connectionState = PluginConnectionState.CONNECTED
                )
            )
        }
        override fun getEntries(): List<PluginEntry> = listOfNotNull(getEntry("github"))
        override fun githubProfile(): Result<GitHubUser> = Result.success(GitHubUser("octo", "Octo", null, null))
        override fun githubRepos(): Result<List<GitHubRepo>> = Result.success(emptyList())
        override fun githubCommits(owner: String, repo: String): Result<List<GitHubCommit>> = Result.success(emptyList())
        override fun githubBranches(owner: String, repo: String): Result<List<GitHubBranch>> = Result.success(emptyList())
        override fun githubIssues(owner: String, repo: String): Result<List<GitHubIssue>> = Result.success(emptyList())
        override fun githubListPullRequests(owner: String, repo: String, state: String): Result<List<GitHubPullRequest>> =
            Result.success(listOf(GitHubPullRequest(12, "Fix bug", "open", "https://example/pr/12", "octo", "fix", "main", merged = false, draft = false)))
        override fun githubMergePullRequest(owner: String, repo: String, number: Int, method: String): Result<GitHubActionResult> {
            mergeCalls++
            return Result.success(GitHubActionResult(true, "Pull request merged.", mapOf("merged" to true)))
        }
        override fun githubListNotifications(): Result<List<GitHubNotification>> =
            Result.success(listOf(GitHubNotification("1", "mention", "Hello", "octo/demo", "Issue", true)))

        // --- stubs required by PluginRouterBackend ---
        override fun gmailProfile(): Result<com.jarvis.assistant.plugin.gmail.GoogleUserInfo> = Result.failure(UnsupportedOperationException())
        override fun gmailInbox(): Result<List<com.jarvis.assistant.plugin.gmail.GmailMessageSummary>> = Result.failure(UnsupportedOperationException())
        override fun gmailSearch(query: String): Result<List<com.jarvis.assistant.plugin.gmail.GmailMessageSummary>> = Result.failure(UnsupportedOperationException())
        override fun gmailThreads(query: String?): Result<List<com.jarvis.assistant.plugin.gmail.GmailThreadSummary>> = Result.failure(UnsupportedOperationException())
        override fun gmailRead(messageId: String): Result<com.jarvis.assistant.plugin.gmail.GmailMessageDetail> = Result.failure(UnsupportedOperationException())
        override fun gmailCreateDraft(to: String, subject: String, body: String, threadId: String?): Result<com.jarvis.assistant.plugin.gmail.GmailDraft> = Result.failure(UnsupportedOperationException())
        override fun gmailUpdateDraft(draftId: String, to: String, subject: String, body: String, threadId: String?): Result<com.jarvis.assistant.plugin.gmail.GmailDraft> = Result.failure(UnsupportedOperationException())
        override fun gmailSendDraft(draftId: String): Result<com.jarvis.assistant.plugin.gmail.GmailMessageDetail> = Result.failure(UnsupportedOperationException())
        override fun gmailSendEmail(to: String, subject: String, body: String, threadId: String?): Result<com.jarvis.assistant.plugin.gmail.GmailMessageDetail> = Result.failure(UnsupportedOperationException())
        override fun discordPersonalProfile(): Result<com.jarvis.assistant.plugin.discord.DiscordUserProfile> = Result.failure(UnsupportedOperationException())
        override fun discordPersonalStatus(): Map<String, Any?> = emptyMap()
        override fun discordBotStatus(): Map<String, Any?> = emptyMap()
        override fun discordBotTriggerEvent(message: String?): Result<com.jarvis.assistant.plugin.discord.DiscordWebhookResult> = Result.failure(UnsupportedOperationException())
        override fun discordBotSendMessage(message: String): Result<com.jarvis.assistant.plugin.discord.DiscordWebhookResult> = Result.failure(UnsupportedOperationException())
    }
}
