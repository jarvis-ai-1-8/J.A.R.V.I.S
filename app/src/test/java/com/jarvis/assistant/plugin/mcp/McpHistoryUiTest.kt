package com.jarvis.assistant.plugin.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Phase 8: MCP execution-history UI logic.
 *
 * Covers the pure presentation layer [McpHistoryUi] (row mapping, filtering, redaction,
 * bounds, view-state selection) and the history-clearing flow the dialog performs against
 * the single existing [McpExecutionHistory] store (no duplicate storage).
 */
class McpHistoryUiTest {

    private var currentTime = 1_766_000_000_000L

    private fun entry(
        id: String = UUID.randomUUID().toString(),
        serverId: String = "server-a",
        serverName: String = "Server A",
        toolName: String = "read_doc",
        status: String = "EXECUTED",
        confirmed: Boolean = false,
        detail: String = "",
        atMs: Long = currentTime,
        durationMs: Long = 120L
    ) = McpExecutionHistoryEntry(
        id = id,
        callId = "call-1",
        atMs = atMs,
        durationMs = durationMs,
        serverId = serverId,
        serverName = serverName,
        toolName = toolName,
        namespacedName = "mcp_server_a_read_doc",
        status = status,
        confirmed = confirmed,
        detail = detail
    )

    // ------------------------------------------------------------ mapping

    @Test
    fun formatTimeRendersTheDocumentedTimestampShape() {
        val epoch = 1_766_000_000_000L
        val text = McpHistoryUi.formatTime(epoch)
        assertTrue("got: $text", Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}""").matches(text))
        val expected = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(epoch))
        assertEquals(expected, text)
    }

    @Test
    fun formatDurationUsesSensibleUnitsAndClampsNegatives() {
        assertEquals("0 ms", McpHistoryUi.formatDuration(0L))
        assertEquals("0 ms", McpHistoryUi.formatDuration(-5L))
        assertEquals("999 ms", McpHistoryUi.formatDuration(999L))
        assertEquals("1.5 s", McpHistoryUi.formatDuration(1_500L))
        assertEquals("1.1 min", McpHistoryUi.formatDuration(65_000L))
        assertEquals("60.0 min", McpHistoryUi.formatDuration(3_600_000L))
        // Over the clamp: still bounded, never absurd.
        assertEquals("60.0 min", McpHistoryUi.formatDuration(99_999_999L))
    }

    @Test
    fun statusLabelCoversEveryPersistedStatus() {
        assertEquals("Executed", McpHistoryUi.statusLabel("EXECUTED"))
        assertEquals("Awaiting confirmation", McpHistoryUi.statusLabel("CONFIRMATION_REQUIRED"))
        assertEquals("Denied", McpHistoryUi.statusLabel("DENIED"))
        assertEquals("Refused", McpHistoryUi.statusLabel("REFUSED"))
        assertEquals("Duplicate", McpHistoryUi.statusLabel("DUPLICATE"))
        assertEquals("Failed", McpHistoryUi.statusLabel("FAILED"))
        assertEquals("Timed out", McpHistoryUi.statusLabel("TIMEOUT"))
        assertEquals("Cancelled", McpHistoryUi.statusLabel("CANCELLED"))
        // Unknown (e.g. a future status) stays bounded and sanitized, not raw.
        assertEquals("weird status", McpHistoryUi.statusLabel("weird status"))
        assertEquals(32, McpHistoryUi.statusLabel("x".repeat(50)).length)
    }

    @Test
    fun permissionOutcomeDescribesHowTheGateDecided() {
        assertEquals("Confirmed by Boss", McpHistoryUi.permissionOutcome("EXECUTED", confirmed = true))
        assertEquals("Allowed automatically", McpHistoryUi.permissionOutcome("EXECUTED", confirmed = false))
        assertEquals("Awaiting Boss confirmation", McpHistoryUi.permissionOutcome("CONFIRMATION_REQUIRED", false))
        assertEquals("Denied by permission policy", McpHistoryUi.permissionOutcome("DENIED", false))
        assertEquals("Refused before execution", McpHistoryUi.permissionOutcome("REFUSED", false))
        assertEquals("Duplicate call, not executed", McpHistoryUi.permissionOutcome("DUPLICATE", false))
        assertEquals("Passed permission gate", McpHistoryUi.permissionOutcome("FAILED", true))
        assertEquals("Passed permission gate", McpHistoryUi.permissionOutcome("TIMEOUT", false))
        assertEquals("Passed permission gate", McpHistoryUi.permissionOutcome("CANCELLED", false))
        assertEquals("\u2014", McpHistoryUi.permissionOutcome("SOMETHING_NEW", false))
    }

    @Test
    fun toRowCarriesAllRequiredDisplayFields() {
        val row = McpHistoryUi.toRow(
            entry(status = "EXECUTED", confirmed = true, detail = "returned 1 result", durationMs = 1_500L)
        )
        assertTrue(row.timeText.matches(Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}""")))
        assertEquals("Server A", row.serverName)
        assertEquals("read_doc", row.toolName)
        assertEquals("Executed", row.statusLabel)
        assertEquals("1.5 s", row.durationText)
        assertEquals("Confirmed by Boss", row.permissionText)
        assertEquals("returned 1 result", row.detailText)
        assertEquals("server-a", row.serverId)
        assertEquals("EXECUTED", row.status)
    }

    // ------------------------------------------------------------ redaction / safety

    @Test
    fun toRowRedactsEveryCommonSecretShapeInDetail() {
        val hostile = "Bearer supersecret123 api_key=XYZSECRET " +
            "token: hunter2hunter2 ghp_abcdefghij12345 sk-abcdefghijklmnop " +
            "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxIn0.signature12345"
        val row = McpHistoryUi.toRow(entry(detail = hostile))
        val detail = row.detailText
        for (secret in listOf(
            "supersecret123", "XYZSECRET", "hunter2hunter2",
            "ghp_abcdefghij12345", "sk-abcdefghijklmnop",
            "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"
        )) {
            assertFalse("secret leaked into row: $secret in $detail", detail.contains(secret))
        }
        assertTrue(detail.contains("[REDACTED]"))
        assertTrue(detail.contains("Bearer"))
    }

    @Test
    fun toRowStripsControlCharactersAndBoundsDetail() {
        val control = "line1\u0007line2\rline3\ttabbed"
        val row = McpHistoryUi.toRow(entry(detail = control))
        assertFalse(row.detailText.contains('\u0007'))
        assertFalse(row.detailText.contains('\r'))
        assertTrue(row.detailText.contains("line1line2"))
        assertTrue(row.detailText.contains("\n")) // \r became a newline, kept readable
        assertTrue(row.detailText.contains("tabbed"))

        val huge = McpHistoryUi.toRow(entry(detail = "z".repeat(5_000)))
        assertTrue(
            "detail must stay bounded, was ${huge.detailText.length}",
            huge.detailText.length <= McpExecutionHistory.MAX_DETAIL_CHARS
        )
        assertTrue(huge.detailText.endsWith("\u2026"))
    }

    @Test
    fun toRowSanitizesServerAndToolNames() {
        val row = McpHistoryUi.toRow(
            entry(serverName = "evil\u0007name", toolName = "t".repeat(200))
        )
        assertFalse(row.serverName.contains('\u0007'))
        assertEquals(McpExecutionHistory.MAX_NAME_CHARS, row.toolName.length)
        assertTrue(row.toolName.endsWith("\u2026"))
    }

    // ------------------------------------------------------------ filtering

    @Test
    fun filterByServerIdAndStatus() {
        val entries = listOf(
            entry(id = "1", serverId = "a", status = "EXECUTED"),
            entry(id = "2", serverId = "a", status = "DENIED"),
            entry(id = "3", serverId = "b", status = "EXECUTED"),
            entry(id = "4", serverId = "b", status = "FAILED")
        )
        assertEquals(listOf("1", "2"), McpHistoryUi.filter(entries, "a", null).map { it.id })
        assertEquals(listOf("1", "3"), McpHistoryUi.filter(entries, null, "EXECUTED").map { it.id })
        assertEquals(listOf("1"), McpHistoryUi.filter(entries, "a", "EXECUTED").map { it.id })
        assertEquals(4, McpHistoryUi.filter(entries, null, null).size)
        // Blank filters behave like "all".
        assertEquals(4, McpHistoryUi.filter(entries, "", "  ").size)
        // Status matching is case-insensitive (spinner labels are canonical).
        assertEquals(2, McpHistoryUi.filter(entries, null, "executed").size)
        // No match.
        assertTrue(McpHistoryUi.filter(entries, "missing", null).isEmpty())
    }

    @Test
    fun serverOptionsAreDistinctNewestFirstAndDisplaySanitized() {
        val entries = listOf(
            entry(serverId = "a", serverName = "Alpha"),
            entry(serverId = "b", serverName = "Beta"),
            entry(serverId = "a", serverName = "Alpha"),
            entry(serverId = "c", serverName = "Gamma")
        )
        val options = McpHistoryUi.serverOptions(entries)
        assertEquals(listOf("a" to "Alpha", "b" to "Beta", "c" to "Gamma"), options)
    }

    @Test
    fun statusOptionsFollowCanonicalOrderAndOnlyIncludePresentStatuses() {
        val entries = listOf(
            entry(status = "FAILED"),
            entry(status = "EXECUTED"),
            entry(status = "DENIED"),
            entry(status = "DENIED")
        )
        assertEquals(listOf("EXECUTED", "DENIED", "FAILED"), McpHistoryUi.statusOptions(entries))
        assertTrue(McpHistoryUi.statusOptions(emptyList()).isEmpty())
    }

    // ------------------------------------------------------------ view states

    @Test
    fun emptyHistoryRendersEmptyState() {
        val state = McpHistoryUi.viewState({ emptyList() }, null, null)
        assertTrue(state is McpHistoryViewState.Empty)
    }

    @Test
    fun failingLoadRendersSanitizedBoundedErrorState() {
        val state = McpHistoryUi.viewState(
            { throw RuntimeException("boom Bearer topsecret42 at /data/user/secret/path") },
            null,
            null
        )
        assertTrue(state is McpHistoryViewState.Error)
        val message = (state as McpHistoryViewState.Error).message
        assertFalse("secret leaked: $message", message.contains("topsecret42"))
        assertTrue(message.contains("[REDACTED]"))
        assertTrue(message.contains("boom"))
        assertTrue("bounded, was ${message.length}", message.length <= 200)
    }

    @Test
    fun contentStateBoundsDisplayedRowsButReportsFullMatchCount() {
        val entries = (1..250).map { entry(id = "e$it", atMs = currentTime + it) }
        val state = McpHistoryUi.viewState({ entries }, null, null)
        assertTrue(state is McpHistoryViewState.Content)
        state as McpHistoryViewState.Content
        assertEquals(McpHistoryUi.MAX_DISPLAYED_ROWS, state.rows.size)
        assertEquals(250, state.matchedCount)
        assertEquals(150, state.hiddenCount)
    }

    @Test
    fun filterWithNoMatchesGivesEmptyContentNotError() {
        val state = McpHistoryUi.viewState({ listOf(entry()) }, "no-such-server", null)
        assertTrue(state is McpHistoryViewState.Content)
        state as McpHistoryViewState.Content
        assertTrue(state.rows.isEmpty())
        assertEquals(0, state.matchedCount)
        assertEquals(0, state.hiddenCount)
    }

    @Test
    fun loadingStateExistsForTheAsyncRead() {
        val loading: McpHistoryViewState = McpHistoryViewState.Loading
        assertTrue(loading is McpHistoryViewState)
    }

    // ------------------------------------------------------------ clearing (UI flow)

    @Test
    fun clearHistoryEmptiesTheSharedStoreAndSubsequentViewStateIsEmpty() {
        val store = InMemoryMcpExecutionHistoryStore()
        val history = McpExecutionHistory(store, now = { currentTime })
        history.append(entry(id = "1"))
        history.append(entry(id = "2"))
        assertEquals(2, history.size())
        assertTrue(McpHistoryUi.viewState({ history.list() }, null, null) is McpHistoryViewState.Content)

        // What the dialog's confirm step runs:
        history.clear()

        assertEquals(0, history.size())
        val state = McpHistoryUi.viewState({ history.list() }, null, null)
        assertTrue("cleared history must render Empty, was $state", state is McpHistoryViewState.Empty)

        // The store itself was reset — a different instance over the same store (the
        // executor's or a reopened dialog's) sees the cleared state: one storage, no residue.
        val otherInstance = McpExecutionHistory(store, now = { currentTime })
        assertEquals(0, otherInstance.size())
        assertTrue(otherInstance.list().isEmpty())
    }

    @Test
    fun clearingAlreadyEmptyHistoryIsSafeAndIdempotent() {
        val history = McpExecutionHistory(InMemoryMcpExecutionHistoryStore())
        history.clear()
        history.clear()
        assertEquals(0, history.size())
        val state = McpHistoryUi.viewState({ history.list() }, null, null)
        assertTrue(state is McpHistoryViewState.Empty)
    }

    @Test
    fun appendAfterClearWorksOnTheSameStore() {
        val store = InMemoryMcpExecutionHistoryStore()
        val history = McpExecutionHistory(store, now = { currentTime })
        history.append(entry(id = "1"))
        history.clear()
        history.append(entry(id = "2"))
        val rows = history.list()
        assertEquals(1, rows.size)
        assertEquals("2", rows[0].id)
        val state = McpHistoryUi.viewState({ history.list() }, null, null)
        assertTrue(state is McpHistoryViewState.Content)
        assertEquals(1, (state as McpHistoryViewState.Content).matchedCount)
    }
}
