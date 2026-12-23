package com.jarvis.assistant.plugin.github

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jarvis.assistant.databinding.ActivityGithubPluginBinding
import com.jarvis.assistant.plugin.runtime.PluginManager
import com.jarvis.assistant.plugin.runtime.SharedPrefsPluginStateStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GitHubPluginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGithubPluginBinding
    private lateinit var pluginManager: PluginManager
    private lateinit var authManager: GitHubAuthManager

    private var pollingJob: Job? = null
    private var currentDeviceCode: GitHubDeviceCode? = null
    private var busy = false
    private var advancedVisible = false
    private var statusMessage: String = GitHubAuthUiStateFactory.DEFAULT_DISCONNECTED_MESSAGE

    override fun onCreate(savedInstanceState: Bundle?) {
        com.jarvis.assistant.util.ThemeManager.applyTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivityGithubPluginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.jarvis.assistant.util.ThemeManager.applyDynamicBackground(binding.root)

        pluginManager = PluginManager(SharedPrefsPluginStateStore(applicationContext))
        authManager = GitHubAuthManager(applicationContext, pluginManager)
        // A pending code from a previous process cannot be resumed by this screen.
        if (!authManager.hasToken() && authManager.hasPendingAuthorization()) {
            authManager.cancelAuthorization()
        }

        binding.btnBack.setOnClickListener { finish() }
        binding.btnConnect.setOnClickListener { startConnect() }
        binding.btnAdvanced.setOnClickListener {
            advancedVisible = !advancedVisible
            renderState()
        }
        binding.btnCopyCode.setOnClickListener { copyUserCode() }
        binding.btnOpenVerification.setOnClickListener { openVerificationPage() }
        binding.btnCancelAuth.setOnClickListener { cancelAuth() }
        binding.btnDisconnect.setOnClickListener { confirmDisconnect() }
        binding.btnLoadRepos.setOnClickListener { loadRepos() }

        val hasConfiguredId = authManager.hasConfiguredClientId()
        binding.etClientId.isEnabled = !hasConfiguredId
        if (hasConfiguredId) {
            binding.etClientId.setText("")
            binding.etClientId.hint = "App-configured public client ID is active"
        } else {
            binding.etClientId.setText(authManager.getManualClientId())
            binding.etClientId.hint = "Enter public GitHub OAuth App client ID"
        }
        binding.tvClientIdHelp.text = if (hasConfiguredId) {
            "An app-configured public client ID is active. Manual fallback is only used when no app-configured ID is available. Never enter a client secret."
        } else {
            "No app-configured client ID was found. Enter a public GitHub OAuth App client ID. Never enter a client secret here."
        }

        renderState()
        refreshCliRuntimeStatus()
        if (authManager.hasToken()) {
            refreshProfile()
        }
    }

    private fun refreshCliRuntimeStatus() {
        lifecycleScope.launch {
            val info = withContext(Dispatchers.IO) {
                BundledGitHubCliRuntime(applicationContext).resolve()
            }
            binding.tvCliRuntimeStatus.text = if (info.available) {
                "GitHub CLI runtime: ready (v${info.version}, ${info.abi})."
            } else {
                "GitHub CLI runtime unavailable: ${info.error ?: "not compatible with this device"}"
            }
        }
    }

    override fun onDestroy() {
        pollingJob?.cancel()
        pollingJob = null
        if (currentDeviceCode != null || !authManager.hasToken()) {
            authManager.cancelAuthorization()
        }
        currentDeviceCode = null
        super.onDestroy()
    }

    private fun renderState(newStatus: String? = null) {
        if (!newStatus.isNullOrBlank()) {
            statusMessage = newStatus
        }
        val ui = GitHubAuthUiStateFactory.create(
            connected = authManager.hasToken(),
            pendingCode = currentDeviceCode,
            storedLogin = authManager.getStoredUserLogin(),
            storedName = authManager.getStoredUserName(),
            statusMessage = statusMessage
        )

        binding.tvConnectionStatus.text = ui.statusLabel
        binding.tvStatusDetail.text = ui.statusMessage

        binding.sectionContinue.visibility = if (ui.showContinue) View.VISIBLE else View.GONE
        binding.btnAdvanced.visibility = if (ui.showContinue) View.VISIBLE else View.GONE
        binding.btnAdvanced.text = if (advancedVisible) {
            "Hide advanced client ID settings"
        } else {
            "Advanced client ID settings"
        }
        binding.sectionSetup.visibility =
            if (ui.showContinue && advancedVisible) View.VISIBLE else View.GONE

        binding.sectionAwaiting.visibility = if (ui.showAwaiting) View.VISIBLE else View.GONE
        binding.tvUserCode.text = ui.userCode.orEmpty()
        binding.tvVerificationUri.text = if (ui.showAwaiting) {
            "Open ${ui.verificationUri ?: GitHubVerificationUrlValidator.DEFAULT_VERIFICATION_URI} and enter this one-time code."
        } else {
            ""
        }

        binding.sectionConnected.visibility = if (ui.showConnected) View.VISIBLE else View.GONE
        binding.tvUserProfile.text = ui.accountTitle.orEmpty()
        binding.tvAccountDetails.text = ui.accountDetails.orEmpty()

        binding.btnConnect.isEnabled = !busy && ui.showContinue
        binding.btnAdvanced.isEnabled = !busy && ui.showContinue
        binding.btnCopyCode.isEnabled = !busy && ui.copyCodeEnabled
        binding.btnOpenVerification.isEnabled = !busy && ui.openBrowserEnabled
        binding.btnCancelAuth.isEnabled = ui.showAwaiting
        binding.btnLoadRepos.isEnabled = !busy && ui.showConnected
        binding.btnDisconnect.isEnabled = !busy && ui.showConnected

        val waiting = ui.showAwaiting && pollingJob?.isActive == true
        binding.progress.visibility = if (busy || waiting) View.VISIBLE else View.GONE
        binding.tvOutputTitle.visibility = if (ui.showConnected) View.VISIBLE else View.GONE
    }

    private fun startConnect() {
        if (!authManager.hasConfiguredClientId()) {
            val manualInput = binding.etClientId.text?.toString().orEmpty()
            val normalizedManual = GitHubClientIdValidator.normalize(manualInput)
            if (normalizedManual.isNotEmpty()) {
                val manualError = GitHubClientIdValidator.validationError(normalizedManual)
                if (manualError != null || !authManager.saveClientId(normalizedManual)) {
                    advancedVisible = true
                    val message = manualError ?: "GitHub client ID is invalid."
                    renderState("Could not continue: $message")
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                    return
                }
            } else {
                authManager.clearManualClientId()
            }
        }

        val effectiveClientId = authManager.getClientId()
        val clientError = GitHubClientIdValidator.validationError(effectiveClientId)
        if (clientError != null) {
            advancedVisible = true
            renderState("Could not continue: $clientError")
            Toast.makeText(this, clientError, Toast.LENGTH_LONG).show()
            return
        }

        advancedVisible = false
        busy = true
        statusMessage = "Requesting a one-time code from GitHub…"
        renderState()

        lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { authManager.startDeviceAuth() }
            } catch (e: CancellationException) {
                // The request may have completed while the screen was leaving; clear its pending state.
                authManager.cancelAuthorization()
                throw e
            }
            busy = false
            val code = result.getOrElse { e ->
                currentDeviceCode = null
                val message = safeErrorMessage(e, "Failed to start GitHub sign-in.")
                statusMessage = "Could not start GitHub sign-in: $message"
                renderState()
                Toast.makeText(this@GitHubPluginActivity, message, Toast.LENGTH_LONG).show()
                return@launch
            }
            currentDeviceCode = code
            statusMessage = GitHubAuthUiStateFactory.AWAITING_MESSAGE
            renderState()
            startPolling(code)
        }
    }

    private fun startPolling(code: GitHubDeviceCode) {
        pollingJob?.cancel()
        pollingJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                authManager.pollForAuthorization(code) {
                    // Pending: the awaiting UI and progress indicator are already visible.
                }
            }
            currentDeviceCode = null
            pollingJob = null
            result.onSuccess { user ->
                statusMessage = "Connected to GitHub as @${user.login}."
                renderState()
                Toast.makeText(this@GitHubPluginActivity, "GitHub connected as @${user.login}", Toast.LENGTH_SHORT).show()
                loadRepos()
            }.onFailure { e ->
                val message = safeErrorMessage(e, "GitHub authorization failed.")
                statusMessage = "GitHub connection not completed: $message"
                renderState()
                Toast.makeText(this@GitHubPluginActivity, message, Toast.LENGTH_LONG).show()
            }
        }
        renderState()
    }

    private fun copyUserCode() {
        val code = currentDeviceCode?.userCode?.trim().orEmpty()
        if (code.isEmpty()) return
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("GitHub one-time code", code))
        Toast.makeText(this, "One-time code copied.", Toast.LENGTH_SHORT).show()
    }

    private fun openVerificationPage() {
        val url = GitHubVerificationUrlValidator.sanitize(currentDeviceCode?.verificationUri)
        val uri = Uri.parse(url)
        try {
            // Device flow keeps the browser external: no redirect activity or deep-link callback.
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            Toast.makeText(this, "Could not open browser.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun cancelAuth() {
        pollingJob?.cancel()
        pollingJob = null
        currentDeviceCode = null
        authManager.cancelAuthorization()
        statusMessage = "GitHub authorization cancelled. No account was connected."
        renderState()
    }

    private fun confirmDisconnect() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Disconnect GitHub?")
            .setMessage("This will delete the stored GitHub access token from this device, clear pending sign-in state, and mark the plugin as disconnected.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Disconnect") { _, _ ->
                pollingJob?.cancel()
                pollingJob = null
                currentDeviceCode = null
                authManager.disconnect()
                binding.containerOutput.removeAllViews()
                advancedVisible = false
                statusMessage = "GitHub disconnected. Local token deleted."
                renderState()
                Toast.makeText(this, "GitHub disconnected.", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun refreshProfile() {
        busy = true
        renderState()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.fetchProfile() }
            busy = false
            result.onSuccess { user ->
                statusMessage = "Connected to GitHub as @${user.login}."
                renderState()
            }.onFailure { e ->
                val message = safeErrorMessage(e, "Could not refresh GitHub profile.")
                statusMessage = "Could not refresh GitHub profile: $message"
                renderState()
            }
        }
    }

    private fun loadRepos() {
        if (!authManager.hasToken()) {
            statusMessage = "Connect GitHub first."
            renderState()
            return
        }
        busy = true
        binding.containerOutput.removeAllViews()
        renderState()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.listRepos() }
            busy = false
            val repos = result.getOrElse { e ->
                val message = safeErrorMessage(e, "Failed to load repositories.")
                statusMessage = "Failed to load repositories: $message"
                renderState()
                Toast.makeText(this@GitHubPluginActivity, message, Toast.LENGTH_LONG).show()
                return@launch
            }
            statusMessage = "Connected to GitHub. Loaded ${repos.size} repositories."
            renderState()
            showRepos(repos)
        }
    }

    private fun showRepos(repos: List<GitHubRepo>) {
        binding.containerOutput.removeAllViews()
        if (repos.isEmpty()) {
            addText("No repositories found for this account.")
            return
        }
        for (repo in repos) {
            val card = layoutInflater.inflate(android.R.layout.simple_list_item_2, binding.containerOutput, false)
            val t1 = card.findViewById<TextView>(android.R.id.text1)
            val t2 = card.findViewById<TextView>(android.R.id.text2)
            t1.setTextColor(binding.tvUserProfile.currentTextColor)
            t2.setTextColor(binding.tvConnectionStatus.currentTextColor)
            t1.text = repo.fullName + if (repo.privateRepo) " (private)" else ""
            t2.text = repo.description ?: "(no description)"
            card.setOnClickListener { showRepoDetails(repo) }
            binding.containerOutput.addView(card)
        }
    }

    private fun showRepoDetails(repo: GitHubRepo) {
        val owner = repo.fullName.substringBefore('/')
        val name = repo.fullName.substringAfter('/', repo.name)
        MaterialAlertDialogBuilder(this)
            .setTitle(repo.fullName)
            .setMessage(
                "Default branch: ${repo.defaultBranch ?: "unknown"}\n" +
                    "Private: ${repo.privateRepo}\n" +
                    "URL: ${repo.htmlUrl}\n\n" +
                    "Choose what to load:"
            )
            .setPositiveButton("Issues") { _, _ -> loadIssues(owner, name) }
            .setNeutralButton("Branches") { _, _ -> loadBranches(owner, name) }
            .setNegativeButton("Commits") { _, _ -> loadCommits(owner, name) }
            .show()
    }

    private fun loadBranches(owner: String, repo: String) {
        busy = true
        renderState()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.listBranches(owner, repo) }
            busy = false
            val items = result.getOrElse { e -> showError(e); return@launch }
            renderState("Loaded ${items.size} branches for $owner/$repo.")
            binding.containerOutput.removeAllViews()
            addText("Branches for $owner/$repo")
            for (b in items) addText("• ${b.name}${if (b.protected) " (protected)" else ""}")
            if (items.isEmpty()) addText("No branches found.")
        }
    }

    private fun loadCommits(owner: String, repo: String) {
        busy = true
        renderState()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.listCommits(owner, repo) }
            busy = false
            val items = result.getOrElse { e -> showError(e); return@launch }
            renderState("Loaded ${items.size} recent commits for $owner/$repo.")
            binding.containerOutput.removeAllViews()
            addText("Recent commits for $owner/$repo")
            for (c in items) addText("• ${c.sha.take(7)} ${c.message} (${c.authorName ?: "unknown"})")
            if (items.isEmpty()) addText("No commits found.")
        }
    }

    private fun loadIssues(owner: String, repo: String) {
        busy = true
        renderState()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.listIssues(owner, repo) }
            busy = false
            val items = result.getOrElse { e -> showError(e); return@launch }
            renderState("Loaded ${items.size} open issues for $owner/$repo.")
            binding.containerOutput.removeAllViews()
            addText("Open issues for $owner/$repo")
            for (i in items) addText("• #${i.number} ${i.title} [${i.state}]")
            if (items.isEmpty()) addText("No open issues found.")
        }
    }

    private fun showError(e: Throwable) {
        val message = safeErrorMessage(e, "GitHub request failed.")
        renderState("GitHub error: $message")
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun safeErrorMessage(e: Throwable, fallback: String): String {
        return e.message?.takeIf { it.isNotBlank() } ?: fallback
    }

    private fun addText(text: String) {
        val tv = TextView(this)
        tv.text = text
        tv.setTextColor(binding.tvUserProfile.currentTextColor)
        tv.textSize = 14f
        tv.setPadding(0, 8, 0, 8)
        binding.containerOutput.addView(tv)
    }
}
