package com.jarvis.assistant.network

import com.jarvis.assistant.plugin.mcp.McpDeclarationSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Phase 7: Gemini Live reconnect trigger for MCP registry changes.
 *
 * Gemini Live has no in-session tool-update message, so a live session whose MCP registry
 * generation changed must be closed (code 1000, "MCP tool registry changed") to let the
 * existing reconnect path rebuild the setup payload. This suite drives
 * [GeminiLiveWebSocket.notifyMcpRegistryChanged] directly against a recorded WebSocket
 * stand-in and asserts exactly when the close happens (and when it must not).
 *
 * Honest limitation: the real reconnect (new WebSocket dial + setup message to Google) is
 * not exercised here — it requires a live Gemini session. What is verified is the trigger
 * logic that decides to reconnect.
 */
class GeminiLiveMcpReconnectTest {

    /** Records close() calls; other WebSocket methods are inert. */
    private class RecordingWebSocket {
        val closes = mutableListOf<Pair<Int, String?>>()
        val socket: Any = Proxy.newProxyInstance(
            okhttp3.WebSocket::class.java.classLoader,
            arrayOf(okhttp3.WebSocket::class.java)
        ) { _, method, args ->
            when (method.name) {
                "close" -> {
                    val code = args?.getOrNull(0) as? Int ?: -1
                    val reason = args?.getOrNull(1) as? String?
                    closes.add(code to reason)
                    true
                }
                "send", "queue", "cancel" -> true
                else -> null
            }
        }
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = GeminiLiveWebSocket::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    private fun getField(target: Any, name: String): Any? {
        val field = GeminiLiveWebSocket::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.get(target)
    }

    private fun socket(
        generation: Long,
        provider: (() -> McpDeclarationSnapshot)? = { McpDeclarationSnapshot(generation, emptyList()) }
    ): GeminiLiveWebSocket {
        val noopListener = Proxy.newProxyInstance(
            GeminiLiveWebSocket.Listener::class.java.classLoader,
            arrayOf(GeminiLiveWebSocket.Listener::class.java)
        ) { _, _, _ -> null } as GeminiLiveWebSocket.Listener
        return GeminiLiveWebSocket(
            apiKey = "test-key",
            model = "test-model",
            voiceName = "test-voice",
            systemPrompt = "test prompt",
            customEndpoint = "",
            listener = noopListener,
            mcpDeclarationProvider = provider
        )
    }

    /** Marks the session as live (setup complete, not manually stopped) with a WebSocket. */
    private fun markLive(target: GeminiLiveWebSocket, recorded: RecordingWebSocket, bakedGeneration: Long) {
        setField(target, "webSocket", recorded.socket)
        (getField(target, "isSetupComplete") as AtomicBoolean).set(true)
        (getField(target, "isManuallyStopped") as AtomicBoolean).set(false)
        setField(target, "lastMcpGeneration", bakedGeneration)
    }

    @Test
    fun registryGenerationChangeWhileLiveClosesSessionForRebuild() {
        val recorded = RecordingWebSocket()
        val s = socket(generation = 5L)
        markLive(s, recorded, bakedGeneration = 4L)

        s.notifyMcpRegistryChanged()

        assertEquals("session must be closed exactly once", 1, recorded.closes.size)
        val (code, reason) = recorded.closes[0]
        assertEquals(1000, code)
        assertEquals("MCP tool registry changed", reason)
    }

    @Test
    fun sameGenerationDoesNotCloseLiveSession() {
        val recorded = RecordingWebSocket()
        val s = socket(generation = 7L)
        markLive(s, recorded, bakedGeneration = 7L)

        s.notifyMcpRegistryChanged()

        assertTrue("unchanged registry must not tear down the session", recorded.closes.isEmpty())
    }

    @Test
    fun providerFailureDoesNotCloseSession() {
        val recorded = RecordingWebSocket()
        val s = socket(generation = 0L, provider = { throw IllegalStateException("registry unavailable") })
        markLive(s, recorded, bakedGeneration = 4L)

        s.notifyMcpRegistryChanged()

        assertTrue("a broken provider must not kill a healthy session", recorded.closes.isEmpty())
    }

    @Test
    fun noLiveSessionIsANoOpEvenWhenGenerationChanged() {
        val recorded = RecordingWebSocket()
        val s = socket(generation = 9L)
        // Not live: no setup completion, no socket wired for closing.
        (getField(s, "isSetupComplete") as AtomicBoolean).set(false)
        setField(s, "lastMcpGeneration", 4L)

        s.notifyMcpRegistryChanged()

        assertTrue(recorded.closes.isEmpty())
    }

    @Test
    fun manuallyStoppedSessionIsNotClosedByRegistryChange() {
        val recorded = RecordingWebSocket()
        val s = socket(generation = 9L)
        markLive(s, recorded, bakedGeneration = 4L)
        (getField(s, "isManuallyStopped") as AtomicBoolean).set(true)

        s.notifyMcpRegistryChanged()

        assertTrue("a manually stopped session must stay stopped", recorded.closes.isEmpty())
    }

    @Test
    fun noMcpProviderRegisteredIsANoOp() {
        val recorded = RecordingWebSocket()
        val s = socket(generation = 0L, provider = null)
        markLive(s, recorded, bakedGeneration = 4L)

        s.notifyMcpRegistryChanged()

        assertTrue(recorded.closes.isEmpty())
    }
}
