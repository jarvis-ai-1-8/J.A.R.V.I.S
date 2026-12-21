package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences

class TimeManager(context: Context) {
    fun getGreeting(): String {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return when (hour) {
            in 0..5 -> "Good night"
            in 6..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            in 17..20 -> "Good evening"
            else -> "Good night"
        }
    }

    fun getTimeBasedResponse(): String {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return when (hour) {
            in 0..5 -> "Looks like you're up late. Take care of yourself."
            in 22..23 -> "It's getting late. You should rest soon."
            else -> "Hope you're doing well!"
        }
    }
}
