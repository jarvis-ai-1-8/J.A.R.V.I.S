package com.jarvis.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Schedule rescheduling broadcast policy.
 *
 * Locked-boot handling is intentionally not enabled: schedules are stored in
 * credential-encrypted SharedPreferences and the application initializes
 * components that are unavailable before the user unlocks the device. Only
 * post-unlock broadcasts are handled.
 */
internal object ScheduleBootActions {
    fun shouldReschedule(action: String?): Boolean = when (action) {
        Intent.ACTION_BOOT_COMPLETED,
        Intent.ACTION_MY_PACKAGE_REPLACED,
        Intent.ACTION_TIME_CHANGED, // android.intent.action.TIME_SET
        Intent.ACTION_TIMEZONE_CHANGED -> true
        else -> false
    }
}

class ScheduleBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (ScheduleBootActions.shouldReschedule(intent.action)) {
            ScheduleManager(context).rescheduleAll()
        }
    }
}
