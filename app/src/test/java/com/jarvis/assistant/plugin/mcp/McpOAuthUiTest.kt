package com.jarvis.assistant.plugin.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 9: OAuth status text shown in Plugin Center. Pure string logic — no tokens can
 * ever appear in the output because the function only receives a status code and expiry.
 */
class McpOAuthUiTest {

    private val now = 1_000_000_000_000L

    @Test
    fun `none shows not authorized`() {
        val text = McpOAuthUi.statusText(McpOAuthStatus(McpOAuthStatusKind.NONE), now)
        assertEquals("Not authorized — connect to grant access", text)
    }

    @Test
    fun `active with no expiry shows that the server reported none`() {
        val text = McpOAuthUi.statusText(McpOAuthStatus(McpOAuthStatusKind.ACTIVE, null), now)
        assertEquals("Authorized — no expiry reported by the server", text)
    }

    @Test
    fun `active with a comfortable remaining lifetime formats the duration`() {
        val text = McpOAuthUi.statusText(
            McpOAuthStatus(McpOAuthStatusKind.ACTIVE, now + 45 * 60_000L),
            now
        )
        assertEquals("Authorized — expires in 45 min", text)
    }

    @Test
    fun `active about to expire says it will refresh automatically`() {
        val text = McpOAuthUi.statusText(
            McpOAuthStatus(McpOAuthStatusKind.ACTIVE, now + 30_000L),
            now
        )
        assertEquals("Authorized — expires soon, will refresh automatically", text)
    }

    @Test
    fun `refreshable expiry shows transparent refresh`() {
        val text = McpOAuthUi.statusText(
            McpOAuthStatus(McpOAuthStatusKind.EXPIRED_REFRESHABLE, now - 1_000L),
            now
        )
        assertEquals("Authorization expired — will refresh automatically on next use", text)
    }

    @Test
    fun `hard expiry asks the user to re-authorize`() {
        val text = McpOAuthUi.statusText(
            McpOAuthStatus(McpOAuthStatusKind.EXPIRED, now - 1_000L),
            now
        )
        assertEquals("Authorization expired — connect to re-authorize", text)
    }

    @Test
    fun `duration formatting covers seconds minutes hours and days`() {
        assertEquals("0s", McpOAuthUi.formatDuration(-5_000L))
        assertEquals("45s", McpOAuthUi.formatDuration(45_000L))
        assertEquals("1 min", McpOAuthUi.formatDuration(60_000L))
        assertEquals("2 h", McpOAuthUi.formatDuration(2 * 3_600_000L))
        assertEquals("3 d", McpOAuthUi.formatDuration(3 * 86_400_000L))
    }

    @Test
    fun `status text never contains a token-like substring`() {
        val outputs = listOf(
            McpOAuthStatus(McpOAuthStatusKind.NONE),
            McpOAuthStatus(McpOAuthStatusKind.ACTIVE, null),
            McpOAuthStatus(McpOAuthStatusKind.ACTIVE, now + 120_000L),
            McpOAuthStatus(McpOAuthStatusKind.EXPIRED_REFRESHABLE, now),
            McpOAuthStatus(McpOAuthStatusKind.EXPIRED, now)
        ).map { McpOAuthUi.statusText(it, now) }
        for (text in outputs) {
            assertTrue(text.isNotBlank())
            assertFalse(text.contains("Bearer"))
            assertFalse(text.contains("eyJ")) // JWT prefix
            assertFalse(text.contains("token="))
        }
    }
}
