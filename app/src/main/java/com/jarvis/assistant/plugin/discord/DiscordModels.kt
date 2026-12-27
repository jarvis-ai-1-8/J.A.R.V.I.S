package com.jarvis.assistant.plugin.discord

data class DiscordUserProfile(
    val id: String,
    val username: String,
    val globalName: String? = null,
    val avatarUrl: String? = null
) {
    fun displayName(): String = when {
        !globalName.isNullOrBlank() -> "$globalName (@$username)"
        else -> "@$username"
    }
}

data class DiscordOAuthToken(
    val accessToken: String,
    val refreshToken: String? = null,
    val tokenType: String = "Bearer",
    val scope: String = "",
    val expiresAtMs: Long = 0L
)

data class DiscordBotGhostConfig(
    val webhookUrl: String,
    val apiKey: String,
    val label: String = ""
) {
    private fun segments(): List<String>? {
        val m = Regex("^https://api\\.botghost\\.com/webhook/([A-Za-z0-9_-]+)/([A-Za-z0-9_-]+)(?:/([A-Za-z0-9_-]+))?$")
            .find(webhookUrl.trim()) ?: return null
        val segs = mutableListOf(m.groupValues[1], m.groupValues[2])
        val third = m.groupValues.getOrNull(3).orEmpty()
        if (third.isNotBlank()) segs.add(third)
        return segs
    }

    /** Bot ID only when the documented 2-segment format is used. */
    fun botId(): String? {
        val s = segments() ?: return null
        return if (s.size == 2) s[0] else null
    }

    /** Event ID only when the documented 2-segment format is used. */
    fun eventId(): String? {
        val s = segments() ?: return null
        return if (s.size == 2) s[1] else null
    }

    fun hasValidShape(): Boolean = segments() != null
}

data class DiscordBotGhostVariable(
    val name: String,
    val variable: String,
    val value: String
)

data class DiscordWebhookResult(
    val ok: Boolean,
    val statusCode: Int,
    val message: String
)

enum class DiscordConnectionKind {
    PERSONAL,
    BOTGHOST
}

interface DiscordWebhookApi {
    fun validateWebhookUrl(url: String): java.net.URI
    fun triggerEvent(config: DiscordBotGhostConfig, variables: List<DiscordBotGhostVariable> = emptyList()): DiscordWebhookResult
}
