package com.jarvis.assistant.plugin.mcp

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Configurable limits for the function declarations JARVIS sends to Gemini Live.
 * Defaults are conservative; callers may tighten or loosen them per session.
 */
data class McpDeclarationLimits(
    /** Hard ceiling for the whole functionDeclarations array. Built-in tools are always kept. */
    val maxTotalDeclarations: Int = 64,
    /** Ceiling for MCP-provided declarations only. */
    val maxMcpDeclarations: Int = 32,
    /** Ceiling for the serialized size of all MCP declarations, in characters. */
    val maxMcpJsonChars: Int = 64_000
) {
    companion object {
        val DEFAULT = McpDeclarationLimits()
    }
}

/**
 * One consistent view of the MCP-derived declarations plus the registry generation they came
 * from, so a session can tell whether its setup message is stale.
 */
data class McpDeclarationSnapshot(
    val generation: Long,
    val declarations: List<JSONObject>,
    val notes: List<String> = emptyList()
)

data class DroppedMcpDeclaration(val name: String, val reason: String)

/**
 * Result of combining built-in and MCP function declarations.
 * [declarations] is always built-ins first (in their original order), then MCP tools in
 * sorted-by-name order, so the payload is deterministic for a given input.
 */
data class McpCompositionResult(
    val declarations: JSONArray,
    val builtInCount: Int,
    val includedMcp: List<String>,
    val droppedMcp: List<DroppedMcpDeclaration>
)

/**
 * Combines JARVIS's built-in function declarations with dynamically discovered MCP ones.
 *
 * Guarantees:
 * - every built-in declaration is preserved, in order, regardless of limits;
 * - MCP names that collide with a built-in (case-insensitively) or with each other are dropped;
 * - MCP names must satisfy Gemini's naming rules (`[A-Za-z][A-Za-z0-9_]{0,63}`);
 * - count and payload limits are enforced deterministically (sorted input, first-fit);
 * - every drop is reported with a reason.
 *
 * Pure Kotlin + org.json only: no Android dependencies, unit-testable on the JVM.
 */
object McpGeminiDeclarationComposer {

    private val VALID_FUNCTION_NAME = Regex("^[A-Za-z][A-Za-z0-9_]{0,63}$")

    fun isValidFunctionName(name: String): Boolean = VALID_FUNCTION_NAME.matches(name)

    fun compose(
        builtIn: List<JSONObject>,
        mcp: List<JSONObject>,
        limits: McpDeclarationLimits = McpDeclarationLimits.DEFAULT
    ): McpCompositionResult {
        val out = JSONArray()
        val dropped = mutableListOf<DroppedMcpDeclaration>()
        val included = mutableListOf<String>()

        val builtInNames = mutableSetOf<String>()
        for (declaration in builtIn) {
            out.put(declaration)
            val name = declaration.optString("name", "")
            if (name.isNotBlank()) {
                builtInNames.add(name.lowercase(Locale.ROOT))
            }
        }

        val maxMcp = limits.maxMcpDeclarations.coerceAtLeast(0)
        val maxTotal = limits.maxTotalDeclarations.coerceAtLeast(builtIn.size)
        val maxChars = limits.maxMcpJsonChars.coerceAtLeast(0)

        val sortedMcp = mcp.sortedWith(
            compareBy<JSONObject> { it.optString("name", "") }.thenComparing { it.toString() }
        )
        val seenMcp = mutableSetOf<String>()
        var charsUsed = 0
        var budgetExhausted = false

        for (declaration in sortedMcp) {
            val name = declaration.optString("name", "")
            val lowerName = name.lowercase(Locale.ROOT)
            var reason: String? = null

            when {
                name.isBlank() -> reason = "missing function name"
                !isValidFunctionName(name) -> reason = "name does not meet Gemini naming rules"
                lowerName in builtInNames -> reason = "collides with built-in tool '$name'"
                lowerName in seenMcp -> reason = "duplicate function name '$name'"
                included.size >= maxMcp -> reason = "MCP declaration count limit ($maxMcp) reached"
                out.length() >= maxTotal -> reason = "total declaration count limit ($maxTotal) reached"
                budgetExhausted -> reason = "MCP declaration payload limit ($maxChars chars) reached"
            }

            if (reason == null) {
                val json = try {
                    declaration.toString()
                } catch (e: Exception) {
                    null
                }
                when {
                    json == null -> reason = "declaration could not be serialized"
                    charsUsed + json.length > maxChars -> {
                        reason = "MCP declaration payload limit ($maxChars chars) reached"
                        budgetExhausted = true
                    }
                    else -> {
                        charsUsed += json.length
                        out.put(declaration)
                        included.add(name)
                        seenMcp.add(lowerName)
                    }
                }
            }

            reason?.let { dropped.add(DroppedMcpDeclaration(name.ifBlank { "(unnamed)" }, it)) }
        }

        return McpCompositionResult(
            declarations = out,
            builtInCount = builtIn.size,
            includedMcp = included,
            droppedMcp = dropped
        )
    }
}
