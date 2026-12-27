package com.jarvis.assistant.plugin.mcp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import java.net.URI

/**
 * In-process hand-off between the browser tab and the redirect activity (Phase 9).
 *
 * Holds exactly one pending authorization attempt (state + expected redirect + the
 * awaiting coroutine). Everything is memory-only: a process death mid-flow simply means
 * the flow must be started again — no verifier, state or code is ever persisted, and
 * nothing here is ever logged.
 *
 * [deliver] accepts only a URI whose scheme/authority/path exactly match the redirect
 * that was sent; the cryptographic `state` check happens afterwards in
 * [McpOAuthClient.parseCallback].
 */
object McpOAuthCoordinator {

    private class Pending(
        val state: String,
        val redirectUri: String,
        val deferred: CompletableDeferred<String>
    )

    @Volatile
    private var pending: Pending? = null

    /** Starts a new attempt, superseding (cancelling) any previous one. */
    fun begin(state: String, redirectUri: String): Deferred<String> {
        cancel()
        val deferred = CompletableDeferred<String>()
        pending = Pending(state, redirectUri, deferred)
        return deferred
    }

    /** True when an authorization attempt is awaiting its callback. */
    fun hasPending(): Boolean = pending != null

    /** The state of the in-flight attempt (for tests/status); null when none. */
    fun pendingState(): String? = pending?.state

    /**
     * Called by the redirect activity. Completes the awaiting coroutine only when the URI
     * matches the pending attempt's redirect exactly; returns whether it was consumed.
     */
    fun deliver(uri: String): Boolean {
        val current = pending ?: return false
        if (!redirectMatches(uri, current.redirectUri)) return false
        pending = null
        current.deferred.complete(uri)
        return true
    }

    /** Abandons the pending attempt; the awaiting coroutine is cancelled. */
    fun cancel() {
        val current = pending ?: return
        pending = null
        current.deferred.cancel()
    }

    /** Exact redirect match: scheme, authority (host:port) and path; query is ignored. */
    internal fun redirectMatches(uri: String, expected: String): Boolean {
        val actual = try {
            URI(uri)
        } catch (_: Exception) {
            return false
        }
        val want = try {
            URI(expected)
        } catch (_: Exception) {
            return false
        }
        return actual.scheme.equals(want.scheme, ignoreCase = true) &&
            actual.authority.equals(want.authority, ignoreCase = true) &&
            actual.path == want.path
    }
}
