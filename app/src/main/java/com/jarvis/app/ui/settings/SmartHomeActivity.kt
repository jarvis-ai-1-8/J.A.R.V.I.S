package com.jarvis.app.ui.settings

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.jarvis.app.JarvisApp
import com.jarvis.app.SmartHomeDevice
import com.jarvis.app.SmartHomeScene
import com.jarvis.app.databinding.ActivitySmartHomeBinding
import com.jarvis.app.util.ThemeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SmartHomeActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySmartHomeBinding
    private val preferences by lazy { JarvisApp.instance.preferences }
    private val manager by lazy { JarvisApp.instance.smartHomeManager }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivitySmartHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ThemeManager.applyDynamicBackground(binding.root)

        binding.etSmartThingsToken.setText(preferences.smartThingsToken)
        updateConnectionStatus()
        setupListeners()

        if (manager.isConfigured()) loadSmartHome()
    }

    private fun setupListeners() {
        binding.btnBack.setOnClickListener { finish() }

        binding.tvTokenHelp.setOnClickListener {
            openUrl("https://account.smartthings.com/tokens")
        }

        binding.btnPasteToken.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val item = clipboard.primaryClip?.getItemAt(0)
            val pasted = item?.text?.toString()?.trim().orEmpty()
            if (pasted.isBlank()) {
                Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            } else {
                binding.etSmartThingsToken.setText(pasted)
                Toast.makeText(this, "Token pasted from clipboard", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnClearToken.setOnClickListener {
            try {
                preferences.smartThingsToken = ""
            } catch (e: Exception) {
                Toast.makeText(this, e.message ?: "Could not clear the token.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            binding.etSmartThingsToken.setText("")
            binding.tvDeviceList.text = "Disconnected. Add a token to load SmartThings devices."
            updateConnectionStatus()
        }

        binding.btnSaveToken.setOnClickListener {
            saveToken()
        }

        binding.btnTestConnection.setOnClickListener {
            val typedToken = binding.etSmartThingsToken.text?.toString()?.trim().orEmpty()
            if (typedToken.isNotBlank() && typedToken != preferences.smartThingsToken) {
                saveToken()
            } else {
                loadSmartHome()
            }
        }

        binding.btnRefreshDevices.setOnClickListener {
            loadSmartHome()
        }
    }

    private fun saveToken() {
        val token = binding.etSmartThingsToken.text?.toString()?.trim().orEmpty()
        if (token.isBlank()) {
            Toast.makeText(this, "Enter a SmartThings personal access token first.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            preferences.smartThingsToken = token
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: "Secure token storage is unavailable.", Toast.LENGTH_LONG).show()
            return
        }
        loadSmartHome()
    }

    private fun loadSmartHome() {
        if (!manager.isConfigured()) {
            binding.tvConnectionStatus.text = "NOT CONNECTED"
            binding.viewStatusDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EAB308"))
            binding.tvDeviceList.text = "Save a SmartThings token to load devices and scenes."
            return
        }

        binding.btnTestConnection.isEnabled = false
        binding.btnRefreshDevices.isEnabled = false
        binding.btnSaveToken.isEnabled = false
        binding.tvConnectionStatus.text = "CONNECTING • LOADING"
        binding.viewStatusDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#3B82F6"))
        binding.tvDeviceList.text = "Loading SmartThings devices and scenes..."

        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val devices = manager.listDevices().getOrThrow()
                    val scenes = manager.listScenes().getOrDefault(emptyList())
                    devices to scenes
                }
            }

            binding.btnTestConnection.isEnabled = true
            binding.btnRefreshDevices.isEnabled = true
            binding.btnSaveToken.isEnabled = true

            outcome.onSuccess { (devices, scenes) ->
                binding.tvConnectionStatus.text = "CONNECTED • ${devices.size} DEVICES • ${scenes.size} SCENES"
                binding.viewStatusDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#22C55E"))
                binding.tvDeviceList.text = formatDashboard(devices, scenes)
            }.onFailure { error ->
                binding.tvConnectionStatus.text = "CONNECTION FAILED"
                binding.viewStatusDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EF4444"))
                binding.tvDeviceList.text = error.message ?: "Could not connect to SmartThings."
            }
        }
    }

    private fun updateConnectionStatus() {
        if (manager.isConfigured()) {
            binding.tvConnectionStatus.text = "TOKEN SAVED • NOT TESTED"
            binding.viewStatusDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#3B82F6"))
        } else {
            binding.tvConnectionStatus.text = "NOT CONNECTED"
            binding.viewStatusDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EAB308"))
        }
    }

    private fun formatDashboard(devices: List<SmartHomeDevice>, scenes: List<SmartHomeScene>): String {
        return buildString {
            if (devices.isEmpty()) {
                append("No SmartThings devices found.\n")
            } else {
                append("Devices (${devices.size}):\n")
                devices.forEach { device ->
                    append("- ")
                    append(device.displayName)
                    if (device.room.isNotBlank()) append(" • ${device.room}")
                    if (device.deviceType.isNotBlank()) append(" • ${device.deviceType}")
                    append("\n")
                }
            }
            if (scenes.isNotEmpty()) {
                append("\nScenes (${scenes.size}):\n")
                scenes.forEach { scene ->
                    append("- ")
                    append(scene.name)
                    append("\n")
                }
            }
        }.trim()
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
        }
    }
}
