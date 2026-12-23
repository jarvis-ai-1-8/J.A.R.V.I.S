package com.jarvis.assistant.plugin.ui

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jarvis.assistant.databinding.ActivityPluginCenterBinding
import com.jarvis.assistant.plugin.catalog.PluginCatalog
import com.jarvis.assistant.plugin.model.PluginConnectionState
import com.jarvis.assistant.plugin.model.PluginEntry
import com.jarvis.assistant.plugin.model.PluginInstallState
import com.jarvis.assistant.plugin.runtime.PluginActionResult
import com.jarvis.assistant.plugin.runtime.PluginManager
import com.jarvis.assistant.plugin.runtime.SharedPrefsPluginStateStore

class PluginCenterActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPluginCenterBinding
    private lateinit var pluginManager: PluginManager
    private lateinit var adapter: PluginAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        com.jarvis.assistant.util.ThemeManager.applyTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivityPluginCenterBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.jarvis.assistant.util.ThemeManager.applyDynamicBackground(binding.root)

        pluginManager = PluginManager(SharedPrefsPluginStateStore(applicationContext))

        binding.btnBack.setOnClickListener { finish() }
        binding.btnExecutionHistory.setOnClickListener { showExecutionHistory() }
        binding.btnAutomationHub.setOnClickListener {
            startActivity(android.content.Intent(this, com.jarvis.assistant.plugin.automationhub.AutomationHubActivity::class.java))
        }

        adapter = PluginAdapter(
            onPrimaryAction = { entry -> handlePrimaryAction(entry) },
            onSecondaryAction = { entry -> handleSecondaryAction(entry) },
            onDetails = { entry -> showDetails(entry) }
        )
        binding.rvPlugins.layoutManager = LinearLayoutManager(this)
        binding.rvPlugins.adapter = adapter

        refresh()
    }

    private fun refresh() {
        adapter.submitList(pluginManager.getEntries())
    }

    private fun handlePrimaryAction(entry: PluginEntry) {
        val result = when {
            entry.state.installState == PluginInstallState.AVAILABLE -> pluginManager.install(entry.definition.id)
            entry.state.isEnabled() -> pluginManager.disable(entry.definition.id)
            entry.state.isInstalled() -> pluginManager.enable(entry.definition.id)
            else -> PluginActionResult.Error("Unsupported plugin state.")
        }
        handleResult(result)
    }

    private fun handleSecondaryAction(entry: PluginEntry) {
        if (!entry.state.isInstalled()) return
        MaterialAlertDialogBuilder(this)
            .setTitle("Uninstall ${entry.definition.name}?")
            .setMessage("This removes local plugin configuration and disables it. For connected plugins, local access tokens are deleted from this device.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Uninstall") { _, _ ->
                cleanupPluginBeforeUninstall(entry.definition.id)
                handleResult(pluginManager.uninstall(entry.definition.id))
            }
            .show()
    }

    private fun cleanupPluginBeforeUninstall(pluginId: String) {
        when (pluginId) {
            "github" -> {
                try {
                    val auth = com.jarvis.assistant.plugin.github.GitHubAuthManager(applicationContext, pluginManager)
                    auth.disconnect()
                } catch (_: Exception) {
                    // Best effort cleanup; uninstall still proceeds.
                }
            }
            "gmail" -> {
                try {
                    val auth = com.jarvis.assistant.plugin.gmail.GmailAuthManager(applicationContext, pluginManager)
                    auth.disconnect()
                } catch (_: Exception) {
                    // Best effort cleanup; uninstall still proceeds.
                }
            }
        }
    }

    private fun showDetails(entry: PluginEntry) {
        val def = entry.definition
        val state = pluginManager.getState(def.id)
        val capabilities = if (def.capabilities.isEmpty()) {
            "• None declared"
        } else {
            def.capabilities.joinToString("\n") { "• ${it.name}: ${it.description}" }
        }
        val config = if (def.configFields.isEmpty()) {
            "• No manual configuration required"
        } else {
            def.configFields.joinToString("\n") { field ->
                val required = if (field.required) "required" else "optional"
                val current = state.configValues[field.key]
                val value = when {
                    current.isNullOrBlank() -> "not set"
                    field.secret -> "set"
                    else -> current
                }
                "• ${field.label} ($required): $value\n  ${field.description}"
            }
        }
        val connection = when (state.connectionState) {
            PluginConnectionState.NOT_REQUIRED -> "Not required"
            PluginConnectionState.DISCONNECTED -> "Disconnected"
            PluginConnectionState.CONNECTED -> "Connected"
        }

        val message = buildString {
            append(def.description)
            append("\n\n")
            append("Provider: ${def.provider}\n")
            append("Version: ${def.version}\n")
            append("Install state: ${state.installState}\n")
            append("Enabled state: ${state.enableState}\n")
            append("Connection state: $connection\n\n")
            append("Capabilities:\n")
            append(capabilities)
            append("\n\n")
            append("Configuration:\n")
            append(config)
            if (def.requiresConnection) {
                append("\n\n")
                when (def.id) {
                    "github" -> append("GitHub uses real device-flow OAuth (no client secret stored in app). Open GitHub and tap Continue with GitHub to sign in.")
                    "gmail" -> append("Gmail uses real Google OAuth device flow (no client secret stored in app). Open Connect to sign in.")
                    else -> append("Connection setup (OAuth/real account access) is not implemented for this plugin. No fake connection state is created.")
                }
            }
        }

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(def.name)
            .setMessage(message)
            .setPositiveButton("Close", null)

        if (state.isInstalled() && def.configFields.isNotEmpty()) {
            builder.setNeutralButton("Edit config") { _, _ ->
                showConfigEditor(entry)
            }
        }
        if (def.requiresConnection) {
            val connectLabel = if (state.connectionState == com.jarvis.assistant.plugin.model.PluginConnectionState.CONNECTED) "Manage connection" else "Connect"
            builder.setNegativeButton(connectLabel) { _, _ ->
                openConnectionFlow(def.id)
            }
        }

        builder.show()
    }

    private fun showConfigEditor(entry: PluginEntry) {
        val def = entry.definition
        val state = pluginManager.getState(def.id)
        if (def.configFields.isEmpty()) return

        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }

        val inputs = mutableMapOf<String, android.widget.EditText>()
        for (field in def.configFields) {
            val label = android.widget.TextView(this).apply {
                text = field.label + if (field.required) " *" else ""
                textSize = 13f
            }
            val input = android.widget.EditText(this).apply {
                hint = field.label
                setText(state.configValues[field.key].orEmpty())
                inputType = if (field.secret) {
                    android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                } else {
                    android.text.InputType.TYPE_CLASS_TEXT
                }
            }
            val desc = android.widget.TextView(this).apply {
                text = field.description
                textSize = 12f
            }
            container.addView(label)
            container.addView(input)
            container.addView(desc)
            inputs[field.key] = input
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Configure ${def.name}")
            .setView(container)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val values = inputs.mapValues { it.value.text?.toString().orEmpty() }
                handleResult(pluginManager.updateConfig(def.id, values))
            }
            .show()
    }

    private fun openConnectionFlow(pluginId: String) {
        when (pluginId) {
            "github" -> {
                startActivity(android.content.Intent(this, com.jarvis.assistant.plugin.github.GitHubPluginActivity::class.java))
            }
            "gmail" -> {
                startActivity(android.content.Intent(this, com.jarvis.assistant.plugin.gmail.GmailPluginActivity::class.java))
            }
            else -> handleResult(pluginManager.connect(pluginId))
        }
    }

    override fun onResume() {
        super.onResume()
        if (::adapter.isInitialized) refresh()
    }

    private fun showExecutionHistory() {
        val history = com.jarvis.assistant.plugin.router.PluginRouter.getHistory()
        val message = if (history.isEmpty()) {
            "No plugin actions executed yet."
        } else {
            history.takeLast(50).reversed().joinToString("\n\n") { rec ->
                val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(rec.timestampMs))
                "[$time] ${rec.pluginId ?: "plugin"} • ${rec.action}\n${rec.status}: ${rec.summary}"
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Plugin execution history")
            .setMessage(message)
            .setPositiveButton("Close", null)
            .setNeutralButton("Clear") { _, _ ->
                com.jarvis.assistant.plugin.router.PluginRouter.clearHistory()
                Toast.makeText(this, "History cleared.", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun handleResult(result: PluginActionResult) {
        when (result) {
            is PluginActionResult.Success -> {
                result.message?.let { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
                refresh()
            }
            is PluginActionResult.Error -> {
                Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
                refresh()
            }
        }
    }
}
