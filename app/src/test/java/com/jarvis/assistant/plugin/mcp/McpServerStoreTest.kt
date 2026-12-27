package com.jarvis.assistant.plugin.mcp

import com.jarvis.assistant.plugin.github.InMemoryTokenStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class McpServerStoreTest {

    @Test
    fun upsertListGetAndDeleteRoundTrip() {
        val metadata = InMemoryMcpServerMetadataStore()
        val secrets = InMemoryTokenStore()
        val store = McpServerStore(metadata, McpSecretStore(secrets), now = { 1000L })

        val def = McpServerDefinition(
            id = UUID.randomUUID().toString(),
            name = "Server A",
            endpoint = "https://mcp.example.com/mcp",
            auth = McpAuthConfig(type = McpAuthType.BEARER_TOKEN, bearerToken = "secret-token"),
            headers = listOf(
                McpHeader("X-Client", "jarvis", secret = false),
                McpHeader("X-Api-Key", "top-secret", secret = true)
            ),
            environment = listOf(McpEnvVar("SAFE", "1", secret = false), McpEnvVar("TOKEN", "env-secret", secret = true))
        )

        val saved = store.upsert(def).getOrThrow()
        assertEquals("Server A", saved.name)

        val listed = store.list()
        assertEquals(1, listed.size)
        assertEquals("secret-token", listed[0].auth.bearerToken)
        assertEquals("top-secret", listed[0].headers.first { it.name == "X-Api-Key" }.value)
        assertEquals("env-secret", listed[0].environment.first { it.name == "TOKEN" }.value)

        assertTrue(store.delete(def.id))
        assertNull(store.get(def.id))
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun secretsAreNotPersistedInMetadata() {
        val metadata = InMemoryMcpServerMetadataStore()
        val secrets = InMemoryTokenStore()
        val store = McpServerStore(metadata, McpSecretStore(secrets), now = { 1000L })

        val def = McpServerDefinition(
            id = UUID.randomUUID().toString(),
            name = "Server A",
            endpoint = "https://mcp.example.com/mcp",
            auth = McpAuthConfig(type = McpAuthType.BEARER_TOKEN, bearerToken = "secret-token"),
            headers = listOf(McpHeader("X-Api-Key", "top-secret", secret = true)),
            environment = listOf(McpEnvVar("TOKEN", "env-secret", secret = true))
        )
        store.upsert(def).getOrThrow()

        val raw = metadata.read().orEmpty()
        assertFalse(raw.contains("secret-token"))
        assertFalse(raw.contains("top-secret"))
        assertFalse(raw.contains("env-secret"))
        assertTrue(raw.contains("Server A"))
        assertTrue(raw.contains("X-Api-Key"))
        assertTrue(raw.contains("TOKEN"))
    }

    @Test
    fun deleteClearsStoredSecrets() {
        val metadata = InMemoryMcpServerMetadataStore()
        val tokenStore = InMemoryTokenStore()
        val secretStore = McpSecretStore(tokenStore)
        val store = McpServerStore(metadata, secretStore, now = { 1000L })
        val id = UUID.randomUUID().toString()
        val def = McpServerDefinition(
            id = id,
            name = "Server A",
            endpoint = "https://mcp.example.com/mcp",
            auth = McpAuthConfig(type = McpAuthType.BEARER_TOKEN, bearerToken = "secret-token"),
            headers = listOf(McpHeader("X-Api-Key", "top-secret", secret = true)),
            environment = listOf(McpEnvVar("TOKEN", "env-secret", secret = true))
        )
        store.upsert(def).getOrThrow()

        assertNotNull(secretStore.getBearerToken(id))
        assertNotNull(secretStore.getHeaderSecret(id, "X-Api-Key"))
        assertNotNull(secretStore.getEnvSecret(id, "TOKEN"))

        assertTrue(store.delete(id))

        assertNull(secretStore.getBearerToken(id))
        assertNull(secretStore.getHeaderSecret(id, "X-Api-Key"))
        assertNull(secretStore.getEnvSecret(id, "TOKEN"))
    }

    @Test
    fun invalidServerIsRejected() {
        val store = McpServerStore(InMemoryMcpServerMetadataStore(), McpSecretStore(InMemoryTokenStore()))
        val invalid = McpServerDefinition(id = "not-a-uuid", name = "", endpoint = "http://10.0.0.1/mcp")
        val result = store.upsert(invalid)
        assertTrue(result.isFailure)
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun unknownSchemaVersionFailsSafe() {
        val metadata = InMemoryMcpServerMetadataStore("""{"schemaVersion":999,"servers":[]}""")
        val store = McpServerStore(metadata, McpSecretStore(InMemoryTokenStore()))
        assertTrue(store.list().isEmpty())
    }
}
