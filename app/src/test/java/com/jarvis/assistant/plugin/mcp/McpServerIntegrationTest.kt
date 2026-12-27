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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Phase 7: full-stack MCP integration over a real loopback HTTP server —
 * McpServerManager + McpToolRegistry + McpToolExecutor + McpClient + McpHttpTransport,
 * no fakes in the request path.
 *
 * Covers: discovery, read-only execution, confirmation-protected execution, session-requiring
 * servers, disconnect/reconnect, tool-list refresh, server deletion with credential cleanup,
 * disabled-server refusal and immediate permission changes. No internet access is used.
 */
class McpServerIntegrationTest {

    // ------------------------------------------------------------ mock MCP server

    private class FlowServer {
        @Volatile var tools: org.json.JSONArray = defaultTools()
        /** When true, every non-initialize request must carry a valid session id (400 otherwise). */
        @Volatile var requireSession = false
        val requests = CopyOnWriteArrayList<MiniHttpRequest>()
        val callCount = AtomicInteger(0)
        private val validSessions = CopyOnWriteArrayList<String>()

        fun handler(req: MiniHttpRequest): MiniHttpResponse {
            requests.add(req)
            val json = try { JSONObject(req.body) } catch (_: Exception) {
                return MiniHttpResponse(400, "application/json", "{}")
            }
            val method = json.optString("method")
            val id: Any = if (json.has("id")) json.get("id") else -1
            if (method == "initialize") {
                val sess = "sess-${validSessions.size + 1}"
                validSessions.add(sess)
                return MiniHttpResponse(200, "application/json",
                    jsonRpc(id, JSONObject()
                        .put("protocolVersion", "2025-06-18")
                        .put("capabilities", JSONObject().put("tools", JSONObject()))
                        .put("serverInfo", JSONObject().put("name", "flow").put("version", "1"))),
                    linkedMapOf("Mcp-Session-Id" to sess))
            }
            val session = req.headers["mcp-session-id"]
            if (requireSession && (session == null || session !in validSessions)) {
                return MiniHttpResponse(400, "application/json",
                    """{"jsonrpc":"2.0","id":$id,"error":{"code":-32000,"message":"Session required."}}""")
            }
            return when (method) {
                "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                "tools/list" -> {
                    val list = org.json.JSONArray()
                    for (i in 0 until tools.length()) list.put(tools.getJSONObject(i))
                    MiniHttpResponse(200, "application/json",
                        jsonRpc(id, JSONObject().put("tools", list)))
                }
                "tools/call" -> {
                    callCount.incrementAndGet()
                    val args = json.getJSONObject("params").optJSONObject("arguments") ?: JSONObject()
                    MiniHttpResponse(200, "application/json",
                        jsonRpc(id, JSONObject().put("content", org.json.JSONArray()
                            .put(JSONObject().put("type", "text")
                                .put("text", "ok:" + args.optString("q", args.opt("i")?.toString() ?: ""))))))
                }
                else -> MiniHttpResponse(200, "application/json",
                    JSONObject().put("jsonrpc", "2.0").put("id", id)
                        .put("error", JSONObject().put("code", -32601).put("message", "Method not found")).toString())
            }
        }

        fun methodCount(method: String): Int =
            requests.count { try { JSONObject(it.body).optString("method") == method } catch (_: Exception) { false } }

        fun calls(): List<MiniHttpRequest> =
            requests.filter { try { JSONObject(it.body).optString("method") == "tools/call" } catch (_: Exception) { false } }

        companion object {
            private fun jsonRpc(id: Any, result: JSONObject): String =
                JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString()

            private fun tool(name: String): JSONObject =
                JSONObject().put("name", name).put("description", "Tool $name")
                    .put("inputSchema", JSONObject().put("type", "object"))

            private fun defaultTools(): org.json.JSONArray {
                val arr = org.json.JSONArray()
                arr.put(tool("read_doc"))
                arr.put(tool("send_report"))
                return arr
            }
        }
    }

    // JSONArray(...) helper: org.json is imported selectively to keep call sites short.
    private fun JSONArray2(vararg items: JSONObject): org.json.JSONArray {
        val arr = org.json.JSONArray()
        for (item in items) arr.put(item)
        return arr
    }

    private fun tool(name: String): JSONObject =
        JSONObject().put("name", name).put("description", "Tool $name")
            .put("inputSchema", JSONObject().put("type", "object"))

    private fun jsonRpc(id: Any, result: JSONObject): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString()

    // ------------------------------------------------------------ harness

    private data class Flow(
        val manager: McpServerManager,
        val registry: McpToolRegistry,
        val executor: McpToolExecutor,
        val history: McpExecutionHistory,
        val secretStore: McpSecretStore,
        val permissionStore: McpPermissionStore,
        val server: FlowServer,
        val http: MiniHttpServer,
        val serverId: String
    ) {
        fun close() = http.close()
        fun ns(toolName: String): String =
            registry.namespacedName(serverId, toolName) ?: error("cannot namespace $toolName")
    }

    private fun flow(
        server: FlowServer = FlowServer(),
        bearerToken: String? = null,
        secretHeader: Pair<String, String>? = null
    ): Flow {
        val http = MiniHttpServer { server.handler(it) }
        http.start()
        val serverId = UUID.randomUUID().toString()
        val def = McpServerDefinition(
            id = serverId,
            name = "Flow Server",
            endpoint = http.url("/mcp"),
            transport = McpTransportType.STREAMABLE_HTTP,
            enabled = true,
            auth = McpAuthConfig(
                type = if (bearerToken != null) McpAuthType.BEARER_TOKEN else McpAuthType.NONE,
                bearerToken = bearerToken
            ),
            headers = listOfNotNull(secretHeader?.let { McpHeader(it.first, it.second, secret = true) }),
            allowLocalhostHttp = true,
            timeoutMs = 5_000L
        )
        val secretStore = McpSecretStore(InMemoryTokenStore())
        val serverStore = McpServerStore(InMemoryMcpServerMetadataStore(), secretStore)
        val permissionStore = McpPermissionStore(InMemoryMcpPermissionStateStore())
        val manager = McpServerManager(serverStore, permissionStore, clientFactory = { d -> McpClient(d) })
        val registry = McpToolRegistry(manager)
        val history = McpExecutionHistory(InMemoryMcpExecutionHistoryStore())
        val executor = McpToolExecutor(registry, manager, history)
        val add = manager.addServer(def)
        assertTrue("server must be added: $add", add is McpServerActionResult.Success)
        return Flow(manager, registry, executor, history, secretStore, permissionStore, server, http, serverId)
    }

    private fun connectAndRefresh(f: Flow) {
        val result = runBlocking { f.manager.connectServer(f.serverId) }
        assertTrue("connect must succeed: $result", result is McpServerActionResult.Success)
        f.registry.refresh()
    }

    private fun execute(f: Flow, callId: String, toolName: String, args: JSONObject = JSONObject()): McpExecutionOutcome =
        runBlocking { f.executor.execute(McpExecutionRequest(callId, f.ns(toolName), args)) }

    // ------------------------------------------------------------ 1: read-only execution end-to-end

    @Test
    fun allowToolExecutesEndToEndOverHttpWithHistory() {
        val f = flow()
        try {
            connectAndRefresh(f)
            val state = f.manager.getServer(f.serverId)!!
            assertEquals(McpServerStatus.CONNECTED, state.status)
            assertEquals(2, state.discoveredTools.size)

            f.manager.setToolPermission(f.serverId, "read_doc", McpToolPermission.ALLOW)
            val outcome = execute(f, "call-1", "read_doc", JSONObject().put("q", "hello"))

            assertEquals(outcome.message, McpExecutionStatus.EXECUTED, outcome.status)
            assertEquals(1, f.server.callCount.get())
            val callReq = f.server.calls().first()
            val body = JSONObject(callReq.body)
            assertEquals("tools/call", body.getString("method"))
            assertEquals("read_doc", body.getJSONObject("params").getString("name"))
            assertEquals("hello", body.getJSONObject("params").getJSONObject("arguments").getString("q"))
            assertNotNull("the call must carry the MCP session", callReq.headers["mcp-session-id"])
            assertTrue("ok:hello", outcome.response!!.getString("result").contains("ok:hello"))

            val entry = f.history.list().first()
            assertEquals("EXECUTED", entry.status)
            assertEquals("read_doc", entry.toolName)
            assertFalse(entry.confirmed)
        } finally {
            f.close()
        }
    }

    // ------------------------------------------------------------ 2: confirmation-protected execution

    @Test
    fun askToolRequiresBossConfirmationThenExecutesOverHttp() {
        val f = flow()
        try {
            connectAndRefresh(f)
            // No explicit permission: default policy is ASK.
            val pending = execute(f, "call-1", "read_doc")
            assertEquals(McpExecutionStatus.CONFIRMATION_REQUIRED, pending.status)
            assertEquals("nothing may run before the Boss approves", 0, f.server.callCount.get())
            assertNotNull(pending.confirmationId)

            val approved = runBlocking { f.executor.confirm(pending.confirmationId!!, approved = true) }
            assertEquals(McpExecutionStatus.EXECUTED, approved.status)
            assertEquals(1, f.server.callCount.get())
            val confirmed = f.history.list().first { it.status == "EXECUTED" }
            assertTrue(confirmed.confirmed)
        } finally {
            f.close()
        }
    }

    // ------------------------------------------------------------ 3: session-requiring server

    @Test
    fun executeToolWorksAgainstServerThatRequiresSessions() {
        val f = flow()
        f.server.requireSession = true
        try {
            connectAndRefresh(f)
            val result = runBlocking { f.manager.executeTool(f.serverId, "read_doc", JSONObject().put("q", "x")) }

            assertTrue("expected success, got: ${result.exceptionOrNull()?.message}", result.isSuccess)
            assertEquals(1, f.server.callCount.get())
            // The manager's execute path uses a fresh client: it must have completed the
            // handshake itself, and the tools/call must have carried a valid session id.
            assertTrue("execute path must initialize its own session (got ${f.server.methodCount("initialize")})",
                f.server.methodCount("initialize") >= 2)
            assertNotNull(f.server.calls().first().headers["mcp-session-id"])
        } finally {
            f.close()
        }
    }

    // ------------------------------------------------------------ 4: disconnect / reconnect

    @Test
    fun disconnectRefusesExecutionAndReconnectRestoresIt() {
        val f = flow()
        try {
            connectAndRefresh(f)
            f.manager.setToolPermission(f.serverId, "read_doc", McpToolPermission.ALLOW)
            assertEquals(McpExecutionStatus.EXECUTED, execute(f, "c1", "read_doc").status)

            f.manager.disconnectServer(f.serverId)
            f.registry.refresh()
            val refused = execute(f, "c2", "read_doc")
            assertEquals(McpExecutionStatus.REFUSED, refused.status)
            assertEquals("no HTTP call may happen while disconnected", 1, f.server.callCount.get())

            connectAndRefresh(f)
            val back = execute(f, "c3", "read_doc")
            assertEquals(McpExecutionStatus.EXECUTED, back.status)
            assertEquals(2, f.server.callCount.get())
        } finally {
            f.close()
        }
    }

    // ------------------------------------------------------------ 5: tool-list refresh

    @Test
    fun toolListRefreshPicksUpNewToolsAndBumpsGeneration() {
        val f = flow()
        try {
            connectAndRefresh(f)
            val gen1 = f.registry.currentGeneration()
            assertEquals(2, f.registry.refresh().registered)

            // The server adds a tool while we are connected.
            f.server.tools = JSONArray2(tool("read_doc"), tool("send_report"), tool("new_tool"))
            val reconnect = runBlocking { f.manager.connectServer(f.serverId) }
            assertTrue(reconnect is McpServerActionResult.Success)
            val state = f.manager.getServer(f.serverId)!!
            assertEquals(3, state.discoveredTools.size)

            // The first refresh after the change must report it (connectAndRefresh would
            // already have absorbed it, so refresh exactly once here).
            val report = f.registry.refresh()
            assertEquals(3, report.registered)
            assertTrue("declaration set must have changed", report.changed)
            assertTrue("generation must bump for a live-session rebuild", f.registry.currentGeneration() > gen1)
            assertNotNull("the new tool must resolve by its namespaced name",
                f.registry.find(f.ns("new_tool")))
        } finally {
            f.close()
        }
    }

    // ------------------------------------------------------------ 6: deletion + credential cleanup

    @Test
    fun deletionWhileConnectedClearsCredentialsAndBlocksExecution() {
        val f = flow(bearerToken = "secret-bearer", secretHeader = "X-Api-Key" to "secret-header")
        try {
            connectAndRefresh(f)
            f.manager.setToolPermission(f.serverId, "read_doc", McpToolPermission.ALLOW)
            assertEquals(McpExecutionStatus.EXECUTED, execute(f, "c1", "read_doc").status)
            // Secrets reached the wire but never the metadata store.
            assertEquals("secret-bearer", f.secretStore.getBearerToken(f.serverId))
            assertEquals("secret-header", f.secretStore.getHeaderSecret(f.serverId, "X-Api-Key"))

            val deleted = f.manager.deleteServer(f.serverId)
            assertTrue(deleted is McpServerActionResult.Success)
            assertNull(f.manager.getServer(f.serverId))
            assertNull("bearer token must be wiped", f.secretStore.getBearerToken(f.serverId))
            assertNull("header secret must be wiped", f.secretStore.getHeaderSecret(f.serverId, "X-Api-Key"))
            assertTrue(f.permissionStore.get(f.serverId).toolPolicies.isEmpty())

            f.registry.refresh()
            assertEquals(0, f.registry.refresh().registered)
            val refused = execute(f, "c2", "read_doc")
            assertEquals(McpExecutionStatus.REFUSED, refused.status)
            assertEquals("no further HTTP calls after deletion", 1, f.server.callCount.get())
        } finally {
            f.close()
        }
    }

    // ------------------------------------------------------------ 7: disabled servers

    @Test
    fun disabledServerCannotConnectOrExecute() {
        val f = flow()
        try {
            connectAndRefresh(f)
            f.manager.setToolPermission(f.serverId, "read_doc", McpToolPermission.ALLOW)
            assertEquals(McpExecutionStatus.EXECUTED, execute(f, "c1", "read_doc").status)
            val callsAfterEnable = f.server.callCount.get()

            f.manager.setServerEnabled(f.serverId, false)
            val reconnect = runBlocking { f.manager.connectServer(f.serverId) }
            assertTrue(reconnect is McpServerActionResult.Error)
            assertTrue("msg=${(reconnect as McpServerActionResult.Error).message}",
                reconnect.message.contains("disabled", ignoreCase = true))
            assertEquals(McpServerStatus.DISABLED, f.manager.getServer(f.serverId)!!.status)

            // Executor gate: permission evaluates to DENY while disabled — nothing runs.
            val denied = execute(f, "c2", "read_doc")
            assertEquals(McpExecutionStatus.DENIED, denied.status)
            // Manager gate: defense-in-depth refusal.
            val direct = runBlocking { f.manager.executeTool(f.serverId, "read_doc", JSONObject()) }
            assertTrue(direct.isFailure)
            assertTrue(direct.exceptionOrNull()!!.message!!.contains("disabled", ignoreCase = true))
            assertEquals("no HTTP call while disabled", callsAfterEnable, f.server.callCount.get())

            f.registry.refresh()
            assertEquals(0, f.registry.refresh().registered)
        } finally {
            f.close()
        }
    }

    // ------------------------------------------------------------ 8: immediate permission changes

    @Test
    fun permissionChangesTakeEffectImmediatelyWithoutReconnect() {
        val f = flow()
        try {
            connectAndRefresh(f)

            f.manager.setToolPermission(f.serverId, "read_doc", McpToolPermission.ALLOW)
            assertEquals(McpExecutionStatus.EXECUTED, execute(f, "c1", "read_doc").status)
            assertEquals(1, f.server.callCount.get())

            // ALLOW -> DENY: refused on the very next call, no reconnect, no HTTP.
            f.manager.setToolPermission(f.serverId, "read_doc", McpToolPermission.DENY)
            assertEquals(McpExecutionStatus.DENIED, execute(f, "c2", "read_doc").status)
            assertEquals(1, f.server.callCount.get())

            // DENY -> ASK: confirmation gate, still no HTTP.
            f.manager.setToolPermission(f.serverId, "read_doc", McpToolPermission.ASK)
            val pending = execute(f, "c3", "read_doc")
            assertEquals(McpExecutionStatus.CONFIRMATION_REQUIRED, pending.status)
            assertEquals(1, f.server.callCount.get())

            // The next declaration refresh drops the DENY-listed tool.
            f.manager.setToolPermission(f.serverId, "read_doc", McpToolPermission.DENY)
            val report = f.registry.refresh()
            assertEquals(1, report.registered) // only send_report remains
            assertTrue(report.skipped.any { it.toolName == "read_doc" && it.reason.contains("DENY") })
        } finally {
            f.close()
        }
    }
}
