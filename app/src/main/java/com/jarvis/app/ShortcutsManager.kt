package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class Shortcut(val id: Long = System.currentTimeMillis(), val label: String, val url: String)

class ShortcutsManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_shortcuts", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun addShortcut(label: String, url: String) {
        val shortcuts = getShortcuts().toMutableList()
        shortcuts.add(Shortcut(label = label, url = url))
        prefs.edit().putString("shortcuts", gson.toJson(shortcuts)).apply()
    }

    fun getShortcuts(): List<Shortcut> {
        val json = prefs.getString("shortcuts", null) ?: return emptyList()
        val type = object : TypeToken<List<Shortcut>>() {}.type
        return gson.fromJson(json, type) ?: emptyList()
    }

    fun deleteShortcut(id: Long) {
        val shortcuts = getShortcuts().filter { it.id != id }
        prefs.edit().putString("shortcuts", gson.toJson(shortcuts)).apply()
    }
}
