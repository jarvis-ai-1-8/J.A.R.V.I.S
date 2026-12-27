package com.jarvis.assistant.plugin.mcp

import com.jarvis.assistant.plugin.github.InMemoryTokenStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 9: authorization-code exchange, token responses, expiry, refresh rotation,
 * safe refresh failure, disconnect/revocation and encrypted token vault behavior.
 * All deterministic — deterministic fake HTTP port and injected clock, no Android runtime.
 */
class McpOAuthTokenFlowTest {

    private val tokenUrl = "https://auth.example.com/token"
    private val revokeUrl = "https://auth.example.com/revoke"
    private val resource = "https://mcp.example.com/mcp"
    private val nowMs = 1_000_000_000_000L // fixed clock

    private val metadata = McpAuthorizationServerMetadata(
        issuer = "https://auth.example.com",
        authorizationEndpoint = "https://auth.example.com/authorize",
        tokenEndpoint = tokenUrl,
        revocationEndpoint = revokeUrl
    )

    private val http = FakeOAuthHttp()
    private val client = McpOAuthClient(http, testOAuthPolicy(), now = { nowMs })

    private fun secrets() = McpSecretStore(InMemoryTokenStore())

    private fun vault(secrets: McpSecretStore, clock: () -> Long = { nowMs }) =
        McpOAuthTokenVault(secrets, now = clock)

    private fun tokenSet(
        access: String = "at-1",
        refresh: String? = "rt-1",
        expiresAtMs: Long? = nowMs + 3_600_000L,
        tokenEndpoint: String = tokenUrl,
        revocationEndpoint: String? = revokeUrl
    ) = McpOAuthTokenSet(
        accessToken = access,
        refreshToken = refresh,
        expiresAtMs = expiresAtMs,
        clientId = "client-1",
        tokenEndpoint = tokenEndpoint,
        revocationEndpoint = revocationEndpoint,
        resource = resource,
        authorizationServer = "https://auth.example.com"
    )

    // ---------------------------------------------------------- code exchange

    @Test
    fun `exchange code posts the authorization_code grant with pkce verifier and resource`() = runBlocking {
        val verifier = McpPkce.createVerifier()
        http.respond(tokenUrl, 200, """
            {"access_token":"at-1","token_type":"Bearer","expires_in":3600,
             "refresh_token":"rt-1","scope":"mcp:tools"}
        """.trimIndent())

        val tokens = client.exchangeCode(metadata, "client-1", "code-1", verifier, resource)

        assertEquals(1, http.posts.size)
        val post = http.posts.single()
        assertEquals(tokenUrl, post.url)
        assertEquals("authorization_code", post.form["grant_type"])
        assertEquals("code-1", post.form["code"])
        assertEquals(McpOAuthClient.REDIRECT_URI, post.form["redirect_uri"])
        assertEquals("client-1", post.form["client_id"])
        assertEquals(verifier, post.form["code_verifier"])
        assertEquals(resource, post.form["resource"])
        assertFalse("a public client must never send a client_secret", post.form.containsKey("client_secret"))

        assertEquals("at-1", tokens.accessToken)
        assertEquals("rt-1", tokens.refreshToken)
        assertEquals(nowMs + 3_600_000L, tokens.expiresAtMs)
        assertEquals("Bearer", tokens.tokenType)
        assertEquals("client-1", tokens.clientId)
        assertEquals(tokenUrl, tokens.tokenEndpoint)
        assertEquals(revokeUrl, tokens.revocationEndpoint)
        assertEquals(resource, tokens.resource)
        assertEquals("mcp:tools", tokens.scope)
    }

    @Test
    fun `exchange code rejects an invalid pkce verifier before any network call`() = runBlocking {
        try {
            client.exchangeCode(metadata, "client-1", "code-1", "too-short", resource)
            throw AssertionError("Expected invalid verifier to fail")
        } catch (e: McpOAuthTokenException) {
            assertTrue(e.message!!.contains("verifier"))
        }
        assertTrue(http.posts.isEmpty())
    }

    @Test
    fun `exchange code rejects a non bearer token type`() = runBlocking {
        http.respond(tokenUrl, 200, """{"access_token":"at-1","token_type":"mac"}""")
        try {
            client.exchangeCode(metadata, "client-1", "code-1", McpPkce.createVerifier(), resource)
            throw AssertionError("Expected non-Bearer token type to fail")
        } catch (e: McpOAuthTokenException) {
            assertTrue(e.message!!.contains("token type"))
        }
    }

    @Test
    fun `exchange code maps invalid_grant to an invalidated authorization exception`() = runBlocking {
        http.respond(tokenUrl, 400, """{"error":"invalid_grant","error_description":"code expired"}""")
        try {
            client.exchangeCode(metadata, "client-1", "code-1", McpPkce.createVerifier(), resource)
            throw AssertionError("Expected invalid_grant to fail")
        } catch (e: McpOAuthAuthorizationInvalidedException) {
            assertTrue(e.message!!.contains("invalid_grant"))
        }
    }

    @Test
    fun `token error message redacts any secret-looking value from the provider`() = runBlocking {
        http.respond(tokenUrl, 500, """
            {"error":"server_error","error_description":"upstream said Bearer supersecret42"}
        """.trimIndent())
        try {
            client.exchangeCode(metadata, "client-1", "code-1", McpPkce.createVerifier(), resource)
            throw AssertionError("Expected server error")
        } catch (e: McpOAuthTokenException) {
            assertFalse(e.message!!.contains("supersecret42"))
            assertTrue(e.message!!.contains("server_error"))
        }
    }

    @Test
    fun `exchange code rejects a non json token response`() = runBlocking {
        http.respond(tokenUrl, 200, "this is not json")
        try {
            client.exchangeCode(metadata, "client-1", "code-1", McpPkce.createVerifier(), resource)
            throw AssertionError("Expected invalid JSON to fail")
        } catch (e: McpOAuthTokenException) {
            assertTrue(e.message!!.contains("not valid JSON"))
        }
    }

    @Test
    fun `exchange code rejects a response without access_token`() = runBlocking {
        http.respond(tokenUrl, 200, """{"token_type":"Bearer","expires_in":60}""")
        try {
            client.exchangeCode(metadata, "client-1", "code-1", McpPkce.createVerifier(), resource)
            throw AssertionError("Expected missing access_token to fail")
        } catch (e: McpOAuthTokenException) {
            assertTrue(e.message!!.contains("access_token"))
        }
    }

    @Test
    fun `expires_at epoch seconds is honored`() = runBlocking {
        http.respond(tokenUrl, 200, """{"access_token":"at-1","expires_at":1003600}""")
        val tokens = client.exchangeCode(metadata, "client-1", "code-1", McpPkce.createVerifier(), resource)
        assertEquals(1_003_600_000L, tokens.expiresAtMs)
    }

    @Test
    fun `absurd expires_in is ignored rather than trusted`() = runBlocking {
        http.respond(tokenUrl, 200, """{"access_token":"at-1","expires_in":999999999999}""")
        val tokens = client.exchangeCode(metadata, "client-1", "code-1", McpPkce.createVerifier(), resource)
        assertNull(tokens.expiresAtMs)
    }

    @Test
    fun `a token response without expiry yields no expiry`() = runBlocking {
        http.respond(tokenUrl, 200, """{"access_token":"at-1"}""")
        val tokens = client.exchangeCode(metadata, "client-1", "code-1", McpPkce.createVerifier(), resource)
        assertNull(tokens.expiresAtMs)
        assertEquals("Bearer", tokens.tokenType)
    }

    // ---------------------------------------------------------- refresh & rotation

    @Test
    fun `refresh sends the refresh_token grant and reports rotation when a new refresh token arrives`() = runBlocking {
        http.respond(tokenUrl, 200, """
            {"access_token":"at-2","refresh_token":"rt-2","token_type":"Bearer","expires_in":7200}
        """.trimIndent())

        val (tokens, rotated) = client.refresh(tokenUrl, "client-1", "rt-1", resource)

        val post = http.posts.single()
        assertEquals("refresh_token", post.form["grant_type"])
        assertEquals("rt-1", post.form["refresh_token"])
        assertEquals("client-1", post.form["client_id"])
        assertEquals(resource, post.form["resource"])
        assertFalse(post.form.containsKey("client_secret"))

        assertTrue(rotated)
        assertEquals("at-2", tokens.accessToken)
        assertEquals("rt-2", tokens.refreshToken)
        assertEquals(nowMs + 7_200_000L, tokens.expiresAtMs)
    }

    @Test
    fun `refresh keeps the previous refresh token when the server does not rotate it`() = runBlocking {
        http.respond(tokenUrl, 200, """{"access_token":"at-2","token_type":"Bearer","expires_in":7200}""")

        val (tokens, rotated) = client.refresh(tokenUrl, "client-1", "rt-1", resource)

        assertFalse(rotated)
        assertEquals("at-2", tokens.accessToken)
        assertEquals("rt-1", tokens.refreshToken)
    }

    @Test
    fun `refresh invalid_grant surfaces an invalidated authorization`() = runBlocking {
        http.respond(tokenUrl, 400, """{"error":"invalid_grant","error_description":"refresh revoked"}""")
        try {
            client.refresh(tokenUrl, "client-1", "rt-1", resource)
            throw AssertionError("Expected invalid_grant to fail")
        } catch (e: McpOAuthAuthorizationInvalidedException) {
            assertTrue(e.message!!.contains("invalid_grant"))
        }
    }

    // ---------------------------------------------------------- expiry & status

    @Test
    fun `vault round trips tokens and treats corrupt payloads as no authorization`() {
        val store = secrets()
        val v = vault(store)
        assertNull(v.load("s1"))

        v.save("s1", tokenSet())
        assertEquals("at-1", v.load("s1")!!.accessToken)

        // Corrupt payload is not a crash: treated as "not authorized".
        store.putOAuthTokens("s1", "{corrupt")
        assertNull(v.load("s1"))

        // Missing access token payload is also not usable.
        store.putOAuthTokens("s1", """{"tokenEndpoint":"$tokenUrl"}""")
        assertNull(v.load("s1"))
    }

    @Test
    fun `expiry respects the 60 second skew`() {
        val store = secrets()
        val v = vault(store)
        val expiresAt = nowMs + 3_600_000L
        // 61s before expiry: still usable.
        assertFalse(vault(store) { expiresAt - 61_000L }.isExpired(tokenSet(expiresAtMs = expiresAt)))
        // exactly 60s before expiry: treated as expired (refresh skew).
        assertTrue(vault(store) { expiresAt - 60_000L }.isExpired(tokenSet(expiresAtMs = expiresAt)))
        // no expiry reported: never treated as expired.
        assertFalse(v.isExpired(tokenSet(expiresAtMs = null)))
    }

    @Test
    fun `status reports none active refreshable and hard expired`() {
        val store = secrets()
        val v = vault(store)
        val id = "s1"

        assertEquals(McpOAuthStatusKind.NONE, v.status(id).kind)

        v.save(id, tokenSet(expiresAtMs = nowMs + 3_600_000L))
        val active = v.status(id)
        assertEquals(McpOAuthStatusKind.ACTIVE, active.kind)
        assertEquals(nowMs + 3_600_000L, active.expiresAtMs)

        // Expired but a refresh token exists.
        v.save(id, tokenSet(expiresAtMs = nowMs - 1_000L, refresh = "rt-1"))
        assertEquals(McpOAuthStatusKind.EXPIRED_REFRESHABLE, v.status(id).kind)

        // Expired with no refresh token: the user must authorize again.
        v.save(id, tokenSet(expiresAtMs = nowMs - 1_000L, refresh = null))
        assertEquals(McpOAuthStatusKind.EXPIRED, v.status(id).kind)
    }

    // ---------------------------------------------------------- handle: per-request token

    @Test
    fun `handle returns the stored access token without refresh while valid`() = runBlocking {
        val store = secrets()
        val v = vault(store)
        v.save("s1", tokenSet(expiresAtMs = nowMs + 3_600_000L))
        val handle = McpOAuthHandle("s1", store, client, v)

        assertEquals("at-1", handle.validAccessToken())
        assertTrue(http.posts.isEmpty())
    }

    @Test
    fun `handle refreshes an expired token and persists rotated refresh token`() = runBlocking {
        val store = secrets()
        val v = vault(store)
        v.save("s1", tokenSet(expiresAtMs = nowMs - 1_000L, refresh = "rt-1"))
        val handle = McpOAuthHandle("s1", store, client, v)
        http.respond(tokenUrl, 200, """
            {"access_token":"at-2","refresh_token":"rt-2","token_type":"Bearer","expires_in":3600}
        """.trimIndent())

        assertEquals("at-2", handle.validAccessToken())

        val saved = v.load("s1")!!
        assertEquals("at-2", saved.accessToken)
        assertEquals("rt-2", saved.refreshToken)
        assertEquals(nowMs + 3_600_000L, saved.expiresAtMs)
        assertEquals("client-1", saved.clientId)
        assertEquals(resource, saved.resource)
        assertEquals(McpOAuthStatusKind.ACTIVE, handle.status().kind)
    }

    @Test
    fun `handle clears credentials and returns null when refresh reports invalid_grant`() = runBlocking {
        val store = secrets()
        val v = vault(store)
        v.save("s1", tokenSet(expiresAtMs = nowMs - 1_000L, refresh = "rt-dead"))
        val handle = McpOAuthHandle("s1", store, client, v)
        http.respond(tokenUrl, 400, """{"error":"invalid_grant"}""")

        assertNull(handle.validAccessToken())
        assertNull(v.load("s1"))
        assertEquals(McpOAuthStatusKind.NONE, handle.status().kind)
    }

    @Test
    fun `handle keeps credentials and falls back to the existing token on transient refresh failure`() = runBlocking {
        val store = secrets()
        val v = vault(store)
        v.save("s1", tokenSet(access = "at-old", expiresAtMs = nowMs - 1_000L, refresh = "rt-1"))
        val handle = McpOAuthHandle("s1", store, client, v)
        http.respond(tokenUrl, 500, """{"error":"server_error"}""")

        assertEquals("at-old", handle.validAccessToken())
        assertNotNull(v.load("s1"))
        assertEquals("rt-1", v.load("s1")!!.refreshToken)
    }

    @Test
    fun `handle returns null when expired without a refresh token or without tokens`() = runBlocking {
        val store = secrets()
        val v = vault(store)
        assertNull(McpOAuthHandle("s1", store, client, v).validAccessToken())

        v.save("s1", tokenSet(expiresAtMs = nowMs - 1_000L, refresh = null))
        assertNull(McpOAuthHandle("s1", store, client, v).validAccessToken())
        assertTrue(http.posts.isEmpty())

        // Expired but with no recorded expiry time: no refresh needed.
        v.save("s1", tokenSet(expiresAtMs = null, refresh = null))
        assertEquals("at-1", McpOAuthHandle("s1", store, client, v).validAccessToken())
    }

    // ---------------------------------------------------------- disconnect & revocation

    @Test
    fun `disconnect revokes the refresh token then deletes local credentials`() = runBlocking {
        val store = secrets()
        val v = vault(store)
        v.save("s1", tokenSet(refresh = "rt-1"))
        val handle = McpOAuthHandle("s1", store, client, v)
        http.respond(revokeUrl, 200, "")

        val outcome = handle.disconnect()

        assertEquals("disconnected (revoked)", outcome)
        val post = http.posts.single()
        assertEquals(revokeUrl, post.url)
        assertEquals("rt-1", post.form["token"])
        assertEquals("refresh_token", post.form["token_type_hint"])
        assertEquals("client-1", post.form["client_id"])
        assertNull(v.load("s1"))
    }

    @Test
    fun `disconnect without a revocation endpoint still deletes credentials`() = runBlocking {
        val store = secrets()
        val v = vault(store)
        v.save("s1", tokenSet(revocationEndpoint = null))
        val handle = McpOAuthHandle("s1", store, client, v)

        assertEquals("disconnected", handle.disconnect())
        assertTrue(http.posts.isEmpty())
        assertNull(v.load("s1"))
    }

    @Test
    fun `disconnect reports revocation failure but still deletes credentials`() = runBlocking {
        val store = secrets()
        val v = vault(store)
        v.save("s1", tokenSet(refresh = "rt-1"))
        val handle = McpOAuthHandle("s1", store, client, v)
        http.respond(revokeUrl, 503, "down")

        val outcome = handle.disconnect()

        assertTrue(outcome.startsWith("disconnected (revocation failed"))
        assertNull(v.load("s1"))
    }

    @Test
    fun `disconnect without stored credentials is a clean no-op`() = runBlocking {
        val store = secrets()
        val handle = McpOAuthHandle("s1", store, client, vault(store))
        assertEquals("disconnected", handle.disconnect())
        assertTrue(http.posts.isEmpty())
    }

    @Test
    fun `revoke uses the access token when there is no refresh token`() = runBlocking {
        val store = secrets()
        val v = vault(store)
        v.save("s1", tokenSet(refresh = null))
        http.respond(revokeUrl, 200, "")

        McpOAuthHandle("s1", store, client, v).disconnect()

        val post = http.posts.single()
        assertEquals("at-1", post.form["token"])
        assertEquals("access_token", post.form["token_type_hint"])
    }
}
