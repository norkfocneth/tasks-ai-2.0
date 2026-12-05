package dev.taskai

import android.Manifest
import android.app.TimePickerDialog
import android.content.*
import android.os.*
import android.provider.AlarmClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.taskai.domain.Plan
import dev.taskai.domain.SpokenReminder
import java.time.*

class MainActivity : ComponentActivity() {
    companion object {
        internal const val OPEN_SPOKEN_REMINDER = "dev.taskai.OPEN_SPOKEN_REMINDER"
        internal const val OPEN_ISLAND = "dev.taskai.OPEN_ISLAND"
    }

    private var islandRequest by mutableIntStateOf(0)
    private var spokenRequest by mutableStateOf<Long?>(null)
    private var sharedTextRequest by mutableStateOf<Pair<Long, String>?>(null)
    private var sharedImagesRequest by mutableStateOf<Pair<Long, List<android.net.Uri>>?>(null)

    private fun handleIncomingShare(intent: Intent?) {
        intent ?: return
        val token = System.nanoTime()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                if (intent.type == "text/plain") {
                    intent.getStringExtra(Intent.EXTRA_TEXT)?.take(12000)?.let {
                        sharedTextRequest = token to it
                    }
                } else if (intent.type?.startsWith("image/") == true) {
                    @Suppress("DEPRECATION")
                    val uri = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java)
                    } else {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM)
                    }
                    if (uri != null) sharedImagesRequest = token to listOf(uri)
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                if (intent.type?.startsWith("image/") == true) {
                    @Suppress("DEPRECATION")
                    val uris = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java)
                    } else {
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                    }
                    if (!uris.isNullOrEmpty()) sharedImagesRequest = token to uris.take(5)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == OPEN_ISLAND) islandRequest++
        if (intent.action == OPEN_SPOKEN_REMINDER) spokenRequest = intent.getLongExtra("spoken_id", -1).takeIf { it >= 0 }
        handleIncomingShare(intent)
    }

    override fun onResume() {
        super.onResume()
        if (NotificationManagerCompat.from(this).areNotificationsEnabled()) RestoreWorker.enqueue(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == OPEN_ISLAND) islandRequest++
        if (intent.action == OPEN_SPOKEN_REMINDER) spokenRequest = intent.getLongExtra("spoken_id", -1).takeIf { it >= 0 }
        if (savedInstanceState == null) handleIncomingShare(intent)
        enableEdgeToEdge()
        setContent {
            val vm: AssistantVM = viewModel()
            LaunchedEffect(sharedTextRequest) {
                sharedTextRequest?.let { (_, txt) ->
                    vm.captureSharedText(txt)
                    sharedTextRequest = null
                }
            }
            LaunchedEffect(sharedImagesRequest) {
                sharedImagesRequest?.let { (_, uris) ->
                    vm.scanSharedImages(uris)
                    sharedImagesRequest = null
                }
            }
            val night by vm.night.collectAsStateWithLifecycle()
            SideEffect {
                val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                bars.isAppearanceLightStatusBars = !night
                bars.isAppearanceLightNavigationBars = !night
            }
            val orbStyle by vm.orbStyle.collectAsStateWithLifecycle()
            CompositionLocalProvider(CurrentOrbStyle provides orbStyle) {
                OrbTheme(night) {
                    TaskScreen(vm, islandRequest, spokenRequest) { spokenRequest = null }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskScreen(
    vm: AssistantVM = viewModel(),
    islandRequest: Int = 0,
    spokenRequest: Long? = null,
    consumeSpoken: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val night = Night.current
    val view = androidx.compose.ui.platform.LocalView.current
    val items by vm.items.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val localStyle by vm.localStyle.collectAsStateWithLifecycle()
    val guardianStats by GuardianManager.stats.collectAsStateWithLifecycle()
    val activeProactiveAlert by Alerts.activeProactiveAlert.collectAsStateWithLifecycle()
    val exactAlarmNeeded by Alerts.exactAlarmPromptNeeded.collectAsStateWithLifecycle()
    val acknowledgement by vm.spokenAcknowledgement.collectAsStateWithLifecycle()

    LaunchedEffect(acknowledgement) {
        if (acknowledgement > 0) {
            val audio = ctx.getSystemService(android.media.AudioManager::class.java)
            val notifications = ctx.getSystemService(android.app.NotificationManager::class.java)
            val filter = notifications?.currentInterruptionFilter
            if (audio?.ringerMode == android.media.AudioManager.RINGER_MODE_NORMAL &&
                (filter == android.app.NotificationManager.INTERRUPTION_FILTER_ALL ||
                    filter == android.app.NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
            ) {
                val reader = IslandSpeech(ctx)
                try {
                    reader.sayBlocking("Good job! I've marked that reminder done.")
                } finally {
                    reader.close()
                }
            }
            vm.spokenAcknowledgement.compareAndSet(acknowledgement, 0)
        }
    }

    val notice by vm.notice.collectAsStateWithLifecycle()
    val plan by vm.proposal.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf("Home") }
    var dialog by rememberSaveable { mutableStateOf("") }
    var showLiveVoice by rememberSaveable { mutableStateOf(false) }
    var rescheduleId by rememberSaveable { mutableStateOf<Long?>(null) }

    val capturedCommits = remember(items) {
        items.filter { it.kind == CaptureStore.KIND_CAPTURED && !it.done }
            .mapNotNull(CaptureStore::decodeEntry)
            .asReversed()
    }

    LaunchedEffect(Unit) {
        GuardianManager.hydrate(ctx)
        Alerts.syncActiveProactiveAlert(ctx.applicationContext as TaskApp)
    }

    val userName = remember(items, localStyle.address, guardianStats) {
        val fromProfile = items.lastOrNull {
            it.kind in listOf("Profile", "Memory") && it.text.startsWith("Name:", ignoreCase = true)
        }?.text?.substringAfter(":")?.trim()?.takeIf { it.isNotBlank() }
        localStyle.address.trim().takeIf { it.isNotBlank() }
            ?: fromProfile
            ?: GuardianManager.savedUserName(ctx)
    }

    LaunchedEffect(spokenRequest) {
        if (spokenRequest != null) {
            rescheduleId = spokenRequest
            consumeSpoken()
        }
    }

    var appQuery by rememberSaveable { mutableStateOf("") }
    var draft by rememberSaveable { mutableStateOf("") }
    var voiceDraft by rememberSaveable { mutableStateOf(false) }
    var profileResponse by rememberSaveable { mutableStateOf("") }
    var customPromptDraft by rememberSaveable { mutableStateOf("") }
    var universalImportDraft by rememberSaveable { mutableStateOf("") }
    val selectedPhotos = remember { mutableStateListOf<android.net.Uri>() }
    val snack = remember { SnackbarHostState() }

    LaunchedEffect(islandRequest) { if (islandRequest > 0) page = "Island" }
    val islandTranscript by IslandTranscript.pending.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED
    )
    LaunchedEffect(islandTranscript) {
        islandTranscript?.let { transcript ->
            draft = if (draft.isBlank()) transcript else "$transcript\n$draft".take(1600)
            voiceDraft = true
            page = "Chat"
            IslandTranscript.pending.value = null
        }
    }
    LaunchedEffect(notice) {
        if (notice.isNotBlank()) {
            snack.showSnackbar(notice)
            if (vm.notice.value == notice) vm.notice.value = ""
        }
    }

    val photos = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val fresh = uris.distinct().filterNot { it in selectedPhotos }
        val room = (5 - selectedPhotos.size).coerceAtLeast(0)
        fresh.take(room).forEach { uri ->
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            selectedPhotos.add(uri)
        }
        if (fresh.size > room) vm.notice.value = "You can analyze up to five images at once."
    }
    val datasetPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importPersonalDataset(uri)
    }
    val dictate = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let {
                draft = listOf(draft.trim(), it).filter { part -> part.isNotBlank() }.joinToString(" ").take(1600)
            }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) RestoreWorker.enqueue(ctx)
        else {
            vm.notice.value = "Reminders are saved. Enable notifications in Android Settings to receive alerts."
        }
    }

    fun notifications() {
        if (Build.VERSION.SDK_INT >= 33 && !NotificationManagerCompat.from(ctx).areNotificationsEnabled()) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun clock(h: Int, m: Int, label: String) {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h)
            .putExtra(AlarmClock.EXTRA_MINUTES, m)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
        try {
            ctx.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            vm.notice.value = "No compatible Clock app found"
        }
    }

    fun copyUniversalPromptAndOpen() {
        runCatching {
            val cm = ctx.getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("TaskAI Memory Prompt", vm.universalMemoryPrompt))
        }
        vm.notice.value = "Universal memory prompt copied! Paste it into any AI, then paste its summary below."
        dialog = "Universal prompt"
    }

    fun choose(action: String) {
        if (busy && action in listOf("Add Task", "Reminder")) {
            vm.notice.value = "Please wait for the current operation"
            return
        }
        when (action) {
            "Chat", "Memory page" -> page = if (action == "Chat") action else "Memory"
            "Set Alarm" -> {
                val now = LocalTime.now().plusMinutes(5)
                TimePickerDialog(
                    ctx,
                    { _, h, m -> clock(h, m, "Task AI alarm") },
                    now.hour,
                    now.minute,
                    false,
                ).show()
            }
            "Open App" -> {
                appQuery = ""
                dialog = action
            }
            "Datesheet" -> {
                vm.sheetKind.value = "Exam"
                vm.sheet.value = ""
            }
            else -> dialog = action
        }
    }

    BackHandler(enabled = page != "Home" && dialog.isEmpty() && plan == null) { page = "Home" }

    Box(Modifier.fillMaxSize()) {
        AuroraHomeBackground(quiet = page != "Home")
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                Modifier.widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { dialog = "Menu" },
                    modifier = Modifier.defaultMinSize(48.dp, 48.dp).pearlGlass(CircleShape),
                ) {
                    Icon(Icons.Outlined.Menu, "Menu")
                }
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Orb(29.dp, animated = true, style = OrbStyle.Composing)
                    Spacer(Modifier.width(8.dp))
                    Text("Task ", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text("AI", color = rose, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                }
                IconButton(
                    onClick = { vm.setNight(!night) },
                    modifier = Modifier.defaultMinSize(48.dp, 48.dp).pearlGlass(CircleShape),
                ) {
                    Icon(
                        if (night) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                        if (night) "Switch to light theme" else "Switch to night theme",
                        tint = ink,
                    )
                }
            }

            if (exactAlarmNeeded && Build.VERSION.SDK_INT >= 31 && !Alerts.canScheduleVoice(ctx)) {
                Glass(
                    Modifier.widthIn(max = 680.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Alarm, null, tint = rose, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Allow exact alarms so voice reminders trigger on time.",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = { requestExactReminders(ctx) }) { Text("Allow") }
                        IconButton(onClick = { Alerts.dismissExactAlarmPrompt() }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Outlined.Close, "Dismiss", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            AnimatedContent(
                targetState = page,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                transitionSpec = {
                    val direction = if (targetState == "Home") -1 else 1
                    (fadeIn(androidx.compose.animation.core.tween(210, easing = EaseOutExpo)) +
                        slideInVertically(
                            androidx.compose.animation.core.tween(240, easing = EaseOutExpo)
                        ) { height -> height * direction / 28 }) togetherWith
                        (fadeOut(androidx.compose.animation.core.tween(120, easing = EaseOutExpo)) +
                            slideOutVertically(
                                androidx.compose.animation.core.tween(170, easing = EaseOutExpo)
                            ) { height -> -height * direction / 32 })
                },
                label = "Page",
            ) { tab ->
                when (tab) {
                    "Home" ->
                        Home(
                            entries = items
                                .filter { it.kind in dev.taskai.domain.Deadlines.kinds || it.kind in listOf("Task", "Reminder", Alerts.voiceKind, SpokenReminder.kind) }
                                .sortedWith(compareBy<Entry> { it.due ?: Long.MAX_VALUE }.thenBy { it.id }),
                            userName = userName,
                            capturedCommits = capturedCommits,
                            guardianStats = guardianStats,
                            onLockCapture = vm::lockCaptured,
                            onDismissCapture = vm::dismissCaptured,
                            onOpenCatalog = { dialog = "Catalog" },
                            action = ::choose,
                            viewAll = { dialog = "Your Day" },
                        )
                    "Chat" -> {
                        LaunchedEffect(Unit) { vm.maybeEmitProactiveCheckIn() }
                        Chat(items, busy, vm) { starter -> draft = starter }
                    }
                    "Memory" -> {
                        val learning by vm.styleLearning.collectAsStateWithLifecycle()
                        val notes = remember(items) {
                            items.filter { it.kind in listOf("Memory", "Profile") }.asReversed()
                        }
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                            LazyColumn(
                                Modifier.widthIn(max = 680.dp).fillMaxSize().padding(horizontal = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(vertical = 8.dp),
                            ) {
                                item("header") {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.weight(1f)) { Section("Memory") }
                                        TextButton(onClick = { dialog = "Catalog" }) { Text("Capabilities") }
                                    }
                                }
                                item("style-card") {
                                    Glass(Modifier.fillMaxWidth()) {
                                        Row(Modifier.defaultMinSize(minHeight = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Text("Learn my reply style", Modifier.weight(1f))
                                            Switch(checked = learning, onCheckedChange = { vm.setStyleLearning(it) })
                                        }
                                        val tone = if (localStyle.friendly) "Friendly" else "Neutral / formal"
                                        Text("$tone · ${localStyle.length.ifBlank { "standard" }} replies")
                                        if (localStyle.address.isNotBlank()) {
                                            Text("Address you as ${localStyle.address}", style = MaterialTheme.typography.bodySmall)
                                        }
                                        if (localStyle.styleSignature.isNotBlank()) {
                                            Text("Learned: ${localStyle.styleSignature}", style = MaterialTheme.typography.bodySmall, color = cyan)
                                        }
                                        if (localStyle.customPrompt.isNotBlank()) {
                                            Text("Custom prompt: ${localStyle.customPrompt.take(110)}", style = MaterialTheme.typography.bodySmall, color = ink.copy(.75f))
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            TextButton(onClick = {
                                                customPromptDraft = localStyle.customPrompt
                                                dialog = "Style prompt"
                                            }, enabled = !busy) { Text("Style Prompt") }
                                            TextButton(onClick = {
                                                datasetPicker.launch(arrayOf("application/json", "text/plain", "*/*"))
                                            }, enabled = !busy) { Text("Import Chat File") }
                                        }
                                        TextButton(onClick = vm::resetLocalStyle, enabled = !busy) { Text("Reset learned style") }
                                    }
                                }
                                item("universal-prompt") {
                                    Glass(Modifier.fillMaxWidth()) {
                                        Text("Universal AI Memory Prompt", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            "Copy our preset prompt into ChatGPT, Gemini, or Claude, then paste the summary here to personalize Task AI 100% offline.",
                                            color = ink.copy(.76f),
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        Button(
                                            enabled = !busy,
                                            onClick = { copyUniversalPromptAndOpen() },
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                        ) {
                                            Icon(Icons.Outlined.ContentCopy, null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(8.dp))
                                            Text("To get the prompt, click here")
                                        }
                                        Spacer(Modifier.height(8.dp))
                                        OutlinedTextField(
                                            value = universalImportDraft,
                                            onValueChange = { universalImportDraft = it.take(12000) },
                                            modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
                                            label = { Text("Paste external AI summary") },
                                            placeholder = { Text("Name: ...\nLanguage & Style: ...\nStudies/Work: ...\nGoals: ...") },
                                            minLines = 3,
                                            maxLines = 6,
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        OutlinedButton(
                                            enabled = !busy && universalImportDraft.isNotBlank(),
                                            onClick = {
                                                vm.importPersonalText(universalImportDraft)
                                                universalImportDraft = ""
                                            },
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                        ) { Text("Import into Local Memory") }
                                    }
                                }
                                item("memory-actions") {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        TextButton(enabled = !busy, onClick = { dialog = "Memory" }) {
                                            Text("+ Save a memory")
                                        }
                                        TextButton(enabled = !busy, onClick = { dialog = "Memory setup" }) {
                                            Text("＋  Add a prompt to know you")
                                        }
                                    }
                                }
                                if (notes.isEmpty()) {
                                    item("empty-memories") {
                                        Glass(Modifier.fillMaxWidth()) {
                                            Text("Save a preference or detail for future encrypted local chats.")
                                        }
                                    }
                                }
                                items(notes, key = { it.id }) { note ->
                                    Glass(
                                        Modifier.fillMaxWidth().animateItem(
                                            fadeInSpec = androidx.compose.animation.core.tween(200, easing = EaseOutExpo)
                                        )
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(note.text, Modifier.weight(1f))
                                            IconButton(
                                                onClick = { vm.forget(note) },
                                                modifier = Modifier.defaultMinSize(48.dp, 48.dp),
                                            ) {
                                                Icon(Icons.Outlined.Delete, "Forget memory")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    "Island" -> IslandSettings(vm)
                    "Settings" ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                            Column(
                                Modifier.widthIn(max = 680.dp)
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Section("Settings")
                                Glass(Modifier.fillMaxWidth()) {
                                    Text("100% Local Private AI + Live Voice", fontWeight = FontWeight.SemiBold)
                                    val sttModel = remember(page) { OfflineVoice.selected(ctx) }
                                    val sttReady = remember(page) { OfflineVoice.ready(ctx, sttModel) }
                                    val llmReady = remember(page) { LocalLlmEngine.isDownloaded(ctx) }
                                    val llmCustom = remember(page) { LocalLlmEngine.isCustomImported(ctx) }
                                    Text(
                                        "STT: ${if (sttReady) "${sttModel.id} + Instant Mic" else "Instant System Mic"} · VAD: Silero ONNX\n" +
                                            "TTS: Fast Built-In Phone Voice (Hindi/English)\n" +
                                            "Brain: ${when { llmCustom -> "Custom Hinglish GGUF"; llmReady -> "Qwen2.5-0.5B Q4 (llama.cpp)"; else -> "Encrypted Local Offline Brain" }}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ink.copy(.80f),
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(onClick = { showLiveVoice = true }) { Text("Live Voice") }
                                        TextButton(onClick = { page = "Island" }) { Text("Voice Studio") }
                                        TextButton(onClick = { dialog = "Catalog" }) { Text("Capabilities") }
                                    }
                                }
                                Glass(Modifier.fillMaxWidth()) {
                                    Text("Spoken reminders", fontWeight = FontWeight.SemiBold)
                                    val playbackResult by ReminderSpeechService.lastResult.collectAsStateWithLifecycle()
                                    TextButton(onClick = { ReminderSpeechService.preview(ctx) }) { Text("Test reminder voice") }
                                    if (playbackResult.isNotBlank()) Text(playbackResult)
                                    Text(
                                        "Try: \"2:00 PM daily medicine\" or \"4:00 PM spiral binding\". Manage reminders in Aaj ka Brief.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ink.copy(.78f),
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(onClick = { requestExactReminders(ctx) }) { Text("Allow exact alarms") }
                                        TextButton(onClick = { notifications() }) { Text("Allow notifications") }
                                    }
                                    HorizontalDivider(color = edge.copy(.48f), modifier = Modifier.padding(vertical = 6.dp))
                                    SilentModeComingSoonRow()
                                }
                                OrbPicker(CurrentOrbStyle.current, vm::selectOrb)
                                Glass(Modifier.fillMaxWidth()) {
                                    Text("Privacy & Local Storage", fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "All tasks, memories, learned style, and voice inference stay encrypted on this device with zero cloud API calls.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ink.copy(.78f),
                                    )
                                    TextButton(onClick = { dialog = "Clear chat" }, enabled = !busy) {
                                        Text("Clear chat history")
                                    }
                                    TextButton(
                                        onClick = {
                                            ctx.startActivity(
                                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                                            )
                                        }
                                    ) {
                                        Text("Notification settings")
                                    }
                                }
                            }
                        }
                }
            }

            if (selectedPhotos.isNotEmpty() && (page == "Home" || page == "Chat")) {
                Row(
                    Modifier.widthIn(max = 680.dp)
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    selectedPhotos.forEach { uri ->
                        Box(Modifier.padding(end = 8.dp)) {
                            PhotoThumbnail(uri)
                            IconButton(
                                onClick = { selectedPhotos.remove(uri) },
                                modifier = Modifier.align(Alignment.TopEnd).size(20.dp).background(panel, CircleShape),
                            ) {
                                Icon(Icons.Outlined.Close, "Remove image", modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                    Text("${selectedPhotos.size}/5 images · Offline OCR", style = MaterialTheme.typography.bodySmall, color = ink.copy(.74f))
                }
            }

            if (page == "Home" || page == "Chat") {
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        draft = it.take(1600)
                        if (draft.isBlank()) voiceDraft = false
                    },
                    placeholder = {
                        Text(
                            if (page == "Home") {
                                userName?.let { "Hey $it, ask Task AI…" } ?: "Ask or speak to Task AI…"
                            } else {
                                "Message Task AI…"
                            }
                        )
                    },
                    modifier = Modifier.widthIn(max = 680.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 5.dp)
                        .pearlGlass(SweptGlassShape),
                    maxLines = 4,
                    shape = SweptGlassShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedContainerColor = Color.Transparent,
                        focusedContainerColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                        focusedBorderColor = cyan.copy(.6f),
                    ),
                    leadingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                enabled = !busy && selectedPhotos.size < 5,
                                onClick = { photos.launch(arrayOf("image/*")) },
                                modifier = Modifier.defaultMinSize(48.dp, 48.dp),
                            ) {
                                Icon(Icons.Outlined.Image, "Attach up to five images")
                            }
                            IconButton(
                                enabled = !busy,
                                onClick = { showLiveVoice = true },
                                modifier = Modifier.defaultMinSize(48.dp, 48.dp),
                            ) {
                                Icon(Icons.Outlined.Mic, "Live voice conversation")
                            }
                        }
                    },
                    trailingIcon = {
                        IconButton(
                            enabled = !busy && (draft.isNotBlank() || selectedPhotos.isNotEmpty()),
                            modifier = Modifier.defaultMinSize(48.dp, 48.dp),
                            onClick = {
                                val speak = voiceDraft && IslandAppearance.prefs(ctx).getBoolean(IslandAppearance.SPEAK_REPLY, false)
                                if (vm.send(draft, selectedPhotos.toList(), speak)) {
                                    page = "Chat"
                                    view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                                    voiceDraft = false
                                    draft = ""
                                    selectedPhotos.clear()
                                }
                            },
                        ) {
                            Icon(Icons.Outlined.Send, "Send message", tint = rose)
                        }
                    },
                )
            }

            if (WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) == 0) {
                GlassDock(page) { page = it }
            }
        }
        OpeningGlassWave()
        SnackbarHost(snack, Modifier.align(Alignment.TopCenter).statusBarsPadding())
    }

    if (showLiveVoice) {
        LiveVoiceSheet(
            vm = vm,
            userName = userName,
            onSystemDictate = {
                try {
                    dictate.launch(
                        Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Speak to Task AI")
                    )
                } catch (_: ActivityNotFoundException) {
                    vm.notice.value = "No speech input provider is available on this phone."
                }
            },
            onOpenVoiceSettings = { page = "Island" },
            onDismiss = { showLiveVoice = false },
        )
    }

    // Proactive 3-option Reminder Card/Dialog when a spoken reminder triggers
    activeProactiveAlert?.let { alert ->
        Dialog(onDismissRequest = { Alerts.clearActiveProactiveAlert(alert.id) }) {
            Glass(Modifier.widthIn(max = 460.dp).fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Orb(36.dp, animated = true, style = OrbStyle.Composing)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (alert.isRecurring) "Daily Voice Reminder" else "Proactive Voice Reminder",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "Repeats every 5 min until completed",
                            style = MaterialTheme.typography.labelSmall,
                            color = rose,
                        )
                    }
                    IconButton(onClick = { Alerts.clearActiveProactiveAlert(alert.id) }) {
                        Icon(Icons.Outlined.Close, "Dismiss alert card")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(alert.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(timestamp(alert.due), style = MaterialTheme.typography.bodySmall, color = ink.copy(.74f))
                Spacer(Modifier.height(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { vm.completeSpoken(alert.id) },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                    ) { Text("Done · Thank you") }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { vm.snoozeSpoken(alert.id) },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                        ) { Text("Snooze 5 min") }
                        OutlinedButton(
                            onClick = {
                                Alerts.clearActiveProactiveAlert(alert.id)
                                rescheduleId = alert.id
                            },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                        ) { Text("Pick time") }
                    }
                }
            }
        }
    }

    val sheet by vm.sheet.collectAsStateWithLifecycle()
    val sheetKind by vm.sheetKind.collectAsStateWithLifecycle()
    sheet?.let { BriefEditor(vm, it, sheetKind, busy, ::notifications) }

    if (dialog == "Menu") {
        val menuState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { dialog = "" },
            sheetState = menuState,
            containerColor = panel.copy(.96f),
            contentColor = ink,
            shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
            dragHandle = { BottomSheetDefaults.DragHandle(color = edge.copy(.8f)) },
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier.widthIn(max = 640.dp)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 12.dp)) {
                        Box(
                            Modifier.size(46.dp)
                                .clip(CircleShape)
                                .background(Brush.linearGradient(listOf(cyan.copy(.18f), rose.copy(.18f)))),
                            contentAlignment = Alignment.Center,
                        ) { Orb(32.dp, true, OrbStyle.Composing) }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("Task AI", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                            Text("100% free & encrypted on your phone", style = MaterialTheme.typography.bodySmall, color = ink.copy(.68f))
                        }
                    }
                    HorizontalDivider(color = edge.copy(.5f))
                    val options = listOf(
                        Triple("Capabilities", Icons.Outlined.AutoAwesome, "Supported tasks, reminders & voice commands"),
                        Triple("Chat", Icons.Outlined.ChatBubbleOutline, "Ask, plan or scan a photo offline"),
                        Triple("Memory", Icons.Outlined.Layers, "Saved notes, style & prompt import"),
                        Triple("Settings", Icons.Outlined.Settings, "Offline voice, reminders and appearance"),
                        Triple("Aaj ka Brief", Icons.Outlined.CalendarToday, "Exams, assignments and reminders"),
                        Triple("Track a hackathon", Icons.Outlined.EmojiEvents, "Add a registration deadline"),
                        Triple("Explore hackathons ↗", Icons.Outlined.Explore, "Browse opportunities in your browser"),
                    )
                    options.forEach { (name, icon, detail) ->
                        Row(
                            Modifier.fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .clickable {
                                    dialog = ""
                                    when (name) {
                                        "Capabilities" -> dialog = "Catalog"
                                        "Aaj ka Brief" -> dialog = "Your Day"
                                        "Track a hackathon" -> {
                                            vm.sheetKind.value = "Hackathon"
                                            vm.sheet.value = ""
                                        }
                                        "Explore hackathons ↗" -> try {
                                            ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://devfolio.co/hackathons")))
                                        } catch (_: ActivityNotFoundException) {
                                            vm.notice.value = "No browser available"
                                        }
                                        else -> page = name
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(icon, null, tint = if (name == "Track a hackathon") rose else cyan, modifier = Modifier.size(22.dp))
                            Column(Modifier.padding(start = 14.dp)) {
                                Text(name, fontWeight = FontWeight.Medium)
                                Text(detail, style = MaterialTheme.typography.bodySmall, color = ink.copy(.68f))
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }

    rescheduleId?.let { id ->
        AlertDialog(
            onDismissRequest = { rescheduleId = null },
            title = { Text("When should I remind you again?") },
            text = { Text("Pick a new date and time, or snooze for five minutes.") },
            confirmButton = {
                TextButton(onClick = {
                    val now = LocalDateTime.now()
                    android.app.DatePickerDialog(ctx, { _, year, month, day ->
                        TimePickerDialog(ctx, { _, hour, minute ->
                            val due = LocalDateTime.of(year, month + 1, day, hour, minute)
                                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                            vm.rescheduleSpoken(id, due)
                            rescheduleId = null
                        }, now.hour, now.minute, false).show()
                    }, now.year, now.monthValue - 1, now.dayOfMonth).apply {
                        datePicker.minDate = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    }.show()
                }) { Text("Pick date and time") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { vm.completeSpoken(id); rescheduleId = null }) { Text("Done") }
                    TextButton(onClick = { vm.snoozeSpoken(id); rescheduleId = null }) { Text("5 more min") }
                    TextButton(onClick = { rescheduleId = null }) { Text("Cancel") }
                }
            },
        )
    }

    when (dialog) {
        "Menu" -> Unit

        "Catalog" -> {
            ModalBottomSheet(
                onDismissRequest = { dialog = "" },
                containerColor = panel.copy(.96f),
                contentColor = ink,
                shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
            ) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    LazyColumn(
                        Modifier.widthIn(max = 640.dp)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                    ) {
                        item("catalog-header") {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Supported Tasks & Capabilities",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = { dialog = "" }) {
                                    Icon(Icons.Outlined.Close, "Close capabilities")
                                }
                            }
                            Text(
                                "Tap any English or Hinglish example to try it directly in Chat.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ink.copy(.74f),
                            )
                        }
                        items(vm.capabilityCatalog, key = { it.id }) { cat ->
                            Glass(Modifier.fillMaxWidth()) {
                                Text(cat.title, fontWeight = FontWeight.Bold, color = cyan)
                                Spacer(Modifier.height(4.dp))
                                Text(cat.summary, style = MaterialTheme.typography.bodySmall, color = ink.copy(.82f))
                                Spacer(Modifier.height(8.dp))
                                cat.allExamples().forEach { example ->
                                    TextButton(
                                        onClick = {
                                            draft = example
                                            dialog = ""
                                            page = "Chat"
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Text("“$example”", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        "Universal prompt" -> {
            AlertDialog(
                onDismissRequest = { dialog = "" },
                title = { Text("Universal AI Memory Prompt") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Paste this prompt into ChatGPT, Gemini, or Claude, then paste its structured reply below.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Glass(Modifier.fillMaxWidth()) {
                            Text(vm.universalMemoryPrompt, style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = {
                            runCatching {
                                val cm = ctx.getSystemService(ClipboardManager::class.java)
                                cm?.setPrimaryClip(ClipData.newPlainText("TaskAI Memory Prompt", vm.universalMemoryPrompt))
                            }
                            vm.notice.value = "Prompt copied to clipboard."
                        }) { Text("Copy prompt again") }
                        OutlinedTextField(
                            value = universalImportDraft,
                            onValueChange = { universalImportDraft = it.take(12000) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                            label = { Text("Paste AI response here") },
                            placeholder = { Text("Name: ...\nLanguage & Style: ...\nGoals: ...") },
                            minLines = 4,
                            maxLines = 7,
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = !busy && universalImportDraft.isNotBlank(),
                        onClick = {
                            vm.importPersonalText(universalImportDraft)
                            universalImportDraft = ""
                            dialog = ""
                        },
                    ) { Text("Import into Local Memory") }
                },
                dismissButton = {
                    TextButton(onClick = { dialog = "" }) { Text("Close") }
                },
            )
        }

        "Your Day" ->
            AlertDialog(
                onDismissRequest = { dialog = "" },
                title = { Text("Aaj ka Brief") },
                text = {
                    val list = items
                        .filter { it.kind in dev.taskai.domain.Deadlines.kinds || it.kind in listOf("Task", "Reminder", Alerts.voiceKind, SpokenReminder.kind) }
                        .sortedBy { it.done }
                    if (list.isEmpty()) Text("Tasks and reminders appear here.")
                    else LazyColumn {
                        items(list, key = { it.id }) { entry ->
                            if (entry.kind == SpokenReminder.kind && !entry.done) {
                                Glass(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                                    Text(entry.text, fontWeight = FontWeight.SemiBold)
                                    entry.due?.let { Text(timestamp(it)) }
                                    Row {
                                        TextButton(onClick = { vm.finish(entry) }) { Text("Done") }
                                        TextButton(onClick = { vm.snoozeSpoken(entry.id) }) { Text("5 more min") }
                                        TextButton(onClick = { rescheduleId = entry.id }) { Text("Pick time") }
                                    }
                                }
                            } else {
                                EntryLine(entry, items.filter { e -> e.kind == "Exam" && !e.done }, { e -> vm.skip(e) }) { e -> vm.finish(e) }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { dialog = "" }) { Text("Close") } },
            )

        "Clear chat" ->
            AlertDialog(
                onDismissRequest = { dialog = "" },
                title = { Text("Delete chat history?") },
                text = { Text("Saved memories and tasks stay on this phone.") },
                confirmButton = {
                    TextButton(onClick = { vm.clearChat(); dialog = "" }) { Text("Delete chat") }
                },
                dismissButton = { TextButton(onClick = { dialog = "" }) { Text("Cancel") } },
            )

        "Memory setup" -> {
            AlertDialog(
                onDismissRequest = { dialog = "" },
                title = { Text("Help Task AI know you") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("What are you studying or building? What goals, interests, deadlines, or work preferences would help me support you? Share only what you want remembered.")
                        OutlinedTextField(
                            value = profileResponse,
                            onValueChange = { profileResponse = it.take(6000) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                            placeholder = { Text("I’m studying…, working toward…, and I prefer…") },
                            minLines = 4,
                            maxLines = 7,
                        )
                        Text(
                            "Runs 100% encrypted & offline on your phone—paste preferences, style rules, or personal notes to personalize Task AI.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ink.copy(.74f),
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = !busy && profileResponse.isNotBlank(),
                        onClick = {
                            vm.learnAboutMe(profileResponse)
                            profileResponse = ""
                            dialog = ""
                        },
                    ) { Text("Save personalized notes") }
                },
                dismissButton = { TextButton(onClick = { dialog = "" }) { Text("Cancel") } },
            )
        }

        "Style prompt" -> {
            AlertDialog(
                onDismissRequest = { dialog = "" },
                title = { Text("Custom Talking Style Prompt") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Tell Task AI how it should talk to you (tone, Hinglish/English, short replies, slang). Runs 100% offline.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedTextField(
                            value = customPromptDraft,
                            onValueChange = { customPromptDraft = it.take(800) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 110.dp),
                            placeholder = { Text("e.g., Talk like my chill Hinglish friend, call me dost, keep replies crisp 1-2 lines.") },
                            minLines = 3,
                            maxLines = 6,
                        )
                    }
                },
                confirmButton = {
                    TextButton(enabled = !busy, onClick = {
                        vm.saveCustomPrompt(customPromptDraft)
                        dialog = ""
                    }) { Text("Save style") }
                },
                dismissButton = { TextButton(onClick = { dialog = "" }) { Text("Cancel") } },
            )
        }

        "Open App" ->
            AppPicker(appQuery, { dialog = "" }) { component ->
                try {
                    ctx.startActivity(Intent.makeMainActivity(component))
                } catch (_: RuntimeException) {
                    vm.notice.value = "This app could not be opened"
                }
                dialog = ""
            }

        "Add Task",
        "Reminder",
        "Memory" ->
            EntryForm(dialog, { dialog = "" }) { p ->
                vm.store(p)
                dialog = ""
                if (p.kind == "Reminder") notifications()
            }
    }

    plan?.let { p ->
        AlertDialog(
            onDismissRequest = { vm.proposal.value = null },
            title = { Text("Review " + p.kind.lowercase()) },
            text = {
                Column {
                    p.expectedDue?.let { Text("Current alarm · " + timestamp(it)) }
                    Text(p.title + (p.due?.let { "\n" + timestamp(it) } ?: ""))
                    if (p.kind in setOf(SpokenReminder.kind, Alerts.voiceKind, dev.taskai.domain.AlarmFollowUp.move)) {
                        if (!Alerts.canScheduleVoice(ctx)) TextButton(onClick = { requestExactReminders(ctx) }) { Text("Allow exact alarms") }
                        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) {
                            TextButton(onClick = { notifications() }) { Text("Allow notifications") }
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { vm.proposal.value = null }) { Text("Cancel") }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        when (p.kind) {
                            "App" -> {
                                vm.proposal.value = null
                                appQuery = p.title
                                dialog = "Open App"
                            }
                            dev.taskai.domain.DeviceCommands.youtubeSearch -> {
                                vm.proposal.value = null
                                if (!openYouTubeSearch(ctx, p.title)) vm.notice.value = "No app can open YouTube search."
                            }
                            "Alarm" -> {
                                vm.proposal.value = null
                                val t = Instant.ofEpochMilli(requireNotNull(p.due)).atZone(ZoneId.systemDefault())
                                clock(t.hour, t.minute, p.title)
                            }
                            else -> {
                                vm.store(p)
                                if (p.kind == "Reminder") notifications()
                            }
                        }
                    },
                ) {
                    Text(
                        when (p.kind) {
                            "Alarm" -> "Open Clock"
                            "App" -> "Open app"
                            dev.taskai.domain.DeviceCommands.youtubeSearch -> "Search"
                            dev.taskai.domain.AlarmFollowUp.cancel -> "Cancel alarm"
                            else -> "Save"
                        }
                    )
                }
            },
        )
    }
}

@Composable
private fun EntryForm(kind: String, close: () -> Unit, save: (Plan) -> Unit) {
    var title by rememberSaveable { mutableStateOf("") }
    var minutes by rememberSaveable { mutableStateOf("10") }
    val n = minutes.toLongOrNull()
    AlertDialog(
        onDismissRequest = close,
        title = { Text(kind) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    title,
                    { title = it.take(250) },
                    label = { Text(if (kind == "Memory") "Remember this" else "Title") },
                )
                if (kind == "Reminder") {
                    OutlinedTextField(
                        minutes,
                        { minutes = it.take(6) },
                        singleLine = true,
                        label = { Text("Remind me in minutes") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
        confirmButton = {
            TextButton(
                enabled = title.isNotBlank() && (kind != "Reminder" || (n != null && n in 1..525600)),
                onClick = {
                    save(
                        Plan(
                            if (kind == "Add Task") "Task" else kind,
                            title.trim(),
                            if (kind == "Reminder") System.currentTimeMillis() + requireNotNull(n) * 60000 else null,
                        )
                    )
                },
            ) {
                Text("Save")
            }
        },
    )
}

@Composable
private fun AppPicker(initial: String, close: () -> Unit, launch: (ComponentName) -> Unit) {
    val ctx = LocalContext.current
    var query by rememberSaveable { mutableStateOf(initial) }
    val apps by produceState<List<Pair<String, ComponentName>>?>(null) {
        value = launcherApps(ctx)
    }
    LaunchedEffect(apps, initial) {
        if (initial.isNotBlank()) {
            val exact = apps.orEmpty().filter { dev.taskai.domain.AppNames.rank(it.first, it.second.packageName, initial) == 0 }
            exact.singleOrNull()?.let { launch(it.second) }
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Open app") },
        text = {
            Column {
                OutlinedTextField(
                    query,
                    { query = it },
                    label = { Text("Search installed apps") },
                    singleLine = true,
                )
                val filtered = remember(apps, query) {
                    apps.orEmpty()
                        .map { it to dev.taskai.domain.AppNames.rank(it.first, it.second.packageName, query) }
                        .filter { it.second < 99 }
                        .sortedBy { it.second }
                        .map { it.first }
                }
                if (apps == null) LinearProgressIndicator()
                else if (filtered.isEmpty()) Text("No matching launcher apps.")
                LazyColumn {
                    items(filtered) { (label, activity) ->
                        TextButton(onClick = { launch(activity) }) { Text(label) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

private fun requestExactReminders(context: Context) {
    val action = if (Build.VERSION.SDK_INT >= 31 && !Alerts.canScheduleVoice(context)) {
        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM
    } else {
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS
    }
    runCatching { context.startActivity(Intent(action, android.net.Uri.parse("package:${context.packageName}"))) }
}
