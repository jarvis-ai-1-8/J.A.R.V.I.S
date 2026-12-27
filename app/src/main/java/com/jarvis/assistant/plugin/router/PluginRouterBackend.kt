package com.jarvis.assistant.plugin.router

import android.content.Context
import com.jarvis.assistant.plugin.github.GitHubAuthManager
import com.jarvis.assistant.plugin.github.GitHubBranch
import com.jarvis.assistant.plugin.github.GitHubCliAuthStatus
import com.jarvis.assistant.plugin.github.GitHubCliCommand
import com.jarvis.assistant.plugin.github.GitHubCliException
import com.jarvis.assistant.plugin.github.GitHubCliExecution
import com.jarvis.assistant.plugin.github.GitHubCliManager
import com.jarvis.assistant.plugin.github.GitHubCliRuntimeInfo
import com.jarvis.assistant.plugin.github.GitHubCommit
import com.jarvis.assistant.plugin.github.GitHubIssue
import com.jarvis.assistant.plugin.github.GitHubRepo
import com.jarvis.assistant.plugin.github.GitHubUser
import com.jarvis.assistant.plugin.gmail.GmailAuthManager
import com.jarvis.assistant.plugin.gmail.GmailDraft
import com.jarvis.assistant.plugin.gmail.GmailMessageDetail
import com.jarvis.assistant.plugin.gmail.GmailMessageSummary
import com.jarvis.assistant.plugin.gmail.GmailThreadSummary
import com.jarvis.assistant.plugin.gmail.GoogleUserInfo
import com.jarvis.assistant.plugin.discord.DiscordBotBackendManager
import com.jarvis.assistant.plugin.discord.DiscordBotActionResult
import com.jarvis.assistant.plugin.discord.DiscordBotGhostManager
import com.jarvis.assistant.plugin.discord.DiscordPersonalAuthManager
import com.jarvis.assistant.plugin.discord.DiscordUserProfile
import com.jarvis.assistant.plugin.discord.DiscordWebhookResult
import com.jarvis.assistant.plugin.model.PluginEntry
import com.jarvis.assistant.plugin.runtime.PluginManager
import com.jarvis.assistant.plugin.runtime.SharedPrefsPluginStateStore

interface PluginRouterBackend {
    fun getEntry(pluginId: String): PluginEntry?
    fun getEntries(): List<PluginEntry>

    fun githubProfile(): Result<GitHubUser>
    fun githubRepos(): Result<List<GitHubRepo>>
    fun githubCommits(owner: String, repo: String): Result<List<GitHubCommit>>
    fun githubBranches(owner: String, repo: String): Result<List<GitHubBranch>>
    fun githubIssues(owner: String, repo: String): Result<List<GitHubIssue>>

    // Expanded GitHub
    fun githubGetRepo(owner: String, repo: String): Result<com.jarvis.assistant.plugin.github.GitHubRepoDetails> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubSearchRepos(query: String): Result<List<GitHubRepo>> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubCreateRepo(name: String, description: String?, privateRepo: Boolean): Result<GitHubRepo> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubListContents(owner: String, repo: String, path: String, ref: String?): Result<List<com.jarvis.assistant.plugin.github.GitHubContentItem>> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubGetFile(owner: String, repo: String, path: String, ref: String?): Result<com.jarvis.assistant.plugin.github.GitHubContentItem> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubPutFile(owner: String, repo: String, path: String, message: String, contentBase64: String, branch: String?, sha: String?): Result<com.jarvis.assistant.plugin.github.GitHubActionResult> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubCreateIssue(owner: String, repo: String, title: String, body: String?): Result<GitHubIssue> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubCommentIssue(owner: String, repo: String, issueNumber: Int, body: String): Result<com.jarvis.assistant.plugin.github.GitHubActionResult> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubUpdateIssue(owner: String, repo: String, issueNumber: Int, title: String?, body: String?, state: String?): Result<GitHubIssue> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubListPullRequests(owner: String, repo: String, state: String): Result<List<com.jarvis.assistant.plugin.github.GitHubPullRequest>> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubGetPullRequest(owner: String, repo: String, number: Int): Result<com.jarvis.assistant.plugin.github.GitHubPullRequest> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubCreatePullRequest(owner: String, repo: String, title: String, head: String, base: String, body: String?, draft: Boolean): Result<com.jarvis.assistant.plugin.github.GitHubPullRequest> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubCommentPullRequest(owner: String, repo: String, number: Int, body: String): Result<com.jarvis.assistant.plugin.github.GitHubActionResult> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubMergePullRequest(owner: String, repo: String, number: Int, method: String): Result<com.jarvis.assistant.plugin.github.GitHubActionResult> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubListWorkflows(owner: String, repo: String): Result<List<com.jarvis.assistant.plugin.github.GitHubWorkflow>> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubListWorkflowRuns(owner: String, repo: String): Result<List<com.jarvis.assistant.plugin.github.GitHubWorkflowRun>> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubRerunWorkflow(owner: String, repo: String, runId: Long): Result<com.jarvis.assistant.plugin.github.GitHubActionResult> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubCancelWorkflow(owner: String, repo: String, runId: Long): Result<com.jarvis.assistant.plugin.github.GitHubActionResult> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubListReleases(owner: String, repo: String): Result<List<com.jarvis.assistant.plugin.github.GitHubRelease>> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubCreateRelease(owner: String, repo: String, tagName: String, name: String?, body: String?, draft: Boolean, prerelease: Boolean): Result<com.jarvis.assistant.plugin.github.GitHubRelease> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubListNotifications(): Result<List<com.jarvis.assistant.plugin.github.GitHubNotification>> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubListStarred(): Result<List<GitHubRepo>> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubListOrgs(): Result<List<com.jarvis.assistant.plugin.github.GitHubOrg>> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubListDependabotAlerts(owner: String, repo: String): Result<List<com.jarvis.assistant.plugin.github.GitHubSecurityAlert>> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubListCodeScanningAlerts(owner: String, repo: String): Result<List<com.jarvis.assistant.plugin.github.GitHubSecurityAlert>> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubListSecretScanningAlerts(owner: String, repo: String): Result<List<com.jarvis.assistant.plugin.github.GitHubSecurityAlert>> = Result.failure(UnsupportedOperationException("Not supported"))
    fun githubRateLimit(): Result<Map<String, Any?>> = Result.failure(UnsupportedOperationException("Not supported"))

    fun githubCliRuntimeInfo(): GitHubCliRuntimeInfo? = null
    suspend fun githubCliAuthStatus(): Result<GitHubCliAuthStatus> =
        Result.failure(GitHubCliException("GitHub CLI is not available."))
    suspend fun githubCliExecute(command: GitHubCliCommand, confirmed: Boolean): Result<GitHubCliExecution> =
        Result.failure(GitHubCliException("GitHub CLI is not available."))

    fun gmailProfile(): Result<GoogleUserInfo>
    fun gmailInbox(): Result<List<GmailMessageSummary>>
    fun gmailSearch(query: String): Result<List<GmailMessageSummary>>
    fun gmailThreads(query: String?): Result<List<GmailThreadSummary>>
    fun gmailRead(messageId: String): Result<GmailMessageDetail>
    fun gmailCreateDraft(to: String, subject: String, body: String, threadId: String?): Result<GmailDraft>
    fun gmailUpdateDraft(draftId: String, to: String, subject: String, body: String, threadId: String?): Result<GmailDraft>
    fun gmailSendDraft(draftId: String): Result<GmailMessageDetail>
    fun gmailSendEmail(to: String, subject: String, body: String, threadId: String?): Result<GmailMessageDetail>

    fun discordPersonalProfile(): Result<DiscordUserProfile>
    fun discordPersonalStatus(): Map<String, Any?>
    fun discordBotStatus(): Map<String, Any?>
    fun discordBotTriggerEvent(message: String?): Result<DiscordWebhookResult>
    fun discordBotSendMessage(message: String): Result<DiscordWebhookResult>

    fun discordBotBackendStatus(): Map<String, Any?> = emptyMap()
    fun discordBotListGuilds(): Result<DiscordBotActionResult> = Result.failure(IllegalStateException("Discord bot backend is not available."))
    fun discordBotListChannels(guildId: String): Result<DiscordBotActionResult> = Result.failure(IllegalStateException("Discord bot backend is not available."))
    fun discordBotSendChannelMessage(guildId: String?, channelId: String, message: String): Result<DiscordBotActionResult> = Result.failure(IllegalStateException("Discord bot backend is not available."))
    fun discordBotReadMessages(guildId: String?, channelId: String, limit: Int): Result<DiscordBotActionResult> = Result.failure(IllegalStateException("Discord bot backend is not available."))
    fun discordBotReplyMessage(guildId: String?, channelId: String, messageId: String, message: String): Result<DiscordBotActionResult> = Result.failure(IllegalStateException("Discord bot backend is not available."))
    fun discordBotAddReaction(guildId: String?, channelId: String, messageId: String, emoji: String): Result<DiscordBotActionResult> = Result.failure(IllegalStateException("Discord bot backend is not available."))
    fun discordBotRemoveReaction(guildId: String?, channelId: String, messageId: String, emoji: String): Result<DiscordBotActionResult> = Result.failure(IllegalStateException("Discord bot backend is not available."))
    fun discordBotVoiceJoin(guildId: String, channelId: String): Result<DiscordBotActionResult> = Result.failure(IllegalStateException("Discord bot backend is not available."))
    fun discordBotVoiceMove(guildId: String, channelId: String): Result<DiscordBotActionResult> = Result.failure(IllegalStateException("Discord bot backend is not available."))
    fun discordBotVoiceLeave(guildId: String): Result<DiscordBotActionResult> = Result.failure(IllegalStateException("Discord bot backend is not available."))
    fun discordBotVoiceStatus(guildId: String?): Result<DiscordBotActionResult> = Result.failure(IllegalStateException("Discord bot backend is not available."))
}

class DefaultPluginRouterBackend(context: Context) : PluginRouterBackend {
    private val pluginManager = PluginManager(SharedPrefsPluginStateStore(context.applicationContext))
    private val github = GitHubAuthManager(context.applicationContext, pluginManager)
    private val githubCli = GitHubCliManager(context.applicationContext, pluginManager, github)
    private val gmail = GmailAuthManager(context.applicationContext, pluginManager)
    private val discordPersonal = DiscordPersonalAuthManager(context.applicationContext)
    private val discordBotGhost = DiscordBotGhostManager(context.applicationContext, pluginManager)
    private val discordBotBackend = DiscordBotBackendManager(context.applicationContext)

    override fun getEntry(pluginId: String): PluginEntry? = pluginManager.getEntry(pluginId)
    override fun getEntries(): List<PluginEntry> = pluginManager.getEntries()

    override fun githubProfile(): Result<GitHubUser> = github.fetchProfile()
    override fun githubRepos(): Result<List<GitHubRepo>> = github.listRepos()
    override fun githubCommits(owner: String, repo: String): Result<List<GitHubCommit>> = github.listCommits(owner, repo)
    override fun githubBranches(owner: String, repo: String): Result<List<GitHubBranch>> = github.listBranches(owner, repo)
    override fun githubIssues(owner: String, repo: String): Result<List<GitHubIssue>> = github.listIssues(owner, repo)
    override fun githubCliRuntimeInfo(): GitHubCliRuntimeInfo = githubCli.runtimeInfo()
    override suspend fun githubCliAuthStatus(): Result<GitHubCliAuthStatus> = githubCli.authStatus()
    override suspend fun githubCliExecute(command: GitHubCliCommand, confirmed: Boolean): Result<GitHubCliExecution> =
        githubCli.execute(command, confirmed)

    override fun githubGetRepo(owner: String, repo: String) = github.getRepository(owner, repo)
    override fun githubSearchRepos(query: String) = github.searchRepositories(query)
    override fun githubCreateRepo(name: String, description: String?, privateRepo: Boolean) = github.createRepository(name, description, privateRepo)
    override fun githubListContents(owner: String, repo: String, path: String, ref: String?) = github.listContents(owner, repo, path, ref)
    override fun githubGetFile(owner: String, repo: String, path: String, ref: String?) = github.getFile(owner, repo, path, ref)
    override fun githubPutFile(owner: String, repo: String, path: String, message: String, contentBase64: String, branch: String?, sha: String?) =
        github.putFile(owner, repo, path, message, contentBase64, branch, sha)
    override fun githubCreateIssue(owner: String, repo: String, title: String, body: String?) = github.createIssue(owner, repo, title, body)
    override fun githubCommentIssue(owner: String, repo: String, issueNumber: Int, body: String) = github.commentIssue(owner, repo, issueNumber, body)
    override fun githubUpdateIssue(owner: String, repo: String, issueNumber: Int, title: String?, body: String?, state: String?) =
        github.updateIssue(owner, repo, issueNumber, title, body, state)
    override fun githubListPullRequests(owner: String, repo: String, state: String) = github.listPullRequests(owner, repo, state)
    override fun githubGetPullRequest(owner: String, repo: String, number: Int) = github.getPullRequest(owner, repo, number)
    override fun githubCreatePullRequest(owner: String, repo: String, title: String, head: String, base: String, body: String?, draft: Boolean) =
        github.createPullRequest(owner, repo, title, head, base, body, draft)
    override fun githubCommentPullRequest(owner: String, repo: String, number: Int, body: String) = github.commentPullRequest(owner, repo, number, body)
    override fun githubMergePullRequest(owner: String, repo: String, number: Int, method: String) = github.mergePullRequest(owner, repo, number, method)
    override fun githubListWorkflows(owner: String, repo: String) = github.listWorkflows(owner, repo)
    override fun githubListWorkflowRuns(owner: String, repo: String) = github.listWorkflowRuns(owner, repo)
    override fun githubRerunWorkflow(owner: String, repo: String, runId: Long) = github.rerunWorkflow(owner, repo, runId)
    override fun githubCancelWorkflow(owner: String, repo: String, runId: Long) = github.cancelWorkflow(owner, repo, runId)
    override fun githubListReleases(owner: String, repo: String) = github.listReleases(owner, repo)
    override fun githubCreateRelease(owner: String, repo: String, tagName: String, name: String?, body: String?, draft: Boolean, prerelease: Boolean) =
        github.createRelease(owner, repo, tagName, name, body, draft, prerelease)
    override fun githubListNotifications() = github.listNotifications()
    override fun githubListStarred() = github.listStarred()
    override fun githubListOrgs() = github.listOrgs()
    override fun githubListDependabotAlerts(owner: String, repo: String) = github.listDependabotAlerts(owner, repo)
    override fun githubListCodeScanningAlerts(owner: String, repo: String) = github.listCodeScanningAlerts(owner, repo)
    override fun githubListSecretScanningAlerts(owner: String, repo: String) = github.listSecretScanningAlerts(owner, repo)
    override fun githubRateLimit() = github.rateLimit()

    override fun gmailProfile(): Result<GoogleUserInfo> = gmail.fetchProfile()
    override fun gmailInbox(): Result<List<GmailMessageSummary>> = gmail.listInbox()
    override fun gmailSearch(query: String): Result<List<GmailMessageSummary>> = gmail.search(query)
    override fun gmailThreads(query: String?): Result<List<GmailThreadSummary>> = gmail.listThreads(query)
    override fun gmailRead(messageId: String): Result<GmailMessageDetail> = gmail.getMessage(messageId)
    override fun gmailCreateDraft(to: String, subject: String, body: String, threadId: String?): Result<GmailDraft> = gmail.createDraft(to, subject, body, threadId)
    override fun gmailUpdateDraft(draftId: String, to: String, subject: String, body: String, threadId: String?): Result<GmailDraft> = gmail.updateDraft(draftId, to, subject, body, threadId)
    override fun gmailSendDraft(draftId: String): Result<GmailMessageDetail> = gmail.sendDraft(draftId)
    override fun gmailSendEmail(to: String, subject: String, body: String, threadId: String?): Result<GmailMessageDetail> = gmail.sendMessage(to, subject, body, threadId)

    override fun discordPersonalProfile(): Result<DiscordUserProfile> = discordPersonal.fetchProfileWithValidToken()

    override fun discordPersonalStatus(): Map<String, Any?> {
        val profile = discordPersonal.getStoredProfile()
        return mapOf(
            "connected" to discordPersonal.isConnected(),
            "username" to profile?.username,
            "global_name" to profile?.globalName,
            "user_id" to profile?.id,
            "granted_scopes" to discordPersonal.getGrantedScopes(),
            "status" to discordPersonal.getConnectionStatusText()
        )
    }

    override fun discordBotStatus(): Map<String, Any?> = mapOf(
        "configured" to discordBotGhost.hasConfig(),
        "connected" to discordBotGhost.isConnected(),
        "label" to discordBotGhost.getLabel(),
        "last_status" to discordBotGhost.getLastStatus(),
        "webhook" to discordBotGhost.getMaskedSummary()
    )

    override fun discordBotTriggerEvent(message: String?): Result<DiscordWebhookResult> {
        val trimmed = message?.trim().orEmpty()
        return if (trimmed.isBlank()) {
            discordBotGhost.triggerEvent("jarvis_trigger", emptyList())
        } else {
            discordBotGhost.sendMessage(trimmed)
        }
    }

    override fun discordBotSendMessage(message: String): Result<DiscordWebhookResult> = discordBotGhost.sendMessage(message)

    override fun discordBotBackendStatus(): Map<String, Any?> = mapOf(
        "paired" to discordBotBackend.isPaired(),
        "base_url_configured" to discordBotBackend.getBaseUrl().isNotBlank(),
        "status" to discordBotBackend.getLastStatus(),
        "summary" to discordBotBackend.getMaskedSummary()
    )

    override fun discordBotListGuilds(): Result<DiscordBotActionResult> = discordBotBackend.execute("list_guilds")
    override fun discordBotListChannels(guildId: String): Result<DiscordBotActionResult> =
        discordBotBackend.execute("list_channels", mapOf("guildId" to guildId))
    override fun discordBotSendChannelMessage(guildId: String?, channelId: String, message: String): Result<DiscordBotActionResult> =
        discordBotBackend.execute("send_message", mapOf("guildId" to guildId, "channelId" to channelId, "message" to message))
    override fun discordBotReadMessages(guildId: String?, channelId: String, limit: Int): Result<DiscordBotActionResult> =
        discordBotBackend.execute("read_messages", mapOf("guildId" to guildId, "channelId" to channelId, "limit" to limit))
    override fun discordBotReplyMessage(guildId: String?, channelId: String, messageId: String, message: String): Result<DiscordBotActionResult> =
        discordBotBackend.execute("reply_message", mapOf("guildId" to guildId, "channelId" to channelId, "messageId" to messageId, "message" to message))
    override fun discordBotAddReaction(guildId: String?, channelId: String, messageId: String, emoji: String): Result<DiscordBotActionResult> =
        discordBotBackend.execute("add_reaction", mapOf("guildId" to guildId, "channelId" to channelId, "messageId" to messageId, "emoji" to emoji))
    override fun discordBotRemoveReaction(guildId: String?, channelId: String, messageId: String, emoji: String): Result<DiscordBotActionResult> =
        discordBotBackend.execute("remove_reaction", mapOf("guildId" to guildId, "channelId" to channelId, "messageId" to messageId, "emoji" to emoji))
    override fun discordBotVoiceJoin(guildId: String, channelId: String): Result<DiscordBotActionResult> =
        discordBotBackend.execute("join_voice", mapOf("guildId" to guildId, "channelId" to channelId))
    override fun discordBotVoiceMove(guildId: String, channelId: String): Result<DiscordBotActionResult> =
        discordBotBackend.execute("move_voice", mapOf("guildId" to guildId, "channelId" to channelId))
    override fun discordBotVoiceLeave(guildId: String): Result<DiscordBotActionResult> =
        discordBotBackend.execute("leave_voice", mapOf("guildId" to guildId))
    override fun discordBotVoiceStatus(guildId: String?): Result<DiscordBotActionResult> =
        discordBotBackend.execute("voice_status", mapOf("guildId" to guildId))
}
