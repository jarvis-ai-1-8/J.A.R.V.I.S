package com.jarvis.assistant.plugin.discord

data class DiscordBridgeDevice(
    val deviceId: String,
    val deviceSecret: String,
    val baseUrl: String
)

data class DiscordGuildInfo(
    val id: String,
    val name: String
)

data class DiscordChannelInfo(
    val id: String,
    val name: String,
    val type: String,
    val guildId: String? = null
)

data class DiscordMessageInfo(
    val id: String,
    val channelId: String,
    val author: String,
    val content: String,
    val timestamp: String? = null
)

data class DiscordBotActionResult(
    val ok: Boolean,
    val message: String,
    val data: Map<String, Any?> = emptyMap()
)
