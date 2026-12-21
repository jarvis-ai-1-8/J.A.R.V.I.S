package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

class CommandHistoryManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_commands", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun addCommand(command: String) {
        val commands = getCommands().toMutableList()
        if (commands.isNotEmpty() && commands.last() == command) return
        commands.add(command)
        if (commands.size > 100) {
            commands.removeAt(0)
        }
        prefs.edit().putString("commands", gson.toJson(commands)).apply()
    }

    fun getCommands(): List<String> {
        val json = prefs.getString("commands", null) ?: return emptyList()
        val type = object : TypeToken<List<String>>() {}.type
        return gson.fromJson(json, type) ?: emptyList()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }
}
