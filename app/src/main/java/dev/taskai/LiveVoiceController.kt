package dev.taskai

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.speech.SpeechRecognizer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class LiveVoicePhase { IDLE, LISTENING, TRANSCRIBING, THINKING, SPEAKING }

data class VoiceUiState(
    val open: Boolean = false,
    val phase: LiveVoicePhase = LiveVoicePhase.IDLE,
    val statusText: String = "Warming up local voice engine…",
    val audioLevel: Float = 0f,
    val lastUserText: String = "",
    val lastReplyText: String = "",
    val partialText: String = "",
    val hasMicPermission: Boolean = false,
    val systemMicAvailable: Boolean = false,
    val whisperReady: Boolean = false,
    val selectedWhisperId: String = "",
    val instantMic: Boolean = false,
    val autoLoop: Boolean = true,
    val bargeIn: Boolean = false,
    val llmReady: Boolean = false,
    val activeLlmLabel: String = "",
    val activeTtsLabel: String = "",
    val downloadingWhisper: Boolean = false,
    val whisperProgress: Int = 0,
)

class LiveVoiceController(
    context: Context,
    private val vm: AssistantVM,
    private val scope: CoroutineScope,
    private val onRequestMicPermission: () -> Unit = {},
    private val onSystemDictate: () -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val prefs = IslandAppearance.prefs(appContext)
    private var speech: IslandSpeech? = null
    private var loopJob: Job? = null
    private var downloadJob: Job? = null
    private val sessionGeneration = AtomicLong(0L)

    @Volatile private var loopRunning = false
    @Volatile private var stopCurrentMic = false
    @Volatile private var greetedSession = false
    @Volatile private var currentUserName: String? = null

    private val _state = MutableStateFlow(readEnvironmentState(open = false))
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    private fun ensureSpeech(): IslandSpeech =
        speech ?: IslandSpeech(appContext).also { speech = it }

    private fun readEnvironmentState(
        open: Boolean,
        previous: VoiceUiState? = null,
    ): VoiceUiState {
        val systemMic = runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)
        val hasMic = runCatching { OfflineVoice.hasMicPermission(appContext) }.getOrDefault(false)
        val selected = OfflineVoice.selected(appContext)
        val whisperReady = OfflineVoice.ready(appContext, selected)
        val instant = systemMic && (!whisperReady || prefs.getBoolean(OfflineVoice.PREF_INSTANT_MIC, true))
        val autoLoop = prefs.getBoolean(VoicePackManager.PREF_LIVE_LOOP, true)
        val bargeIn = prefs.getBoolean(VoicePackManager.PREF_BARGE_IN, false)
        val llmReady = LocalLlmEngine.isEnabled(appContext)
        val activeLlmLabel = LocalLlmEngine.activeLlmLabel(appContext)
        val activeTtsLabel = VoicePackManager.activeTtsShortLabel(appContext)

        return (previous ?: VoiceUiState()).copy(
            open = open,
            hasMicPermission = hasMic,
            systemMicAvailable = systemMic,
            whisperReady = whisperReady,
            selectedWhisperId = selected.id,
            instantMic = instant,
            autoLoop = autoLoop,
            bargeIn = bargeIn,
            llmReady = llmReady,
            activeLlmLabel = activeLlmLabel,
            activeTtsLabel = activeTtsLabel,
        )
    }

    fun refreshEnvironment() {
        _state.update { current -> readEnvironmentState(open = current.open, previous = current) }
    }

    fun open(userName: String? = null) {
        currentUserName = userName?.trim()?.takeIf { it.isNotBlank() }
            ?: GuardianManager.savedUserName(appContext)
        greetedSession = false

        val refreshed = readEnvironmentState(open = true, previous = _state.value).copy(
            phase = LiveVoicePhase.IDLE,
            audioLevel = 0f,
            partialText = "",
            statusText = "Warming up local voice engine…",
        )
        _state.value = refreshed

        // Pre-warm offline TTS + Whisper + OfflineBrain in parallel on open.
        scope.launch(Dispatchers.IO) {
            runCatching { (appContext as? TaskApp)?.brain?.warmUp() }
            runCatching { VoicePackManager.warmUpIfInstalled(appContext) }
            if (OfflineVoice.ready(appContext)) {
                runCatching { OfflineVoice.warmUp(appContext) }
            }
        }
        scope.launch { runCatching { ensureSpeech().warmUp() } }

        if (!refreshed.hasMicPermission) {
            _state.update {
                it.copy(statusText = "Microphone permission is required for live voice conversation.")
            }
            onRequestMicPermission()
        } else if ((refreshed.instantMic && refreshed.systemMicAvailable) || refreshed.whisperReady) {
            startLoop()
        } else {
            val hint = if (refreshed.systemMicAvailable) {
                "Download Hinglish Whisper or use System Mic to start talking."
            } else {
                "Download Hinglish Whisper (57 MB) for offline hands-free voice chat."
            }
            _state.update { it.copy(statusText = hint) }
        }
    }

    fun onMicPermissionResult(granted: Boolean) {
        val updated = readEnvironmentState(open = _state.value.open, previous = _state.value)
            .copy(hasMicPermission = granted)
        _state.value = updated
        if (!updated.open) return
        if (granted && ((updated.instantMic && updated.systemMicAvailable) || updated.whisperReady)) {
            startLoop()
        } else if (!granted) {
            _state.update {
                it.copy(statusText = "Microphone permission is required for live voice conversation.")
            }
        }
    }

    fun primaryAction() {
        val current = _state.value
        val canStart = current.hasMicPermission &&
            ((current.instantMic && current.systemMicAvailable) || current.whisperReady)
        when (current.phase) {
            LiveVoicePhase.LISTENING -> stopCurrentMic = true
            LiveVoicePhase.SPEAKING -> {
                vm.bargeIn()
                speech?.stop()
            }
            LiveVoicePhase.IDLE -> {
                if (!current.hasMicPermission) {
                    onRequestMicPermission()
                } else if (canStart) {
                    startLoop()
                } else {
                    _state.update {
                        it.copy(
                            statusText = if (current.systemMicAvailable) {
                                "Download Hinglish Whisper or use System Mic to start talking."
                            } else {
                                "Download Hinglish Whisper (57 MB) for offline hands-free voice chat."
                            }
                        )
                    }
                }
            }
            LiveVoicePhase.TRANSCRIBING, LiveVoicePhase.THINKING -> endSession()
        }
    }

    fun endSession() {
        sessionGeneration.incrementAndGet()
        stopCurrentMic = true
        loopRunning = false
        loopJob?.cancel()
        loopJob = null
        vm.bargeIn()
        speech?.stop()
        _state.update {
            it.copy(
                phase = LiveVoicePhase.IDLE,
                audioLevel = 0f,
                partialText = "",
            )
        }
    }

    fun close() {
        endSession()
        greetedSession = false
        _state.update { it.copy(open = false) }
    }

    fun systemDictate() {
        close()
        onSystemDictate()
    }

    fun downloadWhisper() {
        if (_state.value.downloadingWhisper) return
        val selected = OfflineVoice.selected(appContext)
        _state.update {
            it.copy(
                downloadingWhisper = true,
                whisperProgress = 0,
                selectedWhisperId = selected.id,
            )
        }
        downloadJob?.cancel()
        downloadJob = scope.launch {
            try {
                OfflineVoice.install(appContext, selected) { pct ->
                    _state.update { it.copy(whisperProgress = pct) }
                }
                val updated = _state.updateAndReturn {
                    it.copy(
                        whisperReady = true,
                        whisperProgress = 100,
                    )
                }
                if (updated.open && updated.hasMicPermission && !loopRunning) {
                    startLoop()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(statusText = e.message ?: "Whisper download failed.")
                }
            } finally {
                _state.update { it.copy(downloadingWhisper = false) }
            }
        }
    }

    fun setInstantMic(enabled: Boolean) {
        val effective = enabled && _state.value.systemMicAvailable
        prefs.edit().putBoolean(OfflineVoice.PREF_INSTANT_MIC, effective).apply()
        endSession()
        _state.update { it.copy(instantMic = effective) }
    }

    fun setAutoLoop(enabled: Boolean) {
        prefs.edit().putBoolean(VoicePackManager.PREF_LIVE_LOOP, enabled).apply()
        _state.update { it.copy(autoLoop = enabled) }
    }

    fun setBargeIn(enabled: Boolean) {
        prefs.edit().putBoolean(VoicePackManager.PREF_BARGE_IN, enabled).apply()
        _state.update { it.copy(bargeIn = enabled) }
    }

    fun release() {
        downloadJob?.cancel()
        downloadJob = null
        close()
        speech?.close()
        speech = null
    }

    private fun safeLevel(lvl: Float): Float =
        if (lvl.isFinite()) lvl.coerceIn(0f, 1f) else 0f

    private fun startLoop() {
        val myGen = sessionGeneration.incrementAndGet()
        loopJob?.cancel()
        stopCurrentMic = false
        loopRunning = true
        val activeSpeech = runCatching { ensureSpeech() }.getOrNull()

        loopJob = scope.launch {
            var emptyTurns = 0
            try {
                // Speak opening greeting cleanly BEFORE opening SpeechRecognizer/AudioRecord
                // so the microphone never picks up and transcribes Task AI's own greeting.
                if (!greetedSession && activeSpeech != null && sessionGeneration.get() == myGen) {
                    greetedSession = true
                    val audioMgr = appContext.getSystemService(AudioManager::class.java)
                    val notifMgr = appContext.getSystemService(NotificationManager::class.java)
                    val filter = notifMgr?.currentInterruptionFilter
                    val audible = audioMgr?.ringerMode == AudioManager.RINGER_MODE_NORMAL &&
                        (filter == NotificationManager.INTERRUPTION_FILTER_ALL ||
                            filter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
                    if (audible) {
                        val cleanName = currentUserName?.trim()?.takeIf { it.isNotBlank() }
                        val greeting = if (cleanName != null) "Hi $cleanName, I'm listening." else "Hi, I'm listening."
                        if (sessionGeneration.get() == myGen) {
                            _state.update {
                                it.copy(
                                    phase = LiveVoicePhase.SPEAKING,
                                    statusText = greeting,
                                    lastReplyText = greeting,
                                )
                            }
                        }
                        try {
                            activeSpeech.sayBlocking(greeting, mood = "NEUTRAL") { lvl ->
                                if (sessionGeneration.get() == myGen) {
                                    _state.update { it.copy(audioLevel = safeLevel(lvl)) }
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            // Do not abort listening if the optional greeting fails to synthesize.
                        }
                        if (!loopRunning || sessionGeneration.get() != myGen) return@launch
                        // Let audio HAL finish releasing output before opening SpeechRecognizer/AudioRecord.
                        delay(120)
                    }
                }

                while (loopRunning && isActive && sessionGeneration.get() == myGen) {
                    val snapshot = _state.value
                    val useInstant = snapshot.instantMic && snapshot.systemMicAvailable
                    if (!snapshot.hasMicPermission || (!useInstant && !snapshot.whisperReady)) {
                        if (sessionGeneration.get() == myGen) loopRunning = false
                        break
                    }
                    stopCurrentMic = false
                    if (sessionGeneration.get() == myGen) {
                        _state.update {
                            it.copy(
                                phase = LiveVoicePhase.LISTENING,
                                partialText = "",
                                statusText = if (useInstant) {
                                    "Listening (Instant Mode) — speak naturally…"
                                } else {
                                    "Listening with Silero VAD — speak in Hinglish or English…"
                                },
                            )
                        }
                    }

                    val transcript = try {
                        if (useInstant) {
                            OfflineVoice.captureWithSystemMic(
                                context = appContext,
                                stopped = { stopCurrentMic || !loopRunning || sessionGeneration.get() != myGen },
                                onPartial = { partial ->
                                    if (partial.isNotBlank() && sessionGeneration.get() == myGen) {
                                        _state.update {
                                            it.copy(
                                                partialText = partial,
                                                statusText = "Heard: ${partial.take(70)}",
                                            )
                                        }
                                    }
                                },
                            ) { lvl ->
                                if (sessionGeneration.get() == myGen) {
                                    _state.update { it.copy(audioLevel = safeLevel(lvl)) }
                                }
                            }.trim()
                        } else {
                            OfflineVoice.captureAndTranscribe(
                                context = appContext,
                                stopped = { stopCurrentMic || !loopRunning || sessionGeneration.get() != myGen },
                                onLevel = { lvl ->
                                    if (sessionGeneration.get() == myGen) {
                                        _state.update { it.copy(audioLevel = safeLevel(lvl)) }
                                    }
                                },
                                onDecode = {
                                    if (sessionGeneration.get() == myGen) {
                                        _state.update {
                                            it.copy(
                                                phase = LiveVoicePhase.TRANSCRIBING,
                                                statusText = "Decoding speech…",
                                            )
                                        }
                                        scope.launch { IslandSpeech.playSoftAckChime() }
                                    }
                                },
                            ).trim()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        if (sessionGeneration.get() != myGen) break
                        if (useInstant && _state.value.whisperReady) {
                            _state.update {
                                it.copy(
                                    instantMic = false,
                                    statusText = "System Mic unavailable offline — switching to Offline Whisper…",
                                )
                            }
                            delay(80)
                            continue
                        }
                        _state.update {
                            it.copy(statusText = t.message ?: "Voice input unavailable — tap Start Talking or System Mic.")
                        }
                        loopRunning = false
                        break
                    }

                    if (sessionGeneration.get() != myGen) break

                    if (transcript.isBlank()) {
                        emptyTurns++
                        if (!_state.value.autoLoop || emptyTurns >= 2) {
                            if (sessionGeneration.get() == myGen) {
                                _state.update {
                                    it.copy(statusText = "No speech heard — tap Start Talking whenever ready.")
                                }
                                loopRunning = false
                            }
                            break
                        }
                        if (sessionGeneration.get() == myGen) {
                            _state.update {
                                it.copy(
                                    statusText = "Didn't catch that — speak now…",
                                    partialText = "",
                                )
                            }
                        }
                        delay(40)
                        continue
                    }
                    emptyTurns = 0

                    if (sessionGeneration.get() != myGen) break
                    _state.update { it.copy(lastUserText = transcript, partialText = "") }
                    val normalizedEnd = transcript.trim().trimEnd('.', '!', '।').lowercase()
                    if (normalizedEnd in END_PHRASES) {
                        if (sessionGeneration.get() == myGen) {
                            _state.update { it.copy(statusText = "Live voice ended.") }
                            loopRunning = false
                        }
                        break
                    }

                    if (sessionGeneration.get() != myGen) break
                    _state.update {
                        it.copy(
                            phase = LiveVoicePhase.THINKING,
                            audioLevel = 0f,
                            statusText = "Replying…",
                        )
                    }

                    var replyMood = vm.latestMood.value
                    val streamedFlow = try {
                        vm.streamVoiceReply(
                            raw = transcript,
                            onMood = { replyMood = it },
                            onFinalText = { finalTxt ->
                                if (sessionGeneration.get() == myGen) {
                                    _state.update { it.copy(lastReplyText = finalTxt) }
                                }
                            },
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        if (sessionGeneration.get() == myGen) {
                            _state.update { it.copy(statusText = t.message ?: "Could not generate a reply.") }
                            loopRunning = false
                        }
                        break
                    }
                    if (streamedFlow == null) {
                        if (sessionGeneration.get() == myGen) {
                            _state.update { it.copy(statusText = "Tap Start Talking for your next turn.") }
                            loopRunning = false
                        }
                        break
                    }

                    var interrupted = false
                    try {
                        coroutineScope {
                            val bargeJob = if (_state.value.bargeIn && loopRunning && sessionGeneration.get() == myGen) {
                                launch {
                                    runCatching {
                                        OfflineVoice.monitorSpeechBargeIn(appContext) {
                                            if (sessionGeneration.get() == myGen) {
                                                interrupted = true
                                                vm.bargeIn()
                                                activeSpeech?.stop()
                                            }
                                        }
                                    }
                                }
                            } else null
                            val flowCollected = AtomicBoolean(false)
                            val trackedFlow = flow {
                                flowCollected.set(true)
                                streamedFlow.collect { emit(it) }
                            }
                            try {
                                activeSpeech?.speakStreamed(
                                    clauses = trackedFlow,
                                    mood = replyMood,
                                    onFirstAudio = {
                                        if (sessionGeneration.get() == myGen) {
                                            _state.update {
                                                it.copy(
                                                    phase = LiveVoicePhase.SPEAKING,
                                                    statusText = "Speaking…",
                                                )
                                            }
                                        }
                                    },
                                    onAudioLevel = { lvl ->
                                        if (sessionGeneration.get() == myGen) {
                                            _state.update { it.copy(audioLevel = safeLevel(lvl)) }
                                        }
                                    },
                                )
                            } finally {
                                bargeJob?.cancel()
                                if (!flowCollected.get()) {
                                    // Drain flow cleanly so AssistantVM saves reply text and resets busy even on early TTS exit.
                                    if (currentCoroutineContext().isActive) {
                                        withContext(NonCancellable) {
                                            runCatching { streamedFlow.collect { } }
                                        }
                                    } else {
                                        runCatching { streamedFlow.collect { } }
                                    }
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        if (sessionGeneration.get() == myGen) {
                            _state.update { it.copy(statusText = t.message ?: "Voice playback interrupted.") }
                            loopRunning = false
                        }
                        break
                    }

                    if (!loopRunning || sessionGeneration.get() != myGen) break
                    if (interrupted) {
                        _state.update { it.copy(statusText = "Interrupted — listening…") }
                        delay(40)
                        continue
                    }
                    if (!_state.value.autoLoop) {
                        loopRunning = false
                        _state.update { it.copy(statusText = "Tap Start Talking for your next turn.") }
                        break
                    }
                    delay(40)
                }
            } catch (e: CancellationException) {
                if (sessionGeneration.get() == myGen) {
                    vm.bargeIn()
                    activeSpeech?.stop()
                }
                throw e
            } catch (t: Throwable) {
                if (sessionGeneration.get() == myGen) {
                    vm.bargeIn()
                    activeSpeech?.stop()
                    _state.update { it.copy(statusText = t.message ?: "Voice session paused — tap Start Talking to retry.") }
                }
            } finally {
                if (sessionGeneration.get() == myGen) {
                    loopRunning = false
                    if (loopJob === currentCoroutineContext()[Job]) {
                        loopJob = null
                    }
                    _state.update {
                        it.copy(
                            phase = LiveVoicePhase.IDLE,
                            audioLevel = 0f,
                            partialText = "",
                        )
                    }
                }
            }
        }
    }

    private inline fun MutableStateFlow<VoiceUiState>.updateAndReturn(
        transform: (VoiceUiState) -> VoiceUiState,
    ): VoiceUiState {
        while (true) {
            val prev = value
            val next = transform(prev)
            if (compareAndSet(prev, next)) return next
        }
    }

    private companion object {
        val END_PHRASES = setOf(
            "stop",
            "bye",
            "good bye",
            "goodbye",
            "shut down",
            "shutdown",
            "stop listening",
            "band karo",
            "bas karo",
            "बंद करो",
        )
    }
}
