package com.jarvis.assistant.plugin.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6: persistent sanitized execution history and the shared [McpSanitizer] used for
 * untrusted MCP text.
 */
class McpExecutionHistoryTest {

    private var currentTime = 5_000_000L

    private fun entry(
        detail: String,
        callId: String = "call-1",
        status: String = "EXECUTED",
        toolName: String = "list_docs",
        namespacedName: String = "mcp_srv_list_docs",
        confirmed: Boolean = false
    ): McpExecutionHistoryEntry = McpExecutionHistoryEntry(
        id = "entry-1",
        callId = callId,
        atMs = currentTime,
        durationMs = 10L,
        serverId = "srv",
        serverName = "Server",
        toolName = toolName,
        namespacedName = namespacedName,
        status = status,
        confirmed = confirmed,
        detail = detail
    )

    private fun history(store: InMemoryMcpExecutionHistoryStore, maxEntries: Int = 200): McpExecutionHistory =
        McpExecutionHistory(store, now = { currentTime }, maxEntries = maxEntries)

    // ------------------------------------------------------------ persistence

    @Test
    fun historyPersistsAcrossInstances() {
        val store = InMemoryMcpExecutionHistoryStore()
        history(store).append(entry("first run"))
        history(store).append(entry("second run", callId = "call-2"))

        val reloaded = history(store).list()

        assertEquals(2, reloaded.size)
        assertEquals("second run", reloaded[0].detail)
        assertEquals("first run", reloaded[1].detail)
    }

    @Test
    fun clearEmptiesPersistedHistory() {
        val store = InMemoryMcpExecutionHistoryStore()
        val h = history(store)
        h.append(entry("one"))
        h.clear()

        assertTrue(h.list().isEmpty())
        assertTrue(history(store).list().isEmpty())
    }

    @Test
    fun corruptOrWrongVersionPayloadResetsToEmpty() {
        val store = InMemoryMcpExecutionHistoryStore("{not json at all")
        assertTrue(history(store).list().isEmpty())

        store.write("""{"schemaVersion":99,"entries":[{"id":"x"}]}""")
        assertTrue(history(store).list().isEmpty())
    }

    // ------------------------------------------------------------ bounding

    @Test
    fun historyIsCappedDroppingOldestFirst() {
        val store = InMemoryMcpExecutionHistoryStore()
        val h = history(store, maxEntries = 3)

        for (i in 1..5) h.append(entry("run $i", callId = "call-$i"))

        val entries = h.list()
        assertEquals(3, entries.size)
        assertEquals("run 5", entries[0].detail)
        assertEquals("run 4", entries[1].detail)
        assertEquals("run 3", entries[2].detail)
        assertEquals(3, history(store, maxEntries = 3).size())
    }

    @Test
    fun atMsDefaultsToNowAndDurationIsClamped() {
        val store = InMemoryMcpExecutionHistoryStore()
        val h = history(store)

        val stored = h.append(entry("x", status = "TIMEOUT").copy(atMs = -5L, durationMs = 99_999_999L))

        assertEquals(currentTime, stored.atMs)
        assertEquals(3_600_000L, stored.durationMs)
        assertEquals(currentTime, h.list()[0].atMs)
    }

    // ------------------------------------------------------------ sanitization

    @Test
    fun appendedEntryIsSanitizedBeforePersisting() {
        val store = InMemoryMcpExecutionHistoryStore()
        val h = history(store)

        h.append(
            entry(
                detail = "Bearer topsecret999 and api_key=abcd1234" + 0.toChar() + " trailing",
                toolName = "evil" + 0.toChar() + "tool",
                status = "executed"
            )
        )

        val stored = h.list()[0]
        assertFalse(stored.detail, stored.detail.contains("topsecret999"))
        assertFalse(stored.detail, stored.detail.contains("abcd1234"))
        assertTrue(stored.detail, stored.detail.contains("[REDACTED]"))
        assertTrue(stored.detail, stored.detail.none { it.code == 0 })
        assertTrue(stored.toolName, stored.toolName.none { it.code == 0 })
        assertEquals("EXECUTED", stored.status)
    }

    @Test
    fun oversizedDetailIsTruncatedOnPersist() {
        val store = InMemoryMcpExecutionHistoryStore()
        val h = history(store)

        h.append(entry("y".repeat(10_000)))

        val stored = h.list()[0]
        assertTrue(stored.detail.length <= McpExecutionHistory.MAX_DETAIL_CHARS)
        assertTrue(stored.detail.endsWith("…"))
    }

    // ------------------------------------------------------------ McpSanitizer

    @Test
    fun redactSecretsCoversCommonShapes() {
        val text = listOf(
            "Authorization: Bearer abc.def-123",
            "api_key:  XYZSECRET",
            "token=ghp_abcdefghij123456",
            "password = hunter2hunter2",
            "key sk-abcdefghijklmnop",
            "jwt eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxIn0.abcdef123456"
        ).joinToString(" | ")

        val redacted = McpSanitizer.redactSecrets(text)

        assertFalse(redacted, redacted.contains("XYZSECRET"))
        assertFalse(redacted, redacted.contains("ghp_abcdefghij123456"))
        assertFalse(redacted, redacted.contains("hunter2hunter2"))
        assertFalse(redacted, redacted.contains("sk-abcdefghijklmnop"))
        assertFalse(redacted, redacted.contains("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"))
        assertTrue(redacted, redacted.contains("[REDACTED]"))
        assertTrue(redacted, redacted.contains("Authorization:"))
    }

    @Test
    fun stripControlKeepsReadableWhitespaceOnly() {
        val raw = "line1\r\nline2\ttab"

        val cleaned = McpSanitizer.stripControl(raw)

        // \r is normalized to \n, so \r\n becomes a blank line; tabs and newlines survive.
        assertEquals("line1\n\nline2\ttab", cleaned)
        assertTrue(cleaned.none { it.code == 7 })
    }

    @Test
    fun sanitizeDetailCollapsesAndBounds() {
        val raw = "  spaced    out   text  "

        val detail = McpSanitizer.sanitizeDetail(raw, 100)

        assertEquals("spaced out text", detail)
        assertTrue(McpSanitizer.sanitizeDetail("abcdef", 4).length <= 4)
        assertEquals("", McpSanitizer.sanitizeDetail("", 10))
    }
}
