package com.jarvis.assistant.plugin.ui

import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.CheckBox
import android.widget.EditText
import com.google.android.material.button.MaterialButton
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.text.InputType
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jarvis.assistant.databinding.ActivityPluginCenterBinding
import com.jarvis.assistant.background.JarvisConversationService
import com.jarvis.assistant.plugin.catalog.PluginCatalog
import com.jarvis.assistant.plugin.model.PluginConnectionState
import com.jarvis.assistant.plugin.model.PluginEntry
import com.jarvis.assistant.plugin.model.PluginInstallState
import com.jarvis.assistant.plugin.runtime.PluginActionResult
import com.jarvis.assistant.plugin.runtime.PluginManager
import com.jarvis.assistant.plugin.runtime.SharedPrefsPluginStateStore
import com.jarvis.assistant.plugin.mcp.McpAuthType
import com.jarvis.assistant.plugin.mcp.McpExecutionHistory
import com.jarvis.assistant.plugin.mcp.McpExecutionHistoryEntry
import com.jarvis.assistant.plugin.mcp.McpHistoryRowUi
import com.jarvis.assistant.plugin.mcp.McpHistoryUi
import com.jarvis.assistant.plugin.mcp.McpHistoryViewState
import com.jarvis.assistant.plugin.mcp.McpOAuthController
import com.jarvis.assistant.plugin.mcp.McpOAuthStatus
import com.jarvis.assistant.plugin.mcp.McpOAuthStatusKind
import com.jarvis.assistant.plugin.mcp.McpOAuthUi
import com.jarvis.assistant.plugin.mcp.McpServerManager
import com.jarvis.assistant.plugin.mcp.McpServerState
import com.jarvis.assistant.plugin.mcp.McpServerStatus
import com.jarvis.assistant.plugin.mcp.McpToolPermission
import com.jarvis.assistant.plugin.mcp.McpServerPermissionPolicy
import com.jarvis.assistant.plugin.mcp.McpServerActionResult
import com.jarvis.assistant.plugin.mcp.McpAuthConfig
import com.jarvis.assistant.plugin.mcp.McpHeader
import com.jarvis.assistant.plugin.mcp.McpServerDefinition
import com.jarvis.assistant.plugin.mcp.McpTransportType
import com.jarvis.assistant.plugin.mcp.SharedPrefsMcpExecutionHistoryStore

class PluginCenterActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPluginCenterBinding
    private lateinit var pluginManager: PluginManager
    private lateinit var adapter: PluginAdapter
    private lateinit var mcpManager: McpServerManager
    private lateinit var mcpAdapter: McpServerAdapter

    // MCP execution history (Phase 8). One store — the same SharedPreferences-backed
    // storage the executor writes to; this instance only reads and clears it.
    private lateinit var mcpHistory: McpExecutionHistory

    // OAuth flow (Phase 9): discovery, PKCE, Custom Tab and encrypted token storage.
    private val oauthController: McpOAuthController by lazy { McpOAuthController(this, mcpManager) }
    private var historyDialog: AlertDialog? = null
    private var historyEntries: List<McpExecutionHistoryEntry> = emptyList()
    private var historyServerFilterId: String? = null
    private var historyStatusFilter: String? = null
    private var historyServerOptions: List<Pair<String, String>> = emptyList()
    private var historyStatusOptions: List<String> = emptyList()
    private var historyRows: LinearLayout? = null
    private var historyStatusText: TextView? = null
    private var historyServerSpinner: Spinner? = null
    private var historyStatusSpinner: Spinner? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        com.jarvis.assistant.util.ThemeManager.applyTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivityPluginCenterBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.jarvis.assistant.util.ThemeManager.applyDynamicBackground(binding.root)

        pluginManager = PluginManager(SharedPrefsPluginStateStore(applicationContext))
        mcpManager = McpServerManager(this)
        // Reuses the existing history storage ("jarvis_mcp_execution_history" prefs) —
        // the same store McpToolExecutor appends to. No second database is created.
        mcpHistory = McpExecutionHistory(SharedPrefsMcpExecutionHistoryStore(applicationContext))

        adapter = PluginAdapter(
            onPrimaryAction = { entry -> handlePrimaryAction(entry) },
            onSecondaryAction = { entry -> handleSecondaryAction(entry) },
            onDetails = { entry -> showDetails(entry) }
        )
        mcpAdapter = McpServerAdapter(
            onManage = { state -> showMcpServerDetails(state) },
            onConnect = { state -> lifecycleScope.launch { toggleMcpConnection(state) } },
            // Phase 9: auth status for OAuth servers only; never returns a token.
            oauthStatusText = { def -> oauthStatusText(def) }
        )
        binding.rvPlugins.layoutManager = LinearLayoutManager(this)
        binding.rvPlugins.adapter = adapter
        binding.rvMcpServers.layoutManager = LinearLayoutManager(this)
        binding.rvMcpServers.adapter = mcpAdapter
        refresh()

        binding.btnAddMcpServer.setOnClickListener { showAddServerDialog() }
        binding.btnMcpExecutionHistory.setOnClickListener { showMcpHistoryDialog() }
    }

    override fun onResume() {
        super.onResume()
        if (::adapter.isInitialized) refresh()
        if (::mcpAdapter.isInitialized) mcpAdapter.submitList(mcpManager.listServers())
        // Show/hide MCP empty state
        if (mcpManager.listServers().isEmpty()) {
            binding.tvMcpEmpty.visibility = View.VISIBLE
            binding.rvMcpServers.visibility = View.GONE
        } else {
            binding.tvMcpEmpty.visibility = View.GONE
            binding.rvMcpServers.visibility = View.VISIBLE
        }
    }

    private fun refresh() {
        adapter.submitList(pluginManager.getEntries())
        mcpAdapter.submitList(mcpManager.listServers())
        // Phase 5: a live Gemini session rebuilds its MCP tool declarations when they changed.
        JarvisConversationService.refreshMcpDeclarationsOnActiveInstance()
        // Show/hide MCP empty state
        val mcpServers = mcpManager.listServers()
        if (mcpServers.isEmpty()) {
            binding.tvMcpEmpty.visibility = View.VISIBLE
            binding.rvMcpServers.visibility = View.GONE
        } else {
            binding.tvMcpEmpty.visibility = View.GONE
            binding.rvMcpServers.visibility = View.VISIBLE
        }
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
            "discord" -> {
                try {
                    val personal = com.jarvis.assistant.plugin.discord.DiscordPersonalAuthManager(applicationContext)
                    personal.disconnect()
                } catch (_: Exception) {
                }
                try {
                    val bot = com.jarvis.assistant.plugin.discord.DiscordBotGhostManager(applicationContext, pluginManager)
                    bot.disconnect()
                } catch (_: Exception) {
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
                    "discord" -> append("Discord supports two independent connections: (1) personal Discord account via official OAuth2 Authorization Code + PKCE (no client secret in app), and (2) BotGhost bot webhook (stored encrypted). Open Discord to configure.")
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
        if (PluginConnectionUiPolicy.shouldShowManageConnectionAction(def.id, def.requiresConnection)) {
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
        try {
            when (pluginId) {
                "github" -> {
                    startActivity(android.content.Intent(this, com.jarvis.assistant.plugin.github.GitHubPluginActivity::class.java))
                }
                "gmail" -> {
                    startActivity(android.content.Intent(this, com.jarvis.assistant.plugin.gmail.GmailPluginActivity::class.java))
                }
                "discord" -> {
                    startActivity(android.content.Intent(this, com.jarvis.assistant.plugin.discord.DiscordPluginActivity::class.java))
                }
                else -> handleResult(pluginManager.connect(pluginId))
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Could not open ${pluginId.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }} connection screen.", Toast.LENGTH_LONG).show()
        }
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

    // MCP Server management functions

    // Show Add Server dialog
    private fun showAddServerDialog() {
        showMcpServerDialog(existing = null)
    }

    private fun showMcpServerDialog(existing: com.jarvis.assistant.plugin.mcp.McpServerDefinition?) {
        val isEdit = existing != null
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, 0)
        }

        fun label(text: String): TextView = TextView(this).apply {
            this.text = text
            textSize = 13f
        }
        fun input(hintText: String, value: String = "", inputType: Int = android.text.InputType.TYPE_CLASS_TEXT): EditText =
            EditText(this).apply {
                hint = hintText
                this.inputType = inputType
                setText(value)
            }

        val nameInput = input("My MCP Server", existing?.name.orEmpty())
        container.addView(label("Server Name"))
        container.addView(nameInput)

        val endpointInput = input("https://mcp.example.com/mcp", existing?.endpoint.orEmpty())
        container.addView(label("Endpoint URL (https://...)"))
        container.addView(endpointInput)

        val authLabel = label("Authentication")
        val authSpinner = Spinner(this)
        val authAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            arrayOf("None", "Bearer token", "OAuth 2.1 (browser sign-in)")
        )
        authAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        authSpinner.adapter = authAdapter
        authSpinner.setSelection(
            when (existing?.auth?.type) {
                McpAuthType.BEARER_TOKEN -> 1
                McpAuthType.OAUTH -> 2
                else -> 0
            }
        )
        container.addView(authLabel)
        container.addView(authSpinner)

        val bearerLabel = label("Bearer token")
        val bearerInput = input("Paste bearer token", "").apply {
            this.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val bearerHint = TextView(this).apply {
            textSize = 12f
            visibility = View.GONE
        }
        container.addView(bearerLabel)
        container.addView(bearerInput)
        container.addView(bearerHint)

        val oauthClientInput = input("public client id", existing?.auth?.oauthClientId.orEmpty())
        val oauthScopesInput = input("e.g. mcp:tools", existing?.auth?.oauthScopes.orEmpty())
        val oauthAuthorizeInput = input("https://provider.example.com/authorize", existing?.auth?.oauthAuthorizationUrl.orEmpty())
        val oauthTokenInput = input("https://provider.example.com/token", existing?.auth?.oauthTokenUrl.orEmpty())
        val oauthViews = listOf(
            label("OAuth client ID (optional; blank registers automatically)"), oauthClientInput,
            label("OAuth scopes (optional, space-separated)"), oauthScopesInput,
            label("OAuth authorization endpoint (optional manual override)"), oauthAuthorizeInput,
            label("OAuth token endpoint (optional manual override)"), oauthTokenInput
        )
        oauthViews.forEach {
            it.visibility = View.GONE
            container.addView(it)
        }

        fun updateAuthVisibility(position: Int) {
            val bearerVisible = position == 1
            val oauthVisible = position == 2
            bearerLabel.visibility = if (bearerVisible) View.VISIBLE else View.GONE
            bearerInput.visibility = if (bearerVisible) View.VISIBLE else View.GONE
            val hasExistingBearer = existing?.auth?.type == McpAuthType.BEARER_TOKEN && !existing.auth.bearerToken.isNullOrBlank()
            bearerHint.visibility = if (bearerVisible && hasExistingBearer) View.VISIBLE else View.GONE
            bearerHint.text = if (hasExistingBearer) "A bearer token is already configured. Leave blank to keep it, or enter a new token to replace it. Switch auth to None to remove it." else ""
            oauthViews.forEach { it.visibility = if (oauthVisible) View.VISIBLE else View.GONE }
        }
        authSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                updateAuthVisibility(position)
            }
            override fun onNothingSelected(parent: AdapterView<*>) {}
        }
        updateAuthVisibility(authSpinner.selectedItemPosition)

        // Custom headers editor
        container.addView(label("Custom HTTP headers (optional)"))
        val headersContainer = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
        }
        container.addView(headersContainer)

        data class HeaderRow(
            val row: android.widget.LinearLayout,
            val nameInput: EditText,
            val valueInput: EditText,
            val secretCheck: CheckBox,
            val original: McpHeader?
        )

        val headerRows = mutableListOf<HeaderRow>()
        fun addHeaderRow(existingHeader: McpHeader? = null) {
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                val p = (8 * resources.displayMetrics.density).toInt()
                setPadding(0, p, 0, p)
            }
            val nameField = input("Header name (e.g. X-Api-Key)", existingHeader?.name.orEmpty())
            val secretCheck = CheckBox(this).apply {
                text = "Secret (store encrypted, hide value)"
                isChecked = existingHeader?.secret == true
            }
            val valueField = input(
                if (existingHeader?.secret == true) "Secret configured (leave blank to keep)" else "Header value",
                if (existingHeader?.secret == true) "" else existingHeader?.value.orEmpty()
            ).apply {
                this.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    if (existingHeader?.secret == true) android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else android.text.InputType.TYPE_TEXT_VARIATION_NORMAL
            }
            val removeBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Remove header"
                setOnClickListener {
                    headersContainer.removeView(row)
                    headerRows.removeAll { it.row == row }
                }
            }
            secretCheck.setOnCheckedChangeListener { _, isChecked ->
                valueField.hint = if (isChecked && existingHeader?.secret == true && valueField.text.toString().isBlank()) {
                    "Secret configured (leave blank to keep)"
                } else if (isChecked) {
                    "Secret header value"
                } else {
                    "Header value"
                }
                valueField.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    if (isChecked) android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else android.text.InputType.TYPE_TEXT_VARIATION_NORMAL
            }
            row.addView(nameField)
            row.addView(valueField)
            row.addView(secretCheck)
            row.addView(removeBtn)
            headersContainer.addView(row)
            headerRows.add(HeaderRow(row, nameField, valueField, secretCheck, existingHeader))
        }

        existing?.headers.orEmpty().forEach { addHeaderRow(it) }
        val addHeaderBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Add header"
            setOnClickListener { addHeaderRow(null) }
        }
        container.addView(addHeaderBtn)

        val timeoutInput = input("30", ((existing?.timeoutMs ?: 30_000L) / 1000L).toString(), android.text.InputType.TYPE_CLASS_NUMBER)
        container.addView(label("Timeout (seconds)"))
        container.addView(timeoutInput)

        val scroll = ScrollView(this).apply { addView(container) }

        MaterialAlertDialogBuilder(this)
            .setTitle(if (isEdit) "Edit MCP Server" else "Add MCP Server")
            .setView(scroll)
            .setNegativeButton("Cancel", null)
            .setPositiveButton(if (isEdit) "Save" else "Add") { _, _ ->
                val name = nameInput.text.toString().trim()
                val endpointRaw = endpointInput.text.toString().trim()
                val endpoint = when {
                    endpointRaw.isBlank() -> null
                    endpointRaw.startsWith("https://") || endpointRaw.startsWith("http://") -> endpointRaw
                    else -> "https://$endpointRaw"
                }
                val authType = when (authSpinner.selectedItemPosition) {
                    1 -> McpAuthType.BEARER_TOKEN
                    2 -> McpAuthType.OAUTH
                    else -> McpAuthType.NONE
                }
                val bearerToken = when {
                    authType != McpAuthType.BEARER_TOKEN -> null
                    bearerInput.text.toString().isNotBlank() -> bearerInput.text.toString().trim()
                    existing?.auth?.type == McpAuthType.BEARER_TOKEN -> existing.auth.bearerToken
                    else -> ""
                }
                if (authType == McpAuthType.BEARER_TOKEN && bearerToken.isNullOrBlank()) {
                    Toast.makeText(this, "Bearer token is required for Bearer authentication.", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val auth = when (authType) {
                    McpAuthType.BEARER_TOKEN -> McpAuthConfig(type = McpAuthType.BEARER_TOKEN, bearerToken = bearerToken)
                    McpAuthType.OAUTH -> McpAuthConfig(
                        type = McpAuthType.OAUTH,
                        oauthClientId = oauthClientInput.text.toString().trim().ifBlank { null },
                        oauthScopes = oauthScopesInput.text.toString().trim().ifBlank { null },
                        oauthAuthorizationUrl = oauthAuthorizeInput.text.toString().trim().ifBlank { null },
                        oauthTokenUrl = oauthTokenInput.text.toString().trim().ifBlank { null }
                    )
                    else -> McpAuthConfig(type = McpAuthType.NONE)
                }

                val headers = mutableListOf<McpHeader>()
                for (hr in headerRows) {
                    val hName = hr.nameInput.text.toString().trim()
                    if (hName.isBlank()) continue
                    val secret = hr.secretCheck.isChecked
                    val entered = hr.valueInput.text.toString()
                    val value = when {
                        entered.isNotBlank() -> entered
                        secret && hr.original?.secret == true && hr.original.name.equals(hName, ignoreCase = true) -> hr.original.value
                        else -> ""
                    }
                    headers.add(McpHeader(name = hName, value = value, secret = secret))
                }

                val timeoutSeconds = timeoutInput.text.toString().trim().toLongOrNull()?.coerceIn(1L, 120L) ?: 30L
                val def = McpServerDefinition(
                    id = existing?.id ?: java.util.UUID.randomUUID().toString(),
                    name = name,
                    endpoint = endpoint,
                    transport = McpTransportType.STREAMABLE_HTTP,
                    enabled = existing?.enabled ?: true,
                    auth = auth,
                    headers = headers,
                    environment = existing?.environment ?: emptyList(),
                    command = existing?.command,
                    args = existing?.args ?: emptyList(),
                    timeoutMs = timeoutSeconds * 1000L,
                    allowLocalhostHttp = existing?.allowLocalhostHttp ?: false,
                    createdAtMs = existing?.createdAtMs ?: 0L,
                    updatedAtMs = existing?.updatedAtMs ?: 0L
                )
                val result: McpServerActionResult = if (isEdit) mcpManager.updateServer(def) else mcpManager.addServer(def)
                when (result) {
                    is McpServerActionResult.Success -> {
                        refresh()
                        Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
                    }
                    is McpServerActionResult.Error -> {
                        Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
            .show()
    }

    // Toggle MCP connection (connect/disconnect)
    private suspend fun toggleMcpConnection(state: McpServerState) {
        if (state.status == McpServerStatus.CONNECTED) {
            mcpManager.disconnectServer(state.definition.id)
            Toast.makeText(this, "MCP server disconnected.", Toast.LENGTH_SHORT).show()
        } else {
            val result = mcpManager.connectServer(state.definition.id)
            when (result) {
                is McpServerActionResult.Success -> Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
                is McpServerActionResult.Error -> Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
            }
        }
        refresh()
    }

    // Show server details dialog with per-tool permissions
    private fun showMcpServerDetails(state: McpServerState) {
        val def = state.definition
        val status = state.status
        val tools = state.discoveredTools

        val detailParts = buildString {
            append("Name: ${def.name}\n")
            append("ID: ${def.id}\n")
            append("Transport: ${def.transport}\n")
            append("Status: ${status}\n")
            append("Endpoint: ${def.endpoint ?: "(none)"}\n")
            append("Auth: ${def.auth.type}\n")
            if (def.auth.type == McpAuthType.OAUTH) {
                append("Authorization: ${oauthStatusText(def) ?: McpOAuthUi.statusText(McpOAuthStatus(McpOAuthStatusKind.NONE), System.currentTimeMillis())}\n")
            }
            append("Enabled: ${if (def.enabled) "Yes" else "No"}\n")
            append("Timeout: ${def.timeoutMs / 1000}s\n")
            if (def.headers.isNotEmpty()) {
                append("Headers: ${def.headers.size} configured\n")
                def.headers.forEach { h ->
                    append("  - ${h.name}: ${if (h.secret) "(secret)" else h.value}\n")
                }
            }
            if (state.lastConnectedAtMs != null && state.lastConnectedAtMs > 0) {
                append("Last connected: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(state.lastConnectedAtMs!!))}\n")
            }
            if (state.lastError != null && !state.lastError.isBlank()) {
                append("Last error: ${state.lastError}\n")
            }
            append("\nDiscovered Tools (${tools.size}):\n")
            if (tools.isEmpty()) {
                append("  (none discovered yet)")
            } else {
                tools.forEach { tool ->
                    val perm = mcpManager.evaluateToolPermission(def.id, tool.name, tool)
                    append("  • ${tool.name} [$perm]")
                    val desc = tool.title?.takeIf { it.isNotBlank() } ?: tool.description
                    if (!desc.isNullOrBlank()) append(": $desc")
                    append("\n")
                }
            }
        }

        val actions = mutableListOf<String>()
        actions.add(if (def.enabled) "Disable server" else "Enable server")
        if (def.enabled) actions.add(if (status == McpServerStatus.CONNECTED) "Disconnect" else "Connect")
        actions.add("Edit server")
        actions.add("Manage tool permissions")
        if (def.auth.type == McpAuthType.OAUTH) {
            val authStatus = oauthController.status(def).kind
            if (authStatus == McpOAuthStatusKind.NONE || authStatus == McpOAuthStatusKind.EXPIRED) {
                actions.add("Authorize OAuth")
            } else {
                actions.add("Disconnect OAuth authorization")
            }
        }
        actions.add("Delete server")

        MaterialAlertDialogBuilder(this)
            .setTitle(def.name)
            .setMessage(detailParts)
            .setPositiveButton("Close", null)
            .setNeutralButton("Actions") { _, _ ->
                showMcpServerActions(def, actions)
            }
            .show()
    }

    private fun showMcpServerActions(def: com.jarvis.assistant.plugin.mcp.McpServerDefinition, actions: List<String>) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Manage ${def.name}")
            .setItems(actions.toTypedArray()) { _, which ->
                when (actions[which]) {
                    "Enable server" -> {
                        val result = mcpManager.setServerEnabled(def.id, true)
                        Toast.makeText(this, (result as? McpServerActionResult.Success)?.message ?: (result as? McpServerActionResult.Error)?.message ?: "Done", Toast.LENGTH_SHORT).show()
                        refresh()
                    }
                    "Disable server" -> {
                        val result = mcpManager.setServerEnabled(def.id, false)
                        Toast.makeText(this, (result as? McpServerActionResult.Success)?.message ?: (result as? McpServerActionResult.Error)?.message ?: "Done", Toast.LENGTH_SHORT).show()
                        refresh()
                    }
                    "Connect" -> lifecycleScope.launch { toggleMcpConnection(mcpManager.getServer(def.id) ?: return@launch) }
                    "Disconnect" -> lifecycleScope.launch { toggleMcpConnection(mcpManager.getServer(def.id) ?: return@launch) }
                    "Edit server" -> showMcpServerDialog(mcpManager.getServer(def.id)?.definition ?: def)
                    "Manage tool permissions" -> showMcpToolPermissionsDialog(def.id)
                    "Authorize OAuth" -> lifecycleScope.launch { runOAuthAuthorize(mcpManager.getServer(def.id)?.definition ?: def) }
                    "Disconnect OAuth authorization" -> lifecycleScope.launch { runOAuthDisconnect(mcpManager.getServer(def.id)?.definition ?: def) }
                    "Delete server" -> confirmDeleteMcpServer(def)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDeleteMcpServer(def: com.jarvis.assistant.plugin.mcp.McpServerDefinition) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete MCP server?")
            .setMessage("Delete '${def.name}'? This removes its configuration, stored secrets, OAuth tokens, and permission policy from this device. This cannot be undone.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                val result = mcpManager.deleteServer(def.id)
                Toast.makeText(this, (result as? McpServerActionResult.Success)?.message ?: (result as? McpServerActionResult.Error)?.message ?: "Done", Toast.LENGTH_SHORT).show()
                refresh()
            }
            .show()
    }

    private fun showMcpToolPermissionsDialog(serverId: String) {
        val state = mcpManager.getServer(serverId)
        if (state == null) {
            Toast.makeText(this, "MCP server not found.", Toast.LENGTH_SHORT).show()
            return
        }
        val tools = state.discoveredTools
        if (tools.isEmpty()) {
            Toast.makeText(this, "No discovered tools for this server. Connect first.", Toast.LENGTH_LONG).show()
            return
        }
        val labels = tools.map { tool ->
            val perm = mcpManager.evaluateToolPermission(serverId, tool.name, tool)
            "${tool.name} [$perm]"
        }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Tool permissions")
            .setItems(labels) { _, which ->
                val tool = tools[which]
                showSingleToolPermissionDialog(serverId, tool)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSingleToolPermissionDialog(serverId: String, tool: com.jarvis.assistant.plugin.mcp.McpToolDescriptor) {
        val current = mcpManager.evaluateToolPermission(serverId, tool.name, tool)
        val options = arrayOf("ALLOW", "ASK", "DENY")
        val checked = when (current) {
            McpToolPermission.ALLOW -> 0
            McpToolPermission.ASK -> 1
            McpToolPermission.DENY -> 2
        }
        var selected = checked
        MaterialAlertDialogBuilder(this)
            .setTitle(tool.name)
            .setMessage((tool.description ?: tool.title ?: "No description").take(500) +
                "\n\nSensitive tools cannot be forced to ALLOW; they stay ASK.")
            .setSingleChoiceItems(options, checked) { _, which -> selected = which }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val permission = when (selected) {
                    0 -> McpToolPermission.ALLOW
                    2 -> McpToolPermission.DENY
                    else -> McpToolPermission.ASK
                }
                setToolPermission(serverId, tool.name, permission)
            }
            .show()
    }

    /** Sanitized status text for the OAuth servers; null for anything else. */
    private fun oauthStatusText(def: com.jarvis.assistant.plugin.mcp.McpServerDefinition): String? {
        if (def.auth.type != McpAuthType.OAUTH) return null
        return runCatching {
            McpOAuthUi.statusText(oauthController.status(def), System.currentTimeMillis())
        }.getOrNull()
    }

    /** Runs the authorization flow (Custom Tab → redirect → encrypted storage) and reports. */
    private suspend fun runOAuthAuthorize(def: com.jarvis.assistant.plugin.mcp.McpServerDefinition) {
        val outcome = oauthController.authorize(def)
        Toast.makeText(this, outcome, Toast.LENGTH_LONG).show()
        refresh()
    }

    /** Disconnects: best-effort revocation, then credential deletion. Reports a sanitized outcome. */
    private suspend fun runOAuthDisconnect(def: com.jarvis.assistant.plugin.mcp.McpServerDefinition) {
        val outcome = oauthController.disconnect(def)
        Toast.makeText(this, outcome, Toast.LENGTH_LONG).show()
        refresh()
    }

    // Set per-tool permission (ALLOW/ASK/DENY)
    private fun setToolPermission(serverId: String, toolName: String, permission: McpToolPermission) {
        mcpManager.setToolPermission(serverId, toolName, permission)
        val descriptor = mcpManager.getServer(serverId)?.discoveredTools?.find { it.name == toolName }
        val effective = mcpManager.evaluateToolPermission(serverId, toolName, descriptor)
        Toast.makeText(this, "Permission for ${toolName} set to ${effective}", Toast.LENGTH_SHORT).show()
        refresh()
    }

    // ------------------------------------------------------------
    // MCP execution history (Phase 8)

    /** Shows the history dialog: filters on top, bounded row list, explicit clear flow. */
    private fun showMcpHistoryDialog() {
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
        }
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val serverSpinner = Spinner(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val statusSpinner = Spinner(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        filterRow.addView(serverSpinner)
        filterRow.addView(statusSpinner)

        val statusText = TextView(this).apply { textSize = 13f }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(320)
            )
        }
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(rows)

        container.addView(filterRow)
        container.addView(statusText)
        container.addView(scroll)

        historyServerFilterId = null
        historyStatusFilter = null
        historyServerSpinner = serverSpinner
        historyStatusSpinner = statusSpinner
        historyRows = rows
        historyStatusText = statusText

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("MCP execution history")
            .setView(container)
            .setPositiveButton("Close", null)
            .setNeutralButton("Clear…", null)
            .create()
        historyDialog = dialog
        dialog.setOnShowListener {
            // Keep the history dialog open behind the clear-confirmation dialog.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { dialog.dismiss() }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { confirmClearMcpHistory() }
        }
        dialog.setOnDismissListener {
            historyDialog = null
            historyRows = null
            historyStatusText = null
            historyServerSpinner = null
            historyStatusSpinner = null
        }
        dialog.show()
        renderHistoryState(McpHistoryViewState.Loading)
        loadMcpHistory()
    }

    /** Reads the shared history store off the main thread, then renders filters + rows. */
    private fun loadMcpHistory() {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { runCatching { mcpHistory.list() } }
            if (historyDialog?.isShowing != true) return@launch
            historyEntries = loaded.getOrElse { emptyList() }
            renderHistoryFilters()
            renderHistoryState(
                McpHistoryUi.viewStateOf(loaded, historyServerFilterId, historyStatusFilter)
            )
        }
    }

    /** Rebuilds the server/status filter spinners from the entries actually present. */
    private fun renderHistoryFilters() {
        historyServerOptions = McpHistoryUi.serverOptions(historyEntries)
        historyStatusOptions = McpHistoryUi.statusOptions(historyEntries)
        val serverLabels = listOf("All servers") + historyServerOptions.map { it.second }
        val statusLabels = listOf("All statuses") + historyStatusOptions.map { McpHistoryUi.statusLabel(it) }
        historyServerSpinner?.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, serverLabels
        )
        historyStatusSpinner?.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, statusLabels
        )
        historyServerSpinner?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selected = if (position <= 0) null else historyServerOptions.getOrNull(position - 1)?.first
                if (selected != historyServerFilterId) {
                    historyServerFilterId = selected
                    renderHistoryFromFilters()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>) {}
        }
        historyStatusSpinner?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selected = if (position <= 0) null else historyStatusOptions.getOrNull(position - 1)
                if (selected != historyStatusFilter) {
                    historyStatusFilter = selected
                    renderHistoryFromFilters()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>) {}
        }
    }

    private fun renderHistoryFromFilters() {
        renderHistoryState(
            McpHistoryUi.viewStateOf(Result.success(historyEntries), historyServerFilterId, historyStatusFilter)
        )
    }

    /** Renders a [McpHistoryViewState] into the dialog's status line and row container. */
    private fun renderHistoryState(state: McpHistoryViewState) {
        val status = historyStatusText ?: return
        val rows = historyRows ?: return
        rows.removeAllViews()
        when (state) {
            is McpHistoryViewState.Loading -> {
                status.text = "Loading history…"
            }
            is McpHistoryViewState.Empty -> {
                status.text = "No MCP tool executions yet. Tools run through your MCP servers will be listed here."
            }
            is McpHistoryViewState.Error -> {
                status.text = "Could not load execution history.\n${state.message}"
            }
            is McpHistoryViewState.Content -> {
                if (state.rows.isEmpty()) {
                    status.text = "No entries match the selected filters."
                    return
                }
                status.text = if (state.hiddenCount > 0) {
                    "Showing the newest ${state.rows.size} of ${state.matchedCount} matching entries."
                } else {
                    "Showing ${state.matchedCount} entr${if (state.matchedCount == 1) "y" else "ies"}."
                }
                for (row in state.rows) rows.addView(buildHistoryRowView(row, densityPx()))
                if (state.hiddenCount > 0) {
                    rows.addView(TextView(this).apply {
                        textSize = 12f
                        setPadding(0, dp8(), 0, dp8())
                        text = "… ${state.hiddenCount} older matching entries not shown."
                    })
                }
            }
        }
    }

    private fun densityPx(): Float = resources.displayMetrics.density

    private fun dp8(): Int = (8 * resources.displayMetrics.density).toInt()

    /**
     * One history row as plain, inert text: no HTML, no auto-linking, no movement method,
     * so untrusted server/tool strings can never render as links or executable instructions.
     * [McpHistoryUi.toRow] has already redacted and bounded every field.
     */
    private fun buildHistoryRowView(row: McpHistoryRowUi, density: Float): TextView =
        TextView(this).apply {
            textSize = 12.5f
            val pad = (8 * density).toInt()
            setPadding(0, pad, 0, pad)
            text = buildString {
                append(row.timeText)
                append(" • ")
                append(row.serverName)
                append('\n')
                append(row.toolName)
                append(" — ")
                append(row.statusLabel)
                append(" • ")
                append(row.durationText)
                append(" • ")
                append(row.permissionText)
                if (row.detailText.isNotBlank()) {
                    append('\n')
                    append(row.detailText)
                }
            }
        }

    /** Two-step clear: this dialog only asks; the next one actually deletes. */
    private fun confirmClearMcpHistory() {
        val count = historyEntries.size
        val message = if (count > 0) {
            "This permanently deletes all $count recorded MCP tool executions on this device, " +
                "including times, tool names and outcomes. This cannot be undone."
        } else {
            "This permanently deletes the recorded MCP execution history on this device. " +
                "This cannot be undone."
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Clear MCP execution history?")
            .setMessage(message)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Clear") { _, _ -> clearMcpHistory() }
            .show()
    }

    private fun clearMcpHistory() {
        lifecycleScope.launch {
            val cleared = withContext(Dispatchers.IO) { runCatching { mcpHistory.clear() } }
            cleared.fold(
                onSuccess = {
                    if (historyDialog?.isShowing == true) {
                        historyServerFilterId = null
                        historyStatusFilter = null
                        renderHistoryState(McpHistoryViewState.Loading)
                        loadMcpHistory()
                    } else {
                        historyEntries = emptyList()
                    }
                    Toast.makeText(this@PluginCenterActivity, "MCP execution history cleared.", Toast.LENGTH_SHORT).show()
                },
                onFailure = { e ->
                    Toast.makeText(
                        this@PluginCenterActivity,
                        "Could not clear history: ${McpHistoryUi.errorState(e).message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            )
        }
    }
}
