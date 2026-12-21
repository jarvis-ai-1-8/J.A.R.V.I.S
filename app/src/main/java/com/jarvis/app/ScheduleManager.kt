package com.jarvis.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.time.Instant
import java.time.ZoneId
import kotlin.math.max

data class Schedule(
    val id: Long = System.currentTimeMillis(),
    val title: String,
    val description: String = "",
    val hour: Int = 0,
    val minute: Int = 0,
    val daysOfWeek: List<Int> = listOf(1, 2, 3, 4, 5, 6, 7),
    val isEnabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val lastTriggeredAt: Long = 0L,
    val oneTimeAt: Long? = null,
    val snoozeAt: Long? = null,
    val timeZoneId: String? = null
) {
    val isRepeating: Boolean
        get() = oneTimeAt == null
}

class ScheduleManager(context: Context) {
    companion object {
        val ALL_DAYS: List<Int> = listOf(1, 2, 3, 4, 5, 6, 7)
        val WEEKDAYS: List<Int> = listOf(1, 2, 3, 4, 5)
        val WEEKENDS: List<Int> = listOf(6, 7)

        private const val PREFS_NAME = "jarvis_schedules"
        private const val KEY_SCHEDULES = "schedules"
        private const val ALARM_ACTION = "com.jarvis.app.SCHEDULE_ALARM"
    }

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val gson = Gson()
    private val lock = Any()

    fun addSchedule(
        title: String,
        description: String,
        hour: Int,
        minute: Int,
        daysOfWeek: List<Int> = ALL_DAYS,
        isEnabled: Boolean = true,
        timeZoneId: String? = null
    ): Schedule = synchronized(lock) {
        val schedule = Schedule(
            title = title.trim().ifBlank { "Jarvis Schedule" },
            description = description.trim(),
            hour = hour.coerceIn(0, 23),
            minute = minute.coerceIn(0, 59),
            daysOfWeek = normalizeDays(daysOfWeek),
            isEnabled = isEnabled,
            timeZoneId = normalizeTimeZoneId(timeZoneId)
        )
        persist(getSchedules() + schedule)
        if (schedule.isEnabled) scheduleAlarm(schedule)
        schedule
    }

    fun addOneTimeSchedule(
        title: String,
        description: String,
        triggerAtMillis: Long,
        timeZoneId: String? = null
    ): Schedule = synchronized(lock) {
        val triggerAt = max(triggerAtMillis, System.currentTimeMillis() + 1_000L)
        val zone = timeZoneFor(timeZoneId)
        val trigger = Instant.ofEpochMilli(triggerAt).atZone(zone)
        val schedule = Schedule(
            title = title.trim().ifBlank { "Jarvis Schedule" },
            description = description.trim(),
            hour = trigger.hour,
            minute = trigger.minute,
            daysOfWeek = ALL_DAYS,
            isEnabled = true,
            oneTimeAt = triggerAt,
            timeZoneId = normalizeTimeZoneId(timeZoneId)
        )
        persist(getSchedules() + schedule)
        scheduleAlarm(schedule)
        schedule
    }

    fun getSchedules(): List<Schedule> {
        val json = prefs.getString(KEY_SCHEDULES, null) ?: return emptyList()
        val type = object : TypeToken<List<Schedule>>() {}.type
        return try {
            gson.fromJson<List<Schedule>>(json, type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun getSchedule(id: Long): Schedule? = getSchedules().firstOrNull { it.id == id }

    fun updateSchedule(
        id: Long,
        title: String? = null,
        description: String? = null,
        hour: Int? = null,
        minute: Int? = null,
        daysOfWeek: List<Int>? = null,
        isEnabled: Boolean? = null
    ): Schedule? = synchronized(lock) {
        val schedules = getSchedules().toMutableList()
        val index = schedules.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized null

        val old = schedules[index]
        val updated = old.copy(
            title = title?.trim()?.ifBlank { old.title } ?: old.title,
            description = description?.trim() ?: old.description,
            hour = hour?.coerceIn(0, 23) ?: old.hour,
            minute = minute?.coerceIn(0, 59) ?: old.minute,
            daysOfWeek = daysOfWeek?.let(::normalizeDays) ?: old.daysOfWeek,
            isEnabled = isEnabled ?: old.isEnabled,
            snoozeAt = null
        )
        schedules[index] = updated
        persist(schedules)
        if (updated.isEnabled) scheduleAlarm(updated) else cancelAlarm(updated.id)
        updated
    }

    fun rescheduleAt(id: Long, triggerAtMillis: Long): Schedule? = synchronized(lock) {
        val schedules = getSchedules().toMutableList()
        val index = schedules.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized null

        val triggerAt = max(triggerAtMillis, System.currentTimeMillis() + 1_000L)
        val zone = timeZoneFor(schedules[index])
        val trigger = Instant.ofEpochMilli(triggerAt).atZone(zone)
        val updated = schedules[index].copy(
            hour = trigger.hour,
            minute = trigger.minute,
            isEnabled = true,
            oneTimeAt = triggerAt,
            snoozeAt = null
        )
        schedules[index] = updated
        persist(schedules)
        scheduleAlarm(updated)
        updated
    }

    fun setTimeZone(id: Long, timeZoneId: String?): Schedule? = synchronized(lock) {
        val schedules = getSchedules().toMutableList()
        val index = schedules.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized null

        val updated = schedules[index].copy(
            timeZoneId = normalizeTimeZoneId(timeZoneId),
            snoozeAt = null
        )
        schedules[index] = updated
        persist(schedules)
        if (updated.isEnabled) scheduleAlarm(updated) else cancelAlarm(updated.id)
        updated
    }

    fun setEnabled(id: Long, enabled: Boolean): Schedule? = synchronized(lock) {
        val schedules = getSchedules().toMutableList()
        val index = schedules.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized null

        val updated = schedules[index].copy(isEnabled = enabled, snoozeAt = null)
        schedules[index] = updated
        persist(schedules)
        if (enabled) scheduleAlarm(updated) else cancelAlarm(updated.id)
        updated
    }

    fun toggleSchedule(id: Long): Schedule? {
        val schedule = getSchedule(id) ?: return null
        return setEnabled(id, !schedule.isEnabled)
    }

    fun snoozeSchedule(id: Long, minutes: Int = 10): Schedule? = synchronized(lock) {
        val schedules = getSchedules().toMutableList()
        val index = schedules.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized null

        val snoozeMinutes = minutes.coerceIn(1, 1_440)
        val updated = schedules[index].copy(
            isEnabled = true,
            snoozeAt = System.currentTimeMillis() + snoozeMinutes * 60_000L
        )
        schedules[index] = updated
        persist(schedules)
        scheduleAlarm(updated)
        updated
    }

    fun deleteSchedule(id: Long) {
        synchronized(lock) {
            cancelAlarm(id)
            val schedules = getSchedules().filter { it.id != id }
            persist(schedules)
        }
    }

    fun deleteAllSchedules() {
        synchronized(lock) {
            getSchedules().forEach { cancelAlarm(it.id) }
            persist(emptyList())
        }
    }

    fun getUpcomingSchedules(limit: Int = 20, includeDisabled: Boolean = false): List<Schedule> {
        val now = System.currentTimeMillis()
        return getSchedules()
            .asSequence()
            .filter { includeDisabled || it.isEnabled }
            .mapNotNull { schedule ->
                getNextTriggerMillis(schedule, now)?.let { next -> schedule to next }
            }
            .sortedBy { it.second }
            .take(limit.coerceAtLeast(1))
            .map { it.first }
            .toList()
    }

    fun getActiveSchedules(): List<Schedule> {
        val nowMillis = System.currentTimeMillis()
        return getSchedules().filter { schedule ->
            if (!schedule.isEnabled) return@filter false
            val zone = timeZoneFor(schedule)
            val now = Instant.ofEpochMilli(nowMillis).atZone(zone)
            val oneTime = schedule.oneTimeAt
            if (oneTime != null) {
                val trigger = Instant.ofEpochMilli(oneTime).atZone(zone)
                trigger.toLocalDate() == now.toLocalDate() &&
                    trigger.hour == now.hour &&
                    trigger.minute == now.minute
            } else {
                now.hour == schedule.hour &&
                    now.minute == schedule.minute &&
                    schedule.daysOfWeek.contains(now.dayOfWeek.value)
            }
        }
    }

    fun getNextTriggerMillis(schedule: Schedule, afterMillis: Long = System.currentTimeMillis()): Long? {
        val snoozeAt = schedule.snoozeAt
        if (snoozeAt != null && snoozeAt > afterMillis) return snoozeAt

        val oneTimeAt = schedule.oneTimeAt
        if (oneTimeAt != null) return oneTimeAt.takeIf { it > afterMillis }

        if (schedule.daysOfWeek.isEmpty()) return null

        val zone = timeZoneFor(schedule)
        val after = Instant.ofEpochMilli(afterMillis).atZone(zone)
        val startDate = after.toLocalDate()
        for (dayOffset in 0L..7L) {
            val date = startDate.plusDays(dayOffset)
            if (!schedule.daysOfWeek.contains(date.dayOfWeek.value)) continue
            val candidate = date
                .atTime(schedule.hour.coerceIn(0, 23), schedule.minute.coerceIn(0, 59))
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
            if (candidate > afterMillis) return candidate
        }
        return null
    }

    fun timeZoneFor(schedule: Schedule): ZoneId = timeZoneFor(schedule.timeZoneId)

    fun timeZoneFor(timeZoneId: String?): ZoneId {
        if (timeZoneId.isNullOrBlank() || isLocalZoneAlias(timeZoneId)) return ZoneId.systemDefault()
        return try {
            ZoneId.of(timeZoneId)
        } catch (e: Exception) {
            ZoneId.systemDefault()
        }
    }

    fun normalizeTimeZoneId(timeZoneId: String?): String? {
        if (timeZoneId.isNullOrBlank()) return null
        val clean = timeZoneId.trim()
        if (isLocalZoneAlias(clean)) return null
        return try {
            ZoneId.of(clean).id
        } catch (e: Exception) {
            throw IllegalArgumentException("Unknown time zone '$timeZoneId'. Use an IANA time zone such as Asia/Kolkata or America/New_York.")
        }
    }

    private fun isLocalZoneAlias(value: String): Boolean {
        val clean = value.trim().lowercase()
        return clean == "local" || clean == "device" || clean == "system" ||
            clean == "default" || clean == "device_local" || clean == "local_time"
    }

    fun scheduleAlarm(schedule: Schedule, afterMillis: Long = System.currentTimeMillis()) {
        val triggerAt = getNextTriggerMillis(schedule, afterMillis)
        if (!schedule.isEnabled || triggerAt == null) {
            cancelAlarm(schedule.id)
            return
        }

        val pendingIntent = alarmPendingIntent(schedule)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
        } else {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
        }
    }

    fun cancelAlarm(id: Long) {
        val intent = Intent(appContext, ScheduleReceiver::class.java).apply {
            action = ALARM_ACTION
            putExtra(ScheduleReceiver.EXTRA_SCHEDULE_ID, id)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            appContext,
            requestCode(id),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(pendingIntent)
    }

    fun rescheduleAll() {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val schedules = getSchedules().toMutableList()
            var changed = false
            schedules.forEachIndexed { index, schedule ->
                if (!schedule.isEnabled) {
                    cancelAlarm(schedule.id)
                    return@forEachIndexed
                }
                val oneTime = schedule.oneTimeAt
                val snooze = schedule.snoozeAt
                if (oneTime != null && oneTime <= now && (snooze == null || snooze <= now)) {
                    schedules[index] = schedule.copy(isEnabled = false, snoozeAt = null)
                    cancelAlarm(schedule.id)
                    changed = true
                } else {
                    scheduleAlarm(schedule, now)
                }
            }
            if (changed) persist(schedules)
        }
    }

    fun onScheduleTriggered(id: Long): Schedule? = synchronized(lock) {
        val schedules = getSchedules().toMutableList()
        val index = schedules.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized null

        val current = schedules[index]
        val now = System.currentTimeMillis()
        val consumedOneTime = current.oneTimeAt != null
        val updated = current.copy(
            isEnabled = if (consumedOneTime) false else current.isEnabled,
            lastTriggeredAt = now,
            snoozeAt = null
        )
        schedules[index] = updated
        persist(schedules)
        if (updated.isEnabled) {
            scheduleAlarm(updated, afterMillis = now + 60_000L)
        }
        updated
    }

    private fun persist(schedules: List<Schedule>) {
        prefs.edit().putString(KEY_SCHEDULES, gson.toJson(schedules)).apply()
    }

    private fun alarmPendingIntent(schedule: Schedule): PendingIntent {
        val intent = Intent(appContext, ScheduleReceiver::class.java).apply {
            action = ALARM_ACTION
            putExtra(ScheduleReceiver.EXTRA_SCHEDULE_ID, schedule.id)
            putExtra(ScheduleReceiver.EXTRA_TITLE, schedule.title)
            putExtra(ScheduleReceiver.EXTRA_MESSAGE, schedule.description)
        }
        return PendingIntent.getBroadcast(
            appContext,
            requestCode(schedule.id),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun requestCode(id: Long): Int = (id xor (id ushr 32)).toInt()

    private fun normalizeDays(days: List<Int>): List<Int> {
        val normalized = days.filter { it in 1..7 }.distinct().sorted()
        return normalized.ifEmpty { ALL_DAYS }
    }
}
