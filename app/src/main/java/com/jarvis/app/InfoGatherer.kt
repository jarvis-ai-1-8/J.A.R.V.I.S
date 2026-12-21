package com.jarvis.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class InfoGatherer(context: Context) {
    private val appContext = context.applicationContext

    fun getDeviceInfo(): String {
        return """
            Device Info:
            - Manufacturer: ${android.os.Build.MANUFACTURER}
            - Model: ${android.os.Build.MODEL}
            - Android: ${android.os.Build.VERSION.RELEASE}
            - SDK: ${android.os.Build.VERSION.SDK_INT}
            - Brand: ${android.os.Build.BRAND}
        """.trimIndent()
    }

    fun getNetworkInfo(): String {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork
        val caps = cm.getNetworkCapabilities(network)
        return if (caps != null) {
            """
                Network Info:
                - WiFi: ${caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)}
                - Cellular: ${caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)}
                - Internet: ${caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)}
            """.trimIndent()
        } else "Network Info: Not connected"
    }

    fun getTimeInfo(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        return "Time: ${sdf.format(Date())}"
    }

    fun gatherAllInfo(): String {
        return """
            ${getTimeInfo()}
            
            ${getDeviceInfo()}
            
            ${getNetworkInfo()}
        """.trimIndent()
    }
}
