package dev.taskai

import android.Manifest
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class VoicePhase { IDLE, LISTENING, TRANSCRIBING, THINKING, SPEAKING }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LiveVoiceSheet(
    vm: AssistantVM,
    userName: String? = null,
    onSystemDictate: () -> Unit,
    onOpenVoiceSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember(context) { IslandAppearance.prefs(context) }
    val speech = remember(context) { IslandSpeech(context) }
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var phase by remember { mutableStateOf(VoicePhase.IDLE) }
    var statusText by remember { mutableStateOf("Warming up local voice engine…") }
    var lastUserText by remember { mutableStateOf("") }
    var lastReplyText by remember { mutableStateOf("") }
    var audioLevel by remember { mutableFloatStateOf(0f) }
    var loopRunning by remember { mutableStateOf(false) }
    var stopCurrentMic by remember { mutableStateOf(false) }
    var greetedSession by remember { mutableStateOf(false) }

    var autoLoop by remember { mutableStateOf(prefs.getBoolean(VoicePackManager.PREF_LIVE_LOOP, true)) }
    var bargeIn by remember { mutableStateOf(prefs.getBoolean(VoicePackManager.PREF_BARGE_IN, false)) }
    val systemMicAvailable = remember(context) { SpeechRecognizer.isRecognitionAvailable(context) }
    var whisperReady by remember { mutableStateOf(OfflineVoice.ready(context)) }
    var instantMic by remember {
        mutableStateOf(
            systemMicAvailable && prefs.getBoolean(OfflineVoice.PREF_INSTANT_MIC, true)
        )
    }

    var downloadingWhisper by remember { mutableStateOf(false) }
    var whisperProgress by remember { mutableIntStateOf(0) }

    val selectedWhisper = remember { OfflineVoice.selected(context) }
    val canStartVoice = hasMicPermission && ((instantMic && systemMicAvailable) || whisperReady)

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasMicPermission = granted
        if (granted && ((instantMic && systemMicAvailable) || whisperReady)) {
            stopCurrentMic = false
            loopRunning = true
        } else if (!granted) {
            statusText = "Microphone permission is required for live voice conversation."
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            stopCurrentMic = true
            loopRunning = false
            vm.bargeIn()
            speech.close()
        }
    }

    LaunchedEffect(Unit) {
        // Pre-warm offline TTS + Whisper + OfflineBrain in parallel on launch.
        launch(Dispatchers.IO) {
            runCatching { (context.applicationContext as TaskApp).brain.warmUp() }
            if (whisperReady) OfflineVoice.warmUp(context.applicationContext)
        }
        launch { speech.warmUp() }
        if (!hasMicPermission) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else if ((instantMic && systemMicAvailable) || whisperReady) {
            loopRunning = true
        } else {
            statusText = if (systemMicAvailable) {
                "Download Hinglish Whisper or use System Mic to start talking."
            } else {
                "Download Hinglish Whisper (57 MB) for offline hands-free voice chat."
            }
        }
    }

    LaunchedEffect(loopRunning) {
        if (!loopRunning) {
            phase = VoicePhase.IDLE
            audioLevel = 0f
            return@LaunchedEffect
        }
        var emptyTurns = 0
        try {
            // Speak the opening greeting cleanly BEFORE opening SpeechRecognizer/AudioRecord
            // so the microphone never picks up and transcribes Task AI's own greeting.
            if (!greetedSession) {
                greetedSession = true
                val audioMgr = context.getSystemService(AudioManager::class.java)
                val notifMgr = context.getSystemService(NotificationManager::class.java)
                val audible = audioMgr?.ringerMode == AudioManager.RINGER_MODE_NORMAL &&
                    (notifMgr?.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL ||
                        notifMgr?.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
                if (audible) {
                    val cleanName = userName?.trim()?.takeIf { it.isNotBlank() }
                    val greeting = if (cleanName != null) "Hi $cleanName, I'm listening." else "Hi, I'm listening."
                    phase = VoicePhase.SPEAKING
                    statusText = greeting
                    lastReplyText = greeting
                    speech.sayBlocking(greeting, mood = "NEUTRAL") { lvl ->
                        mainHandler.post { audioLevel = lvl }
                    }
                    if (!loopRunning) return@LaunchedEffect
                }
            }

            while (loopRunning) {
                val useInstant = instantMic && systemMicAvailable
                if (!hasMicPermission || (!useInstant && !whisperReady)) {
                    loopRunning = false
                    break
                }
                stopCurrentMic = false
                phase = VoicePhase.LISTENING
                statusText = if (useInstant) {
                    "Listening (Instant Mode) — speak naturally…"
                } else {
                    "Listening with Silero VAD — speak in Hinglish or English…"
                }

                val transcript = try {
                    if (useInstant) {
                        OfflineVoice.captureWithSystemMic(
                            context = context.applicationContext,
                            stopped = { stopCurrentMic || !loopRunning },
                            onPartial = { partial ->
                                if (partial.isNotBlank()) mainHandler.post { statusText = "Heard: ${partial.take(70)}" }
                            },
                        ) { lvl ->
                            mainHandler.post { audioLevel = lvl }
                        }.trim()
                    } else {
                        OfflineVoice.captureAndTranscribe(
                            context = context.applicationContext,
                            stopped = { stopCurrentMic || !loopRunning },
                            onLevel = { lvl -> mainHandler.post { audioLevel = lvl } },
                            onDecode = {
                                mainHandler.post {
                                    phase = VoicePhase.TRANSCRIBING
                                    statusText = "Decoding speech…"
                                }
                                scope.launch { IslandSpeech.playSoftAckChime() }
                            },
                        ).trim()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (useInstant && whisperReady) {
                        instantMic = false
                        statusText = "System Mic unavailable offline — switching to Offline Whisper…"
                        continue
                    }
                    statusText = e.message ?: "No clear speech detected — tap Start Talking to speak."
                    loopRunning = false
                    break
                }

                if (transcript.isBlank()) {
                    emptyTurns++
                    if (!autoLoop || emptyTurns >= 2) {
                        statusText = "No speech heard — tap Start Talking whenever ready."
                        loopRunning = false
                        break
                    }
                    statusText = "Didn't catch that — speak now…"
                    delay(40)
                    continue
                }
                emptyTurns = 0

                lastUserText = transcript
                val normalizedEnd = transcript.trim().trimEnd('.', '!', '।').lowercase()
                if (normalizedEnd in setOf("stop", "bye", "good bye", "goodbye", "shut down", "shutdown", "stop listening", "band karo", "bas karo", "बंद करो")) {
                    statusText = "Live voice ended."
                    loopRunning = false
                    break
                }

                phase = VoicePhase.THINKING
                audioLevel = 0f
                statusText = "Replying…"

                var replyMood = vm.latestMood.value
                val streamedFlow = vm.streamVoiceReply(
                    raw = transcript,
                    onMood = { replyMood = it },
                    onFinalText = { finalTxt ->
                        mainHandler.post { lastReplyText = finalTxt }
                    },
                )
                if (streamedFlow == null) {
                    statusText = "Tap Start Talking for your next turn."
                    loopRunning = false
                    break
                }

                var interrupted = false
                coroutineScope {
                    val bargeJob = if (bargeIn && loopRunning) {
                        launch {
                            OfflineVoice.monitorSpeechBargeIn(context.applicationContext) {
                                interrupted = true
                                vm.bargeIn()
                                speech.stop()
                            }
                        }
                    } else null
                    try {
                        speech.speakStreamed(
                            clauses = streamedFlow,
                            mood = replyMood,
                            onFirstAudio = {
                                mainHandler.post {
                                    phase = VoicePhase.SPEAKING
                                    statusText = "Speaking…"
                                }
                            },
                            onAudioLevel = { lvl ->
                                mainHandler.post { audioLevel = lvl }
                            },
                        )
                    } finally {
                        bargeJob?.cancel()
                    }
                }

                if (!loopRunning) break
                if (interrupted) {
                    statusText = "Interrupted — listening…"
                    delay(40)
                    continue
                }
                if (!autoLoop) {
                    loopRunning = false
                    statusText = "Tap Start Talking for your next turn."
                    break
                }
                delay(40)
            }
        } catch (e: CancellationException) {
            vm.bargeIn()
            speech.stop()
            throw e
        } finally {
            phase = VoicePhase.IDLE
            audioLevel = 0f
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            stopCurrentMic = true
            loopRunning = false
            vm.bargeIn()
            speech.stop()
            onDismiss()
        },
        containerColor = panel.copy(.96f),
        contentColor = ink,
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Live Local Voice",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        stopCurrentMic = true
                        loopRunning = false
                        vm.bargeIn()
                        speech.stop()
                        onDismiss()
                        onOpenVoiceSettings()
                    }) { Text("Voice Studio") }
                    IconButton(onClick = {
                        stopCurrentMic = true
                        loopRunning = false
                        vm.bargeIn()
                        speech.stop()
                        onDismiss()
                    }) { Icon(Icons.Outlined.Close, "Close live voice") }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val sttBadge = when {
                        instantMic && systemMicAvailable -> "STT: Instant Mic"
                        whisperReady -> "STT: ${selectedWhisper.id}"
                        systemMicAvailable -> "STT: System Mic"
                        else -> "STT: Setup Whisper"
                    }
                    val llmReady = remember { LocalLlmEngine.isEnabled(context) }
                    val activeLlmLabel = remember(llmReady) { LocalLlmEngine.activeLlmLabel(context) }
                    SuggestionChip(
                        onClick = {
                            if (systemMicAvailable && whisperReady) {
                                instantMic = !instantMic
                                prefs.edit().putBoolean(OfflineVoice.PREF_INSTANT_MIC, instantMic).apply()
                                stopCurrentMic = true
                                loopRunning = false
                            }
                        },
                        label = { Text(sttBadge, style = MaterialTheme.typography.labelSmall) },
                    )
                    SuggestionChip(onClick = {}, label = { Text("Silero VAD", style = MaterialTheme.typography.labelSmall) })
                    SuggestionChip(onClick = {}, label = { Text("TTS: Local Voice", style = MaterialTheme.typography.labelSmall) })
                    if (llmReady && activeLlmLabel.isNotBlank()) {
                        SuggestionChip(onClick = {}, label = { Text(activeLlmLabel, style = MaterialTheme.typography.labelSmall) })
                    }
                }

                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Orb(
                        76.dp,
                        animated = phase != VoicePhase.IDLE,
                        style = when (phase) {
                            VoicePhase.LISTENING -> OrbStyle.Listening
                            VoicePhase.SPEAKING -> OrbStyle.Composing
                            else -> OrbStyle.Listening
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(statusText, style = MaterialTheme.typography.bodyMedium, color = ink.copy(.84f))
                    if (phase == VoicePhase.LISTENING || phase == VoicePhase.SPEAKING) {
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { audioLevel.coerceIn(0.06f, 1f) },
                            modifier = Modifier.fillMaxWidth(0.55f),
                        )
                    }
                }

                if (lastUserText.isNotBlank() || lastReplyText.isNotBlank()) {
                    Glass(Modifier.fillMaxWidth()) {
                        if (lastUserText.isNotBlank()) Text("You: $lastUserText", style = MaterialTheme.typography.bodySmall, color = cyan)
                        if (lastReplyText.isNotBlank()) Text("Task AI: ${lastReplyText.take(240)}", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                if (!whisperReady) {
                    Glass(Modifier.fillMaxWidth()) {
                        Text(
                            if (systemMicAvailable) {
                                "Download Hinglish Whisper (57 MB) for offline hands-free voice chat, or use Android System Mic now."
                            } else {
                                "Download Hinglish Whisper (57 MB) for 100% offline hands-free voice chat on this device."
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (downloadingWhisper) {
                            LinearProgressIndicator(progress = { whisperProgress / 100f }, modifier = Modifier.fillMaxWidth())
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = !downloadingWhisper,
                                onClick = {
                                    downloadingWhisper = true
                                    whisperProgress = 0
                                    scope.launch {
                                        try {
                                            OfflineVoice.install(context.applicationContext, selectedWhisper) { whisperProgress = it }
                                            whisperReady = true
                                            if (hasMicPermission) loopRunning = true
                                        } catch (e: Exception) {
                                            statusText = e.message ?: "Whisper download failed."
                                        } finally {
                                            downloadingWhisper = false
                                        }
                                    }
                                },
                            ) { Text(if (downloadingWhisper) "$whisperProgress%" else "Get Hinglish Mic (57 MB)") }
                            if (systemMicAvailable) {
                                OutlinedButton(onClick = {
                                    stopCurrentMic = true
                                    loopRunning = false
                                    vm.bargeIn()
                                    speech.stop()
                                    onDismiss()
                                    onSystemDictate()
                                }) { Text("System Mic") }
                            }
                        }
                    }
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                        enabled = canStartVoice,
                        onClick = {
                            when (phase) {
                                VoicePhase.LISTENING -> stopCurrentMic = true
                                VoicePhase.SPEAKING -> {
                                    vm.bargeIn()
                                    speech.stop()
                                }
                                VoicePhase.IDLE -> {
                                    stopCurrentMic = false
                                    loopRunning = true
                                }
                                else -> {
                                    stopCurrentMic = true
                                    loopRunning = false
                                    vm.bargeIn()
                                    speech.stop()
                                }
                            }
                        },
                    ) {
                        Text(
                            when (phase) {
                                VoicePhase.LISTENING -> "Finish Turn"
                                VoicePhase.SPEAKING -> "Interrupt"
                                VoicePhase.IDLE -> "Start Talking"
                                else -> "Stop"
                            }
                        )
                    }
                    if (loopRunning) {
                        OutlinedButton(
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            onClick = {
                                stopCurrentMic = true
                                loopRunning = false
                                vm.bargeIn()
                                speech.stop()
                            },
                        ) { Text("End Session") }
                    }
                }

                if (systemMicAvailable && whisperReady) {
                    Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Instant Mic (fast reply vs Whisper)", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Switch(checked = instantMic, onCheckedChange = {
                            instantMic = it
                            prefs.edit().putBoolean(OfflineVoice.PREF_INSTANT_MIC, it).apply()
                            stopCurrentMic = true
                            loopRunning = false
                        })
                    }
                }
                Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Continuous conversation loop", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(checked = autoLoop, onCheckedChange = {
                        autoLoop = it
                        prefs.edit().putBoolean(VoicePackManager.PREF_LIVE_LOOP, it).apply()
                    })
                }
                Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Hands-free interrupt (use earphones)", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(checked = bargeIn, onCheckedChange = {
                        bargeIn = it
                        prefs.edit().putBoolean(VoicePackManager.PREF_BARGE_IN, it).apply()
                    })
                }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}
