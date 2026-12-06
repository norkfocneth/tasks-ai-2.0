package dev.taskai

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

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
    private val sessionGeneration = AtomicLong(0L)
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
            val chat = PendingIntent.getActivity(
                this,
                3,
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE,
            )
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
        val systemMicAvailable = SpeechRecognizer.isRecognitionAvailable(this)
        val preferInstant = systemMicAvailable && appearance.getBoolean(OfflineVoice.PREF_INSTANT_MIC, true)
        if (!preferInstant && !OfflineVoice.ready(this)) {
            if (!systemMicAvailable) {
                updateState("Download a Whisper model in Voice Studio to use Island voice.", IslandBars.Mode.IDLE)
                launchResult.value = false
                return
            }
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
        } catch (e: IllegalStateException) {
            val msg = if (Build.VERSION.SDK_INT >= 31 && e is ForegroundServiceStartNotAllowedException) {
                "Android blocked background microphone start. Tap Island to retry."
            } else {
                "Could not start microphone session. Tap Island to retry."
            }
            updateState(msg, IslandBars.Mode.IDLE)
            launchResult.value = false
            return
        }
        done.set(false)
        recording = true
        updateState("Listening. Tap again when done.", IslandBars.Mode.LISTENING, mic = true)
        launchResult.value = true
        val myGen = sessionGeneration.incrementAndGet()
        session?.cancel()
        session = scope.launch {
            val app = application as TaskApp
            var continueLoop: Boolean
            do {
                if (sessionGeneration.get() != myGen) break
                continueLoop = false
                done.set(false)
                recording = true
                updateState("Listening. Tap again when done.", IslandBars.Mode.LISTENING, mic = true)
                try {
                    val hasSysMic = SpeechRecognizer.isRecognitionAvailable(app)
                    val wantInstant = (hasSysMic && appearance.getBoolean(OfflineVoice.PREF_INSTANT_MIC, true)) || !OfflineVoice.ready(app)
                    val transcript = if (wantInstant && hasSysMic) {
                        try {
                            OfflineVoice.captureWithSystemMic(
                                app,
                                { done.get() || sessionGeneration.get() != myGen },
                                null,
                            ) { level ->
                                if (sessionGeneration.get() == myGen) bars?.sample(level)
                            }.trim()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            if (sessionGeneration.get() != myGen) break
                            if (!OfflineVoice.ready(app)) throw t
                            OfflineVoice.captureAndTranscribe(
                                app,
                                { done.get() || sessionGeneration.get() != myGen },
                                { level ->
                                    if (sessionGeneration.get() == myGen) bars?.sample(level)
                                },
                            ) {
                                android.os.Handler(mainLooper).post {
                                    if (sessionGeneration.get() == myGen && session?.isActive == true && recording) {
                                        recording = false
                                        updateState("Transcribing…", IslandBars.Mode.BUSY)
                                    }
                                }
                            }.trim()
                        }
                    } else {
                        OfflineVoice.captureAndTranscribe(
                            app,
                            { done.get() || sessionGeneration.get() != myGen },
                            { level ->
                                if (sessionGeneration.get() == myGen) bars?.sample(level)
                            },
                        ) {
                            android.os.Handler(mainLooper).post {
                                if (sessionGeneration.get() == myGen && session?.isActive == true && recording) {
                                    recording = false
                                    updateState("Transcribing…", IslandBars.Mode.BUSY)
                                }
                            }
                        }.trim()
                    }
                    ensureActive()
                    if (sessionGeneration.get() != myGen) break
                    check(transcript.isNotBlank()) { "No speech recognized. Tap to try again." }
                    if (transcript.trim().trimEnd('.', '!', '।').lowercase() in
                        setOf("stop", "bye", "good bye", "goodbye", "shut down", "shutdown", "stop listening", "band karo", "bas karo", "बंद करो")
                    ) {
                        if (sessionGeneration.get() == myGen) {
                            latestTranscript = ""
                            periodDraft = null
                            updateState("Voice session closed.", IslandBars.Mode.IDLE)
                        }
                        break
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
                    var turnMood = "NEUTRAL"
                    val reply = alarmConfirmation ?: clarification?.question ?: if (command != null) {
                        if (transcript.any { it in 'ऀ'..'ॿ' }) "मैंने आपकी बात सुन ली। चैट में जाकर अनुरोध की पुष्टि करें।"
                        else "I heard your request. Open Chat to review and confirm it."
                    } else {
                        val offlineBrain = runCatching {
                            val entries = app.entries.first()
                            val savedAddr = GuardianManager.savedUserName(app).orEmpty()
                            app.brain.processChat(
                                commandText,
                                dev.taskai.domain.LocalStyle(address = savedAddr),
                                entries,
                                emptyList(),
                                java.time.ZonedDateTime.now(),
                            )
                        }.getOrNull()
                        ensureActive()
                        if (sessionGeneration.get() != myGen) break
                        turnMood = offlineBrain?.detectedMood ?: "NEUTRAL"
                        val smartReply = offlineBrain?.reply?.takeIf { it.isNotBlank() }
                        if (offlineBrain?.markDoneItem != null) {
                            val item = offlineBrain.markDoneItem!!
                            if (item.kind == dev.taskai.domain.SpokenReminder.kind) {
                                Alerts.finishSpoken(app, item.id)
                            } else {
                                Alerts.finish(app, item.id)
                            }
                            latestTranscript = ""
                            smartReply ?: "Marked done."
                        } else if (offlineBrain?.autoCommit == true && offlineBrain.plan != null) {
                            val p = offlineBrain.plan!!
                            val commitResult = runCatching {
                                if (p.kind == dev.taskai.domain.DeviceCommands.scheduledAlarm && p.due != null) {
                                    Alerts.createDeviceAlarm(app, p.due!!)
                                } else if (p.kind == dev.taskai.domain.SpokenReminder.kind && p.due != null) {
                                    Alerts.createSpoken(app, p.title, p.due!!, p.recurrenceRule)
                                } else if (p.kind in dev.taskai.domain.Deadlines.kinds && p.due != null) {
                                    val next = dev.taskai.domain.Deadlines.next(p.due!!, System.currentTimeMillis())
                                    val id = app.rows.insert(
                                        RowData(
                                            kind = p.kind,
                                            body = app.vault.seal(p.title),
                                            due = p.due,
                                            nextAlert = next,
                                            recurrenceRule = p.recurrenceRule,
                                        )
                                    )
                                    if (next != null) Alerts.schedule(app, id, next)
                                    runCatching { app.brain.recordItemCreated(id, p.kind, p.title, p.due) }
                                } else {
                                    val id = app.add(p.kind, p.title, p.due, p.recurrenceRule)
                                    if (p.kind == "Reminder" && p.due != null) Alerts.schedule(app, id, p.due!!)
                                    runCatching { app.brain.recordItemCreated(id, p.kind, p.title, p.due) }
                                }
                                offlineBrain.extraPlan?.let { ep ->
                                    if (ep.due != null) {
                                        val next = dev.taskai.domain.Deadlines.next(ep.due!!, System.currentTimeMillis())
                                        val id = app.rows.insert(
                                            RowData(
                                                kind = ep.kind,
                                                body = app.vault.seal(ep.title),
                                                due = ep.due,
                                                nextAlert = next,
                                                recurrenceRule = ep.recurrenceRule,
                                            )
                                        )
                                        if (next != null) Alerts.schedule(app, id, next)
                                        runCatching { app.brain.recordItemCreated(id, ep.kind, ep.title, ep.due) }
                                    }
                                }
                            }
                            if (commitResult.isSuccess) {
                                latestTranscript = ""
                                smartReply ?: "Saved!"
                            } else {
                                IslandTranscript.pending.value = commandText.take(1600)
                                latestTranscript = commandText.take(1600)
                                val errMsg = commitResult.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                                    ?: "Check permissions and review in Chat."
                                "Could not save automatically: $errMsg"
                            }
                        } else if (offlineBrain?.plan != null) {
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
                    ensureActive()
                    if (sessionGeneration.get() != myGen) break
                    speechInitialized = true
                    val isLiveLoop = appearance.getBoolean(IslandAppearance.LIVE_LOOP, false)
                    val enableBargeIn = isLiveLoop && appearance.getBoolean(IslandAppearance.BARGE_IN, false)
                    var bargedIn = false
                    val spoken = if (isLiveLoop) {
                        coroutineScope {
                            val bargeJob = if (enableBargeIn) {
                                launch {
                                    OfflineVoice.monitorSpeechBargeIn(app) {
                                        if (sessionGeneration.get() == myGen) {
                                            bargedIn = true
                                            speech.stop()
                                        }
                                    }
                                }
                            } else null
                            try {
                                speech.sayBlocking(reply, mood = turnMood) { lvl ->
                                    if (sessionGeneration.get() == myGen) bars?.sample(lvl)
                                }
                            } finally {
                                bargeJob?.cancel()
                            }
                        }
                    } else {
                        speech.say(reply, mood = turnMood)
                    }
                    if (sessionGeneration.get() == myGen) {
                        val transcriptNote = latestTranscript.takeIf(String::isNotBlank)?.let { "\nTranscript: $it" }.orEmpty()
                        updateState(
                            reply + if (spoken) transcriptNote else "\nInstall a Hindi or English offline voice to hear replies.$transcriptNote",
                            IslandBars.Mode.IDLE,
                        )
                    }
                    if (sessionGeneration.get() == myGen && isLiveLoop && (bargedIn || (command == null && spoken))) {
                        continueLoop = true
                        delay(180)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: LinkageError) {
                    if (sessionGeneration.get() == myGen) {
                        updateState("Voice engine could not load on this phone. Try Phone TTS in Voice Studio.", IslandBars.Mode.IDLE)
                    }
                } catch (t: Throwable) {
                    if (sessionGeneration.get() == myGen) {
                        updateState(
                            t.message?.takeIf { it.isNotBlank() } ?: "Voice session failed. Tap to retry.",
                            IslandBars.Mode.IDLE,
                        )
                    }
                } finally {
                    if (sessionGeneration.get() == myGen) {
                        recording = false
                    }
                }
            } while (continueLoop && scope.isActive && sessionGeneration.get() == myGen)
        }
    }

    private fun cancelVoice() {
        sessionGeneration.incrementAndGet()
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
                startActivity(
                    Intent(this, IslandVoiceActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                )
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
            val top = insets.getInsetsIgnoringVisibility(
                android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.displayCutout()
            ).top
            params.y = (
                if (visualMode == IslandBars.Mode.IDLE) maxOf(0, (top - dp(IslandAppearance.HEIGHT)) / 2)
                else top + dp(4)
                ) + dp(offset)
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
            runCatching { foreground() }.onFailure {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        if (!listeningScreenEvents) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            ContextCompat.registerReceiver(
                this, screenEvents, filter, ContextCompat.RECEIVER_NOT_EXPORTED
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
        val params = WindowManager.LayoutParams(
            dp(IslandAppearance.WIDTH),
            dp(IslandAppearance.HEIGHT),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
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
