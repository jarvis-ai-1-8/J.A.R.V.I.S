package com.jarvis.assistant.plugin.github

/**
 * Validates the public GitHub OAuth App client ID. A client ID is not a secret,
 * but it must be a non-blank identifier without whitespace or control characters.
 */
object GitHubClientIdValidator {
    private val CLIENT_ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")

    fun normalize(value: String): String = value.trim()

    fun isValid(value: String): Boolean = CLIENT_ID_PATTERN.matches(normalize(value))

    fun validationError(value: String): String? {
        val normalized = normalize(value)
        return when {
            normalized.isEmpty() ->
                "Enter your public GitHub OAuth App client ID, or configure a default client ID in the app build."
            !CLIENT_ID_PATTERN.matches(normalized) ->
                "GitHub client ID must be 1-128 letters, numbers, dots, underscores or hyphens, with no spaces."
            else -> null
        }
    }
}

/**
 * Keeps browser launches on GitHub's HTTPS verification page. The API response is
 * treated as input that could be malformed or hostile.
 */
object GitHubVerificationUrlValidator {
    const val DEFAULT_VERIFICATION_URI = "https://github.com/login/device"

    fun sanitize(raw: String?): String {
        val candidate = raw?.trim().orEmpty()
        if (candidate.isEmpty()) return DEFAULT_VERIFICATION_URI
        return try {
            val uri = java.net.URI(candidate)
            val scheme = uri.scheme.orEmpty()
            val host = uri.host.orEmpty()
            val path = uri.path.orEmpty()
            val allowedPort = uri.port == -1 || uri.port == 443
            val allowed = scheme.equals("https", ignoreCase = true) &&
                host.equals("github.com", ignoreCase = true) &&
                uri.userInfo == null &&
                allowedPort &&
                (path == "/login/device" || path == "/login/device/")
            if (allowed) candidate else DEFAULT_VERIFICATION_URI
        } catch (_: Exception) {
            DEFAULT_VERIFICATION_URI
        }
    }
}
