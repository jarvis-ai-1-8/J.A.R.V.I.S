package com.jarvis.assistant.plugin.github

enum class GitHubAuthPhase {
    DISCONNECTED,
    AWAITING_AUTHORIZATION,
    CONNECTED
}

data class GitHubAuthUiState(
    val phase: GitHubAuthPhase,
    val statusLabel: String,
    val statusMessage: String,
    val showContinue: Boolean,
    val showAwaiting: Boolean,
    val showConnected: Boolean,
    val userCode: String? = null,
    val verificationUri: String? = null,
    val copyCodeEnabled: Boolean = false,
    val openBrowserEnabled: Boolean = false,
    val accountLogin: String? = null,
    val accountName: String? = null,
    val accountTitle: String? = null,
    val accountDetails: String? = null
)

object GitHubAuthUiStateFactory {
    const val DEFAULT_DISCONNECTED_MESSAGE =
        "Continue with GitHub to connect your account. No client secret is stored in the app."
    const val AWAITING_MESSAGE =
        "Copy the one-time code, open GitHub, enter the code there, then return to JARVIS. JARVIS will finish automatically."
    const val DEFAULT_CONNECTED_MESSAGE =
        "GitHub is connected. JARVIS can read your profile, repositories, branches, commits and issues."

    fun create(
        connected: Boolean,
        pendingCode: GitHubDeviceCode?,
        storedLogin: String?,
        storedName: String?,
        statusMessage: String? = null
    ): GitHubAuthUiState {
        val login = storedLogin?.trim()?.takeIf { it.isNotEmpty() }
        val name = storedName?.trim()?.takeIf { it.isNotEmpty() }
        val awaiting = !connected && pendingCode != null

        return when {
            connected -> {
                val title = if (login != null) {
                    "Connected as @$login"
                } else {
                    "Connected to GitHub"
                }
                val details = buildString {
                    if (login != null) {
                        append("GitHub username: @").append(login)
                        if (name != null) append("\nName: ").append(name)
                        append("\nProfile: https://github.com/").append(login)
                    } else {
                        append("Refreshing GitHub account details…")
                    }
                }
                GitHubAuthUiState(
                    phase = GitHubAuthPhase.CONNECTED,
                    statusLabel = "Connected",
                    statusMessage = statusMessage?.takeIf { it.isNotBlank() } ?: DEFAULT_CONNECTED_MESSAGE,
                    showContinue = false,
                    showAwaiting = false,
                    showConnected = true,
                    accountLogin = login,
                    accountName = name,
                    accountTitle = title,
                    accountDetails = details
                )
            }

            awaiting -> {
                val code = pendingCode?.userCode?.trim()?.takeIf { it.isNotEmpty() }
                val verificationUri = GitHubVerificationUrlValidator.sanitize(pendingCode?.verificationUri)
                GitHubAuthUiState(
                    phase = GitHubAuthPhase.AWAITING_AUTHORIZATION,
                    statusLabel = "Waiting for authorization",
                    statusMessage = statusMessage?.takeIf { it.isNotBlank() } ?: AWAITING_MESSAGE,
                    showContinue = false,
                    showAwaiting = true,
                    showConnected = false,
                    userCode = code,
                    verificationUri = verificationUri,
                    copyCodeEnabled = !code.isNullOrBlank(),
                    openBrowserEnabled = true
                )
            }

            else -> GitHubAuthUiState(
                phase = GitHubAuthPhase.DISCONNECTED,
                statusLabel = "Disconnected",
                statusMessage = statusMessage?.takeIf { it.isNotBlank() } ?: DEFAULT_DISCONNECTED_MESSAGE,
                showContinue = true,
                showAwaiting = false,
                showConnected = false
            )
        }
    }
}
