package dev.taskai

import android.app.*
import android.Manifest
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.util.concurrent.atomic.AtomicBoolean
import android.content.*
import android.graphics.PixelFormat
import android.widget.LinearLayout
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow

internal object IslandTranscript {
    val pending = MutableStateFlow<String?>(null)
}

class VoiceIslandService : Service() {
    companion object {
        val active = MutableStateFlow(false)
        private const val CHANNEL = "voice_island"
        private const val NOTIFICATION = 301
        const val START_VOICE = "dev.taskai.START_ISLAND_VOICE"
        val launchResult = MutableStateFlow<Boolean?>(null)
        val status = MutableStateFlow("")
        private const val STOP = "dev.taskai.STOP_ISLAND"
    }

    private var pill: LinearLayout? = null
    @Volatile private var bars: IslandBars? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: Job? = null
    private val done = AtomicBoolean(false)
    private var recording = false
    private var labelView: android.widget.TextView? = null
    private var stopView: android.widget.TextView? = null
    private var visualMode = IslandBars.Mode.IDLE
    private var latestTranscript = ""
    private val speech by lazy { IslandSpeech(this) }
    private var speechInitialized = false
    private val idleType get() = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0

    private fun notification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Task AI Island", NotificationManager.IMPORTANCE_LOW))
    }

    private fun foreground(useMic: Boolean = false) {
        notification()
        val stop = PendingIntent.getService(this, 1, Intent(this, javaClass).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, IslandVoiceActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Task AI Island")
            .setContentText(status.value.ifBlank { "Tap to talk, or turn off Island." })
            .setStyle(NotificationCompat.BigTextStyle().bigText(status.value.ifBlank { "Tap to talk, or turn off Island." }))
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(0, "Turn off", stop)
        if (latestTranscript.isNotBlank() && !useMic) {
            val chat = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(0, "Review in Chat", chat)
        }
        val mic = if (useMic && Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        ServiceCompat.startForeground(this, NOTIFICATION, builder.build(), idleType or mic)
    }

    private fun updateState(label: String, mode: IslandBars.Mode, mic: Boolean = false) {
        status.value = label
        visualMode = mode
        renderMode()
        refreshPosition()
        pill?.contentDescription = when (mode) {
            IslandBars.Mode.LISTENING -> "Finish recording"
            IslandBars.Mode.BUSY -> "Cancel voice processing"
            else -> "Talk to Task AI"
        }
        runCatching { foreground(mic) }
    }

    private fun renderMode() {
        bars?.mode = visualMode
        labelView?.apply {
            text = when (visualMode) {
                IslandBars.Mode.LISTENING -> "Listening…"
                IslandBars.Mode.BUSY -> "Transcribing…"
                else -> ""
            }
            visibility = if (text.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        }
        stopView?.visibility = if (visualMode == IslandBars.Mode.LISTENING) android.view.View.VISIBLE else android.view.View.GONE
    }

    private var periodDraft: String? = null

    private suspend fun autoAlarm(app: TaskApp, plan: dev.taskai.domain.Plan?): String? {
        if (plan?.kind != Alerts.voiceKind || !appearance.getBoolean(IslandAppearance.AUTO_ALARMS, false)) return null
        val due = requireNotNull(plan.due)
        return try {
            Alerts.createDeviceAlarm(app, due)
            "I set your Task AI alarm for " + timestamp(due) + "."
        } catch (e: IllegalStateException) {
            "Alarm not set. " + (e.message ?: "Check Island settings.")
        } catch (_: IllegalArgumentException) {
            "Alarm not set. Choose a future time."
        } catch (_: SecurityException) {
            "Alarm not set. Allow exact alarms in Island settings."
        }
    }

    private fun startVoice() {
        if (session?.isActive == true) {
            launchResult.value = true
            return
        }
        val cloud = appearance.getBoolean(IslandAppearance.CLOUD_INPUT, false)
        if (!OfflineVoice.ready(this) && !cloud) {
            updateState("Download a Whisper model or enable Gemini transcription in Island settings.", IslandBars.Mode.IDLE)
            launchResult.value = false
            return
        }
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            launchResult.value = false
            return
        }
        try {
            foreground(useMic = true)
        } catch (_: SecurityException) {
            updateState("Android blocked microphone access. Tap Island to retry.", IslandBars.Mode.IDLE)
            launchResult.value = false
            return
        }
        done.set(false)
        recording = true
        updateState("Listening. Tap again when done.", IslandBars.Mode.LISTENING, mic = true)
        launchResult.value = true
        session = scope.launch {
            try {
                val app = application as TaskApp
                val transcript = OfflineVoice.captureAndTranscribe(app, done::get, cloud, { level ->
                    bars?.sample(level)
                }) {
                    android.os.Handler(mainLooper).post {
                        if (session?.isActive == true && recording) {
                            recording = false
                            updateState("Transcribing…", IslandBars.Mode.BUSY)
                        }
                    }
                }.trim()
                ensureActive()
                check(transcript.isNotBlank()) { "No speech recognized. Tap to try again." }
                if (transcript.trim().trimEnd('.', '!', '।').lowercase() in
                    setOf("shut down", "shutdown", "stop listening", "band karo", "बंद करो")) {
                    latestTranscript = ""
                    periodDraft = null
                    updateState("Voice session closed.", IslandBars.Mode.IDLE)
                    return@launch
                }
                latestTranscript = transcript.take(1600)
                val commandText = periodDraft?.let {
                    dev.taskai.domain.DeviceCommands.completePeriod(it, transcript)
                } ?: transcript
                val result = resolveDeviceCommand(app, commandText, java.time.ZonedDateTime.now())
                val command = (result as? dev.taskai.domain.DeviceCommands.Result.Ready)?.plan
                val clarification = result as? dev.taskai.domain.DeviceCommands.Result.Clarify
                periodDraft = clarification?.meridiemDraft
                val alarmConfirmation = autoAlarm(app, command)
                if (alarmConfirmation != null || clarification != null) {
                    latestTranscript = ""
                } else if (command != null) {
                    IslandTranscript.pending.value = commandText.take(1600)
                }
                val reply = alarmConfirmation ?: clarification?.question ?: if (command != null) {
                    if (transcript.any { it in 'ऀ'..'ॿ' }) "मैंने आपकी बात सुन ली। चैट में जाकर अनुरोध की पुष्टि करें।"
                    else "I heard your request. Open Chat to review and confirm it."
                } else if (appearance.getBoolean(IslandAppearance.ANSWER_CLOUD, false) && app.gemini.configured.first()) {
                    IslandTranscript.pending.value = commandText.take(1600)
                    app.gemini.answer(transcript, "Reply conversationally in the user's language using at most two short sentences suitable for speech. You cannot change apps or perform actions. Never claim you created an alarm, reminder or schedule. Ask the user to review their request in Chat for actions.", emptyList())
                } else {
                    val offlineBrain = runCatching {
                        val entries = app.entries.first()
                        app.brain.processChat(commandText, dev.taskai.domain.LocalStyle(), entries, emptyList(), java.time.ZonedDateTime.now())
                    }.getOrNull()
                    val smartReply = offlineBrain?.reply?.takeIf { it.isNotBlank() }
                    if (offlineBrain?.plan != null) {
                        IslandTranscript.pending.value = commandText.take(1600)
                        latestTranscript = commandText.take(1600)
                        if (transcript.any { it in 'ऀ'..'ॿ' }) "मैंने आपकी बात सुन ली। चैट में जाकर पुष्टि करें।"
                        else "I prepared your request. Open Chat to review and confirm it."
                    } else if (smartReply != null) {
                        latestTranscript = ""
                        app.add("You", commandText.take(1600))
                        app.add("Assistant", smartReply)
                        smartReply.take(260)
                    } else {
                        IslandTranscript.pending.value = commandText.take(1600)
                        if (transcript.any { it in 'ऀ'..'ॿ' }) "मैंने आपकी बात सुन ली। ट्रांसक्रिप्ट चैट में तैयार है।"
                        else "I heard you. Your transcript is ready in Chat."
                    }
                }
                speechInitialized = true
                val spoken = if (appearance.getBoolean(IslandAppearance.NEURAL_VOICE, false) && app.gemini.configured.first()) {
                    try {
                        speech.sayNeural(app.gemini.speech(reply))
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        speech.say(reply)
                    }
                } else speech.say(reply)
                val transcriptNote = latestTranscript.takeIf(String::isNotBlank)?.let { "\nTranscript: $it" }.orEmpty()
                updateState(reply + if (spoken) transcriptNote else
                    "\nInstall a Hindi or English offline voice to hear replies.$transcriptNote", IslandBars.Mode.IDLE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateState(e.message ?: "Voice session failed. Tap to retry.", IslandBars.Mode.IDLE)
            } catch (_: LinkageError) {
                updateState("Whisper could not load on this phone. Try a different model or Gemini.", IslandBars.Mode.IDLE)
            } finally {
                recording = false
            }
        }
    }

    private fun cancelVoice() {
        done.set(true)
        session?.cancel()
        session = null
        recording = false
        if (speechInitialized) speech.stop()
    }

    private fun tap() {
        if (recording && !done.get()) {
            done.set(true)
        } else if (recording) {
            return
        } else if (session?.isActive == true) {
            cancelVoice()
            updateState("Voice session cancelled.", IslandBars.Mode.IDLE)
        } else if (speechInitialized && speech.talking()) {
            speech.stop()
        } else {
            launchResult.value = null
            runCatching {
                startActivity(Intent(this, IslandVoiceActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            }.onFailure { updateState("Could not open microphone access. Try from Island settings.", IslandBars.Mode.IDLE) }
        }
    }
    private val positionListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == IslandAppearance.OFFSET_KEY || key == IslandAppearance.WIDTH_KEY) refreshPosition()
    }
    private val appearance by lazy { IslandAppearance.prefs(this) }

    private fun position(params: WindowManager.LayoutParams) {
        val idleWidth = appearance.getInt(IslandAppearance.WIDTH_KEY, IslandAppearance.WIDTH).coerceIn(88, 152)
        val size = when (visualMode) {
            IslandBars.Mode.LISTENING -> 222
            IslandBars.Mode.BUSY -> 186
            else -> idleWidth
        }
        val height = if (visualMode == IslandBars.Mode.IDLE) IslandAppearance.HEIGHT else 48
        params.width = dp(size)
        params.height = dp(height)
        val offset = appearance.getInt(IslandAppearance.OFFSET_KEY, 0).coerceIn(0, IslandAppearance.MAX_OFFSET)
        if (Build.VERSION.SDK_INT >= 30) {
            val insets = windows.currentWindowMetrics.windowInsets
            val top = insets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars() or
                android.view.WindowInsets.Type.displayCutout()).top
            params.y = (if (visualMode == IslandBars.Mode.IDLE)
                maxOf(0, (top - dp(IslandAppearance.HEIGHT)) / 2) else top + dp(4)) + dp(offset)
        } else {
            params.y = dp(offset)
        }
    }

    private fun refreshPosition() {
        val view = pill ?: return
        val params = view.layoutParams as WindowManager.LayoutParams
        position(params)
        if (view.isAttachedToWindow) runCatching { windows.updateViewLayout(view, params) }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshPosition()
    }
    private var listeningScreenEvents = false
    private val windows by lazy { getSystemService(WindowManager::class.java) }
    private val screenEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                cancelVoice()
                if (active.value) updateState("", IslandBars.Mode.IDLE)
                removePill()
            } else showPill()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == START_VOICE) {
            startVoice()
        } else if (!active.value) {
            foreground()
        }
        if (!listeningScreenEvents) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            androidx.core.content.ContextCompat.registerReceiver(
                this, screenEvents, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
            appearance.registerOnSharedPreferenceChangeListener(positionListener)
            listeningScreenEvents = true
        }
        active.value = true
        showPill()
        return START_STICKY
    }

    private fun showPill() {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (locked || !getSystemService(PowerManager::class.java).isInteractive) {
            removePill()
            return
        }
        if (pill != null) return
        val button = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
            elevation = dp(3).toFloat()
            background = IslandAppearance.surface(this@VoiceIslandService)
            addView(PearlOrbView(this@VoiceIslandService), LinearLayout.LayoutParams(dp(21), dp(21)))
            addView(android.view.View(this@VoiceIslandService), LinearLayout.LayoutParams(0, 1, 1f))
            val waveform = IslandBars(this@VoiceIslandService)
            bars = waveform
            val stateText = android.widget.TextView(this@VoiceIslandService).apply {
                setTextColor(0xFF202534.toInt())
                textSize = 12f
                setSingleLine()
                visibility = android.view.View.GONE
            }
            labelView = stateText
            addView(stateText, LinearLayout.LayoutParams(0, -2, 8f))
            addView(waveform, LinearLayout.LayoutParams(dp(30), dp(19)))
            val stop = android.widget.TextView(this@VoiceIslandService).apply {
                text = "■"
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(0xFFAE5348.toInt())
                contentDescription = "Stop recording"
                visibility = android.view.View.GONE
                setOnClickListener { if (recording) done.set(true) }
            }
            stopView = stop
            addView(stop, LinearLayout.LayoutParams(dp(44), dp(44)))
            contentDescription = "Talk to Task AI"
            setOnClickListener {
                if (!getSystemService(KeyguardManager::class.java).isKeyguardLocked) tap()
            }
        }
        val params = WindowManager.LayoutParams(dp(IslandAppearance.WIDTH), dp(IslandAppearance.HEIGHT),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            if (Build.VERSION.SDK_INT >= 30) {
                setFitInsetsTypes(0)
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        position(params)
        try {
            windows.addView(button, params)
            pill = button
            renderMode()
        } catch (_: SecurityException) {
            stopSelf()
        } catch (_: WindowManager.BadTokenException) {
            stopSelf()
        }
    }

    private fun dp(value: Int) = IslandAppearance.dp(this, value)

    private fun removePill() {
        val attached = pill ?: return
        pill = null
        bars = null
        labelView = null
        stopView = null
        try {
            windows.removeViewImmediate(attached)
        } catch (_: IllegalArgumentException) {
            // The window was already removed by Android.
        }
    }

    override fun onDestroy() {
        cancelVoice()
        scope.cancel()
        if (speechInitialized) speech.close()
        removePill()
        if (listeningScreenEvents) {
            unregisterReceiver(screenEvents)
            appearance.unregisterOnSharedPreferenceChangeListener(positionListener)
        }
        active.value = false
        super.onDestroy()
    }
}
