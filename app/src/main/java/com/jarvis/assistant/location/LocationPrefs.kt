package com.jarvis.assistant.location

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class LocationPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var smartLocationEnabled: Boolean
        get() = prefs.getBoolean(KEY_SMART, true) // on-demand is allowed by default; no background
        set(value) = prefs.edit().putBoolean(KEY_SMART, value).apply()

    var backgroundTasksEnabled: Boolean
        get() = prefs.getBoolean(KEY_BG_TASKS, false)
        set(value) = prefs.edit().putBoolean(KEY_BG_TASKS, value).apply()

    var batteryFriendly: Boolean
        get() = prefs.getBoolean(KEY_BATTERY_FRIENDLY, true)
        set(value) = prefs.edit().putBoolean(KEY_BATTERY_FRIENDLY, value).apply()

    var lastCheckAtMs: Long
        get() = prefs.getLong(KEY_LAST_CHECK_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_CHECK_AT, value).apply()

    var lastCheckStatus: String
        get() = prefs.getString(KEY_LAST_CHECK_STATUS, "Never") ?: "Never"
        set(value) = prefs.edit().putString(KEY_LAST_CHECK_STATUS, value).apply()

    fun getTasks(): List<LocationTask> {
        val raw = prefs.getString(KEY_TASKS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                LocationTask(
                    id = o.optString("id").ifBlank { return@mapNotNull null },
                    type = o.optString("type", "PLACE_REMINDER"),
                    label = o.optString("label", "Location task"),
                    destinationLabel = o.optString("destinationLabel").takeIf { it.isNotBlank() },
                    destinationLat = if (o.has("destinationLat")) o.optDouble("destinationLat") else null,
                    destinationLon = if (o.has("destinationLon")) o.optDouble("destinationLon") else null,
                    radiusMeters = if (o.has("radiusMeters")) o.optInt("radiusMeters") else null,
                    enabled = o.optBoolean("enabled", true),
                    createdAtMs = o.optLong("createdAtMs", 0L),
                    lastStatus = o.optString("lastStatus", "Pending"),
                    lastNotifiedAtMs = o.optLong("lastNotifiedAtMs", 0L)
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveTasks(tasks: List<LocationTask>) {
        val arr = JSONArray()
        tasks.forEach { t ->
            arr.put(JSONObject().apply {
                put("id", t.id)
                put("type", t.type)
                put("label", t.label)
                put("destinationLabel", t.destinationLabel)
                put("destinationLat", t.destinationLat)
                put("destinationLon", t.destinationLon)
                put("radiusMeters", t.radiusMeters)
                put("enabled", t.enabled)
                put("createdAtMs", t.createdAtMs)
                put("lastStatus", t.lastStatus)
                put("lastNotifiedAtMs", t.lastNotifiedAtMs)
            })
        }
        prefs.edit().putString(KEY_TASKS, arr.toString()).apply()
    }

    fun addTask(task: LocationTask) {
        val next = getTasks().toMutableList()
        next.removeAll { it.id == task.id }
        next.add(0, task)
        saveTasks(next.take(MAX_TASKS))
    }

    fun removeTask(taskId: String) {
        saveTasks(getTasks().filterNot { it.id == taskId })
    }

    fun updateTaskStatus(taskId: String, status: String) {
        saveTasks(getTasks().map { if (it.id == taskId) it.copy(lastStatus = status) else it })
    }

    fun clearHistory() {
        prefs.edit()
            .putLong(KEY_LAST_CHECK_AT, 0L)
            .putString(KEY_LAST_CHECK_STATUS, "Cleared")
            .putString(KEY_TASKS, "[]")
            .putBoolean(KEY_HAS_HISTORY, false)
            .apply()
    }

    fun markHistoryPresent() {
        prefs.edit().putBoolean(KEY_HAS_HISTORY, true).apply()
    }

    fun hasHistory(): Boolean = prefs.getBoolean(KEY_HAS_HISTORY, false) || lastCheckAtMs > 0L || getTasks().isNotEmpty()

    companion object {
        private const val PREFS = "jarvis_smart_location"
        private const val KEY_SMART = "smart_enabled"
        private const val KEY_BG_TASKS = "bg_tasks_enabled"
        private const val KEY_BATTERY_FRIENDLY = "battery_friendly"
        private const val KEY_LAST_CHECK_AT = "last_check_at"
        private const val KEY_LAST_CHECK_STATUS = "last_check_status"
        private const val KEY_TASKS = "tasks_json"
        private const val KEY_HAS_HISTORY = "has_history"
        private const val MAX_TASKS = 50
    }
}
