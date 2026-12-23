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
    val userLogin: String?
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
