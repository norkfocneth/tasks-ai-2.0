package dev.taskai

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun IslandSettings(vm: AssistantVM) {
    val context = LocalContext.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active by VoiceIslandService.active.collectAsStateWithLifecycle()
    var model by remember { mutableStateOf(OfflineVoice.selected(context)) }
    var modelMenu by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(OfflineVoice.ready(context)) }
    val voiceStatus by VoiceIslandService.status.collectAsStateWithLifecycle()
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val overlayGranted = remember(lifecycle) { Settings.canDrawOverlays(context) }
    val service = Intent(context, VoiceIslandService::class.java)
    val appearance = remember(context) { IslandAppearance.prefs(context) }
    var position by remember {
        mutableIntStateOf(appearance.getInt(IslandAppearance.OFFSET_KEY, 0).coerceIn(0, IslandAppearance.MAX_OFFSET))
    }
    var speakReply by remember { mutableStateOf(appearance.getBoolean(IslandAppearance.SPEAK_REPLY, false)) }
    var pillWidth by remember { mutableIntStateOf(appearance.getInt(IslandAppearance.WIDTH_KEY, IslandAppearance.WIDTH).coerceIn(88, 152)) }
    fun setPosition(offset: Int) {
        position = offset
        appearance.edit().putInt(IslandAppearance.OFFSET_KEY, offset).apply()
    }
    fun enableIsland() {
        try {
            ContextCompat.startForegroundService(context, service)
            message = ""
        } catch (_: Exception) {
            message = "Could not start Island. Try enabling it from this screen."
        }
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { enableIsland() }
    val overlay = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        message = if (Settings.canDrawOverlays(context)) "" else "Allow display over other apps to use the floating pill."
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 680.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Section("Voice Studio")
            Glass(Modifier.fillMaxWidth()) {
                Text("Tap the pill to talk", fontWeight = FontWeight.SemiBold)
                Text(
                    "Island stays available over supported apps while your phone is unlocked. 100% offline — the microphone starts only after a tap.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ink.copy(.78f),
                )
                if (!overlayGranted) {
                    Button(onClick = {
                        try {
                            overlay.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                        } catch (_: Exception) {
                            message = "Open Android Settings and allow Task AI to display over other apps."
                        }
                    }) { Text("Allow overlay") }
                } else {
                    Row(Modifier.defaultMinSize(minHeight = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Floating Island", Modifier.weight(1f))
                        Switch(checked = active, onCheckedChange = { enabled ->
                            if (!enabled) context.stopService(service)
                            else if (Build.VERSION.SDK_INT >= 33 &&
                                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                            ) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                            else enableIsland()
                        })
                    }
                }
            }
            Glass(Modifier.fillMaxWidth()) {
                Text("Island height", fontWeight = FontWeight.SemiBold)
                Text(if (position == 0) "Closest to the camera (default)" else "$position dp below default")
                Slider(
                    value = position.toFloat(),
                    onValueChange = { setPosition(kotlin.math.round(it).toInt()) },
                    valueRange = 0f..IslandAppearance.MAX_OFFSET.toFloat(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(enabled = position > 0, onClick = { setPosition((position - 4).coerceAtLeast(0)) }) { Text("Up") }
                    TextButton(
                        enabled = position < IslandAppearance.MAX_OFFSET,
                        onClick = { setPosition((position + 4).coerceAtMost(IslandAppearance.MAX_OFFSET)) },
                    ) { Text("Down") }
                    TextButton(enabled = position != 0, onClick = { setPosition(0) }) { Text("Reset") }
                }
            }
            Glass(Modifier.fillMaxWidth()) {
                Text("Island width: $pillWidth dp", fontWeight = FontWeight.SemiBold)
                Slider(
                    value = pillWidth.toFloat(),
                    onValueChange = {
                        pillWidth = kotlin.math.round(it).toInt().coerceIn(88, 152)
                        appearance.edit().putInt(IslandAppearance.WIDTH_KEY, pillWidth).apply()
                    },
                    valueRange = 88f..152f,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (voiceStatus.isNotBlank()) Glass(Modifier.fillMaxWidth()) { Text(voiceStatus) }
            Glass(Modifier.fillMaxWidth()) {
                Text("Offline Voice & Replies", fontWeight = FontWeight.SemiBold)
                Row(Modifier.defaultMinSize(minHeight = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Speak replies from Island", Modifier.weight(1f))
                    Switch(checked = speakReply, onCheckedChange = {
                        speakReply = it
                        appearance.edit().putBoolean(IslandAppearance.SPEAK_REPLY, it).apply()
                    })
                }
                Text(
                    "Uses your phone's local Hindi/English speech engine with zero cloud calls.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ink.copy(.76f),
                )
                HorizontalDivider(color = edge.copy(.48f), modifier = Modifier.padding(vertical = 8.dp))
                SilentModeComingSoonRow()
            }
            Glass(Modifier.fillMaxWidth()) {
                Text("Whisper recognition model", fontWeight = FontWeight.SemiBold)
                Box {
                    TextButton(enabled = !downloading, onClick = { modelMenu = true }) {
                        Text("${model.id} · ${model.sizeLabel} ▾")
                    }
                    DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                        OfflineVoice.models.forEach { candidate ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "${candidate.id} · ${candidate.sizeLabel}" +
                                            if (candidate.englishOnly) " · English" else " · Multilingual"
                                    )
                                },
                                onClick = {
                                    modelMenu = false
                                    model = candidate
                                    appearance.edit().putString(OfflineVoice.MODEL_KEY, candidate.id).apply()
                                    ready = OfflineVoice.ready(context, candidate)
                                },
                            )
                        }
                    }
                }
                Text(if (ready) "Model ready for offline transcription." else "Download this model once. Try hinglish-swift-q5_1 or base for Hinglish.")
                Text("Large models can be slow or run out of memory on phones.", style = MaterialTheme.typography.bodySmall, color = ink.copy(.76f))
                if (downloading) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                Button(enabled = !downloading, onClick = {
                    if (ready) {
                        if (active) context.startActivity(Intent(context, IslandVoiceActivity::class.java))
                        else message = "Turn on Floating Island first."
                    } else {
                        downloading = true
                        progress = 0
                        message = ""
                        scope.launch {
                            try {
                                OfflineVoice.install(context.applicationContext, model) { progress = it }
                                ready = true
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                message = e.message ?: "Download failed. Try again."
                            } finally {
                                downloading = false
                            }
                        }
                    }
                }) { Text(if (ready) "Try voice" else if (downloading) "Downloading…" else "Download model") }
            }
            var autoAlarms by remember { mutableStateOf(appearance.getBoolean(IslandAppearance.AUTO_ALARMS, false)) }
            val exactAlarmAccess = remember(lifecycle) { Alerts.canScheduleVoice(context) }
            Glass(Modifier.fillMaxWidth()) {
                Row(Modifier.defaultMinSize(minHeight = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Auto-set clear voice alarms", Modifier.weight(1f))
                    Switch(checked = autoAlarms, onCheckedChange = {
                        autoAlarms = it
                        appearance.edit().putBoolean(IslandAppearance.AUTO_ALARMS, it).apply()
                    })
                }
                Text(
                    "Example: Set an alarm for tomorrow morning 5 AM. Task AI uses its own audible alarm notification and confirms the date and time.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ink.copy(.76f),
                )
                if (!exactAlarmAccess && Build.VERSION.SDK_INT >= 31) {
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
                            )
                        }.onFailure { message = "Open Android Settings → Alarms & reminders and allow Task AI." }
                    }) { Text("Allow exact alarms") }
                }
                TextButton(onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    )
                }) { Text("Alarm notification settings") }
            }
            var liveLoop by remember { mutableStateOf(appearance.getBoolean(IslandAppearance.LIVE_LOOP, false)) }
            var liveBargeIn by remember { mutableStateOf(appearance.getBoolean(IslandAppearance.BARGE_IN, false)) }
            Glass(Modifier.fillMaxWidth()) {
                Text("Hybrid Live Mode", fontWeight = FontWeight.SemiBold)
                Row(Modifier.defaultMinSize(minHeight = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Continuous Island voice loop", Modifier.weight(1f))
                    Switch(checked = liveLoop, onCheckedChange = {
                        liveLoop = it
                        appearance.edit().putBoolean(IslandAppearance.LIVE_LOOP, it).apply()
                    })
                }
                Row(Modifier.defaultMinSize(minHeight = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Interrupt mid-speech (Silero VAD)", Modifier.weight(1f))
                    Switch(checked = liveBargeIn, onCheckedChange = {
                        liveBargeIn = it
                        appearance.edit().putBoolean(IslandAppearance.BARGE_IN, it).apply()
                    })
                }
                Text(
                    "Silero VAD is bundled inside the APK for auto turn detection and speech barge-in.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ink.copy(.76f),
                )
            }
            LocalLlmStudioCard()
            IslandVoicePicker()
            if (message.isNotBlank()) Text(message)
        }
    }
}

@Composable
internal fun SilentModeComingSoonRow() {
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Voice in Silent Mode", fontWeight = FontWeight.Medium)
            Text(
                "Respects phone silent & DND mode automatically for now",
                style = MaterialTheme.typography.bodySmall,
                color = ink.copy(.72f),
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.background(rose.copy(alpha = 0.14f), RoundedCornerShape(50))
                .border(1.dp, rose.copy(alpha = 0.45f), RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 5.dp),
        ) {
            Text("Coming Soon", style = MaterialTheme.typography.labelSmall, color = rose, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun LocalLlmStudioCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var downloaded by remember { mutableStateOf(LocalLlmEngine.isDownloaded(context)) }
    var customImported by remember { mutableStateOf(LocalLlmEngine.isCustomImported(context)) }
    var enabled by remember { mutableStateOf(IslandAppearance.prefs(context).getBoolean(LocalLlmEngine.PREF_ENABLED, true)) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("") }
    val nativeReady = remember { LlamaBridge.isAvailable() }

    val ggufPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    LocalLlmEngine.importCustomGguf(context.applicationContext, uri)
                    downloaded = LocalLlmEngine.isDownloaded(context)
                    customImported = LocalLlmEngine.isCustomImported(context)
                    status = "Imported fine-tuned Hinglish GGUF successfully!"
                } catch (e: Exception) {
                    status = e.message ?: "Could not import GGUF."
                }
            }
        }
    }

    Glass(Modifier.fillMaxWidth()) {
        Text("Tier-2 Offline Generative LLM (llama.cpp)", fontWeight = FontWeight.SemiBold)
        Text(
            "Runs Qwen2.5-0.5B-Instruct Q4 (or your custom fine-tuned Hinglish GGUF) 100% locally via ARM64 NDK for open-ended human conversations.",
            style = MaterialTheme.typography.bodySmall,
            color = ink.copy(.76f),
        )
        Row(Modifier.defaultMinSize(minHeight = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    !nativeReady -> "Native engine initializing on ARM64"
                    customImported -> "Active: Custom Fine-Tuned Hinglish GGUF"
                    downloaded -> "Active: Qwen2.5-0.5B-Instruct (${LocalLlmEngine.SIZE_LABEL})"
                    else -> "Optional download · ${LocalLlmEngine.SIZE_LABEL}"
                },
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
            )
            Switch(checked = enabled && downloaded, enabled = downloaded, onCheckedChange = {
                enabled = it
                LocalLlmEngine.setEnabled(context, it)
            })
        }
        if (downloading) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!downloaded || !customImported) {
                Button(
                    enabled = !downloading,
                    onClick = {
                        if (!downloaded) {
                            downloading = true
                            progress = 0
                            status = ""
                            scope.launch {
                                try {
                                    LocalLlmEngine.downloadDefaultModel(context.applicationContext) { progress = it }
                                    downloaded = true
                                    LocalLlmEngine.setEnabled(context, true)
                                    enabled = true
                                    status = "Qwen2.5-0.5B Q4 ready offline!"
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    status = e.message ?: "Download failed."
                                } finally {
                                    downloading = false
                                }
                            }
                        } else {
                            ggufPicker.launch(arrayOf("*/*"))
                        }
                    },
                ) {
                    Text(
                        when {
                            downloading -> "Downloading $progress%…"
                            !downloaded -> "Download Qwen 0.5B (${LocalLlmEngine.SIZE_LABEL})"
                            else -> "Import Hinglish GGUF"
                        }
                    )
                }
            }
            if (!downloaded) {
                OutlinedButton(enabled = !downloading, onClick = { ggufPicker.launch(arrayOf("*/*")) }) {
                    Text("Import .gguf")
                }
            } else {
                TextButton(
                    enabled = !downloading,
                    onClick = {
                        scope.launch {
                            LocalLlmEngine.removeAllModels(context.applicationContext)
                            downloaded = false
                            customImported = false
                            status = "Removed local GGUF model."
                        }
                    },
                ) { Text("Remove") }
            }
        }
        if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun IslandVoicePicker() {
    val context = LocalContext.current
    val prefs = remember(context) { IslandAppearance.prefs(context) }
    val speech = remember(context) { IslandSpeech(context) }
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(prefs.getString(IslandSpeech.VOICE_KEY, null)) }
    var voiceSpeed by remember { mutableStateOf(prefs.getFloat(IslandSpeech.SPEED_KEY, 1.06f)) }
    var menu by remember { mutableStateOf(false) }

    val choices by produceState(emptyList<android.speech.tts.Voice>(), speech) { value = speech.choices() }
    LaunchedEffect(Unit) { VoicePackManager.clearLegacyVoicePacks(context.applicationContext) }
    DisposableEffect(speech) { onDispose { speech.close() } }

    Glass(Modifier.fillMaxWidth()) {
        Text("Fast Built-In Phone Voice (0 MB · <0.2s latency)", fontWeight = FontWeight.SemiBold)
        Text(
            "Uses your phone's tuned Hindi/English speech engine with Devanagari Hinglish pronunciation and mood prosody—zero heavy downloads.",
            style = MaterialTheme.typography.bodySmall,
            color = ink.copy(.76f),
        )
        Text("Speaking speed: ${"%.2f".format(voiceSpeed)}x", style = MaterialTheme.typography.bodySmall)
        Slider(
            value = voiceSpeed,
            onValueChange = {
                voiceSpeed = it
                prefs.edit().putFloat(IslandSpeech.SPEED_KEY, it).apply()
            },
            valueRange = 0.85f..1.35f,
            steps = 9,
        )
    }

    Glass(Modifier.fillMaxWidth()) {
        Text("Offline Voice Selection", fontWeight = FontWeight.SemiBold)
        if (choices.isEmpty()) {
            Text(
                "Install Hindi or English voice data in Android text-to-speech settings for local playback.",
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            Box {
                TextButton(onClick = { menu = true }) {
                    Text(
                        choices.firstOrNull { it.name == selected }?.let { "Voice: ${it.locale.displayName} · ${it.name}" }
                            ?: "Voice: Automatic Hindi/English"
                    )
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    choices.forEachIndexed { index, voice ->
                        DropdownMenuItem(
                            text = { Text("${voice.locale.displayName} · Voice ${index + 1} · ${voice.name}") },
                            onClick = {
                                menu = false
                                selected = voice.name
                                prefs.edit().putString(IslandSpeech.VOICE_KEY, voice.name).apply()
                                scope.launch {
                                    speech.say(
                                        if (voice.locale.language == "hi") "नमस्ते, मैं आपकी मदद के लिए तैयार हूँ।"
                                        else "Hi, I'm ready to help.",
                                        voice.name,
                                    )
                                }
                            },
                        )
                    }
                }
            }
            TextButton(onClick = {
                scope.launch {
                    speech.say(
                        if (choices.firstOrNull { it.name == selected }?.locale?.language == "hi")
                            "Arre yaar, main aapki madad ke liye ready hoon!"
                        else "Hi, I'm ready to help."
                    )
                }
            }) { Text("Play sample") }
        }
    }
}

class IslandVoiceActivity : ComponentActivity() {
    private var requested = false
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) window.decorView.post { startSession() } else {
            VoiceIslandService.status.value = "Microphone permission is needed. Tap Island to try again."
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
        window.attributes = window.attributes.apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            width = IslandAppearance.dp(this@IslandVoiceActivity, 170)
            height = IslandAppearance.dp(this@IslandVoiceActivity, 42)
            y = IslandAppearance.dp(this@IslandVoiceActivity, 36)
        }
        setContent {
            OrbTheme(isSystemInDarkTheme()) {
                Glass(Modifier.fillMaxWidth()) {
                    Text("Starting microphone…", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (requested) return
        requested = true
        window.decorView.post {
            if (isFinishing || getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
                finish()
            } else if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                permission.launch(Manifest.permission.RECORD_AUDIO)
            } else startSession()
        }
    }

    private fun startSession() {
        lifecycleScope.launch {
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
            if (!VoiceIslandService.active.value) {
                finish()
                return@launch
            }
            VoiceIslandService.launchResult.value = null
            try {
                startService(
                    Intent(this@IslandVoiceActivity, VoiceIslandService::class.java)
                        .setAction(VoiceIslandService.START_VOICE)
                )
                withTimeoutOrNull(3500) { VoiceIslandService.launchResult.first { it != null } }
            } catch (_: SecurityException) {
                VoiceIslandService.status.value = "Android blocked microphone permission. Tap Island again."
            } catch (_: IllegalStateException) {
                VoiceIslandService.status.value = "Android blocked the voice session. Tap Island again."
            } finally {
                finish()
            }
        }
    }
}
