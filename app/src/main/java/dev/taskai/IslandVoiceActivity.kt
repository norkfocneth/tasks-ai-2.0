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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun IslandSettings(configured: Boolean, manageKey: () -> Unit, vm: AssistantVM) {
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
    var cloudInput by remember { mutableStateOf(appearance.getBoolean(IslandAppearance.CLOUD_INPUT, false)) }
    val cloudVoice by vm.cloudVoice.collectAsStateWithLifecycle()
    var speakReply by remember { mutableStateOf(appearance.getBoolean(IslandAppearance.SPEAK_REPLY, false)) }
    var pillWidth by remember { mutableIntStateOf(appearance.getInt(IslandAppearance.WIDTH_KEY, IslandAppearance.WIDTH).coerceIn(88, 152)) }
    var cloudAnswer by remember { mutableStateOf(appearance.getBoolean(IslandAppearance.ANSWER_CLOUD, false)) }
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
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Section("Voice Island")
        Glass(Modifier.fillMaxWidth()) {
            Text("Tap the pill to talk")
            Text("Island stays available over supported apps while your phone is unlocked. The microphone starts only after a tap.")
            if (!overlayGranted) {
                Button(onClick = {
                    try {
                        overlay.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                    } catch (_: Exception) {
                        message = "Open Android Settings and allow Task AI to display over other apps."
                    }
                }) { Text("Allow overlay") }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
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
            Text("Island height")
            Text(if (position == 0) "Closest to the camera (default)" else "$position dp below default")
            Slider(
                value = position.toFloat(),
                onValueChange = { setPosition(kotlin.math.round(it).toInt()) },
                valueRange = 0f..IslandAppearance.MAX_OFFSET.toFloat(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(enabled = position > 0, onClick = { setPosition((position - 4).coerceAtLeast(0)) }) { Text("Up") }
                TextButton(enabled = position < IslandAppearance.MAX_OFFSET,
                    onClick = { setPosition((position + 4).coerceAtMost(IslandAppearance.MAX_OFFSET)) }) { Text("Down") }
                TextButton(enabled = position != 0, onClick = { setPosition(0) }) { Text("Reset") }
            }
        }
        Glass(Modifier.fillMaxWidth()) {
            Text("Island width: $pillWidth dp")
            Slider(value = pillWidth.toFloat(), onValueChange = {
                pillWidth = kotlin.math.round(it).toInt().coerceIn(88, 152)
                appearance.edit().putInt(IslandAppearance.WIDTH_KEY, pillWidth).apply()
            }, valueRange = 88f..152f, modifier = Modifier.fillMaxWidth())
        }
        if (voiceStatus.isNotBlank()) Glass(Modifier.fillMaxWidth()) { Text(voiceStatus) }
        Glass(Modifier.fillMaxWidth()) {
            Text("Gemini voice")
            TextButton(onClick = manageKey) { Text(if (configured) "Manage Gemini key" else "Add Gemini key") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Gemini transcription", Modifier.weight(1f))
                Switch(checked = configured && cloudInput, enabled = configured, onCheckedChange = {
                    cloudInput = it
                    appearance.edit().putBoolean(IslandAppearance.CLOUD_INPUT, it).apply()
                })
            }
            Text("Optional. Sends the recording to Google and works without the Whisper download.", style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Answer questions in Island", Modifier.weight(1f))
                Switch(checked = configured && cloudAnswer, enabled = configured, onCheckedChange = {
                    cloudAnswer = it
                    appearance.edit().putBoolean(IslandAppearance.ANSWER_CLOUD, it).apply()
                })
            }
            Text("Optional. Sends the transcript to Gemini. Tasks and alarms can be reviewed in Chat.",
                style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Gemini neural read-aloud in Chat", Modifier.weight(1f))
                Switch(checked = cloudVoice && configured, enabled = configured, onCheckedChange = vm::setCloudVoice)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Speak replies from Island", Modifier.weight(1f))
                Switch(checked = speakReply, onCheckedChange = {
                    speakReply = it
                    appearance.edit().putBoolean(IslandAppearance.SPEAK_REPLY, it).apply()
                })
            }
            Text("With Gemini read-aloud off, playback uses an installed offline voice for Hindi or English.", style = MaterialTheme.typography.bodySmall)
        }
        Glass(Modifier.fillMaxWidth()) {
            Text("Whisper recognition model")
            Box {
                TextButton(enabled = !downloading, onClick = { modelMenu = true }) {
                    Text("${model.id} · ${model.sizeLabel} ▾")
                }
                DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                    OfflineVoice.models.forEach { candidate ->
                        DropdownMenuItem(text = { Text("${candidate.id} · ${candidate.sizeLabel}" +
                            if (candidate.englishOnly) " · English" else " · Multilingual") }, onClick = {
                            modelMenu = false
                            model = candidate
                            appearance.edit().putString(OfflineVoice.MODEL_KEY, candidate.id).apply()
                            ready = OfflineVoice.ready(context, candidate)
                        })
                    }
                }
            }
            Text(if (ready) "Model ready for offline transcription." else "Download this model once. Try base or small for Hinglish.")
            Text("Large models can be slow or run out of memory on phones.", style = MaterialTheme.typography.bodySmall)
            Text("Review the transcript in Chat before sending. Gemini chat may send the text to Google if configured.", style = MaterialTheme.typography.bodySmall)
            if (downloading) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
            Button(enabled = !downloading, onClick = {
                if (ready || (configured && cloudInput)) {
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
            }) { Text(if (ready || (configured && cloudInput)) "Try voice" else if (downloading) "Downloading…" else "Download model") }
        }
        var autoAlarms by remember { mutableStateOf(appearance.getBoolean(IslandAppearance.AUTO_ALARMS, false)) }
        val exactAlarmAccess = remember(lifecycle) { Alerts.canScheduleVoice(context) }
        Glass(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Auto-set clear voice alarms", Modifier.weight(1f))
                Switch(checked = autoAlarms, onCheckedChange = {
                    autoAlarms = it
                    appearance.edit().putBoolean(IslandAppearance.AUTO_ALARMS, it).apply()
                })
            }
            Text("Example: Set an alarm for tomorrow morning 5 AM. Task AI uses its own audible alarm notification and confirms the date and time.")
            if (!exactAlarmAccess && Build.VERSION.SDK_INT >= 31) {
                TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.parse("package:${context.packageName}"))) }
                    .onFailure { message = "Open Android Settings → Alarms & reminders and allow Task AI." }
                }) { Text("Allow exact alarms") }
            }
            TextButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }) { Text("Alarm notification settings") }
        }
        IslandVoicePicker(configured)
        if (message.isNotBlank()) Text(message)
    }
}

@Composable
private fun IslandVoicePicker(configured: Boolean) {
    val context = LocalContext.current
    val prefs = remember(context) { IslandAppearance.prefs(context) }
    val speech = remember(context) { IslandSpeech(context) }
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(prefs.getString(IslandSpeech.VOICE_KEY, null)) }
    var menu by remember { mutableStateOf(false) }
    var neural by remember { mutableStateOf(prefs.getBoolean(IslandAppearance.NEURAL_VOICE, false)) }
    var previewing by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf("") }
    val choices by produceState(emptyList<android.speech.tts.Voice>(), speech) { value = speech.choices() }
    DisposableEffect(speech) { onDispose { speech.close() } }
    Glass(Modifier.fillMaxWidth()) {
        Text("Island reply voice")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Gemini Kore", Modifier.weight(1f))
            Switch(checked = neural && configured, enabled = configured, onCheckedChange = {
                neural = it
                prefs.edit().putBoolean(IslandAppearance.NEURAL_VOICE, it).apply()
            })
        }
        Text("Kore is a neural voice. When enabled, reply text goes to Gemini for audio.", style = MaterialTheme.typography.bodySmall)
        if (neural && configured) TextButton(enabled = !previewing, onClick = {
            scope.launch {
                previewing = true
                previewError = ""
                try {
                    speech.sayNeural((context.applicationContext as TaskApp).gemini.speech("Hi, I'm ready to help."))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    previewError = e.message ?: "Could not play sample."
                } finally {
                    previewing = false
                }
            }
        }) { Text(if (previewing) "Loading sample…" else "Play Kore sample") }
        if (previewError.isNotBlank()) Text(previewError)
        if (choices.isEmpty()) {
            Text("Install Hindi or English voice data in Android text-to-speech settings.")
        } else {
            Box {
                TextButton(onClick = { menu = true }) {
                    Text(choices.firstOrNull { it.name == selected }?.let { "${it.locale.displayName} · ${it.name}" }
                        ?: "Automatic · choose a voice")
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    choices.forEachIndexed { index, voice ->
                        DropdownMenuItem(text = { Text("${voice.locale.displayName} · Voice ${index + 1} · ${voice.name}") }, onClick = {
                            menu = false
                            selected = voice.name
                            prefs.edit().putString(IslandSpeech.VOICE_KEY, voice.name).apply()
                            scope.launch { speech.say(if (voice.locale.language == "hi") "नमस्ते, मैं आपकी मदद के लिए तैयार हूँ।"
                                else "Hi, I'm ready to help.", voice.name) }
                        })
                    }
                }
            }
            TextButton(onClick = { scope.launch {
                speech.say(if (choices.firstOrNull { it.name == selected }?.locale?.language == "hi")
                    "नमस्ते, मैं आपकी मदद के लिए तैयार हूँ।" else "Hi, I'm ready to help.")
            } }) { Text("Play sample") }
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
            MaterialTheme {
                Glass(Modifier.fillMaxWidth()) { Text("Starting microphone…", style = MaterialTheme.typography.labelMedium) }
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
                startService(Intent(this@IslandVoiceActivity, VoiceIslandService::class.java)
                    .setAction(VoiceIslandService.START_VOICE))
                withTimeoutOrNull(3500) { VoiceIslandService.launchResult.first { it != null } }
            } catch (_: IllegalStateException) {
                VoiceIslandService.status.value = "Android blocked the voice session. Tap Island again."
            } finally {
                finish()
            }
        }
    }
}
