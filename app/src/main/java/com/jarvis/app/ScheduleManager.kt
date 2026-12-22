package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.Calendar

data class Schedule(
    val id: Long = System.currentTimeMillis(),
    val title: String,
    val description: String,
    val hour: Int,
    val minute: Int,
    val daysOfWeek: List<Int> = listOf(1,2,3,4,5,6,7),
    val isEnabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)

class ScheduleManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_schedules", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun addSchedule(title: String, description: String, hour: Int, minute: Int) {
        val schedules = getSchedules().toMutableList()
        schedules.add(Schedule(title = title, description = description, hour = hour, minute = minute))
        prefs.edit().putString("schedules", gson.toJson(schedules)).apply()
    }

    fun getSchedules(): List<Schedule> {
        val json = prefs.getString("schedules", null) ?: return emptyList()
        val type = object : TypeToken<List<Schedule>>() {}.type
        return gson.fromJson(json, type) ?: emptyList()
    }

    fun toggleSchedule(id: Long) {
        val schedules = getSchedules().toMutableList()
        val index = schedules.indexOfFirst { it.id == id }
        if (index >= 0) {
            schedules[index] = schedules[index].copy(isEnabled = !schedules[index].isEnabled)
            prefs.edit().putString("schedules", gson.toJson(schedules)).apply()
        }
    }

    fun deleteSchedule(id: Long) {
        val schedules = getSchedules().filter { it.id != id }
        prefs.edit().putString("schedules", gson.toJson(schedules)).apply()
    }

    fun getActiveSchedules(): List<Schedule> {
        val calendar = Calendar.getInstance()
        val currentHour = calendar.get(Calendar.HOUR_OF_DAY)
        val currentMinute = calendar.get(Calendar.MINUTE)
        return getSchedules().filter { it.isEnabled && it.hour == currentHour && it.minute == currentMinute }
    }
}
