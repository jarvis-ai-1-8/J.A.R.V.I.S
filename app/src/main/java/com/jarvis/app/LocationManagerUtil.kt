package com.jarvis.app
import android.content.Context
class LocationManagerUtil(context: Context) {
    private val appContext = context.applicationContext
    fun getLocationInfo(): String = "Location: Use GPS/Network (requires permission)"
}
