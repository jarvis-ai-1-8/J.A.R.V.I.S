package com.jarvis.app
import android.content.Context
import android.os.Build
class SystemInfoManager {
    fun getFullInfo(): String = """
        System Information:
        - Device: ${Build.DEVICE}
        - Model: ${Build.MODEL}
        - Brand: ${Build.BRAND}
        - Manufacturer: ${Build.MANUFACTURER}
        - Product: ${Build.PRODUCT}
        - Hardware: ${Build.HARDWARE}
        - Board: ${Build.BOARD}
        - Android Version: ${Build.VERSION.RELEASE}
        - SDK: ${Build.VERSION.SDK_INT}
        - Build ID: ${Build.ID}
        - Fingerprint: ${Build.FINGERPRINT}
    """.trimIndent()
}
