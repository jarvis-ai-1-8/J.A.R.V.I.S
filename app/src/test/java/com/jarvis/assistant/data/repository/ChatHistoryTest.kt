package com.jarvis.assistant.data.repository

import com.jarvis.assistant.data.model.ChatTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ChatHistoryTest {

    @Test
    fun repeatedIdenticalTurnsArePreserved() {
        var history = emptyList<ChatTurn>()
        history = ChatHistory.appendTurn(history, "hello", "Hi!")!!
        history = ChatHistory.appendTurn(history, "hello", "Hi!")!!

        assertEquals(2, history.size)
        assertEquals(listOf("hello", "hello"), history.map { it.userTranscript })
        assertNotEquals(history[0].id, history[1].id)
    }

    @Test
    fun blankTurnsAreIgnored() {
        assertNull(ChatHistory.appendTurn(emptyList(), "   ", "\n"))
    }

    @Test
    fun trimsTextAndUsesPlaceholdersForSingleSidedTurns() {
        val userOnly = ChatHistory.appendTurn(emptyList(), "  hi  ", "   ")!!
        assertEquals("hi", userOnly.single().userTranscript)
        assertEquals("(Audio response)", userOnly.single().jarvisResponse)

        val assistantOnly = ChatHistory.appendTurn(emptyList(), "", "  reply  ")!!
        assertEquals("(Audio query)", assistantOnly.single().userTranscript)
        assertEquals("reply", assistantOnly.single().jarvisResponse)
    }

    @Test
    fun historyIsCappedToNewestTurns() {
        var history = emptyList<ChatTurn>()
        repeat(ChatHistory.MAX_TURNS + 5) { index ->
            history = ChatHistory.appendTurn(history, "user $index", "reply $index")!!
        }
        assertEquals(ChatHistory.MAX_TURNS, history.size)
        assertEquals("user 5", history.first().userTranscript)
        assertEquals("user ${ChatHistory.MAX_TURNS + 4}", history.last().userTranscript)
    }
}
