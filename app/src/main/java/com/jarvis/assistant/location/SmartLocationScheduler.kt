package com.jarvis.assistant.location

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.util.Log

/**
 * Battery-friendly background scheduling using JobScheduler.
 * No exact alarms and no continuous GPS polling. Execution timing is controlled by Android.
 */
object SmartLocationScheduler {
    private const val TAG = "SmartLocScheduler"
    private const val JOB_ID = 42071

    fun scheduleIfNeeded(context: Context) {
        val app = context.applicationContext
        val prefs = LocationPrefs(app)
        val tasks = prefs.getTasks().filter { it.enabled }
        if (!prefs.smartLocationEnabled || !prefs.backgroundTasksEnabled || tasks.isEmpty()) {
            cancelAll(app)
            return
        }
        if (!com.jarvis.assistant.util.PermissionHelper.hasBackgroundLocationPermission(app)) {
            cancelAll(app)
            return
        }
        val scheduler = app.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        val interval = if (prefs.batteryFriendly) 30L * 60L * 1000L else 15L * 60L * 1000L
        val builder = JobInfo.Builder(JOB_ID, ComponentName(app, SmartLocationJobService::class.java))
            .setPersisted(false)
            .setRequiresCharging(false)
            .setRequiresDeviceIdle(false)
            .setPeriodic(interval)

        if (prefs.batteryFriendly) {
            builder.setRequiresBatteryNotLow(true)
        }
        try {
            val result = scheduler.schedule(builder.build())
            if (result != JobScheduler.RESULT_SUCCESS) {
                Log.w(TAG, "Job schedule rejected")
            }
        } catch (_: Exception) {
            // Best effort; do not crash.
        }
    }

    fun cancelAll(context: Context) {
        val scheduler = context.applicationContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        try { scheduler.cancel(JOB_ID) } catch (_: Exception) {}
    }
}
