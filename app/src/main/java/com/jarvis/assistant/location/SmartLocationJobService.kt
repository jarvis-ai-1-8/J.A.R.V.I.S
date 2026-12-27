package com.jarvis.assistant.location

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.jarvis.assistant.util.PermissionHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Periodic, battery-friendly task evaluator. Runs only when scheduled by SmartLocationScheduler.
 * No continuous GPS polling. Android controls actual execution timing.
 */
class SmartLocationJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onStartJob(params: JobParameters?): Boolean {
        val app = applicationContext
        val prefs = LocationPrefs(app)
        val tasks = prefs.getTasks().filter { it.enabled }
        if (!prefs.smartLocationEnabled || !prefs.backgroundTasksEnabled || tasks.isEmpty() || !PermissionHelper.hasBackgroundLocationPermission(app)) {
            SmartLocationScheduler.cancelAll(app)
            jobFinished(params, false)
            return false
        }

        scope.launch {
            try {
                val manager = SmartLocationManager(app)
                val locResult = manager.getCurrentLocation()
                val now = System.currentTimeMillis()
                if (locResult.isFailure) {
                    prefs.lastCheckStatus = "Background check failed: ${locResult.exceptionOrNull()?.message ?: "location unavailable"}"
                    jobFinished(params, false)
                    return@launch
                }
                val current = locResult.getOrNull() ?: run {
                    jobFinished(params, false)
                    return@launch
                }

                var updated = prefs.getTasks()
                var changed = false
                for (task in updated.toList()) {
                    val eval = SmartLocationEvaluator.evaluate(task, current, now)
                    if (eval.distanceMeters == null && eval.task == task) continue
                    if (eval.shouldNotify) {
                        showReminderNotification(
                            app,
                            task.id.hashCode(),
                            "Location reminder",
                            "You are near ${task.destinationLabel ?: task.label}."
                        )
                    }
                    if (eval.task != task) {
                        updated = updated.map { if (it.id == task.id) eval.task else it }
                        changed = true
                    }
                }
                if (changed) prefs.saveTasks(updated)
                prefs.lastCheckAtMs = now
                prefs.lastCheckStatus = "Background task check completed"
                prefs.markHistoryPresent()

                // Reschedule only if still needed.
                val remaining = prefs.getTasks().any { it.enabled }
                if (!remaining || !prefs.backgroundTasksEnabled) {
                    SmartLocationScheduler.cancelAll(app)
                } else {
                    SmartLocationScheduler.scheduleIfNeeded(app)
                }
            } catch (_: Exception) {
                // Never crash from background task.
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        // Do not promise retry; scheduler will handle next window if still needed.
        return false
    }

    override fun onDestroy() {
        try { scope.cancel() } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun showReminderNotification(context: Context, id: Int, title: String, text: String) {
        try {
            val channelId = "jarvis_location_reminders"
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(channelId, "Location reminders", NotificationManager.IMPORTANCE_DEFAULT)
                channel.description = "Reminders for user-requested location tasks"
                nm.createNotificationChannel(channel)
            }
            val notif = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            NotificationManagerCompat.from(context).notify(id, notif)
        } catch (_: SecurityException) {
            // Notification permission may be denied; ignore safely.
        } catch (_: Exception) {
        }
    }
}
