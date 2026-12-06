package dev.taskai

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.Settings
import android.speech.RecognizerIntent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import java.util.Locale
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity(), BridgeHostCallbacks {
    companion object {
        internal const val OPEN_SPOKEN_REMINDER = "dev.taskai.OPEN_SPOKEN_REMINDER"
        internal const val OPEN_ISLAND = "dev.taskai.OPEN_ISLAND"
    }

    internal lateinit var vm: AssistantVM
    internal lateinit var webView: WebView
    internal lateinit var webBridge: TaskWebBridge
    private lateinit var rootContainer: FrameLayout

    override val defaultViewModelProviderFactory: ViewModelProvider.Factory
        get() = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(AssistantVM::class.java)) {
                    return AssistantVM(application) as T
                }
                return super.create(modelClass)
            }
        }

    private val backPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (::webBridge.isInitialized) {
                webBridge.handleBackPressed { finish() }
            } else {
                finish()
            }
        }
    }

    private val imagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            vm.addSelectedPhotos(uris)
        }
    }

    private val datesheetPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            vm.readSheet(uri)
        }
    }

    private val chatImportPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            vm.importPersonalDataset(uri)
        }
    }

    private val ggufPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null && ::webBridge.isInitialized) {
            webBridge.onCustomGgufSelected(uri)
        }
    }

    private val localVoicePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null && ::webBridge.isInitialized) {
            webBridge.onLocalVoiceSelected(uri)
        }
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (::webBridge.isInitialized) {
            webBridge.onMicPermissionResult(granted)
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (::webBridge.isInitialized) {
            webBridge.onNotificationPermissionResult(granted)
        } else if (granted) {
            RestoreWorker.enqueue(this)
        }
    }

    private val dictationLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
            if (!spoken.isNullOrBlank() && ::webBridge.isInitialized) {
                webBridge.handleDictationResult(spoken)
            }
        }
    }

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (::webBridge.isInitialized) {
            webBridge.onOverlayPermissionResult()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        onBackPressedDispatcher.addCallback(this, backPressedCallback)

        vm = ViewModelProvider(this)[AssistantVM::class.java]
        GuardianManager.hydrate(this)
        lifecycleScope.launch {
            Alerts.syncActiveProactiveAlert(applicationContext as TaskApp)
        }

        rootContainer = FrameLayout(this).apply {
            id = View.generateViewId()
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.TRANSPARENT)
        }

        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        rootContainer.addView(webView)
        setContentView(rootContainer)

        webBridge = TaskWebBridge(
            context = this,
            vm = vm,
            scope = lifecycleScope,
            hostCallbacks = this,
        )

        setupSystemBarsSync()
        setupInsetsForwarding()
        setupTranscriptObserver()

        webBridge.attach(webView)
        webBridge.loadEntryUrl()

        handleActionIntent(intent, handleShare = savedInstanceState == null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleActionIntent(intent, handleShare = true)
    }

    override fun onResume() {
        super.onResume()
        if (NotificationManagerCompat.from(this).areNotificationsEnabled()) {
            RestoreWorker.enqueue(this)
        }
        consumePendingIslandTranscript()
        if (::webBridge.isInitialized) {
            webBridge.refreshState()
        }
    }

    override fun onDestroy() {
        if (::webBridge.isInitialized) {
            webBridge.detach()
            webBridge.release()
        }
        if (::webView.isInitialized) {
            if (::rootContainer.isInitialized) {
                rootContainer.removeView(webView)
            }
            runCatching {
                webView.stopLoading()
                webView.removeJavascriptInterface("TaskAiNative")
                webView.destroy()
            }
        }
        super.onDestroy()
    }

    private fun setupSystemBarsSync() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.night.collect { night ->
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    controller.isAppearanceLightStatusBars = !night
                    controller.isAppearanceLightNavigationBars = !night
                    rootContainer.setBackgroundColor(
                        if (night) Color.parseColor("#000000") else Color.parseColor("#EEF3FA")
                    )
                }
            }
        }
    }

    private fun setupInsetsForwarding() {
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { _, windowInsets ->
            val density = resources.displayMetrics.density.coerceAtLeast(1f)
            val safeInsets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val imeInsets = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            webBridge.updateInsets(
                topDp = safeInsets.top / density,
                bottomDp = safeInsets.bottom / density,
                leftDp = safeInsets.left / density,
                rightDp = safeInsets.right / density,
                imeBottomDp = imeInsets.bottom / density,
                animatorsEnabled = ValueAnimator.areAnimatorsEnabled(),
            )
            windowInsets
        }
        ViewCompat.requestApplyInsets(rootContainer)
    }

    private fun setupTranscriptObserver() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                IslandTranscript.pending.collect { transcript ->
                    if (!transcript.isNullOrBlank()) {
                        webBridge.handleIslandTranscript(transcript)
                        IslandTranscript.pending.value = null
                    }
                }
            }
        }
    }

    private fun consumePendingIslandTranscript() {
        val pending = IslandTranscript.pending.value
        if (!pending.isNullOrBlank() && ::webBridge.isInitialized) {
            webBridge.handleIslandTranscript(pending)
            IslandTranscript.pending.value = null
        }
    }

    private fun handleActionIntent(intent: Intent?, handleShare: Boolean) {
        intent ?: return
        when (intent.action) {
            OPEN_ISLAND -> webBridge.requestOpenVoiceStudio()
            OPEN_SPOKEN_REMINDER -> {
                intent.getLongExtra("spoken_id", -1L)
                    .takeIf { it >= 0L }
                    ?.let(webBridge::requestOpenSpokenReminder)
            }
        }
        if (handleShare) {
            handleIncomingShare(intent)
        }
    }

    private fun handleIncomingShare(intent: Intent) {
        when (intent.action) {
            Intent.ACTION_SEND -> {
                if (intent.type == "text/plain") {
                    intent.getStringExtra(Intent.EXTRA_TEXT)?.take(12000)?.let {
                        vm.captureSharedText(it)
                    }
                } else if (intent.type?.startsWith("image/") == true) {
                    @Suppress("DEPRECATION")
                    val uri = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM)
                    }
                    if (uri != null) {
                        vm.scanSharedImages(listOf(uri))
                    }
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                if (intent.type?.startsWith("image/") == true) {
                    @Suppress("DEPRECATION")
                    val uris = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                    }
                    if (!uris.isNullOrEmpty()) {
                        vm.scanSharedImages(uris.take(5))
                    }
                }
            }
        }
    }

    // --- BridgeHostCallbacks ---

    override fun exitApp() {
        finish()
    }

    override fun setCanGoBack(canGoBack: Boolean) {
        backPressedCallback.isEnabled = canGoBack
    }

    override fun pickImages() {
        if ((5 - vm.selectedPhotos.value.size) <= 0) {
            vm.notice.value = "You can analyze up to five images at once."
            return
        }
        imagePickerLauncher.launch(arrayOf("image/*"))
    }

    override fun pickDatesheetFile() {
        datesheetPickerLauncher.launch(arrayOf("application/pdf", "image/*", "text/plain", "text/*"))
    }

    override fun importChatFile() {
        chatImportPickerLauncher.launch(arrayOf("application/json", "text/plain", "application/zip", "text/*", "*/*"))
    }

    override fun importCustomGguf() {
        ggufPickerLauncher.launch(arrayOf("*/*"))
    }

    override fun importLocalVoice() {
        localVoicePickerLauncher.launch(
            arrayOf(
                "application/zip",
                "application/x-bzip2",
                "application/x-tar",
                "application/octet-stream",
                "*/*",
            )
        )
    }

    override fun launchSystemDictation() {
        try {
            dictationLauncher.launch(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale("en", "IN").toLanguageTag())
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Task AI")
            )
        } catch (_: ActivityNotFoundException) {
            vm.notice.value = "No speech input provider is available on this phone."
        }
    }

    override fun requestMicPermission() {
        runCatching {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }.onFailure {
            vm.notice.value = "Open Android Settings → Apps → Task AI → Permissions and allow Microphone."
        }
    }

    override fun requestExactAlarmPermission() {
        val action = if (Build.VERSION.SDK_INT >= 31 && !Alerts.canScheduleVoice(this)) {
            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM
        } else {
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS
        }
        runCatching {
            startActivity(Intent(action, Uri.parse("package:$packageName")))
        }.onFailure {
            vm.notice.value = "Open Android Settings → Alarms & reminders and allow Task AI."
        }
    }

    override fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            openNotificationSettings()
        }
    }

    override fun requestBatteryOptimizationPermission() {
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName"),
        )
        val launched = runCatching {
            startActivity(direct)
            true
        }.getOrDefault(false)
        if (!launched) {
            runCatching {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }.onFailure {
                vm.notice.value = "Open Android Settings → Battery and set Task AI to Unrestricted."
            }
        }
    }

    override fun openNotificationSettings() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            )
        }
    }

    override fun requestOverlayPermission() {
        runCatching {
            overlayPermissionLauncher.launch(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }.onFailure {
            vm.notice.value = "Open Android Settings and allow Task AI to display over other apps."
        }
    }

    override fun ensureNotificationsOnReminderSave() {
        if (Build.VERSION.SDK_INT >= 33 && !NotificationManagerCompat.from(this).areNotificationsEnabled()) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun openExternalUrl(url: String) {
        if (url != "https://devfolio.co/hackathons") return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            vm.notice.value = "No browser available"
        }
    }

    override fun setSystemAlarm(hour: Int, minute: Int, label: String) {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            vm.notice.value = "No compatible Clock app found"
        }
    }
}
