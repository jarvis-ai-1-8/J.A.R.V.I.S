package com.jarvis.assistant.plugin.mcp

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 9: the in-process browser↔app redirect hand-off. Verifies exact redirect
 * matching, completion, superseding, cancellation and that a forged redirect can never
 * complete an attempt.
 */
class McpOAuthCoordinatorTest {

    private val redirect = McpOAuthClient.REDIRECT_URI // jarvismcp://oauth/callback

    @After
    fun tearDown() {
        McpOAuthCoordinator.cancel()
    }

    @Test
    fun `delivering the matching redirect completes the awaiting coroutine`() = runBlocking {
        val deferred = McpOAuthCoordinator.begin("state-1", redirect)
        assertTrue(McpOAuthCoordinator.hasPending())
        assertEquals("state-1", McpOAuthCoordinator.pendingState())

        val callback = "jarvismcp://oauth/callback?code=abc&state=state-1"
        assertTrue(McpOAuthCoordinator.deliver(callback))

        assertEquals(callback, deferred.await())
        assertFalse(McpOAuthCoordinator.hasPending())
        assertFalse(McpOAuthCoordinator.deliver(callback)) // second delivery is not consumed
    }

    @Test
    fun `a redirect with a different scheme host or path is not consumed`() = runBlocking {
        val deferred = McpOAuthCoordinator.begin("state-1", redirect)

        assertFalse(McpOAuthCoordinator.deliver("http://oauth/callback?code=abc&state=state-1"))
        assertFalse(McpOAuthCoordinator.deliver("jarvismcp://evil/callback?code=abc&state=state-1"))
        assertFalse(McpOAuthCoordinator.deliver("jarvismcp://oauth/other?code=abc&state=state-1"))
        assertFalse(McpOAuthCoordinator.deliver("not a uri"))
        assertFalse(deferred.isCompleted)
        assertTrue(McpOAuthCoordinator.hasPending())

        assertTrue(McpOAuthCoordinator.deliver("JARVISMCP://OAUTH/callback?code=abc&state=state-1"))
        assertEquals("JARVISMCP://OAUTH/callback?code=abc&state=state-1", deferred.await())
    }

    @Test
    fun `delivering with nothing pending is a no-op`() {
        assertFalse(McpOAuthCoordinator.deliver("jarvismcp://oauth/callback?code=abc&state=state-1"))
    }

    @Test
    fun `starting a new attempt supersedes and cancels the previous one`() = runBlocking {
        val first = McpOAuthCoordinator.begin("state-1", redirect)
        val second = McpOAuthCoordinator.begin("state-2", redirect)

        assertTrue(first.isCancelled)
        assertFalse(second.isCancelled)
        assertEquals("state-2", McpOAuthCoordinator.pendingState())

        assertTrue(McpOAuthCoordinator.deliver("jarvismcp://oauth/callback?code=abc&state=state-2"))
        assertEquals("jarvismcp://oauth/callback?code=abc&state=state-2", second.await())
    }

    @Test
    fun `cancel abandons the pending attempt`() = runBlocking {
        val deferred = McpOAuthCoordinator.begin("state-1", redirect)
        McpOAuthCoordinator.cancel()

        assertTrue(deferred.isCancelled)
        assertFalse(McpOAuthCoordinator.hasPending())
        assertEquals(null, McpOAuthCoordinator.pendingState())
        assertFalse(McpOAuthCoordinator.deliver("jarvismcp://oauth/callback?code=abc&state=state-1"))
    }

    @Test
    fun `redirect matching is exact on scheme authority and path but ignores the query`() {
        assertTrue(McpOAuthCoordinator.redirectMatches("jarvismcp://oauth/callback?code=x", redirect))
        assertTrue(McpOAuthCoordinator.redirectMatches("jarvismcp://oauth/callback", redirect))
        assertFalse(McpOAuthCoordinator.redirectMatches("jarvismcp://oauth/callback/extra", redirect))
        assertFalse(McpOAuthCoordinator.redirectMatches("jarvismcp://oauth:443/callback", redirect))
        assertFalse(McpOAuthCoordinator.redirectMatches("jarvismcp://oauth/", redirect))
        assertFalse(McpOAuthCoordinator.redirectMatches("https://oauth/callback", redirect))
        assertFalse(McpOAuthCoordinator.redirectMatches("jarvismcp://user@oauth/callback", redirect))
        assertFalse(McpOAuthCoordinator.redirectMatches("::not a uri::", redirect))
    }
}
