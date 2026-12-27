package com.jarvis.assistant.plugin.github

data class GitHubDeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val expiresInSeconds: Int,
    val intervalSeconds: Int
)

data class GitHubToken(
    val accessToken: String,
    val tokenType: String,
    val scope: String
)

data class GitHubUser(
    val login: String,
    val name: String?,
    val avatarUrl: String?,
    val htmlUrl: String?
)

data class GitHubRepo(
    val id: Long,
    val name: String,
    val fullName: String,
    val privateRepo: Boolean,
    val htmlUrl: String,
    val description: String?,
    val defaultBranch: String?
)

data class GitHubBranch(
    val name: String,
    val protected: Boolean
)

data class GitHubCommit(
    val sha: String,
    val message: String,
    val authorName: String?,
    val date: String?
)

data class GitHubIssue(
    val number: Int,
    val title: String,
    val state: String,
    val htmlUrl: String,
    val userLogin: String?,
    val body: String? = null,
    val labels: List<String> = emptyList()
)

data class GitHubPullRequest(
    val number: Int,
    val title: String,
    val state: String,
    val htmlUrl: String,
    val userLogin: String?,
    val headRef: String? = null,
    val baseRef: String? = null,
    val merged: Boolean = false,
    val draft: Boolean = false
)

data class GitHubWorkflowRun(
    val id: Long,
    val name: String,
    val status: String,
    val conclusion: String?,
    val htmlUrl: String,
    val headBranch: String? = null,
    val event: String? = null
)

data class GitHubWorkflow(
    val id: Long,
    val name: String,
    val state: String,
    val path: String,
    val htmlUrl: String
)

data class GitHubRelease(
    val id: Long,
    val tagName: String,
    val name: String?,
    val htmlUrl: String,
    val draft: Boolean,
    val prerelease: Boolean,
    val authorLogin: String? = null
)

data class GitHubNotification(
    val id: String,
    val reason: String?,
    val title: String,
    val repositoryFullName: String?,
    val type: String?,
    val unread: Boolean
)

data class GitHubContentItem(
    val name: String,
    val path: String,
    val type: String,
    val sha: String?,
    val size: Long? = null,
    val htmlUrl: String? = null,
    val downloadUrl: String? = null,
    val contentBase64: String? = null,
    val encoding: String? = null
)

data class GitHubSecurityAlert(
    val number: Int,
    val state: String,
    val severity: String?,
    val summary: String,
    val htmlUrl: String?,
    val packageName: String? = null,
    val ecosystem: String? = null
)

data class GitHubOrg(
    val login: String,
    val description: String? = null,
    val htmlUrl: String? = null
)

data class GitHubRepoDetails(
    val fullName: String,
    val description: String?,
    val htmlUrl: String,
    val privateRepo: Boolean,
    val defaultBranch: String?,
    val language: String?,
    val stargazersCount: Int?,
    val forksCount: Int?,
    val openIssuesCount: Int?
)

data class GitHubActionResult(
    val ok: Boolean,
    val message: String,
    val data: Map<String, Any?> = emptyMap()
)

sealed class GitHubAuthState {
    data object Disconnected : GitHubAuthState()
    data class AwaitingUserAuthorization(
        val userCode: String,
        val verificationUri: String,
        val expiresInSeconds: Int
    ) : GitHubAuthState()
    data object Checking : GitHubAuthState()
    data class Connected(val user: GitHubUser) : GitHubAuthState()
    data class Error(val message: String) : GitHubAuthState()
}
