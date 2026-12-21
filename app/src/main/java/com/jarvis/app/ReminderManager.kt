package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class Reminder(val id: Long = System.currentTimeMillis(), val title: String, val message: String, val time: Long)

class ReminderManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_reminders_list", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun addReminder(title: String, message: String, time: Long) {
        val reminders = getReminders().toMutableList()
        reminders.add(Reminder(title = title, message = message, time = time))
        prefs.edit().putString("reminders", gson.toJson(reminders)).apply()
    }

    fun getReminders(): List<Reminder> {
        val json = prefs.getString("reminders", null) ?: return emptyList()
        val type = object : TypeToken<List<Reminder>>() {}.type
        return gson.fromJson(json, type) ?: emptyList()
    }

    fun deleteReminder(id: Long) {
        val reminders = getReminders().filter { it.id != id }
        prefs.edit().putString("reminders", gson.toJson(reminders)).apply()
    }
}
