package com.jarvis.assistant.background

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingTextMessageQueueTest {

    @Test
    fun queueTrimsAndRejectsBlankMessages() {
        val queue = PendingTextMessageQueue(maxSize = 2)
        assertTrue(queue.enqueue("  hello  "))
        assertFalse(queue.enqueue("   "))
        assertEquals("hello", queue.peek())
        assertEquals(1, queue.size())
    }

    @Test
    fun queueDeliversMessagesInFifoOrderIncludingRepeats() {
        val queue = PendingTextMessageQueue()
        assertTrue(queue.enqueue("first"))
        assertTrue(queue.enqueue("second"))
        assertTrue(queue.enqueue("first"))

        assertEquals("first", queue.peek())
        assertEquals("first", queue.poll())
        assertEquals("second", queue.poll())
        assertEquals("first", queue.poll())
        assertNull(queue.poll())
        assertTrue(queue.isEmpty())
    }

    @Test
    fun queueRejectsOverflowWithoutDroppingExistingMessages() {
        val queue = PendingTextMessageQueue(maxSize = 2)
        assertTrue(queue.enqueue("one"))
        assertTrue(queue.enqueue("two"))
        assertFalse(queue.enqueue("three"))

        assertEquals(2, queue.size())
        assertEquals("one", queue.poll())
        assertEquals("two", queue.poll())
        assertTrue(queue.isEmpty())
    }

    @Test
    fun clearRemovesQueuedMessages() {
        val queue = PendingTextMessageQueue()
        queue.enqueue("one")
        queue.enqueue("two")
        queue.clear()
        assertTrue(queue.isEmpty())
        assertNull(queue.peek())
    }
}
