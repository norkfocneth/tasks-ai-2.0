package dev.taskai

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.Voice
import android.util.Base64
import androidx.core.app.NotificationManagerCompat
import dev.taskai.domain.AlarmFollowUp
import dev.taskai.domain.AssistantCatalog
import dev.taskai.domain.Deadlines
import dev.taskai.domain.DeviceCommands
import dev.taskai.domain.LocalStyle
import dev.taskai.domain.Plan
import dev.taskai.domain.SpokenReminder
import java.io.ByteArrayOutputStream
import java.time.ZonedDateTime
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object WebUiStateMapper {
    private val thumbnailCache = ConcurrentHashMap<String, String>()

    suspend fun prepareThumbnailDataUrl(context: Context, uri: Uri): String? {
        val key = uri.toString()
        thumbnailCache[key]?.let { return it }
        val encoded = withContext(Dispatchers.IO) {
            runCatching {
                val resolver = context.contentResolver
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    ?: return@runCatching null
                val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                if (maxDim <= 0) return@runCatching null
                var sample = 1
                while (maxDim / (sample * 2) > 96) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                    ?: return@runCatching null
                try {
                    val out = ByteArrayOutputStream()
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
                    "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                } finally {
                    bitmap.recycle()
                }
            }.getOrNull()
        }
        if (encoded != null) {
            if (thumbnailCache.size >= 32) {
                thumbnailCache.clear()
            }
            thumbnailCache[key] = encoded
        }
        return encoded
    }

    fun resolveUserName(context: Context, items: List<Entry>, localStyle: LocalStyle): String? {
        val fromProfile = items.lastOrNull {
            it.kind in listOf("Profile", "Memory") && it.text.startsWith("Name:", ignoreCase = true)
        }?.text?.substringAfter(":")?.trim()?.takeIf { it.isNotBlank() }
        return localStyle.address.trim().takeIf { it.isNotBlank() }
            ?: fromProfile
            ?: GuardianManager.savedUserName(context)
    }

    fun buildAppStateJson(
        context: Context,
        night: Boolean,
        orbStyle: OrbStyle,
        busy: Boolean,
        items: List<Entry>,
        latestMood: String,
        latestSentPromptId: Long?,
        outgoingPrompt: AssistantVM.OutgoingPrompt?,
        guardianStats: GuardianManager.GuardianStats,
        localStyle: LocalStyle,
        styleLearning: Boolean,
        universalMemoryPrompt: String,
        capabilityCatalog: List<AssistantCatalog.CapabilityCategory>,
        selectedPhotoThumbnails: List<Pair<String, String?>>,
        proposal: Plan?,
        sheetRaw: String?,
        sheetKind: String,
        activeProactiveAlert: ActiveSpokenAlert?,
        rescheduleTargetId: Long?,
        exactAlarmNeeded: Boolean,
        readingMessageId: Long?,
        islandActive: Boolean,
        islandStatus: String,
        whisperDownloading: Boolean,
        whisperProgress: Int,
        llmDownloading: Boolean,
        llmProgress: Int,
        llmStatus: String,
        reminderPlaybackResult: String,
        now: ZonedDateTime = ZonedDateTime.now(),
        llmDownloadingModelId: String = "",
        neuralTtsDownloading: Boolean = false,
        neuralTtsDownloadingId: String = "",
        neuralTtsProgress: Int = 0,
        neuralTtsStatus: String = "",
    ): JSONObject {
        val today = now.toLocalDate()
        val userName = resolveUserName(context, items, localStyle)

        val entriesArray = JSONArray()
        for (entry in items) {
            val countdown = entry.due?.takeIf {
                entry.kind in Deadlines.kinds ||
                    entry.kind in listOf("Task", "Reminder", Alerts.voiceKind, SpokenReminder.kind)
            }?.let { Deadlines.countdown(it, today) }
            val advice = if (entry.kind == "Hackathon" && !entry.done) {
                hackathonAdvice(entry, items, now)
            } else {
                null
            }
            entriesArray.put(
                JSONObject()
                    .put("id", entry.id)
                    .put("kind", entry.kind)
                    .put("text", entry.text)
                    .putNullable("due", entry.due)
                    .put("done", entry.done)
                    .putNullable("outcome", entry.outcome)
                    .putNullable("recurrenceRule", entry.recurrenceRule)
                    .putNullable("lastTriggeredAt", entry.lastTriggeredAt)
                    .putNullable("countdown", countdown)
                    .putNullable("advice", advice)
            )
        }

        val capturedCommits = items
            .filter { it.kind == CaptureStore.KIND_CAPTURED && !it.done }
            .mapNotNull(CaptureStore::decodeEntry)
            .asReversed()
        val capturedArray = JSONArray()
        for (cap in capturedCommits) {
            capturedArray.put(
                JSONObject()
                    .put("id", cap.id)
                    .put("title", cap.title)
                    .put("suggestedKind", cap.suggestedKind)
                    .putNullable("dueMillis", cap.dueMillis)
                    .put("sourceLabel", cap.sourceLabel)
                    .put("snippet", cap.snippet)
            )
        }

        val catalogArray = JSONArray()
        for (cat in capabilityCatalog) {
            catalogArray.put(
                JSONObject()
                    .put("id", cat.id)
                    .put("title", cat.title)
                    .put("summary", cat.summary)
                    .put("examplesEn", JSONArray(cat.examplesEn))
                    .put("examplesHi", JSONArray(cat.examplesHi))
            )
        }

        val photosArray = JSONArray()
        for ((uri, thumb) in selectedPhotoThumbnails) {
            photosArray.put(
                JSONObject()
                    .put("uri", uri)
                    .putNullable("thumbnailDataUrl", thumb)
            )
        }

        val outgoingJson = outgoingPrompt?.let { out ->
            JSONObject()
                .put("id", out.entry.id)
                .putNullable("savedId", out.savedId)
                .put("text", out.entry.text)
        }

        val proposalJson = proposal?.let { p ->
            val actionLabel = when (p.kind) {
                "Alarm" -> "Open Clock"
                "App" -> "Open app"
                DeviceCommands.youtubeSearch -> "Search"
                AlarmFollowUp.cancel -> "Cancel alarm"
                else -> "Save"
            }
            JSONObject()
                .put("kind", p.kind)
                .put("title", p.title)
                .putNullable("due", p.due)
                .putNullable("expectedDue", p.expectedDue)
                .putNullable("recurrenceRule", p.recurrenceRule)
                .put("actionLabel", actionLabel)
        }

        val sheetJson = sheetRaw?.let { raw ->
            val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
            val plans = lines.mapNotNull { Deadlines.parse(it, sheetKind, now) }
            val sheetItems = JSONArray()
            for (plan in plans) {
                sheetItems.put(
                    JSONObject()
                        .put("kind", plan.kind)
                        .put("title", plan.title)
                        .putNullable("due", plan.due)
                )
            }
            JSONObject()
                .put("raw", raw)
                .put("kind", sheetKind)
                .put("parsedCount", plans.size)
                .put("skippedCount", (lines.size - plans.size).coerceAtLeast(0))
                .put("items", sheetItems)
        }

        val alertJson = activeProactiveAlert?.let { alert ->
            JSONObject()
                .put("id", alert.id)
                .put("title", alert.title)
                .put("due", alert.due)
                .put("isRecurring", alert.isRecurring)
                .put("triggeredAt", alert.triggeredAt)
        }

        val settingsJson = buildSettingsJson(
            context = context,
            islandActive = islandActive,
            islandStatus = islandStatus,
            whisperDownloading = whisperDownloading,
            whisperProgress = whisperProgress,
            llmDownloading = llmDownloading,
            llmProgress = llmProgress,
            llmStatus = llmStatus,
            llmDownloadingModelId = llmDownloadingModelId,
            neuralTtsDownloading = neuralTtsDownloading,
            neuralTtsDownloadingId = neuralTtsDownloadingId,
            neuralTtsProgress = neuralTtsProgress,
            neuralTtsStatus = neuralTtsStatus,
            reminderPlaybackResult = reminderPlaybackResult,
        )

        return JSONObject()
            .put("night", night)
            .put("orbStyle", orbStyle.name)
            .put("allOrbStyles", JSONArray(OrbStyle.entries.map { it.name }))
            .put("busy", busy)
            .putNullable("userName", userName)
            .put("latestMood", latestMood)
            .putNullable("latestSentPromptId", latestSentPromptId)
            .putNullable("outgoingPrompt", outgoingJson)
            .put("entries", entriesArray)
            .put("capturedCommits", capturedArray)
            .put(
                "guardianStats",
                JSONObject()
                    .put("capturesFound", guardianStats.capturesFound)
                    .put("capturesLocked", guardianStats.capturesLocked)
            )
            .put(
                "localStyle",
                JSONObject()
                    .put("friendly", localStyle.friendly)
                    .put("length", localStyle.length)
                    .put("address", localStyle.address)
                    .put("tone", localStyle.tone)
                    .put("customPrompt", localStyle.customPrompt)
                    .put("styleSignature", localStyle.styleSignature)
            )
            .put("styleLearning", styleLearning)
            .put("universalMemoryPrompt", universalMemoryPrompt)
            .put("capabilityCatalog", catalogArray)
            .put("selectedPhotos", photosArray)
            .putNullable("proposal", proposalJson)
            .putNullable("sheet", sheetJson)
            .putNullable("activeProactiveAlert", alertJson)
            .putNullable("rescheduleTargetId", rescheduleTargetId)
            .put("exactAlarmNeeded", exactAlarmNeeded)
            .putNullable("readingMessageId", readingMessageId)
            .put("settings", settingsJson)
    }

    private fun buildSettingsJson(
        context: Context,
        islandActive: Boolean,
        islandStatus: String,
        whisperDownloading: Boolean,
        whisperProgress: Int,
        llmDownloading: Boolean,
        llmProgress: Int,
        llmStatus: String,
        llmDownloadingModelId: String,
        neuralTtsDownloading: Boolean,
        neuralTtsDownloadingId: String,
        neuralTtsProgress: Int,
        neuralTtsStatus: String,
        reminderPlaybackResult: String,
    ): JSONObject {
        val prefs = IslandAppearance.prefs(context)
        val selectedWhisper = OfflineVoice.selected(context)
        val whisperReady = OfflineVoice.ready(context, selectedWhisper)
        val llmNativeReady = LlamaBridge.isAvailable()
        val llmDownloaded = LocalLlmEngine.isDownloaded(context)
        val llmCustomImported = LocalLlmEngine.isCustomImported(context)
        val llmEnabled = LocalLlmEngine.isEnabled(context)
        val selectedLlmModelId = LocalLlmEngine.selectedModelId(context)
        val activeLlmLabel = LocalLlmEngine.activeLlmLabel(context)
        val effectiveLlmDownloadingId = llmDownloadingModelId.ifEmpty { LocalLlmEngine.downloadingModelId(context) }

        val selectedNeuralTtsId = VoicePackManager.selectedPackId(context)
        val effectiveTtsDownloading = neuralTtsDownloading || VoicePackManager.isDownloading()
        val effectiveTtsDownloadingId = neuralTtsDownloadingId.ifEmpty { VoicePackManager.downloadingPackId(context) }
        val effectiveTtsProgress = if (neuralTtsProgress > 0) neuralTtsProgress else VoicePackManager.downloadProgress()
        val effectiveTtsStatus = neuralTtsStatus.ifEmpty { VoicePackManager.statusMessage() }

        val sttSummary = if (whisperReady) "${selectedWhisper.id} + Instant Mic" else "Instant System Mic"
        val ttsSummary = VoicePackManager.activeTtsSummary(context)
        val brainSummary = when {
            llmCustomImported && selectedLlmModelId == LocalLlmEngine.CUSTOM_MODEL_ID -> "Custom Hinglish GGUF"
            llmDownloaded -> "$activeLlmLabel (llama.cpp)"
            else -> "Encrypted Local Offline Brain"
        }

        val whisperModels = JSONArray()
        for (model in OfflineVoice.models) {
            whisperModels.put(
                JSONObject()
                    .put("id", model.id)
                    .put("sizeLabel", model.sizeLabel)
                    .put("englishOnly", model.englishOnly)
            )
        }

        val llmModelsJson = JSONArray()
        for (model in LocalLlmEngine.availableModels(context)) {
            llmModelsJson.put(
                JSONObject()
                    .put("id", model.id)
                    .put("displayName", model.displayName)
                    .put("tier", model.tier)
                    .put("sizeLabel", model.sizeLabel)
                    .put("downloaded", model.downloaded)
                    .put("active", model.active)
            )
        }

        val neuralTtsPacksJson = JSONArray()
        for (pack in VoicePackManager.availablePacks(context)) {
            neuralTtsPacksJson.put(
                JSONObject()
                    .put("id", pack.id)
                    .put("displayName", pack.displayName)
                    .put("language", pack.language)
                    .put("sizeLabel", pack.sizeLabel)
                    .put("downloaded", pack.downloaded)
                    .put("active", pack.active)
                    .put("imported", pack.imported)
            )
        }

        val edgeTtsVoice = EdgeTtsClient.selectedEdgeVoice(context)
        val edgeTtsVoicesJson = buildEdgeVoicesJson(EdgeTtsClient.availableVoices())
        val customTtsConfig = CustomTtsClient.loadConfig(context)

        val canScheduleExact = runCatching { Alerts.canScheduleVoice(context) }.getOrDefault(false)
        val notificationsEnabled = runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(false)
        val batteryOptimizationUnrestricted = runCatching {
            context.getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(context.packageName) ?: true
        }.getOrDefault(true)
        val overlayGranted = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        val llmSizeLabel = LocalLlmEngine.specFor(selectedLlmModelId)?.sizeLabel ?: LocalLlmEngine.SIZE_LABEL

        return JSONObject()
            .put("sttSummary", sttSummary)
            .put("ttsSummary", ttsSummary)
            .put("brainSummary", brainSummary)
            .put("canScheduleExact", canScheduleExact)
            .put("notificationsEnabled", notificationsEnabled)
            .put("batteryOptimizationUnrestricted", batteryOptimizationUnrestricted)
            .put("overlayGranted", overlayGranted)
            .put("islandActive", islandActive)
            .put("islandStatus", islandStatus)
            .put("islandOffset", prefs.getInt(IslandAppearance.OFFSET_KEY, 0).coerceIn(0, IslandAppearance.MAX_OFFSET))
            .put("islandWidth", prefs.getInt(IslandAppearance.WIDTH_KEY, IslandAppearance.WIDTH).coerceIn(88, 152))
            .put("islandSpeakReply", prefs.getBoolean(IslandAppearance.SPEAK_REPLY, false))
            .put("islandAutoAlarms", prefs.getBoolean(IslandAppearance.AUTO_ALARMS, false))
            .put("islandLiveLoop", prefs.getBoolean(IslandAppearance.LIVE_LOOP, false))
            .put("islandBargeIn", prefs.getBoolean(IslandAppearance.BARGE_IN, false))
            .put("selectedWhisperId", selectedWhisper.id)
            .put("whisperReady", whisperReady)
            .put("whisperDownloading", whisperDownloading)
            .put("whisperProgress", whisperProgress)
            .put("whisperModels", whisperModels)
            .put("llmNativeReady", llmNativeReady)
            .put("llmDownloaded", llmDownloaded)
            .put("llmCustomImported", llmCustomImported)
            .put("llmEnabled", llmEnabled)
            .put("llmDownloading", llmDownloading)
            .put("llmDownloadingModelId", effectiveLlmDownloadingId)
            .put("llmProgress", llmProgress)
            .put("llmStatus", llmStatus)
            .put("llmSizeLabel", llmSizeLabel)
            .put("selectedLlmModelId", selectedLlmModelId)
            .put("llmModels", llmModelsJson)
            .put("selectedNeuralTtsId", selectedNeuralTtsId)
            .put("neuralTtsDownloading", effectiveTtsDownloading)
            .put("neuralTtsDownloadingId", effectiveTtsDownloadingId)
            .put("neuralTtsProgress", effectiveTtsProgress)
            .put("neuralTtsStatus", effectiveTtsStatus)
            .put("neuralTtsPacks", neuralTtsPacksJson)
            .put("edgeTtsVoice", edgeTtsVoice)
            .put("edgeTtsVoices", edgeTtsVoicesJson)
            .put("customTtsEndpoint", customTtsConfig.endpoint)
            .put("customTtsModel", customTtsConfig.model)
            .put("customTtsVoice", customTtsConfig.voice)
            .put("customTtsFormat", customTtsConfig.format)
            .put("customTtsHasApiKey", customTtsConfig.hasApiKey)
            .put("customTtsKeyHint", customTtsConfig.keyHint)
            .put("ttsSpeed", finiteDouble(prefs.getFloat(IslandSpeech.SPEED_KEY, 1.06f).coerceIn(0.85f, 1.35f).toDouble(), 1.06))
            .put("ttsSelectedVoice", prefs.getString(IslandSpeech.VOICE_KEY, "").orEmpty())
            .put("reminderPlaybackResult", reminderPlaybackResult)
    }

    fun buildEdgeVoicesJson(voices: List<EdgeVoiceInfo>): JSONArray {
        val arr = JSONArray()
        for (voice in voices) {
            arr.put(
                JSONObject()
                    .put("name", voice.name)
                    .put("displayName", voice.displayName)
                    .put("locale", voice.locale)
            )
        }
        return arr
    }

    fun buildVoiceStateJson(state: VoiceUiState): JSONObject =
        JSONObject()
            .put("open", state.open)
            .put("phase", state.phase.name)
            .put("statusText", state.statusText)
            .put("audioLevel", finiteDouble(state.audioLevel.toDouble(), 0.0).coerceIn(0.0, 1.0))
            .put("lastUserText", state.lastUserText)
            .put("lastReplyText", state.lastReplyText)
            .put("partialText", state.partialText)
            .put("hasMicPermission", state.hasMicPermission)
            .put("systemMicAvailable", state.systemMicAvailable)
            .put("whisperReady", state.whisperReady)
            .put("selectedWhisperId", state.selectedWhisperId)
            .put("instantMic", state.instantMic)
            .put("autoLoop", state.autoLoop)
            .put("bargeIn", state.bargeIn)
            .put("llmReady", state.llmReady)
            .put("activeLlmLabel", state.activeLlmLabel)
            .put("activeTtsLabel", state.activeTtsLabel)
            .put("downloadingWhisper", state.downloadingWhisper)
            .put("whisperProgress", state.whisperProgress)

    fun buildAppsJson(apps: List<Pair<String, ComponentName>>): JSONArray {
        val arr = JSONArray()
        for ((label, component) in apps) {
            arr.put(
                JSONObject()
                    .put("label", label)
                    .put("packageName", component.packageName)
                    .put("component", component.className)
            )
        }
        return arr
    }

    fun buildTtsVoicesJson(voices: List<Voice>): JSONArray {
        val arr = JSONArray()
        for (voice in voices) {
            arr.put(
                JSONObject()
                    .put("name", voice.name)
                    .put("language", voice.locale.language)
                    .put("displayName", voice.locale.displayName)
            )
        }
        return arr
    }

    fun buildInsetsJson(
        topDp: Float,
        bottomDp: Float,
        leftDp: Float,
        rightDp: Float,
        imeBottomDp: Float,
        animatorsEnabled: Boolean,
    ): JSONObject =
        JSONObject()
            .put("top", finiteDouble(topDp.toDouble(), 0.0))
            .put("bottom", finiteDouble(bottomDp.toDouble(), 0.0))
            .put("left", finiteDouble(leftDp.toDouble(), 0.0))
            .put("right", finiteDouble(rightDp.toDouble(), 0.0))
            .put("imeBottom", finiteDouble(imeBottomDp.toDouble(), 0.0))
            .put("animatorsEnabled", animatorsEnabled)

    private fun finiteDouble(value: Double, fallback: Double): Double =
        if (value.isFinite()) value else fallback

    fun buildNavigateJson(
        route: String? = null,
        openDialog: String? = null,
        query: String? = null,
        draft: String? = null,
        appendDraft: Boolean = false,
        voiceDraft: Boolean = false,
    ): JSONObject =
        JSONObject().apply {
            if (route != null) put("route", route)
            if (openDialog != null) put("openDialog", openDialog)
            if (query != null) put("query", query)
            if (draft != null) put("draft", draft)
            if (appendDraft) put("appendDraft", true)
            if (voiceDraft) put("voiceDraft", true)
        }

    fun buildNoticeJson(message: String, id: Long): JSONObject =
        JSONObject()
            .put("message", message)
            .put("id", id)

    private fun JSONObject.putNullable(key: String, value: Any?): JSONObject =
        put(key, value ?: JSONObject.NULL)
}
