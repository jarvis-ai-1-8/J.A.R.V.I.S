package com.jarvis.assistant.plugin.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 9: PKCE (RFC 7636) and `state` generation/validation.
 * Pure CPU tests — no network, no Android runtime.
 */
class McpOAuthPkceTest {

    @Test
    fun `rfc 7636 appendix b test vector for s256`() {
        // The published RFC 7636 §B test vector.
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            McpPkce.challengeS256(verifier)
        )
    }

    @Test
    fun `verifier is in the allowed length range and charset`() {
        repeat(50) {
            val verifier = McpPkce.createVerifier()
            assertTrue("length=${verifier.length}", verifier.length in 43..128)
            assertTrue(McpPkce.isValidVerifier(verifier))
        }
    }

    @Test
    fun `verifiers are unique across calls`() {
        val seen = (0 until 200).map { McpPkce.createVerifier() }.toSet()
        assertEquals(200, seen.size)
    }

    @Test
    fun `verifier rejects out of range length`() {
        assertFalse(McpPkce.isValidVerifier("a".repeat(42)))
        assertFalse(McpPkce.isValidVerifier("a".repeat(129)))
        assertFalse(McpPkce.isValidVerifier(""))
    }

    @Test
    fun `verifier rejects characters outside the unreserved set`() {
        assertFalse(McpPkce.isValidVerifier("a".repeat(42) + "+"))
        assertFalse(McpPkce.isValidVerifier("a".repeat(42) + "=")) // no base64 padding
        assertFalse(McpPkce.isValidVerifier("a".repeat(42) + " "))
        assertFalse(McpPkce.isValidVerifier("a".repeat(42) + "/"))
    }

    @Test
    fun `state is url safe, correctly sized and unique`() {
        repeat(100) {
            val state = McpPkce.createState()
            assertEquals(43, state.length)
            assertTrue(McpPkce.isValidVerifier(state))
        }
        val states = (0 until 200).map { McpPkce.createState() }.toSet()
        assertEquals(200, states.size)
    }

    @Test
    fun `challenge is deterministic for one verifier and different for another`() {
        val v = McpPkce.createVerifier()
        assertEquals(McpPkce.challengeS256(v), McpPkce.challengeS256(v))
        assertNotEquals(McpPkce.challengeS256(v), McpPkce.challengeS256(McpPkce.createVerifier()))
    }

    @Test
    fun `challenge is base64url without padding`() {
        val challenge = McpPkce.challengeS256("a".repeat(43))
        assertEquals(43, challenge.length)
        assertFalse(challenge.contains("="))
        assertFalse(challenge.contains("+"))
        assertFalse(challenge.contains("/"))
    }

    @Test
    fun `constant time equality accepts identical and rejects different strings`() {
        assertTrue(McpPkce.constantTimeEquals("abc123", "abc123"))
        assertFalse(McpPkce.constantTimeEquals("abc123", "abc124"))
        assertFalse(McpPkce.constantTimeEquals("abc123", "abc1234"))
        assertFalse(McpPkce.constantTimeEquals("", "abc123"))
        // Different length must fail before the byte loop.
        assertFalse(McpPkce.constantTimeEquals("short", "much-longer-value"))
    }
}
