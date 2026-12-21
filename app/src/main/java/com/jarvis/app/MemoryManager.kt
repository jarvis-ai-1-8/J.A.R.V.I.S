package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

class MemoryManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_memory", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun saveMemory(key: String, value: String) {
        val memories = getAllMemories().toMutableMap()
        memories[key] = value
        val json = gson.toJson(memories)
        prefs.edit().putString("memories", json).apply()
    }

    fun getMemory(key: String): String? {
        return getAllMemories()[key]
    }

    fun getAllMemories(): Map<String, String> {
        val json = prefs.getString("memories", null) ?: return emptyMap()
        val type = object : TypeToken<Map<String, String>>() {}.type
        return gson.fromJson(json, type) ?: emptyMap()
    }

    fun deleteMemory(key: String) {
        val memories = getAllMemories().toMutableMap()
        memories.remove(key)
        val json = gson.toJson(memories)
        prefs.edit().putString("memories", json).apply()
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    fun saveConversation(userMsg: String, aiMsg: String) {
        val conversations = getConversations().toMutableList()
        conversations.add(Pair(userMsg, aiMsg))
        if (conversations.size > 50) {
            conversations.removeAt(0)
        }
        val json = gson.toJson(conversations)
        prefs.edit().putString("conversations", json).apply()
    }

    fun getConversations(): List<Pair<String, String>> {
        val json = prefs.getString("conversations", null) ?: return emptyList()
        val type = object : TypeToken<List<Pair<String, String>>>() {}.type
        return gson.fromJson(json, type) ?: emptyList()
    }

    fun getContextForAI(): String {
        val memories = getAllMemories()
        val conversations = getConversations().takeLast(10)
        val sb = StringBuilder()
        if (memories.isNotEmpty()) {
            sb.append("Long-term memories:\n")
            memories.forEach { (k, v) -> sb.append("- $k: $v\n") }
            sb.append("\n")
        }
        if (conversations.isNotEmpty()) {
            sb.append("Recent conversation:\n")
            conversations.forEach { (u, a) -> 
                sb.append("User: $u\n")
                sb.append("Assistant: $a\n\n")
            }
        }
        return sb.toString()
    }
}
