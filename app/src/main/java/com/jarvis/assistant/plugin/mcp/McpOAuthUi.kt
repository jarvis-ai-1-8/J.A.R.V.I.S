package com.jarvis.assistant.plugin.mcp

/**
 * Display text for OAuth status in the Plugin Center (Phase 9). Pure and unit-tested;
 * contains no tokens — only state and relative expiry.
 */
object McpOAuthUi {

    /**
     * @param nowMs current epoch millis, injected for deterministic tests.
     * @return one of:
     *  - "Not authorized — connect to grant access"
     *  - "Authorized — expires in 45 min"
     *  - "Authorized — expires soon, will refresh automatically"
     *  - "Authorized — no expiry reported by the server"
     *  - "Authorization expired — connect to re-authorize"
     */
    fun statusText(status: McpOAuthStatus, nowMs: Long): String = when (status.kind) {
        McpOAuthStatusKind.NONE -> "Not authorized — connect to grant access"
        McpOAuthStatusKind.EXPIRED -> "Authorization expired — connect to re-authorize"
        McpOAuthStatusKind.EXPIRED_REFRESHABLE ->
            "Authorization expired — will refresh automatically on next use"
        McpOAuthStatusKind.ACTIVE -> {
            val expiresAt = status.expiresAtMs
            if (expiresAt == null) {
                "Authorized — no expiry reported by the server"
            } else {
                val remaining = expiresAt - nowMs
                if (remaining <= 60_000L) {
                    "Authorized — expires soon, will refresh automatically"
                } else {
                    "Authorized — expires in ${formatDuration(remaining)}"
                }
            }
        }
    }

    internal fun formatDuration(ms: Long): String {
        val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
        return when {
            totalSeconds < 60L -> "${totalSeconds}s"
            totalSeconds < 3_600L -> "${totalSeconds / 60L} min"
            totalSeconds < 86_400L -> "${totalSeconds / 3_600L} h"
            else -> "${totalSeconds / 86_400L} d"
        }
    }
}
