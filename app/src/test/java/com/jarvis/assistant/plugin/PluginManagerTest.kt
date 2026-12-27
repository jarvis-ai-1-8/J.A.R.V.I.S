package com.jarvis.assistant.plugin

import com.jarvis.assistant.plugin.catalog.PluginCatalog
import com.jarvis.assistant.plugin.model.PluginConnectionState
import com.jarvis.assistant.plugin.model.PluginEnableState
import com.jarvis.assistant.plugin.model.PluginInstallState
import com.jarvis.assistant.plugin.runtime.InMemoryPluginStateStore
import com.jarvis.assistant.plugin.runtime.PluginActionResult
import com.jarvis.assistant.plugin.runtime.PluginManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginManagerTest {

    private fun manager(store: InMemoryPluginStateStore = InMemoryPluginStateStore(), now: Long = 1000L): PluginManager {
        return PluginManager(store = store, catalog = PluginCatalog.all(), now = { now })
    }

    @Test
    fun catalogContainsRequiredPlugins() {
        val ids = PluginCatalog.all().map { it.id }
        assertEquals(listOf("github", "gmail", "google_calendar", "google_drive", "discord"), ids)
    }

    @Test
    fun defaultStateIsAvailableAndDisconnectedForConnectionPlugins() {
        val mgr = manager()
        val entry = mgr.getEntry("github")!!
        assertEquals(PluginInstallState.AVAILABLE, entry.state.installState)
        assertEquals(PluginEnableState.DISABLED, entry.state.enableState)
        assertEquals(PluginConnectionState.DISCONNECTED, entry.state.connectionState)
    }

    @Test
    fun installThenEnableThenDisableLifecycle() {
        val mgr = manager()

        val install = mgr.install("github")
        assertTrue(install is PluginActionResult.Success)
        val installed = mgr.getState("github")
        assertEquals(PluginInstallState.INSTALLED, installed.installState)
        assertEquals(PluginEnableState.DISABLED, installed.enableState)
        assertEquals(PluginConnectionState.DISCONNECTED, installed.connectionState)

        val enable = mgr.enable("github")
        assertTrue(enable is PluginActionResult.Success)
        val enabled = mgr.getState("github")
        assertTrue(enabled.isEnabled())
        assertEquals(PluginConnectionState.DISCONNECTED, enabled.connectionState) // no fake connect

        val disable = mgr.disable("github")
        assertTrue(disable is PluginActionResult.Success)
        val disabled = mgr.getState("github")
        assertFalse(disabled.isEnabled())
        assertEquals(PluginInstallState.INSTALLED, disabled.installState)
    }

    @Test
    fun uninstallResetsStateAndConfig() {
        val store = InMemoryPluginStateStore()
        val mgr = manager(store)
        mgr.install("gmail")
        mgr.updateConfig("gmail", mapOf("account_email" to "user@example.com"))
        mgr.enable("gmail")

        val result = mgr.uninstall("gmail")
        assertTrue(result is PluginActionResult.Success)

        val state = mgr.getState("gmail")
        assertEquals(PluginInstallState.AVAILABLE, state.installState)
        assertEquals(PluginEnableState.DISABLED, state.enableState)
        assertEquals(PluginConnectionState.DISCONNECTED, state.connectionState)
        assertTrue(state.configValues.isEmpty())
    }

    @Test
    fun connectDoesNotFakeSuccessfulConnection() {
        val mgr = manager()
        mgr.install("google_drive")

        val result = mgr.connect("google_drive")
        assertTrue(result is PluginActionResult.Error)

        val state = mgr.getState("google_drive")
        assertEquals(PluginConnectionState.DISCONNECTED, state.connectionState)
        assertFalse(state.isConnected())
    }

    @Test
    fun statePersistsAcrossManagerInstances() {
        val store = InMemoryPluginStateStore()
        val first = manager(store, now = 1111L)
        first.install("google_calendar")
        first.updateConfig("google_calendar", mapOf("account_email" to "cal@example.com"))
        first.enable("google_calendar")

        val second = manager(store, now = 2222L)
        val state = second.getState("google_calendar")
        assertEquals(PluginInstallState.INSTALLED, state.installState)
        assertEquals(PluginEnableState.ENABLED, state.enableState)
        assertEquals(PluginConnectionState.DISCONNECTED, state.connectionState)
        assertEquals("cal@example.com", state.configValues["account_email"])
    }

    @Test
    fun invalidPersistedStateIsHandledSafely() {
        val store = InMemoryPluginStateStore("not-json")
        val mgr = manager(store)
        val state = mgr.getState("github")
        assertEquals(PluginInstallState.AVAILABLE, state.installState)
        assertEquals(PluginEnableState.DISABLED, state.enableState)
    }

    @Test
    fun persistedConnectedStateIsPreservedForInstalledPlugin() {
        val persisted = """
            [{"pluginId":"github","installState":"INSTALLED","enableState":"ENABLED","connectionState":"CONNECTED","configValues":{"account_handle":"octocat"},"updatedAt":1}]
        """.trimIndent()
        val store = InMemoryPluginStateStore(persisted)
        val mgr = manager(store)

        val state = mgr.getState("github")
        assertEquals(PluginInstallState.INSTALLED, state.installState)
        assertEquals(PluginEnableState.ENABLED, state.enableState)
        assertEquals(PluginConnectionState.CONNECTED, state.connectionState)
        assertEquals("octocat", state.configValues["account_handle"])
    }

    @Test
    fun genericConnectCallDoesNotFakeSuccess() {
        val mgr = manager()
        mgr.install("gmail")
        val result = mgr.connect("gmail")
        assertTrue(result is PluginActionResult.Error)
        assertEquals(PluginConnectionState.DISCONNECTED, mgr.getState("gmail").connectionState)
    }

    @Test
    fun applyConnectionResultMarksConnectedAndDisconnected() {
        val mgr = manager()
        mgr.install("github")

        val connected = mgr.applyConnectionResult("github", connected = true, accountLabel = "octocat")
        assertTrue(connected is PluginActionResult.Success)
        val connectedState = mgr.getState("github")
        assertEquals(PluginConnectionState.CONNECTED, connectedState.connectionState)
        assertEquals("octocat", connectedState.configValues["account_handle"])

        val disconnected = mgr.applyConnectionResult("github", connected = false)
        assertTrue(disconnected is PluginActionResult.Error) // disconnected result carries message
        val disconnectedState = mgr.getState("github")
        assertEquals(PluginConnectionState.DISCONNECTED, disconnectedState.connectionState)
        assertEquals(PluginEnableState.DISABLED, disconnectedState.enableState)
    }

    @Test
    fun enableRequiresInstall() {
        val mgr = manager()
        val result = mgr.enable("gmail")
        assertTrue(result is PluginActionResult.Error)
        assertEquals(PluginInstallState.AVAILABLE, mgr.getState("gmail").installState)
    }

    @Test
    fun githubCatalogRequiresNoManualAccountConfiguration() {
        val github = PluginCatalog.findById("github")!!
        assertTrue(github.configFields.isEmpty())
        assertTrue(github.capabilities.any { it.id == "github.read_repos" })
        assertTrue(github.capabilities.any { it.id == "github.read_branches" })
        assertTrue(github.capabilities.any { it.id == "github.read_commits" })
        assertTrue(github.capabilities.any { it.id == "github.read_issues" })
        val catalogText = listOf(github.description).plus(github.configFields.map { it.description }).joinToString(" ")
        assertFalse(catalogText.contains("Phase 2", ignoreCase = true))
        assertFalse(catalogText.contains("Gmail", ignoreCase = true))
    }

    @Test
    fun successfulConnectionInstallsEnablesAndConnectsGitHub() {
        val mgr = manager()
        assertEquals(PluginInstallState.AVAILABLE, mgr.getState("github").installState)

        val result = mgr.applyConnectionResult("github", connected = true, accountLabel = "octocat")
        assertTrue(result is PluginActionResult.Success)

        val state = mgr.getState("github")
        assertEquals(PluginInstallState.INSTALLED, state.installState)
        assertEquals(PluginEnableState.ENABLED, state.enableState)
        assertEquals(PluginConnectionState.CONNECTED, state.connectionState)
        assertEquals("octocat", state.configValues["account_handle"])
    }
}
