package com.jarvis.assistant.plugin.mcp

import com.jarvis.assistant.plugin.github.InMemoryTokenStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 9: OAuth server configuration persistence and secret isolation.
 *
 * Non-secret OAuth metadata (public client id, endpoints, scopes) is stored in the
 * server metadata store; tokens live only in the encrypted token store and never appear
 * in the metadata JSON.
 */
class McpOAuthServerConfigTest {

    private fun newStore(): Pair<McpServerStore, McpSecretStore> {
        val secrets = McpSecretStore(InMemoryTokenStore())
        val store = McpServerStore(
            metadataStore = InMemoryMcpServerMetadataStore(),
            secretStore = secrets
        )
        return store to secrets
    }

    private fun oauthDefinition(id: String = "11111111-1111-1111-1111-111111111111") = McpServerDefinition(
        id = id,
        name = "OAuth Server",
        endpoint = "https://mcp.example.com/mcp",
        auth = McpAuthConfig(
            type = McpAuthType.OAUTH,
            oauthClientId = "public-client-1",
            oauthAuthorizationUrl = "https://auth.example.com/authorize",
            oauthTokenUrl = "https://auth.example.com/token",
            oauthScopes = "mcp:tools mcp:read"
        )
    )

    @Test
    fun `oauth metadata survives a store round trip`() {
        val (store, _) = newStore()
        val result = store.upsert(oauthDefinition())
        assertTrue(result.isSuccess)

        val reloaded = store.get("11111111-1111-1111-1111-111111111111")
        assertNotNull(reloaded)
        assertEquals(McpAuthType.OAUTH, reloaded!!.auth.type)
        assertEquals("public-client-1", reloaded.auth.oauthClientId)
        assertEquals("https://auth.example.com/authorize", reloaded.auth.oauthAuthorizationUrl)
        assertEquals("https://auth.example.com/token", reloaded.auth.oauthTokenUrl)
        assertEquals("mcp:tools mcp:read", reloaded.auth.oauthScopes)
    }

    @Test
    fun `oauth metadata does not store tokens in the metadata store`() {
        val metadataStore = InMemoryMcpServerMetadataStore()
        val secrets = McpSecretStore(InMemoryTokenStore())
        val store = McpServerStore(metadataStore, secrets)
        store.upsert(oauthDefinition())

        val vault = McpOAuthTokenVault(secrets)
        vault.save(
            "11111111-1111-1111-1111-111111111111",
            McpOAuthTokenSet(
                accessToken = "ACCESS-TOKEN-SECRET",
                refreshToken = "REFRESH-TOKEN-SECRET",
                clientId = "public-client-1",
                tokenEndpoint = "https://auth.example.com/token",
                resource = "https://mcp.example.com/mcp"
            )
        )

        val metadataJson = metadataStore.read().orEmpty()
        assertFalse(metadataJson.contains("ACCESS-TOKEN-SECRET"))
        assertFalse(metadataJson.contains("REFRESH-TOKEN-SECRET"))
        // Tokens are readable only through the (encrypted) secret store.
        assertEquals("ACCESS-TOKEN-SECRET", vault.load("11111111-1111-1111-1111-111111111111")!!.accessToken)
    }

    @Test
    fun `deleting a server also clears its stored oauth tokens`() {
        val (store, secrets) = newStore()
        store.upsert(oauthDefinition())
        val vault = McpOAuthTokenVault(secrets)
        vault.save(
            "11111111-1111-1111-1111-111111111111",
            McpOAuthTokenSet(
                accessToken = "at",
                refreshToken = "rt",
                clientId = "public-client-1",
                tokenEndpoint = "https://auth.example.com/token",
                resource = "https://mcp.example.com/mcp"
            )
        )

        assertTrue(store.delete("11111111-1111-1111-1111-111111111111"))
        assertNull(vault.load("11111111-1111-1111-1111-111111111111"))
        assertNull(secrets.getOAuthTokens("11111111-1111-1111-1111-111111111111"))
    }

    @Test
    fun `existing servers without oauth fields still load (backward compatible)`() {
        val metadataStore = InMemoryMcpServerMetadataStore(
            // Schema v1 record written before Phase 9: no oauth* keys at all.
            """
            {"schemaVersion":1,"servers":[{
              "id":"22222222-2222-2222-2222-222222222222",
              "name":"Legacy Server",
              "transport":"STREAMABLE_HTTP",
              "endpoint":"https://legacy.example.com/mcp",
              "enabled":true,
              "authType":"NONE",
              "headers":[],
              "environment":[],
              "command":null,
              "args":[],
              "timeoutMs":30000,
              "allowLocalhostHttp":false,
              "createdAtMs":1,
              "updatedAtMs":1
            }]}
            """.trimIndent()
        )
        val store = McpServerStore(metadataStore, McpSecretStore(InMemoryTokenStore()))

        val legacy = store.get("22222222-2222-2222-2222-222222222222")
        assertNotNull(legacy)
        assertEquals("Legacy Server", legacy!!.name)
        assertEquals(McpAuthType.NONE, legacy.auth.type)
        assertNull(legacy.auth.oauthClientId)
        assertNull(legacy.auth.oauthAuthorizationUrl)
        assertNull(legacy.auth.oauthTokenUrl)
        assertNull(legacy.auth.oauthScopes)
    }
}
