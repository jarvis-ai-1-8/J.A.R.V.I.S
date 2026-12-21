package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences

class OwnerManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_owner", Context.MODE_PRIVATE)

    fun setOwnerPin(pin: String) {
        prefs.edit().putString("owner_pin", pin).apply()
        prefs.edit().putBoolean("owner_verified", false).apply()
    }

    fun getOwnerPin(): String? = prefs.getString("owner_pin", null)

    fun verifyOwner(pin: String): Boolean {
        val storedPin = getOwnerPin()
        return if (storedPin != null && storedPin == pin) {
            prefs.edit().putBoolean("owner_verified", true).apply()
            true
        } else {
            false
        }
    }

    fun isOwnerVerified(): Boolean = prefs.getBoolean("owner_verified", false)

    fun logoutOwner() {
        prefs.edit().putBoolean("owner_verified", false).apply()
    }

    fun hasOwnerPin(): Boolean = getOwnerPin() != null

    fun isSecureFeatureAllowed(): Boolean = isOwnerVerified()
}
