package com.jarvis.assistant.plugin.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 9: authorization request construction and redirect-callback validation.
 * Deterministic — no network, no browser, no Android runtime.
 */
class McpOAuthClientTest {

    private val policy = testOAuthPolicy()
    private val client = McpOAuthClient(FakeOAuthHttp(), policy)

    private val metadata = McpAuthorizationServerMetadata(
        issuer = "https://auth.example.com",
        authorizationEndpoint = "https://auth.example.com/authorize",
        tokenEndpoint = "https://auth.example.com/token"
    )

    // ---------------------------------------------------------- authorization request

    @Test
    fun `authorization request carries every oauth 21 required parameter`() {
        val url = client.buildAuthorizationRequest(
            metadata = metadata,
            clientId = "client-123",
            resource = "https://mcp.example.com/mcp",
            scopes = listOf("mcp:tools"),
            state = "state-abc",
            codeChallenge = "challenge-xyz"
        )
        assertTrue(url.startsWith("https://auth.example.com/authorize?"))
        assertTrue(url.contains("response_type=code"))
        assertTrue(url.contains("client_id=client-123"))
        assertTrue(url.contains("redirect_uri=" + java.net.URLEncoder.encode(McpOAuthClient.REDIRECT_URI, "UTF-8")))
        assertTrue(url.contains("state=state-abc"))
        assertTrue(url.contains("code_challenge=challenge-xyz"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("resource=https%3A%2F%2Fmcp.example.com%2Fmcp"))
        assertTrue(url.contains("scope=mcp%3Atools"))
        // No secret of any kind is ever placed in the browser URL.
        assertFalse(url.contains("client_secret"))
        assertFalse(url.contains("code_verifier"))
    }

    @Test
    fun `authorization request omits scope when none are configured`() {
        val url = client.buildAuthorizationRequest(
            metadata = metadata,
            clientId = "c",
            resource = "https://mcp.example.com/mcp",
            scopes = emptyList(),
            state = "s",
            codeChallenge = "k"
        )
        assertFalse(url.contains("scope="))
    }

    @Test
    fun `authorization request rejects blank client id and blank state`() {
        val blocked = assertThrowsMessage(McpOAuthMetadataException::class.java) {
            client.buildAuthorizationRequest(metadata, "  ", "https://r/", listOf(), "s", "k")
        }
        assertTrue(blocked.message!!.contains("client id"))
        assertThrowsMessage(McpOAuthMetadataException::class.java) {
            client.buildAuthorizationRequest(metadata, "c", "https://r/", listOf(), "", "k")
        }
        assertThrowsMessage(McpOAuthMetadataException::class.java) {
            client.buildAuthorizationRequest(metadata, "c", "https://r/", listOf(), "x".repeat(600), "k")
        }
    }

    @Test
    fun `authorization request refuses a non https authorization endpoint`() {
        val insecure = metadata.copy(authorizationEndpoint = "http://auth.example.com/authorize")
        assertThrowsMessage(McpSecurityException::class.java) {
            client.buildAuthorizationRequest(insecure, "c", "https://r/", listOf(), "s", "k")
        }
    }

    // ---------------------------------------------------------- redirect callback

    @Test
    fun `valid callback with matching state succeeds`() {
        val result = client.parseCallback(
            "jarvismcp://oauth/callback?code=abc123&state=st",
            expectedState = "st"
        )
        assertEquals(McpOAuthCallbackResult.Success("abc123"), result)
    }

    @Test
    fun `percent encoded code is decoded`() {
        val result = client.parseCallback(
            "jarvismcp://oauth/callback?code=a%2Bb%2Fc&state=st",
            expectedState = "st"
        )
        assertEquals(McpOAuthCallbackResult.Success("a+b/c"), result)
    }

    @Test
    fun `state mismatch is rejected`() {
        val result = client.parseCallback(
            "jarvismcp://oauth/callback?code=abc&state=evil",
            expectedState = "expected"
        )
        assertTrue(result is McpOAuthCallbackResult.Rejected)
        assertTrue((result as McpOAuthCallbackResult.Rejected).reason.contains("state"))
    }

    @Test
    fun `missing state is rejected`() {
        val result = client.parseCallback("jarvismcp://oauth/callback?code=abc", expectedState = "st")
        assertTrue(result is McpOAuthCallbackResult.Rejected)
    }

    @Test
    fun `callback with a different scheme is rejected`() {
        val result = client.parseCallback(
            "https://evil.example.com/oauth/callback?code=abc&state=st",
            expectedState = "st"
        )
        assertTrue(result is McpOAuthCallbackResult.Rejected)
    }

    @Test
    fun `callback with a different host is rejected`() {
        val result = client.parseCallback(
            "jarvismcp://evil/callback?code=abc&state=st",
            expectedState = "st"
        )
        assertTrue(result is McpOAuthCallbackResult.Rejected)
    }

    @Test
    fun `callback with a different path is rejected`() {
        val result = client.parseCallback(
            "jarvismcp://oauth/other?code=abc&state=st",
            expectedState = "st"
        )
        assertTrue(result is McpOAuthCallbackResult.Rejected)
    }

    @Test
    fun `callback with a port mismatch is rejected`() {
        val result = client.parseCallback(
            "jarvismcp://oauth:443/callback?code=abc&state=st",
            expectedState = "st"
        )
        assertTrue(result is McpOAuthCallbackResult.Rejected)
    }

    @Test
    fun `callback carrying a fragment is rejected`() {
        val result = client.parseCallback(
            "jarvismcp://oauth/callback?code=abc&state=st#frag",
            expectedState = "st"
        )
        assertTrue(result is McpOAuthCallbackResult.Rejected)
    }

    @Test
    fun `provider error with valid state is denied not accepted`() {
        val result = client.parseCallback(
            "jarvismcp://oauth/callback?error=access_denied&error_description=User+declined&state=st",
            expectedState = "st"
        )
        assertTrue(result is McpOAuthCallbackResult.Denied)
        result as McpOAuthCallbackResult.Denied
        assertEquals("access_denied", result.error)
        assertEquals("User declined", result.description)
    }

    @Test
    fun `provider error with a forged state is rejected before it is honoured`() {
        val result = client.parseCallback(
            "jarvismcp://oauth/callback?error=access_denied&state=evil",
            expectedState = "st"
        )
        assertTrue(result is McpOAuthCallbackResult.Rejected)
    }

    @Test
    fun `callback without a code and without an error is rejected`() {
        val result = client.parseCallback("jarvismcp://oauth/callback?state=st", expectedState = "st")
        assertTrue(result is McpOAuthCallbackResult.Rejected)
    }

    @Test
    fun `absurdly long authorization code is rejected`() {
        val result = client.parseCallback(
            "jarvismcp://oauth/callback?code=" + "a".repeat(5000) + "&state=st",
            expectedState = "st"
        )
        assertTrue(result is McpOAuthCallbackResult.Rejected)
    }

    @Test
    fun `absurdly long state is rejected without a constant time compare`() {
        val result = client.parseCallback(
            "jarvismcp://oauth/callback?code=abc&state=" + "s".repeat(600),
            expectedState = "st"
        )
        assertTrue(result is McpOAuthCallbackResult.Rejected)
    }

    @Test
    fun `malformed callback uri is rejected`() {
        val result = client.parseCallback("not a uri at all", expectedState = "st")
        assertTrue(result is McpOAuthCallbackResult.Rejected)
    }

    @Test
    fun `callback without any query is rejected`() {
        val result = client.parseCallback("jarvismcp://oauth/callback", expectedState = "st")
        assertTrue(result is McpOAuthCallbackResult.Rejected)
    }

    // ---------------------------------------------------------- helpers

    private fun <T : Throwable> assertThrowsMessage(type: Class<T>, block: () -> Unit): T {
        try {
            block()
        } catch (t: Throwable) {
            if (!type.isInstance(t)) throw AssertionError("Expected ${type.simpleName}, got $t")
            @Suppress("UNCHECKED_CAST")
            return t as T
        }
        throw AssertionError("Expected ${type.simpleName} to be thrown.")
    }
}
