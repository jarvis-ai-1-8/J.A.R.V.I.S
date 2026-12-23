package com.jarvis.assistant.data.repository

import com.jarvis.assistant.data.model.ChatTurn

/** Pure chat history append rules shared by [ChatRepository] and unit tests. */
internal object ChatHistory {
    const val MAX_TURNS = 100

    /**
     * Returns a new history containing the appended turn, or null when both
     * sides are blank. Consecutive turns are never collapsed: users can
     * legitimately send the same message more than once.
     */
    fun appendTurn(current: List<ChatTurn>, userText: String, jarvisText: String): List<ChatTurn>? {
        val cleanUser = userText.trim()
        val cleanJarvis = jarvisText.trim()
        if (cleanUser.isEmpty() && cleanJarvis.isEmpty()) return null

        val updated = current.toMutableList()
        updated.add(
            ChatTurn(
                userTranscript = cleanUser.ifEmpty { "(Audio query)" },
                jarvisResponse = cleanJarvis.ifEmpty { "(Audio response)" }
            )
        )
        while (updated.size > MAX_TURNS) {
            updated.removeAt(0)
        }
        return updated
    }
}
