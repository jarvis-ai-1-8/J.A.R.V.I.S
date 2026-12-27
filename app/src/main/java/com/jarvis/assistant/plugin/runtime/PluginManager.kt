package com.jarvis.assistant.plugin.runtime

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.jarvis.assistant.plugin.catalog.PluginCatalog
import com.jarvis.assistant.plugin.model.PluginConnectionState
import com.jarvis.assistant.plugin.model.PluginDefinition
import com.jarvis.assistant.plugin.model.PluginEnableState
import com.jarvis.assistant.plugin.model.PluginEntry
import com.jarvis.assistant.plugin.model.PluginInstallState
import com.jarvis.assistant.plugin.model.PluginState

/**
 * Simple key-value storage seam for plugin state persistence.
 */
interface PluginStateStore {
    fun read(): String?
    fun write(value: String)
}

class SharedPrefsPluginStateStore(
    context: Context,
    prefsName: String = "jarvis_plugins",
    private val key: String = "plugin_states_v1"
) : PluginStateStore {
    private val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun read(): String? = prefs.getString(key, null)

    override fun write(value: String) {
        prefs.edit().putString(key, value).apply()
    }
}

class InMemoryPluginStateStore(initial: String? = null) : PluginStateStore {
    var value: String? = initial
        private set

    override fun read(): String? = value

    override fun write(value: String) {
        this.value = value
    }
}

sealed class PluginActionResult {
    data class Success(val state: PluginState, val message: String? = null) : PluginActionResult()
    data class Error(val message: String) : PluginActionResult()
}

/**
 * Plugin lifecycle + persistence manager.
 *
 * Phase 1: local install/enable/disable/config metadata only.
 * No OAuth/real external account access. CONNECTED is never fabricated.
 */
class PluginManager(
    private val store: PluginStateStore,
    private val catalog: List<PluginDefinition> = PluginCatalog.all(),
    private val gson: Gson = Gson(),
    private val now: () -> Long = { System.currentTimeMillis() }
) {

    private val states: MutableMap<String, PluginState> = loadStates().toMutableMap()

    fun getCatalog(): List<PluginDefinition> = catalog.toList()

    fun getEntries(): List<PluginEntry> = catalog.map { def ->
        PluginEntry(definition = def, state = getState(def.id))
    }

    fun getEntry(pluginId: String): PluginEntry? {
        val def = catalog.find { it.id == pluginId } ?: return null
        return PluginEntry(definition = def, state = getState(def.id))
    }

    fun getState(pluginId: String): PluginState {
        val def = catalog.find { it.id == pluginId }
        val existing = states[pluginId]
        val normalized = normalize(existing ?: defaultState(pluginId, def), def)
        states[pluginId] = normalized
        return normalized
    }

    fun install(pluginId: String): PluginActionResult {
        val def = catalog.find { it.id == pluginId }
            ?: return PluginActionResult.Error("Plugin not found.")
        val current = getState(pluginId)
        if (current.isInstalled()) {
            return PluginActionResult.Success(current, "Plugin is already installed.")
        }
        val next = current.copy(
            installState = PluginInstallState.INSTALLED,
            enableState = PluginEnableState.DISABLED,
            connectionState = if (def.requiresConnection) PluginConnectionState.DISCONNECTED else PluginConnectionState.NOT_REQUIRED,
            updatedAt = now()
        )
        saveState(next)
        return PluginActionResult.Success(next, "Plugin installed.")
    }

    fun uninstall(pluginId: String): PluginActionResult {
        val def = catalog.find { it.id == pluginId }
            ?: return PluginActionResult.Error("Plugin not found.")
        val current = getState(pluginId)
        if (!current.isInstalled()) {
            return PluginActionResult.Success(current, "Plugin is not installed.")
        }
        val next = current.copy(
            installState = PluginInstallState.AVAILABLE,
            enableState = PluginEnableState.DISABLED,
            connectionState = if (def.requiresConnection) PluginConnectionState.DISCONNECTED else PluginConnectionState.NOT_REQUIRED,
            configValues = emptyMap(),
            updatedAt = now()
        )
        saveState(next)
        return PluginActionResult.Success(next, "Plugin uninstalled.")
    }

    fun enable(pluginId: String): PluginActionResult {
        val def = catalog.find { it.id == pluginId }
            ?: return PluginActionResult.Error("Plugin not found.")
        val current = getState(pluginId)
        if (!current.isInstalled()) {
            return PluginActionResult.Error("Install the plugin before enabling it.")
        }
        if (current.isEnabled()) {
            return PluginActionResult.Success(current, "Plugin is already enabled.")
        }
        // Allow local enable/disable even when disconnected. Connection stays DISCONNECTED
        // until a real plugin sign-in flow succeeds.
        val next = current.copy(enableState = PluginEnableState.ENABLED, updatedAt = now())
        saveState(next)
        val msg = if (def.requiresConnection && current.connectionState != PluginConnectionState.CONNECTED) {
            "Plugin enabled locally. ${def.name} is still disconnected. Connect it to grant account access."
        } else {
            "Plugin enabled."
        }
        return PluginActionResult.Success(next, msg)
    }

    fun disable(pluginId: String): PluginActionResult {
        catalog.find { it.id == pluginId } ?: return PluginActionResult.Error("Plugin not found.")
        val current = getState(pluginId)
        if (!current.isInstalled()) {
            return PluginActionResult.Error("Plugin is not installed.")
        }
        if (!current.isEnabled()) {
            return PluginActionResult.Success(current, "Plugin is already disabled.")
        }
        val next = current.copy(enableState = PluginEnableState.DISABLED, updatedAt = now())
        saveState(next)
        return PluginActionResult.Success(next, "Plugin disabled.")
    }

    /**
     * Updates local configuration values for an installed plugin.
     * Does not perform external validation/connection.
     */
    fun updateConfig(pluginId: String, values: Map<String, String>): PluginActionResult {
        val def = catalog.find { it.id == pluginId }
            ?: return PluginActionResult.Error("Plugin not found.")
        val current = getState(pluginId)
        if (!current.isInstalled()) {
            return PluginActionResult.Error("Install the plugin before configuring it.")
        }
        val allowedKeys = def.configFields.map { it.key }.toSet()
        val sanitized = values.filterKeys { it in allowedKeys }
            .mapValues { it.value.trim() }
        val next = current.copy(configValues = sanitized, updatedAt = now())
        saveState(next)
        return PluginActionResult.Success(next, "Configuration saved locally.")
    }

    /**
     * Generic connect hook. Real OAuth/integration flows must use applyConnectionResult().
     * This method never fabricates a successful connection state.
     */
    fun connect(pluginId: String): PluginActionResult {
        val def = catalog.find { it.id == pluginId }
            ?: return PluginActionResult.Error("Plugin not found.")
        getState(pluginId)
        return when (def.id) {
            "github" -> PluginActionResult.Error("Use the GitHub sign-in flow to connect this plugin.")
            "gmail" -> PluginActionResult.Error("Use the Gmail sign-in flow to connect this plugin.")
            "discord" -> PluginActionResult.Error("Use the Discord plugin screen to connect a personal account or BotGhost bot.")
            else -> PluginActionResult.Error("${def.name} connection setup is not available yet.")
        }
    }

    fun disconnect(pluginId: String): PluginActionResult {
        val def = catalog.find { it.id == pluginId }
            ?: return PluginActionResult.Error("Plugin not found.")
        val current = getState(pluginId)
        if (!def.requiresConnection) {
            return PluginActionResult.Error("${def.name} does not require a connection.")
        }
        if (current.connectionState != PluginConnectionState.CONNECTED) {
            return PluginActionResult.Success(current, "Plugin is already disconnected.")
        }
        val next = current.copy(
            connectionState = PluginConnectionState.DISCONNECTED,
            enableState = PluginEnableState.DISABLED,
            updatedAt = now()
        )
        saveState(next)
        return PluginActionResult.Success(next, "Plugin disconnected.")
    }

    /**
     * Applies a real connection result from an authenticated plugin flow.
     * Must only be called after real authentication succeeds/fails in plugin-specific code.
     */
    fun applyConnectionResult(
        pluginId: String,
        connected: Boolean,
        accountLabel: String? = null,
        error: String? = null
    ): PluginActionResult {
        val def = catalog.find { it.id == pluginId }
            ?: return PluginActionResult.Error("Plugin not found.")
        if (!def.requiresConnection) {
            return PluginActionResult.Error("${def.name} does not require a connection.")
        }
        val current = getState(pluginId)
        val nextConfig = current.configValues.toMutableMap()
        if (!accountLabel.isNullOrBlank()) {
            val key = when (def.id) {
                "github" -> "account_handle"
                else -> "account_email"
            }
            nextConfig[key] = accountLabel
        }
        val newlyConnected = connected && current.connectionState != PluginConnectionState.CONNECTED
        val next = current.copy(
            installState = if (connected) PluginInstallState.INSTALLED else current.installState,
            connectionState = if (connected) PluginConnectionState.CONNECTED else PluginConnectionState.DISCONNECTED,
            enableState = when {
                !connected -> PluginEnableState.DISABLED
                newlyConnected -> PluginEnableState.ENABLED
                else -> current.enableState
            },
            configValues = nextConfig,
            updatedAt = now()
        )
        saveState(next)
        return if (connected) {
            PluginActionResult.Success(next, "${def.name} connected.")
        } else {
            PluginActionResult.Error(error ?: "${def.name} disconnected.")
        }
    }

    private fun defaultState(pluginId: String, def: PluginDefinition?): PluginState {
        return PluginState(
            pluginId = pluginId,
            installState = PluginInstallState.AVAILABLE,
            enableState = PluginEnableState.DISABLED,
            connectionState = when (def?.requiresConnection) {
                true -> PluginConnectionState.DISCONNECTED
                else -> PluginConnectionState.NOT_REQUIRED
            },
            configValues = emptyMap(),
            updatedAt = 0L
        )
    }

    private fun normalize(state: PluginState, def: PluginDefinition?): PluginState {
        val definition = def ?: return state.copy(
            installState = PluginInstallState.AVAILABLE,
            enableState = PluginEnableState.DISABLED,
            connectionState = PluginConnectionState.NOT_REQUIRED
        )

        var install = state.installState
        var enable = state.enableState
        var connection = state.connectionState

        if (!definition.requiresConnection) {
            connection = PluginConnectionState.NOT_REQUIRED
        } else if (connection == PluginConnectionState.NOT_REQUIRED) {
            connection = PluginConnectionState.DISCONNECTED
        }

        // Safety: never allow enabled state when not installed.
        if (install != PluginInstallState.INSTALLED) {
            install = PluginInstallState.AVAILABLE
            enable = PluginEnableState.DISABLED
            if (definition.requiresConnection && connection == PluginConnectionState.CONNECTED) {
                // Defensive: never keep CONNECTED for a plugin that is not installed.
                connection = PluginConnectionState.DISCONNECTED
            }
        }

        // Safety: connection state is only meaningful for installed plugins that require connection.
        if (install != PluginInstallState.INSTALLED && connection == PluginConnectionState.CONNECTED) {
            connection = PluginConnectionState.DISCONNECTED
        }

        val allowedConfigKeys = definition.configFields.map { it.key }.toSet() +
            if (definition.id == "github") setOf("account_handle") else emptySet()

        return state.copy(
            pluginId = definition.id,
            installState = install,
            enableState = enable,
            connectionState = connection,
            configValues = state.configValues.filterKeys { k -> k in allowedConfigKeys }
        )
    }

    private fun saveState(state: PluginState) {
        states[state.pluginId] = state
        persist()
    }

    private fun persist() {
        val payload = states.values.sortedBy { it.pluginId }
        store.write(gson.toJson(payload))
    }

    private fun loadStates(): Map<String, PluginState> {
        val raw = store.read() ?: return emptyMap()
        return try {
            val type = object : TypeToken<List<PluginState>>() {}.type
            val list: List<PluginState> = gson.fromJson(raw, type) ?: emptyList()
            list.mapNotNull { item ->
                val id = item.pluginId
                if (id.isBlank()) null else id to item
            }.toMap()
        } catch (_: Exception) {
            emptyMap()
        }
    }
}
