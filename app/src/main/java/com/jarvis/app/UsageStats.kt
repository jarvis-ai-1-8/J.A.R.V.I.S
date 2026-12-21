package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

class UsageStats(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_stats", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun incrementQueries() {
        val count = prefs.getInt("queries", 0)
        prefs.edit().putInt("queries", count + 1).apply()
    }

    fun getQueries(): Int = prefs.getInt("queries", 0)

    fun incrementReminders() {
        val count = prefs.getInt("reminders", 0)
        prefs.edit().putInt("reminders", count + 1).apply()
    }

    fun getReminders(): Int = prefs.getInt("reminders", 0)

    fun incrementTasks() {
        val count = prefs.getInt("tasks", 0)
        prefs.edit().putInt("tasks", count + 1).apply()
    }

    fun getTasks(): Int = prefs.getInt("tasks", 0)

    fun getAllStats(): String {
        return "Queries: ${getQueries()}, Reminders: ${getReminders()}, Tasks: ${getTasks()}"
    }
}
