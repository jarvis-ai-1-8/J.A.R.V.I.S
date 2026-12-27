package com.jarvis.assistant.plugin.mcp

import com.jarvis.assistant.plugin.github.InMemoryTokenStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Verifies that two independently configured custom MCP servers coexist without cross-talk:
 * separate authentication, tool namespaces, permission policies, connection lifecycle,
 * execution gates and deletion. Loopback HTTP only; no internet access.
 */
class McpMultiServerIntegrationTest {

    private class RecordingServer(val label: String, val toolNames: List<String>) {
        val requests = CopyOnWriteArrayList<MiniHttpRequest>()

        fun handler(req: MiniHttpRequest): MiniHttpResponse {
            requests.add(req)
            val json = try { JSONObject(req.body) } catch (_: Exception) {
                return MiniHttpResponse(400, "application/json", "{}")
            }
            val method = json.optString("method")
            val id: Any = if (json.has("id")) json.get("id") else -1
            return when (method) {
                "initialize" -> MiniHttpResponse(
                    200, "application/json",
                    JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", JSONObject()
                        .put("protocolVersion", "2025-06-18")
                        .put("capabilities", JSONObject().put("tools", JSONObject()))
                        .put("serverInfo", JSONObject().put("name", label).put("version", "1"))).toString(),
                    linkedMapOf("Mcp-Session-Id" to "sess-$label")
                )
                "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                "tools/list" -> {
                    val tools = org.json.JSONArray()
                    for (name in toolNames) {
                        tools.put(JSONObject().put("name", name).put("description", "Tool $name")
                            .put("inputSchema", JSONObject().put("type", "object")))
                    }
                    MiniHttpResponse(200, "application/json",
                        JSONObject().put("jsonrpc", "2.0").put("id", id)
                            .put("result", JSONObject().put("tools", tools)).toString())
                }
                "tools/call" -> {
                    val name = json.getJSONObject("params").optString("name")
                    MiniHttpResponse(200, "application/json",
                        JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", JSONObject()
                            .put("content", org.json.JSONArray().put(JSONObject()
                                .put("type", "text").put("text", "ok:$label:$name")))).toString())
                }
                else -> MiniHttpResponse(400, "application/json", "{}")
            }
        }
    }

    @Test
    fun twoServersRemainIndependentAcrossAuthPermissionsExecutionReconnectAndDeletion() = runBlocking {
        val serverA = RecordingServer("A", listOf("read_doc", "delete_doc"))
        val serverB = RecordingServer("B", listOf("read_doc", "send_msg", "read_msg"))
        val httpA = MiniHttpServer(serverA::handler).apply { start() }
        val httpB = MiniHttpServer(serverB::handler).apply { start() }
        try {
            val secretStore = McpSecretStore(InMemoryTokenStore())
            val serverStore = McpServerStore(InMemoryMcpServerMetadataStore(), secretStore)
            val permissionStore = McpPermissionStore(InMemoryMcpPermissionStateStore())
            val manager = McpServerManager(serverStore, permissionStore, clientFactory = { def -> McpClient(def) })
            val registry = McpToolRegistry(manager)
            val executor = McpToolExecutor(registry, manager, McpExecutionHistory(InMemoryMcpExecutionHistoryStore()))

            val idA = UUID.randomUUID().toString()
            val idB = UUID.randomUUID().toString()
            val defA = McpServerDefinition(
                id = idA, name = "Server A", endpoint = httpA.url("/mcp"),
                transport = McpTransportType.STREAMABLE_HTTP,
                auth = McpAuthConfig(type = McpAuthType.BEARER_TOKEN, bearerToken = "token-a"),
                headers = listOf(McpHeader("X-App-Key", "key-a", secret = true)),
                allowLocalhostHttp = true, timeoutMs = 5_000L
            )
            val defB = McpServerDefinition(
                id = idB, name = "Server B", endpoint = httpB.url("/mcp"),
                transport = McpTransportType.STREAMABLE_HTTP,
                auth = McpAuthConfig(type = McpAuthType.BEARER_TOKEN, bearerToken = "token-b"),
                headers = listOf(McpHeader("X-App-Key", "key-b", secret = true)),
                allowLocalhostHttp = true, timeoutMs = 5_000L
            )
            assertTrue(manager.addServer(defA) is McpServerActionResult.Success)
            assertTrue(manager.addServer(defB) is McpServerActionResult.Success)

            // Both connect and discover their own tools.
            assertTrue("A connect failed", manager.connectServer(idA) is McpServerActionResult.Success)
            assertTrue("B connect failed", manager.connectServer(idB) is McpServerActionResult.Success)
            assertEquals(2, manager.getServer(idA)!!.discoveredTools.size)
            assertEquals(3, manager.getServer(idB)!!.discoveredTools.size)
            assertEquals(5, registry.refresh().registered)

            // Authentication is per-server and applied to every HTTP request.
            assertTrue("A requests must carry A auth", serverA.requests.isNotEmpty() && serverA.requests.all {
                it.headers["authorization"] == "Bearer token-a" && it.headers["x-app-key"] == "key-a"
            })
            assertTrue("B requests must carry B auth", serverB.requests.isNotEmpty() && serverB.requests.all {
                it.headers["authorization"] == "Bearer token-b" && it.headers["x-app-key"] == "key-b"
            })

            // Namespaces are distinct even for the same native tool name.
            val nsA = { name: String -> registry.namespacedName(idA, name)!! }
            val nsB = { name: String -> registry.namespacedName(idB, name)!! }
            val declared = registry.declarations().map { it.getString("name") }.toSet()
            assertTrue(nsA("read_doc") in declared)
            assertTrue(nsA("delete_doc") in declared)
            assertTrue(nsB("read_doc") in declared)
            assertTrue(nsB("send_msg") in declared)
            assertTrue(nsB("read_msg") in declared)

            // ALLOW / DENY / ASK are enforced independently per server and tool.
            manager.setToolPermission(idA, "read_doc", McpToolPermission.ALLOW)
            manager.setToolPermission(idB, "read_doc", McpToolPermission.DENY)
            manager.setToolPermission(idB, "read_msg", McpToolPermission.ALLOW)
            val callA1 = executor.execute(McpExecutionRequest("c1", nsA("read_doc")))
            assertEquals("A ALLOW tool must execute", McpExecutionStatus.EXECUTED, callA1.status)
            assertTrue(callA1.response!!.getString("result").contains("ok:A:read_doc"))

            val callB1 = executor.execute(McpExecutionRequest("c2", nsB("read_doc")))
            assertEquals("B DENY tool must not execute", McpExecutionStatus.DENIED, callB1.status)
            assertEquals(0, serverB.callsFor("read_doc"))

            val callBAsk = executor.execute(McpExecutionRequest("c3", nsB("send_msg")))
            assertEquals("B ASK tool requires confirmation", McpExecutionStatus.CONFIRMATION_REQUIRED, callBAsk.status)
            val confirmationId = callBAsk.confirmationId!!
            val approved = executor.confirm(confirmationId, approved = true)
            assertEquals("Boss approval executes only B tool", McpExecutionStatus.EXECUTED, approved.status)
            assertTrue(approved.response!!.getString("result").contains("ok:B:send_msg"))
            assertEquals(0, serverA.callsFor("send_msg"))

            // Disconnect A does not affect B.
            assertTrue(manager.disconnectServer(idA) is McpServerActionResult.Success)
            assertEquals(McpServerStatus.DISCONNECTED, manager.getServer(idA)!!.status)
            assertEquals(McpServerStatus.CONNECTED, manager.getServer(idB)!!.status)
            // Only B's non-DENY tools remain declared (B read_doc is DENY; A is disconnected).
            assertEquals(2, registry.refresh().registered)
            assertEquals(setOf(nsB("send_msg"), nsB("read_msg")),
                registry.declarations().map { it.getString("name") }.toSet())
            assertEquals(McpExecutionStatus.REFUSED,
                executor.execute(McpExecutionRequest("c4", nsA("read_doc"))).status)
            assertEquals(McpExecutionStatus.EXECUTED,
                executor.execute(McpExecutionRequest("c5", nsB("read_msg"))).status)

            // Reconnect A restores A only.
            assertTrue(manager.connectServer(idA) is McpServerActionResult.Success)
            // A's tools return; B's DENY tool stays hidden.
            assertEquals(4, registry.refresh().registered)
            assertEquals(McpExecutionStatus.EXECUTED,
                executor.execute(McpExecutionRequest("c6", nsA("read_doc"))).status)

            // Deleting A leaves B intact.
            assertTrue(manager.deleteServer(idA) is McpServerActionResult.Success)
            val remaining = registry.refresh()
            assertEquals(2, remaining.registered)
            val remainingNames = registry.declarations().map { it.getString("name") }.toSet()
            assertEquals(setOf(nsB("send_msg"), nsB("read_msg")), remainingNames)
            assertEquals(McpExecutionStatus.EXECUTED,
                executor.execute(McpExecutionRequest("c7", nsB("read_msg"))).status)
        } finally {
            httpA.close()
            httpB.close()
        }
    }

    private fun RecordingServer.callsFor(toolName: String): Int =
        requests.count { req ->
            try {
                val json = JSONObject(req.body)
                json.optString("method") == "tools/call" &&
                    json.getJSONObject("params").optString("name") == toolName
            } catch (_: Exception) {
                false
            }
        }
}
