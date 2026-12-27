package com.jarvis.assistant.plugin.discord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordBotBridgeClientTest {

    @Test
    fun normalizeBaseUrlAcceptsHttpsAndTrimsSlash() {
        val client = DiscordBotBridgeClient()
        val normalized = client.normalizeBaseUrl("https://example.com/bridge/")
        assertEquals("https://example.com/bridge", normalized)
    }

    @Test
    fun normalizeBaseUrlRejectsUserInfoAndQuery() {
        val client = DiscordBotBridgeClient()
        try {
            client.normalizeBaseUrl("https://user@example.com/bridge")
            throw AssertionError("should reject userinfo")
        } catch (e: Exception) {
            assertTrue(e.message?.contains("user info") == true)
        }
        try {
            client.normalizeBaseUrl("https://example.com/bridge?token=x")
            throw AssertionError("should reject query")
        } catch (e: Exception) {
            assertTrue(e.message?.contains("query") == true)
        }
    }
}
