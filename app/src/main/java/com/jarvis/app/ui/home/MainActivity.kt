package com.jarvis.app.ui.home

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.jarvis.app.R
import com.jarvis.app.background.JarvisConversationService
import com.jarvis.app.data.model.ConversationState
import com.jarvis.app.databinding.ActivityMainBinding
import com.jarvis.app.ui.chat.ChatFragment
import com.jarvis.app.ui.settings.SettingsFragment
import com.jarvis.app.util.PermissionHelper
import com.jarvis.app.util.ThemeManager
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    companion object {
        const val TAB_HOME = 0
        const val TAB_CHAT = 1
        const val TAB_SETTINGS = 2
        const val TAB_UPDATES = 3
    }

    private lateinit var binding: ActivityMainBinding
    val viewModel: MainViewModel by viewModels()
    private var activeSnackbar: Snackbar? = null

    private var currentTab = TAB_HOME
    private val homeFragment by lazy { HomeFragment() }
    private val chatFragment by lazy { ChatFragment() }
    private val settingsFragment by lazy { SettingsFragment() }
    private val updatesFragment by lazy { UpdatesFragment() }

    private val requestAudioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            checkPermissionsAndStart()
        } else {
            Toast.makeText(
                this,
                "Microphone permission is required for voice conversation.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            checkPermissionsAndStart()
        } else {
            Toast.makeText(
                this,
                "Notification permission is required to run in the background.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val mediaProjectionManager by lazy {
        getSystemService(MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
    }

    val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            try {
                if (!JarvisConversationService.isSessionOn.value || JarvisConversationService.connectionStatus.value != "LIVE") {
                    Toast.makeText(this, "Start Jarvis and wait for LIVE before sharing your screen.", Toast.LENGTH_LONG).show()
                    return@registerForActivityResult
                }
                if (!JarvisConversationService.elevateToMediaProjection()) {
                    Toast.makeText(this, "Could not start Android's screen-capture service.", Toast.LENGTH_LONG).show()
                    return@registerForActivityResult
                }
                val projection = mediaProjectionManager.getMediaProjection(result.resultCode, result.data!!)
                val metrics = android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getRealMetrics(metrics)
                val started = JarvisConversationService.startScreenCapture(projection, metrics)
                if (!started) {
                    JarvisConversationService.demoteFromMediaProjection()
                    Toast.makeText(this, "Android did not start screen capture. Please try again.", Toast.LENGTH_LONG).show()
                    return@registerForActivityResult
                }
                Toast.makeText(this, "Checking screen capture…", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    delay(2500L)
                    val captureManager = com.jarvis.app.vision.ScreenCaptureManager.getInstance()
                    if (!captureManager.isSharing.value) return@launch
                    if (captureManager.hasReceivedFrame.value) {
                        Toast.makeText(this@MainActivity, "Screen sharing is live. Jarvis is receiving screen frames.", Toast.LENGTH_LONG).show()
                    } else {
                        JarvisConversationService.stopScreenCapture()
                        Toast.makeText(this@MainActivity, "No screen frames arrived, so sharing was stopped. Please try again.", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("MainActivity", "Error starting MediaProjection: ${e.message}", e)
                JarvisConversationService.demoteFromMediaProjection()
                Toast.makeText(this, "Screen capture failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        } else {
            Toast.makeText(this, "Screen capture permission denied.", Toast.LENGTH_SHORT).show()
        }
    }

    private var appliedThemeKey: String = ""
    private var appliedCustomHex: String = ""

    fun toggleScreenShare() {
        if (com.jarvis.app.vision.ScreenCaptureManager.getInstance().isSharing.value) {
            JarvisConversationService.stopScreenCapture()
            Toast.makeText(this, "Screen sharing stopped.", Toast.LENGTH_SHORT).show()
        } else {
            if (!JarvisConversationService.isSessionOn.value || JarvisConversationService.connectionStatus.value != "LIVE") {
                Toast.makeText(this, "Start Jarvis and wait for LIVE before sharing your screen.", Toast.LENGTH_LONG).show()
                return
            }
            try {
                val intent = mediaProjectionManager.createScreenCaptureIntent()
                screenCaptureLauncher.launch(intent)
            } catch (e: Exception) {
                Toast.makeText(this, "Unable to start screen capture: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val prefs = com.jarvis.app.JarvisApp.instance.preferences
        val theme = prefs.appTheme
        val custom = prefs.customThemeColor
        when (theme) {
            "light" -> setTheme(R.style.Theme_JarvisAssistant_Light)
            "red" -> setTheme(R.style.Theme_JarvisAssistant_Red)
            "sunset" -> setTheme(R.style.Theme_JarvisAssistant_Sunset)
            "custom" -> {
                if (custom.isNotBlank() && custom.startsWith("#") && custom.length >= 7) {
                    setTheme(R.style.Theme_JarvisAssistant_CustomDark)
                } else {
                    setTheme(R.style.Theme_JarvisAssistant_Dark)
                }
            }
            else -> setTheme(R.style.Theme_JarvisAssistant_Dark)
        }
        appliedThemeKey = theme
        appliedCustomHex = custom
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ThemeManager.applyDynamicBackground(binding.rootMainLayout)

        setupBottomNavigation()
        setupBackPress()
        observeViewModel()
        checkPermissionsAndStart()
        initAIBrain()

        if (savedInstanceState == null) {
            selectTab(TAB_HOME)
        }
    }

    override fun onResume() {
        super.onResume()
        val prefs = com.jarvis.app.JarvisApp.instance.preferences
        val theme = prefs.appTheme
        val custom = prefs.customThemeColor
        if (theme != appliedThemeKey || custom != appliedCustomHex) {
            appliedThemeKey = theme
            appliedCustomHex = custom
            recreate()
            return
        }
        ThemeManager.applyDynamicBackground(binding.rootMainLayout)
    }

    private fun setupBottomNavigation() {
        binding.tabHome.setOnClickListener { selectTab(TAB_HOME) }
        binding.tabChat.setOnClickListener { selectTab(TAB_CHAT) }
        binding.tabMic.setOnClickListener { handleMicOrOrbClick() }
        binding.tabSettings.setOnClickListener { selectTab(TAB_SETTINGS) }
        binding.tabUpdates.setOnClickListener { selectTab(TAB_UPDATES) }
    }

    fun selectTab(tab: Int) {
        if (currentTab == tab && tab != TAB_HOME) return
        currentTab = tab
        val fragment: Fragment = when (tab) {
            TAB_CHAT -> chatFragment
            TAB_SETTINGS -> settingsFragment
            TAB_UPDATES -> updatesFragment
            else -> homeFragment
        }
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .commitAllowingStateLoss()
        updateBottomNav(tab)
    }

    private fun updateBottomNav(selected: Int) {
        val tvAccent = android.util.TypedValue()
        theme.resolveAttribute(R.attr.themeAccent, tvAccent, true)
        val accentColor = if (tvAccent.data != 0) tvAccent.data else ContextCompat.getColor(this, R.color.accent_sapphire)
        val tvMuted = android.util.TypedValue()
        theme.resolveAttribute(R.attr.themeTextMuted, tvMuted, true)
        val mutedColor = if (tvMuted.data != 0) tvMuted.data else ContextCompat.getColor(this, R.color.text_subtle)
        val tvPrimary = android.util.TypedValue()
        theme.resolveAttribute(R.attr.themeTextPrimary, tvPrimary, true)
        val primaryColor = if (tvPrimary.data != 0) tvPrimary.data else ContextCompat.getColor(this, android.R.color.white)

        listOf(
            Triple(binding.pillTabHome, binding.ivTabHome, binding.tvTabHome),
            Triple(binding.pillTabChat, binding.ivTabChat, binding.tvTabChat),
            Triple(binding.pillTabUpdates, binding.ivTabUpdates, binding.tvTabUpdates),
            Triple(binding.pillTabSettings, binding.ivTabSettings, binding.tvTabSettings)
        ).forEach { (pill, icon, text) ->
            pill.setBackgroundResource(0)
            icon.imageTintList = ColorStateList.valueOf(mutedColor)
            text.setTextColor(mutedColor)
        }

        when (selected) {
            TAB_HOME -> {
                binding.pillTabHome.setBackgroundResource(R.drawable.bg_dock_item_active)
                binding.ivTabHome.imageTintList = ColorStateList.valueOf(primaryColor)
                binding.tvTabHome.setTextColor(primaryColor)
            }
            TAB_CHAT -> {
                binding.pillTabChat.setBackgroundResource(R.drawable.bg_dock_item_active)
                binding.ivTabChat.imageTintList = ColorStateList.valueOf(primaryColor)
                binding.tvTabChat.setTextColor(primaryColor)
            }
            TAB_UPDATES -> {
                binding.pillTabUpdates.setBackgroundResource(R.drawable.bg_dock_item_active)
                binding.ivTabUpdates.imageTintList = ColorStateList.valueOf(primaryColor)
                binding.tvTabUpdates.setTextColor(primaryColor)
            }
            TAB_SETTINGS -> {
                binding.pillTabSettings.setBackgroundResource(R.drawable.bg_dock_item_active)
                binding.ivTabSettings.imageTintList = ColorStateList.valueOf(primaryColor)
                binding.tvTabSettings.setTextColor(primaryColor)
            }
        }
    }

    fun handleMicOrOrbClick() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                return
            }
        }
        val serviceIntent = Intent(this, JarvisConversationService::class.java)
        if (!JarvisConversationService.isServiceRunning()) {
            ContextCompat.startForegroundService(this, serviceIntent)
            Toast.makeText(this, "Starting JARVIS...", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                delay(800)
                viewModel.toggleSession()
            }
        } else {
            viewModel.toggleSession()
        }
    }

    fun handleHoldMicOrOrb() {
        binding.tabMic.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        if (JarvisConversationService.isSessionOn.value) {
            viewModel.turnOffSession()
        } else {
            checkPermissionsAndStart()
        }
    }

    fun handleTurnOff() {
        handleHoldMicOrOrb()
    }

    fun handlePowerClick() {
        handleHoldMicOrOrb()
    }

    private fun checkPermissionsAndStart() {
        val missing = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isNotEmpty()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && missing.contains(Manifest.permission.POST_NOTIFICATIONS)) {
                requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (missing.contains(Manifest.permission.RECORD_AUDIO)) {
                requestAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
            return
        }
    }

    private fun setupBackPress() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentTab != TAB_HOME) {
                    selectTab(TAB_HOME)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(viewModel.isMicMuted, viewModel.conversationState, viewModel.isSessionOn) { isMuted, state, isOn ->
                        Triple(isMuted, state, isOn)
                    }.collect { (isMuted, state, isOn) ->
                        if (!isOn) {
                            binding.ivTabMic.setImageResource(R.drawable.ic_mic_jarvis)
                            binding.ivTabMic.imageTintList = ColorStateList.valueOf(android.graphics.Color.parseColor("#94A3B8"))
                            binding.pillTabMic.setBackgroundResource(R.drawable.bg_dock_mic_off)
                            binding.pillTabMic.animate().cancel()
                            binding.pillTabMic.alpha = 0.85f
                            binding.pillTabMic.scaleX = 1f
                            binding.pillTabMic.scaleY = 1f
                        } else if (isMuted) {
                            binding.ivTabMic.setImageResource(R.drawable.ic_mic_mute_jarvis)
                            binding.ivTabMic.imageTintList = ColorStateList.valueOf(android.graphics.Color.WHITE)
                            binding.pillTabMic.setBackgroundResource(R.drawable.bg_dock_mic_muted)
                            binding.pillTabMic.animate().cancel()
                            binding.pillTabMic.alpha = 1f
                            binding.pillTabMic.scaleX = 1f
                            binding.pillTabMic.scaleY = 1f
                        } else {
                            binding.ivTabMic.setImageResource(R.drawable.ic_mic_jarvis)
                            binding.ivTabMic.imageTintList = ColorStateList.valueOf(android.graphics.Color.WHITE)
                            binding.pillTabMic.setBackgroundResource(R.drawable.bg_dock_mic_highlight)
                            binding.pillTabMic.alpha = 1f
                            if (state == ConversationState.LISTENING || state == ConversationState.SPEAKING) {
                                binding.pillTabMic.animate()
                                    .scaleX(1.08f)
                                    .scaleY(1.08f)
                                    .setDuration(300)
                                    .start()
                            } else {
                                binding.pillTabMic.animate().cancel()
                                binding.pillTabMic.scaleX = 1f
                                binding.pillTabMic.scaleY = 1f
                            }
                        }
                    }
                }

                launch {
                    viewModel.eventFlow.collect { message ->
                        activeSnackbar?.dismiss()
                        activeSnackbar = Snackbar.make(binding.rootMainLayout, message, Snackbar.LENGTH_SHORT).apply {
                            setAnchorView(binding.bottomDock)
                            show()
                        }
                    }
                }
            }
        }
    }

    private fun initAIBrain() {
        try {
            val brain = com.jarvis.app.brain.BrainManager(this)
            brain.ask("JARVIS AI Brain Activated - Ready for queries") { response ->
                android.util.Log.d("JARVIS_BRAIN", "Brain response: ${response.answer}")
            }
        } catch (e: Exception) {
            android.util.Log.d("JARVIS_BRAIN", "Brain init skipped: ${e.message}")
        }
    }
}
