package com.jarvis.assistant.plugin.discord

import android.content.Context
import com.jarvis.assistant.plugin.github.SecureTokenStore
import com.jarvis.assistant.plugin.github.TokenStore
import com.jarvis.assistant.plugin.runtime.PluginManager

interface DiscordLocalStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun getBoolean(key: String, default: Boolean = false): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getLong(key: String, default: Long = 0L): Long
    fun putLong(key: String, value: Long)
    fun remove(key: String)
}

class SharedPrefsDiscordLocalStore(context: Context, prefsName: String) : DiscordLocalStore {
    private val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) { prefs.edit().putString(key, value).apply() }
    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)
    override fun putBoolean(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply() }
    override fun getLong(key: String, default: Long): Long = prefs.getLong(key, default)
    override fun putLong(key: String, value: Long) { prefs.edit().putLong(key, value).apply() }
    override fun remove(key: String) { prefs.edit().remove(key).apply() }
}

class InMemoryDiscordLocalStore : DiscordLocalStore {
    private val m = mutableMapOf<String, Any>()
    override fun getString(key: String): String? = m[key] as? String
    override fun putString(key: String, value: String) { m[key] = value }
    override fun getBoolean(key: String, default: Boolean): Boolean = (m[key] as? Boolean) ?: default
    override fun putBoolean(key: String, value: Boolean) { m[key] = value }
    override fun getLong(key: String, default: Long): Long = (m[key] as? Long) ?: default
    override fun putLong(key: String, value: Long) { m[key] = value }
    override fun remove(key: String) { m.remove(key) }
}

/**
 * BotGhost webhook connection/config manager.
 * Stores webhook URL and API key encrypted. The full URL is treated as secret.
 */
class DiscordBotGhostManager internal constructor(
    private val pluginManager: PluginManager,
    private val tokenStore: TokenStore,
    private val localStore: DiscordLocalStore,
    private val client: DiscordWebhookApi = DiscordWebhookClient(),
    private val personalConnectedCheck: () -> Boolean = { false }
) {
    constructor(
        context: Context,
        pluginManager: PluginManager,
        tokenStore: TokenStore = SecureTokenStore(context, "jarvis_discord_botghost_tokens"),
        client: DiscordWebhookApi = DiscordWebhookClient(),
        prefsName: String = "jarvis_discord_botghost"
    ) : this(
        pluginManager = pluginManager,
        tokenStore = tokenStore,
        localStore = SharedPrefsDiscordLocalStore(context, prefsName),
        client = client,
        personalConnectedCheck = {
            try {
                val personalPrefs = context.getSharedPreferences("jarvis_discord_personal", Context.MODE_PRIVATE)
                val personalTokens = SecureTokenStore(context, "jarvis_discord_personal_tokens")
                !personalTokens.getString("discord_access_token").isNullOrBlank() &&
                    !personalPrefs.getString("discord_user_id", null).isNullOrBlank()
            } catch (_: Exception) {
                false
            }
        }
    )

    companion object {
        const val PLUGIN_ID = "discord"
        private const val KEY_WEBHOOK_URL = "botghost_webhook_url"
        private const val KEY_API_KEY = "botghost_api_key"
        private const val KEY_LABEL = "botghost_label"
        private const val KEY_LAST_VERIFIED_AT = "botghost_last_verified_at"
        private const val KEY_LAST_STATUS = "botghost_last_status"
    }

    fun hasConfig(): Boolean {
        return !tokenStore.getString(KEY_WEBHOOK_URL).isNullOrBlank() &&
            !tokenStore.getString(KEY_API_KEY).isNullOrBlank()
    }

    fun isConnected(): Boolean = localStore.getBoolean("connected", false) && hasConfig()

    fun getLabel(): String = localStore.getString(KEY_LABEL).orEmpty()

    fun getLastStatus(): String = localStore.getString(KEY_LAST_STATUS) ?: "Not connected."

    fun getLastVerifiedAt(): Long = localStore.getLong(KEY_LAST_VERIFIED_AT, 0L)

    /** Returns masked config metadata only. Never returns the URL or API key. */
    fun getMaskedSummary(): String {
        if (!hasConfig()) return "Not configured"
        val url = tokenStore.getString(KEY_WEBHOOK_URL).orEmpty()
        val cfg = DiscordBotGhostConfig(url, "x")
        val bot = cfg.botId()?.take(4)?.plus("…")
        val event = cfg.eventId()?.take(4)?.plus("…")
        return if (bot != null && event != null) {
            "Webhook configured (bot $bot, event $event)"
        } else {
            // Unknown/3-segment format: do not guess or expose segment meanings/values.
            "Webhook configured (BotGhost)"
        }
    }

    fun saveConfig(webhookUrl: String, apiKey: String, label: String): Result<String> {
        val url = webhookUrl.trim()
        val key = apiKey.trim()
        return try {
            client.validateWebhookUrl(url)
            if (key.isBlank()) return Result.failure(IllegalArgumentException("BotGhost API key is required."))
            if (key.length > 512) return Result.failure(IllegalArgumentException("BotGhost API key is too long."))
            tokenStore.putString(KEY_WEBHOOK_URL, url)
            tokenStore.putString(KEY_API_KEY, key)
            localStore.putString(KEY_LABEL, label.trim().take(60))
            localStore.putBoolean("connected", false)
            localStore.putString(KEY_LAST_STATUS, "Configured. Test connection to verify.")
            syncOverallConnectionState()
            Result.success("BotGhost webhook saved securely. Test the connection before use.")
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException(safeMessage(e, "Webhook configuration is invalid.", url, key)))
        }
    }

    /**
     * Real verification call. This sends a real POST to the configured BotGhost webhook.
     * Only marks connected on a real 200 response.
     */
    fun testAndConnect(): Result<String> {
        val config = readConfig() ?: return Result.failure(IllegalStateException("BotGhost webhook is not configured."))
        return try {
            val result = client.triggerEvent(config, emptyList())
            if (result.ok) {
                localStore.putBoolean("connected", true)
                localStore.putLong(KEY_LAST_VERIFIED_AT, System.currentTimeMillis())
                localStore.putString(KEY_LAST_STATUS, "Connected (verified).")
                syncOverallConnectionState()
                Result.success(result.message)
            } else {
                localStore.putBoolean("connected", false)
                localStore.putString(KEY_LAST_STATUS, result.message)
                syncOverallConnectionState()
                Result.failure(IllegalStateException(result.message))
            }
        } catch (e: Exception) {
            val msg = safeMessage(e, "BotGhost connection test failed.", config.webhookUrl, config.apiKey)
            localStore.putBoolean("connected", false)
            localStore.putString(KEY_LAST_STATUS, msg)
            syncOverallConnectionState()
            Result.failure(IllegalStateException(msg))
        }
    }

    fun disconnect() {
        try {
            tokenStore.remove(KEY_WEBHOOK_URL)
            tokenStore.remove(KEY_API_KEY)
        } catch (_: Exception) {
        }
        localStore.putBoolean("connected", false)
        localStore.remove(KEY_LAST_VERIFIED_AT)
        localStore.putString(KEY_LAST_STATUS, "Disconnected. Local credentials removed.")
        syncOverallConnectionState()
    }

    fun triggerEvent(eventLabel: String? = null, variables: List<DiscordBotGhostVariable> = emptyList()): Result<DiscordWebhookResult> {
        val config = readConfig() ?: return Result.failure(IllegalStateException("BotGhost webhook is not configured."))
        if (!isConnected()) return Result.failure(IllegalStateException("BotGhost is not connected. Test the connection first."))
        return try {
            val result = client.triggerEvent(config, variables)
            if (result.ok) {
                localStore.putString(KEY_LAST_STATUS, "Last event sent successfully.")
                Result.success(result)
            } else {
                localStore.putString(KEY_LAST_STATUS, result.message)
                Result.failure(IllegalStateException(result.message))
            }
        } catch (e: Exception) {
            val cfg = readConfig()
            Result.failure(IllegalStateException(safeMessage(e, "BotGhost event trigger failed.", cfg?.webhookUrl, cfg?.apiKey)))
        }
    }

    fun sendMessage(message: String): Result<DiscordWebhookResult> {
        val trimmed = message.trim()
        if (trimmed.isBlank()) return Result.failure(IllegalArgumentException("Message cannot be empty."))
        if (trimmed.length > 1500) return Result.failure(IllegalArgumentException("Message is too long (max 1500 characters)."))
        val vars = listOf(
            DiscordBotGhostVariable(
                name = "jarvis_message",
                variable = "{jarvis_message}",
                value = trimmed
            ),
            DiscordBotGhostVariable(
                name = "jarvis_event",
                variable = "{jarvis_event}",
                value = "send_message"
            )
        )
        return triggerEvent("send_message", vars)
    }

    private fun readConfig(): DiscordBotGhostConfig? {
        val url = tokenStore.getString(KEY_WEBHOOK_URL) ?: return null
        val key = tokenStore.getString(KEY_API_KEY) ?: return null
        if (url.isBlank() || key.isBlank()) return null
        return DiscordBotGhostConfig(webhookUrl = url, apiKey = key, label = getLabel())
    }

    private fun syncOverallConnectionState() {
        val personalConnected = personalConnectedCheck()
        val botConnected = isConnected()
        val connected = personalConnected || botConnected
        val label = when {
            personalConnected && botConnected -> "Personal + BotGhost"
            botConnected -> "BotGhost webhook"
            personalConnected -> "Discord personal"
            else -> null
        }
        pluginManager.applyConnectionResult(PLUGIN_ID, connected = connected, accountLabel = label)
    }

    private fun safeMessage(e: Exception, fallback: String, vararg secrets: String?): String {
        val msg = e.message.orEmpty()
        // Never surface credential material (actual URL/key/header values).
        for (secret in secrets) {
            val s = secret?.trim().orEmpty()
            if (s.isNotBlank() && msg.contains(s)) return fallback
        }
        if (msg.contains("Authorization:", ignoreCase = true)) return fallback
        return when (e) {
            is DiscordWebhookSecurityException -> msg.ifBlank { fallback }
            is DiscordWebhookException -> msg.ifBlank { fallback }
            is IllegalArgumentException -> msg.ifBlank { fallback }
            is IllegalStateException -> msg.ifBlank { fallback }
            else -> fallback
        }
    }
}
