package com.jarvis.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.jarvis.app.ui.home.MainActivity

class ScheduleReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_TRIGGER = "com.jarvis.app.SCHEDULE_ALARM"
        const val ACTION_SNOOZE = "com.jarvis.app.SCHEDULE_SNOOZE"
        const val ACTION_DISMISS = "com.jarvis.app.SCHEDULE_DISMISS"
        const val EXTRA_SCHEDULE_ID = "schedule_id"
        const val EXTRA_TITLE = "title"
        const val EXTRA_MESSAGE = "message"

        private const val CHANNEL_ID = "jarvis_schedule_channel"
        private const val SNOOZE_MINUTES = 10
    }

    override fun onReceive(context: Context, intent: Intent) {
        val manager = ScheduleManager(context)
        val scheduleId = intent.getLongExtra(EXTRA_SCHEDULE_ID, -1L)
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (scheduleId < 0L) {
            showLegacyNotification(context, notificationManager, intent)
            return
        }

        when (intent.action) {
            ACTION_SNOOZE -> {
                manager.snoozeSchedule(scheduleId, SNOOZE_MINUTES)
                notificationManager.cancel(notificationId(scheduleId))
            }
            ACTION_DISMISS -> {
                notificationManager.cancel(notificationId(scheduleId))
            }
            else -> {
                val schedule = manager.getSchedule(scheduleId) ?: return
                showNotification(context, notificationManager, schedule)
                manager.onScheduleTriggered(scheduleId)
            }
        }
    }

    private fun showNotification(context: Context, notificationManager: NotificationManager, schedule: Schedule) {
        createChannel(notificationManager)
        val message = schedule.description.ifBlank { "Scheduled reminder" }
        val notificationId = notificationId(schedule.id)

        val contentIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val snoozeIntent = Intent(context, ScheduleReceiver::class.java).apply {
            action = ACTION_SNOOZE
            putExtra(EXTRA_SCHEDULE_ID, schedule.id)
        }
        val snoozePendingIntent = PendingIntent.getBroadcast(
            context,
            notificationId,
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val dismissIntent = Intent(context, ScheduleReceiver::class.java).apply {
            action = ACTION_DISMISS
            putExtra(EXTRA_SCHEDULE_ID, schedule.id)
        }
        val dismissPendingIntent = PendingIntent.getBroadcast(
            context,
            notificationId,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(schedule.title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(0, "Snooze $SNOOZE_MINUTES min", snoozePendingIntent)
            .addAction(0, "Dismiss", dismissPendingIntent)
            .build()

        notificationManager.notify(notificationId, notification)
    }

    private fun showLegacyNotification(context: Context, notificationManager: NotificationManager, intent: Intent) {
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "Jarvis Schedule"
        val message = intent.getStringExtra(EXTRA_MESSAGE) ?: "Scheduled task"

        createChannel(notificationManager)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .build()

        notificationManager.notify(System.currentTimeMillis().toInt(), notification)
    }

    private fun createChannel(notificationManager: NotificationManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Jarvis Schedules",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Scheduled reminders, routines, and tasks from Jarvis"
                enableVibration(true)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun notificationId(scheduleId: Long): Int =
        (scheduleId xor (scheduleId ushr 32)).toInt()
}
