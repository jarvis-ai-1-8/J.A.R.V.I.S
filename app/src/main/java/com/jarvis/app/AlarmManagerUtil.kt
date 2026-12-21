package com.jarvis.app
import android.content.Context
import android.content.SharedPreferences
class AlarmManagerUtil(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_alarms", Context.MODE_PRIVATE)
    fun addAlarm(label: String, time: Long) {
        prefs.edit().putLong("alarm_$label", time).apply()
    }
    fun getAlarms(): Map<String, Long> {
        val map = mutableMapOf<String, Long>()
        prefs.all.forEach { (k,v) -> if (k.startsWith("alarm_") && v is Long) map[k.removePrefix("alarm_")] = v }
        return map
    }
}
