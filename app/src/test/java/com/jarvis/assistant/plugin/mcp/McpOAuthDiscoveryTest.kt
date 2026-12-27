package com.jarvis.assistant.plugin.mcp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 9: RFC 9728 protected-resource metadata + RFC 8414 / OIDC authorization-server
 * discovery, using a deterministic fake HTTP port (no network).
 */
class McpOAuthDiscoveryTest {

    private val prmUrl = "https://mcp.example.com/.well-known/oauth-protected-resource/mcp"
    private val asUrl = "https://auth.example.com/.well-known/oauth-authorization-server"

    private val prmJson =
        """{"authorization_servers":["https://auth.example.com"],"resource":"https://mcp.example.com/mcp"}"""

    private fun metadataJson(
        issuer: String = "https://auth.example.com",
        authorize: String = "https://auth.example.com/authorize",
        token: String = "https://auth.example.com/token",
        register: String? = "https://auth.example.com/register",
        revoke: String? = "https://auth.example.com/revoke",
        pkce: String? = """["S256"]""",
        grants: String? = """["authorization_code","refresh_token"]"""
    ): String = buildString {
        append("""{"issuer":"$issuer","authorization_endpoint":"$authorize","token_endpoint":"$token"""")
        if (register != null) append(""","registration_endpoint":"$register"""")
        if (revoke != null) append(""","revocation_endpoint":"$revoke"""")
        if (pkce != null) append(""","code_challenge_methods_supported":$pkce""")
        if (grants != null) append(""","grant_types_supported":$grants""")
        append("}")
    }

    private suspend fun discover(http: FakeOAuthHttp, hint: String? = null): McpAuthorizationServerMetadata =
        McpOAuthDiscovery(http, testOAuthPolicy()).discover("https://mcp.example.com/mcp", hint)

    @Test
    fun `discovers authorization server from protected-resource metadata`() = runBlocking {
        val http = FakeOAuthHttp()
        http.respond(prmUrl, 200, prmJson)
        http.respond(asUrl, 200, metadataJson())

        val metadata = discover(http)

        assertEquals("https://auth.example.com", metadata.issuer)
        assertEquals("https://auth.example.com/authorize", metadata.authorizationEndpoint)
        assertEquals("https://auth.example.com/token", metadata.tokenEndpoint)
        assertEquals("https://auth.example.com/register", metadata.registrationEndpoint)
        assertEquals("https://auth.example.com/revoke", metadata.revocationEndpoint)
        assertTrue(metadata.codeChallengeMethodsSupported!!.contains("S256"))
        assertEquals(
            listOf(prmUrl, asUrl),
            http.gets
        )
    }

    @Test
    fun `uses the www-authenticate resource metadata hint when provided`() = runBlocking {
        val http = FakeOAuthHttp()
        val hinted = "https://custom.example.com/prm"
        http.respond(hinted, 200, prmJson)
        http.respond(asUrl, 200, metadataJson())

        discover(http, hint = hinted)

        assertEquals(hinted, http.gets.first())
        assertFalse(http.gets.contains(prmUrl))
    }

    @Test
    fun `falls back to the resource origin when no protected-resource metadata exists`() = runBlocking {
        val http = FakeOAuthHttp()
        val originAs = "https://mcp.example.com/.well-known/oauth-authorization-server"
        http.respond(originAs, 200, metadataJson(
            issuer = "https://mcp.example.com",
            authorize = "https://mcp.example.com/authorize",
            token = "https://mcp.example.com/token"
        ))

        val metadata = discover(http)

        assertEquals("https://mcp.example.com/authorize", metadata.authorizationEndpoint)
        assertEquals(listOf(prmUrl, originAs), http.gets)
    }

    @Test
    fun `falls back to openid configuration when authorization-server metadata is absent`() = runBlocking {
        val http = FakeOAuthHttp()
        http.respond(prmUrl, 200, prmJson)
        val oidc = "https://auth.example.com/.well-known/openid-configuration"
        http.respond(oidc, 200, metadataJson())

        val metadata = discover(http)

        assertEquals("https://auth.example.com/token", metadata.tokenEndpoint)
        assertEquals(listOf(prmUrl, asUrl, oidc), http.gets)
    }

    @Test
    fun `accepts metadata that does not advertise pkce methods at all`() = runBlocking {
        val http = FakeOAuthHttp()
        http.respond(prmUrl, 200, prmJson)
        http.respond(asUrl, 200, metadataJson(pkce = null))

        val metadata = discover(http)

        // The client still sends S256; absence of the field is not treated as refutation.
        assertNull(metadata.codeChallengeMethodsSupported)
    }

    @Test
    fun `rejects a provider that advertises pkce without S256`() = runBlocking {
        val http = FakeOAuthHttp()
        http.respond(prmUrl, 200, prmJson)
        http.respond(asUrl, 200, metadataJson(pkce = """["plain"]"""))

        val error = expectDiscoveryFailure { discover(http) }
        assertTrue(error.message!!.contains("S256"))
    }

    @Test
    fun `rejects an authorization server without the authorization_code grant`() = runBlocking {
        val http = FakeOAuthHttp()
        http.respond(prmUrl, 200, prmJson)
        http.respond(asUrl, 200, metadataJson(grants = """["client_credentials"]"""))

        val error = expectDiscoveryFailure { discover(http) }
        assertTrue(error.message!!.contains("authorization_code"))
    }

    @Test
    fun `rejects an issuer mismatch in the metadata document`() = runBlocking {
        val http = FakeOAuthHttp()
        http.respond(prmUrl, 200, prmJson)
        http.respond(asUrl, 200, metadataJson(issuer = "https://other.example.com"))

        val error = expectDiscoveryFailure { discover(http) }
        assertTrue(error.message!!.contains("does not match"))
    }

    @Test
    fun `rejects a metadata document whose endpoints are not https`() = runBlocking {
        val http = FakeOAuthHttp()
        http.respond(prmUrl, 200, prmJson)
        http.respond(asUrl, 200, metadataJson(token = "http://auth.example.com/token"))

        val error = expectDiscoveryFailure { discover(http) }
        assertTrue(error.message!!.contains("https"))
    }

    @Test
    fun `rejects a metadata document pointing at a private host`() = runBlocking {
        val http = FakeOAuthHttp()
        http.respond(prmUrl, 200, prmJson)
        http.respond(asUrl, 200, metadataJson(token = "https://10.0.0.5/token"))

        val error = expectDiscoveryFailure { discover(http) }
        assertTrue(error.message!!.contains("not allowed"))
    }

    @Test
    fun `rejects malformed json metadata`() = runBlocking {
        val http = FakeOAuthHttp()
        http.respond(prmUrl, 200, "not json at all")
        http.respond(asUrl, 200, metadataJson())

        val error = expectOAuthFailure { discover(http) }
        assertTrue(error.message!!.contains("not valid JSON"))
    }

    @Test
    fun `rejects malformed authorization server metadata json`() = runBlocking {
        val http = FakeOAuthHttp()
        http.respond(prmUrl, 200, prmJson)
        http.respond(asUrl, 200, "{nope")

        val error = expectOAuthFailure { discover(http) }
        assertTrue(error.message!!.contains("not valid JSON"))
    }

    @Test
    fun `reports an http failure fetching the metadata document`() = runBlocking {
        val http = FakeOAuthHttp()
        http.respond(prmUrl, 200, prmJson)
        http.respond(asUrl, 500, "boom")

        val error = expectDiscoveryFailure { discover(http) }
        assertTrue(error.message!!.contains("HTTP 500"))
    }

    @Test
    fun `tries the next authorization server when the first one fails`() = runBlocking {
        val http = FakeOAuthHttp()
        http.respond(
            prmUrl, 200,
            """{"authorization_servers":["https://bad.example.com","https://good.example.com"]}"""
        )
        http.respond("https://bad.example.com/.well-known/oauth-authorization-server", 200,
            metadataJson(issuer = "https://wrong.example.com"))
        http.respond("https://good.example.com/.well-known/oauth-authorization-server", 200,
            metadataJson(
                issuer = "https://good.example.com",
                authorize = "https://good.example.com/authorize",
                token = "https://good.example.com/token",
                register = null,
                revoke = null
            ))

        val metadata = discover(http)

        assertEquals("https://good.example.com/authorize", metadata.authorizationEndpoint)
        assertTrue(http.gets.contains("https://bad.example.com/.well-known/oauth-authorization-server"))
    }

    @Test
    fun `reports when no authorization server can be discovered at all`() = runBlocking {
        val http = FakeOAuthHttp()

        val error = expectDiscoveryFailure { discover(http) }
        assertTrue(error.message!!.contains("authorization server", ignoreCase = true))
        // Tried the resource's well-known document first, then the origin fallback.
        assertEquals(prmUrl, http.gets.first())
        assertTrue(http.gets.contains("https://mcp.example.com/.well-known/oauth-authorization-server"))
    }

    @Test
    fun `inserts well-known path before the issuer path per rfc 8414`() {
        val discovery = McpOAuthDiscovery(FakeOAuthHttp(), testOAuthPolicy())
        assertEquals(
            "https://auth.example.com/.well-known/oauth-authorization-server",
            discovery.insertWellKnown("https://auth.example.com", McpOAuthDiscovery.WELL_KNOWN_AUTHORIZATION_SERVER)
        )
        assertEquals(
            "https://auth.example.com/.well-known/oauth-authorization-server/tenant",
            discovery.insertWellKnown("https://auth.example.com/tenant", McpOAuthDiscovery.WELL_KNOWN_AUTHORIZATION_SERVER)
        )
        assertEquals(
            "https://mcp.example.com/.well-known/oauth-protected-resource/mcp/v1",
            discovery.protectedResourceMetadataUrl("https://mcp.example.com/mcp/v1")
        )
        assertEquals(
            "https://mcp.example.com/.well-known/oauth-protected-resource",
            discovery.protectedResourceMetadataUrl("https://mcp.example.com")
        )
    }

    @Test
    fun `manual configuration validates both endpoints and needs no discovery`() = runBlocking {
        val discovery = McpOAuthDiscovery(FakeOAuthHttp(), testOAuthPolicy())
        val metadata = discovery.fromManualConfig(
            issuer = "https://auth.example.com",
            authorizationEndpoint = "https://auth.example.com/authorize",
            tokenEndpoint = "https://auth.example.com/token"
        )
        assertEquals("https://auth.example.com/authorize", metadata.authorizationEndpoint)
        assertNull(metadata.registrationEndpoint)

        // A manual http endpoint is refused (no https downgrade).
        try {
            discovery.fromManualConfig(
                issuer = "https://auth.example.com",
                authorizationEndpoint = "http://auth.example.com/authorize",
                tokenEndpoint = "https://auth.example.com/token"
            )
            throw AssertionError("Expected http endpoint to be rejected")
        } catch (e: McpSecurityException) {
            assertTrue(e.message!!.contains("https"))
        }
    }

    private suspend fun expectDiscoveryFailure(block: suspend () -> Unit): McpOAuthDiscoveryException {
        try {
            block()
        } catch (e: McpOAuthDiscoveryException) {
            return e
        } catch (e: McpOAuthMetadataException) {
            throw AssertionError("Expected discovery exception, got metadata exception: ${e.message}")
        }
        throw AssertionError("Expected discovery to fail")
    }

    private suspend fun expectOAuthFailure(block: suspend () -> Unit): McpOAuthException {
        try {
            block()
        } catch (e: McpOAuthException) {
            return e
        }
        throw AssertionError("Expected an OAuth failure")
    }
}
