package com.jarvis.assistant.plugin.mcp

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.Locale
import java.util.UUID

/**
 * One persisted MCP tool-execution record (Phase 6).
 *
 * Every string field is sanitized before it is written: control characters are stripped,
 * whitespace is collapsed, common secret shapes are redacted and each field is length-capped.
 * Tool arguments and raw tool results are never stored verbatim.
 */
data class McpExecutionHistoryEntry(
    val id: String,
    val callId: String,
    val atMs: Long,
    val durationMs: Long,
    val serverId: String,
    val serverName: String,
    /** Original (un-namespaced) MCP tool name. */
    val toolName: String,
    /** Gemini-facing `mcp_<server>_<tool>` name. */
    val namespacedName: String,
    /** [McpExecutionStatus] name: EXECUTED, CONFIRMATION_REQUIRED, DENIED, REFUSED, DUPLICATE, FAILED, TIMEOUT, CANCELLED. */
    val status: String,
    /** True when the Boss explicitly confirmed this execution before it ran. */
    val confirmed: Boolean,
    /** Sanitized, bounded human-readable detail. Never contains raw results or secrets. */
    val detail: String
)

interface McpExecutionHistoryStore {
    fun read(): String?
    fun write(value: String)
}

class SharedPrefsMcpExecutionHistoryStore(
    context: Context,
    prefsName: String = "jarvis_mcp_execution_history"
) : McpExecutionHistoryStore {
    private val prefs: SharedPreferences = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    override fun read(): String? = prefs.getString(KEY, null)
    override fun write(value: String) { prefs.edit().putString(KEY, value).apply() }
    companion object { private const val KEY = "mcp_execution_history_v1" }
}

class InMemoryMcpExecutionHistoryStore(initial: String? = null) : McpExecutionHistoryStore {
    private var value: String? = initial
    override fun read(): String? = value
    override fun write(value: String) { this.value = value }
}

private data class McpExecutionHistoryPayload(
    val schemaVersion: Int = McpExecutionHistory.SCHEMA_VERSION,
    val entries: List<McpExecutionHistoryEntry> = emptyList()
)

/**
 * Persistent, bounded, sanitized history of MCP tool executions.
 *
 * - newest entry first;
 * - capped at [maxEntries] (oldest dropped);
 * - every field sanitized on append, so a hostile server/tool name or error detail can never
 *   smuggle control characters or secret-shaped strings into persisted state.
 */
class McpExecutionHistory(
    private val store: McpExecutionHistoryStore,
    private val gson: Gson = Gson(),
    private val now: () -> Long = { System.currentTimeMillis() },
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    companion object {
        const val SCHEMA_VERSION = 1
        const val DEFAULT_MAX_ENTRIES = 200
        const val MAX_DETAIL_CHARS = 300
        const val MAX_NAME_CHARS = 80
    }

    /** Appends a sanitized copy of [entry] and returns what was actually persisted. */
    @Synchronized
    fun append(entry: McpExecutionHistoryEntry): McpExecutionHistoryEntry {
        val sanitized = entry.copy(
            id = McpSanitizer.sanitizeDetail(entry.id.ifBlank { UUID.randomUUID().toString() }, 40),
            callId = McpSanitizer.sanitizeDetail(entry.callId, 80),
            serverId = McpSanitizer.sanitizeDetail(entry.serverId, 64),
            serverName = McpSanitizer.sanitizeDetail(entry.serverName, MAX_NAME_CHARS),
            toolName = McpSanitizer.sanitizeDetail(entry.toolName, MAX_NAME_CHARS),
            namespacedName = McpSanitizer.sanitizeDetail(entry.namespacedName, 64),
            status = McpSanitizer.sanitizeDetail(entry.status, 32).uppercase(Locale.ROOT),
            detail = McpSanitizer.sanitizeDetail(entry.detail, MAX_DETAIL_CHARS),
            atMs = if (entry.atMs > 0L) entry.atMs else now(),
            durationMs = entry.durationMs.coerceIn(0L, 3_600_000L)
        )
        val payload = load()
        val capped = (listOf(sanitized) + payload.entries).take(maxEntries.coerceAtLeast(1))
        savePayload(payload.copy(entries = capped))
        return sanitized
    }

    /** Newest-first snapshot of the persisted history. */
    @Synchronized
    fun list(): List<McpExecutionHistoryEntry> = load().entries

    @Synchronized
    fun size(): Int = load().entries.size

    @Synchronized
    fun clear() {
        savePayload(McpExecutionHistoryPayload())
    }

    private fun load(): McpExecutionHistoryPayload {
        val raw = store.read() ?: return McpExecutionHistoryPayload()
        return try {
            val type = object : TypeToken<McpExecutionHistoryPayload>() {}.type
            val parsed: McpExecutionHistoryPayload? = gson.fromJson(raw, type)
            val payload = parsed ?: McpExecutionHistoryPayload()
            if (payload.schemaVersion != SCHEMA_VERSION) McpExecutionHistoryPayload() else payload
        } catch (_: Exception) {
            McpExecutionHistoryPayload()
        }
    }

    private fun savePayload(payload: McpExecutionHistoryPayload) {
        store.write(gson.toJson(payload.copy(schemaVersion = SCHEMA_VERSION)))
    }
}

/**
 * Text sanitization shared by execution history, confirmation summaries and tool results.
 *
 * Untrusted MCP data must never leak raw control characters or secret-shaped strings into
 * logs, persisted history or model-facing responses.
 */
object McpSanitizer {

    private val SECRET_REPLACEMENTS: List<Pair<Regex, String>> = listOf(
        Regex("(?i)(bearer\\s+)[^\\s\"',;]+") to "$1[REDACTED]",
        Regex("(?i)(authorization\\s*[:=]\\s*)[^\\s\"',;]+") to "$1[REDACTED]",
        Regex("(?i)((?:api[_-]?key|apikey|access[_-]?token|refresh[_-]?token|token|secret|password|passwd)\\s*[:=]\\s*)[^\\s\"',;]+") to "$1[REDACTED]",
        Regex("\\bgh[pousr]_[A-Za-z0-9]{10,}") to "[REDACTED]",
        Regex("\\bgithub_pat_[A-Za-z0-9_]{10,}") to "[REDACTED]",
        Regex("\\bsk-[A-Za-z0-9_-]{8,}") to "[REDACTED]",
        Regex("\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}") to "[REDACTED]"
    )

    /** Replaces token/key/password-shaped substrings with `[REDACTED]`. */
    fun redactSecrets(text: String): String {
        var result = text
        for ((pattern, replacement) in SECRET_REPLACEMENTS) {
            result = result.replace(pattern, replacement)
        }
        return result
    }

    /**
     * Removes C0/C1 control characters (keeping `\n`, rendered from `\r`) so persisted or
     * model-facing text cannot contain escape sequences or hidden instructions.
     */
    fun stripControl(text: String): String = buildString(text.length) {
        for (ch in text) {
            when {
                ch == '\r' -> append('\n')
                ch == '\n' || ch == '\t' -> append(ch)
                ch.isISOControl() -> Unit
                else -> append(ch)
            }
        }
    }

    /** Redact → strip control chars → collapse whitespace runs → truncate to [maxChars]. */
    fun sanitizeDetail(text: String, maxChars: Int): String {
        val cleaned = stripControl(redactSecrets(text))
            .replace(Regex("[ \\t]+"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
        val cap = maxChars.coerceAtLeast(0)
        return if (cleaned.length > cap) {
            if (cap <= 1) cleaned.take(cap) else cleaned.take(cap - 1) + "…"
        } else {
            cleaned
        }
    }

    /** Truncates to [maxChars]; the Boolean result reports whether truncation happened. */
    fun bound(text: String, maxChars: Int): Pair<String, Boolean> {
        val cap = maxChars.coerceAtLeast(0)
        return if (text.length > cap) text.take(cap) to true else text to false
    }
}
