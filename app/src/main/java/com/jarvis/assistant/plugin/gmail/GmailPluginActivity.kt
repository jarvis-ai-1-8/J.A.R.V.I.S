package com.jarvis.assistant.plugin.gmail

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jarvis.assistant.databinding.ActivityGmailPluginBinding
import com.jarvis.assistant.plugin.runtime.PluginManager
import com.jarvis.assistant.plugin.runtime.SharedPrefsPluginStateStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GmailPluginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGmailPluginBinding
    private lateinit var pluginManager: PluginManager
    private lateinit var authManager: GmailAuthManager

    private var pollingJob: Job? = null
    private var currentDeviceCode: GoogleDeviceCode? = null
    private var lastDraftId: String? = null
    private var connecting = false
    private var disconnecting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        com.jarvis.assistant.util.ThemeManager.applyTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivityGmailPluginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.jarvis.assistant.util.ThemeManager.applyDynamicBackground(binding.root)

        pluginManager = PluginManager(SharedPrefsPluginStateStore(applicationContext))
        authManager = GmailAuthManager(applicationContext, pluginManager)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnConnect.setOnClickListener { startConnect() }
        binding.btnOpenVerification.setOnClickListener { openVerificationPage() }
        binding.btnCancelAuth.setOnClickListener { cancelAuth() }
        binding.btnDisconnect.setOnClickListener { confirmDisconnect() }
        binding.btnLoadInbox.setOnClickListener { loadInbox() }
        binding.btnLoadUnread.setOnClickListener { loadUnread() }
        binding.btnLoadThreads.setOnClickListener { loadThreads() }
        binding.btnSearch.setOnClickListener { searchEmails() }
        binding.btnComposeDraft.setOnClickListener { showDraftDialog(existingDraftId = null, replyTo = null) }

        binding.etClientId.setText(authManager.getClientId())
        renderState()
        if (authManager.hasToken()) {
            refreshProfile()
        }
    }

    override fun onDestroy() {
        pollingJob?.cancel()
        super.onDestroy()
    }

    private fun renderState(status: String? = null) {
        val connected = authManager.hasToken()
        binding.tvConnectionStatus.text = when {
            connected -> "Connected"
            connecting -> "Connecting..."
            disconnecting -> "Disconnecting..."
            currentDeviceCode != null -> "Awaiting authorization"
            else -> "Disconnected"
        }
        binding.sectionSetup.visibility = if (connected || currentDeviceCode != null) View.GONE else View.VISIBLE
        binding.sectionAwaiting.visibility = if (!connected && currentDeviceCode != null) View.VISIBLE else View.GONE
        binding.sectionConnected.visibility = if (connected && currentDeviceCode == null) View.VISIBLE else View.GONE
        binding.tvOutputTitle.visibility = if (connected) View.VISIBLE else View.GONE
        if (!status.isNullOrBlank()) binding.tvStatusDetail.text = status

        val email = authManager.getStoredEmail()
        val name = authManager.getStoredName()
        binding.tvUserProfile.text = if (connected && !email.isNullOrBlank()) {
            "Signed in as ${name ?: email} ($email)"
        } else ""
    }

    private fun setLoading(loading: Boolean) {
        binding.progress.visibility = if (loading) View.VISIBLE else View.GONE
        binding.btnConnect.isEnabled = !loading
        binding.btnLoadInbox.isEnabled = !loading
        binding.btnLoadThreads.isEnabled = !loading
        binding.btnSearch.isEnabled = !loading
        binding.btnComposeDraft.isEnabled = !loading
        binding.btnDisconnect.isEnabled = !loading
    }

    private fun startConnect() {
        val clientId = binding.etClientId.text?.toString().orEmpty().trim()
        if (clientId.isBlank()) {
            Toast.makeText(this, "Enter your Google OAuth client ID.", Toast.LENGTH_LONG).show()
            return
        }
        authManager.saveClientId(clientId)
        setLoading(true)
        connecting = true
        renderState("Requesting Google device code...")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.startDeviceAuth() }
            setLoading(false)
            val code = result.getOrElse { e ->
                connecting = false
                renderState("Connection failed: ${e.message}")
                Toast.makeText(this@GmailPluginActivity, e.message ?: "Failed to start Google auth.", Toast.LENGTH_LONG).show()
                return@launch
            }
            currentDeviceCode = code
            binding.tvUserCode.text = code.userCode
            binding.tvVerificationUri.text = "Open: ${code.verificationUrl}\nEnter the code above to authorize JARVIS."
            renderState("Waiting for Google authorization. Complete the browser step, then JARVIS will finish automatically.")
            startPolling(code)
        }
    }

    private fun startPolling(code: GoogleDeviceCode) {
        pollingJob?.cancel()
        pollingJob = lifecycleScope.launch {
            setLoading(true)
            val result = withContext(Dispatchers.IO) {
                authManager.pollForAuthorization(code) { /* awaiting */ }
            }
            setLoading(false)
            currentDeviceCode = null
            val user = result.getOrElse { e ->
                renderState("Gmail connection not completed: ${e.message}")
                Toast.makeText(this@GmailPluginActivity, e.message ?: "Google authorization failed.", Toast.LENGTH_LONG).show()
                renderState()
                return@launch
            }
            renderState("Connected to Gmail as ${user.email}.")
            Toast.makeText(this@GmailPluginActivity, "Gmail connected: ${user.email}", Toast.LENGTH_SHORT).show()
            renderState()
            loadInbox()
        }
    }

    private fun openVerificationPage() {
        val uri = currentDeviceCode?.verificationUrl ?: "https://www.google.com/device"
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
        } catch (_: Exception) {
            Toast.makeText(this, "Could not open browser.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun cancelAuth() {
        pollingJob?.cancel()
        pollingJob = null
        currentDeviceCode = null
        renderState("Gmail authorization cancelled.")
        renderState()
    }

    private fun confirmDisconnect() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Disconnect Gmail?")
            .setMessage("This will delete stored Gmail access/refresh tokens from this device and mark the plugin as disconnected.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Disconnect") { _, _ ->
                pollingJob?.cancel()
                currentDeviceCode = null
                disconnecting = true
                renderState("Disconnecting Gmail...")
                authManager.disconnect()
                disconnecting = false
                binding.containerOutput.removeAllViews()
                renderState("Gmail disconnected. Local tokens deleted.")
                Toast.makeText(this, "Gmail disconnected.", Toast.LENGTH_SHORT).show()
                renderState()
            }
            .show()
    }

    private fun refreshProfile() {
        setLoading(true)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.fetchProfile() }
            setLoading(false)
            result.onSuccess { user ->
                renderState("Connected to Gmail as ${user.email}.")
            }.onFailure { e ->
                renderState("Could not refresh Gmail profile: ${e.message}")
            }
        }
    }

    private fun loadInbox() {
        setLoading(true)
        binding.containerOutput.removeAllViews()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.listInbox() }
            setLoading(false)
            val msgs = result.getOrElse { e -> showError(e); return@launch }
            renderState("Loaded ${msgs.size} inbox messages.")
            showMessages(msgs)
        }
    }

    private fun loadUnread() {
        setLoading(true)
        binding.containerOutput.removeAllViews()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.listUnread() }
            setLoading(false)
            val msgs = result.getOrElse { e -> showError(e); return@launch }
            renderState("Loaded ${msgs.size} unread messages.")
            showMessages(msgs)
        }
    }

    private fun loadThreads() {
        setLoading(true)
        binding.containerOutput.removeAllViews()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.listThreads() }
            setLoading(false)
            val threads = result.getOrElse { e -> showError(e); return@launch }
            renderState("Loaded ${threads.size} threads.")
            showThreads(threads)
        }
    }

    private fun searchEmails() {
        val q = binding.etSearch.text?.toString().orEmpty().trim()
        if (q.isBlank()) {
            Toast.makeText(this, "Enter a Gmail search query.", Toast.LENGTH_SHORT).show()
            return
        }
        setLoading(true)
        binding.containerOutput.removeAllViews()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.search(q) }
            setLoading(false)
            val msgs = result.getOrElse { e -> showError(e); return@launch }
            renderState("Found ${msgs.size} messages for query.")
            showMessages(msgs)
        }
    }

    private fun showMessages(messages: List<GmailMessageSummary>) {
        binding.containerOutput.removeAllViews()
        if (messages.isEmpty()) { addText("No messages found."); return }
        for (msg in messages) {
            val card = layoutInflater.inflate(android.R.layout.simple_list_item_2, binding.containerOutput, false)
            val t1 = card.findViewById<TextView>(android.R.id.text1)
            val t2 = card.findViewById<TextView>(android.R.id.text2)
            t1.setTextColor(binding.tvUserProfile.currentTextColor)
            t2.setTextColor(binding.tvConnectionStatus.currentTextColor)
            t1.text = msg.subject.ifBlank { "(no subject)" }
            t2.text = "${msg.from} • ${msg.snippet}"
            card.setOnClickListener { loadMessage(msg.id) }
            binding.containerOutput.addView(card)
        }
    }

    private fun showThreads(threads: List<GmailThreadSummary>) {
        binding.containerOutput.removeAllViews()
        if (threads.isEmpty()) { addText("No threads found."); return }
        for (thread in threads) {
            addText("Thread ${thread.id}: ${thread.snippet}")
        }
    }

    private fun loadMessage(messageId: String) {
        setLoading(true)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.getMessage(messageId) }
            setLoading(false)
            val msg = result.getOrElse { e -> showError(e); return@launch }
            showMessageDetail(msg)
        }
    }

    private fun showMessageDetail(msg: GmailMessageDetail) {
        val body = msg.bodyText.ifBlank { msg.snippet }
        val info = TextView(this).apply {
            text = "From: ${msg.from}\nTo: ${msg.to}\nDate: ${msg.date}\n\n$body"
            setTextColor(binding.tvUserProfile.currentTextColor)
        }
        val more = com.google.android.material.button.MaterialButton(this).apply { text = "More actions" }
        more.setOnClickListener { showMessageActionsDialog(msg) }
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        container.addView(info)
        container.addView(more)
        MaterialAlertDialogBuilder(this)
            .setTitle(msg.subject.ifBlank { "(no subject)" })
            .setView(container)
            .setPositiveButton("Close", null)
            .setNeutralButton("Reply (draft)") { _, _ -> showDraftDialog(existingDraftId = null, replyTo = msg) }
            .setNegativeButton("Create draft") { _, _ -> showDraftDialog(existingDraftId = null, replyTo = null) }
            .show()
    }

    private fun showMessageActionsDialog(msg: GmailMessageDetail) {
        val items = arrayOf("Mark as read", "Mark as unread", "Archive", "Move to inbox", "Forward to...")
        MaterialAlertDialogBuilder(this)
            .setTitle("Message actions for ${msg.id}")
            .setItems(items) { _, which ->
                when (items[which]) {
                    "Mark as read" -> setReadAction(msg.id, true)
                    "Mark as unread" -> setReadAction(msg.id, false)
                    "Archive" -> archiveAction(msg.id)
                    "Move to inbox" -> moveToInboxAction(msg.id)
                    "Forward to..." -> forwardAction(msg.id)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun setReadAction(messageId: String, read: Boolean) {
        setLoading(true)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.setRead(messageId, read) }
            setLoading(false)
            result.onSuccess {
                renderState("Message ${messageId} ${if (read) "marked as read" else "marked as unread"}.")
            }.onFailure { e -> showError(e) }
        }
    }

    private fun archiveAction(messageId: String) {
        setLoading(true)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.archive(messageId) }
            setLoading(false)
            result.onSuccess {
                renderState("Message ${messageId} archived.")
            }.onFailure { e -> showError(e) }
        }
    }

    private fun moveToInboxAction(messageId: String) {
        setLoading(true)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.moveToInbox(messageId) }
            setLoading(false)
            result.onSuccess {
                renderState("Message ${messageId} moved to inbox.")
            }.onFailure { e -> showError(e) }
        }
    }

    private fun forwardAction(messageId: String) {
        val toInput = EditText(this).apply { hint = "Recipient (comma separated)" }
        MaterialAlertDialogBuilder(this)
            .setTitle("Forward message $messageId")
            .setView(toInput)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Forward") { _, _ ->
                val to = toInput.text.toString().trim()
                if (to.isBlank()) {
                    Toast.makeText(this, "Recipient is required.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                setLoading(true)
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) { authManager.forward(messageId, to) }
                    setLoading(false)
                    result.onSuccess {
                        renderState("Message $messageId forwarded to $to.")
                    }.onFailure { e -> showError(e) }
                }
            }
            .show()
    }

    private fun showDraftDialog(existingDraftId: String?, replyTo: GmailMessageDetail?) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        val toInput = EditText(this).apply { hint = "To"; setText(replyTo?.from.orEmpty()) }
        val subjectInput = EditText(this).apply { hint = "Subject"; setText(if (replyTo != null) "Re: ${replyTo.subject}" else "") }
        val bodyInput = EditText(this).apply { hint = "Message"; minLines = 4 }
        val draftIdInput = EditText(this).apply { hint = "Existing draft ID (optional for edit)"; setText(existingDraftId ?: lastDraftId.orEmpty()) }
        container.addView(toInput); container.addView(subjectInput); container.addView(bodyInput); container.addView(draftIdInput)

        MaterialAlertDialogBuilder(this)
            .setTitle(if (existingDraftId == null) "Create / Edit Draft" else "Edit Draft")
            .setView(container)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Save draft") { _, _ ->
                val to = toInput.text.toString().trim()
                val subject = subjectInput.text.toString().trim()
                val body = bodyInput.text.toString()
                val draftId = draftIdInput.text.toString().trim()
                saveDraft(draftId.ifBlank { null }, to, subject, body, replyTo?.threadId, replyTo?.messageId, replyTo?.references)
            }
            .setPositiveButton("Send (confirm)") { _, _ ->
                val to = toInput.text.toString().trim()
                val subject = subjectInput.text.toString().trim()
                val body = bodyInput.text.toString()
                val draftId = draftIdInput.text.toString().trim()
                confirmSendDraftOrMessage(draftId.ifBlank { null }, to, subject, body, replyTo)
            }
            .show()
    }

    private fun saveDraft(draftId: String?, to: String, subject: String, body: String, threadId: String?, inReplyTo: String? = null, references: String? = null) {
        if (to.isBlank()) { Toast.makeText(this, "Recipient is required.", Toast.LENGTH_SHORT).show(); return }
        setLoading(true)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                if (draftId.isNullOrBlank()) authManager.createDraft(to, subject, body, threadId, inReplyTo, references)
                else authManager.updateDraft(draftId, to, subject, body, threadId, inReplyTo, references)
            }
            setLoading(false)
            val draft = result.getOrElse { e -> showError(e); return@launch }
            lastDraftId = draft.id
            renderState("Draft saved (ID: ${draft.id}).")
            Toast.makeText(this@GmailPluginActivity, "Draft saved.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmSendDraftOrMessage(draftId: String?, to: String, subject: String, body: String, replyTo: GmailMessageDetail?) {
        if (to.isBlank()) { Toast.makeText(this, "Recipient is required.", Toast.LENGTH_SHORT).show(); return }
        val actionLabel = if (!draftId.isNullOrBlank()) "send draft $draftId" else "send email"
        MaterialAlertDialogBuilder(this)
            .setTitle("Boss confirmation required")
            .setMessage("Boss, please confirm: do you want JARVIS to $actionLabel to $to?\n\nSubject: $subject\n\nThis action will send the email from your connected Gmail account.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Confirm Send") { _, _ ->
                if (!draftId.isNullOrBlank()) sendDraftConfirmed(draftId) else sendMessageConfirmed(to, subject, body, replyTo)
            }
            .show()
    }

    private fun sendDraftConfirmed(draftId: String) {
        setLoading(true)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { authManager.sendDraft(draftId) }
            setLoading(false)
            val sent = result.getOrElse { e -> showError(e); return@launch }
            renderState("Email sent (message ID: ${sent.id}).")
            Toast.makeText(this@GmailPluginActivity, "Email sent.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun sendMessageConfirmed(to: String, subject: String, body: String, replyTo: GmailMessageDetail?) {
        setLoading(true)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                authManager.sendMessage(
                    to = to,
                    subject = subject,
                    body = body,
                    threadId = replyTo?.threadId,
                    inReplyTo = replyTo?.messageId,
                    references = replyTo?.references
                )
            }
            setLoading(false)
            val sent = result.getOrElse { e -> showError(e); return@launch }
            renderState("Email sent (message ID: ${sent.id}).")
            Toast.makeText(this@GmailPluginActivity, "Email sent.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showError(e: Throwable) {
        renderState("Gmail error: ${e.message}")
        Toast.makeText(this, e.message ?: "Gmail request failed.", Toast.LENGTH_LONG).show()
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
