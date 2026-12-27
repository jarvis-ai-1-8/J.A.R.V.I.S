package com.jarvis.assistant.plugin.mcp

import com.jarvis.assistant.plugin.github.InMemoryTokenStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class McpServerManagerTest {

    @Test
    fun addListUpdateEnableDisableDeleteLifecycle() = runBlocking {
        val harness = harness()
        val server = sampleServer(name = "Alpha")

        val add = harness.manager.addServer(server)
        assertTrue((add as McpServerActionResult.Success).message.contains("added", true))
        assertEquals(1, harness.manager.listServers().size)
        assertEquals(McpServerStatus.DISCONNECTED, harness.manager.getServer(server.id)?.status)

        val updated = harness.manager.updateServer(server.copy(name = "Alpha 2", endpoint = "https://mcp.example.com/other"))
        assertTrue(updated is McpServerActionResult.Success)
        assertEquals("Alpha 2", harness.manager.getServer(server.id)?.definition?.name)

        val disabled = harness.manager.setServerEnabled(server.id, false)
        assertTrue(disabled is McpServerActionResult.Success)
        assertEquals(McpServerStatus.DISABLED, harness.manager.getServer(server.id)?.status)

        val enabled = harness.manager.setServerEnabled(server.id, true)
        assertTrue(enabled is McpServerActionResult.Success)
        assertEquals(McpServerStatus.DISCONNECTED, harness.manager.getServer(server.id)?.status)

        val deleted = harness.manager.deleteServer(server.id)
        assertTrue(deleted is McpServerActionResult.Success)
        assertNull(harness.manager.getServer(server.id))
        assertTrue(harness.manager.listServers().isEmpty())
    }

    @Test
    fun invalidServerIsRejected() {
        val harness = harness()
        val bad = sampleServer().copy(endpoint = "http://10.0.0.1/mcp", allowLocalhostHttp = true)
        val result = harness.manager.addServer(bad)
        assertTrue(result is McpServerActionResult.Error)
        assertTrue(harness.manager.listServers().isEmpty())
    }

    @Test
    fun connectReportsDiscoveredToolCountAndDisconnectClearsRuntimeState() = runBlocking {
        val harness = harness(connectTools = listOf(tool("read_docs"), tool("send_email")))
        val server = sampleServer()
        harness.manager.addServer(server)

        val connected = harness.manager.connectServer(server.id)
        assertTrue(connected is McpServerActionResult.Success)
        val state = harness.manager.getServer(server.id)
        assertEquals(McpServerStatus.CONNECTED, state?.status)
        assertEquals(2, state?.lastToolCount)
        assertEquals(2, state?.discoveredTools?.size)

        val disconnected = harness.manager.disconnectServer(server.id)
        assertTrue(disconnected is McpServerActionResult.Success)
        val after = harness.manager.getServer(server.id)
        assertEquals(McpServerStatus.DISCONNECTED, after?.status)
        assertEquals(0, after?.lastToolCount)
        assertTrue(after?.discoveredTools.isNullOrEmpty())
    }

    @Test
    fun connectFailureSetsErrorState() = runBlocking {
        val harness = harness(connectFailure = "MCP transport error.")
        val server = sampleServer()
        harness.manager.addServer(server)

        val result = harness.manager.connectServer(server.id)
        assertTrue(result is McpServerActionResult.Error)
        val state = harness.manager.getServer(server.id)
        assertEquals(McpServerStatus.ERROR, state?.status)
        assertEquals("MCP transport error.", state?.lastError)
    }

    @Test
    fun permissionPolicyDefaultsToAskAndSensitiveToolsCannotBeAllowed() {
        val harness = harness()
        val server = sampleServer()
        harness.manager.addServer(server)

        val unknown = harness.manager.evaluateToolPermission(server.id, "unknown_tool")
        assertEquals(McpToolPermission.ASK, unknown)

        val policy = harness.manager.setToolPermission(server.id, "delete_repo", McpToolPermission.ALLOW, tool("delete_repo", "Delete repo"))
        assertEquals(McpToolPermission.ASK, policy.toolPolicies["delete_repo"])

        val evaluated = harness.manager.evaluateToolPermission(server.id, "delete_repo", tool("delete_repo", "Delete repo"))
        assertEquals(McpToolPermission.ASK, evaluated)
    }

    @Test
    fun nonSensitiveToolCanBeAllowedAndDeniedPerTool() {
        val harness = harness()
        val server = sampleServer()
        harness.manager.addServer(server)

        harness.manager.setToolPermission(server.id, "list_docs", McpToolPermission.ALLOW, tool("list_docs", "List docs"))
        assertEquals(McpToolPermission.ALLOW, harness.manager.evaluateToolPermission(server.id, "list_docs", tool("list_docs", "List docs")))

        harness.manager.setToolPermission(server.id, "list_docs", McpToolPermission.DENY, tool("list_docs", "List docs"))
        assertEquals(McpToolPermission.DENY, harness.manager.evaluateToolPermission(server.id, "list_docs", tool("list_docs", "List docs")))
    }

    @Test
    fun serverDisableDeniesToolExecution() = runBlocking {
        val harness = harness(connectTools = listOf(tool("list_docs")))
        val server = sampleServer()
        harness.manager.addServer(server)
        harness.manager.setToolPermission(server.id, "list_docs", McpToolPermission.ALLOW, tool("list_docs", "List docs"))
        assertTrue(harness.manager.canExecuteTool(server.id, "list_docs", tool("list_docs", "List docs")))

        harness.manager.setServerEnabled(server.id, false)
        assertEquals(McpToolPermission.DENY, harness.manager.evaluateToolPermission(server.id, "list_docs", tool("list_docs", "List docs")))
        assertFalse(harness.manager.canExecuteTool(server.id, "list_docs", tool("list_docs", "List docs")))
    }

    @Test
    fun deleteClearsSecretsAndPermissions() {
        val metadata = InMemoryMcpServerMetadataStore()
        val tokenStore = InMemoryTokenStore()
        val secretStore = McpSecretStore(tokenStore)
        val permissionStore = McpPermissionStore(InMemoryMcpPermissionStateStore())
        val serverStore = McpServerStore(metadata, secretStore)
        val manager = McpServerManager(serverStore, permissionStore, clientFactory = { McpClient(it, fakeTransport(it, emptyList(), null)) })

        val server = sampleServer().copy(
            auth = McpAuthConfig(type = McpAuthType.BEARER_TOKEN, bearerToken = "secret-token"),
            headers = listOf(McpHeader("X-Api-Key", "header-secret", secret = true)),
            environment = listOf(McpEnvVar("TOKEN", "env-secret", secret = true))
        )
        manager.addServer(server)
        manager.setToolPermission(server.id, "list_docs", McpToolPermission.ALLOW, tool("list_docs", "List docs"))
        assertNotNull(secretStore.getBearerToken(server.id))
        assertNotNull(secretStore.getHeaderSecret(server.id, "X-Api-Key"))
        assertNotNull(secretStore.getEnvSecret(server.id, "TOKEN"))
        assertEquals(McpToolPermission.ALLOW, permissionStore.get(server.id).toolPolicies["list_docs"])

        val deleted = manager.deleteServer(server.id)
        assertTrue(deleted is McpServerActionResult.Success)
        assertNull(secretStore.getBearerToken(server.id))
        assertNull(secretStore.getHeaderSecret(server.id, "X-Api-Key"))
        assertNull(secretStore.getEnvSecret(server.id, "TOKEN"))
        assertTrue(permissionStore.get(server.id).toolPolicies.isEmpty())
        assertTrue(permissionStore.list().none { it.serverId == server.id })
    }

    @Test
    fun updateMissingServerFails() {
        val harness = harness()
        val result = harness.manager.updateServer(sampleServer())
        assertTrue(result is McpServerActionResult.Error)
    }

    private data class Harness(
        val manager: McpServerManager,
        val serverStore: McpServerStore,
        val secretStore: McpSecretStore,
        val permissionStore: McpPermissionStore
    )

    private fun harness(connectTools: List<McpToolDescriptor> = emptyList(), connectFailure: String? = null): Harness {
        val metadata = InMemoryMcpServerMetadataStore()
        val tokenStore = InMemoryTokenStore()
        val secretStore = McpSecretStore(tokenStore)
        val serverStore = McpServerStore(metadata, secretStore)
        val permissionStore = McpPermissionStore(InMemoryMcpPermissionStateStore())
        val manager = McpServerManager(serverStore, permissionStore, clientFactory = { def ->
            McpClient(def, fakeTransport(def, connectTools, connectFailure))
        })
        return Harness(manager, serverStore, secretStore, permissionStore)
    }

    private fun fakeTransport(def: McpServerDefinition, tools: List<McpToolDescriptor>, failure: String?): McpHttpTransport {
        return object : McpHttpTransport(def) {
            override suspend fun initialize(clientName: String, clientVersion: String): McpInitializeResult {
                if (failure != null) throw McpTransportException(failure)
                return McpInitializeResult(
                    protocolVersion = "2025-06-18",
                    sessionId = "test-session",
                    capabilities = McpServerCapabilities(tools = true)
                )
            }

            override suspend fun listTools(cursor: String?): McpListToolsResult {
                if (failure != null) throw McpTransportException(failure)
                return McpListToolsResult(tools = tools)
            }
        }
    }

    private fun sampleServer(name: String = "Server A", id: String = UUID.randomUUID().toString()): McpServerDefinition {
        return McpServerDefinition(
            id = id,
            name = name,
            endpoint = "https://mcp.example.com/mcp",
            transport = McpTransportType.STREAMABLE_HTTP,
            enabled = true
        )
    }

    private fun tool(name: String, description: String = name): McpToolDescriptor {
        return McpToolDescriptor(serverId = "server", name = name, description = description, inputSchemaJson = JSONObject().put("type", "object").toString())
    }
}
