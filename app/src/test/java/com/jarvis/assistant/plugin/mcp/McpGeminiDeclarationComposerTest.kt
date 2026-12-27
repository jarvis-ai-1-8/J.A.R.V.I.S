package com.jarvis.assistant.plugin.mcp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpGeminiDeclarationComposerTest {

    private fun declaration(name: String): JSONObject =
        JSONObject()
            .put("name", name)
            .put("description", "desc for $name")
            .put("parameters", JSONObject().put("type", "OBJECT").put("properties", JSONObject()))

    private fun names(result: McpCompositionResult): List<String> =
        (0 until result.declarations.length()).map { result.declarations.getJSONObject(it).getString("name") }

    @Test
    fun builtInsArePreservedInOrder() {
        val builtIns = listOf(declaration("open_app"), declaration("github_plugin"), declaration("gmail_plugin"))
        val mcp = listOf(declaration("mcp_abc_read_docs"))

        val result = McpGeminiDeclarationComposer.compose(builtIns, mcp)

        assertEquals(listOf("open_app", "github_plugin", "gmail_plugin"), names(result).take(3))
        assertEquals(3, result.builtInCount)
        assertEquals(listOf("mcp_abc_read_docs"), result.includedMcp)
        assertTrue(result.droppedMcp.isEmpty())
    }

    @Test
    fun mcpNameCollidingWithBuiltInIsDropped() {
        val builtIns = listOf(declaration("github_plugin"))
        val mcp = listOf(declaration("GitHub_Plugin"), declaration("mcp_ok_tool"))

        val result = McpGeminiDeclarationComposer.compose(builtIns, mcp)

        assertEquals(listOf("github_plugin", "mcp_ok_tool"), names(result))
        assertEquals(1, result.droppedMcp.size)
        assertTrue(result.droppedMcp[0].reason, result.droppedMcp[0].reason.contains("built-in"))
    }

    @Test
    fun invalidNamesAreDropped() {
        val mcp = listOf(
            declaration("1starts_with_digit"),
            declaration("has-dash"),
            declaration(""),
            declaration("mcp_ok")
        )

        val result = McpGeminiDeclarationComposer.compose(emptyList(), mcp)

        assertEquals(listOf("mcp_ok"), names(result))
        assertEquals(3, result.droppedMcp.size)
        assertTrue(result.droppedMcp.all { it.reason.contains("naming rules") || it.reason.contains("missing") })
    }

    @Test
    fun duplicateMcpNamesAreDropped() {
        val mcp = listOf(declaration("mcp_dup"), declaration("mcp_dup"))

        val result = McpGeminiDeclarationComposer.compose(emptyList(), mcp)

        assertEquals(1, names(result).size)
        assertEquals(1, result.droppedMcp.size)
        assertTrue(result.droppedMcp[0].reason, result.droppedMcp[0].reason.contains("duplicate"))
    }

    @Test
    fun countLimitIsEnforcedDeterministically() {
        val mcp = (1..5).map { declaration("mcp_tool_$it") }
        val limits = McpDeclarationLimits(
            maxTotalDeclarations = 100,
            maxMcpDeclarations = 2,
            maxMcpJsonChars = 100_000
        )

        val result = McpGeminiDeclarationComposer.compose(emptyList(), mcp, limits)

        assertEquals(listOf("mcp_tool_1", "mcp_tool_2"), names(result))
        assertEquals(3, result.droppedMcp.size)
        assertTrue(result.droppedMcp.all { it.reason.contains("count limit") })

        val shuffled = McpGeminiDeclarationComposer.compose(emptyList(), mcp.reversed(), limits)
        assertEquals(names(result), names(shuffled))
    }

    @Test
    fun payloadLimitIsEnforced() {
        val mcp = (1..4).map { declaration("mcp_tool_$it") }
        val singleSize = mcp[0].toString().length
        val limits = McpDeclarationLimits(
            maxTotalDeclarations = 100,
            maxMcpDeclarations = 100,
            maxMcpJsonChars = singleSize + 5
        )

        val result = McpGeminiDeclarationComposer.compose(emptyList(), mcp, limits)

        assertEquals(1, result.includedMcp.size)
        assertTrue(result.droppedMcp.isNotEmpty())
        assertTrue(result.droppedMcp.all { it.reason.contains("payload limit") })
    }

    @Test
    fun totalLimitNeverDropsBuiltIns() {
        val builtIns = (1..3).map { declaration("builtin_$it") }
        val mcp = listOf(declaration("mcp_a"))
        val limits = McpDeclarationLimits(
            maxTotalDeclarations = 2,
            maxMcpDeclarations = 10,
            maxMcpJsonChars = 100_000
        )

        val result = McpGeminiDeclarationComposer.compose(builtIns, mcp, limits)

        assertEquals(3, names(result).size)
        assertTrue(result.includedMcp.isEmpty())
        assertEquals(1, result.droppedMcp.size)
        assertTrue(result.droppedMcp[0].reason.contains("total declaration count limit"))
    }

    @Test
    fun compositionIsDeterministicForShuffledInput() {
        val builtIns = listOf(declaration("b1"), declaration("b2"))
        val mcp = listOf(declaration("mcp_c"), declaration("mcp_a"), declaration("mcp_b"))

        val first = McpGeminiDeclarationComposer.compose(builtIns, mcp)
        val second = McpGeminiDeclarationComposer.compose(builtIns, mcp.reversed())

        assertEquals(first.declarations.toString(), second.declarations.toString())
        assertEquals(listOf("b1", "b2", "mcp_a", "mcp_b", "mcp_c"), names(first))
    }

    @Test
    fun geminiNameRuleIsValidated() {
        assertTrue(McpGeminiDeclarationComposer.isValidFunctionName("mcp_abc_read_docs"))
        assertTrue(McpGeminiDeclarationComposer.isValidFunctionName("A"))
        assertFalse(McpGeminiDeclarationComposer.isValidFunctionName("_lead"))
        assertFalse(McpGeminiDeclarationComposer.isValidFunctionName("64" + "a".repeat(64)))
        assertFalse(McpGeminiDeclarationComposer.isValidFunctionName("with space"))
        assertFalse(McpGeminiDeclarationComposer.isValidFunctionName(""))
    }
}
