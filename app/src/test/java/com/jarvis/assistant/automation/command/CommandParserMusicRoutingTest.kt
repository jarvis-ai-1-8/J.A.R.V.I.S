package com.jarvis.assistant.automation.command

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Routing tests: normal music requests must route to the internal Music Center
 * (PlayMedia / SearchMedia), while explicit YouTube requests stay on the
 * YouTube path.
 */
class CommandParserMusicRoutingTest {

    private fun commandOf(input: String): JarvisCommand? {
        val parsed = CommandParser.parse(input)
        return parsed.command
    }

    @Test
    fun `play with a song query routes to internal music`() {
        val cmd = commandOf("play believer")
        assertTrue(cmd is JarvisCommand.PlayMedia)
        assertEquals("believer", (cmd as JarvisCommand.PlayMedia).query)
    }

    @Test
    fun `play with Hinglish suffix routes to internal music`() {
        val cmd = commandOf("naa songs bajao")
        assertTrue(cmd is JarvisCommand.PlayMedia)
    }

    @Test
    fun `play my favorite song routes to internal music`() {
        val cmd = commandOf("play my favorite song")
        assertTrue(cmd is JarvisCommand.PlayMedia)
        assertEquals("my favorite song", (cmd as JarvisCommand.PlayMedia).query)
    }

    @Test
    fun `play with explicit youtube stays on youtube path`() {
        val cmd = commandOf("play believer on youtube")
        assertTrue(cmd is JarvisCommand.PlayYouTube)
    }

    @Test
    fun `open this song on youtube stays on youtube path`() {
        val cmd = commandOf("open this song on youtube")
        assertTrue(cmd is JarvisCommand.PlayYouTube)
    }

    @Test
    fun `play on youtube stays on youtube path`() {
        val cmd = commandOf("play believer in youtube")
        assertTrue(cmd is JarvisCommand.PlayYouTube)
    }

    @Test
    fun `open youtube and play stays on youtube path`() {
        val cmd = commandOf("open youtube and play believer")
        assertTrue(cmd is JarvisCommand.PlayYouTube)
    }

    @Test
    fun `play the next song routes to next media`() {
        val cmd = commandOf("play the next song")
        assertTrue(cmd is JarvisCommand.NextMedia)
    }

    @Test
    fun `search relaxing music routes to internal search`() {
        val cmd = commandOf("search relaxing music")
        assertTrue(cmd is JarvisCommand.SearchMedia)
        assertEquals("relaxing music", (cmd as JarvisCommand.SearchMedia).query)
    }

    @Test
    fun `search with non-music query does not route to internal search`() {
        val cmd = commandOf("search python tutorial")
        assertNull(cmd as? JarvisCommand.SearchMedia)
    }

    @Test
    fun `isExplicitYouTubeRequest detects explicit targets`() {
        assertTrue(CommandParser.isExplicitYouTubeRequest("play x on youtube"))
        assertTrue(CommandParser.isExplicitYouTubeRequest("youtube pe x chalao"))
        assertTrue(CommandParser.isExplicitYouTubeRequest("open this on yt"))
        assertTrue(CommandParser.isExplicitYouTubeRequest("play x in youtube"))
        assertTrue(CommandParser.isExplicitYouTubeRequest("search x on youtube"))
        assertTrue(CommandParser.isExplicitYouTubeRequest("open youtube and play x"))
        assertTrue(CommandParser.isExplicitYouTubeRequest("play x on YT"))
        assertTrue(CommandParser.isExplicitYouTubeRequest("open youtube"))
        assertTrue(CommandParser.isExplicitYouTubeRequest("youtube"))
        assertFalse(CommandParser.isExplicitYouTubeRequest("play believer"))
        assertFalse(CommandParser.isExplicitYouTubeRequest("play naa songs"))
        assertFalse(CommandParser.isExplicitYouTubeRequest("search relaxing music"))
    }
}
