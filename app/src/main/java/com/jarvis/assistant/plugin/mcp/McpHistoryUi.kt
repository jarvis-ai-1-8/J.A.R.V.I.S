package com.jarvis.assistant.plugin.mcp

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One display row for the MCP execution-history UI (Phase 8).
 *
 * Every field is display-safe text: produced by [McpHistoryUi.toRow] through
 * [McpSanitizer] (redaction of secret shapes, control characters stripped, length caps).
 * Rows are plain data rendered as inert TextView text — never HTML, never auto-linked,
 * never interpreted as instructions.
 */
data class McpHistoryRowUi(
    val id: String,
    /** Server id, used as the filter key (names may repeat or change). */
    val serverId: String,
    val timeText: String,
    val serverName: String,
    val toolName: String,
    /** Raw status name for filtering (EXECUTED, DENIED, ...). */
    val status: String,
    val statusLabel: String,
    val durationText: String,
    val permissionText: String,
    val detailText: String
)

/** What the history screen shows, derived purely from a load result and the active filters. */
sealed class McpHistoryViewState {
    /** Load not finished yet. */
    object Loading : McpHistoryViewState()
    /** No entries recorded at all. */
    object Empty : McpHistoryViewState()
    /** The load failed; [message] is sanitized and safe to display. */
    data class Error(val message: String) : McpHistoryViewState()
    /**
     * Entries matched the filters. [rows] is bounded to [McpHistoryUi.MAX_DISPLAYED_ROWS];
     * [hiddenCount] is how many matched but are not displayed (history itself stays bounded
     * at [McpExecutionHistory.DEFAULT_MAX_ENTRIES] entries).
     */
    data class Content(
        val rows: List<McpHistoryRowUi>,
        val matchedCount: Int,
        val hiddenCount: Int
    ) : McpHistoryViewState()
}

/**
 * Presentation logic for the MCP execution-history UI.
 *
 * Pure Kotlin (no Android imports) so mapping, filtering, redaction, bounds and state
 * selection are unit-testable. Storage is never touched here: callers pass a loader over
 * the existing [McpExecutionHistory] (the single source of truth — no duplicate storage).
 */
object McpHistoryUi {

    /** Maximum rows rendered in the dialog; older matches are summarized instead. */
    const val MAX_DISPLAYED_ROWS = 100

    private const val TIME_PATTERN = "yyyy-MM-dd HH:mm:ss"

    /** `2026-12-24 10:00:00` in the device locale-independent US format. */
    fun formatTime(atMs: Long): String =
        SimpleDateFormat(TIME_PATTERN, Locale.US).format(Date(atMs))

    /** `0 ms` / `999 ms` / `1.5 s` / `1.1 min`; negative input clamps to `0 ms`. */
    fun formatDuration(durationMs: Long): String {
        val ms = durationMs.coerceIn(0L, 3_600_000L)
        return when {
            ms < 1_000L -> "$ms ms"
            ms < 60_000L -> String.format(Locale.US, "%.1f s", ms / 1000.0)
            else -> String.format(Locale.US, "%.1f min", ms / 60_000.0)
        }
    }

    /** Human label for a persisted [McpExecutionStatus] name; unknown values stay bounded. */
    fun statusLabel(status: String): String = when (status.uppercase(Locale.ROOT)) {
        "EXECUTED" -> "Executed"
        "CONFIRMATION_REQUIRED" -> "Awaiting confirmation"
        "DENIED" -> "Denied"
        "REFUSED" -> "Refused"
        "DUPLICATE" -> "Duplicate"
        "FAILED" -> "Failed"
        "TIMEOUT" -> "Timed out"
        "CANCELLED" -> "Cancelled"
        else -> McpSanitizer.sanitizeDetail(status, 32)
    }

    /**
     * Permission outcome for the row: how the permission gate decided, not what the tool
     * returned. Uses only the persisted status and the explicit-confirmation flag.
     */
    fun permissionOutcome(status: String, confirmed: Boolean): String =
        when (status.uppercase(Locale.ROOT)) {
            "EXECUTED" -> if (confirmed) "Confirmed by Boss" else "Allowed automatically"
            "CONFIRMATION_REQUIRED" -> "Awaiting Boss confirmation"
            "DENIED" -> "Denied by permission policy"
            "REFUSED" -> "Refused before execution"
            "DUPLICATE" -> "Duplicate call, not executed"
            "FAILED", "TIMEOUT", "CANCELLED" -> "Passed permission gate"
            else -> "—"
        }

    /**
     * Maps a persisted entry to a display row with defense-in-depth display-time
     * sanitization (the store already sanitizes on append; we redact and bound again so a
     * future or hand-edited payload can never render a secret or control character).
     */
    fun toRow(entry: McpExecutionHistoryEntry): McpHistoryRowUi {
        val safeDetail = McpSanitizer.sanitizeDetail(
            McpSanitizer.redactSecrets(entry.detail),
            McpExecutionHistory.MAX_DETAIL_CHARS
        )
        return McpHistoryRowUi(
            id = entry.id,
            serverId = entry.serverId,
            timeText = formatTime(entry.atMs),
            serverName = McpSanitizer.sanitizeDetail(entry.serverName, McpExecutionHistory.MAX_NAME_CHARS),
            toolName = McpSanitizer.sanitizeDetail(entry.toolName, McpExecutionHistory.MAX_NAME_CHARS),
            status = McpSanitizer.sanitizeDetail(entry.status, 32),
            statusLabel = statusLabel(entry.status),
            durationText = formatDuration(entry.durationMs),
            permissionText = permissionOutcome(entry.status, entry.confirmed),
            detailText = safeDetail
        )
    }

    /** Filters by server id and status name; null (or blank) on either keeps that axis open. */
    fun filter(
        entries: List<McpExecutionHistoryEntry>,
        serverId: String?,
        status: String?
    ): List<McpExecutionHistoryEntry> {
        val wantedServer = serverId?.takeIf { it.isNotBlank() }
        val wantedStatus = status?.takeIf { it.isNotBlank() }
        return entries.filter { e ->
            (wantedServer == null || e.serverId == wantedServer) &&
                (wantedStatus == null || e.status.equals(wantedStatus, ignoreCase = true))
        }
    }

    /**
     * Distinct servers present in the history as (id, display name) pairs, newest-first
     * (the input list is newest-first). Names are display-sanitized.
     */
    fun serverOptions(entries: List<McpExecutionHistoryEntry>): List<Pair<String, String>> {
        val seen = LinkedHashSet<String>()
        val options = mutableListOf<Pair<String, String>>()
        for (e in entries) {
            if (seen.add(e.serverId)) {
                options += e.serverId to McpSanitizer.sanitizeDetail(e.serverName, McpExecutionHistory.MAX_NAME_CHARS)
            }
        }
        return options
    }

    /** Distinct statuses present, in canonical execution order (unknown ones last). */
    fun statusOptions(entries: List<McpExecutionHistoryEntry>): List<String> {
        val present = entries.map { it.status.uppercase(Locale.ROOT) }.toSet()
        val canonical = listOf(
            "EXECUTED", "CONFIRMATION_REQUIRED", "DENIED", "REFUSED",
            "DUPLICATE", "FAILED", "TIMEOUT", "CANCELLED"
        )
        return canonical.filter { it in present } + present.filterNot { it in canonical }.sorted()
    }

    /**
     * Builds the view state from a load result plus the active filters.
     * A failing loader becomes [McpHistoryViewState.Error] with a sanitized, bounded message
     * (exception messages may contain file paths or server data — never render them raw).
     */
    fun viewStateOf(
        load: Result<List<McpExecutionHistoryEntry>>,
        serverId: String?,
        status: String?
    ): McpHistoryViewState {
        val all = load.getOrElse { e -> return errorState(e) }
        if (all.isEmpty()) return McpHistoryViewState.Empty
        val matched = filter(all, serverId, status)
        val rows = matched.take(MAX_DISPLAYED_ROWS).map { toRow(it) }
        return McpHistoryViewState.Content(
            rows = rows,
            matchedCount = matched.size,
            hiddenCount = matched.size - rows.size
        )
    }

    /** Convenience overload for a loader that may throw. */
    fun viewState(
        load: () -> List<McpExecutionHistoryEntry>,
        serverId: String?,
        status: String?
    ): McpHistoryViewState = viewStateOf(runCatching { load() }, serverId, status)

    /** Sanitized, bounded error text for a failed history load. */
    fun errorState(throwable: Throwable): McpHistoryViewState.Error {
        val raw = throwable.message?.takeIf { it.isNotBlank() }
            ?: throwable.javaClass.simpleName
        return McpHistoryViewState.Error(
            McpSanitizer.sanitizeDetail(
                McpSanitizer.redactSecrets(raw),
                200
            )
        )
    }
}
