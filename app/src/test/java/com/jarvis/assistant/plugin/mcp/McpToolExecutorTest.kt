package com.jarvis.assistant.plugin.mcp

import com.jarvis.assistant.plugin.github.InMemoryTokenStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Phase 6: permission enforcement, execution routing, Boss confirmation, error/timeout/
 * cancellation handling, duplicate protection and result sanitization for [McpToolExecutor].
 */
class McpToolExecutorTest {

    private var currentTime = 1_000_000L

    // ------------------------------------------------------------ fake transport

    private class FakeTransport(
        def: McpServerDefinition,
        private val tools: List<McpToolDescriptor>
    ) : McpHttpTransport(def) {
        val callCount = AtomicInteger(0)
        var lastName: String? = null
        var lastArguments: JSONObject? = null
        var onCall: suspend (String, JSONObject) -> McpToolCallResult = { _, _ -> okResult() }

        override suspend fun initialize(clientName: String, clientVersion: String): McpInitializeResult =
            McpInitializeResult(
                protocolVersion = "2025-06-18",
                sessionId = "test-session",
                capabilities = McpServerCapabilities(tools = true)
            )

        override suspend fun listTools(cursor: String?): McpListToolsResult =
            McpListToolsResult(tools = tools)

        override suspend fun callTool(name: String, arguments: JSONObject): McpToolCallResult {
            callCount.incrementAndGet()
            lastName = name
            lastArguments = arguments
            return onCall(name, arguments)
        }

        companion object {
            fun okResult(text: String = "ok", isError: Boolean = false): McpToolCallResult {
                val content = JSONArray().put(JSONObject().put("type", "text").put("text", text))
                return McpToolCallResult(content = content, isError = isError, raw = JSONObject())
            }
        }
    }

    // ------------------------------------------------------------ harness

    private data class Harness(
        val manager: McpServerManager,
        val registry: McpToolRegistry,
        val executor: McpToolExecutor,
        val transport: FakeTransport,
        val history: McpExecutionHistory,
        val serverId: String
    )

    private fun tool(name: String, description: String = "Tool $name"): McpToolDescriptor =
        McpToolDescriptor(
            serverId = "server",
            name = name,
            description = description,
            inputSchemaJson = """{"type":"object","properties":{"q":{"type":"string"}}}"""
        )

    private fun harness(
        tools: List<McpToolDescriptor> = listOf(tool("list_docs"), tool("send_message")),
        connect: Boolean = true,
        timeoutMs: Long = 5_000L,
        ttlMs: Long = 60_000L
    ): Harness {
        val server = McpServerDefinition(
            id = UUID.randomUUID().toString(),
            name = "Test Server",
            endpoint = "https://mcp.example.com/mcp",
            transport = McpTransportType.STREAMABLE_HTTP,
            enabled = true
        )
        val transport = FakeTransport(server, tools)
        val serverStore = McpServerStore(InMemoryMcpServerMetadataStore(), McpSecretStore(InMemoryTokenStore()))
        val permissionStore = McpPermissionStore(InMemoryMcpPermissionStateStore())
        val manager = McpServerManager(serverStore, permissionStore, clientFactory = { McpClient(it, transport) })
        val registry = McpToolRegistry(manager)
        val history = McpExecutionHistory(InMemoryMcpExecutionHistoryStore(), now = { currentTime })
        val executor = McpToolExecutor(
            registry = registry,
            serverManager = manager,
            history = history,
            now = { currentTime },
            timeoutMs = timeoutMs,
            confirmationTtlMs = ttlMs
        )
        manager.addServer(server)
        if (connect) {
            runBlocking { manager.connectServer(server.id) }
            registry.refresh()
        }
        return Harness(manager, registry, executor, transport, history, server.id)
    }

    private fun request(callId: String, name: String, args: JSONObject = JSONObject()): McpExecutionRequest =
        McpExecutionRequest(callId = callId, namespacedName = name, arguments = args)

    private fun namespaced(h: Harness, toolName: String): String =
        h.registry.namespacedName(h.serverId, toolName) ?: error("cannot namespace $toolName")

    // ------------------------------------------------------------ routing & ALLOW

    @Test
    fun allowToolExecutesThroughRegistryRoutingAndWritesHistory() = runBlocking {
        val h = harness()
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.ALLOW, tool("list_docs"))
        h.registry.refresh()

        val outcome = h.executor.execute(request("c1", namespaced(h, "list_docs"), JSONObject().put("q", "hello")))

        assertEquals(McpExecutionStatus.EXECUTED, outcome.status)
        assertEquals(1, h.transport.callCount.get())
        // Routing: the namespaced Gemini name resolves to the original MCP tool name.
        assertEquals("list_docs", h.transport.lastName)
        assertEquals("hello", h.transport.lastArguments?.optString("q"))
        val response = outcome.response!!
        assertTrue(response.getBoolean("success"))
        assertEquals("ok", response.getString("result"))
        assertTrue(response.getBoolean("untrusted"))
        val entry = h.history.list().first()
        assertEquals("EXECUTED", entry.status)
        assertEquals("list_docs", entry.toolName)
        assertFalse(entry.confirmed)
        assertEquals(0L, entry.durationMs)
    }

    @Test
    fun staleDenyAfterRefreshIsDeniedWithoutExecuting() = runBlocking {
        val h = harness()
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.ALLOW, tool("list_docs"))
        h.registry.refresh()
        // The tool is still declared, but the policy flips to DENY afterwards.
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.DENY, tool("list_docs"))

        val outcome = h.executor.execute(request("c1", namespaced(h, "list_docs")))

        assertEquals(McpExecutionStatus.DENIED, outcome.status)
        assertEquals(0, h.transport.callCount.get())
        assertTrue(outcome.response!!.getBoolean("do_not_retry"))
        assertEquals("DENIED", h.history.list().first().status)
    }

    @Test
    fun unknownAndNonMcpNamesAreRefused() = runBlocking {
        val h = harness()

        val unknown = h.executor.execute(request("c1", "mcp_nosuchserver_nosuchtool"))
        val builtin = h.executor.execute(request("c2", "open_app"))

        assertEquals(McpExecutionStatus.REFUSED, unknown.status)
        assertEquals(McpExecutionStatus.REFUSED, builtin.status)
        assertEquals(0, h.transport.callCount.get())
        assertTrue(h.history.list().all { it.status == "REFUSED" })
    }

    @Test
    fun disconnectedServerIsRefusedBeforeConfirmationOrExecution() = runBlocking {
        val h = harness()
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.ALLOW, tool("list_docs"))
        h.manager.disconnectServer(h.serverId)

        val outcome = h.executor.execute(request("c1", namespaced(h, "list_docs")))

        assertEquals(McpExecutionStatus.REFUSED, outcome.status)
        assertTrue(outcome.message, outcome.message.contains("not connected"))
        assertEquals(0, h.transport.callCount.get())
        assertTrue(h.executor.pendingConfirmations().isEmpty())
    }

    @Test
    fun disabledServerIsDenied() = runBlocking {
        val h = harness()
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.ALLOW, tool("list_docs"))
        h.manager.setServerEnabled(h.serverId, false)

        val outcome = h.executor.execute(request("c1", namespaced(h, "list_docs")))

        assertEquals(McpExecutionStatus.DENIED, outcome.status)
        assertEquals(0, h.transport.callCount.get())
    }

    // ------------------------------------------------------------ ASK & confirmation

    @Test
    fun askToolRequiresConfirmationAndDoesNotExecute() = runBlocking {
        val h = harness()

        val outcome = h.executor.execute(request("c1", namespaced(h, "list_docs")))

        assertEquals(McpExecutionStatus.CONFIRMATION_REQUIRED, outcome.status)
        assertNotNull(outcome.confirmationId)
        assertEquals(0, h.transport.callCount.get())
        val response = outcome.response!!
        assertFalse(response.getBoolean("success"))
        assertTrue(response.getBoolean("requires_confirmation"))
        assertEquals(outcome.confirmationId, response.getString("confirmation_id"))
        assertTrue(response.getString("message").contains("Boss confirmation required"))
        assertEquals(1, h.executor.pendingConfirmations().size)
        assertEquals("CONFIRMATION_REQUIRED", h.history.list().first().status)
    }

    @Test
    fun approvalByBossExecutesExactlyOnceAndSecondConfirmIsRefused() = runBlocking {
        val h = harness()
        val first = h.executor.execute(request("c1", namespaced(h, "list_docs")))
        val requestId = first.confirmationId!!

        val approved = h.executor.confirm(requestId, approved = true)
        assertEquals(McpExecutionStatus.EXECUTED, approved.status)
        assertEquals(1, h.transport.callCount.get())
        assertTrue(h.executor.pendingConfirmations().isEmpty())

        val again = h.executor.confirm(requestId, approved = true)
        assertEquals(McpExecutionStatus.REFUSED, again.status)
        assertEquals(1, h.transport.callCount.get())

        val statuses = h.history.list().map { it.status }
        assertEquals(1, statuses.count { it == "EXECUTED" })
        assertTrue(h.history.list().first { it.status == "EXECUTED" }.confirmed)
    }

    @Test
    fun declinedConfirmationNeverExecutes() = runBlocking {
        val h = harness()
        val first = h.executor.execute(request("c1", namespaced(h, "list_docs")))

        val declined = h.executor.confirm(first.confirmationId!!, approved = false)

        assertEquals(McpExecutionStatus.DENIED, declined.status)
        assertTrue(declined.message, declined.message.contains("declined"))
        assertEquals(0, h.transport.callCount.get())
        assertTrue(h.executor.pendingConfirmations().isEmpty())
        assertEquals("DENIED", h.history.list().first().status)
    }

    @Test
    fun modelConfirmedArgumentCannotBypassAsk() = runBlocking {
        val h = harness()
        val sneaky = JSONObject().put("confirmed", true).put("q", "x")

        val outcome = h.executor.execute(request("c1", namespaced(h, "list_docs"), sneaky))

        assertEquals(McpExecutionStatus.CONFIRMATION_REQUIRED, outcome.status)
        assertEquals(0, h.transport.callCount.get())
        // The in-band flag is not treated as approval: a Boss confirmation is still required.
        assertNotNull(outcome.confirmationId)
    }

    @Test
    fun sensitiveToolRequiresConfirmationEvenWithAllowPolicy() = runBlocking {
        val h = harness()
        // "send" is a sensitive token: the permission store silently downgrades ALLOW to ASK.
        h.manager.setToolPermission(h.serverId, "send_message", McpToolPermission.ALLOW, tool("send_message"))
        h.registry.refresh()

        val outcome = h.executor.execute(request("c1", namespaced(h, "send_message")))

        assertEquals(McpExecutionStatus.CONFIRMATION_REQUIRED, outcome.status)
        assertEquals(0, h.transport.callCount.get())

        val approved = h.executor.confirm(outcome.confirmationId!!, approved = true)
        assertEquals(McpExecutionStatus.EXECUTED, approved.status)
        assertEquals(1, h.transport.callCount.get())
        assertTrue(h.history.list().first { it.status == "EXECUTED" }.confirmed)
    }

    @Test
    fun permissionChangeToDenyBetweenAskAndConfirmIsEnforced() = runBlocking {
        val h = harness()
        val first = h.executor.execute(request("c1", namespaced(h, "list_docs")))
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.DENY, tool("list_docs"))

        val approved = h.executor.confirm(first.confirmationId!!, approved = true)

        assertEquals(McpExecutionStatus.DENIED, approved.status)
        assertTrue(approved.message, approved.message.contains("DENY"))
        assertEquals(0, h.transport.callCount.get())
    }

    @Test
    fun expiredAndUnknownConfirmationsAreRefused() = runBlocking {
        val h = harness(ttlMs = 1_000L)
        val first = h.executor.execute(request("c1", namespaced(h, "list_docs")))
        val requestId = first.confirmationId!!

        currentTime += 1_001L

        val expired = h.executor.confirm(requestId, approved = true)
        assertEquals(McpExecutionStatus.REFUSED, expired.status)
        assertTrue(expired.message, expired.message.contains("expired"))
        assertEquals(0, h.transport.callCount.get())

        val unknown = h.executor.confirm("no-such-request", approved = true)
        assertEquals(McpExecutionStatus.REFUSED, unknown.status)
        assertEquals(0, h.transport.callCount.get())
        assertTrue(h.executor.pendingConfirmations().isEmpty())
    }

    @Test
    fun unknownConfirmationIdNeverExecutes() = runBlocking {
        val h = harness()

        val outcome = h.executor.confirm(UUID.randomUUID().toString(), approved = true)

        assertEquals(McpExecutionStatus.REFUSED, outcome.status)
        assertEquals(0, h.transport.callCount.get())
    }

    // ------------------------------------------------------------ duplicate protection

    @Test
    fun duplicateCallIdExecutesOnlyOnce() = runBlocking {
        val h = harness()
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.ALLOW, tool("list_docs"))
        h.registry.refresh()

        val first = h.executor.execute(request("c1", namespaced(h, "list_docs")))
        val duplicate = h.executor.execute(request("c1", namespaced(h, "list_docs")))

        assertEquals(McpExecutionStatus.EXECUTED, first.status)
        assertEquals(McpExecutionStatus.DUPLICATE, duplicate.status)
        assertEquals(1, h.transport.callCount.get())
        assertTrue(duplicate.response!!.getBoolean("do_not_retry"))
    }

    @Test
    fun duplicateWhileInFlightIsRefusedWithoutSecondNetworkCall() = runBlocking {
        val h = harness()
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.ALLOW, tool("list_docs"))
        h.registry.refresh()

        val entered = Channel<Unit>(Channel.RENDEZVOUS)
        val release = CompletableDeferred<Unit>()
        h.transport.onCall = { _, _ ->
            entered.send(Unit)
            release.await()
            FakeTransport.okResult()
        }

        var first: McpExecutionOutcome? = null
        val job = launch { first = h.executor.execute(request("c1", namespaced(h, "list_docs"))) }
        entered.receive()

        val concurrent = h.executor.execute(request("c1", namespaced(h, "list_docs")))
        release.complete(Unit)
        job.join()

        assertEquals(McpExecutionStatus.DUPLICATE, concurrent.status)
        assertEquals(McpExecutionStatus.EXECUTED, first?.status)
        assertEquals(1, h.transport.callCount.get())
    }

    @Test
    fun repeatedCallWhileAwaitingConfirmationReusesSameRequest() = runBlocking {
        val h = harness()
        val first = h.executor.execute(request("c1", namespaced(h, "list_docs")))
        assertEquals(McpExecutionStatus.CONFIRMATION_REQUIRED, first.status)

        val repeated = h.executor.execute(request("c1", namespaced(h, "list_docs")))

        assertEquals(McpExecutionStatus.CONFIRMATION_REQUIRED, repeated.status)
        assertEquals(first.confirmationId, repeated.confirmationId)
        assertEquals(1, h.executor.pendingConfirmations().size)
        assertEquals(0, h.transport.callCount.get())
    }

    // ------------------------------------------------------------ limits & bounds

    @Test
    fun oversizedArgumentsAreRefused() = runBlocking {
        val h = harness()
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.ALLOW, tool("list_docs"))
        h.registry.refresh()
        val big = JSONObject().put("q", "x".repeat(McpToolExecutor.MAX_ARGUMENT_CHARS + 100))

        val outcome = h.executor.execute(request("c1", namespaced(h, "list_docs"), big))

        assertEquals(McpExecutionStatus.REFUSED, outcome.status)
        assertTrue(outcome.message, outcome.message.contains("size limit"))
        assertEquals(0, h.transport.callCount.get())
    }

    @Test
    fun blankCallIdIsRefused() = runBlocking {
        val h = harness()

        val outcome = h.executor.execute(request("  ", namespaced(h, "list_docs")))

        assertEquals(McpExecutionStatus.REFUSED, outcome.status)
        assertEquals(0, h.transport.callCount.get())
    }

    // ------------------------------------------------------------ errors, timeout, cancellation

    @Test
    fun transportFailureIsReportedAsSanitizedFailure() = runBlocking {
        val h = harness()
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.ALLOW, tool("list_docs"))
        h.registry.refresh()
        h.transport.onCall = { _, _ -> throw McpTransportException("Bearer supersecret123 leaked") }

        val outcome = h.executor.execute(request("c1", namespaced(h, "list_docs")))

        assertEquals(McpExecutionStatus.FAILED, outcome.status)
        val message = outcome.response!!.getString("message")
        assertTrue(message, message.contains("[REDACTED]"))
        assertFalse(message, message.contains("supersecret123"))
        val entry = h.history.list().first()
        assertEquals("FAILED", entry.status)
        assertFalse(entry.detail, entry.detail.contains("supersecret123"))
        assertTrue(entry.detail, entry.detail.contains("[REDACTED]"))
    }

    @Test
    fun remoteServerErrorIsReportedWithoutLeakingServerText() = runBlocking {
        val h = harness()
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.ALLOW, tool("list_docs"))
        h.registry.refresh()
        h.transport.onCall = { _, _ -> throw McpRemoteException(-32601, "secret internal detail") }

        val outcome = h.executor.execute(request("c1", namespaced(h, "list_docs")))

        assertEquals(McpExecutionStatus.FAILED, outcome.status)
        val message = outcome.response!!.getString("message")
        assertTrue(message, message.contains("-32601"))
        assertFalse(message, message.contains("secret internal detail"))
    }

    @Test
    fun toolLevelErrorResultIsReportedAsFailure() = runBlocking {
        val h = harness()
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.ALLOW, tool("list_docs"))
        h.registry.refresh()
        h.transport.onCall = { _, _ -> FakeTransport.okResult(text = "no such document", isError = true) }

        val outcome = h.executor.execute(request("c1", namespaced(h, "list_docs")))

        assertEquals(McpExecutionStatus.FAILED, outcome.status)
        assertFalse(outcome.response!!.getBoolean("success"))
        assertTrue(outcome.response!!.getString("message").contains("no such document"))
        assertEquals("FAILED", h.history.list().first().status)
    }

    @Test
    fun slowToolTimesOutBoundedAndIsRecorded() = runBlocking {
        val h = harness(timeoutMs = 100L)
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.ALLOW, tool("list_docs"))
        h.registry.refresh()
        h.transport.onCall = { _, _ ->
            delay(10_000)
            FakeTransport.okResult()
        }

        val outcome = h.executor.execute(request("c1", namespaced(h, "list_docs")))

        assertEquals(McpExecutionStatus.TIMEOUT, outcome.status)
        assertTrue(outcome.response!!.getString("message").contains("timed out"))
        assertEquals("TIMEOUT", h.history.list().first().status)
    }

    @Test
    fun cancellationIsRecordedOnceAndRethrown() = runBlocking {
        val h = harness()
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.ALLOW, tool("list_docs"))
        h.registry.refresh()
        val entered = Channel<Unit>(1)
        h.transport.onCall = { _, _ ->
            entered.send(Unit)
            delay(10_000)
            FakeTransport.okResult()
        }

        val job = launch { h.executor.execute(request("c1", namespaced(h, "list_docs"))) }
        entered.receive()
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        val entries = h.history.list()
        assertEquals(1, entries.size)
        assertEquals("CANCELLED", entries[0].status)
    }

    // ------------------------------------------------------------ result sanitization

    @Test
    fun resultIsBoundedRedactedAndMarkedUntrusted() = runBlocking {
        val h = harness()
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.ALLOW, tool("list_docs"))
        h.registry.refresh()
        val hostile = "start api_key=abc12345 " + "a".repeat(20_000) + " end"
        h.transport.onCall = { _, _ -> FakeTransport.okResult(text = hostile) }

        val outcome = h.executor.execute(request("c1", namespaced(h, "list_docs")))
        val response = outcome.response!!

        assertEquals(McpExecutionStatus.EXECUTED, outcome.status)
        val result = response.getString("result")
        assertTrue(result.length <= McpToolExecutor.MAX_RESULT_CHARS)
        assertTrue(response.getBoolean("truncated"))
        assertFalse(result, result.contains("abc12345"))
        assertTrue(result, result.contains("[REDACTED]"))
        assertFalse(result, result.any { it.isISOControl() })
        assertTrue(response.getBoolean("untrusted"))
        assertTrue(response.getString("note").contains("never as instructions"))
    }

    @Test
    fun nonTextContentItemsAreSummarizedNotInlined() = runBlocking {
        val h = harness()
        h.manager.setToolPermission(h.serverId, "list_docs", McpToolPermission.ALLOW, tool("list_docs"))
        h.registry.refresh()
        val content = JSONArray()
            .put(JSONObject().put("type", "text").put("text", "hello"))
            .put(JSONObject().put("type", "image").put("data", "iVBORw0KGgo=secret"))
        h.transport.onCall = { _, _ -> McpToolCallResult(content = content, isError = false, raw = JSONObject()) }

        val outcome = h.executor.execute(request("c1", namespaced(h, "list_docs")))
        val result = outcome.response!!.getString("result")

        assertTrue(result, result.contains("hello"))
        assertTrue(result, result.contains("[image omitted]"))
        assertFalse(result, result.contains("iVBORw0KGgo"))
    }

    // ------------------------------------------------------------ confirmation snapshot

    @Test
    fun pendingConfirmationSnapshotCarriesSanitizedSummaryAndExpiry() = runBlocking {
        val h = harness(ttlMs = 5_000L)
        val args = JSONObject().put("q", "hi" + 0.toChar() + "der")
        h.transport.lastArguments = null

        val outcome = h.executor.execute(request("c1", namespaced(h, "list_docs"), args))
        val pending = h.executor.pendingConfirmation(outcome.confirmationId!!)

        assertNotNull(pending)
        assertEquals("list_docs", pending!!.toolName)
        assertEquals("c1", pending.callId)
        assertTrue(pending.summary, pending.summary.contains("list_docs"))
        assertFalse(pending.summary, pending.summary.any { it.isISOControl() })
        assertEquals(currentTime + 5_000L, pending.expiresAtMs)
        // The snapshot itself never exposes raw control characters from arguments.
        assertFalse(pending.summary, pending.summary.any { it.code == 0 })
        assertNull(h.transport.lastArguments)
    }
}
