package dev.taskai

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.datastore.preferences.core.*
import androidx.lifecycle.*
import androidx.room.withTransaction
import dev.taskai.domain.*
import java.time.ZonedDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

class AssistantVM(application: Application) : AndroidViewModel(application) {
    private val app = application as TaskApp
    val items = app.entries.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val busy = MutableStateFlow(false)

    data class OutgoingPrompt(val entry: Entry, val savedId: Long? = null)

    val outgoingPrompt = MutableStateFlow<OutgoingPrompt?>(null)
    private var nextPreviewId = -1L
    val latestSentPrompt = MutableStateFlow<Long?>(null)
    val notice = MutableStateFlow("")
    val proposal = MutableStateFlow<Plan?>(null)
    private var periodDraft: String? = null
    val latestMood = MutableStateFlow("NEUTRAL")
    private var proactiveCheckedSession = false
    val spokenAcknowledgement = MutableStateFlow(0L)

    val universalMemoryPrompt: String = PersonalDatasetImporter.UNIVERSAL_MEMORY_PROMPT
    val capabilityCatalog: List<AssistantCatalog.CapabilityCategory> = AssistantCatalog.categories

    private val styleField = stringPreferencesKey("local_reply_style")
    private val learningField = booleanPreferencesKey("learn_reply_style")

    private fun readStyle(cipher: String?): LocalStyle {
        if (cipher == null) return LocalStyle()
        return runCatching {
            val json = JSONObject(app.vault.open(cipher))
            LocalStyle(
                casual = json.optInt("casual").coerceIn(0, 24),
                total = json.optInt("total").coerceIn(0, 24),
                address = json.optString("address"),
                length = json.optString("length"),
                tone = json.optString("tone"),
                customPrompt = json.optString("customPrompt"),
                styleSignature = json.optString("styleSignature"),
            )
        }.getOrDefault(LocalStyle())
    }

    private fun sealStyleJson(style: LocalStyle): String = app.vault.seal(
        JSONObject()
            .put("casual", style.casual)
            .put("total", style.total)
            .put("address", style.address)
            .put("length", style.length)
            .put("tone", style.tone)
            .put("customPrompt", style.customPrompt)
            .put("styleSignature", style.styleSignature)
            .toString()
    )

    val localStyle = app.prefs.data.map { readStyle(it[styleField]) }.flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.Eagerly, LocalStyle())
    val styleLearning = app.prefs.data.map { it[learningField] ?: true }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    fun setStyleLearning(enabled: Boolean) = viewModelScope.launch {
        app.prefs.edit { it[learningField] = enabled }
    }

    fun resetLocalStyle() = work {
        app.prefs.edit { it.remove(styleField) }
        notice.value = "Learned reply style reset."
    }

    fun saveCustomPrompt(prompt: String) = work {
        val clean = prompt.trim().take(800)
        app.prefs.edit { prefs ->
            val prev = readStyle(prefs[styleField])
            prefs[styleField] = sealStyleJson(prev.copy(customPrompt = clean))
        }
        notice.value = if (clean.isBlank()) "Custom style prompt cleared." else "Saved custom AI talking style offline!"
    }

    fun importPersonalDataset(uri: Uri) = work {
        val raw = withContext(Dispatchers.IO) {
            app.contentResolver.openInputStream(uri)?.use { stream ->
                val cap = 4 * 1024 * 1024
                val out = java.io.ByteArrayOutputStream()
                var total = 0
                val chunk = ByteArray(16_384)
                while (total < cap) {
                    val n = stream.read(chunk)
                    if (n <= 0) break
                    val keep = minOf(n, cap - total)
                    out.write(chunk, 0, keep)
                    total += keep
                }
                out.toString(Charsets.UTF_8.name())
            }.orEmpty()
        }
        importPersonalTextInternal(raw)
    }

    fun importPersonalText(raw: String) = work {
        importPersonalTextInternal(raw)
    }

    private suspend fun importPersonalTextInternal(raw: String) {
        require(raw.isNotBlank()) { "Selected file or prompt has no readable text." }
        val result = withContext(Dispatchers.Default) { PersonalDatasetImporter.importRaw(raw) }
        require(result.parsedUserMessages > 0 || result.extractedMemories.isNotEmpty()) {
            "No personal notes or user messages found in that text."
        }
        withContext(Dispatchers.IO) {
            result.extractedName?.let { extracted ->
                GuardianManager.setUserName(app, extracted)
            }
            app.prefs.edit { prefs ->
                val prev = readStyle(prefs[styleField])
                val updated = prev.copy(
                    address = result.extractedName?.takeIf { prev.address.isBlank() } ?: prev.address,
                    tone = result.suggestedTone.ifBlank { prev.tone },
                    length = result.suggestedLength.ifBlank { prev.length },
                    styleSignature = result.styleSignature.ifBlank { prev.styleSignature },
                    casual = if (result.suggestedCasual) maxOf(prev.casual, 8) else prev.casual,
                    total = maxOf(prev.total, 10),
                )
                prefs[styleField] = sealStyleJson(updated)
            }
            val existingMem = app.rows.memoryRows()
                .map { app.openBodySafe(it.id, it.body).lowercase() }
                .toSet()
            var addedCount = 0
            for (note in result.extractedMemories) {
                if (note.lowercase() !in existingMem) {
                    app.add("Profile", note)
                    app.brain.observeUserMessage(note)
                    addedCount++
                }
            }
            withContext(Dispatchers.Main) {
                notice.value = "${result.detectedFormat}: learned style (${result.styleSignature.ifBlank { "matched" }}) + $addedCount personal notes from ${result.parsedUserMessages} entries!"
            }
        }
    }

    private suspend fun learnStyle(message: String): Pair<LocalStyle, Boolean> = withContext(Dispatchers.IO) {
        var style = LocalStyle()
        var corrected = false
        app.prefs.edit { prefs ->
            val previous = readStyle(prefs[styleField])
            val correction = previous.correction(message)
            corrected = correction != null
            style = correction ?: if (prefs[learningField] != false) previous.observe(message) else previous
            if (style != previous) {
                prefs[styleField] = sealStyleJson(style)
            }
        }
        if (corrected && style.address.isNotBlank()) {
            GuardianManager.setUserName(app, style.address)
        } else if (corrected && style.address.isBlank()) {
            GuardianManager.clearUserName(app)
        }
        style to corrected
    }

    private val orbKey = stringPreferencesKey("orb_style")
    val orbStyle = app.prefs.data.map { prefs -> OrbStyle.entries.firstOrNull { it.name == prefs[orbKey] } ?: OrbStyle.Listening }
        .stateIn(viewModelScope, SharingStarted.Eagerly, OrbStyle.Listening)

    fun selectOrb(style: OrbStyle) {
        viewModelScope.launch { app.prefs.edit { it[orbKey] = style.name } }
    }

    fun selectOrbByName(styleName: String) {
        val style = OrbStyle.entries.firstOrNull { it.name.equals(styleName.trim(), ignoreCase = true) } ?: return
        selectOrb(style)
    }

    val selectedPhotos = MutableStateFlow<List<Uri>>(emptyList())

    fun addSelectedPhotos(uris: List<Uri>) {
        val current = selectedPhotos.value
        val fresh = uris.distinct().filterNot { it in current }
        val room = (5 - current.size).coerceAtLeast(0)
        val added = fresh.take(room)
        added.forEach { uri ->
            runCatching {
                app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        if (added.isNotEmpty()) {
            selectedPhotos.value = current + added
        }
        if (fresh.size > room) {
            notice.value = "You can analyze up to five images at once."
        }
    }

    fun removeSelectedPhoto(uriString: String) {
        selectedPhotos.value = selectedPhotos.value.filterNot { it.toString() == uriString }
    }

    fun clearSelectedPhotos() {
        selectedPhotos.value = emptyList()
    }

    fun addQuickEntry(
        kind: String,
        title: String,
        dueMillis: Long? = null,
        recurrenceRule: String? = null,
    ) {
        if (busy.value) {
            notice.value = "Please wait for the current operation"
            return
        }
        val normalizedKind = when (kind.trim()) {
            "Add Task", "Task", "" -> "Task"
            "Reminder" -> "Reminder"
            SpokenReminder.kind -> SpokenReminder.kind
            "Memory" -> "Memory"
            else -> kind.trim()
        }
        val cleanTitle = title.trim().take(250)
        if (cleanTitle.isBlank()) {
            notice.value = "Enter a title first."
            return
        }
        val validDue = dueMillis?.takeIf { it > 0L }
        val cleanRule = recurrenceRule?.trim()?.takeIf { it.isNotEmpty() }
        store(Plan(normalizedKind, cleanTitle, validDue, recurrenceRule = cleanRule))
    }

    private val nightKey = booleanPreferencesKey("night_mode_v2")
    val night = app.prefs.data.map { it[nightKey] ?: false }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun setNight(value: Boolean) {
        viewModelScope.launch { app.prefs.edit { it[nightKey] = value } }
    }

    private fun work(onStart: () -> Unit = {}, block: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        onStart()
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                notice.value = (t.localizedMessage ?: t.message)
                    ?.takeIf { it.isNotBlank() }
                    ?.take(180)
                    ?: "Operation failed. Please retry."
            } finally {
                busy.value = false
            }
        }
    }

    fun store(p: Plan) = work {
        commitPlanImmediate(p, announceAssistant = true)
    }

    private suspend fun commitPlanImmediate(p: Plan, announceAssistant: Boolean) {
        require(p.title.isNotBlank())
        if (p.kind == "Reminder") {
            require(requireNotNull(p.due) > System.currentTimeMillis()) { "Choose a future time" }
        }
        if (p.kind in setOf(AlarmFollowUp.move, AlarmFollowUp.cancel)) {
            Alerts.changeDeviceAlarm(app, requireNotNull(p.targetId), requireNotNull(p.expectedDue), p.due)
            proposal.value = null
            if (announceAssistant) {
                app.add("Assistant", p.due?.let { "Alarm moved to " + timestamp(it) + "." } ?: "Alarm canceled.")
            }
            return
        }
        if (p.kind == DeviceCommands.scheduledAlarm) {
            val due = requireNotNull(p.due)
            Alerts.createDeviceAlarm(app, due)
            proposal.value = null
            if (announceAssistant) app.add("Assistant", "Alarm set for " + timestamp(due) + ".")
            return
        }
        if (p.kind == SpokenReminder.kind) {
            Alerts.createSpoken(app, p.title, requireNotNull(p.due), p.recurrenceRule)
            proposal.value = null
            notice.value = (if (p.recurrenceRule == "DAILY") "Daily voice reminder set for " else "Voice reminder set for ") +
                timestamp(requireNotNull(p.due))
            return
        }
        val deadlineDue = p.due
        if (p.kind in Deadlines.kinds && deadlineDue != null) {
            val next = Deadlines.next(deadlineDue, System.currentTimeMillis())
            val id = withContext(Dispatchers.IO) {
                app.rows.insert(
                    RowData(
                        kind = p.kind,
                        body = app.vault.seal(p.title),
                        due = deadlineDue,
                        nextAlert = next,
                        recurrenceRule = p.recurrenceRule,
                    )
                )
            }
            if (next != null) Alerts.schedule(app, id, next)
            runCatching { app.brain.recordItemCreated(id, p.kind, p.title, deadlineDue) }
            proposal.value = null
            notice.value = "Saved · " + p.title
            return
        }
        val id = app.add(p.kind, p.title, p.due, p.recurrenceRule)
        if (p.kind == "Reminder") Alerts.schedule(app, id, requireNotNull(p.due))
        runCatching { app.brain.recordItemCreated(id, p.kind, p.title, p.due) }
        proposal.value = null
        notice.value = "Saved · " + p.title
    }

    fun rescheduleSpoken(id: Long, due: Long) = viewModelScope.launch {
        runCatching {
            Alerts.rescheduleSpoken(app, id, due)
            notice.value = "Voice reminder moved to " + timestamp(due)
        }.onFailure { e ->
            notice.value = e.localizedMessage?.take(180) ?: "Could not move reminder."
        }
    }

    fun snoozeSpoken(id: Long) = viewModelScope.launch {
        runCatching {
            val next = Alerts.snoozeSpoken(app, id)
            if (next != null) {
                notice.value = "Snoozed 5 min · " + timestamp(next)
            }
        }.onFailure { e ->
            notice.value = e.localizedMessage?.take(180) ?: "Could not snooze reminder."
        }
    }

    val sheet = MutableStateFlow<String?>(null)
    val sheetKind = MutableStateFlow("Exam")

    fun readSheet(uri: Uri) = work {
        if (app.contentResolver.getType(uri).orEmpty().startsWith("image/")) {
            val raw = sheetText(app, uri)
            val lines = app.brain.cleanOcrDeadlineLines(raw, sheetKind.value, ZonedDateTime.now())
            val text = lines.joinToString("\n").ifBlank { raw }
            require(text.isNotBlank()) { "No clear text found in this photo offline. Try a sharper image or paste the dates." }
            sheetKind.value = "Exam"
            sheet.value = text
            notice.value = "Offline OCR scanned this photo. Review dates before saving."
        } else {
            val result = sheetText(app, uri)
            require(result.isNotBlank()) { "No text found. Try a clearer image or paste the dates." }
            sheet.value = result
        }
    }

    fun saveSheet(plans: List<Plan>) = work {
        val now = System.currentTimeMillis()
        val alarms = mutableListOf<Pair<Long, Long>>()
        val created = mutableListOf<Triple<Long, Plan, Long>>()
        withContext(Dispatchers.IO) {
            app.db.withTransaction {
                val existing = app.rows.watch().first().filter { it.kind in Deadlines.kinds }
                    .map { Triple(it.kind, app.openBodySafe(it.id, it.body), it.due) }.toMutableSet()
                for (p in plans) {
                    val due = requireNotNull(p.due)
                    val next = requireNotNull(Deadlines.next(due, now)) { "A deadline has passed. Review the dates." }
                    if (existing.add(Triple(p.kind, p.title, due))) {
                        val id = app.rows.insert(
                            RowData(
                                kind = p.kind,
                                body = app.vault.seal(p.title),
                                due = due,
                                nextAlert = next,
                                recurrenceRule = p.recurrenceRule,
                            )
                        )
                        alarms.add(id to next)
                        created.add(Triple(id, p, due))
                    }
                }
            }
        }
        RestoreWorker.enqueue(app)
        alarms.forEach { (id, time) -> Alerts.schedule(app, id, time) }
        created.forEach { (id, p, due) -> runCatching { app.brain.recordItemCreated(id, p.kind, p.title, due) } }
        sheet.value = null
        notice.value = "${alarms.size} new deadlines saved"
    }

    fun finish(e: Entry) {
        if (e.kind == SpokenReminder.kind) completeSpoken(e.id)
        else viewModelScope.launch { Alerts.finish(app, e.id) }
    }

    fun completeSpoken(id: Long) = viewModelScope.launch {
        if (Alerts.finishSpoken(app, id)) {
            notice.value = "Good job! Reminder marked done."
            spokenAcknowledgement.update { it + 1 }
        }
    }

    fun lockCaptured(id: Long) = viewModelScope.launch {
        val title = runCatching { CaptureStore.lockIn(app, id) }.getOrNull()
        notice.value = if (title != null) "Locked in: $title" else "Could not lock in captured item."
    }

    fun dismissCaptured(id: Long) = viewModelScope.launch {
        runCatching { CaptureStore.dismiss(app, id) }
    }

    fun scanSharedImages(uris: List<Uri>) = work {
        val allText = ArrayList<String>()
        var capturedCount = 0
        for (uri in uris.take(5)) {
            val raw = runCatching { sheetText(app, uri) }.getOrDefault("").trim()
            if (raw.isBlank()) continue
            allText.add(raw)
            val hits = AmbientCaptureEngine.extractFromOcrText("Shared screenshot", raw)
            hits.forEach { hit ->
                if (CaptureStore.enqueueCandidate(app, hit, postNotification = false) != null) capturedCount++
            }
        }
        if (capturedCount > 0) {
            notice.value = "Auto-captured $capturedCount item(s) — tap Lock In on Home!"
        } else {
            val merged = allText.joinToString("\n").trim()
            require(merged.isNotBlank()) { "No readable commitments or text found in image." }
            sheetKind.value = Deadlines.kind(merged) ?: "Exam"
            sheet.value = merged
            notice.value = "Scanned text from ${uris.size} image(s). Review before saving."
        }
    }

    fun captureSharedText(raw: String) = work {
        val text = raw.trim().take(12000)
        if (text.isBlank()) return@work
        val lines = text.lines().count { Deadlines.parse(it, Deadlines.kind(it) ?: "Hackathon", ZonedDateTime.now()) != null }
        if (lines >= 2) {
            sheetKind.value = Deadlines.kind(text) ?: "Hackathon"
            sheet.value = text
        } else {
            val candidates = AmbientCaptureEngine.extractFromOcrText("Shared message", text)
            var added = 0
            candidates.forEach { hit ->
                if (CaptureStore.enqueueCandidate(app, hit, postNotification = false) != null) added++
            }
            if (added > 0) {
                notice.value = "Auto-captured $added commitment(s) — tap Lock In on Home!"
            } else {
                sheetKind.value = Deadlines.kind(text) ?: "Hackathon"
                sheet.value = text
            }
        }
    }

    fun skip(e: Entry) = viewModelScope.launch { Alerts.finish(app, e.id, true) }

    fun forget(e: Entry) = viewModelScope.launch {
        val remaining = withContext(Dispatchers.IO) {
            app.rows.forget(e.id)
            app.rows.memoryRows().map { row ->
                Entry(
                    id = row.id,
                    kind = row.kind,
                    text = app.openBodySafe(row.id, row.body),
                    due = row.due,
                    done = row.done,
                    outcome = row.outcome,
                    recurrenceRule = row.recurrenceRule,
                    lastTriggeredAt = row.lastTriggeredAt,
                )
            }
        }
        app.brain.forgetMemory(e.text, remaining)
    }

    fun clearChat() = work {
        app.rows.clearChat()
        outgoingPrompt.value = null
        latestSentPrompt.value = null
    }

    fun remember(text: String) = work {
        require(text.isNotBlank())
        app.add("Memory", text.take(1200))
        app.brain.observeUserMessage(text.take(1200))
        notice.value = "Saved to local memory"
    }

    fun learnAboutMe(response: String) = work {
        require(response.isNotBlank()) { "Add a little about yourself first." }
        val imported = withContext(Dispatchers.Default) { PersonalDatasetImporter.importRaw(response) }
        val extra = app.brain.extractOfflineProfileNotes(response)
        val memories = (imported.extractedMemories + extra).distinct().take(20)
        require(memories.isNotEmpty()) { "I couldn't find a useful memory in that response. Add a little more detail." }
        withContext(Dispatchers.IO) {
            imported.extractedName?.let { GuardianManager.setUserName(app, it) }
            app.prefs.edit { prefs ->
                val prev = readStyle(prefs[styleField])
                prefs[styleField] = sealStyleJson(
                    prev.copy(
                        address = imported.extractedName?.takeIf { prev.address.isBlank() } ?: prev.address,
                        tone = imported.suggestedTone.ifBlank { prev.tone },
                        length = imported.suggestedLength.ifBlank { prev.length },
                        styleSignature = imported.styleSignature.ifBlank { prev.styleSignature },
                    )
                )
            }
            val existingMem = app.rows.memoryRows()
                .map { app.openBodySafe(it.id, it.body).lowercase() }
                .toSet()
            memories.forEach {
                if (it.lowercase() !in existingMem) {
                    app.add("Profile", it)
                    runCatching { app.brain.observeUserMessage(it) }
                }
            }
        }
        notice.value = "Saved ${memories.size} personalized notes offline on this phone!"
    }

    private val spokenPrompt = MutableStateFlow<Long?>(null)
    fun consumeSpokenReply(promptId: Long): Boolean = spokenPrompt.compareAndSet(promptId, null)

    fun maybeEmitProactiveCheckIn() {
        if (proactiveCheckedSession || busy.value) return
        proactiveCheckedSession = true
        viewModelScope.launch {
            if (busy.value) return@launch
            val current = items.value.takeIf { it.isNotEmpty() } ?: app.entries.first()
            val msg = runCatching {
                app.brain.buildProactiveCheckIn(current, localStyle.value, ZonedDateTime.now())
            }.getOrNull() ?: return@launch
            val lastAssistant = current.lastOrNull { it.kind == "Assistant" }?.text
            if (lastAssistant != msg) {
                app.add("Assistant", msg)
            }
        }
    }

    fun bargeIn() {
        LocalLlmEngine.abortGeneration()
        viewModelScope.launch {
            runCatching { app.brain.recordVoiceInterrupt() }
        }
    }

    fun send(raw: String, photos: List<Uri> = emptyList(), speakReply: Boolean = false): Boolean {
        return sendInternal(raw, photos, speakReply, replySink = null)
    }

    private fun sendInternal(
        raw: String,
        photos: List<Uri>,
        speakReply: Boolean,
        replySink: CompletableDeferred<String?>?,
    ): Boolean {
        if (busy.value || photos.size > 5) {
            replySink?.complete(null)
            return false
        }
        val hasPhotos = photos.isNotEmpty()
        val q = raw.trim().take(1600).ifBlank {
            if (hasPhotos) "Analyze these images and tell me what is important." else ""
        }
        if (q.isEmpty()) {
            replySink?.complete(null)
            return false
        }
        val text = q + if (hasPhotos) "\n[${photos.size} image attachments]" else ""
        val preview = OutgoingPrompt(Entry(nextPreviewId--, "You", text, null, false))
        work(onStart = { outgoingPrompt.value = preview }) {
            try {
                val previous = items.value.takeIf { it.isNotEmpty() } ?: app.entries.first()
                val id = app.add("You", text)
                spokenPrompt.value = id.takeIf { speakReply }
                latestSentPrompt.value = id
                outgoingPrompt.value = preview.copy(savedId = id)
                val out = executeTurn(q, photos, hasPhotos, previous, allowStreaming = false)
                val replyText = when (out) {
                    is TurnOutput.Immediate -> {
                        latestMood.value = out.mood
                        out.text
                    }
                    is TurnOutput.Streamed -> {
                        latestMood.value = out.mood
                        out.fallbackText
                    }
                }
                app.add("Assistant", replyText)
                replySink?.complete(replyText)
            } catch (e: CancellationException) {
                replySink?.complete(null)
                throw e
            } catch (t: Throwable) {
                val err = (t.localizedMessage ?: t.message)
                    ?.takeIf { it.isNotBlank() }
                    ?.take(180)
                    ?: "Operation failed. Please retry."
                notice.value = err
                replySink?.complete(err)
            } finally {
                if (outgoingPrompt.value?.savedId == null) outgoingPrompt.value = null
            }
        }
        return true
    }

    /** Sends a live-voice transcript through the full brain and awaits its reply text (never null on handled turns). */
    suspend fun sendAndAwaitVoiceReply(raw: String): String? {
        val q = raw.trim().take(1600)
        if (q.isEmpty()) return null
        val waitStart = System.currentTimeMillis()
        while (busy.value && System.currentTimeMillis() - waitStart < 8_000L) delay(15)
        if (busy.value) return null
        val deferred = CompletableDeferred<String?>()
        if (!sendInternal(q, emptyList(), speakReply = false, replySink = deferred)) {
            return null
        }
        return deferred.await()
    }

    /**
     * Streams a live-voice reply token-by-token (for Tier-2 LLM) or immediately (for Tier-1 Brain)
     * so IslandSpeech.speakStreamed achieves minimal time-to-first-audio.
     */
    suspend fun streamVoiceReply(
        raw: String,
        onMood: (String) -> Unit = {},
        onFinalText: (String) -> Unit = {},
    ): Flow<String>? {
        val q = raw.trim().take(1600)
        if (q.isEmpty()) return null
        val waitStart = System.currentTimeMillis()
        while (busy.value && System.currentTimeMillis() - waitStart < 8_000L) delay(15)
        if (busy.value) return null

        busy.value = true
        return try {
            val previous = items.value.takeIf { it.isNotEmpty() } ?: app.entries.first()
            app.add("You", q)
            when (val out = executeTurn(q, emptyList(), false, previous, allowStreaming = true)) {
                is TurnOutput.Immediate -> {
                    latestMood.value = out.mood
                    onMood(out.mood)
                    app.add("Assistant", out.text)
                    onFinalText(out.text)
                    busy.value = false
                    flowOf(out.text)
                }
                is TurnOutput.Streamed -> {
                    latestMood.value = out.mood
                    onMood(out.mood)
                    flow {
                        val sb = StringBuilder()
                        var streamFailed = false
                        try {
                            out.tokenFlow.collect { chunk ->
                                if (chunk.isNotEmpty()) {
                                    sb.append(chunk)
                                    emit(chunk)
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            streamFailed = true
                            if (sb.isEmpty() && out.fallbackText.isNotBlank()) {
                                sb.append(out.fallbackText)
                                emit(out.fallbackText)
                            }
                        } finally {
                            withContext(NonCancellable) {
                                val finalReply = sb.toString().trim().ifBlank {
                                    if (streamFailed) out.fallbackText.ifBlank { "Could not complete that reply." } else out.fallbackText
                                }
                                if (finalReply.isNotBlank()) {
                                    app.add("Assistant", finalReply)
                                    onFinalText(finalReply)
                                }
                                busy.value = false
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            busy.value = false
            throw e
        } catch (t: Throwable) {
            busy.value = false
            val err = (t.localizedMessage ?: t.message)
                ?.takeIf { it.isNotBlank() }
                ?.take(180)
                ?: "Operation failed. Please retry."
            notice.value = err
            onFinalText(err)
            flowOf(err)
        }
    }

    private var cachedInstalledApps: List<Pair<String, android.content.ComponentName>> = emptyList()
    private var appsCachedAt: Long = 0L

    private suspend fun installedAppsCached(): List<Pair<String, ComponentName>> {
        val nowMs = System.currentTimeMillis()
        if (cachedInstalledApps.isEmpty() || nowMs - appsCachedAt > 60_000L) {
            cachedInstalledApps = launcherApps(app)
            appsCachedAt = nowMs
        }
        return cachedInstalledApps
    }

    suspend fun getInstalledApps(): List<Pair<String, ComponentName>> = installedAppsCached()

    suspend fun getInstalledAppsJson(): String =
        WebUiStateMapper.buildAppsJson(installedAppsCached()).toString()

    suspend fun prepareThumbnailDataUrl(uri: Uri): String? =
        WebUiStateMapper.prepareThumbnailDataUrl(app, uri)

    private sealed interface TurnOutput {
        data class Immediate(val text: String, val mood: String = "NEUTRAL") : TurnOutput
        data class Streamed(
            val mood: String,
            val fallbackText: String,
            val tokenFlow: Flow<String>,
        ) : TurnOutput
    }

    private suspend fun executeTurn(
        q: String,
        photos: List<Uri>,
        hasPhotos: Boolean,
        previous: List<Entry>,
        allowStreaming: Boolean,
    ): TurnOutput {
        val pendingPeriod = periodDraft
        periodDraft = null
        if (hasPhotos) {
            val ocrParts = photos.mapNotNull { uri ->
                runCatching { sheetText(app, uri) }.getOrNull()?.takeIf { it.isNotBlank() }
            }
            val combinedOcr = ocrParts.joinToString("\n").trim()
            if (combinedOcr.isBlank()) {
                return TurnOutput.Immediate("Offline OCR couldn't read clear text from this photo. Try a sharper, well-lit image.")
            }
            val now = ZonedDateTime.now()
            val cleanedLines = app.brain.cleanOcrDeadlineLines(combinedOcr, "Exam", now)
            val parsedDates = cleanedLines.filter { Deadlines.parse(it, "Exam", now) != null }
            return if (parsedDates.isNotEmpty()) {
                sheetKind.value = Deadlines.kind(combinedOcr) ?: "Exam"
                sheet.value = cleanedLines.joinToString("\n")
                TurnOutput.Immediate("Offline OCR found ${parsedDates.size} dated item(s) across ${photos.size} photo(s). Review them before saving.")
            } else {
                val preview = combinedOcr.replace(Regex("""\s+"""), " ").take(650)
                app.brain.observeUserMessage(preview)
                TurnOutput.Immediate("Offline OCR read this text from your image:\n\n$preview\n\n(No future exam/assignment dates detected — tap Remember to save it.)")
            }
        }

        val (style, corrected) = learnStyle(q)
        if (corrected) {
            return TurnOutput.Immediate("Got it. I saved your reply preference on this phone.")
        }

        val now = ZonedDateTime.now()
        val nowMs = now.toInstant().toEpochMilli()
        val commandText = pendingPeriod?.let { DeviceCommands.completePeriod(it, q) } ?: q
        when (val result = resolveDeviceCommand(app, commandText, now)) {
            is DeviceCommands.Result.Ready -> {
                runCatching { app.brain.observeUserMessage(q) }
                proposal.value = result.plan
                val message = when (result.plan.kind) {
                    SpokenReminder.kind -> "Review your spoken reminder. It repeats every five minutes until marked done or moved."
                    AlarmFollowUp.move -> "Review the new time for your alarm."
                    AlarmFollowUp.cancel -> "Review the alarm you want to cancel."
                    DeviceCommands.scheduledAlarm -> "Review your alarm for " + timestamp(requireNotNull(result.plan.due)) + "."
                    else -> "Review the proposed " + result.plan.kind.lowercase() + "."
                }
                return TurnOutput.Immediate(message)
            }
            is DeviceCommands.Result.Clarify -> {
                periodDraft = result.meridiemDraft
                return TurnOutput.Immediate(result.question)
            }
            DeviceCommands.Result.Unhandled -> Unit
        }

        if (OfflineBrain.isReminderCompletionPhrase(q)) {
            val activeSpokenRows = withContext(Dispatchers.IO) { app.rows.activeSpokenRows() }
            val trigMap = HashMap<Long, Long?>().apply {
                previous.forEach { put(it.id, it.lastTriggeredAt) }
                activeSpokenRows.forEach { put(it.id, it.lastTriggeredAt) }
            }
            val liveItems = if (activeSpokenRows.isNotEmpty()) {
                val spokenFromDb = activeSpokenRows.map { r ->
                    OfflineBrain.LiveItem(r.id, r.kind, app.openBodySafe(r.id, r.body), r.due, r.done)
                }
                val other = previous.filter { it.kind != SpokenReminder.kind }
                    .map { OfflineBrain.LiveItem(it.id, it.kind, it.text, it.due, it.done) }
                other + spokenFromDb
            } else {
                previous.map { OfflineBrain.LiveItem(it.id, it.kind, it.text, it.due, it.done) }
            }
            val matchedSpoken = OfflineBrain.findCompletableSpokenReminder(q, liveItems, nowMs) { id -> trigMap[id] }
            if (matchedSpoken != null && Alerts.finishSpoken(app, matchedSpoken.id)) {
                spokenAcknowledgement.update { it + 1 }
                val cleanTitle = matchedSpoken.text.substringBefore('\n')
                return TurnOutput.Immediate("Good job! Marked \"$cleanTitle\" as done.", mood = "HAPPY_WIN")
            }
        }

        val tracked = previous.filter { !it.done && it.kind in Deadlines.kinds }
        val completed = Regex("""(?i)\b(ho gaya|kar liya|registered|submitted|done|stop reminders|band kar do)\b|हो गया|कर लिया|बंद कर दो""")
        if (completed.containsMatchIn(q)) {
            val words = completed.replace(q, "").lowercase()
                .split(Regex("""[^\p{L}\p{N}]+"""))
                .filter { it.isNotBlank() && it !in setOf("hai", "maine", "is", "the", "for", "i", "have", "my", "register", "submit", "wala", "ka", "ki", "ke") }
            val matches = tracked.filter { e -> words.isNotEmpty() && words.all { w -> (e.text + " " + e.kind).contains(w, true) } }
                .ifEmpty {
                    if (words.isEmpty()) emptyList()
                    else tracked.map { e -> e to words.count { w -> (e.text + " " + e.kind).contains(w, true) } }
                        .filter { it.second > 0 }.sortedByDescending { it.second }.take(1).map { it.first }
                }
            if (matches.size == 1) {
                Alerts.finish(app, matches.single().id)
                return TurnOutput.Immediate("Done. Reminders stopped for " + matches.single().text.substringBefore('\n') + ".")
            } else if (tracked.isNotEmpty()) {
                return TurnOutput.Immediate("Open Aaj ka Brief and tap the check beside the item you finished.")
            }
        }

        if (Regex("""(?i)should i|jaana chahiye|jana chahiye|जाना चाहिए|worth it""").containsMatchIn(q)) {
            val events = tracked.filter { it.kind == "Hackathon" }
            val named = events.filter { q.contains(it.text.substringBefore('\n'), true) }
            val candidates = named.ifEmpty { events }
            if (candidates.isNotEmpty()) {
                runCatching { app.brain.observeUserMessage(q) }
                val advice = candidates.take(8).joinToString("\n\n") { e ->
                    e.text + "\nRegister by " + timestamp(requireNotNull(e.due)) + ". " + hackathonAdvice(e, tracked)
                }
                return TurnOutput.Immediate(advice)
            }
        }

        val category = Deadlines.kind(q)
        val isStructuredDatesheet = category != null && (
            q.contains('\n') || q.contains('|') ||
                Regex("""\b\d{1,2}[./-]\d{1,2}[./-]\d{4}\b|\b\d{4}-\d{1,2}-\d{1,2}\b""").containsMatchIn(q)
            )
        if (isStructuredDatesheet && q.lines().any { Deadlines.parse(it, category, ZonedDateTime.now()) != null }) {
            sheetKind.value = category
            sheet.value = q
            return TurnOutput.Immediate("Opened the $category datesheet editor so you can review and save your deadlines.")
        }
        if (category != null && Regex("(?i)when|kab|list|upcoming|pending|deadlines").containsMatchIn(q)) {
            val result = tracked.filter { it.kind == category }.sortedBy { it.due }
            val msg = result.joinToString("\n") { it.text + " · " + timestamp(requireNotNull(it.due)) }
                .ifBlank { "No pending " + category.lowercase() + " deadlines." }
            return TurnOutput.Immediate(msg)
        }

        val installedApps = installedAppsCached()
        val direct = if (q.length <= 70 &&
            installedApps.any { AppNames.rank(it.first, it.second.packageName, q) == 0 }
        ) Plan("App", q) else null
        if (direct != null) {
            runCatching { app.brain.recordAppLaunch(q) }
            proposal.value = direct
            return TurnOutput.Immediate("Prepared a " + direct.kind.lowercase() + " request. Review it before continuing.")
        }

        val appLabels = installedApps.map { it.first to it.second.packageName }
        if (allowStreaming) {
            val session = app.brain.processChatStream(q, style, previous, appLabels, now)
            val brainReply = session.response
            val immediateOverride = handleBrainActions(brainReply)
            if (immediateOverride != null) {
                return TurnOutput.Immediate(immediateOverride, brainReply.detectedMood)
            }
            return TurnOutput.Streamed(
                mood = brainReply.detectedMood,
                fallbackText = brainReply.reply ?: "Got it.",
                tokenFlow = session.tokenFlow,
            )
        }

        val brainReply = app.brain.processChat(q, style, previous, appLabels, now)
        val immediateOverride = handleBrainActions(brainReply)
        return TurnOutput.Immediate(
            text = immediateOverride ?: brainReply.reply ?: "Got it.",
            mood = brainReply.detectedMood,
        )
    }

    private suspend fun handleBrainActions(brainReply: OfflineBrain.BrainResponse): String? {
        brainReply.markDoneItem?.let { item ->
            if (item.kind == SpokenReminder.kind) {
                Alerts.finishSpoken(app, item.id)
                spokenAcknowledgement.update { it + 1 }
            } else {
                Alerts.finish(app, item.id)
            }
            return null
        }
        val planned = brainReply.plan ?: return null
        if (brainReply.autoCommit) {
            val commitResult = runCatching {
                commitPlanImmediate(planned, announceAssistant = false)
                brainReply.extraPlan?.let { ep -> commitPlanImmediate(ep, announceAssistant = false) }
            }
            if (commitResult.isFailure) {
                proposal.value = planned
                val reason = commitResult.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: "Check permissions and review the proposed ${planned.kind.lowercase()}."
                return "Couldn't save automatically: $reason"
            }
        } else {
            proposal.value = planned
        }
        return null
    }
}
