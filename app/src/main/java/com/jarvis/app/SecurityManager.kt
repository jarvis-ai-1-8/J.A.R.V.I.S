package com.jarvis.app
import android.content.Context
import android.content.SharedPreferences
class SecurityManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_sec", Context.MODE_PRIVATE)
    fun enableBiometric(): Boolean { prefs.edit().putBoolean("bio", true).apply(); return true }
    fun isBiometricEnabled(): Boolean = prefs.getBoolean("bio", false)
    fun lockApp() { prefs.edit().putBoolean("locked", true).apply() }
    fun unlockApp() { prefs.edit().putBoolean("locked", false).apply() }
    fun isLocked(): Boolean = prefs.getBoolean("locked", false)
}
