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
}

class DefaultPluginRouterBackend(context: Context) : PluginRouterBackend {
    private val pluginManager = PluginManager(SharedPrefsPluginStateStore(context.applicationContext))
    private val github = GitHubAuthManager(context.applicationContext, pluginManager)
    private val githubCli = GitHubCliManager(context.applicationContext, pluginManager, github)
    private val gmail = GmailAuthManager(context.applicationContext, pluginManager)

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

    override fun gmailProfile(): Result<GoogleUserInfo> = gmail.fetchProfile()
    override fun gmailInbox(): Result<List<GmailMessageSummary>> = gmail.listInbox()
    override fun gmailSearch(query: String): Result<List<GmailMessageSummary>> = gmail.search(query)
    override fun gmailThreads(query: String?): Result<List<GmailThreadSummary>> = gmail.listThreads(query)
    override fun gmailRead(messageId: String): Result<GmailMessageDetail> = gmail.getMessage(messageId)
    override fun gmailCreateDraft(to: String, subject: String, body: String, threadId: String?): Result<GmailDraft> = gmail.createDraft(to, subject, body, threadId)
    override fun gmailUpdateDraft(draftId: String, to: String, subject: String, body: String, threadId: String?): Result<GmailDraft> = gmail.updateDraft(draftId, to, subject, body, threadId)
    override fun gmailSendDraft(draftId: String): Result<GmailMessageDetail> = gmail.sendDraft(draftId)
    override fun gmailSendEmail(to: String, subject: String, body: String, threadId: String?): Result<GmailMessageDetail> = gmail.sendMessage(to, subject, body, threadId)
}
