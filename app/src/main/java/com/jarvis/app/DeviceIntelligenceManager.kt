package com.jarvis.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

data class DeviceSnapshot(
    val manufacturer: String,
    val model: String,
    val device: String,
    val androidRelease: String,
    val sdkInt: Int,
    val batteryPercent: Int?,
    val batteryCharging: Boolean,
    val batteryTemperatureC: Float?,
    val batteryHealth: String,
    val batteryPlugged: String,
    val storageTotalBytes: Long,
    val storageFreeBytes: Long,
    val memoryTotalBytes: Long,
    val memoryAvailableBytes: Long,
    val memoryLow: Boolean,
    val networkType: String,
    val networkValidated: Boolean,
    val networkMetered: Boolean,
    val volumeCurrent: Int,
    val volumeMax: Int,
    val ringerMode: String,
    val musicActive: Boolean,
    val screenWidthPx: Int,
    val screenHeightPx: Int,
    val densityDpi: Int,
    val powerSaveMode: Boolean,
    val thermalStatus: String?,
    val uptimeMillis: Long,
    val timeZoneId: String,
    val locale: String
)

class DeviceIntelligenceManager(context: Context) {
    private val appContext = context.applicationContext

    fun snapshot(): DeviceSnapshot {
        val battery = batteryStatus()
        val storage = storageStatus()
        val memory = memoryStatus()
        val network = networkStatus()
        val audio = audioStatus()
        val metrics = appContext.resources.displayMetrics
        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager

        return DeviceSnapshot(
            manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase() },
            model = Build.MODEL,
            device = Build.DEVICE,
            androidRelease = Build.VERSION.RELEASE,
            sdkInt = Build.VERSION.SDK_INT,
            batteryPercent = battery.percent,
            batteryCharging = battery.charging,
            batteryTemperatureC = battery.temperatureC,
            batteryHealth = battery.health,
            batteryPlugged = battery.plugged,
            storageTotalBytes = storage.first,
            storageFreeBytes = storage.second,
            memoryTotalBytes = memory.first,
            memoryAvailableBytes = memory.second,
            memoryLow = memory.third,
            networkType = network.type,
            networkValidated = network.validated,
            networkMetered = network.metered,
            volumeCurrent = audio.current,
            volumeMax = audio.max,
            ringerMode = audio.ringerMode,
            musicActive = audio.musicActive,
            screenWidthPx = metrics.widthPixels,
            screenHeightPx = metrics.heightPixels,
            densityDpi = metrics.densityDpi,
            powerSaveMode = powerManager.isPowerSaveMode,
            thermalStatus = thermalStatus(powerManager),
            uptimeMillis = SystemClock.elapsedRealtime(),
            timeZoneId = ZoneId.systemDefault().id,
            locale = Locale.getDefault().toLanguageTag()
        )
    }

    fun summary(): String {
        val snapshot = snapshot()
        val battery = snapshot.batteryPercent?.let { percent ->
            "battery $percent%" + if (snapshot.batteryCharging) " charging" else ""
        } ?: "battery unknown"
        val storage = "${formatBytes(snapshot.storageFreeBytes)} free of ${formatBytes(snapshot.storageTotalBytes)}"
        val memory = "${formatBytes(snapshot.memoryAvailableBytes)} free of ${formatBytes(snapshot.memoryTotalBytes)}"
        val network = snapshot.networkType + if (snapshot.networkValidated) " connected" else ""
        val powerSaver = if (snapshot.powerSaveMode) "on" else "off"
        return "${snapshot.manufacturer} ${snapshot.model}, Android ${snapshot.androidRelease} " +
            "(SDK ${snapshot.sdkInt}); $battery; storage $storage; RAM $memory; " +
            "network $network; volume ${snapshot.volumeCurrent}/${snapshot.volumeMax}; " +
            "ringer ${snapshot.ringerMode}; power saver $powerSaver; " +
            "uptime ${formatDuration(snapshot.uptimeMillis)}; time zone ${snapshot.timeZoneId}."
    }

    private data class BatteryStatus(
        val percent: Int?,
        val charging: Boolean,
        val temperatureC: Float?,
        val health: String,
        val plugged: String
    )

    private data class AudioStatus(
        val current: Int,
        val max: Int,
        val ringerMode: String,
        val musicActive: Boolean
    )

    private data class NetworkStatus(
        val type: String,
        val validated: Boolean,
        val metered: Boolean
    )

    private fun batteryStatus(): BatteryStatus {
        val batteryManager = appContext.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val percent = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            .takeIf { it in 0..100 }
        val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val temperatureTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?: Int.MIN_VALUE
        val health = intent?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1) ?: -1
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0

        return BatteryStatus(
            percent = percent,
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL ||
                batteryManager.isCharging,
            temperatureC = temperatureTenths.takeIf { it != Int.MIN_VALUE }?.div(10f),
            health = when (health) {
                BatteryManager.BATTERY_HEALTH_GOOD -> "good"
                BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheating"
                BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
                BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "over voltage"
                BatteryManager.BATTERY_HEALTH_COLD -> "cold"
                BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "failing"
                else -> "unknown"
            },
            plugged = when (plugged) {
                BatteryManager.BATTERY_PLUGGED_AC -> "AC"
                BatteryManager.BATTERY_PLUGGED_USB -> "USB"
                BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
                else -> "not plugged in"
            }
        )
    }

    private fun storageStatus(): Pair<Long, Long> {
        val stats = StatFs(appContext.filesDir.absolutePath)
        return stats.totalBytes to stats.availableBytes
    }

    private fun memoryStatus(): Triple<Long, Long, Boolean> {
        val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(info)
        return Triple(info.totalMem, info.availMem, info.lowMemory)
    }

    private fun networkStatus(): NetworkStatus {
        val connectivityManager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
            ?: return NetworkStatus("offline", false, false)
        val type = when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "Bluetooth"
            else -> "unknown"
        }
        return NetworkStatus(
            type = type,
            validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            metered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        )
    }

    private fun audioStatus(): AudioStatus {
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return AudioStatus(
            current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC),
            max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
            ringerMode = when (audioManager.ringerMode) {
                AudioManager.RINGER_MODE_SILENT -> "silent"
                AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                else -> "normal"
            },
            musicActive = audioManager.isMusicActive
        )
    }

    private fun thermalStatus(powerManager: PowerManager): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return when (powerManager.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "nominal"
            PowerManager.THERMAL_STATUS_LIGHT -> "light"
            PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown imminent"
            else -> "unknown"
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var index = 0
        while (value >= 1024.0 && index < units.lastIndex) {
            value /= 1024.0
            index++
        }
        val rounded = if (value >= 10.0) value.roundToInt().toString() else String.format(Locale.US, "%.1f", value)
        return "$rounded ${units[index]}"
    }

    fun formatDuration(millis: Long): String {
        val totalMinutes = millis / 60_000L
        val days = totalMinutes / (24 * 60)
        val hours = (totalMinutes % (24 * 60)) / 60
        val minutes = totalMinutes % 60
        return buildString {
            if (days > 0) append("${days}d ")
            if (hours > 0 || days > 0) append("${hours}h ")
            append("${minutes}m")
        }.trim()
    }
}
