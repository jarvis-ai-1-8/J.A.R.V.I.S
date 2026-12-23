package com.jarvis.assistant.ui.music

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MusicController status must report honest state (nothing loaded when no
 * internal player is active) rather than claiming playback.
 */
class MusicControllerStatusTest {

    @Test
    fun `status without a configured or active player reports no song`() {
        val message = MusicController.statusMessage()
        assertTrue(message.contains("No song is loaded"))
    }

    @Test
    fun `search without configuration returns empty list`() {
        val tracks = MusicController.search("believer")
        assertTrue(tracks.isEmpty())
    }
}
