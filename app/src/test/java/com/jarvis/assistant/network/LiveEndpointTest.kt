package com.jarvis.assistant.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveEndpointTest {

    @Test
    fun blankEndpointFallsBackToDefault() {
        assertEquals(LiveEndpoint.DEFAULT_ENDPOINT, LiveEndpoint.resolveEndpoint(""))
        assertEquals(LiveEndpoint.DEFAULT_ENDPOINT, LiveEndpoint.resolveEndpoint("   "))
        assertEquals(LiveEndpoint.DEFAULT_ENDPOINT, LiveEndpoint.resolveEndpoint(null))
        assertTrue(LiveEndpoint.isValidCustomEndpoint(""))
    }

    @Test
    fun validWssEndpointIsUsed() {
        val custom = "wss://gateway.example.com/jarvis/live"
        assertEquals(custom, LiveEndpoint.resolveEndpoint(custom))
        assertEquals(custom, LiveEndpoint.normalizeCustomEndpoint("  $custom  "))
        assertTrue(LiveEndpoint.isValidCustomEndpoint(custom))
    }

    @Test
    fun uppercaseSchemeIsNormalized() {
        assertEquals(
            "wss://gateway.example.com/live",
            LiveEndpoint.resolveEndpoint("WSS://gateway.example.com/live")
        )
    }

    @Test
    fun insecureOrMalformedEndpointsFallBackSafely() {
        val invalid = listOf(
            "ws://gateway.example.com/live",
            "https://gateway.example.com/live",
            "wss://",
            "wss:///no-host",
            "wss://user:pass@gateway.example.com/live",
            "wss://gateway.example.com/live#fragment",
            "wss://gateway.example.com:99999/live",
            "not a url"
        )
        invalid.forEach { value ->
            assertEquals(value, LiveEndpoint.DEFAULT_ENDPOINT, LiveEndpoint.resolveEndpoint(value))
            assertFalse(value, LiveEndpoint.isValidCustomEndpoint(value))
        }
        assertNull(LiveEndpoint.normalizeCustomEndpoint("http://gateway.example.com"))
    }

    @Test
    fun buildUrlAppendsEncodedKeyAndPreservesExistingQuery() {
        val defaultUrl = LiveEndpoint.buildWebSocketUrl("", "test+key")
        assertEquals("${LiveEndpoint.DEFAULT_ENDPOINT}?key=test%2Bkey", defaultUrl)

        val customUrl = LiveEndpoint.buildWebSocketUrl(
            "wss://gateway.example.com/live?tenant=abc",
            "key123"
        )
        assertEquals("wss://gateway.example.com/live?tenant=abc&key=key123", customUrl)
    }
}
