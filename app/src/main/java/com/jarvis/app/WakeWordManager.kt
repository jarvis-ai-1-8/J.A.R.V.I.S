package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences

class WakeWordManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_wakeword", Context.MODE_PRIVATE)

    fun getWakeWords(): Set<String> {
        val default = setOf("jarvis", "hey jarvis", "ok jarvis", "hello jarvis")
        return prefs.getStringSet("wakewords", default) ?: default
    }

    fun addWakeWord(word: String) {
        val words = getWakeWords().toMutableSet()
        words.add(word.lowercase())
        prefs.edit().putStringSet("wakewords", words).apply()
    }

    fun removeWakeWord(word: String) {
        val words = getWakeWords().toMutableSet()
        words.remove(word.lowercase())
        prefs.edit().putStringSet("wakewords", words).apply()
    }

    fun isWakeWordDetected(text: String): Boolean {
        val lower = text.lowercase().trim()
        return getWakeWords().any { lower.contains(it) }
    }

    fun extractCommand(text: String): String {
        val lower = text.lowercase().trim()
        val wakeWord = getWakeWords().find { lower.contains(it) }
        return if (wakeWord != null) {
            lower.replace(wakeWord, "").trim()
        } else {
            text.trim()
        }
    }
}
