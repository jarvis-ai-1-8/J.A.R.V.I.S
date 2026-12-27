package com.jarvis.assistant.plugin.discord

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabsIntent
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jarvis.assistant.databinding.ActivityDiscordPluginBinding
import com.jarvis.assistant.plugin.runtime.PluginManager
import com.jarvis.assistant.plugin.runtime.SharedPrefsPluginStateStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class DiscordPluginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDiscordPluginBinding
    private lateinit var pluginManager: PluginManager
    private lateinit var personalAuth: DiscordPersonalAuthManager
    private lateinit var botGhost: DiscordBotGhostManager
    private lateinit var botBackend: DiscordBotBackendManager

    private var oauthInFlight = false

    override fun onCreate(savedInstanceState: Bundle?) {
        com.jarvis.assistant.util.ThemeManager.applyTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivityDiscordPluginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.jarvis.assistant.util.ThemeManager.applyDynamicBackground(binding.root)

        pluginManager = PluginManager(SharedPrefsPluginStateStore(applicationContext))
        personalAuth = DiscordPersonalAuthManager(applicationContext)
        botGhost = DiscordBotGhostManager(applicationContext, pluginManager)

        binding.btnBack.setOnClickListener { finish() }
        binding.etDiscordClientId.setText(personalAuth.getClientId())

        binding.btnPersonalLogin.setOnClickListener { startDiscordLogin() }
        binding.btnPersonalDisconnect.setOnClickListener { confirmDisconnectPersonal() }
        binding.btnPersonalRefresh.setOnClickListener { refreshPersonalProfile() }

        binding.btnBotGhostSave.setOnClickListener { saveBotGhostConfig() }
        binding.btnBotGhostTest.setOnClickListener { confirmTestAndConnect() }
        binding.btnBotGhostSendMessage.setOnClickListener { confirmSendMessage() }
        binding.btnBotGhostTrigger.setOnClickListener { confirmTriggerEvent() }
        binding.btnBotGhostDisconnect.setOnClickListener { confirmDisconnectBotGhost() }

        binding.btnBotBackendPair.setOnClickListener { pairBotBackend() }
        binding.btnBotBackendTest.setOnClickListener { testBotBackend() }
        binding.btnBotBackendDisconnect.setOnClickListener { disconnectBotBackend() }
        binding.btnDiscordListGuilds.setOnClickListener { runBotBackendAction("list_guilds") }
        binding.btnDiscordListChannels.setOnClickListener { runBotBackendAction("list_channels") }
        binding.btnDiscordReadMessages.setOnClickListener { runBotBackendAction("read_messages") }
        binding.btnDiscordSendChannel.setOnClickListener { confirmSendChannelMessage() }
        binding.btnDiscordJoinVoice.setOnClickListener { confirmVoiceAction("join_voice") }
        binding.btnDiscordLeaveVoice.setOnClickListener { confirmVoiceAction("leave_voice") }

        render()
    }


    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val personal = personalAuth.getStoredProfile()
        val personalConnected = personalAuth.isConnected()
        val botConnected = botGhost.isConnected()
        val botConfigured = botGhost.hasConfig()

        binding.tvPersonalStatus.text = if (personalConnected) "Connected" else "Not connected."
        binding.tvPersonalProfile.text = if (personal != null) {
            "Account: ${personal.displayName()} (ID: ${personal.id})"
        } else {
            "No Discord account connected."
        }
        val scopes = personalAuth.getGrantedScopes().ifBlank { personalAuth.configuredScope() }
        binding.tvPersonalScopes.text = if (personalConnected) {
            "Granted scopes: $scopes\nOfficial Discord OAuth2 profile access only. No DM/message/server-admin/voice automation."
        } else {
            "Requested scope: ${personalAuth.configuredScope()} (official profile only). No DM/message/server-admin/voice automation."
        }

        binding.tvBotGhostStatus.text = botGhost.getLastStatus()
        binding.tvBotGhostMasked.text = if (botConfigured) botGhost.getMaskedSummary() else "Webhook: not configured"
        binding.etBotGhostKey.hint = if (botConfigured) "API key saved (leave blank to keep)" else "BotGhost API key (stored encrypted)"
        binding.etBotGhostUrl.hint = if (botConfigured) "Webhook URL saved (leave blank to keep)" else "BotGhost webhook URL (stored encrypted)"
        binding.btnBotGhostSendMessage.isEnabled = botConfigured && botConnected

        binding.tvBotBackendStatus.text = botBackend.getLastStatus() + "\n" + botBackend.getMaskedSummary()
        val paired = botBackend.isPaired()
        binding.btnDiscordListGuilds.isEnabled = paired
        binding.btnDiscordListChannels.isEnabled = paired
        binding.btnDiscordReadMessages.isEnabled = paired
        binding.btnDiscordSendChannel.isEnabled = paired
        binding.btnDiscordJoinVoice.isEnabled = paired
        binding.btnDiscordLeaveVoice.isEnabled = paired

        val overall = when {
            personalConnected && botConnected -> "Overall: Personal + BotGhost connected"
            personalConnected -> "Overall: Personal connected, BotGhost not connected"
            botConnected -> "Overall: BotGhost connected, Personal not connected"
            botConfigured -> "Overall: BotGhost configured but not verified"
            else -> "Overall: Not connected"
        }
        binding.tvOverallStatus.text = overall

        syncPluginManagerConnection(personalConnected, botConnected)
    }

    private fun syncPluginManagerConnection(personalConnected: Boolean, botConnected: Boolean) {
        val connected = personalConnected || botConnected
        val label = when {
            personalConnected && botConnected -> "Personal + BotGhost"
            personalConnected -> personalAuth.getStoredProfile()?.displayName() ?: "Discord personal"
            botConnected -> "BotGhost webhook"
            else -> null
        }
        // Only update when state differs to avoid noisy writes.
        val current = pluginManager.getEntry("discord")?.state
        val currentlyConnected = current?.connectionState == com.jarvis.assistant.plugin.model.PluginConnectionState.CONNECTED
        if (connected != currentlyConnected || (connected && label != null)) {
            pluginManager.applyConnectionResult("discord", connected = connected, accountLabel = label)
        }
    }

    private fun startDiscordLogin() {
        if (oauthInFlight) return
        val clientId = binding.etDiscordClientId.text?.toString().orEmpty().trim()
        personalAuth.saveClientId(clientId)
        val authUrl = personalAuth.beginAuthorization().getOrElse {
            showError(it.message ?: "Could not start Discord sign-in.")
            return
        }
        oauthInFlight = true
        val deferred = DiscordOAuthCallbackHolder.begin()
        try {
            val customTabs = CustomTabsIntent.Builder().build()
            customTabs.launchUrl(this, Uri.parse(authUrl))
        } catch (e: Exception) {
            oauthInFlight = false
            DiscordOAuthCallbackHolder.cancel()
            showError("Could not open browser for Discord sign-in.")
            return
        }

        lifecycleScope.launch {
            val uri = withTimeoutOrNull(300_000L) { deferred.await() }
            oauthInFlight = false
            if (uri == null) {
                showError("Discord sign-in was cancelled or timed out.")
                render()
                return@launch
            }
            val result = withContext(Dispatchers.IO) { personalAuth.handleRedirect(uri) }
            result.onSuccess { profile ->
                clearError()
                Toast.makeText(this@DiscordPluginActivity, "Connected as ${profile.displayName()}", Toast.LENGTH_SHORT).show()
            }.onFailure {
                showError(it.message ?: "Discord sign-in failed.")
            }
            render()
        }
    }

    private fun refreshPersonalProfile() {
        if (!personalAuth.hasToken()) {
            showError("Discord personal account is not connected.")
            return
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { personalAuth.fetchProfileWithValidToken() }
            result.onSuccess {
                clearError()
                Toast.makeText(this@DiscordPluginActivity, "Profile refreshed.", Toast.LENGTH_SHORT).show()
            }.onFailure {
                showError(it.message ?: "Could not refresh Discord profile.")
            }
            render()
        }
    }

    private fun confirmDisconnectPersonal() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Disconnect Discord account?")
            .setMessage("This removes the Discord account tokens from this device and revokes access when possible.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Disconnect") { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { personalAuth.disconnect() }
                    clearError()
                    Toast.makeText(this@DiscordPluginActivity, "Discord account disconnected.", Toast.LENGTH_SHORT).show()
                    render()
                }
            }
            .show()
    }

    private fun saveBotGhostConfig() {
        val url = binding.etBotGhostUrl.text?.toString().orEmpty().trim()
        val key = binding.etBotGhostKey.text?.toString().orEmpty().trim()
        val label = binding.etBotGhostLabel.text?.toString().orEmpty().trim()

        val existingUrl = if (url.isBlank() && botGhost.hasConfig()) null else url
        val existingKey = if (key.isBlank() && botGhost.hasConfig()) null else key
        // Require explicit values on first save; allow blank to keep on edit.
        val finalUrl = existingUrl ?: if (botGhost.hasConfig()) {
            // Keep existing by re-saving is not possible because we don't read secret back; require re-entry for URL.
            ""
        } else ""
        val finalKey = existingKey ?: if (botGhost.hasConfig()) "" else ""

        if (!botGhost.hasConfig()) {
            if (url.isBlank() || key.isBlank()) {
                showError("Webhook URL and API key are required.")
                return
            }
        } else {
            // If already configured, require re-entry of any field being changed; easiest: require both when changing.
            if (url.isBlank() && key.isBlank() && label.isBlank()) {
                showError("Enter a new webhook URL/API key to update, or use Disconnect to remove.")
                return
            }
            if ((url.isBlank()) != (key.isBlank())) {
                showError("To update BotGhost credentials, enter both webhook URL and API key (the full URL is treated as secret).")
                return
            }
        }

        val saveUrl = if (url.isNotBlank()) url else return showError("Webhook URL is required.")
        val saveKey = if (key.isNotBlank()) key else return showError("API key is required.")

        val result = botGhost.saveConfig(saveUrl, saveKey, label)
        result.onSuccess {
            binding.etBotGhostUrl.setText("")
            binding.etBotGhostKey.setText("")
            clearError()
            Toast.makeText(this, it, Toast.LENGTH_LONG).show()
        }.onFailure {
            showError(it.message ?: "Could not save BotGhost configuration.")
        }
        render()
    }

    private fun confirmTestAndConnect() {
        if (!botGhost.hasConfig()) {
            showError("Save a BotGhost webhook URL and API key first.")
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Test BotGhost webhook?")
            .setMessage("This sends a real POST request to the configured BotGhost webhook. If the webhook is attached to a Discord custom event, that event will run. Continue?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Send test") { _, _ -> testAndConnect() }
            .show()
    }

    private fun testAndConnect() {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { botGhost.testAndConnect() }
            result.onSuccess {
                clearError()
                Toast.makeText(this@DiscordPluginActivity, it, Toast.LENGTH_LONG).show()
            }.onFailure {
                showError(it.message ?: "BotGhost test failed.")
            }
            render()
        }
    }

    private fun confirmSendMessage() {
        if (!botGhost.hasConfig() || !botGhost.isConnected()) {
            showError("BotGhost is not connected. Save and test the webhook first.")
            return
        }
        val message = binding.etBotGhostMessage.text?.toString().orEmpty().trim()
        if (message.isBlank()) {
            showError("Enter a message to send.")
            return
        }
        if (message.length > 1500) {
            showError("Message is too long (max 1500 characters).")
            return
        }
        val preview = if (message.length > 120) message.take(120) + "..." else message
        MaterialAlertDialogBuilder(this)
            .setTitle("Send Discord message?")
            .setMessage("This sends a real POST to the configured BotGhost webhook. The message will be passed as {jarvis_message}.\n\nMessage: \"$preview\"")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Send") { _, _ -> sendBotGhostMessage(message) }
            .show()
    }

    private fun sendBotGhostMessage(message: String) {
        binding.btnBotGhostSendMessage.isEnabled = false
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { botGhost.sendMessage(message) }
            result.onSuccess {
                clearError()
                binding.etBotGhostMessage.setText("")
                Toast.makeText(this@DiscordPluginActivity, it.message, Toast.LENGTH_LONG).show()
            }.onFailure {
                showError(it.message ?: "BotGhost message send failed.")
            }
            render()
        }
    }

    private fun confirmTriggerEvent() {
        if (!botGhost.isConnected()) {
            showError("BotGhost is not connected. Save and test the webhook first.")
            return
        }
        val input = android.widget.EditText(this).apply {
            hint = "Optional message/value for {jarvis_message}"
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Trigger BotGhost event?")
            .setMessage("This sends a real request to the configured BotGhost webhook. The BotGhost event decides what happens in Discord.")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Trigger") { _, _ ->
                val msg = input.text?.toString().orEmpty().trim()
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        if (msg.isBlank()) botGhost.triggerEvent("manual_trigger", emptyList())
                        else botGhost.sendMessage(msg)
                    }
                    result.onSuccess {
                        clearError()
                        Toast.makeText(this@DiscordPluginActivity, it.message, Toast.LENGTH_LONG).show()
                    }.onFailure {
                        showError(it.message ?: "BotGhost trigger failed.")
                    }
                    render()
                }
            }
            .show()
    }

    private fun confirmDisconnectBotGhost() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Disconnect BotGhost?")
            .setMessage("This removes the stored webhook URL and API key from this device.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Disconnect") { _, _ ->
                botGhost.disconnect()
                binding.etBotGhostUrl.setText("")
                binding.etBotGhostKey.setText("")
                binding.etBotGhostLabel.setText("")
                clearError()
                Toast.makeText(this, "BotGhost disconnected.", Toast.LENGTH_SHORT).show()
                render()
            }
            .show()
    }

    private fun pairBotBackend() {
        val url = binding.etBotBackendUrl.text?.toString().orEmpty().trim()
        val code = binding.etBotBackendPairingCode.text?.toString().orEmpty().trim()
        if (url.isBlank() || code.isBlank()) {
            showError("Backend URL and one-time pairing code are required.")
            return
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { botBackend.pair(url, code) }
            result.onSuccess {
                clearError()
                binding.etBotBackendPairingCode.setText("")
                Toast.makeText(this@DiscordPluginActivity, it, Toast.LENGTH_LONG).show()
            }.onFailure {
                showError(it.message ?: "Could not pair bot backend.")
            }
            render()
        }
    }

    private fun testBotBackend() {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { botBackend.testConnection() }
            result.onSuccess {
                clearError()
                Toast.makeText(this@DiscordPluginActivity, it, Toast.LENGTH_SHORT).show()
            }.onFailure {
                showError(it.message ?: "Backend test failed.")
            }
            render()
        }
    }

    private fun disconnectBotBackend() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Disconnect bot backend?")
            .setMessage("This removes the local backend device credentials from this device.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Disconnect") { _, _ ->
                botBackend.disconnect()
                binding.etBotBackendPairingCode.setText("")
                clearError()
                render()
            }
            .show()
    }

    private fun runBotBackendAction(action: String) {
        if (!botBackend.isPaired()) {
            showError("Discord bot backend is not paired.")
            return
        }
        val guildId = binding.etDiscordGuildId.text?.toString().orEmpty().trim()
        val channelId = binding.etDiscordChannelId.text?.toString().orEmpty().trim()
        val payload = mutableMapOf<String, Any?>()
        when (action) {
            "list_channels" -> {
                if (guildId.isBlank()) { showError("Guild/Server ID is required."); return }
                payload["guildId"] = guildId
            }
            "read_messages" -> {
                if (channelId.isBlank()) { showError("Channel ID is required."); return }
                payload["channelId"] = channelId
                payload["limit"] = 10
                if (guildId.isNotBlank()) payload["guildId"] = guildId
            }
            "list_guilds" -> { }
            else -> { }
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { botBackend.execute(action, payload) }
            result.onSuccess {
                clearError()
                binding.tvBotBackendResult.text = formatBotActionResult(it.message, it.data)
            }.onFailure {
                showError(it.message ?: "Bot backend action failed.")
            }
            render()
        }
    }

    private fun confirmSendChannelMessage() {
        if (!botBackend.isPaired()) { showError("Discord bot backend is not paired."); return }
        val channelId = binding.etDiscordChannelId.text?.toString().orEmpty().trim()
        val guildId = binding.etDiscordGuildId.text?.toString().orEmpty().trim()
        val message = binding.etBotGhostMessage.text?.toString().orEmpty().trim()
        if (channelId.isBlank()) { showError("Channel ID is required."); return }
        if (message.isBlank()) { showError("Enter a message to send."); return }
        if (message.length > 1500) { showError("Message is too long (max 1500 characters)."); return }
        val preview = if (message.length > 120) message.take(120) + "..." else message
        MaterialAlertDialogBuilder(this)
            .setTitle("Send bot message to channel?")
            .setMessage("This will ask the paired Discord bot backend to send a real message to channel $channelId.\n\nMessage: \"$preview\"")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Send") { _, _ ->
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        botBackend.execute("send_message", mapOf("guildId" to guildId.ifBlank { null }, "channelId" to channelId, "message" to message))
                    }
                    result.onSuccess {
                        clearError()
                        binding.etBotGhostMessage.setText("")
                        binding.tvBotBackendResult.text = it.message
                        Toast.makeText(this@DiscordPluginActivity, it.message, Toast.LENGTH_LONG).show()
                    }.onFailure {
                        showError(it.message ?: "Bot send failed.")
                    }
                    render()
                }
            }
            .show()
    }

    private fun confirmVoiceAction(action: String) {
        if (!botBackend.isPaired()) { showError("Discord bot backend is not paired."); return }
        val guildId = binding.etDiscordGuildId.text?.toString().orEmpty().trim()
        val channelId = binding.etDiscordChannelId.text?.toString().orEmpty().trim()
        if (guildId.isBlank()) { showError("Guild/Server ID is required for voice actions."); return }
        if (action != "leave_voice" && channelId.isBlank()) { showError("Channel ID is required."); return }
        val label = when (action) { "join_voice" -> "join"; "leave_voice" -> "leave"; else -> "move to" }
        MaterialAlertDialogBuilder(this)
            .setTitle("Confirm voice action?")
            .setMessage("This will ask the paired Discord bot backend to $label the voice channel. The backend must support Discord voice + DAVE E2EE and the bot must have permission.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Confirm") { _, _ ->
                lifecycleScope.launch {
                    val payload = mutableMapOf<String, Any?>("guildId" to guildId)
                    if (channelId.isNotBlank()) payload["channelId"] = channelId
                    val result = withContext(Dispatchers.IO) { botBackend.execute(action, payload) }
                    result.onSuccess {
                        clearError()
                        binding.tvBotBackendResult.text = it.message
                    }.onFailure {
                        showError(it.message ?: "Voice action failed.")
                    }
                    render()
                }
            }
            .show()
    }

    private fun formatBotActionResult(message: String, data: Map<String, Any?>): String {
        val sb = StringBuilder(message)
        val guilds = data["guilds"]
        if (guilds is String) sb.append("\n").append(guilds)
        // Data values may be serialized as strings by our client; handle common cases.
        val rawChannels = data["channels"]
        val rawGuilds = data["guilds"]
        val rawMessages = data["messages"]
        fun appendList(label: String, raw: Any?) {
            val text = raw?.toString().orEmpty()
            if (text.isNotBlank() && text != "null") {
                sb.append("\n").append(label).append(": ").append(text.take(4000))
            }
        }
        if (rawGuilds != null && rawGuilds !is String) appendList("Guilds", rawGuilds)
        if (rawChannels != null) appendList("Channels", rawChannels)
        if (rawMessages != null) appendList("Messages", rawMessages)
        return sb.toString()
    }

    private fun showError(message: String) {
        binding.tvError.visibility = View.VISIBLE
        binding.tvError.text = message
    }

    private fun clearError() {
        binding.tvError.visibility = View.GONE
        binding.tvError.text = ""
    }
}
