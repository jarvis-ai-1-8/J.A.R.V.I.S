package com.jarvis.assistant.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Reschedules battery-friendly location reminder checks after reboot, if the user
 * explicitly enabled background tasks and permission is still granted.
 * No GPS polling happens here.
 */
class SmartLocationBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_LOCKED_BOOT_COMPLETED) return
        try {
            val prefs = LocationPrefs(context.applicationContext)
            if (!prefs.smartLocationEnabled || !prefs.backgroundTasksEnabled) return
            if (!com.jarvis.assistant.util.PermissionHelper.hasBackgroundLocationPermission(context)) {
                prefs.backgroundTasksEnabled = false
                return
            }
            SmartLocationScheduler.scheduleIfNeeded(context.applicationContext)
        } catch (_: Exception) {
        }
    }
}
