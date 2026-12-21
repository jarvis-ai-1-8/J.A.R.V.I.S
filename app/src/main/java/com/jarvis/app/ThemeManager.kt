package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences

class ThemeManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_theme", Context.MODE_PRIVATE)

    fun isDarkMode(): Boolean = prefs.getBoolean("dark", false)

    fun toggleDarkMode(): Boolean {
        val newMode = !isDarkMode()
        prefs.edit().putBoolean("dark", newMode).apply()
        return newMode
    }

    fun setDarkMode(enabled: Boolean) {
        prefs.edit().putBoolean("dark", enabled).apply()
    }
}
