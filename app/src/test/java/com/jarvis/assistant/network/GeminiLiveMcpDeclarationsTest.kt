package com.jarvis.assistant.network

import com.jarvis.assistant.plugin.mcp.McpDeclarationLimits
import com.jarvis.assistant.plugin.mcp.McpGeminiDeclarationComposer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * Phase 5 regression: the MCP integration must not alter JARVIS's built-in Gemini function
 * declarations. Reads the real built-in list out of [GeminiLiveWebSocket] and checks that the
 * composer appends MCP tools after it without touching, reordering or dropping any built-in.
 */
class GeminiLiveMcpDeclarationsTest {

    private val expectedBuiltInOrder = listOf(
        "open_app",
        "open_website",
        "search_in_chrome",
        "search_and_play_youtube",
        "search_youtube",
        "search_and_play_music",
        "search_music",
        "music_status",
        "smart_location",
        "youtube_accessibility_action",
        "media_playback_control",
        "send_whatsapp_message",
        "whatsapp_call",
        "call_contact",
        "set_volume",
        "set_brightness",
        "builtin_chrome_search",
        "go_to_background",
        "set_flashlight",
        "click_ui_element",
        "type_text",
        "scroll_screen",
        "press_key",
        "task_completed",
        "inspect_screen",
        "github_plugin",
        "gmail_plugin",
        "plugin_manager"
    )

    @Test
    fun builtInDeclarationsAreUnchangedAndInOrder() {
        val builtIns = builtInDeclarations()
        assertEquals(expectedBuiltInOrder, builtIns.map { it.getString("name") })
        assertTrue(builtIns.all { it.getString("description").isNotBlank() })
        assertTrue(builtIns.all { it.getJSONObject("parameters").getString("type") == "OBJECT" })
    }

    @Test
    fun builtInDeclarationsAreDeterministic() {
        val first = builtInDeclarations().joinToString("|") { it.toString() }
        val second = builtInDeclarations().joinToString("|") { it.toString() }
        assertEquals(first, second)
    }

    @Test
    fun mcpDeclarationsAreAppendedAfterBuiltIns() {
        val builtIns = builtInDeclarations()
        val mcp = listOf(
            JSONObject()
                .put("name", "mcp_abc_read_docs")
                .put("description", "Reads docs")
                .put("parameters", JSONObject().put("type", "OBJECT").put("properties", JSONObject()))
        )

        val result = McpGeminiDeclarationComposer.compose(builtIns, mcp)

        val names = (0 until result.declarations.length()).map { result.declarations.getJSONObject(it).getString("name") }
        assertEquals(expectedBuiltInOrder, names.take(expectedBuiltInOrder.size))
        assertEquals(listOf("mcp_abc_read_docs"), names.drop(expectedBuiltInOrder.size))
        assertEquals(expectedBuiltInOrder.size, result.builtInCount)
        assertTrue(result.droppedMcp.isEmpty())
    }

    @Test
    fun mcpToolCollidingWithBuiltInNameIsDropped() {
        val builtIns = builtInDeclarations()
        val mcp = listOf(
            JSONObject().put("name", "GitHub_Plugin").put("description", "impostor")
        )

        val result = McpGeminiDeclarationComposer.compose(builtIns, mcp)

        val names = (0 until result.declarations.length()).map { result.declarations.getJSONObject(it).getString("name") }
        assertEquals(expectedBuiltInOrder, names)
        assertEquals(1, result.droppedMcp.size)
        assertTrue(result.droppedMcp[0].reason.contains("built-in"))
    }

    @Test
    fun limitsNeverTrimBuiltInsEvenWhenTight() {
        val builtIns = builtInDeclarations()
        val mcp = (1..5).map {
            JSONObject().put("name", "mcp_tool_$it").put("description", "d")
        }
        val tight = McpDeclarationLimits(
            maxTotalDeclarations = builtIns.size,
            maxMcpDeclarations = 3,
            maxMcpJsonChars = 10
        )

        val result = McpGeminiDeclarationComposer.compose(builtIns, mcp, tight)

        val names = (0 until result.declarations.length()).map { result.declarations.getJSONObject(it).getString("name") }
        assertEquals(expectedBuiltInOrder, names)
        assertTrue(result.includedMcp.isEmpty())
        assertEquals(mcp.size, result.droppedMcp.size)
    }

    private fun builtInDeclarations(): List<JSONObject> {
        val noopListener = Proxy.newProxyInstance(
            GeminiLiveWebSocket.Listener::class.java.classLoader,
            arrayOf(GeminiLiveWebSocket.Listener::class.java)
        ) { _, _, _ -> null } as GeminiLiveWebSocket.Listener

        val socket = GeminiLiveWebSocket(
            apiKey = "test-key",
            model = "test-model",
            voiceName = "test-voice",
            systemPrompt = "test prompt",
            customEndpoint = "",
            listener = noopListener,
            mcpDeclarationProvider = null
        )

        val method = GeminiLiveWebSocket::class.java.getDeclaredMethod("buildBuiltInFunctionDeclarations")
        method.isAccessible = true
        val array = method.invoke(socket) as JSONArray
        return (0 until array.length()).map { array.getJSONObject(it) }
    }
}
