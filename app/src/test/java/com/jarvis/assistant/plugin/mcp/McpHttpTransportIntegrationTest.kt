package com.jarvis.assistant.plugin.mcp

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Phase 7: MCP integration tests over a real HTTP request/response path.
 *
 * Every test runs against [MiniHttpServer], a deterministic loopback-only HTTP/1.1 server
 * (see [McpTestHttpServer.kt]). No test touches the internet, public MCP servers, API keys
 * or external services. Covered: protocol negotiation, discovery, tool calls, JSON-RPC id
 * correlation, MCP headers/sessions, SSE (see McpHttpTransportTest), HTTP errors, malformed
 * responses, session handling, disconnects, timeouts, oversized bodies, redirects (see
 * McpHttpTransportTest), endpoint/SSRF validation and DNS-rebinding (TOCTOU) defense.
 */
class McpHttpTransportIntegrationTest {

    // ------------------------------------------------------------ helpers

    private fun testDefinition(endpoint: String, timeoutMs: Long = 5_000L): McpServerDefinition =
        McpServerDefinition(
            id = UUID.randomUUID().toString(),
            name = "Integration MCP",
            endpoint = endpoint,
            allowLocalhostHttp = true,
            timeoutMs = timeoutMs
        )

    /** A well-behaved MCP server: initialize (assigns a session), list, call. */
    private class StandardServer(
        private val protocolVersion: String = "2025-06-18",
        private val assignSession: Boolean = true,
        private val tools: JSONArray = JSONArray().put(tool("echo"))
    ) {
        val requests = CopyOnWriteArrayList<MiniHttpRequest>()
        val methodCounts = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
        val sessionIds = CopyOnWriteArrayList<String?>()

        @Volatile var toolsCallHook: ((MiniHttpRequest, JSONObject) -> MiniHttpResponse?)? = null

        fun handler(req: MiniHttpRequest): MiniHttpResponse {
            requests.add(req)
            methodCounts.computeIfAbsent(methodOf(req)) { AtomicInteger() }.incrementAndGet()
            val json = try { JSONObject(req.body) } catch (_: Exception) { return MiniHttpResponse(400, "application/json", "{}") }
            val method = json.optString("method")
            val id: Any = if (json.has("id")) json.get("id") else -1
            return when (method) {
                "initialize" -> {
                    val sessionId = if (assignSession) "sess-${methodCounts["initialize"]!!.get()}" else null
                    sessionIds.add(sessionId)
                    val headers = if (sessionId != null) linkedMapOf("Mcp-Session-Id" to sessionId) else emptyMap()
                    MiniHttpResponse(200, "application/json", jsonRpcResult(id, initializeResult(protocolVersion)), headers)
                }
                "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                "tools/list" -> MiniHttpResponse(
                    200, "application/json",
                    jsonRpcResult(id, JSONObject().put("tools", tools))
                )
                "tools/call" -> {
                    val hook = toolsCallHook
                    val hooked = hook?.invoke(req, json)
                    if (hooked != null) return hooked
                    MiniHttpResponse(
                        200, "application/json",
                        jsonRpcResult(id, echoResult(json.getJSONObject("params").optJSONObject("arguments") ?: JSONObject()))
                    )
                }
                else -> MiniHttpResponse(200, "application/json",
                    JSONObject().put("jsonrpc", "2.0").put("id", id)
                        .put("error", JSONObject().put("code", -32601).put("message", "Method not found")).toString())
            }
        }

        fun count(method: String): Int = methodCounts[method]?.get() ?: 0
        fun calls(): List<MiniHttpRequest> = requests.filter { methodOf(it) == "tools/call" }

        companion object {
            fun methodOf(req: MiniHttpRequest): String =
                try { JSONObject(req.body).optString("method") } catch (_: Exception) { "<malformed>" }
        }
    }

    companion object {
        private fun jsonRpcResult(id: Any, result: JSONObject): String =
            JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString()

        private fun initializeResult(protocolVersion: String = "2025-06-18"): JSONObject =
            JSONObject()
                .put("protocolVersion", protocolVersion)
                .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", true)))
                .put("serverInfo", JSONObject().put("name", "mock").put("version", "1"))

        private fun tool(name: String, description: String = "Tool $name"): JSONObject =
            JSONObject().put("name", name).put("description", description)
                .put("inputSchema", JSONObject().put("type", "object"))

        private fun echoResult(args: JSONObject): JSONObject = JSONObject()
            .put("content", JSONArray().put(JSONObject().put("type", "text")
                .put("text", "echo:" + args.optString("q", args.opt("i")?.toString() ?: ""))))
    }

    // ------------------------------------------------------------ 1-3: init, discovery, tool call

    @Test
    fun initializeDiscoveryAndToolCallRoundTripOverHttp() = runBlocking {
        val server = StandardServer()
        val http = MiniHttpServer { server.handler(it) }
        http.start()
        try {
            val transport = McpHttpTransport(testDefinition(http.url("/mcp")))
            val init = transport.initialize()
            assertEquals("2025-06-18", init.protocolVersion)
            assertEquals("sess-1", init.sessionId)
            assertEquals("sess-1", transport.currentSessionId())

            val list = transport.listTools()
            assertEquals(1, list.tools.size)
            assertEquals("echo", list.tools[0].name)

            val call = transport.callTool("echo", JSONObject().put("q", "hello"))
            val text = call.content!!.getJSONObject(0).getString("text")
            assertEquals("echo:hello", text)

            // MCP headers on every request.
            val initReq = server.requests[0]
            assertEquals("application/json, text/event-stream", initReq.headers["accept"])
            assertTrue(
                "content-type=${initReq.headers["content-type"]}",
                initReq.headers["content-type"]!!.startsWith("application/json")
            )
            assertEquals("2025-06-18", initReq.headers["mcp-protocol-version"])
            assertNull("initialize must not carry a session yet", initReq.headers["mcp-session-id"])
            for (req in server.requests.drop(1)) {
                assertEquals("sess-1", req.headers["mcp-session-id"])
                assertEquals("2025-06-18", req.headers["mcp-protocol-version"])
            }

            // JSON-RPC shape and id correlation: every request is 2.0 with a distinct id,
            // and the transport only accepted responses echoing that exact id.
            val ids = server.requests.map {
                JSONObject(it.body).let { b -> if (b.has("id")) b.get("id") else null }
            }.filterNotNull()
            assertTrue("expected multiple correlated ids", ids.size >= 3)
            val callReq = server.requests.first { JSONObject(it.body).optString("method") == "tools/call" }
            val callBody = JSONObject(callReq.body)
            assertEquals("jsonrpc must be 2.0", "2.0", callBody.getString("jsonrpc"))
            assertEquals("tools/call", callBody.getString("method"))
            assertEquals("echo", callBody.getJSONObject("params").getString("name"))
            assertEquals("hello", callBody.getJSONObject("params").getJSONObject("arguments").getString("q"))
        } finally {
            http.close()
        }
    }

    @Test
    fun protocolVersionNegotiatedFromServerIsAdopted() = runBlocking {
        val server = StandardServer(protocolVersion = "2025-03-26")
        val http = MiniHttpServer { server.handler(it) }
        http.start()
        try {
            val transport = McpHttpTransport(testDefinition(http.url("/mcp")))
            transport.initialize()
            assertEquals("2025-03-26", transport.currentProtocolVersion())
            transport.listTools()
            val listReq = server.requests.first { StandardServer.methodOf(it) == "tools/list" }
            assertEquals("2025-03-26", listReq.headers["mcp-protocol-version"])
        } finally {
            http.close()
        }
    }

    @Test
    fun mismatchedResponseIdIsRejected() = runBlocking {
        val http = MiniHttpServer { req ->
            val json = JSONObject(req.body)
            val method = json.optString("method")
            val id = if (json.has("id")) json.getLong("id") else -1L
            when (method) {
                "initialize" -> MiniHttpResponse(200, "application/json", jsonRpcResult(id, initializeResult()),
                    linkedMapOf("Mcp-Session-Id" to "sess-1"))
                "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                else -> MiniHttpResponse(200, "application/json", jsonRpcResult(id + 999, JSONObject().put("tools", JSONArray())))
            }
        }
        http.start()
        try {
            val transport = McpHttpTransport(testDefinition(http.url("/mcp")))
            transport.initialize()
            try {
                transport.listTools()
                fail("expected a protocol error for a mismatched JSON-RPC id")
            } catch (e: McpProtocolException) {
                assertTrue(e.message!!, e.message!!.contains("id did not match"))
            }
        } finally {
            http.close()
        }
    }

    // ------------------------------------------------------------ 4-6: malformed and error responses

    @Test
    fun malformedJsonResponseIsProtocolError() = runBlocking {
        val http = MiniHttpServer { req ->
            val json = JSONObject(req.body)
            val id = if (json.has("id")) json.getLong("id") else -1L
            when (json.optString("method")) {
                "initialize" -> MiniHttpResponse(200, "application/json", jsonRpcResult(id, initializeResult()),
                    linkedMapOf("Mcp-Session-Id" to "sess-1"))
                "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                else -> MiniHttpResponse(200, "application/json", "this is { not json")
            }
        }
        http.start()
        try {
            val transport = McpHttpTransport(testDefinition(http.url("/mcp")))
            transport.initialize()
            try {
                transport.listTools()
                fail("expected a protocol error for malformed JSON")
            } catch (e: McpProtocolException) {
                assertTrue(e.message!!, e.message!!.contains("Invalid JSON-RPC"))
            }
        } finally {
            http.close()
        }
    }

    @Test
    fun nonJsonRpcJsonIsProtocolError() = runBlocking {
        val bodies = listOf(
            // jsonrpc 2.0 but neither method nor result/error: unrecognized message shape.
            """{"jsonrpc":"2.0","id":7,"foo":2}""" to "Unrecognized",
            // Wrong protocol version is rejected before the shape check.
            """{"jsonrpc":"1.0","id":1,"result":{}}""" to "Unsupported"
        )
        for ((body, expected) in bodies) {
            val http = MiniHttpServer { req ->
                val json = JSONObject(req.body)
                val id = if (json.has("id")) json.getLong("id") else -1L
                when (json.optString("method")) {
                    "initialize" -> MiniHttpResponse(200, "application/json", jsonRpcResult(id, initializeResult()),
                        linkedMapOf("Mcp-Session-Id" to "sess-1"))
                    "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                    else -> MiniHttpResponse(200, "application/json", body)
                }
            }
            http.start()
            try {
                val transport = McpHttpTransport(testDefinition(http.url("/mcp")))
                transport.initialize()
                try {
                    transport.listTools()
                    fail("expected a protocol error for body $body")
                } catch (e: McpProtocolException) {
                    assertTrue("got: ${e.message}", e.message!!.contains(expected))
                }
            } finally {
                http.close()
            }
        }
    }

    @Test
    fun httpErrorStatusIsTransportErrorWithRedactedBody() = runBlocking {
        val http = MiniHttpServer { req ->
            val json = JSONObject(req.body)
            when (json.optString("method")) {
                "initialize" -> MiniHttpResponse(200, "application/json",
                    jsonRpcResult(json.getLong("id"), initializeResult()), linkedMapOf("Mcp-Session-Id" to "sess-1"))
                "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                else -> MiniHttpResponse(401, "application/json",
                    """{"error":"Authorization: Bearer secret-token-abc"}""")
            }
        }
        http.start()
        try {
            val transport = McpHttpTransport(testDefinition(http.url("/mcp")))
            transport.initialize()
            try {
                transport.listTools()
                fail("expected a transport error for HTTP 401")
            } catch (e: McpTransportException) {
                val msg = e.message!!
                assertTrue("msg=$msg", msg.contains("401"))
                assertTrue("msg=$msg", msg.contains("[REDACTED]"))
                assertFalse("secret leaked: $msg", msg.contains("secret-token-abc"))
            }
        } finally {
            http.close()
        }
    }

    // ------------------------------------------------------------ 7-9: sessions

    @Test
    fun statelessServerWithoutSessionStillWorks() = runBlocking {
        val server = StandardServer(assignSession = false)
        val http = MiniHttpServer { server.handler(it) }
        http.start()
        try {
            val transport = McpHttpTransport(testDefinition(http.url("/mcp")))
            val init = transport.initialize()
            assertNull(init.sessionId)
            assertNull(transport.currentSessionId())
            transport.listTools()
            transport.callTool("echo", JSONObject().put("q", "x"))
            // No request ever carried a session header, and none required one.
            assertTrue(server.requests.all { it.headers["mcp-session-id"] == null })
            assertEquals(1, server.count("tools/call"))
        } finally {
            http.close()
        }
    }

    @Test
    fun clientCallToolPerformsSessionHandshakeWhenServerRequiresIt() = runBlocking {
        val validSessions = CopyOnWriteArrayList<String>()
        val http = MiniHttpServer { req ->
            val json = try { JSONObject(req.body) } catch (_: Exception) { return@MiniHttpServer MiniHttpResponse(400, "application/json", "{}") }
            val method = json.optString("method")
            val id: Any = if (json.has("id")) json.get("id") else -1
            when (method) {
                "initialize" -> {
                    val sess = "sess-${validSessions.size + 1}"
                    validSessions.add(sess)
                    MiniHttpResponse(200, "application/json", jsonRpcResult(id, initializeResult()),
                        linkedMapOf("Mcp-Session-Id" to sess))
                }
                // Every non-initialize request MUST carry a valid session: this is the
                // stateful Streamable HTTP mode that a raw tools/call without handshake fails.
                else -> {
                    val session = req.headers["mcp-session-id"]
                    if (session == null || session !in validSessions) {
                        MiniHttpResponse(400, "application/json",
                            """{"jsonrpc":"2.0","id":${id.toString()},"error":{"code":-32000,"message":"Session required."}}""")
                    } else if (method == "notifications/initialized") {
                        MiniHttpResponse(202, "application/json", "")
                    } else if (method == "tools/call") {
                        MiniHttpResponse(200, "application/json",
                            jsonRpcResult(id, echoResult(json.getJSONObject("params").optJSONObject("arguments") ?: JSONObject())))
                    } else {
                        MiniHttpResponse(200, "application/json", jsonRpcResult(id, JSONObject().put("tools", JSONArray().put(tool("echo")))))
                    }
                }
            }
        }
        http.start()
        try {
            // No connect(): the very first operation is a tools/call. The client must
            // complete the MCP handshake itself or the server rejects it with HTTP 400.
            val client = McpClient(testDefinition(http.url("/mcp")))
            val result = client.callTool("echo", JSONObject().put("q", "hi"))
            assertTrue("expected success, got: ${result.exceptionOrNull()?.message}", result.isSuccess)
            assertEquals("echo:hi", result.getOrNull()!!.content!!.getJSONObject(0).getString("text"))
            assertTrue("server must have seen initialize first", validSessions.isNotEmpty())
        } finally {
            http.close()
        }
    }

    @Test
    fun expiredSessionDuringCallToolIsRecovered() = runBlocking {
        val initCount = AtomicInteger(0)
        val callCount = AtomicInteger(0)
        val http = MiniHttpServer { req ->
            val json = JSONObject(req.body)
            val method = json.optString("method")
            val id: Any = if (json.has("id")) json.get("id") else -1
            when (method) {
                "initialize" -> {
                    val n = initCount.incrementAndGet()
                    MiniHttpResponse(200, "application/json", jsonRpcResult(id, initializeResult()),
                        linkedMapOf("Mcp-Session-Id" to "sess-$n"))
                }
                "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                "tools/call" -> {
                    val n = callCount.incrementAndGet()
                    if (n == 1) {
                        // First session is immediately expired server-side.
                        MiniHttpResponse(404, "application/json", """{"error":"session expired"}""")
                    } else {
                        MiniHttpResponse(200, "application/json",
                            jsonRpcResult(id, echoResult(json.getJSONObject("params").optJSONObject("arguments") ?: JSONObject())))
                    }
                }
                else -> MiniHttpResponse(200, "application/json", jsonRpcResult(id, JSONObject().put("tools", JSONArray())))
            }
        }
        http.start()
        try {
            val client = McpClient(testDefinition(http.url("/mcp")))
            val result = client.callTool("echo", JSONObject().put("q", "retry"))
            assertTrue("expected recovery, got: ${result.exceptionOrNull()?.message}", result.isSuccess)
            assertEquals("echo:retry", result.getOrNull()!!.content!!.getJSONObject(0).getString("text"))
            assertEquals("one initial handshake plus one re-initialize", 2, initCount.get())
            assertEquals("first call expired, second retried", 2, callCount.get())
        } finally {
            http.close()
        }
    }

    // ------------------------------------------------------------ 10-13: failure modes and bounds

    @Test
    fun serverDisconnectMidRequestFailsCleanlyAndTransportRecovers() = runBlocking {
        val callCount = AtomicInteger(0)
        val http = MiniHttpServer { req ->
            val json = JSONObject(req.body)
            val method = json.optString("method")
            val id: Any = if (json.has("id")) json.get("id") else -1
            when (method) {
                "initialize" -> MiniHttpResponse(200, "application/json", jsonRpcResult(id, initializeResult()),
                    linkedMapOf("Mcp-Session-Id" to "sess-1"))
                "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                "tools/call" -> {
                    if (callCount.incrementAndGet() == 1) {
                        MiniHttpResponse(200, "application/json", "", disconnect = true)
                    } else {
                        MiniHttpResponse(200, "application/json",
                            jsonRpcResult(id, echoResult(json.getJSONObject("params").optJSONObject("arguments") ?: JSONObject())))
                    }
                }
                else -> MiniHttpResponse(200, "application/json", jsonRpcResult(id, JSONObject().put("tools", JSONArray())))
            }
        }
        http.start()
        try {
            // retryOnConnectionFailure off: a dropped connection must surface as an error,
            // not be silently re-sent (the assertion below depends on exactly one attempt).
            val noRetryClient = McpHttpTransport.defaultClient().newBuilder()
                .retryOnConnectionFailure(false)
                .build()
            val transport = McpHttpTransport(testDefinition(http.url("/mcp")), baseClient = noRetryClient)
            transport.initialize()
            try {
                transport.callTool("echo", JSONObject().put("q", "one"))
                fail("expected a transport error for a dropped connection")
            } catch (e: McpTransportException) {
                assertNotNull(e.message)
            }
            // The failure must not corrupt session state: the next call works unchanged.
            assertEquals("sess-1", transport.currentSessionId())
            val retry = transport.callTool("echo", JSONObject().put("q", "two"))
            assertEquals("echo:two", retry.content!!.getJSONObject(0).getString("text"))
        } finally {
            http.close()
        }
    }

    @Test
    fun oversizedResponseIsRejectedAndBoundedResponseSucceeds() = runBlocking {
        val bigDescription = "x".repeat(600_000)
        val okDescription = "y".repeat(100_000)
        var mode = "big"
        val http = MiniHttpServer { req ->
            val json = JSONObject(req.body)
            val id: Any = if (json.has("id")) json.get("id") else -1
            when (json.optString("method")) {
                "initialize" -> MiniHttpResponse(200, "application/json", jsonRpcResult(id, initializeResult()),
                    linkedMapOf("Mcp-Session-Id" to "sess-1"))
                "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                "tools/list" -> {
                    val description = if (mode == "big") bigDescription else okDescription
                    MiniHttpResponse(200, "application/json",
                        jsonRpcResult(id, JSONObject().put("tools", JSONArray().put(tool("echo", description)))))
                }
                else -> MiniHttpResponse(200, "application/json", jsonRpcResult(id, JSONObject()))
            }
        }
        http.start()
        try {
            val transport = McpHttpTransport(testDefinition(http.url("/mcp")))
            transport.initialize()
            try {
                transport.listTools()
                fail("expected rejection of an oversized response")
            } catch (e: McpTransportException) {
                assertTrue("msg=${e.message}", e.message!!.contains("size limit"))
            }
            mode = "ok"
            val list = transport.listTools()
            assertEquals(okDescription, list.tools[0].description)
        } finally {
            http.close()
        }
    }

    @Test
    fun concurrentToolCallsShareSessionWithoutCorruption() = runBlocking {
        val seenSessions = CopyOnWriteArrayList<String?>()
        val seenIds = CopyOnWriteArrayList<Any>()
        val http = MiniHttpServer { req ->
            val json = JSONObject(req.body)
            val method = json.optString("method")
            val id: Any = if (json.has("id")) json.get("id") else -1
            when (method) {
                "initialize" -> MiniHttpResponse(200, "application/json", jsonRpcResult(id, initializeResult()),
                    linkedMapOf("Mcp-Session-Id" to "sess-1"))
                "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                "tools/call" -> {
                    seenSessions.add(req.headers["mcp-session-id"])
                    seenIds.add(id)
                    val i = json.getJSONObject("params").getJSONObject("arguments").optInt("i", -1)
                    MiniHttpResponse(200, "application/json",
                        jsonRpcResult(id, JSONObject().put("content", JSONArray()
                            .put(JSONObject().put("type", "text").put("text", "i=$i")))))
                }
                else -> MiniHttpResponse(200, "application/json", jsonRpcResult(id, JSONObject().put("tools", JSONArray())))
            }
        }
        http.start()
        try {
            val transport = McpHttpTransport(testDefinition(http.url("/mcp")))
            transport.initialize()
            val results = coroutineScope {
                (1..8).map { i ->
                    async { transport.callTool("echo", JSONObject().put("i", i)) }
                }.awaitAll()
            }
            // Every response must carry its own request's data: no cross-talk between
            // concurrent calls sharing one transport/session.
            val texts = results.map { it.content!!.getJSONObject(0).getString("text") }.toSet()
            assertEquals((1..8).map { "i=$it" }.toSet(), texts)
            assertEquals(8, seenSessions.size)
            assertTrue("every concurrent call must reuse the session", seenSessions.all { it == "sess-1" })
            assertEquals("every request id must be distinct", 8, seenIds.distinct().size)
        } finally {
            http.close()
        }
    }

    @Test
    fun failedRequestLeavesSessionUsableForNextCall() = runBlocking {
        val callCount = AtomicInteger(0)
        val http = MiniHttpServer { req ->
            val json = JSONObject(req.body)
            val method = json.optString("method")
            val id: Any = if (json.has("id")) json.get("id") else -1
            when (method) {
                "initialize" -> MiniHttpResponse(200, "application/json", jsonRpcResult(id, initializeResult()),
                    linkedMapOf("Mcp-Session-Id" to "sess-1"))
                "notifications/initialized" -> MiniHttpResponse(202, "application/json", "")
                "tools/call" -> {
                    if (callCount.incrementAndGet() == 1) {
                        MiniHttpResponse(200, "application/json", "<html>totally not json</html>")
                    } else {
                        MiniHttpResponse(200, "application/json",
                            jsonRpcResult(id, echoResult(json.getJSONObject("params").optJSONObject("arguments") ?: JSONObject())))
                    }
                }
                else -> MiniHttpResponse(200, "application/json", jsonRpcResult(id, JSONObject().put("tools", JSONArray())))
            }
        }
        http.start()
        try {
            val transport = McpHttpTransport(testDefinition(http.url("/mcp")))
            transport.initialize()
            try {
                transport.callTool("echo", JSONObject().put("q", "bad"))
                fail("expected a protocol error")
            } catch (_: McpProtocolException) {
                // expected
            }
            assertEquals("failed call must not drop the session", "sess-1", transport.currentSessionId())
            val ok = transport.callTool("echo", JSONObject().put("q", "good"))
            assertEquals("echo:good", ok.content!!.getJSONObject(0).getString("text"))
        } finally {
            http.close()
        }
    }

    // ------------------------------------------------------------ 14-16: SSRF / DNS rebinding

    private fun validationTransport(
        resolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }
    ): McpHttpTransport =
        McpHttpTransport(
            McpServerDefinition(id = UUID.randomUUID().toString(), name = "v", endpoint = "https://example.com/mcp"),
            addressResolver = resolver
        )

    private fun expectSecurityError(block: () -> Unit, label: String) {
        try {
            block()
            fail("expected security rejection: $label")
        } catch (e: McpSecurityException) {
            assertNotNull(e.message)
        }
    }

    @Test
    fun endpointValidationRejectsUnsafeUrls() {
        val t = validationTransport()
        expectSecurityError({ t.validateEndpointUri("https://user:pass@example.com/mcp", false, false) }, "userinfo credentials")
        expectSecurityError({ t.validateEndpointUri("https://example.com/mcp#frag", false, false) }, "fragment")
        expectSecurityError({ t.validateEndpointUri("http://example.com/mcp", false, false) }, "plain http")
        expectSecurityError({ t.validateEndpointUri("https://10.1.2.3/mcp", false, false) }, "private literal")
        expectSecurityError({ t.validateEndpointUri("https://169.254.169.254/latest/meta-data", false, false) }, "cloud metadata IP")
        expectSecurityError({ t.validateEndpointUri("http://127.0.0.1/mcp", false, false) }, "loopback http without opt-in")
        // A hostname that resolves (via injected DNS) to a private address is rejected.
        val privateResolver = { host: String -> listOf(InetAddress.getByAddress(byteArrayOf(10, 0, 0, 5))) }
        val t2 = validationTransport(privateResolver)
        expectSecurityError({ t2.validateEndpointUri("https://internal.example/mcp", false, false) }, "hostname resolving private")
        // Approved shapes still pass.
        t.validateEndpointUri("https://8.8.8.8/mcp", false, false)
        t.validateEndpointUri("http://127.0.0.1/mcp", true, false)
    }

    @Test
    fun dnsRebindingBetweenValidationAndConnectionIsBlocked() = runBlocking {
        // Deterministic TOCTOU simulation: the first resolution (endpoint validation)
        // returns a public address; every later resolution (OkHttp's socket connection)
        // returns a private one — exactly what a rebinding DNS server would do.
        val calls = AtomicInteger(0)
        val resolver = { _: String ->
            val n = calls.incrementAndGet()
            if (n == 1) listOf(InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))
            else listOf(InetAddress.getByAddress(byteArrayOf(10, 0, 0, 5)))
        }
        val transport = McpHttpTransport(
            McpServerDefinition(
                id = UUID.randomUUID().toString(),
                name = "rebind",
                endpoint = "https://rebind.test/mcp",
                timeoutMs = 5_000L
            ),
            addressResolver = resolver
        )
        try {
            transport.initialize()
            fail("expected the rebound connection to be blocked")
        } catch (e: McpSecurityException) {
            fail("endpoint validation should have passed (public first answer): ${e.message}")
        } catch (e: McpTransportException) {
            val msg = e.message.orEmpty()
            assertTrue("msg=$msg", msg.contains("not allowed"))
        }
        assertTrue("connection-time resolution must have happened (got ${calls.get()})", calls.get() >= 2)
    }

    @Test
    fun connectionAddressValidatorBlocksPrivateAndAllowsPublicAddresses() {
        val t = validationTransport()
        fun addr(v4: IntArray): InetAddress = InetAddress.getByAddress(v4.map { it.toByte() }.toByteArray())
        fun addr6(groups: IntArray): InetAddress =
            InetAddress.getByAddress(ByteArray(16) { i -> groups[i / 2].let { g -> (if (i % 2 == 0) g shr 8 else g).toByte() } })

        // Public IPv4 and IPv6 are allowed for any host.
        t.validateConnectionAddresses("example.com", listOf(addr(intArrayOf(8, 8, 8, 8))))
        t.validateConnectionAddresses("example.com", listOf(addr(intArrayOf(93, 184, 216, 34))))
        t.validateConnectionAddresses("example.com", listOf(addr6(intArrayOf(0x26, 0x06, 0x47, 0x00, 0, 0, 0, 0))))

        // Private / reserved IPv4 forms are blocked for non-loopback hosts.
        for (ip in listOf(
            intArrayOf(10, 0, 0, 1), intArrayOf(172, 16, 5, 5), intArrayOf(192, 168, 1, 1),
            intArrayOf(169, 254, 169, 254), intArrayOf(100, 64, 0, 1), intArrayOf(127, 0, 0, 1),
            intArrayOf(0, 0, 0, 0), intArrayOf(224, 0, 0, 1)
        )) {
            try {
                t.validateConnectionAddresses("example.com", listOf(addr(ip)))
                fail("expected block for ${ip.joinToString(".")}")
            } catch (e: McpAddressBlockedException) {
                assertNotNull(e.message)
            }
        }

        // Loopback answers are only allowed for loopback endpoint hosts (rebind-to-loopback
        // from a public hostname is blocked; a legitimate localhost connection still works).
        try {
            t.validateConnectionAddresses("example.com", listOf(addr(intArrayOf(127, 0, 0, 1))))
            fail("expected block for rebind to loopback")
        } catch (e: McpAddressBlockedException) {
            assertNotNull(e.message)
        }
        t.validateConnectionAddresses("localhost", listOf(addr(intArrayOf(127, 0, 0, 1))))
        t.validateConnectionAddresses("127.0.0.1", listOf(addr(intArrayOf(127, 0, 0, 1))))

        // IPv6 ULA / link-local blocked; ::1 loopback treated as loopback.
        try {
            t.validateConnectionAddresses("example.com", listOf(addr6(intArrayOf(0xfc, 0x00, 0, 0, 0, 0, 0, 1))))
            fail("expected block for IPv6 ULA")
        } catch (e: McpAddressBlockedException) {
            assertNotNull(e.message)
        }
        try {
            t.validateConnectionAddresses("example.com", listOf(addr6(intArrayOf(0xfe80, 0, 0, 0, 0, 0, 0, 1))))
            fail("expected block for IPv6 link-local")
        } catch (e: McpAddressBlockedException) {
            assertNotNull(e.message)
        }
        val loopback6 = InetAddress.getByAddress(ByteArray(16).also { it[15] = 1 })
        try {
            t.validateConnectionAddresses("example.com", listOf(loopback6))
            fail("expected block for rebind to IPv6 loopback")
        } catch (e: McpAddressBlockedException) {
            assertNotNull(e.message)
        }
        t.validateConnectionAddresses("localhost", listOf(loopback6))

        // The explicit escape hatch still allows private hosts.
        val permissive = McpHttpTransport(
            McpServerDefinition(id = UUID.randomUUID().toString(), name = "p", endpoint = "https://example.com/mcp"),
            allowPrivateHosts = true
        )
        permissive.validateConnectionAddresses("example.com", listOf(addr(intArrayOf(10, 0, 0, 1))))
    }
}
