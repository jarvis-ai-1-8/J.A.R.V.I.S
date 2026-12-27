package com.jarvis.assistant.location

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.jarvis.assistant.R
import com.jarvis.assistant.util.PermissionHelper
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

class SmartLocationActivity : AppCompatActivity() {

    private lateinit var prefs: LocationPrefs
    private lateinit var manager: SmartLocationManager

    private val fgPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshUi()
    }

    private val bgPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && PermissionHelper.hasBackgroundLocationPermission(this)) {
            prefs.backgroundTasksEnabled = true
            SmartLocationScheduler.scheduleIfNeeded(this)
            Toast.makeText(this, "Background location permission granted.", Toast.LENGTH_SHORT).show()
        } else {
            prefs.backgroundTasksEnabled = false
        }
        refreshUi()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_smart_location)
        prefs = LocationPrefs(this)
        manager = SmartLocationManager(this)

        val swSmart = findViewById<Switch>(R.id.swSmartLocation)
        val swBg = findViewById<Switch>(R.id.swBackgroundTasks)
        val swBattery = findViewById<Switch>(R.id.swBatteryFriendly)
        val btnFg = findViewById<Button>(R.id.btnGrantForeground)
        val btnBg = findViewById<Button>(R.id.btnGrantBackground)
        val btnCheck = findViewById<Button>(R.id.btnCheckNow)
        val btnStraight = findViewById<Button>(R.id.btnDistanceStraight)
        val btnRoad = findViewById<Button>(R.id.btnDistanceRoad)
        val btnClear = findViewById<Button>(R.id.btnClearHistory)
        val btnNearby = findViewById<Button>(R.id.btnNearby)
        val etPlace = findViewById<EditText>(R.id.etPlace)

        swSmart.isChecked = prefs.smartLocationEnabled
        swBg.isChecked = prefs.backgroundTasksEnabled
        swBattery.isChecked = prefs.batteryFriendly

        swSmart.setOnCheckedChangeListener { _, checked ->
            prefs.smartLocationEnabled = checked
            if (!checked) {
                prefs.backgroundTasksEnabled = false
                swBg.isChecked = false
            }
            refreshUi()
        }

        swBg.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                // Background tasks require explicit user action and permission.
                if (!prefs.smartLocationEnabled) {
                    swBg.isChecked = false
                    prefs.backgroundTasksEnabled = false
                    Toast.makeText(this, "Enable Smart Location first.", Toast.LENGTH_SHORT).show()
                    return@setOnCheckedChangeListener
                }
                if (!PermissionHelper.hasLocationPermission(this)) {
                    swBg.isChecked = false
                    prefs.backgroundTasksEnabled = false
                    Toast.makeText(this, "Grant foreground location first.", Toast.LENGTH_SHORT).show()
                    return@setOnCheckedChangeListener
                }
                if (!PermissionHelper.hasBackgroundLocationPermission(this)) {
                    swBg.isChecked = false
                    prefs.backgroundTasksEnabled = false
                    requestBackgroundLocation()
                    return@setOnCheckedChangeListener
                }
                prefs.backgroundTasksEnabled = true
                SmartLocationScheduler.scheduleIfNeeded(this)
                // No always-on tracking started here. Tasks are evaluated only by user actions/supported schedulers.
                Toast.makeText(this, "Background location tasks enabled. No continuous GPS polling.", Toast.LENGTH_SHORT).show()
            } else {
                prefs.backgroundTasksEnabled = false
                // Stop background location work when disabled.
                SmartLocationScheduler.cancelAll(this)
            }
            refreshUi()
        }

        swBattery.setOnCheckedChangeListener { _, checked ->
            prefs.batteryFriendly = checked
            refreshUi()
        }

        btnFg.setOnClickListener {
            fgPermissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }

        btnBg.setOnClickListener {
            if (!PermissionHelper.hasLocationPermission(this)) {
                Toast.makeText(this, "Grant foreground location first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            requestBackgroundLocation()
        }

        btnCheck.setOnClickListener {
            lifecycleScope.launch {
                setResult("Checking current location...")
                val r = manager.getCurrentLocation()
                if (r.isSuccess) {
                    val p = r.getOrNull()!!
                    val label = manager.reverseGeocodeLabel(p)
                    // Do not display raw coordinates by default in logs; UI shows a user-requested result.
                    setResult("Current location: $label\n(Lat/Lon available locally for distance calculation)")
                } else {
                    setResult("Location check failed: ${r.exceptionOrNull()?.message ?: "unknown error"}")
                }
                refreshUi()
            }
        }

        btnStraight.setOnClickListener {
            val place = etPlace.text?.toString().orEmpty().trim()
            if (place.isBlank()) { Toast.makeText(this, "Enter a place.", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            lifecycleScope.launch {
                setResult("Calculating straight-line distance...")
                val r = manager.distanceToPlace(place, includeRoadDistance = false)
                setResult(r.fold({ "Distance to ${it.toLabel}\n${it.formatSummary()}" }, { "Distance failed: ${it.message ?: "unknown error"}" }))
                refreshUi()
            }
        }

        btnRoad.setOnClickListener {
            val place = etPlace.text?.toString().orEmpty().trim()
            if (place.isBlank()) { Toast.makeText(this, "Enter a place.", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            lifecycleScope.launch {
                setResult("Calculating road distance (uses external routing service for this request)...")
                val r = manager.distanceToPlace(place, includeRoadDistance = true)
                setResult(r.fold({ "Distance to ${it.toLabel}\n${it.formatSummary()}" }, { "Distance failed: ${it.message ?: "unknown error"}" }))
                refreshUi()
            }
        }

        btnNearby.setOnClickListener {
            val q = etPlace.text?.toString().orEmpty().trim().ifBlank { "petrol bunk" }
            lifecycleScope.launch {
                setResult("Searching nearby places (uses OpenStreetMap search service for this request)...")
                val text = SmartLocationCommandHandler.searchNearbyPublic(this@SmartLocationActivity, q)
                setResult(text)
                refreshUi()
            }
        }

        val btnAddReminder = findViewById<Button>(R.id.btnAddReminder)
        val etRadius = findViewById<EditText>(R.id.etRadiusMeters)
        val etReminderIndex = findViewById<EditText>(R.id.etReminderIndex)
        val btnDeleteReminder = findViewById<Button>(R.id.btnDeleteReminder)
        val btnEditReminderRadius = findViewById<Button>(R.id.btnEditReminderRadius)
        val btnToggleReminder = findViewById<Button>(R.id.btnToggleReminder)

        fun selectedReminder(): LocationTask? {
            val idx = etReminderIndex.text?.toString()?.trim()?.toIntOrNull() ?: return null
            val tasks = prefs.getTasks()
            if (idx < 1 || idx > tasks.size) return null
            return tasks[idx - 1]
        }

        btnDeleteReminder.setOnClickListener {
            val task = selectedReminder() ?: run { Toast.makeText(this, "Enter valid reminder number.", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            prefs.removeTask(task.id)
            SmartLocationScheduler.cancelAll(this)
            SmartLocationScheduler.scheduleIfNeeded(this)
            setResult("Deleted reminder: ${task.label}")
            refreshUi()
        }

        btnEditReminderRadius.setOnClickListener {
            val task = selectedReminder() ?: run { Toast.makeText(this, "Enter valid reminder number.", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            val radius = etRadius.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(50, 5000)
                ?: run { Toast.makeText(this, "Enter radius (50-5000).", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            val updated = prefs.getTasks().map { if (it.id == task.id) it.copy(radiusMeters = radius, lastStatus = "Updated") else it }
            prefs.saveTasks(updated)
            SmartLocationScheduler.cancelAll(this)
            SmartLocationScheduler.scheduleIfNeeded(this)
            setResult("Updated reminder radius: ${task.label} -> ${radius}m")
            refreshUi()
        }

        btnToggleReminder.setOnClickListener {
            val task = selectedReminder() ?: run { Toast.makeText(this, "Enter valid reminder number.", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            val updated = prefs.getTasks().map { if (it.id == task.id) it.copy(enabled = !it.enabled, lastStatus = if (!it.enabled) "Enabled" else "Disabled") else it }
            prefs.saveTasks(updated)
            SmartLocationScheduler.cancelAll(this)
            SmartLocationScheduler.scheduleIfNeeded(this)
            setResult("Toggled reminder: ${task.label}")
            refreshUi()
        }

        btnAddReminder.setOnClickListener {
            val place = etPlace.text?.toString().orEmpty().trim()
            if (place.isBlank()) { Toast.makeText(this, "Enter a place.", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            if (!prefs.smartLocationEnabled) { Toast.makeText(this, "Enable Smart Location first.", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            if (!PermissionHelper.hasLocationPermission(this)) { Toast.makeText(this, "Grant foreground location first.", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            if (!PermissionHelper.hasBackgroundLocationPermission(this) || !prefs.backgroundTasksEnabled) {
                Toast.makeText(this, "Enable background tasks and background location permission first.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val radius = etRadius.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(50, 5000) ?: 200
            lifecycleScope.launch {
                setResult("Resolving place for reminder...")
                val resolved = manager.resolvePlace(place)
                if (resolved.isFailure) {
                    setResult("Could not add reminder: ${resolved.exceptionOrNull()?.message ?: "place not found"}")
                    return@launch
                }
                val p = resolved.getOrNull()!!
                val task = LocationTask(
                    id = "reminder_" + System.currentTimeMillis(),
                    type = "PLACE_REMINDER",
                    label = "Near ${p.label}",
                    destinationLabel = p.label,
                    destinationLat = p.point.latitude,
                    destinationLon = p.point.longitude,
                    radiusMeters = radius,
                    enabled = true,
                    createdAtMs = System.currentTimeMillis(),
                    lastStatus = "Scheduled (Android controls timing)"
                )
                prefs.addTask(task)
                prefs.markHistoryPresent()
                SmartLocationScheduler.scheduleIfNeeded(this@SmartLocationActivity)
                setResult("Reminder added for ${p.label} (${radius}m). Background checks are battery-friendly and not exact.")
                refreshUi()
            }
        }

        btnClear.setOnClickListener {
            prefs.clearHistory()
            SmartLocationScheduler.cancelAll(this)
            setResult("Location history cleared.")
            refreshUi()
        }

        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        // If permission was revoked, stop background work.
        if (prefs.backgroundTasksEnabled && !PermissionHelper.hasBackgroundLocationPermission(this)) {
            prefs.backgroundTasksEnabled = false
            SmartLocationScheduler.cancelAll(this)
        }
        refreshUi()
    }

    private fun requestBackgroundLocation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Android 11+ requires settings flow for background location.
            Toast.makeText(this, "Select 'Allow all the time' only if you want background location tasks.", Toast.LENGTH_LONG).show()
            try {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } catch (_: Exception) {
                PermissionHelper.openAppSettings(this)
            }
        } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
            bgPermissionLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else {
            // Pre-Q background is covered by foreground location grant.
            prefs.backgroundTasksEnabled = PermissionHelper.hasLocationPermission(this)
            refreshUi()
        }
    }

    private fun refreshUi() {
        val tvPerm = findViewById<TextView>(R.id.tvPermissionStatus)
        val tvLast = findViewById<TextView>(R.id.tvLastCheck)
        val tvTasks = findViewById<TextView>(R.id.tvActiveTasks)
        val swBg = findViewById<Switch>(R.id.swBackgroundTasks)

        val fg = PermissionHelper.hasLocationPermission(this)
        val bg = PermissionHelper.hasBackgroundLocationPermission(this)
        val perm = when {
            fg && bg -> "Foreground + background granted"
            fg -> "Foreground granted; background not granted"
            else -> "Not granted"
        }
        tvPerm.text = "Permission status: $perm"

        val last = if (prefs.lastCheckAtMs <= 0L) "Never" else {
            val whenText = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(prefs.lastCheckAtMs))
            "$whenText — ${prefs.lastCheckStatus}"
        }
        tvLast.text = "Last check: $last"

        val tasks = prefs.getTasks()
        tvTasks.text = if (tasks.isEmpty()) "Active tasks: none" else {
            "Active tasks (${tasks.size}):\n" + tasks.take(10).mapIndexed { i, t ->
                "${i + 1}. ${t.label} [${t.type}] ${if (t.enabled) "ON" else "OFF"} radius=${t.radiusMeters ?: 200}m - ${t.lastStatus}"
            }.joinToString("\n")
        }

        if (!fg && prefs.backgroundTasksEnabled) {
            prefs.backgroundTasksEnabled = false
        }
        swBg.isChecked = prefs.backgroundTasksEnabled
    }

    private fun setResult(text: String) {
        findViewById<TextView>(R.id.tvResult).text = text
    }
}
