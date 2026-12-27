package com.jarvis.assistant.plugin.discord

import android.content.Context
import com.jarvis.assistant.plugin.github.SecureTokenStore
import com.jarvis.assistant.plugin.github.TokenStore

/**
 * Stores Discord bot-backend bridge device credentials (encrypted) and executes bot actions
 * through the secure backend. No Discord bot token is stored on-device.
 */
class DiscordBotBackendManager internal constructor(
    private val tokenStore: TokenStore,
    private val localStore: DiscordLocalStore,
    private val client: DiscordBotBridgeClient = DiscordBotBridgeClient()
) {
    constructor(context: Context) : this(
        tokenStore = SecureTokenStore(context, "jarvis_discord_bot_bridge"),
        localStore = SharedPrefsDiscordLocalStore(context, "jarvis_discord_bot_backend")
    )

    companion object {
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_SECRET = "device_secret"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_PAIRED_AT = "paired_at"
        private const val KEY_LAST_STATUS = "last_status"
    }

    fun isPaired(): Boolean = !tokenStore.getString(KEY_DEVICE_ID).isNullOrBlank() &&
        !tokenStore.getString(KEY_DEVICE_SECRET).isNullOrBlank() &&
        !tokenStore.getString(KEY_BASE_URL).isNullOrBlank()

    fun getBaseUrl(): String = tokenStore.getString(KEY_BASE_URL).orEmpty()
    fun getLastStatus(): String = localStore.getString(KEY_LAST_STATUS) ?: "Not paired."

    fun getMaskedSummary(): String {
        if (!isPaired()) return "Not paired"
        val base = getBaseUrl()
        val host = try { java.net.URI(base).host ?: "configured" } catch (_: Exception) { "configured" }
        val device = tokenStore.getString(KEY_DEVICE_ID).orEmpty().take(6)
        return "Paired (host: $host, device: ${device}…)"
    }

    fun pair(baseUrl: String, pairingCode: String): Result<String> {
        return try {
            val device = client.pair(baseUrl, pairingCode)
            tokenStore.putString(KEY_BASE_URL, device.baseUrl)
            tokenStore.putString(KEY_DEVICE_ID, device.deviceId)
            tokenStore.putString(KEY_DEVICE_SECRET, device.deviceSecret)
            localStore.putLong(KEY_PAIRED_AT, System.currentTimeMillis())
            localStore.putString(KEY_LAST_STATUS, "Paired with bot backend.")
            Result.success("Paired with Discord bot backend.")
        } catch (e: Exception) {
            localStore.putString(KEY_LAST_STATUS, safeMessage(e))
            Result.failure(IllegalStateException(safeMessage(e)))
        }
    }

    fun disconnect() {
        try {
            tokenStore.remove(KEY_DEVICE_ID)
            tokenStore.remove(KEY_DEVICE_SECRET)
            tokenStore.remove(KEY_BASE_URL)
        } catch (_: Exception) { }
        localStore.remove(KEY_PAIRED_AT)
        localStore.putString(KEY_LAST_STATUS, "Disconnected. Local device credentials removed.")
    }

    fun testConnection(): Result<String> {
        val device = readDevice() ?: return Result.failure(IllegalStateException("Discord bot backend is not paired."))
        return try {
            val ok = client.heartbeat(device)
            if (ok) {
                localStore.putString(KEY_LAST_STATUS, "Backend connection verified.")
                Result.success("Discord bot backend is reachable.")
            } else {
                localStore.putString(KEY_LAST_STATUS, "Backend heartbeat failed.")
                Result.failure(IllegalStateException("Bot backend heartbeat failed."))
            }
        } catch (e: Exception) {
            localStore.putString(KEY_LAST_STATUS, safeMessage(e))
            Result.failure(IllegalStateException(safeMessage(e)))
        }
    }

    fun execute(action: String, payload: Map<String, Any?> = emptyMap()): Result<DiscordBotActionResult> {
        val device = readDevice() ?: return Result.failure(IllegalStateException("Discord bot backend is not paired."))
        return try {
            val result = client.executeAction(device, action, payload)
            localStore.putString(KEY_LAST_STATUS, if (result.ok) "Last bot action succeeded." else result.message)
            if (result.ok) Result.success(result) else Result.failure(IllegalStateException(result.message))
        } catch (e: Exception) {
            val msg = safeMessage(e)
            localStore.putString(KEY_LAST_STATUS, msg)
            Result.failure(IllegalStateException(msg))
        }
    }

    private fun readDevice(): DiscordBridgeDevice? {
        val id = tokenStore.getString(KEY_DEVICE_ID) ?: return null
        val secret = tokenStore.getString(KEY_DEVICE_SECRET) ?: return null
        val base = tokenStore.getString(KEY_BASE_URL) ?: return null
        if (id.isBlank() || secret.isBlank() || base.isBlank()) return null
        return DiscordBridgeDevice(deviceId = id, deviceSecret = secret, baseUrl = base)
    }

    private fun safeMessage(e: Exception): String {
        val msg = e.message.orEmpty()
        val secret = tokenStore.getString(KEY_DEVICE_SECRET)
        if (!secret.isNullOrBlank() && msg.contains(secret)) return "Discord bot backend request failed."
        return when (e) {
            is DiscordBotBridgeException -> msg.ifBlank { "Discord bot backend request failed." }
            else -> "Discord bot backend request failed."
        }
    }
}
