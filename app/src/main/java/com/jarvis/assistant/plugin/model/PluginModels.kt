package com.jarvis.assistant.plugin.model

/**
 * Install lifecycle for a plugin.
 * AVAILABLE = in catalog but not installed.
 * INSTALLED = installed locally (may be enabled or disabled).
 */
enum class PluginInstallState {
    AVAILABLE,
    INSTALLED
}

/**
 * Runtime enablement for an installed plugin.
 */
enum class PluginEnableState {
    DISABLED,
    ENABLED
}

/**
 * External account connection state.
 * CONNECTED must only be set by a real connection flow (Phase 2+). Phase 1 never sets CONNECTED.
 */
enum class PluginConnectionState {
    NOT_REQUIRED,
    DISCONNECTED,
    CONNECTED
}

data class PluginCapability(
    val id: String,
    val name: String,
    val description: String
)

data class PluginConfigField(
    val key: String,
    val label: String,
    val description: String,
    val required: Boolean = false,
    val secret: Boolean = false
)

/**
 * Static plugin metadata/capability declaration.
 */
data class PluginDefinition(
    val id: String,
    val name: String,
    val description: String,
    val provider: String,
    val version: String,
    val capabilities: List<PluginCapability>,
    val configFields: List<PluginConfigField> = emptyList(),
    val requiresConnection: Boolean = false
)

/**
 * Persisted runtime state for a plugin.
 */
data class PluginState(
    val pluginId: String,
    val installState: PluginInstallState = PluginInstallState.AVAILABLE,
    val enableState: PluginEnableState = PluginEnableState.DISABLED,
    val connectionState: PluginConnectionState = PluginConnectionState.NOT_REQUIRED,
    val configValues: Map<String, String> = emptyMap(),
    val updatedAt: Long = 0L
) {
    fun isInstalled(): Boolean = installState == PluginInstallState.INSTALLED
    fun isEnabled(): Boolean = isInstalled() && enableState == PluginEnableState.ENABLED
    fun isConnected(): Boolean = connectionState == PluginConnectionState.CONNECTED

    fun statusLabel(): String = when {
        installState == PluginInstallState.AVAILABLE -> "Available"
        !isInstalled() -> "Available"
        isInstalled() && !isEnabled() && connectionState == PluginConnectionState.CONNECTED -> "Installed • Connected • Disabled"
        isInstalled() && !isEnabled() && connectionState == PluginConnectionState.DISCONNECTED -> "Installed • Disconnected • Disabled"
        isInstalled() && !isEnabled() -> "Installed • Disabled"
        isEnabled() && connectionState == PluginConnectionState.CONNECTED -> "Enabled • Connected"
        isEnabled() && connectionState == PluginConnectionState.DISCONNECTED -> "Enabled • Disconnected"
        isEnabled() -> "Enabled"
        else -> "Available"
    }
}

/**
 * Configuration contract for plugin-specific settings.
 * Phase 1 provides metadata/config fields only; no real OAuth or external account access.
 */
interface PluginConfiguration {
    fun getConfigFields(): List<PluginConfigField>
    fun validate(configValues: Map<String, String>): List<String> = emptyList()
}

/**
 * Lifecycle contract for plugin implementations.
 */
interface PluginLifecycle {
    fun onInstall()
    fun onUninstall()
    fun onEnable()
    fun onDisable()
}

data class PluginEntry(
    val definition: PluginDefinition,
    val state: PluginState
)
