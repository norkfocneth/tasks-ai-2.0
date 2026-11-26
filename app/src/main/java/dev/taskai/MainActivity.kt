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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.taskai.domain.Plan
import dev.taskai.domain.SpokenReminder
import java.time.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    companion object {
        internal const val OPEN_SPOKEN_REMINDER = "dev.taskai.OPEN_SPOKEN_REMINDER"
        internal const val OPEN_ISLAND = "dev.taskai.OPEN_ISLAND"
    }

    private var islandRequest by mutableIntStateOf(0)
    private var spokenRequest by mutableStateOf<Long?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == OPEN_ISLAND) islandRequest++
        if (intent.action == OPEN_SPOKEN_REMINDER) spokenRequest = intent.getLongExtra("spoken_id", -1).takeIf { it >= 0 }
    }
    override fun onResume() {
        super.onResume()
        if (NotificationManagerCompat.from(this).areNotificationsEnabled()) RestoreWorker.enqueue(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == OPEN_ISLAND) islandRequest++
        if (intent.action == OPEN_SPOKEN_REMINDER) spokenRequest = intent.getLongExtra("spoken_id", -1).takeIf { it >= 0 }
        enableEdgeToEdge()
        setContent {
            val vm: AssistantVM = viewModel()
            LaunchedEffect(Unit) {
                if(savedInstanceState==null && intent.action==Intent.ACTION_SEND && intent.type=="text/plain") {
                    intent.getStringExtra(Intent.EXTRA_TEXT)?.take(12000)?.let {
                        vm.sheetKind.value=dev.taskai.domain.Deadlines.kind(it) ?: "Hackathon"
                        vm.sheet.value=it
                    }
                }
            }
            val night by vm.night.collectAsStateWithLifecycle()
            SideEffect {
                val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                bars.isAppearanceLightStatusBars = !night
                bars.isAppearanceLightNavigationBars = !night
            }
            val orbStyle by vm.orbStyle.collectAsStateWithLifecycle()
            CompositionLocalProvider(CurrentOrbStyle provides orbStyle) { OrbTheme(night) { TaskScreen(vm, islandRequest, spokenRequest) { spokenRequest = null } } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskScreen(vm: AssistantVM = viewModel(), islandRequest: Int = 0,
    spokenRequest: Long? = null, consumeSpoken: () -> Unit = {}) {
    val ctx = LocalContext.current
    val night = Night.current
    val view = androidx.compose.ui.platform.LocalView.current
    val items by vm.items.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val configured by vm.configured.collectAsStateWithLifecycle()
    val acknowledgement by vm.spokenAcknowledgement.collectAsStateWithLifecycle()
    LaunchedEffect(acknowledgement) {
        if (acknowledgement > 0) {
            val audio = ctx.getSystemService(android.media.AudioManager::class.java)
            val notifications = ctx.getSystemService(android.app.NotificationManager::class.java)
            if (audio.ringerMode == android.media.AudioManager.RINGER_MODE_NORMAL &&
                notifications.currentInterruptionFilter == android.app.NotificationManager.INTERRUPTION_FILTER_ALL) {
                val reader = IslandSpeech(ctx)
                try {
                    if (reader.say("Good job! I've marked that reminder done.")) kotlinx.coroutines.delay(4_000)
                } finally { reader.close() }
            }
            vm.spokenAcknowledgement.compareAndSet(acknowledgement, 0)
        }
    }
    val recall by vm.recall.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val plan by vm.proposal.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf("Home") }
    var dialog by rememberSaveable { mutableStateOf("") }
    var rescheduleId by rememberSaveable { mutableStateOf<Long?>(null) }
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
    val selectedPhotos = remember { mutableStateListOf<android.net.Uri>() }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(islandRequest) { if (islandRequest > 0) page = "Island" }
    val islandTranscript by IslandTranscript.pending.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED
    )
    LaunchedEffect(islandTranscript) {
        islandTranscript?.let { transcript ->
            // Preserve any draft already in progress.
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
        val fresh=uris.distinct().filterNot { it in selectedPhotos }
        val room=(5-selectedPhotos.size).coerceAtLeast(0)
        fresh.take(room).forEach { uri ->
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            selectedPhotos.add(uri)
        }
        if(fresh.size>room) vm.notice.value="You can analyze up to five images at once."
    }
    val dictate = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if(result.resultCode == android.app.Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let {
                draft = listOf(draft.trim(),it).filter { part -> part.isNotBlank() }.joinToString(" ").take(1600)
            }
        }
    }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (it) RestoreWorker.enqueue(ctx)
            else
                vm.notice.value =
                    "Reminders are saved. Enable notifications in Android Settings to receive alerts."
        }
    fun notifications() {
        if (
            Build.VERSION.SDK_INT >= 33 &&
                !NotificationManagerCompat.from(ctx).areNotificationsEnabled()
        )
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    fun clock(h: Int, m: Int, label: String) {
        val intent =
            Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, h)
                .putExtra(AlarmClock.EXTRA_MINUTES, m)
                .putExtra(AlarmClock.EXTRA_MESSAGE, label)
        try {
            ctx.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            vm.notice.value = "No compatible Clock app found"
        }
    }
    fun choose(action: String) {
        if (busy && action in listOf("Add Task", "Reminder")) {
            vm.notice.value = "Please wait for the current operation"
            return
        }
        when (action) {
            "Chat", "Memory page" -> page=if(action=="Chat") action else "Memory"
            "Set Alarm" -> {
                val now = LocalTime.now().plusMinutes(5)
                TimePickerDialog(
                        ctx,
                        { _, h, m -> clock(h, m, "Task AI alarm") },
                        now.hour,
                        now.minute,
                        false,
                    )
                    .show()
            }
            "Open App" -> {
                appQuery = ""
                dialog = action
            }
            "Datesheet" -> { vm.sheetKind.value="Exam"; vm.sheet.value="" }
            else -> dialog = action
        }
    }
    BackHandler(enabled = page != "Home" && dialog.isEmpty() && plan == null) { page = "Home" }
    Box(Modifier.fillMaxSize()) {
        if (!night) PearlAtmosphere(quiet = page != "Home")
        else if (page == "Home") AuroraHomeBackground() else Atmosphere()
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { dialog = "Menu" },modifier=Modifier.pearlGlass(androidx.compose.foundation.shape.CircleShape)) {
                    Icon(Icons.Outlined.Menu, "Menu")
                }
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Orb(29.dp,animated=true,style=OrbStyle.Composing); Spacer(Modifier.width(8.dp))
                    Text("Task ", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text("AI", color = rose, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                }
                IconButton(onClick = { vm.setNight(!night) }, modifier = Modifier.pearlGlass(androidx.compose.foundation.shape.CircleShape)) {
                    Icon(if(night) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                        if(night) "Switch to light theme" else "Switch to night theme", tint=ink)
                }
            }
            AnimatedContent(
                targetState = page,
                modifier = Modifier.weight(1f),
                transitionSpec = {
                    val direction = if (targetState == "Home") -1 else 1
                    (fadeIn(androidx.compose.animation.core.tween(170)) +
                        slideInVertically(
                            androidx.compose.animation.core.tween(
                                210,
                                easing = androidx.compose.animation.core.FastOutSlowInEasing,
                            )
                        ) { height -> height * direction / 24 }) togetherWith
                        (fadeOut(androidx.compose.animation.core.tween(110)) +
                            slideOutVertically(
                                androidx.compose.animation.core.tween(
                                    170,
                                    easing = androidx.compose.animation.core.FastOutSlowInEasing,
                                )
                            ) { height -> -height * direction / 30 })
                },
                label = "Page",
            ) { tab ->
                when (tab) {
                    "Home" ->
                        Home(
                            items
                                .filter { it.kind in dev.taskai.domain.Deadlines.kinds || it.kind in listOf("Task", "Reminder", Alerts.voiceKind, SpokenReminder.kind) }
                                .sortedWith(
                                    compareBy<Entry> { it.due ?: Long.MAX_VALUE }.thenBy { it.id }
                                ),
                            ::choose,
                            { dialog = "Your Day" },
                        )
                    "Chat" -> Chat(items, busy, vm) { starter -> draft = starter }
                    "Memory" ->
                        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                            Section("Memory")
                            val localStyle by vm.localStyle.collectAsStateWithLifecycle()
                            val learning by vm.styleLearning.collectAsStateWithLifecycle()
                            Glass(Modifier.fillMaxWidth()) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Learn my reply style", Modifier.weight(1f))
                                    Switch(checked = learning, onCheckedChange = { vm.setStyleLearning(it) })
                                }
                                val tone = if (localStyle.friendly) "Friendly" else "Neutral / formal"
                                Text("English · $tone · ${localStyle.length.ifBlank { "standard" }} replies")
                                if (localStyle.address.isNotBlank()) Text("Address you as ${localStyle.address}")
                                Text("Try “Call me sir”, “Keep replies short” or “Be more formal”.")
                                TextButton(onClick = vm::resetLocalStyle, enabled = !busy) { Text("Reset learned style") }
                            }
                            TextButton(enabled = !busy, onClick = { dialog = "Memory" }) {
                                Text("+ Save a memory")
                            }
                            Glass(Modifier.fillMaxWidth().clickable(enabled=!busy) { dialog="Memory setup" }) {
                                Text("Help Task AI know you",fontWeight=FontWeight.SemiBold,fontSize=18.sp)
                                Spacer(Modifier.height(4.dp))
                                Text("Answer a few optional prompts about your studies, goals and how you like to work.",color=ink.copy(.72f))
                                TextButton(enabled=!busy,onClick={dialog="Memory setup"}) { Text("＋  Add a prompt to know you") }
                            }
                            val notes = items.filter { it.kind in listOf("Memory","Profile") }.asReversed()
                            if (notes.isEmpty())
                                Glass { Text("Save a preference or detail for future chats.") }
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(notes, key = { it.id }) { note ->
                                    Glass(Modifier.fillMaxWidth()) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(note.text, Modifier.weight(1f))
                                            IconButton(onClick = { vm.forget(note) }) {
                                                Icon(Icons.Outlined.Delete, "Forget memory")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    "Island" -> IslandSettings(configured, { dialog = "Gemini key" }, vm)
                    "Settings" ->
                        Column(
                            Modifier.fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Section("Settings")
                            Glass(Modifier.fillMaxWidth()) {
                                Text("Spoken reminders", fontWeight = FontWeight.SemiBold)
                                val playbackResult by ReminderSpeechService.lastResult.collectAsStateWithLifecycle()
                                TextButton(onClick = { ReminderSpeechService.preview(ctx) }) { Text("Test reminder voice") }
                                if (playbackResult.isNotBlank()) Text(playbackResult)
                                Text("Try: Remind me to work out today at 5 PM. Manage reminders in Aaj ka Brief.")
                                TextButton(onClick = { requestExactReminders(ctx) }) { Text("Allow exact alarms") }
                                TextButton(onClick = { notifications() }) { Text("Allow notifications") }
                            }
                            OrbPicker(CurrentOrbStyle.current,vm::selectOrb)
                            Glass(Modifier.fillMaxWidth()) {
                                Text("Gemini",fontWeight=FontWeight.Bold)
                                Text(if(configured) "API key saved on this phone" else "Connect your Google AI Studio key")
                                Text("Chats send your message and recent turns to Google. Profile notes you add with Gemini setup are included in chats; other saved notes and plans are included only when you enable the switch below. Google API charges or limits may apply.")
                                TextButton(onClick={ dialog="Gemini key" }) { Text(if(configured) "Manage key" else "Add Gemini key") }
                                val cloud by vm.cloudVoice.collectAsStateWithLifecycle()
                                Row(verticalAlignment=Alignment.CenterVertically) {
                                    Text("Gemini read-aloud",Modifier.weight(1f))
                                    Switch(checked=cloud,onCheckedChange=vm::setCloudVoice,enabled=configured)
                                }
                                Text("Read-aloud uses the phone voice by default. Gemini voice sends the selected reply to Google and uses API quota.",style=MaterialTheme.typography.bodySmall)
                            }
                            Glass(Modifier.fillMaxWidth()) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Share saved memories and plans with Gemini", Modifier.weight(1f))
                                    Switch(checked = recall, onCheckedChange = vm::toggleRecall)
                                }
                                TextButton(onClick = { dialog = "Clear chat" }, enabled = !busy) {
                                    Text("Clear chat history")
                                }
                                TextButton(
                                    onClick = {
                                        ctx.startActivity(
                                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                                .putExtra(
                                                    Settings.EXTRA_APP_PACKAGE,
                                                    ctx.packageName,
                                                )
                                        )
                                    }
                                ) {
                                    Text("Notification settings")
                                }
                            }
                        }
                }
            }
            if (selectedPhotos.isNotEmpty() && (page=="Home" || page=="Chat")) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
                    selectedPhotos.forEach { uri ->
                        Box(Modifier.padding(end=8.dp)) {
                            PhotoThumbnail(uri)
                            IconButton(onClick={selectedPhotos.remove(uri)},modifier=Modifier.align(Alignment.TopEnd).size(20.dp).background(panel,androidx.compose.foundation.shape.CircleShape)) {
                                Icon(Icons.Outlined.Close,"Remove image",modifier=Modifier.size(14.dp))
                            }
                        }
                    }
                    Text("${selectedPhotos.size}/5 images · Gemini analysis",style=MaterialTheme.typography.bodySmall,color=ink.copy(.72f))
                }
            }
            if (page == "Home" || page == "Chat") {
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        draft = it.take(1600)
                        if (draft.isBlank()) voiceDraft = false
                    },
                    placeholder = { Text(if(page=="Home") "Bolo Arnav…" else "Message Task AI…") },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 5.dp)
                        .pearlGlass(SweptGlassShape),
                    maxLines = 4,
                    shape = SweptGlassShape,
                    colors =
                        OutlinedTextFieldDefaults.colors(
                            unfocusedContainerColor = Color.Transparent,
                            focusedContainerColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent,
                            focusedBorderColor = cyan.copy(.6f),
                        ),
                    leadingIcon = {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                        IconButton(enabled=!busy && selectedPhotos.size<5,onClick={photos.launch(arrayOf("image/*"))}) {
                            Icon(Icons.Outlined.Image,"Attach up to five images")
                        }
                        IconButton(enabled=!busy,onClick={
                            try {
                                dictate.launch(Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                    .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT,"Speak to Task AI"))
                            } catch(e:ActivityNotFoundException) { vm.notice.value="No speech input provider is available on this phone." }
                        }) { Icon(Icons.Outlined.Mic,"Dictate message") }
                        }
                    },
                    trailingIcon = {
                        IconButton(
                            enabled = !busy && (draft.isNotBlank() || selectedPhotos.isNotEmpty()),
                            onClick = {
                                if (vm.send(draft, selectedPhotos.toList(), voiceDraft &&
                                        IslandAppearance.prefs(ctx).getBoolean(IslandAppearance.SPEAK_REPLY, false))) {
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
            if (WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) == 0)
                GlassDock(page) { page = it }
        }
        OpeningGlassWave()
        SnackbarHost(snack, Modifier.align(Alignment.TopCenter).statusBarsPadding())
    }
    val sheet by vm.sheet.collectAsStateWithLifecycle()
    val sheetKind by vm.sheetKind.collectAsStateWithLifecycle()
    sheet?.let { BriefEditor(vm,it,sheetKind,busy,::notifications) }
    if(dialog=="Menu") {
        val menuState=rememberModalBottomSheetState(skipPartiallyExpanded=true)
        ModalBottomSheet(onDismissRequest={dialog=""},sheetState=menuState,containerColor=panel.copy(.98f),contentColor=ink,
            shape=RoundedCornerShape(topStart=30.dp,topEnd=30.dp),dragHandle={BottomSheetDefaults.DragHandle(color=edge.copy(.8f))}) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal=20.dp,vertical=8.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.padding(bottom=12.dp)) {
                    Box(Modifier.size(46.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Brush.linearGradient(listOf(cyan.copy(.18f),rose.copy(.18f)))),contentAlignment=Alignment.Center) { Orb(32.dp,true,OrbStyle.Composing) }
                    Spacer(Modifier.width(12.dp))
                    Column { Text("Task AI",fontSize=22.sp,fontWeight=FontWeight.SemiBold); Text("Your personal workspace",style=MaterialTheme.typography.bodySmall,color=ink.copy(.65f)) }
                }
                HorizontalDivider(color=edge.copy(.5f))
                val options=listOf(
                    Triple("Chat",Icons.Outlined.ChatBubbleOutline,"Ask, plan or analyze a photo"),
                    Triple("Memory",Icons.Outlined.Layers,"Saved notes and preferences"),
                    Triple("Settings",Icons.Outlined.Settings,"Gemini, voice and appearance"),
                    Triple("Aaj ka Brief",Icons.Outlined.CalendarToday,"Exams, assignments and reminders"),
                    Triple("Track a hackathon",Icons.Outlined.EmojiEvents,"Add a registration deadline"),
                    Triple("Explore hackathons ↗",Icons.Outlined.Explore,"Browse opportunities in your browser")
                )
                options.forEach { (name,icon,detail) ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable {
                        dialog=""
                        when(name) {
                            "Aaj ka Brief" -> dialog="Your Day"
                            "Track a hackathon" -> { vm.sheetKind.value="Hackathon"; vm.sheet.value="" }
                            "Explore hackathons ↗" -> try { ctx.startActivity(Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://devfolio.co/hackathons"))) } catch(e:ActivityNotFoundException) { vm.notice.value="No browser available" }
                            else -> page=name
                        }
                    }.padding(horizontal=10.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically) {
                        Icon(icon,null,tint=if(name=="Track a hackathon") rose else cyan,modifier=Modifier.size(22.dp))
                        Column(Modifier.padding(start=14.dp)) { Text(name,fontWeight=FontWeight.Medium); Text(detail,style=MaterialTheme.typography.bodySmall,color=ink.copy(.66f)) }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
    rescheduleId?.let { id ->
        AlertDialog(onDismissRequest = { rescheduleId = null },
            title = { Text("When should I remind you again?") },
            text = { Text("Pick a new date and time, or snooze for five minutes.") },
            confirmButton = {
                TextButton(onClick = {
                    if (!Alerts.canScheduleVoice(ctx)) {
                        requestExactReminders(ctx)
                    } else {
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
                    }
                }) { Text("Pick date and time") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { vm.completeSpoken(id); rescheduleId = null }) { Text("Done") }
                    TextButton(onClick = { vm.rescheduleSpoken(id, System.currentTimeMillis() + SpokenReminder.interval); rescheduleId = null }) { Text("5 more min") }
                    TextButton(onClick = { rescheduleId = null }) { Text("Cancel") }
                }
            })
    }
    when (dialog) {
        "Gemini key" -> {
            var secret by remember { mutableStateOf("") }
            AlertDialog(onDismissRequest={dialog=""},title={Text("Gemini API key")},text={
                OutlinedTextField(secret,{secret=it},label={Text("API key")},singleLine=true,
                    visualTransformation=androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password))
            },confirmButton={TextButton(enabled=!busy && secret.isNotBlank(),onClick={vm.saveKey(secret);secret="";dialog=""}) {Text("Save key")}},
            dismissButton={Row { if(configured) TextButton(onClick={vm.saveKey("");dialog=""}) {Text("Remove")};TextButton(onClick={dialog=""}) {Text("Cancel")} }})
        }

        "Menu" -> Unit

        "Your Day" ->
            AlertDialog(
                onDismissRequest = { dialog = "" },
                title = { Text("Aaj ka Brief") },
                text = {
                    val list =
                        items
                            .filter { it.kind in dev.taskai.domain.Deadlines.kinds || it.kind in listOf("Task", "Reminder", Alerts.voiceKind, SpokenReminder.kind) }
                            .sortedBy { it.done }
                    if (list.isEmpty()) Text("Tasks and reminders appear here.")
                    else
                        LazyColumn {
                            items(list, key = { it.id }) { entry ->
                                if (entry.kind == SpokenReminder.kind && !entry.done) {
                                    Glass(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                                        Text(entry.text, fontWeight = FontWeight.SemiBold)
                                        entry.due?.let { Text(timestamp(it)) }
                                        Row {
                                            TextButton(onClick = {
                                                vm.finish(entry)
                                            }) { Text("Done") }
                                            TextButton(onClick = {
                                                vm.rescheduleSpoken(entry.id, System.currentTimeMillis() + SpokenReminder.interval)
                                            }) { Text("5 more min") }
                                            TextButton(onClick = { rescheduleId = entry.id }) { Text("Pick time") }
                                        }
                                    }
                                } else EntryLine(entry, items.filter { e -> e.kind=="Exam" && !e.done },
                                    { e -> vm.skip(e) }) { e -> vm.finish(e) }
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
                    TextButton(
                        onClick = {
                            vm.clearChat()
                            dialog = ""
                        }
                    ) {
                        Text("Delete chat")
                    }
                },
                dismissButton = { TextButton(onClick = { dialog = "" }) { Text("Cancel") } },
            )
        "Memory setup" -> {
            AlertDialog(
                onDismissRequest={dialog=""},
                title={Text("Help Task AI know you")},
                text={
                    Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        Text("What are you studying or building? What goals, interests, deadlines, or work preferences would help me support you? Share only what you want remembered.")
                        OutlinedTextField(
                            value=profileResponse,
                            onValueChange={profileResponse=it.take(6000)},
                            modifier=Modifier.fillMaxWidth().heightIn(min=120.dp),
                            placeholder={Text("I’m studying…, working toward…, and I prefer…")},
                            minLines=4,
                            maxLines=7,
                        )
                        Text(
                            if(configured) "If you continue, this response is sent to Gemini to prepare memory notes. The notes are saved encrypted on this phone."
                            else "Add a Gemini API key in Settings to prepare notes. You can still add a memory manually.",
                            style=MaterialTheme.typography.bodySmall,color=ink.copy(.72f)
                        )
                    }
                },
                confirmButton={
                    TextButton(enabled=configured && !busy && profileResponse.isNotBlank(),onClick={
                        vm.learnAboutMe(profileResponse)
                        profileResponse=""
                        dialog=""
                    }) { Text("Prepare my memory") }
                },
                dismissButton={TextButton(onClick={dialog=""}) { Text("Cancel") }}
            )
        }
        "Open App" ->
            AppPicker(appQuery, { dialog = "" }) { component ->
                try {
                    ctx.startActivity(Intent.makeMainActivity(component))
                } catch (e: RuntimeException) {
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
                        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled())
                            TextButton(onClick = { notifications() }) { Text("Allow notifications") }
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
                                val t =
                                    Instant.ofEpochMilli(requireNotNull(p.due))
                                        .atZone(ZoneId.systemDefault())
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
                        if (p.kind == "Alarm") "Open Clock"
                        else if (p.kind == "App") "Open app"
                        else if (p.kind == dev.taskai.domain.DeviceCommands.youtubeSearch) "Search"
                        else if (p.kind == dev.taskai.domain.AlarmFollowUp.cancel) "Cancel alarm"
                        else "Save"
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
                if (kind == "Reminder")
                    OutlinedTextField(
                        minutes,
                        { minutes = it.take(6) },
                        singleLine = true,
                        label = { Text("Remind me in minutes") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
        confirmButton = {
            TextButton(
                enabled =
                    title.isNotBlank() && (kind != "Reminder" || (n != null && n in 1..525600)),
                onClick = {
                    save(
                        Plan(
                            if (kind == "Add Task") "Task" else kind,
                            title.trim(),
                            if (kind == "Reminder")
                                System.currentTimeMillis() + requireNotNull(n) * 60000
                            else null,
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
    val apps by
        produceState<List<Pair<String, ComponentName>>?>(null) {
            value = launcherApps(ctx)
        }
    LaunchedEffect(apps,initial) {
        if(initial.isNotBlank()) {
            val exact=apps.orEmpty().filter { dev.taskai.domain.AppNames.rank(it.first,it.second.packageName,initial)==0 }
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
                    apps.orEmpty().map { it to dev.taskai.domain.AppNames.rank(it.first,it.second.packageName,query) }
                        .filter { it.second < 99 }.sortedBy { it.second }.map { it.first }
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
    val action = if (Build.VERSION.SDK_INT >= 31 && !Alerts.canScheduleVoice(context))
        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM else Settings.ACTION_APPLICATION_DETAILS_SETTINGS
    runCatching { context.startActivity(Intent(action, android.net.Uri.parse("package:${context.packageName}"))) }
}
