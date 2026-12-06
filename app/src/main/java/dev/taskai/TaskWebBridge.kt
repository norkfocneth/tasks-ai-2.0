package dev.taskai

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.ContextCompat
import dev.taskai.domain.AppNames
import dev.taskai.domain.Deadlines
import dev.taskai.domain.DeviceCommands
import dev.taskai.domain.SpokenReminder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

interface BridgeHostCallbacks {
    fun exitApp()
    fun setCanGoBack(canGoBack: Boolean)
    fun pickImages()
    fun pickDatesheetFile()
    fun importChatFile()
    fun importCustomGguf()
    fun importLocalVoice()
    fun launchSystemDictation()
    fun requestMicPermission()
    fun requestExactAlarmPermission()
    fun requestNotificationPermission()
    fun requestBatteryOptimizationPermission()
    fun openNotificationSettings()
    fun requestOverlayPermission()
    fun ensureNotificationsOnReminderSave()
    fun openExternalUrl(url: String)
    fun setSystemAlarm(hour: Int, minute: Int, label: String)
}

class OfflineAssetWebViewClient(
    private val assets: AssetManager,
) : WebViewClient() {

    companion object {
        const val ORIGIN = "https://appassets.androidplatform.net"
        const val HOST = "appassets.androidplatform.net"
        const val ENTRY_URL = "$ORIGIN/assets/ui/index.html"
    }

    override fun shouldInterceptRequest(
        view: WebView?,
        request: WebResourceRequest?,
    ): WebResourceResponse = interceptUrl(request?.url)

    @Deprecated("Deprecated in Java")
    override fun shouldInterceptRequest(
        view: WebView?,
        url: String?,
    ): WebResourceResponse = interceptUrl(url?.let(Uri::parse))

    override fun shouldOverrideUrlLoading(
        view: WebView?,
        request: WebResourceRequest?,
    ): Boolean = true

    @Deprecated("Deprecated in Java")
    override fun shouldOverrideUrlLoading(
        view: WebView?,
        url: String?,
    ): Boolean = true

    fun interceptUrl(uri: Uri?): WebResourceResponse {
        if (uri == null) return emptyResponse(403, "Forbidden")
        if (!uri.scheme.equals("https", ignoreCase = true)) return emptyResponse(403, "Forbidden")
        if (!uri.host.equals(HOST, ignoreCase = true)) return emptyResponse(403, "Forbidden")

        val rawPath = uri.encodedPath.orEmpty()
        val decodedPath = uri.path.orEmpty()
        if (
            rawPath.contains("..") ||
            decodedPath.contains("..") ||
            rawPath.contains('\\') ||
            decodedPath.contains('\\') ||
            rawPath.contains("%2e", ignoreCase = true)
        ) {
            return emptyResponse(403, "Forbidden")
        }

        val cleanPath = decodedPath.trimStart('/')
        val isUiAsset = cleanPath.startsWith("assets/ui/")
        val isOrbAsset = cleanPath.startsWith("assets/orbs/")
        if (!isUiAsset && !isOrbAsset) {
            return emptyResponse(403, "Forbidden")
        }

        val assetPath = cleanPath.removePrefix("assets/")
        val segments = assetPath.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
            return emptyResponse(403, "Forbidden")
        }

        val (mimeType, encoding) = mimeAndEncoding(assetPath)
        val contentType = if (encoding != null) "$mimeType; charset=$encoding" else mimeType
        return try {
            val stream = assets.open(assetPath)
            val headers = mapOf(
                "Content-Type" to contentType,
                "Cache-Control" to "no-store",
            )
            WebResourceResponse(mimeType, encoding, 200, "OK", headers, stream)
        } catch (_: IOException) {
            emptyResponse(404, "Not Found")
        }
    }

    private fun mimeAndEncoding(assetPath: String): Pair<String, String?> {
        val lower = assetPath.lowercase()
        return when {
            lower.endsWith(".html") -> "text/html" to "utf-8"
            lower.endsWith(".js") || lower.endsWith(".mjs") -> "application/javascript" to "utf-8"
            lower.endsWith(".css") -> "text/css" to "utf-8"
            lower.endsWith(".ttf") -> "font/ttf" to null
            lower.endsWith(".orb") -> "application/octet-stream" to null
            lower.endsWith(".svg") -> "image/svg+xml" to "utf-8"
            lower.endsWith(".png") -> "image/png" to null
            lower.endsWith(".json") -> "application/json" to "utf-8"
            else -> "application/octet-stream" to null
        }
    }

    private fun emptyResponse(code: Int, reason: String): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "utf-8",
            code,
            reason,
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(ByteArray(0)),
        )
}

class TaskAiBridge(
    private val bridge: TaskWebBridge,
) {
    // Lifecycle & Navigation
    @JavascriptInterface fun onUiReady() = bridge.onUiReady()
    @JavascriptInterface fun setCanGoBack(canGoBack: Boolean) = bridge.setCanGoBack(canGoBack)
    @JavascriptInterface fun exitApp() = bridge.exitApp()
    @JavascriptInterface fun setNight(enabled: Boolean) = bridge.setNight(enabled)
    @JavascriptInterface fun setOrbStyle(styleName: String) = bridge.setOrbStyle(styleName)
    @JavascriptInterface fun openExternalUrl(url: String) = bridge.openExternalUrl(url)

    // Chat, Composer & Attachments
    @JavascriptInterface fun onEnterChat() = bridge.onEnterChat()
    @JavascriptInterface fun sendMessage(text: String, speakReply: Boolean) = bridge.sendMessage(text, speakReply)
    @JavascriptInterface fun pickImages() = bridge.pickImages()
    @JavascriptInterface fun removePhoto(uriString: String) = bridge.removePhoto(uriString)
    @JavascriptInterface fun clearChat() = bridge.clearChat()
    @JavascriptInterface fun readAloudToggle(entryId: Long) = bridge.readAloudToggle(entryId)
    @JavascriptInterface fun rememberMessage(text: String) = bridge.rememberMessage(text)

    // Tasks, Habits, Deadlines & Reminders
    @JavascriptInterface
    fun addQuickEntry(kind: String, title: String, dueMillis: Long, recurrenceRule: String) =
        bridge.addQuickEntry(kind, title, dueMillis, recurrenceRule)

    @JavascriptInterface fun completeEntry(entryId: Long) = bridge.completeEntry(entryId)
    @JavascriptInterface fun skipEntry(entryId: Long) = bridge.skipEntry(entryId)
    @JavascriptInterface fun snoozeSpoken(entryId: Long) = bridge.snoozeSpoken(entryId)
    @JavascriptInterface fun rescheduleSpoken(entryId: Long, dueMillis: Long) = bridge.rescheduleSpoken(entryId, dueMillis)
    @JavascriptInterface fun dismissProactiveAlert(entryId: Long) = bridge.dismissProactiveAlert(entryId)
    @JavascriptInterface fun clearRescheduleRequest() = bridge.clearRescheduleRequest()
    @JavascriptInterface fun setSystemAlarm(hour: Int, minute: Int, label: String) = bridge.setSystemAlarm(hour, minute, label)

    // Proposal Review & Datesheet / OCR Sheet
    @JavascriptInterface fun confirmProposal() = bridge.confirmProposal()
    @JavascriptInterface fun dismissProposal() = bridge.dismissProposal()
    @JavascriptInterface fun openDatesheet(kind: String, initialText: String) = bridge.openDatesheet(kind, initialText)
    @JavascriptInterface fun updateSheet(text: String, kind: String) = bridge.updateSheet(text, kind)
    @JavascriptInterface fun pickDatesheetFile() = bridge.pickDatesheetFile()
    @JavascriptInterface fun saveSheet() = bridge.saveSheet()
    @JavascriptInterface fun closeSheet() = bridge.closeSheet()

    // Share Capture
    @JavascriptInterface fun lockCaptured(id: Long) = bridge.lockCaptured(id)
    @JavascriptInterface fun dismissCaptured(id: Long) = bridge.dismissCaptured(id)

    // Memory & Style
    @JavascriptInterface fun setStyleLearning(enabled: Boolean) = bridge.setStyleLearning(enabled)
    @JavascriptInterface fun saveCustomPrompt(prompt: String) = bridge.saveCustomPrompt(prompt)
    @JavascriptInterface fun resetLocalStyle() = bridge.resetLocalStyle()
    @JavascriptInterface fun copyUniversalPrompt() = bridge.copyUniversalPrompt()
    @JavascriptInterface fun importPersonalText(raw: String) = bridge.importPersonalText(raw)
    @JavascriptInterface fun importChatFile() = bridge.importChatFile()
    @JavascriptInterface fun learnAboutMe(response: String) = bridge.learnAboutMe(response)
    @JavascriptInterface fun rememberNote(text: String) = bridge.rememberNote(text)
    @JavascriptInterface fun forgetMemory(entryId: Long) = bridge.forgetMemory(entryId)

    // Live Voice Conversation
    @JavascriptInterface fun openLiveVoice() = bridge.openLiveVoice()
    @JavascriptInterface fun closeLiveVoice() = bridge.closeLiveVoice()
    @JavascriptInterface fun liveVoicePrimaryAction() = bridge.liveVoicePrimaryAction()
    @JavascriptInterface fun liveVoiceEndSession() = bridge.liveVoiceEndSession()
    @JavascriptInterface fun liveVoiceSystemDictate() = bridge.liveVoiceSystemDictate()
    @JavascriptInterface fun liveVoiceDownloadWhisper() = bridge.liveVoiceDownloadWhisper()
    @JavascriptInterface fun liveVoiceSetInstantMic(enabled: Boolean) = bridge.liveVoiceSetInstantMic(enabled)
    @JavascriptInterface fun liveVoiceSetAutoLoop(enabled: Boolean) = bridge.liveVoiceSetAutoLoop(enabled)
    @JavascriptInterface fun liveVoiceSetBargeIn(enabled: Boolean) = bridge.liveVoiceSetBargeIn(enabled)

    // Settings, Voice Studio, Permissions & Apps
    @JavascriptInterface fun testReminderVoice() = bridge.testReminderVoice()
    @JavascriptInterface fun requestExactAlarmPermission() = bridge.requestExactAlarmPermission()
    @JavascriptInterface fun requestNotificationPermission() = bridge.requestNotificationPermission()
    @JavascriptInterface fun requestBatteryOptimizationPermission() = bridge.requestBatteryOptimizationPermission()
    @JavascriptInterface fun openNotificationSettings() = bridge.openNotificationSettings()
    @JavascriptInterface fun requestOverlayPermission() = bridge.requestOverlayPermission()
    @JavascriptInterface fun setIslandEnabled(enabled: Boolean) = bridge.setIslandEnabled(enabled)
    @JavascriptInterface fun setIslandOffset(dp: Int) = bridge.setIslandOffset(dp)
    @JavascriptInterface fun setIslandWidth(dp: Int) = bridge.setIslandWidth(dp)
    @JavascriptInterface fun setIslandSpeakReply(enabled: Boolean) = bridge.setIslandSpeakReply(enabled)
    @JavascriptInterface fun setIslandAutoAlarms(enabled: Boolean) = bridge.setIslandAutoAlarms(enabled)
    @JavascriptInterface fun setIslandLiveLoop(enabled: Boolean) = bridge.setIslandLiveLoop(enabled)
    @JavascriptInterface fun setIslandBargeIn(enabled: Boolean) = bridge.setIslandBargeIn(enabled)
    @JavascriptInterface fun selectWhisperModel(modelId: String) = bridge.selectWhisperModel(modelId)
    @JavascriptInterface fun downloadWhisperModel() = bridge.downloadWhisperModel()
    @JavascriptInterface fun tryIslandVoice() = bridge.tryIslandVoice()
    @JavascriptInterface fun setLocalLlmEnabled(enabled: Boolean) = bridge.setLocalLlmEnabled(enabled)
    @JavascriptInterface fun selectLocalLlmModel(modelId: String) = bridge.selectLocalLlmModel(modelId)
    @JavascriptInterface fun downloadLocalLlmModel(modelId: String) = bridge.downloadLocalLlmModel(modelId)
    @JavascriptInterface fun cancelLocalLlmDownload() = bridge.cancelLocalLlmDownload()
    @JavascriptInterface fun removeLocalLlmModel(modelId: String) = bridge.removeLocalLlmModel(modelId)
    @JavascriptInterface fun downloadLocalLlm() = bridge.downloadLocalLlm()
    @JavascriptInterface fun importCustomGguf() = bridge.importCustomGguf()
    @JavascriptInterface fun removeLocalLlm() = bridge.removeLocalLlm()
    @JavascriptInterface fun selectNeuralTtsPack(packId: String) = bridge.selectNeuralTtsPack(packId)
    @JavascriptInterface fun downloadNeuralTtsPack(packId: String) = bridge.downloadNeuralTtsPack(packId)
    @JavascriptInterface fun cancelNeuralTtsDownload() = bridge.cancelNeuralTtsDownload()
    @JavascriptInterface fun removeNeuralTtsPack(packId: String) = bridge.removeNeuralTtsPack(packId)
    @JavascriptInterface fun importLocalVoice() = bridge.importLocalVoice()
    @JavascriptInterface fun selectEdgeTtsVoice(voiceName: String) = bridge.selectEdgeTtsVoice(voiceName)
    @JavascriptInterface fun fetchEdgeTtsVoices() = bridge.fetchEdgeTtsVoices()
    @JavascriptInterface
    fun saveCustomTtsConfig(
        endpoint: String,
        apiKey: String,
        model: String,
        voice: String,
        format: String,
        clearKey: Boolean,
    ) = bridge.saveCustomTtsConfig(endpoint, apiKey, model, voice, format, clearKey)
    @JavascriptInterface fun testVoiceSource(sourceId: String) = bridge.testVoiceSource(sourceId)
    @JavascriptInterface fun setTtsSpeed(speed: Float) = bridge.setTtsSpeed(speed)
    @JavascriptInterface fun selectTtsVoice(voiceName: String) = bridge.selectTtsVoice(voiceName)
    @JavascriptInterface fun playTtsSample(voiceName: String) = bridge.playTtsSample(voiceName)
    @JavascriptInterface fun loadInstalledApps() = bridge.loadInstalledApps()
    @JavascriptInterface fun launchApp(packageName: String, className: String) = bridge.launchApp(packageName, className)
}

class TaskWebBridge(
    private val context: Context,
    val vm: AssistantVM,
    val scope: CoroutineScope,
    private val hostCallbacks: BridgeHostCallbacks,
) {
    private val appContext = context.applicationContext
    private val app = appContext as TaskApp
    private val mainHandler = Handler(Looper.getMainLooper())

    val replyReader = ReplyReader(context, vm, scope)
    val liveVoice = LiveVoiceController(
        context = context,
        vm = vm,
        scope = scope,
        onRequestMicPermission = hostCallbacks::requestMicPermission,
        onSystemDictate = hostCallbacks::launchSystemDictation,
    )
    val webViewClient = OfflineAssetWebViewClient(context.assets)
    val jsBridge = TaskAiBridge(this)

    private var webView: WebView? = null
    private val uiReady = AtomicBoolean(false)
    private val observing = AtomicBoolean(false)
    private val observerJobs = mutableListOf<Job>()
    private val pendingLock = Any()
    private val pendingEvents = ArrayDeque<Pair<String, String>>()

    private val rescheduleTargetId = MutableStateFlow<Long?>(null)
    private val whisperDownloading = MutableStateFlow(false)
    private val whisperProgress = MutableStateFlow(0)
    private val llmDownloading = MutableStateFlow(false)
    private val llmDownloadingModelId = MutableStateFlow("")
    private val llmProgress = MutableStateFlow(0)
    private val llmStatus = MutableStateFlow("")
    private val neuralTtsDownloading = MutableStateFlow(false)
    private val neuralTtsDownloadingId = MutableStateFlow("")
    private val neuralTtsProgress = MutableStateFlow(0)
    private val neuralTtsStatus = MutableStateFlow("")
    private val settingsRevision = MutableStateFlow(0L)
    private val latestInsetsJson = MutableStateFlow<String?>(null)

    private val stateTrigger = MutableSharedFlow<Unit>(
        replay = 1,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val noticeCounter = AtomicLong(1L)
    private var ttsSampleSpeech: IslandSpeech? = null
    private var whisperJob: Job? = null
    private var llmJob: Job? = null
    private var neuralTtsJob: Job? = null
    private var edgeVoicesJob: Job? = null
    private var voiceTestJob: Job? = null
    private var pendingEnableIslandAfterNotif = false

    private fun ensureTtsSampleSpeech(): IslandSpeech =
        ttsSampleSpeech ?: IslandSpeech(appContext).also { ttsSampleSpeech = it }

    @SuppressLint("SetJavaScriptEnabled")
    fun configureWebView(target: WebView) {
        target.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
        }
        target.overScrollMode = View.OVER_SCROLL_NEVER
        target.isVerticalScrollBarEnabled = false
        target.isHorizontalScrollBarEnabled = false
        target.setBackgroundColor(Color.TRANSPARENT)
        target.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        target.webViewClient = webViewClient
        target.addJavascriptInterface(jsBridge, "TaskAiNative")
    }

    fun attach(target: WebView, configureSettings: Boolean = true) {
        uiReady.set(false)
        webView = target
        if (configureSettings) {
            configureWebView(target)
        }
        startObserving()
    }

    fun loadEntryUrl() {
        webView?.loadUrl(OfflineAssetWebViewClient.ENTRY_URL)
    }

    fun detach() {
        uiReady.set(false)
        webView = null
    }

    fun startObserving() {
        if (!observing.compareAndSet(false, true)) return

        fun watchTrigger(block: suspend () -> Unit) {
            observerJobs += scope.launch { block() }
        }

        watchTrigger { vm.items.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { vm.busy.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { vm.localStyle.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { vm.styleLearning.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { vm.night.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { vm.orbStyle.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { vm.proposal.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { vm.sheet.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { vm.sheetKind.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { vm.latestMood.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { vm.latestSentPrompt.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { vm.outgoingPrompt.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { vm.selectedPhotos.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { GuardianManager.stats.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { Alerts.activeProactiveAlert.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { Alerts.exactAlarmPromptNeeded.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { replyReader.activeMessageId.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { rescheduleTargetId.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { VoiceIslandService.active.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { VoiceIslandService.status.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { ReminderSpeechService.lastResult.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { whisperDownloading.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { whisperProgress.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { llmDownloading.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { llmDownloadingModelId.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { llmProgress.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { llmStatus.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { neuralTtsDownloading.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { neuralTtsDownloadingId.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { neuralTtsProgress.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { neuralTtsStatus.collect { stateTrigger.tryEmit(Unit) } }
        watchTrigger { settingsRevision.collect { stateTrigger.tryEmit(Unit) } }

        observerJobs += scope.launch {
            stateTrigger.collect {
                if (!uiReady.get()) return@collect
                try {
                    val json = buildCurrentStateJsonString()
                    evaluateReceive("state", json)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Protect main lifecycleScope observer from transient serialization errors.
                }
            }
        }

        observerJobs += scope.launch {
            var lastPushed: VoiceUiState? = null
            var lastPushMs = 0L
            liveVoice.state.collect { voiceState ->
                if (!uiReady.get()) return@collect
                try {
                    val now = System.currentTimeMillis()
                    val prev = lastPushed
                    val onlyLevelChanged = prev != null &&
                        prev.copy(audioLevel = voiceState.audioLevel) == voiceState &&
                        prev.audioLevel != voiceState.audioLevel
                    if (onlyLevelChanged && now - lastPushMs < 45L) {
                        return@collect
                    }
                    lastPushed = voiceState
                    lastPushMs = now
                    evaluateReceive("voiceState", WebUiStateMapper.buildVoiceStateJson(voiceState).toString())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Never allow a single voice state serialization issue to crash the Activity.
                }
            }
        }

        observerJobs += scope.launch {
            vm.notice.collect { msg ->
                if (msg.isNotBlank()) {
                    if (vm.notice.value == msg) vm.notice.value = ""
                    runCatching { emitNotice(msg) }
                }
            }
        }

        observerJobs += scope.launch {
            vm.spokenAcknowledgement.collect { ack ->
                if (ack > 0L) {
                    try {
                        // Do not compete with LiveVoiceController while a live voice session is active.
                        if (!liveVoice.state.value.open) {
                            val audio = appContext.getSystemService(AudioManager::class.java)
                            val notifications = appContext.getSystemService(NotificationManager::class.java)
                            val filter = notifications?.currentInterruptionFilter
                            if (audio?.ringerMode == AudioManager.RINGER_MODE_NORMAL &&
                                (filter == NotificationManager.INTERRUPTION_FILTER_ALL ||
                                    filter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
                            ) {
                                val reader = IslandSpeech(appContext)
                                try {
                                    reader.sayBlocking("Good job! I've marked that reminder done.")
                                } finally {
                                    reader.close()
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        // TTS failure must not crash the UI bridge.
                    } finally {
                        vm.spokenAcknowledgement.compareAndSet(ack, 0L)
                    }
                }
            }
        }

        observerJobs += scope.launch {
            combine(vm.busy, vm.items, vm.latestSentPrompt) { busy, items, sentId ->
                Triple(busy, items, sentId)
            }.collect { (busy, items, _) ->
                if (busy) return@collect
                val messages = items.filter { it.kind == "You" || it.kind == "Assistant" }
                val lastPrompt = messages.indexOfLast { it.kind == "You" }
                val promptId = messages.getOrNull(lastPrompt)?.id ?: return@collect
                val firstReply = messages.getOrNull(lastPrompt + 1)
                    ?.takeIf { lastPrompt >= 0 && it.kind == "Assistant" } ?: return@collect
                if (vm.consumeSpokenReply(promptId)) {
                    replyReader.read(firstReply)
                }
            }
        }
    }

    fun refreshState() {
        GuardianManager.hydrate(appContext)
        liveVoice.refreshEnvironment()
        settingsRevision.update { it + 1 }
        stateTrigger.tryEmit(Unit)
    }

    fun updateInsets(
        topDp: Float,
        bottomDp: Float,
        leftDp: Float,
        rightDp: Float,
        imeBottomDp: Float,
        animatorsEnabled: Boolean,
    ) {
        val json = WebUiStateMapper.buildInsetsJson(
            topDp = topDp,
            bottomDp = bottomDp,
            leftDp = leftDp,
            rightDp = rightDp,
            imeBottomDp = imeBottomDp,
            animatorsEnabled = animatorsEnabled,
        ).toString()
        if (latestInsetsJson.value == json) return
        latestInsetsJson.value = json
        if (uiReady.get() && webView != null) {
            evaluateReceive("insets", json)
        }
    }

    fun emitNavigate(
        route: String? = null,
        openDialog: String? = null,
        query: String? = null,
        draft: String? = null,
        appendDraft: Boolean = false,
        voiceDraft: Boolean = false,
    ) {
        val payload = WebUiStateMapper.buildNavigateJson(
            route = route,
            openDialog = openDialog,
            query = query,
            draft = draft,
            appendDraft = appendDraft,
            voiceDraft = voiceDraft,
        ).toString()
        dispatchOrBuffer("navigate", payload, bufferIfNotReady = true)
    }

    fun emitNotice(message: String) {
        if (message.isBlank()) return
        val payload = WebUiStateMapper.buildNoticeJson(message, noticeCounter.getAndIncrement()).toString()
        dispatchOrBuffer("notice", payload, bufferIfNotReady = true)
    }

    fun requestOpenVoiceStudio() {
        emitNavigate(route = "settings", openDialog = "voice-studio")
    }

    fun requestOpenSpokenReminder(id: Long) {
        Alerts.clearActiveProactiveAlert(id)
        rescheduleTargetId.value = id
    }

    fun handleIslandTranscript(transcript: String) {
        val clean = transcript.take(1600)
        if (clean.isBlank()) return
        emitNavigate(
            route = "chat",
            draft = clean,
            appendDraft = true,
            voiceDraft = true,
        )
    }

    fun handleDictationResult(text: String) {
        val clean = text.take(1600)
        if (clean.isBlank()) return
        emitNavigate(
            route = "chat",
            draft = clean,
            appendDraft = true,
            voiceDraft = false,
        )
    }

    fun onMicPermissionResult(granted: Boolean) {
        liveVoice.onMicPermissionResult(granted)
        refreshState()
    }

    fun onNotificationPermissionResult(granted: Boolean) {
        if (granted) {
            RestoreWorker.enqueue(appContext)
            if (pendingEnableIslandAfterNotif) {
                pendingEnableIslandAfterNotif = false
                startIslandService()
            }
        } else {
            pendingEnableIslandAfterNotif = false
            vm.notice.value = "Reminders are saved. Enable notifications in Android Settings to receive alerts."
        }
        refreshState()
    }

    fun onOverlayPermissionResult() {
        if (!Settings.canDrawOverlays(appContext)) {
            vm.notice.value = "Allow display over other apps to use the floating pill."
        }
        refreshState()
    }

    fun onCustomGgufSelected(uri: Uri) {
        scope.launch {
            try {
                LocalLlmEngine.importCustomGguf(appContext, uri)
                llmStatus.value = "Imported fine-tuned Hinglish GGUF successfully!"
            } catch (e: Exception) {
                llmStatus.value = e.message ?: "Could not import GGUF."
            } finally {
                liveVoice.refreshEnvironment()
                settingsRevision.update { it + 1 }
            }
        }
    }

    fun onLocalVoiceSelected(uri: Uri) {
        scope.launch(Dispatchers.Main.immediate) {
            neuralTtsStatus.value = "Importing local voice archive…"
            try {
                val imported = withContext(Dispatchers.IO) {
                    VoicePackManager.importLocalVoice(app, uri)
                }
                val msg = "Imported local voice: ${imported.displayName}."
                neuralTtsStatus.value = msg
                emitNotice(msg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errMsg = e.message ?: "Could not import local voice archive."
                neuralTtsStatus.value = errMsg
                emitNotice(errMsg)
            } finally {
                liveVoice.refreshEnvironment()
                settingsRevision.update { it + 1 }
            }
        }
    }

    fun handleBackPressed(onUnhandled: () -> Unit) {
        val current = webView
        if (current == null || !uiReady.get()) {
            onUnhandled()
            return
        }
        runOnMain {
            val active = webView
            if (active == null) {
                onUnhandled()
            } else {
                active.evaluateJavascript("window.__TASKAI__ && window.__TASKAI__.handleBack()") { res ->
                    if (res != "true") onUnhandled()
                }
            }
        }
    }

    fun release() {
        uiReady.set(false)
        observerJobs.forEach { it.cancel() }
        observerJobs.clear()
        observing.set(false)
        whisperJob?.cancel()
        llmJob?.cancel()
        neuralTtsJob?.cancel()
        edgeVoicesJob?.cancel()
        voiceTestJob?.cancel()
        liveVoice.release()
        replyReader.release()
        ttsSampleSpeech?.close()
        ttsSampleSpeech = null
        webView = null
    }

    // --- Bridge Actions (called from TaskAiBridge on JavaBridge thread) ---

    internal fun onUiReady() {
        scope.launch(Dispatchers.Main.immediate) {
            startObserving()
            val stateJson = buildCurrentStateJsonString()
            evaluateReceive("state", stateJson)
            latestInsetsJson.value?.let { evaluateReceive("insets", it) }
            evaluateReceive(
                "voiceState",
                WebUiStateMapper.buildVoiceStateJson(liveVoice.state.value).toString(),
            )
            val flushed = synchronized(pendingLock) {
                val copy = pendingEvents.toList()
                pendingEvents.clear()
                copy
            }
            for ((eventType, payload) in flushed) {
                evaluateReceive(eventType, payload)
            }
            uiReady.set(true)
            launch {
                val voices = runCatching { ensureTtsSampleSpeech().choices() }.getOrDefault(emptyList())
                if (uiReady.get()) {
                    evaluateReceive("ttsVoices", WebUiStateMapper.buildTtsVoicesJson(voices).toString())
                }
            }
        }
    }

    internal fun setCanGoBack(canGoBack: Boolean) {
        runOnMain { hostCallbacks.setCanGoBack(canGoBack) }
    }

    internal fun exitApp() {
        runOnMain { hostCallbacks.exitApp() }
    }

    internal fun setNight(enabled: Boolean) {
        scope.launch(Dispatchers.Main.immediate) { vm.setNight(enabled) }
    }

    internal fun setOrbStyle(styleName: String) {
        scope.launch(Dispatchers.Main.immediate) { vm.selectOrbByName(styleName) }
    }

    internal fun openExternalUrl(url: String) {
        if (url != "https://devfolio.co/hackathons") return
        runOnMain { hostCallbacks.openExternalUrl(url) }
    }

    internal fun onEnterChat() {
        scope.launch(Dispatchers.Main.immediate) { vm.maybeEmitProactiveCheckIn() }
    }

    internal fun sendMessage(text: String, speakReply: Boolean) {
        scope.launch(Dispatchers.Main.immediate) {
            val photos = vm.selectedPhotos.value
            if (vm.send(text, photos, speakReply)) {
                vm.clearSelectedPhotos()
            }
        }
    }

    internal fun pickImages() {
        runOnMain {
            if (!vm.busy.value && vm.selectedPhotos.value.size < 5) {
                hostCallbacks.pickImages()
            }
        }
    }

    internal fun removePhoto(uriString: String) {
        scope.launch(Dispatchers.Main.immediate) { vm.removeSelectedPhoto(uriString) }
    }

    internal fun clearChat() {
        scope.launch(Dispatchers.Main.immediate) { vm.clearChat() }
    }

    internal fun readAloudToggle(entryId: Long) {
        scope.launch(Dispatchers.Main.immediate) {
            val entry = vm.items.value.firstOrNull { it.id == entryId } ?: return@launch
            replyReader.read(entry)
        }
    }

    internal fun rememberMessage(text: String) {
        scope.launch(Dispatchers.Main.immediate) { vm.remember(text) }
    }

    internal fun addQuickEntry(kind: String, title: String, dueMillis: Long, recurrenceRule: String) {
        scope.launch(Dispatchers.Main.immediate) {
            val due = dueMillis.takeIf { it > 0L }
            val rule = recurrenceRule.trim().takeIf { it.isNotEmpty() }
            vm.addQuickEntry(kind, title, due, rule)
            if (kind.equals("Reminder", ignoreCase = true) ||
                kind.equals(SpokenReminder.kind, ignoreCase = true)
            ) {
                hostCallbacks.ensureNotificationsOnReminderSave()
            }
        }
    }

    internal fun completeEntry(entryId: Long) {
        scope.launch(Dispatchers.Main.immediate) {
            val entry = vm.items.value.firstOrNull { it.id == entryId }
            if (entry != null) {
                vm.finish(entry)
            } else {
                vm.completeSpoken(entryId)
            }
        }
    }

    internal fun skipEntry(entryId: Long) {
        scope.launch(Dispatchers.Main.immediate) {
            val entry = vm.items.value.firstOrNull { it.id == entryId } ?: return@launch
            vm.skip(entry)
        }
    }

    internal fun snoozeSpoken(entryId: Long) {
        scope.launch(Dispatchers.Main.immediate) { vm.snoozeSpoken(entryId) }
    }

    internal fun rescheduleSpoken(entryId: Long, dueMillis: Long) {
        scope.launch(Dispatchers.Main.immediate) {
            vm.rescheduleSpoken(entryId, dueMillis)
            if (rescheduleTargetId.value == entryId) {
                rescheduleTargetId.value = null
            }
        }
    }

    internal fun dismissProactiveAlert(entryId: Long) {
        scope.launch(Dispatchers.Main.immediate) { Alerts.clearActiveProactiveAlert(entryId) }
    }

    internal fun clearRescheduleRequest() {
        rescheduleTargetId.value = null
    }

    internal fun setSystemAlarm(hour: Int, minute: Int, label: String) {
        runOnMain { hostCallbacks.setSystemAlarm(hour, minute, label) }
    }

    internal fun confirmProposal() {
        scope.launch(Dispatchers.Main.immediate) {
            if (vm.busy.value) return@launch
            val p = vm.proposal.value ?: return@launch
            when (p.kind) {
                "App" -> {
                    vm.proposal.value = null
                    val apps = vm.getInstalledApps()
                    val exact = apps.filter { AppNames.rank(it.first, it.second.packageName, p.title) == 0 }
                    if (exact.size == 1) {
                        launchComponent(exact.single().second)
                    } else {
                        dispatchOrBuffer(
                            "apps",
                            WebUiStateMapper.buildAppsJson(apps).toString(),
                            bufferIfNotReady = false,
                        )
                        emitNavigate(openDialog = "app-picker", query = p.title)
                    }
                }
                DeviceCommands.youtubeSearch -> {
                    vm.proposal.value = null
                    if (!openYouTubeSearchSafe(p.title)) {
                        vm.notice.value = "No app can open YouTube search."
                    }
                }
                "Alarm" -> {
                    vm.proposal.value = null
                    val t = Instant.ofEpochMilli(requireNotNull(p.due)).atZone(ZoneId.systemDefault())
                    hostCallbacks.setSystemAlarm(t.hour, t.minute, p.title)
                }
                else -> {
                    vm.store(p)
                    if (p.kind in setOf("Reminder", SpokenReminder.kind, Alerts.voiceKind)) {
                        hostCallbacks.ensureNotificationsOnReminderSave()
                    }
                }
            }
        }
    }

    internal fun dismissProposal() {
        vm.proposal.value = null
    }

    internal fun openDatesheet(kind: String, initialText: String) {
        scope.launch(Dispatchers.Main.immediate) {
            val cleanKind = kind.takeIf { it in Deadlines.kinds } ?: "Exam"
            vm.sheetKind.value = cleanKind
            vm.sheet.value = initialText
        }
    }

    internal fun updateSheet(text: String, kind: String) {
        scope.launch(Dispatchers.Main.immediate) {
            if (kind in Deadlines.kinds) {
                vm.sheetKind.value = kind
            }
            vm.sheet.value = text
        }
    }

    internal fun pickDatesheetFile() {
        runOnMain {
            if (!vm.busy.value) hostCallbacks.pickDatesheetFile()
        }
    }

    internal fun saveSheet() {
        scope.launch(Dispatchers.Main.immediate) {
            if (vm.busy.value) return@launch
            val raw = vm.sheet.value ?: return@launch
            val kind = vm.sheetKind.value
            val now = ZonedDateTime.now()
            val plans = withContext(Dispatchers.Default) {
                raw.lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .mapNotNull { Deadlines.parse(it, kind, now) }
                    .toList()
            }
            if (plans.isEmpty()) return@launch
            vm.saveSheet(plans)
            hostCallbacks.ensureNotificationsOnReminderSave()
        }
    }

    internal fun closeSheet() {
        vm.sheet.value = null
    }

    internal fun lockCaptured(id: Long) {
        scope.launch(Dispatchers.Main.immediate) { vm.lockCaptured(id) }
    }

    internal fun dismissCaptured(id: Long) {
        scope.launch(Dispatchers.Main.immediate) { vm.dismissCaptured(id) }
    }

    internal fun setStyleLearning(enabled: Boolean) {
        scope.launch(Dispatchers.Main.immediate) { vm.setStyleLearning(enabled) }
    }

    internal fun saveCustomPrompt(prompt: String) {
        scope.launch(Dispatchers.Main.immediate) { vm.saveCustomPrompt(prompt) }
    }

    internal fun resetLocalStyle() {
        scope.launch(Dispatchers.Main.immediate) { vm.resetLocalStyle() }
    }

    internal fun copyUniversalPrompt() {
        runOnMain {
            runCatching {
                val cm = appContext.getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("TaskAI Memory Prompt", vm.universalMemoryPrompt))
            }
            vm.notice.value = "Universal memory prompt copied! Paste it into any AI, then paste its summary below."
        }
    }

    internal fun importPersonalText(raw: String) {
        scope.launch(Dispatchers.Main.immediate) { vm.importPersonalText(raw) }
    }

    internal fun importChatFile() {
        runOnMain {
            if (!vm.busy.value) hostCallbacks.importChatFile()
        }
    }

    internal fun learnAboutMe(response: String) {
        scope.launch(Dispatchers.Main.immediate) { vm.learnAboutMe(response) }
    }

    internal fun rememberNote(text: String) {
        scope.launch(Dispatchers.Main.immediate) { vm.remember(text) }
    }

    internal fun forgetMemory(entryId: Long) {
        scope.launch(Dispatchers.Main.immediate) {
            val entry = vm.items.value.firstOrNull { it.id == entryId } ?: return@launch
            vm.forget(entry)
        }
    }

    internal fun openLiveVoice() {
        scope.launch(Dispatchers.Main.immediate) {
            val name = WebUiStateMapper.resolveUserName(
                appContext,
                vm.items.value,
                vm.localStyle.value,
            )
            liveVoice.open(name)
        }
    }

    internal fun closeLiveVoice() {
        scope.launch(Dispatchers.Main.immediate) { liveVoice.close() }
    }

    internal fun liveVoicePrimaryAction() {
        scope.launch(Dispatchers.Main.immediate) { liveVoice.primaryAction() }
    }

    internal fun liveVoiceEndSession() {
        scope.launch(Dispatchers.Main.immediate) { liveVoice.endSession() }
    }

    internal fun liveVoiceSystemDictate() {
        scope.launch(Dispatchers.Main.immediate) { liveVoice.systemDictate() }
    }

    internal fun liveVoiceDownloadWhisper() {
        scope.launch(Dispatchers.Main.immediate) { liveVoice.downloadWhisper() }
    }

    internal fun liveVoiceSetInstantMic(enabled: Boolean) {
        scope.launch(Dispatchers.Main.immediate) { liveVoice.setInstantMic(enabled) }
    }

    internal fun liveVoiceSetAutoLoop(enabled: Boolean) {
        scope.launch(Dispatchers.Main.immediate) { liveVoice.setAutoLoop(enabled) }
    }

    internal fun liveVoiceSetBargeIn(enabled: Boolean) {
        scope.launch(Dispatchers.Main.immediate) { liveVoice.setBargeIn(enabled) }
    }

    internal fun testReminderVoice() {
        runOnMain { ReminderSpeechService.preview(appContext) }
    }

    internal fun requestExactAlarmPermission() {
        runOnMain { hostCallbacks.requestExactAlarmPermission() }
    }

    internal fun requestNotificationPermission() {
        runOnMain { hostCallbacks.requestNotificationPermission() }
    }

    internal fun requestBatteryOptimizationPermission() {
        runOnMain { hostCallbacks.requestBatteryOptimizationPermission() }
    }

    internal fun openNotificationSettings() {
        runOnMain { hostCallbacks.openNotificationSettings() }
    }

    internal fun requestOverlayPermission() {
        runOnMain { hostCallbacks.requestOverlayPermission() }
    }

    internal fun setIslandEnabled(enabled: Boolean) {
        runOnMain {
            val serviceIntent = Intent(appContext, VoiceIslandService::class.java)
            if (!enabled) {
                pendingEnableIslandAfterNotif = false
                appContext.stopService(serviceIntent)
            } else if (!Settings.canDrawOverlays(appContext)) {
                hostCallbacks.requestOverlayPermission()
            } else if (
                Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                pendingEnableIslandAfterNotif = true
                hostCallbacks.requestNotificationPermission()
            } else {
                startIslandService()
            }
            settingsRevision.update { it + 1 }
        }
    }

    private fun startIslandService() {
        val serviceIntent = Intent(appContext, VoiceIslandService::class.java)
        runCatching {
            ContextCompat.startForegroundService(appContext, serviceIntent)
        }.onFailure {
            vm.notice.value = "Could not start Island. Try enabling it from this screen."
        }
    }

    internal fun setIslandOffset(dp: Int) {
        val clamped = dp.coerceIn(0, IslandAppearance.MAX_OFFSET)
        IslandAppearance.prefs(appContext).edit().putInt(IslandAppearance.OFFSET_KEY, clamped).apply()
        settingsRevision.update { it + 1 }
    }

    internal fun setIslandWidth(dp: Int) {
        val clamped = dp.coerceIn(88, 152)
        IslandAppearance.prefs(appContext).edit().putInt(IslandAppearance.WIDTH_KEY, clamped).apply()
        settingsRevision.update { it + 1 }
    }

    internal fun setIslandSpeakReply(enabled: Boolean) {
        IslandAppearance.prefs(appContext).edit().putBoolean(IslandAppearance.SPEAK_REPLY, enabled).apply()
        settingsRevision.update { it + 1 }
    }

    internal fun setIslandAutoAlarms(enabled: Boolean) {
        IslandAppearance.prefs(appContext).edit().putBoolean(IslandAppearance.AUTO_ALARMS, enabled).apply()
        settingsRevision.update { it + 1 }
    }

    internal fun setIslandLiveLoop(enabled: Boolean) {
        IslandAppearance.prefs(appContext).edit().putBoolean(IslandAppearance.LIVE_LOOP, enabled).apply()
        settingsRevision.update { it + 1 }
    }

    internal fun setIslandBargeIn(enabled: Boolean) {
        IslandAppearance.prefs(appContext).edit().putBoolean(IslandAppearance.BARGE_IN, enabled).apply()
        settingsRevision.update { it + 1 }
    }

    internal fun selectWhisperModel(modelId: String) {
        val candidate = OfflineVoice.models.firstOrNull { it.id == modelId } ?: return
        IslandAppearance.prefs(appContext).edit().putString(OfflineVoice.MODEL_KEY, candidate.id).apply()
        liveVoice.refreshEnvironment()
        settingsRevision.update { it + 1 }
    }

    internal fun downloadWhisperModel() {
        scope.launch(Dispatchers.Main.immediate) {
            if (whisperDownloading.value) return@launch
            val model = OfflineVoice.selected(appContext)
            whisperDownloading.value = true
            whisperProgress.value = 0
            whisperJob?.cancel()
            whisperJob = launch {
                try {
                    OfflineVoice.install(appContext, model) { pct -> whisperProgress.value = pct }
                    whisperProgress.value = 100
                    liveVoice.refreshEnvironment()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    vm.notice.value = e.message ?: "Download failed. Try again."
                } finally {
                    whisperDownloading.value = false
                    settingsRevision.update { it + 1 }
                }
            }
        }
    }

    internal fun tryIslandVoice() {
        runOnMain {
            if (VoiceIslandService.active.value) {
                val intent = Intent(context, IslandVoiceActivity::class.java).apply {
                    if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(intent) }
                    .onFailure { vm.notice.value = "Could not open Island voice." }
            } else {
                vm.notice.value = "Turn on Floating Island first."
            }
        }
    }

    internal fun setLocalLlmEnabled(enabled: Boolean) {
        LocalLlmEngine.setEnabled(appContext, enabled)
        liveVoice.refreshEnvironment()
        settingsRevision.update { it + 1 }
    }

    internal fun selectLocalLlmModel(modelId: String) {
        val clean = modelId.trim()
        if (LocalLlmEngine.selectModel(appContext, clean)) {
            llmStatus.value = "Selected ${LocalLlmEngine.activeLlmLabel(appContext)} offline."
            liveVoice.refreshEnvironment()
            settingsRevision.update { it + 1 }
        }
    }

    internal fun downloadLocalLlmModel(modelId: String) {
        scope.launch(Dispatchers.Main.immediate) {
            if (llmDownloading.value) return@launch
            val targetId = modelId.trim().ifEmpty { LocalLlmEngine.selectedModelId(appContext) }
            val spec = LocalLlmEngine.specFor(targetId)?.takeIf { it.url.isNotBlank() }
            if (spec == null) {
                llmStatus.value = "Select a downloadable model first."
                settingsRevision.update { it + 1 }
                return@launch
            }
            llmDownloading.value = true
            llmDownloadingModelId.value = spec.id
            llmProgress.value = 0
            llmStatus.value = "Downloading ${spec.displayName}…"
            llmJob?.cancel()
            llmJob = launch {
                try {
                    LocalLlmEngine.downloadModel(appContext, spec.id) { pct -> llmProgress.value = pct }
                    LocalLlmEngine.setEnabled(appContext, true)
                    llmProgress.value = 100
                    llmStatus.value = "${LocalLlmEngine.activeLlmLabel(appContext)} ready offline!"
                } catch (e: CancellationException) {
                    llmStatus.value = "LLM download cancelled."
                    throw e
                } catch (e: Exception) {
                    llmStatus.value = e.message ?: "Download failed."
                } finally {
                    llmDownloading.value = false
                    llmDownloadingModelId.value = ""
                    liveVoice.refreshEnvironment()
                    settingsRevision.update { it + 1 }
                }
            }
        }
    }

    internal fun cancelLocalLlmDownload() {
        scope.launch(Dispatchers.Main.immediate) {
            llmJob?.cancel()
            llmJob = null
            llmDownloading.value = false
            llmDownloadingModelId.value = ""
            llmProgress.value = 0
            llmStatus.value = "LLM download cancelled."
            liveVoice.refreshEnvironment()
            settingsRevision.update { it + 1 }
        }
    }

    internal fun removeLocalLlmModel(modelId: String) {
        scope.launch(Dispatchers.Main.immediate) {
            val clean = modelId.trim()
            if (llmDownloading.value && llmDownloadingModelId.value == clean) {
                llmJob?.cancel()
                llmJob = null
                llmDownloading.value = false
                llmDownloadingModelId.value = ""
            }
            LocalLlmEngine.removeModel(appContext, clean)
            llmStatus.value = "Removed local model."
            liveVoice.refreshEnvironment()
            settingsRevision.update { it + 1 }
        }
    }

    internal fun downloadLocalLlm() {
        downloadLocalLlmModel(LocalLlmEngine.selectedModelId(appContext))
    }

    internal fun importCustomGguf() {
        runOnMain { hostCallbacks.importCustomGguf() }
    }

    internal fun removeLocalLlm() {
        scope.launch(Dispatchers.Main.immediate) {
            llmJob?.cancel()
            llmJob = null
            llmDownloading.value = false
            llmDownloadingModelId.value = ""
            LocalLlmEngine.removeAllModels(appContext)
            llmStatus.value = "Removed local GGUF model."
            liveVoice.refreshEnvironment()
            settingsRevision.update { it + 1 }
        }
    }

    internal fun selectNeuralTtsPack(packId: String) {
        val clean = packId.trim().ifEmpty { VoicePackManager.MODE_AUTO }
        if (VoicePackManager.selectPack(appContext, clean)) {
            neuralTtsStatus.value = "Voice source set to ${VoicePackManager.activeTtsSummary(appContext)}."
            liveVoice.refreshEnvironment()
            settingsRevision.update { it + 1 }
        }
    }

    internal fun downloadNeuralTtsPack(packId: String) {
        scope.launch(Dispatchers.Main.immediate) {
            if (neuralTtsDownloading.value) return@launch
            val clean = packId.trim()
            val spec = VoicePackManager.specFor(appContext, clean)
            if (spec == null || spec.url.isBlank()) {
                neuralTtsStatus.value = "Unknown neural voice pack."
                settingsRevision.update { it + 1 }
                return@launch
            }
            neuralTtsDownloading.value = true
            neuralTtsDownloadingId.value = spec.id
            neuralTtsProgress.value = 0
            neuralTtsStatus.value = "Downloading ${spec.displayName}…"
            neuralTtsJob?.cancel()
            neuralTtsJob = launch {
                try {
                    VoicePackManager.downloadPack(appContext, spec.id) { pct -> neuralTtsProgress.value = pct }
                    VoicePackManager.selectPack(appContext, spec.id)
                    neuralTtsProgress.value = 100
                    neuralTtsStatus.value = "${spec.displayName} ready offline."
                } catch (e: CancellationException) {
                    neuralTtsStatus.value = "Voice pack download cancelled."
                    throw e
                } catch (e: Exception) {
                    neuralTtsStatus.value = e.message ?: "Voice pack download failed."
                } finally {
                    neuralTtsDownloading.value = false
                    neuralTtsDownloadingId.value = ""
                    liveVoice.refreshEnvironment()
                    settingsRevision.update { it + 1 }
                }
            }
        }
    }

    internal fun cancelNeuralTtsDownload() {
        scope.launch(Dispatchers.Main.immediate) {
            VoicePackManager.cancelDownload()
            neuralTtsJob?.cancel()
            neuralTtsJob = null
            neuralTtsDownloading.value = false
            neuralTtsDownloadingId.value = ""
            neuralTtsProgress.value = 0
            neuralTtsStatus.value = "Voice pack download cancelled."
            settingsRevision.update { it + 1 }
        }
    }

    internal fun removeNeuralTtsPack(packId: String) {
        scope.launch(Dispatchers.Main.immediate) {
            val clean = packId.trim()
            if (neuralTtsDownloading.value && neuralTtsDownloadingId.value == clean) {
                VoicePackManager.cancelDownload()
                neuralTtsJob?.cancel()
                neuralTtsJob = null
                neuralTtsDownloading.value = false
                neuralTtsDownloadingId.value = ""
            }
            VoicePackManager.removePack(appContext, clean)
            neuralTtsStatus.value = "Removed neural voice pack."
            liveVoice.refreshEnvironment()
            settingsRevision.update { it + 1 }
        }
    }

    internal fun importLocalVoice() {
        runOnMain { hostCallbacks.importLocalVoice() }
    }

    internal fun selectEdgeTtsVoice(voiceName: String) {
        val clean = voiceName.trim()
        if (EdgeTtsClient.selectEdgeVoice(appContext, clean)) {
            neuralTtsStatus.value = "Edge Neural voice set to $clean."
            liveVoice.refreshEnvironment()
            settingsRevision.update { it + 1 }
        }
    }

    internal fun fetchEdgeTtsVoices() {
        edgeVoicesJob?.cancel()
        edgeVoicesJob = scope.launch(Dispatchers.Main.immediate) {
            neuralTtsStatus.value = "Refreshing Microsoft Edge Neural voices…"
            try {
                val voices = EdgeTtsClient.fetchEdgeVoices()
                dispatchOrBuffer(
                    "edgeVoices",
                    WebUiStateMapper.buildEdgeVoicesJson(voices).toString(),
                    bufferIfNotReady = false,
                )
                val msg = "Loaded ${voices.size} Edge Neural voices."
                neuralTtsStatus.value = msg
                emitNotice(msg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errMsg = e.message ?: "Failed to refresh Edge Neural voices."
                neuralTtsStatus.value = errMsg
                emitNotice(errMsg)
            } finally {
                settingsRevision.update { it + 1 }
            }
        }
    }

    internal fun saveCustomTtsConfig(
        endpoint: String,
        apiKey: String,
        model: String,
        voice: String,
        format: String,
        clearKey: Boolean,
    ) {
        scope.launch(Dispatchers.Main.immediate) {
            try {
                val saved = withContext(Dispatchers.IO) {
                    CustomTtsClient.saveConfig(
                        context = app,
                        endpoint = endpoint,
                        apiKey = apiKey,
                        model = model,
                        voice = voice,
                        format = format,
                        clearKey = clearKey,
                    )
                }
                val msg = if (clearKey) {
                    "Custom TTS API saved (API key cleared)."
                } else {
                    "Custom TTS API saved (${saved.model} · ${saved.format})."
                }
                neuralTtsStatus.value = msg
                emitNotice(msg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errMsg = e.message ?: "Invalid Custom TTS configuration."
                neuralTtsStatus.value = errMsg
                emitNotice(errMsg)
            } finally {
                liveVoice.refreshEnvironment()
                settingsRevision.update { it + 1 }
            }
        }
    }

    internal fun testVoiceSource(sourceId: String) {
        voiceTestJob?.cancel()
        voiceTestJob = scope.launch(Dispatchers.Main.immediate) {
            neuralTtsStatus.value = "Testing voice…"
            try {
                val result = VoicePackManager.testVoiceSource(appContext, sourceId)
                neuralTtsStatus.value = result.message
                emitNotice(result.message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errMsg = e.message ?: "Voice test failed."
                neuralTtsStatus.value = errMsg
                emitNotice(errMsg)
            } finally {
                settingsRevision.update { it + 1 }
            }
        }
    }

    internal fun setTtsSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.85f, 1.35f)
        IslandAppearance.prefs(appContext).edit().putFloat(IslandSpeech.SPEED_KEY, clamped).apply()
        settingsRevision.update { it + 1 }
    }

    internal fun selectTtsVoice(voiceName: String) {
        scope.launch(Dispatchers.Main.immediate) {
            val clean = voiceName.trim()
            val editor = IslandAppearance.prefs(appContext).edit()
            if (clean.isEmpty()) editor.remove(IslandSpeech.VOICE_KEY) else editor.putString(IslandSpeech.VOICE_KEY, clean)
            editor.apply()
            settingsRevision.update { it + 1 }
            if (clean.isNotEmpty()) {
                val speech = ensureTtsSampleSpeech()
                val choices = runCatching { speech.choices() }.getOrDefault(emptyList())
                val chosen = choices.firstOrNull { it.name == clean }
                val text = if (chosen?.locale?.language == "hi") {
                    "नमस्ते, मैं आपकी मदद के लिए तैयार हूँ।"
                } else {
                    "Hi, I'm ready to help."
                }
                speech.say(text, clean)
            }
        }
    }

    internal fun playTtsSample(voiceName: String) {
        scope.launch(Dispatchers.Main.immediate) {
            val prefs = IslandAppearance.prefs(appContext)
            val chosenName = voiceName.trim().takeIf { it.isNotEmpty() }
                ?: prefs.getString(IslandSpeech.VOICE_KEY, null)
            val speech = ensureTtsSampleSpeech()
            val choices = runCatching { speech.choices() }.getOrDefault(emptyList())
            val chosen = choices.firstOrNull { it.name == chosenName }
            val text = if (chosen?.locale?.language == "hi") {
                "Arre yaar, main aapki madad ke liye ready hoon!"
            } else {
                "Hi, I'm ready to help."
            }
            speech.say(text, chosenName)
            if (uiReady.get()) {
                evaluateReceive("ttsVoices", WebUiStateMapper.buildTtsVoicesJson(choices).toString())
            }
        }
    }

    internal fun loadInstalledApps() {
        scope.launch(Dispatchers.Main.immediate) {
            val apps = vm.getInstalledApps()
            dispatchOrBuffer(
                "apps",
                WebUiStateMapper.buildAppsJson(apps).toString(),
                bufferIfNotReady = false,
            )
        }
    }

    internal fun launchApp(packageName: String, className: String) {
        runOnMain {
            val component = if (className.contains('/')) {
                ComponentName.unflattenFromString(className) ?: ComponentName(packageName, className)
            } else {
                ComponentName(packageName, className)
            }
            launchComponent(component)
        }
    }

    private fun launchComponent(component: ComponentName) {
        try {
            val intent = Intent.makeMainActivity(component).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: RuntimeException) {
            vm.notice.value = "This app could not be opened"
        }
    }

    private fun openYouTubeSearchSafe(query: String): Boolean {
        val url = Uri.Builder()
            .scheme("https")
            .authority("www.youtube.com")
            .appendPath("results")
            .appendQueryParameter("search_query", query)
            .build()
        val ytIntent = Intent(Intent.ACTION_VIEW, url).setPackage("com.google.android.youtube").apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(ytIntent)
            true
        } catch (_: Exception) {
            val fallback = Intent(Intent.ACTION_VIEW, url).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(fallback)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private suspend fun buildCurrentStateJsonString(): String {
        val photos = vm.selectedPhotos.value
        val photoPairs = photos.map { uri ->
            uri.toString() to WebUiStateMapper.prepareThumbnailDataUrl(appContext, uri)
        }
        return withContext(Dispatchers.Default) {
            WebUiStateMapper.buildAppStateJson(
                context = appContext,
                night = vm.night.value,
                orbStyle = vm.orbStyle.value,
                busy = vm.busy.value,
                items = vm.items.value,
                latestMood = vm.latestMood.value,
                latestSentPromptId = vm.latestSentPrompt.value,
                outgoingPrompt = vm.outgoingPrompt.value,
                guardianStats = GuardianManager.stats.value,
                localStyle = vm.localStyle.value,
                styleLearning = vm.styleLearning.value,
                universalMemoryPrompt = vm.universalMemoryPrompt,
                capabilityCatalog = vm.capabilityCatalog,
                selectedPhotoThumbnails = photoPairs,
                proposal = vm.proposal.value,
                sheetRaw = vm.sheet.value,
                sheetKind = vm.sheetKind.value,
                activeProactiveAlert = Alerts.activeProactiveAlert.value,
                rescheduleTargetId = rescheduleTargetId.value,
                exactAlarmNeeded = Alerts.exactAlarmPromptNeeded.value,
                readingMessageId = replyReader.activeMessageId.value,
                islandActive = VoiceIslandService.active.value,
                islandStatus = VoiceIslandService.status.value,
                whisperDownloading = whisperDownloading.value,
                whisperProgress = whisperProgress.value,
                llmDownloading = llmDownloading.value,
                llmProgress = llmProgress.value,
                llmStatus = llmStatus.value,
                reminderPlaybackResult = ReminderSpeechService.lastResult.value,
                llmDownloadingModelId = llmDownloadingModelId.value,
                neuralTtsDownloading = neuralTtsDownloading.value,
                neuralTtsDownloadingId = neuralTtsDownloadingId.value,
                neuralTtsProgress = neuralTtsProgress.value,
                neuralTtsStatus = neuralTtsStatus.value,
            ).toString()
        }
    }

    private fun dispatchOrBuffer(
        eventType: String,
        payloadJson: String,
        bufferIfNotReady: Boolean,
    ) {
        if (uiReady.get() && webView != null) {
            evaluateReceive(eventType, payloadJson)
        } else if (bufferIfNotReady) {
            synchronized(pendingLock) {
                pendingEvents.addLast(eventType to payloadJson)
                while (pendingEvents.size > 32) {
                    pendingEvents.removeFirst()
                }
            }
        }
    }

    private fun evaluateReceive(eventType: String, payloadJson: String) {
        val js = "window.__TASKAI__ && window.__TASKAI__.receive(${JSONObject.quote(eventType)}, ${JSONObject.quote(payloadJson)})"
        runOnMain {
            webView?.evaluateJavascript(js, null)
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
