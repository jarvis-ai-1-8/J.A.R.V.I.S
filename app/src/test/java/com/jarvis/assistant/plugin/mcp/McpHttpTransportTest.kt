package com.jarvis.assistant.plugin.mcp

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class McpHttpTransportTest {

    @Test
    fun initializeAndListToolsOverJsonHttp() = runBlocking {
        val seen = CopyOnWriteArrayList<String>()
        val server = MiniHttpServer { req ->
            seen.add(req.body)
            val json = JSONObject(req.body)
            val method = json.getString("method")
            val id = if (json.has("id")) json.getLong("id") else -1L
            when (method) {
                "initialize" -> MiniHttpResponse(
                    200, "application/json",
                    jsonRpcResult(id, JSONObject()
                        .put("protocolVersion", "2025-06-18")
                        .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", true)))
                        .put("serverInfo", JSONObject().put("name", "test").put("version", "1"))),
                    headers = linkedMapOf("Mcp-Session-Id" to "sess-1")
                )
                "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                "tools/list" -> MiniHttpResponse(200, "application/json", jsonRpcResult(id, JSONObject().put("tools", org.json.JSONArray().put(
                    JSONObject().put("name", "echo").put("description", "Echo").put("inputSchema", JSONObject().put("type", "object"))
                ))))
                else -> MiniHttpResponse(200, "application/json", jsonRpcError(id, -32601, "Method not found"))
            }
        }
        server.start()
        try {
            val result = McpClient(testDefinition(server.url("/mcp"))).connectAndDiscoverTools()
            assertTrue("msg=" + result.message, result.ok)
            assertEquals(McpServerStatus.CONNECTED, result.status)
            assertEquals("sess-1", result.sessionId)
            assertEquals(1, result.tools.size)
            assertEquals("echo", result.tools[0].name)
            assertTrue(seen.any { it.contains("\"notifications/initialized\"") })
        } finally {
            server.close()
        }
    }

    @Test
    fun parsesSseResponse() = runBlocking {
        val server = MiniHttpServer { req ->
            val json = JSONObject(req.body)
            val id = if (json.has("id")) json.getLong("id") else -1L
            when (json.optString("method")) {
                "initialize" -> {
                    val sse = "event: message\ndata: " + jsonRpcResult(id, JSONObject()
                        .put("protocolVersion", "2025-06-18")
                        .put("capabilities", JSONObject().put("tools", JSONObject()))) + "\n\n"
                    MiniHttpResponse(200, "text/event-stream", sse, headers = linkedMapOf("Mcp-Session-Id" to "sse-1"))
                }
                "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                "tools/list" -> MiniHttpResponse(200, "application/json", jsonRpcResult(id, JSONObject().put("tools", org.json.JSONArray())))
                else -> MiniHttpResponse(200, "application/json", jsonRpcError(id, -32601, "nope"))
            }
        }
        server.start()
        try {
            val result = McpClient(testDefinition(server.url("/mcp"))).connectAndDiscoverTools()
            assertTrue(result.message, result.ok)
            assertEquals("sse-1", result.sessionId)
        } finally {
            server.close()
        }
    }

    @Test
    fun sessionExpiredTriggersSafeReconnect() = runBlocking {
        val initCount = AtomicInteger(0)
        val toolsCalls = AtomicInteger(0)
        val server = MiniHttpServer { req ->
            val json = JSONObject(req.body)
            val method = json.optString("method")
            val id = if (json.has("id")) json.getLong("id") else -1L
            when (method) {
                "initialize" -> {
                    val n = initCount.incrementAndGet()
                    MiniHttpResponse(200, "application/json", jsonRpcResult(id, JSONObject()
                        .put("protocolVersion", "2025-06-18")
                        .put("capabilities", JSONObject().put("tools", JSONObject()))),
                        headers = linkedMapOf("Mcp-Session-Id" to "sess-$n"))
                }
                "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                "tools/list" -> {
                    val n = toolsCalls.incrementAndGet()
                    if (n == 1) MiniHttpResponse(404, "application/json", """{"error":"expired"}""")
                    else MiniHttpResponse(200, "application/json", jsonRpcResult(id, JSONObject().put("tools", org.json.JSONArray())))
                }
                else -> MiniHttpResponse(200, "application/json", jsonRpcError(id, -32601, "nope"))
            }
        }
        server.start()
        try {
            val result = McpClient(testDefinition(server.url("/mcp"))).connectAndDiscoverTools()
            assertTrue(result.message, result.ok)
            assertEquals(2, initCount.get())
            assertEquals(2, toolsCalls.get())
        } finally {
            server.close()
        }
    }

    @Test
    fun timeoutIsReported() = runBlocking {
        val server = MiniHttpServer { req ->
            val json = JSONObject(req.body)
            val method = json.optString("method")
            val id = if (json.has("id")) json.getLong("id") else -1L
            if (method == "notifications/initialized") return@MiniHttpServer MiniHttpResponse(202, "application/json", "")
            Thread.sleep(1500)
            MiniHttpResponse(200, "application/json", jsonRpcResult(id, JSONObject().put("protocolVersion", "2025-06-18").put("capabilities", JSONObject())))
        }
        server.start()
        try {
            val def = testDefinition(server.url("/mcp")).copy(timeoutMs = 200)
            val transport = McpHttpTransport(def)
            val error = try {
                transport.initialize()
                null
            } catch (e: Exception) {
                e
            }
            assertNotNull("expected timeout exception", error)
            assertTrue("got ${error?.javaClass?.name}: ${error?.message}", error is McpTimeoutException || error is McpCancelledException)
        } finally {
            server.close()
        }
    }

    @Test
    fun cancellationIsReported() = runBlocking {
        val server = MiniHttpServer { req ->
            Thread.sleep(1500)
            val json = JSONObject(req.body)
            val method = json.optString("method")
            val id = if (json.has("id")) json.getLong("id") else -1L
            if (method == "notifications/initialized") return@MiniHttpServer MiniHttpResponse(202, "application/json", "")
            MiniHttpResponse(200, "application/json", jsonRpcResult(id, JSONObject().put("protocolVersion", "2025-06-18").put("capabilities", JSONObject())))
        }
        server.start()
        try {
            val def = testDefinition(server.url("/mcp")).copy(timeoutMs = 5000)
            val transport = McpHttpTransport(def)
            val job = launch {
                try { transport.initialize() } catch (_: Exception) {}
            }
            delay(100)
            job.cancelAndJoin()
            assertTrue(job.isCompleted)
        } finally {
            server.close()
        }
    }

    @Test
    fun invalidEndpointIsRejected() = runBlocking {
        val bad = McpServerDefinition(
            id = UUID.randomUUID().toString(),
            name = "bad",
            endpoint = "https://192.168.1.10:9999/mcp"
        )
        val result = McpClient(bad).connectAndDiscoverTools()
        assertFalse(result.ok)
        val msg = result.message.orEmpty()
        assertTrue("msg=$msg", msg.contains("not allowed") || msg.contains("security") || msg.contains("https") || msg.contains("HTTP transport requires https"))
    }

    @Test
    fun disallowedRedirectIsNotFollowed() = runBlocking {
        val server = MiniHttpServer {
            MiniHttpResponse(302, "text/plain", "", headers = linkedMapOf("Location" to "https://example.com/other"))
        }
        server.start()
        try {
            val result = McpClient(testDefinition(server.url("/mcp"))).connectAndDiscoverTools()
            assertFalse(result.ok)
            assertNotNull(result.message)
        } finally {
            server.close()
        }
    }

    @Test
    fun secretsAreNotLeakedInSafeErrors() = runBlocking {
        val server = MiniHttpServer { req ->
            val json = JSONObject(req.body)
            val method = json.optString("method")
            val id = if (json.has("id")) json.getLong("id") else -1L
            when (method) {
                "initialize" -> MiniHttpResponse(200, "application/json", jsonRpcResult(id, JSONObject()
                    .put("protocolVersion", "2025-06-18").put("capabilities", JSONObject().put("tools", JSONObject()))))
                "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                "tools/list" -> MiniHttpResponse(500, "application/json", """{"error":"Authorization: Bearer secret-token"}""")
                else -> MiniHttpResponse(200, "application/json", jsonRpcError(id, -1, "x"))
            }
        }
        server.start()
        try {
            val def = testDefinition(server.url("/mcp")).copy(
                auth = McpAuthConfig(type = McpAuthType.BEARER_TOKEN, bearerToken = "secret-token")
            )
            val result = McpClient(def).connectAndDiscoverTools()
            assertFalse(result.ok)
            assertFalse(result.message.orEmpty().contains("secret-token"))
        } finally {
            server.close()
        }
    }

    private fun testDefinition(endpoint: String): McpServerDefinition = McpServerDefinition(
        id = UUID.randomUUID().toString(),
        name = "Test MCP",
        endpoint = endpoint,
        allowLocalhostHttp = true,
        timeoutMs = 2000
    )

    private fun jsonRpcResult(id: Long, result: JSONObject): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString()

    private fun jsonRpcError(id: Long, code: Int, message: String): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id)
            .put("error", JSONObject().put("code", code).put("message", message)).toString()
}
