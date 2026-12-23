package com.jarvis.assistant.background

/**
 * Thread-safe FIFO queue for typed chat messages that arrive while the
 * conversation service or its Gemini Live WebSocket is still starting.
 */
class PendingTextMessageQueue(private val maxSize: Int = DEFAULT_MAX_SIZE) {

    companion object {
        const val DEFAULT_MAX_SIZE = 50
    }

    private val lock = Any()
    private val messages = ArrayDeque<String>()

    /** Adds a trimmed non-blank message. Returns false for blank input or a full queue. */
    fun enqueue(rawText: String): Boolean {
        val text = rawText.trim()
        if (text.isEmpty()) return false
        synchronized(lock) {
            if (messages.size >= maxSize) return false
            messages.addLast(text)
            return true
        }
    }

    /** Returns the next message without removing it, or null when empty. */
    fun peek(): String? = synchronized(lock) { messages.firstOrNull() }

    /** Removes and returns the next message, or null when empty. */
    fun poll(): String? = synchronized(lock) { messages.removeFirstOrNull() }

    fun size(): Int = synchronized(lock) { messages.size }

    fun isEmpty(): Boolean = synchronized(lock) { messages.isEmpty() }

    fun clear() = synchronized(lock) { messages.clear() }
}
