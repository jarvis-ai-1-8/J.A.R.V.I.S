package com.jarvis.assistant.plugin.gmail

data class GoogleDeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val expiresInSeconds: Int,
    val intervalSeconds: Int
)

data class GoogleToken(
    val accessToken: String,
    val refreshToken: String?,
    val tokenType: String,
    val scope: String,
    val expiresInSeconds: Long
)

data class GoogleUserInfo(
    val email: String,
    val name: String?,
    val picture: String?
)

data class GmailMessageSummary(
    val id: String,
    val threadId: String,
    val from: String,
    val subject: String,
    val snippet: String,
    val date: String,
    val isRead: Boolean = false
)

data class GmailMessageDetail(
    val id: String,
    val threadId: String,
    val from: String,
    val to: String,
    val subject: String,
    val snippet: String,
    val bodyText: String,
    val date: String,
    val messageId: String = "",
    val references: String = ""
)

data class GmailThreadSummary(
    val id: String,
    val snippet: String,
    val historyId: String?
)

data class GmailDraft(
    val id: String,
    val messageId: String?,
    val threadId: String?,
    val to: String,
    val subject: String
)

sealed class GmailAuthState {
    data object Disconnected : GmailAuthState()
    data object Connecting : GmailAuthState()
    data object Disconnecting : GmailAuthState()
    data class AwaitingUserAuthorization(
        val userCode: String,
        val verificationUrl: String,
        val expiresInSeconds: Int
    ) : GmailAuthState()
    data class Connected(val email: String, val name: String?) : GmailAuthState()
    data class Error(val message: String) : GmailAuthState()
}
