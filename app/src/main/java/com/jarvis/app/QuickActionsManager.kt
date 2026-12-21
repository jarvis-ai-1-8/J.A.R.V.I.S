package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

class QuickActionsManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_quick", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun addAction(name: String, command: String) {
        val actions = getActions().toMutableMap()
        actions[name] = command
        prefs.edit().putString("actions", gson.toJson(actions)).apply()
    }

    fun getActions(): Map<String, String> {
        val json = prefs.getString("actions", null) ?: return emptyMap()
        val type = object : TypeToken<Map<String, String>>() {}.type
        return gson.fromJson(json, type) ?: emptyMap()
    }

    fun removeAction(name: String) {
        val actions = getActions().toMutableMap()
        actions.remove(name)
        prefs.edit().putString("actions", gson.toJson(actions)).apply()
    }
}
