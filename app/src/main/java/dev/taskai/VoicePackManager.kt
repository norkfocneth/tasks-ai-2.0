package dev.taskai

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Process
import android.provider.OpenableColumns
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import dev.taskai.domain.HinglishTtsNormalizer
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.json.JSONArray
import org.json.JSONObject

internal enum class PackKind {
    PIPER_VITS,
    KOKORO,
    KITTEN,
    SUPERTONIC,
}

internal data class VoicePackSpec(
    val id: String,
    val displayName: String,
    val kind: PackKind,
    val language: String,
    val sizeLabel: String,
    val url: String,
    val defaultSpeakerId: Int = 0,
    val imported: Boolean = false,
)

internal data class VoicePackStatus(
    val id: String,
    val displayName: String,
    val kind: PackKind,
    val language: String,
    val sizeLabel: String,
    val downloaded: Boolean,
    val active: Boolean,
    val imported: Boolean = false,
)

internal data class PackArtifacts(
    val modelFile: File? = null,
    val tokensFile: File? = null,
    val espeakDataDir: File? = null,
    val voicesFile: File? = null,
    val durationPredictorFile: File? = null,
    val textEncoderFile: File? = null,
    val vectorEstimatorFile: File? = null,
    val vocoderFile: File? = null,
    val ttsJsonFile: File? = null,
    val unicodeIndexerFile: File? = null,
    val voiceStyleFile: File? = null,
)

internal data class ResolvedTtsRoute(
    val spec: VoicePackSpec,
    val artifacts: PackArtifacts,
    val normalizedText: String,
)

internal data class VoiceTestResult(
    val success: Boolean,
    val message: String,
)

/**
 * Manages bundled Silero VAD staging, offline neural TTS packs (Supertonic, KittenTTS Nano,
 * Kokoro 82M, imported local voices), Edge Neural TTS, Custom TTS APIs, and low-latency
 * pipelined AudioTrack streaming.
 */
internal object VoicePackManager {
    const val PREF_LIVE_LOOP = "hybrid_live_voice_loop"
    const val PREF_BARGE_IN = "hybrid_live_barge_in"
    const val PREF_SELECTED_TTS_PACK = "tts_neural_pack_id"

    const val MODE_AUTO = "auto"
    const val MODE_SYSTEM = "system"
    const val MODE_EDGE_NEURAL = "edge-neural"
    const val MODE_CUSTOM_API = "custom-api"

    const val PACK_SUPERTONIC = "supertonic-3-tts-int8"
    const val PACK_KITTEN_NANO = "kitten-nano-en-v0_8-int8"
    const val PACK_KOKORO = "kokoro-int8-en-v0_19"

    const val LOCAL_PACK_PREFIX = "local-"
    const val IMPORTED_METADATA_FILE = "imported_voices.json"

    const val MAX_COMPRESSED_BYTES = 250L * 1024L * 1024L
    const val MAX_EXTRACTED_BYTES = 350L * 1024L * 1024L
    const val MAX_EXTRACTED_ENTRIES = 5000

    data class StreamClause(
        val text: String,
        val pauseAfterMs: Long,
    )

    val catalog: List<VoicePackSpec> = listOf(
        VoicePackSpec(
            id = PACK_SUPERTONIC,
            displayName = "Supertonic · Fast Multilingual Neural",
            kind = PackKind.SUPERTONIC,
            language = "en",
            sizeLabel = "123 MB",
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2",
            defaultSpeakerId = 0,
        ),
        VoicePackSpec(
            id = PACK_KITTEN_NANO,
            displayName = "KittenTTS Nano · Ultra-Light Neural",
            kind = PackKind.KITTEN,
            language = "en",
            sizeLabel = "30 MB",
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kitten-nano-en-v0_8-int8.tar.bz2",
            defaultSpeakerId = 0,
        ),
        VoicePackSpec(
            id = PACK_KOKORO,
            displayName = "Kokoro 82M · Natural English Neural",
            kind = PackKind.KOKORO,
            language = "en",
            sizeLabel = "92 MB",
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-en-v0_19.tar.bz2",
            defaultSpeakerId = 0,
        ),
    )

    private val knownPackIds = catalog.map { it.id }.toSet()

    private val vadLock = Mutex()
    private val downloadLock = Mutex()
    private val ttsLock = Mutex()
    private val importMetaLock = Any()
    private val playbackLock = Any()
    private val playbackToken = AtomicLong(0L)

    internal interface AudioSink {
        fun writeBlocking(pcm: ByteArray, offset: Int, size: Int): Int
        fun playbackHeadFrames(fallback: Long): Long
        fun interruptAndStop()
        fun release()
        fun isPlaying(): Boolean
    }

    @Volatile
    internal var audioSinkFactoryForTests: ((sampleRate: Int, token: Long) -> AudioSink?)? = null
    @Volatile
    private var activePlaybackAbort: (() -> Unit)? = null

    private val downloadHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    @Volatile private var activeDownloadPackId: String = ""
    @Volatile private var activeDownloadProgress: Int = 0
    @Volatile private var activeStatusMessage: String = ""
    @Volatile private var activeDownloadJob: Job? = null
    @Volatile private var activeCall: Call? = null

    @Volatile private var cachedPackId: String? = null
    @Volatile private var cachedThreads: Int = 0
    @Volatile private var cachedTts: OfflineTts? = null
    @Volatile private var activeAudioSink: AudioSink? = null

    internal fun packsRootDir(context: Context): File =
        File(context.filesDir, "voice_packs").apply { mkdirs() }

    internal fun packDir(context: Context, packId: String): File =
        File(packsRootDir(context), packId)

    private fun importedMetadataFile(context: Context): File =
        File(packsRootDir(context), IMPORTED_METADATA_FILE)

    fun specFor(packId: String): VoicePackSpec? = catalog.firstOrNull { it.id == packId }

    fun specFor(context: Context, packId: String): VoicePackSpec? =
        specFor(packId) ?: loadImportedSpecs(context).firstOrNull { it.id == packId }

    internal fun loadImportedSpecs(context: Context): List<VoicePackSpec> = synchronized(importMetaLock) {
        val meta = File(File(context.filesDir, "voice_packs"), IMPORTED_METADATA_FILE)
        if (!meta.isFile) return emptyList()
        runCatching {
            val raw = meta.readText(Charsets.UTF_8)
            if (raw.isBlank()) return emptyList()
            val arr = JSONArray(raw)
            val list = ArrayList<VoicePackSpec>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                if (!id.startsWith(LOCAL_PACK_PREFIX) || id.length <= LOCAL_PACK_PREFIX.length) continue
                val kindName = obj.optString("kind").trim()
                val kind = runCatching { PackKind.valueOf(kindName) }.getOrNull() ?: continue
                list += VoicePackSpec(
                    id = id,
                    displayName = obj.optString("displayName").ifBlank { id },
                    kind = kind,
                    language = obj.optString("language").ifBlank { "en" },
                    sizeLabel = obj.optString("sizeLabel").ifBlank { "Local" },
                    url = "",
                    defaultSpeakerId = obj.optInt("defaultSpeakerId", 0),
                    imported = true,
                )
            }
            list
        }.getOrDefault(emptyList())
    }

    private fun saveImportedSpecs(context: Context, specs: List<VoicePackSpec>) {
        synchronized(importMetaLock) {
            val root = packsRootDir(context)
            val dst = File(root, IMPORTED_METADATA_FILE)
            val tmp = File(root, "$IMPORTED_METADATA_FILE.tmp")
            val arr = JSONArray()
            for (spec in specs) {
                arr.put(
                    JSONObject()
                        .put("id", spec.id)
                        .put("displayName", spec.displayName)
                        .put("kind", spec.kind.name)
                        .put("language", spec.language)
                        .put("sizeLabel", spec.sizeLabel)
                        .put("defaultSpeakerId", spec.defaultSpeakerId)
                )
            }
            tmp.writeText(arr.toString(2), Charsets.UTF_8)
            runCatching {
                Files.move(tmp.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }.recoverCatching {
                if (dst.exists()) dst.delete()
                check(tmp.renameTo(dst)) { "Failed to persist imported voice metadata." }
            }.getOrThrow()
        }
    }

    private fun allOfflineSpecs(context: Context): List<VoicePackSpec> =
        catalog + loadImportedSpecs(context)

    /**
     * Safely removes only obsolete/unknown subdirectories under filesDir/voice_packs.
     * Preserves catalog packs, imported_voices.json, registered local-* packs, and active downloads.
     */
    fun clearLegacyVoicePacks(context: Context) {
        val dir = File(context.filesDir, "voice_packs")
        if (!dir.isDirectory) return
        val downloadingId = activeDownloadPackId
        val importedIds = loadImportedSpecs(context).map { it.id }.toSet()
        dir.listFiles()?.forEach { child ->
            val keep = child.name in knownPackIds ||
                child.name == IMPORTED_METADATA_FILE ||
                child.name in importedIds ||
                (downloadingId.isNotEmpty() && child.name.startsWith("$downloadingId."))
            if (!keep) {
                runCatching { child.deleteRecursively() }
            }
        }
    }

    /** Stages bundled Silero VAD model from APK assets once into noBackupFilesDir for native access. */
    suspend fun ensureSileroVadPath(context: Context): String? = vadLock.withLock {
        withContext(Dispatchers.IO) {
            val dst = File(context.noBackupFilesDir, "silero_vad.onnx")
            if (dst.isFile && dst.length() > 100_000L) return@withContext dst.absolutePath
            val tmp = File(context.noBackupFilesDir, "silero_vad.tmp")
            runCatching {
                context.assets.open("ai/silero_vad.onnx").use { input ->
                    tmp.outputStream().buffered(32_768).use { output -> input.copyTo(output, 32_768) }
                }
                if (dst.exists()) dst.delete()
                check(tmp.renameTo(dst))
                dst.absolutePath
            }.getOrElse {
                tmp.delete()
                null
            }
        }
    }

    fun selectedPackId(context: Context): String {
        val raw = IslandAppearance.prefs(context).getString(PREF_SELECTED_TTS_PACK, MODE_AUTO)
        return when {
            raw == MODE_AUTO || raw == MODE_SYSTEM || raw == MODE_EDGE_NEURAL || raw == MODE_CUSTOM_API -> raw
            raw != null && specFor(context, raw) != null -> raw
            else -> MODE_AUTO
        }
    }

    fun selectPack(context: Context, packId: String): Boolean {
        val valid = packId == MODE_AUTO ||
            packId == MODE_SYSTEM ||
            packId == MODE_EDGE_NEURAL ||
            packId == MODE_CUSTOM_API ||
            specFor(context, packId) != null
        if (!valid) return false
        IslandAppearance.prefs(context).edit().putString(PREF_SELECTED_TTS_PACK, packId).apply()
        stopPlayback()
        return true
    }

    fun isPackDownloaded(context: Context, packId: String): Boolean {
        val spec = specFor(context, packId) ?: return false
        return resolvePackArtifacts(packDir(context, packId), spec) != null
    }

    fun isAnyPackDownloaded(context: Context): Boolean =
        allOfflineSpecs(context).any { isPackDownloaded(context, it.id) }

    fun availablePacks(context: Context): List<VoicePackStatus> {
        val selected = selectedPackId(context)
        return allOfflineSpecs(context).map { spec ->
            val downloaded = isPackDownloaded(context, spec.id)
            VoicePackStatus(
                id = spec.id,
                displayName = spec.displayName,
                kind = spec.kind,
                language = spec.language,
                sizeLabel = spec.sizeLabel,
                downloaded = downloaded,
                active = downloaded && selected == spec.id,
                imported = spec.imported,
            )
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun downloadingPackId(context: Context): String = activeDownloadPackId

    fun downloadingPackId(): String = activeDownloadPackId

    fun isDownloading(): Boolean = activeDownloadPackId.isNotEmpty()

    fun downloadProgress(): Int = activeDownloadProgress

    fun statusMessage(): String = activeStatusMessage

    fun activeTtsSummary(context: Context): String {
        val selected = selectedPackId(context)
        if (selected == MODE_SYSTEM) return "Built-In Phone Voice (Hindi/English)"
        if (selected == MODE_EDGE_NEURAL) {
            return "Microsoft Edge Neural (${EdgeTtsClient.selectedEdgeVoice(context)})"
        }
        if (selected == MODE_CUSTOM_API) {
            val cfg = CustomTtsClient.loadConfig(context)
            return "Custom TTS API (${cfg.model})"
        }
        val spec = specFor(context, selected)
        if (spec != null && isPackDownloaded(context, spec.id)) {
            return spec.displayName
        }
        return if (isAnyPackDownloaded(context)) {
            "Auto Neural + Built-In Phone Voice"
        } else {
            "Fast Built-In Phone Voice (Hindi/English)"
        }
    }

    fun activeTtsShortLabel(context: Context): String {
        return when (val selected = selectedPackId(context)) {
            MODE_SYSTEM -> "System TTS"
            MODE_EDGE_NEURAL -> "Edge Neural"
            MODE_CUSTOM_API -> "Custom API"
            PACK_SUPERTONIC -> if (isPackDownloaded(context, selected)) "Supertonic" else "System TTS"
            PACK_KITTEN_NANO -> if (isPackDownloaded(context, selected)) "KittenTTS Nano" else "System TTS"
            PACK_KOKORO -> if (isPackDownloaded(context, selected)) "Kokoro 82M" else "System TTS"
            MODE_AUTO -> {
                val active = allOfflineSpecs(context).firstOrNull { isPackDownloaded(context, it.id) }
                when {
                    active == null -> "System TTS"
                    active.id == PACK_SUPERTONIC -> "Supertonic"
                    active.id == PACK_KITTEN_NANO -> "KittenTTS Nano"
                    active.id == PACK_KOKORO -> "Kokoro 82M"
                    active.imported -> "Local Voice"
                    else -> active.displayName
                }
            }
            else -> {
                val spec = specFor(context, selected)
                when {
                    spec != null && isPackDownloaded(context, spec.id) ->
                        if (spec.imported) "Local Voice" else spec.displayName
                    isAnyPackDownloaded(context) -> "Local Voice"
                    else -> "System TTS"
                }
            }
        }
    }

    fun cancelDownload() {
        val job = activeDownloadJob
        val call = activeCall
        activeDownloadJob = null
        runCatching { call?.cancel() }
        job?.cancel()
        if (activeDownloadPackId.isNotEmpty()) {
            activeStatusMessage = "Voice pack download cancelled."
        }
    }

    suspend fun downloadPack(
        context: Context,
        packId: String,
        onProgress: (Int) -> Unit = {},
    ) {
        val spec = specFor(packId)
            ?: throw IllegalArgumentException("Unknown neural voice pack: $packId")
        downloadSpec(context, spec, spec.url, onProgress)
    }

    internal suspend fun downloadSpec(
        context: Context,
        spec: VoicePackSpec,
        sourceUrl: String,
        onProgress: (Int) -> Unit = {},
    ) = downloadLock.withLock {
        withContext(Dispatchers.IO) {
            if (isPackDownloaded(context, spec.id)) {
                activeDownloadProgress = 100
                activeStatusMessage = "${spec.displayName} is ready offline."
                onProgress(100)
                return@withContext
            }
            val root = packsRootDir(context)
            val archiveTmp = File(root, "${spec.id}.tar.bz2.tmp")
            val extractTmp = File(root, "${spec.id}.tmp")
            val targetDir = packDir(context, spec.id)

            activeDownloadPackId = spec.id
            activeDownloadProgress = 0
            activeStatusMessage = "Downloading ${spec.displayName}…"
            activeDownloadJob = currentCoroutineContext()[Job]

            val request = Request.Builder().url(sourceUrl).get().build()
            val call = downloadHttpClient.newCall(request)
            activeCall = call
            val cancelHook = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) runCatching { call.cancel() }
            }
            try {
                val response = try {
                    call.execute()
                } catch (io: IOException) {
                    if (call.isCanceled() || !currentCoroutineContext().isActive) {
                        throw CancellationException("Voice pack download cancelled.", io)
                    }
                    throw io
                }

                response.use { resp ->
                    check(resp.isSuccessful) { "Download failed (HTTP ${resp.code})." }
                    val body = resp.body ?: error("Empty download body.")
                    val expected = body.contentLength()
                    check(expected <= 0L || expected <= MAX_COMPRESSED_BYTES) {
                        "Voice pack exceeds compressed size guard (${MAX_COMPRESSED_BYTES / (1024 * 1024)} MB)."
                    }

                    var totalCompressed = 0L
                    var lastPct = -1
                    try {
                        body.byteStream().use { input ->
                            archiveTmp.outputStream().buffered(65_536).use { out ->
                                val buf = ByteArray(65_536)
                                while (true) {
                                    ensureActive()
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    if (n == 0) continue
                                    totalCompressed += n
                                    check(totalCompressed <= MAX_COMPRESSED_BYTES) {
                                        "Voice pack exceeds compressed size guard."
                                    }
                                    out.write(buf, 0, n)
                                    val pct = if (expected > 0L) {
                                        ((totalCompressed * 85L) / expected).toInt().coerceIn(0, 85)
                                    } else {
                                        0
                                    }
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        activeDownloadProgress = pct
                                        onProgress(pct)
                                    }
                                }
                            }
                        }
                    } catch (io: IOException) {
                        if (call.isCanceled() || !currentCoroutineContext().isActive) {
                            throw CancellationException("Voice pack download cancelled.", io)
                        }
                        throw io
                    }
                }

                ensureActive()
                activeStatusMessage = "Extracting ${spec.displayName}…"
                activeDownloadProgress = 90
                onProgress(90)

                archiveTmp.inputStream().use { stream ->
                    extractTarBz2ToPackDir(
                        archiveStream = stream,
                        targetDir = targetDir,
                        spec = spec,
                        tmpDir = extractTmp,
                    )
                }

                activeDownloadProgress = 100
                activeStatusMessage = "${spec.displayName} ready offline."
                onProgress(100)
            } catch (e: CancellationException) {
                activeStatusMessage = "Voice pack download cancelled."
                throw e
            } catch (e: Exception) {
                activeStatusMessage = e.message ?: "Voice pack download failed."
                throw e
            } finally {
                cancelHook?.dispose()
                if (activeCall === call) activeCall = null
                activeDownloadJob = null
                activeDownloadPackId = ""
                runCatching { archiveTmp.delete() }
                runCatching { extractTmp.deleteRecursively() }
            }
        }
    }

    internal fun extractTarBz2ToPackDir(
        archiveStream: InputStream,
        targetDir: File,
        spec: VoicePackSpec,
        tmpDir: File = File(targetDir.parentFile ?: targetDir.absoluteFile.parentFile, "${spec.id}.tmp"),
    ): PackArtifacts {
        extractArchiveToDir(archiveStream, ArchiveFormat.TAR_BZ2, tmpDir)
        return try {
            val resolved = resolvePackArtifacts(tmpDir, spec)
                ?: throw IllegalStateException("Voice pack archive is missing required model files (${spec.id}).")
            moveTempDirToTarget(tmpDir, targetDir, spec.id)
            resolvePackArtifacts(targetDir, spec) ?: resolved
        } finally {
            if (tmpDir.exists()) runCatching { tmpDir.deleteRecursively() }
        }
    }

    private enum class ArchiveFormat {
        ZIP,
        TAR,
        TAR_BZ2,
    }

    private fun extractArchiveToDir(
        archiveStream: InputStream,
        format: ArchiveFormat,
        tmpDir: File,
    ) {
        if (tmpDir.exists()) tmpDir.deleteRecursively()
        check(tmpDir.mkdirs()) { "Could not prepare voice pack directory." }
        val tmpCanonical = tmpDir.canonicalPath
        val tmpPrefix = tmpCanonical + File.separator

        var entriesCount = 0
        var totalExtractedBytes = 0L

        fun validateEntryName(entryName: String): File {
            require(entryName.isNotBlank() && !entryName.contains('\u0000')) {
                "Invalid archive entry name."
            }
            val outFile = File(tmpDir, entryName)
            val outCanonical = outFile.canonicalPath
            require(outCanonical == tmpCanonical || outCanonical.startsWith(tmpPrefix)) {
                "Blocked unsafe archive path traversal: $entryName"
            }
            return outFile
        }

        try {
            when (format) {
                ArchiveFormat.ZIP -> {
                    ZipInputStream(BufferedInputStream(archiveStream)).use { zipIn ->
                        val buf = ByteArray(32_768)
                        while (true) {
                            val entry = zipIn.nextEntry ?: break
                            entriesCount++
                            check(entriesCount <= MAX_EXTRACTED_ENTRIES) {
                                "Archive exceeds maximum entry count ($MAX_EXTRACTED_ENTRIES)."
                            }
                            val outFile = validateEntryName(entry.name)
                            if (entry.isDirectory) {
                                if (!outFile.exists()) check(outFile.mkdirs()) { "Failed to create directory ${entry.name}" }
                            } else {
                                if (entry.size > MAX_EXTRACTED_BYTES) {
                                    error("Archive entry exceeds extracted size guard.")
                                }
                                outFile.parentFile?.let { parent ->
                                    if (!parent.exists()) check(parent.mkdirs()) { "Failed to create parent directory." }
                                }
                                outFile.outputStream().buffered(32_768).use { out ->
                                    while (true) {
                                        val n = zipIn.read(buf)
                                        if (n < 0) break
                                        if (n == 0) continue
                                        totalExtractedBytes += n
                                        check(totalExtractedBytes <= MAX_EXTRACTED_BYTES) {
                                            "Voice pack exceeds extracted size guard (${MAX_EXTRACTED_BYTES / (1024 * 1024)} MB)."
                                        }
                                        out.write(buf, 0, n)
                                    }
                                }
                            }
                            zipIn.closeEntry()
                        }
                    }
                }
                ArchiveFormat.TAR, ArchiveFormat.TAR_BZ2 -> {
                    val buffered = BufferedInputStream(archiveStream)
                    val tarStreamSource: InputStream = if (format == ArchiveFormat.TAR_BZ2) {
                        BZip2CompressorInputStream(buffered)
                    } else {
                        buffered
                    }
                    tarStreamSource.use { src ->
                        TarArchiveInputStream(src).use { tarIn ->
                            val buf = ByteArray(32_768)
                            while (true) {
                                val entry = tarIn.nextEntry ?: break
                                entriesCount++
                                check(entriesCount <= MAX_EXTRACTED_ENTRIES) {
                                    "Archive exceeds maximum entry count ($MAX_EXTRACTED_ENTRIES)."
                                }
                                val entryName = entry.name
                                if (entry.isSymbolicLink || entry.isLink) {
                                    validateEntryName(entryName)
                                    continue
                                }
                                val outFile = validateEntryName(entryName)
                                if (entry.isDirectory) {
                                    if (!outFile.exists()) check(outFile.mkdirs()) { "Failed to create directory $entryName" }
                                } else if (entry.isFile) {
                                    val declaredSize = entry.size
                                    check(declaredSize <= MAX_EXTRACTED_BYTES) {
                                        "Archive entry exceeds extracted size guard."
                                    }
                                    outFile.parentFile?.let { parent ->
                                        if (!parent.exists()) check(parent.mkdirs()) { "Failed to create parent directory." }
                                    }
                                    outFile.outputStream().buffered(32_768).use { out ->
                                        while (true) {
                                            val n = tarIn.read(buf)
                                            if (n < 0) break
                                            if (n == 0) continue
                                            totalExtractedBytes += n
                                            check(totalExtractedBytes <= MAX_EXTRACTED_BYTES) {
                                                "Voice pack exceeds extracted size guard (${MAX_EXTRACTED_BYTES / (1024 * 1024)} MB)."
                                            }
                                            out.write(buf, 0, n)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            if (tmpDir.exists()) runCatching { tmpDir.deleteRecursively() }
            throw t
        }
    }

    private fun moveTempDirToTarget(tmpDir: File, targetDir: File, id: String) {
        val backupDir = if (targetDir.exists()) {
            File(targetDir.parentFile, "$id.old").also { old ->
                if (old.exists()) old.deleteRecursively()
                check(targetDir.renameTo(old)) { "Could not replace existing voice pack." }
            }
        } else {
            null
        }
        if (!tmpDir.renameTo(targetDir)) {
            backupDir?.renameTo(targetDir)
            error("Could not finalize voice pack $id.")
        }
        backupDir?.deleteRecursively()
    }

    internal fun importLocalVoice(context: Context, uri: Uri): VoicePackStatus {
        val hint = queryDisplayName(context, uri)
            ?: uri.lastPathSegment
            ?: "local-voice.zip"
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Could not open selected voice archive.")
        return stream.use { input ->
            importLocalVoiceStream(context, input, fileNameHint = hint, displayName = null)
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    }.getOrNull()

    internal fun importLocalVoiceStream(
        context: Context,
        stream: InputStream,
        fileNameHint: String,
        displayName: String? = null,
    ): VoicePackStatus {
        val root = packsRootDir(context)
        val buffered = BufferedInputStream(stream, 65_536)
        val format = detectArchiveFormat(fileNameHint, buffered)
        val tmpId = "import-${System.nanoTime()}"
        val tmpDir = File(root, "$tmpId.tmp")

        try {
            extractArchiveToDir(buffered, format, tmpDir)
            val detectedKind = detectPackKind(tmpDir, fileNameHint, displayName)
            val baseLabel = (displayName?.takeIf { it.isNotBlank() } ?: stripArchiveExtension(fileNameHint))
                .ifBlank { "Custom Voice" }
            val existingIds = allOfflineSpecs(context).map { it.id }.toSet()
            val packId = allocateLocalPackId(baseLabel, existingIds)
            val totalBytes = tmpDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            val sizeMb = ((totalBytes + (1024L * 1024L - 1L)) / (1024L * 1024L)).coerceAtLeast(1L)
            val spec = VoicePackSpec(
                id = packId,
                displayName = "$baseLabel (Local)",
                kind = detectedKind,
                language = "en",
                sizeLabel = "$sizeMb MB",
                url = "",
                defaultSpeakerId = 0,
                imported = true,
            )

            val targetDir = packDir(context, packId)
            moveTempDirToTarget(tmpDir, targetDir, packId)
            check(resolvePackArtifacts(targetDir, spec) != null) {
                "Imported voice pack validation failed."
            }

            synchronized(importMetaLock) {
                val updated = loadImportedSpecs(context).filterNot { it.id == spec.id } + spec
                saveImportedSpecs(context, updated)
            }
            selectPack(context, spec.id)

            return VoicePackStatus(
                id = spec.id,
                displayName = spec.displayName,
                kind = spec.kind,
                language = spec.language,
                sizeLabel = spec.sizeLabel,
                downloaded = true,
                active = true,
                imported = true,
            )
        } finally {
            if (tmpDir.exists()) runCatching { tmpDir.deleteRecursively() }
        }
    }

    private fun detectArchiveFormat(fileNameHint: String, buffered: BufferedInputStream): ArchiveFormat {
        val lower = fileNameHint.trim().lowercase(Locale.ROOT)
        if (lower.endsWith(".zip")) return ArchiveFormat.ZIP
        if (lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2")) return ArchiveFormat.TAR_BZ2
        if (lower.endsWith(".tar")) return ArchiveFormat.TAR

        buffered.mark(8)
        val magic = ByteArray(4)
        val read = buffered.read(magic)
        buffered.reset()
        return when {
            read >= 2 && magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte() -> ArchiveFormat.ZIP
            read >= 3 && magic[0] == 'B'.code.toByte() && magic[1] == 'Z'.code.toByte() && magic[2] == 'h'.code.toByte() -> ArchiveFormat.TAR_BZ2
            else -> ArchiveFormat.TAR
        }
    }

    private fun stripArchiveExtension(rawName: String): String {
        val fileName = rawName.substringAfterLast('/').substringAfterLast('\\').trim()
        val lower = fileName.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".tar.bz2") -> fileName.dropLast(8)
            lower.endsWith(".tbz2") -> fileName.dropLast(5)
            lower.endsWith(".tar") -> fileName.dropLast(4)
            lower.endsWith(".zip") -> fileName.dropLast(4)
            else -> fileName.substringBeforeLast('.', fileName)
        }.trim()
    }

    private fun allocateLocalPackId(rawLabel: String, existingIds: Set<String>): String {
        val cleaned = rawLabel.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9_-]+"), "-")
            .replace(Regex("-+"), "-")
            .trim('-', '_')
            .ifEmpty { "voice" }
        val maxBaseSlug = (40 - LOCAL_PACK_PREFIX.length).coerceAtLeast(8)
        val baseSlug = cleaned.take(maxBaseSlug).trimEnd('-', '_').ifEmpty { "voice" }
        val baseId = "$LOCAL_PACK_PREFIX$baseSlug"
        if (baseId !in existingIds) return baseId

        var suffix = 2
        while (true) {
            val tag = "-$suffix"
            val trimmedSlug = baseSlug.take((40 - LOCAL_PACK_PREFIX.length - tag.length).coerceAtLeast(4))
                .trimEnd('-', '_')
                .ifEmpty { "v" }
            val candidate = "$LOCAL_PACK_PREFIX$trimmedSlug$tag"
            if (candidate !in existingIds) return candidate
            suffix++
        }
    }

    private fun detectPackKind(tmpDir: File, fileNameHint: String, displayName: String?): PackKind {
        val probeSpec = { kind: PackKind ->
            VoicePackSpec(
                id = "probe",
                displayName = "probe",
                kind = kind,
                language = "en",
                sizeLabel = "",
                url = "",
            )
        }
        if (resolvePackArtifacts(tmpDir, probeSpec(PackKind.SUPERTONIC)) != null) {
            return PackKind.SUPERTONIC
        }
        if (resolvePackArtifacts(tmpDir, probeSpec(PackKind.KOKORO)) != null) {
            val allText = (listOf(fileNameHint, displayName.orEmpty()) +
                tmpDir.walkTopDown().map { it.name }).joinToString(" ")
            return if (allText.contains("kitten", ignoreCase = true)) {
                PackKind.KITTEN
            } else {
                PackKind.KOKORO
            }
        }
        if (resolvePackArtifacts(tmpDir, probeSpec(PackKind.PIPER_VITS)) != null) {
            return PackKind.PIPER_VITS
        }
        throw IllegalStateException(
            "Voice archive must contain valid Supertonic, KittenTTS, Kokoro, or Piper model files."
        )
    }

    internal fun resolvePackArtifacts(packRoot: File, spec: VoicePackSpec): PackArtifacts? {
        if (!packRoot.isDirectory) return null
        val allFiles = packRoot.walkTopDown().toList()

        if (spec.kind == PackKind.SUPERTONIC) {
            val onnxFiles = allFiles.filter {
                it.isFile &&
                    it.name.endsWith(".onnx", ignoreCase = true) &&
                    !it.name.contains(".tmp", ignoreCase = true)
            }
            fun pickOnnx(exact: String, keyword: String): File? =
                onnxFiles.firstOrNull { it.name.equals(exact, ignoreCase = true) }
                    ?: onnxFiles.firstOrNull { it.name.contains(keyword, ignoreCase = true) }

            val durationPredictor = pickOnnx("duration_predictor.int8.onnx", "duration_predictor") ?: return null
            val textEncoder = pickOnnx("text_encoder.int8.onnx", "text_encoder") ?: return null
            val vectorEstimator = pickOnnx("vector_estimator.int8.onnx", "vector_estimator") ?: return null
            val vocoder = pickOnnx("vocoder.int8.onnx", "vocoder") ?: return null
            val ttsJson = allFiles.firstOrNull { it.isFile && it.name.equals("tts.json", ignoreCase = true) } ?: return null
            val unicodeIndexer = allFiles.firstOrNull { it.isFile && it.name.equals("unicode_indexer.bin", ignoreCase = true) } ?: return null
            val voiceStyle = allFiles.firstOrNull { it.isFile && it.name.equals("voice.bin", ignoreCase = true) } ?: return null

            return PackArtifacts(
                durationPredictorFile = durationPredictor,
                textEncoderFile = textEncoder,
                vectorEstimatorFile = vectorEstimator,
                vocoderFile = vocoder,
                ttsJsonFile = ttsJson,
                unicodeIndexerFile = unicodeIndexer,
                voiceStyleFile = voiceStyle,
            )
        }

        val modelFile = allFiles
            .filter { file ->
                file.isFile &&
                    file.name.endsWith(".onnx", ignoreCase = true) &&
                    !file.name.contains(".tmp", ignoreCase = true) &&
                    !file.name.equals("silero_vad.onnx", ignoreCase = true)
            }
            .maxByOrNull { file ->
                when {
                    file.name.equals("model.int8.onnx", ignoreCase = true) -> Long.MAX_VALUE
                    file.name.contains(spec.id.removePrefix("vits-piper-"), ignoreCase = true) -> Long.MAX_VALUE - 1L
                    else -> file.length()
                }
            } ?: return null

        val tokensFile = allFiles.firstOrNull { it.isFile && it.name.equals("tokens.txt", ignoreCase = true) }
            ?: return null
        val espeakDataDir = allFiles.firstOrNull { it.isDirectory && it.name.equals("espeak-ng-data", ignoreCase = true) }
        val voicesFile = allFiles.firstOrNull { it.isFile && it.name.equals("voices.bin", ignoreCase = true) }
        if ((spec.kind == PackKind.KOKORO || spec.kind == PackKind.KITTEN) && voicesFile == null) {
            return null
        }

        return PackArtifacts(
            modelFile = modelFile,
            tokensFile = tokensFile,
            espeakDataDir = espeakDataDir,
            voicesFile = voicesFile,
        )
    }

    suspend fun removePack(context: Context, packId: String) {
        withContext(Dispatchers.IO) {
            if (activeDownloadPackId == packId) {
                cancelDownload()
            }
            stopPlayback()
            ttsLock.withLock {
                if (cachedPackId == packId) {
                    runCatching { cachedTts?.release() }
                    cachedTts = null
                    cachedPackId = null
                    cachedThreads = 0
                }
            }
            val dir = packDir(context, packId)
            if (dir.exists()) runCatching { dir.deleteRecursively() }
            if (packId.startsWith(LOCAL_PACK_PREFIX)) {
                synchronized(importMetaLock) {
                    val remaining = loadImportedSpecs(context).filterNot { it.id == packId }
                    saveImportedSpecs(context, remaining)
                }
            }
            if (selectedPackId(context) == packId) {
                IslandAppearance.prefs(context).edit().putString(PREF_SELECTED_TTS_PACK, MODE_AUTO).apply()
            }
        }
    }

    fun releaseCachedTts() {
        stopPlayback()
        val prev = cachedTts
        cachedTts = null
        cachedPackId = null
        cachedThreads = 0
        if (prev != null) runCatching { prev.release() }
    }

    internal fun normalizeForPack(text: String, kind: PackKind): String = when (kind) {
        PackKind.PIPER_VITS -> HinglishTtsNormalizer.prepareForHindiVoice(text)
        PackKind.KOKORO, PackKind.KITTEN, PackKind.SUPERTONIC -> HinglishTtsNormalizer.sanitizeForSpeech(text)
    }

    internal fun resolveRoute(context: Context, text: String): ResolvedTtsRoute? {
        if (text.isBlank()) return null
        val selected = selectedPackId(context)
        if (selected == MODE_SYSTEM || selected == MODE_EDGE_NEURAL || selected == MODE_CUSTOM_API) {
            return null
        }
        if (HinglishTtsNormalizer.hasDevanagari(text)) return null

        if (selected != MODE_AUTO) {
            val spec = specFor(context, selected) ?: return null
            val artifacts = resolvePackArtifacts(packDir(context, spec.id), spec) ?: return null
            val normalized = normalizeForPack(text, spec.kind)
            if (normalized.isBlank()) return null
            return ResolvedTtsRoute(spec, artifacts, normalized)
        }

        for (spec in allOfflineSpecs(context)) {
            val artifacts = resolvePackArtifacts(packDir(context, spec.id), spec)
            if (artifacts != null) {
                val normalized = normalizeForPack(text, spec.kind)
                if (normalized.isNotBlank()) return ResolvedTtsRoute(spec, artifacts, normalized)
            }
        }

        return null
    }

    internal fun effectiveTtsThreads(llmLikelyConcurrent: Boolean, cores: Int): Int {
        val safeCores = cores.coerceAtLeast(1)
        return if (llmLikelyConcurrent) {
            minOf(2, maxOf(1, safeCores / 2))
        } else {
            safeCores.coerceIn(2, 4)
        }
    }

    internal fun buildOfflineTtsConfig(
        spec: VoicePackSpec,
        artifacts: PackArtifacts,
        numThreads: Int = effectiveTtsThreads(false, Runtime.getRuntime().availableProcessors()),
    ): OfflineTtsConfig {
        val threads = numThreads.coerceIn(1, 4)
        val modelCfg = when (spec.kind) {
            PackKind.PIPER_VITS -> OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = requireNotNull(artifacts.modelFile).absolutePath,
                    tokens = requireNotNull(artifacts.tokensFile).absolutePath,
                    dataDir = artifacts.espeakDataDir?.absolutePath.orEmpty(),
                    lengthScale = 1.0f,
                ),
                numThreads = threads,
                debug = false,
                provider = "cpu",
            )
            PackKind.KOKORO -> OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = requireNotNull(artifacts.modelFile).absolutePath,
                    voices = requireNotNull(artifacts.voicesFile).absolutePath,
                    tokens = requireNotNull(artifacts.tokensFile).absolutePath,
                    dataDir = artifacts.espeakDataDir?.absolutePath.orEmpty(),
                    lang = "en",
                    lengthScale = 1.0f,
                ),
                numThreads = threads,
                debug = false,
                provider = "cpu",
            )
            PackKind.KITTEN -> OfflineTtsModelConfig(
                kitten = OfflineTtsKittenModelConfig(
                    model = requireNotNull(artifacts.modelFile).absolutePath,
                    voices = requireNotNull(artifacts.voicesFile).absolutePath,
                    tokens = requireNotNull(artifacts.tokensFile).absolutePath,
                    dataDir = artifacts.espeakDataDir?.absolutePath.orEmpty(),
                    lengthScale = 1.0f,
                ),
                numThreads = threads,
                debug = false,
                provider = "cpu",
            )
            PackKind.SUPERTONIC -> OfflineTtsModelConfig(
                supertonic = OfflineTtsSupertonicModelConfig(
                    durationPredictor = requireNotNull(artifacts.durationPredictorFile).absolutePath,
                    textEncoder = requireNotNull(artifacts.textEncoderFile).absolutePath,
                    vectorEstimator = requireNotNull(artifacts.vectorEstimatorFile).absolutePath,
                    vocoder = requireNotNull(artifacts.vocoderFile).absolutePath,
                    ttsJson = requireNotNull(artifacts.ttsJsonFile).absolutePath,
                    unicodeIndexer = requireNotNull(artifacts.unicodeIndexerFile).absolutePath,
                    voiceStyle = requireNotNull(artifacts.voiceStyleFile).absolutePath,
                ),
                numThreads = threads,
                debug = false,
                provider = "cpu",
            )
        }
        return OfflineTtsConfig(model = modelCfg)
    }

    private suspend fun getOrCreateTts(
        context: Context,
        spec: VoicePackSpec,
        artifacts: PackArtifacts,
    ): OfflineTts? = ttsLock.withLock {
        val threads = effectiveTtsThreads(
            llmLikelyConcurrent = LocalLlmEngine.isEnabled(context),
            cores = Runtime.getRuntime().availableProcessors(),
        )
        if (cachedPackId == spec.id && cachedThreads == threads && cachedTts != null) {
            return@withLock cachedTts
        }
        cachedTts?.let { prev -> runCatching { prev.release() } }
        cachedTts = null
        cachedPackId = null
        cachedThreads = 0
        return@withLock try {
            val cfg = buildOfflineTtsConfig(spec, artifacts, numThreads = threads)
            OfflineTts(null, cfg).also {
                cachedTts = it
                cachedPackId = spec.id
                cachedThreads = threads
            }
        } catch (_: Throwable) {
            null
        }
    }

    internal fun floatPcmTo16BitPcm(samples: FloatArray): ByteArray {
        val bytes = ByteArray(samples.size * 2)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in samples) {
            val clamped = sample.coerceIn(-1.0f, 1.0f)
            val s = (clamped * 32767.0f).toInt().coerceIn(-32768, 32767).toShort()
            buf.putShort(s)
        }
        return bytes
    }

    private fun computeRmsLevel(samples: FloatArray, offset: Int, count: Int): Float {
        if (count <= 0) return 0f
        var sum = 0.0
        val end = minOf(samples.size, offset + count)
        for (i in offset until end) {
            val v = samples[i].toDouble()
            sum += v * v
        }
        val rms = kotlin.math.sqrt(sum / (end - offset).coerceAtLeast(1))
        return (rms * 3.4).toFloat().coerceIn(0.08f, 1.0f)
    }

    fun isNeuralPlaying(): Boolean = synchronized(playbackLock) {
        activeAudioSink?.isPlaying() == true
    }

    fun stopNeuralPlayback() {
        stopPlayback()
    }

    fun stopPlayback() {
        playbackToken.incrementAndGet()
        runCatching { activePlaybackAbort?.invoke() }
        val sink = synchronized(playbackLock) { activeAudioSink }
        if (sink != null) {
            runCatching { sink.interruptAndStop() }
        }
    }

    /**
     * Preloads the selected neural TTS engine into memory in the background so the
     * first spoken turn replies without cold ONNX load lag.
     */
    suspend fun warmUpIfInstalled(context: Context): Boolean = withContext(Dispatchers.IO) {
        val route = resolveRoute(context, "Ready.") ?: return@withContext false
        getOrCreateTts(context, route.spec, route.artifacts) != null
    }

    internal fun splitFastTtsChunks(rawText: String, kind: PackKind): List<String> {
        val capped = rawText.take(1400).trim()
        if (capped.isEmpty()) return emptyList()
        val initialChunks = HinglishTtsNormalizer.splitSpeechChunks(capped, maxChars = 64)
        if (initialChunks.size <= 1) {
            return initialChunks.mapNotNull { normalizeForPack(it, kind).takeIf { s -> s.isNotBlank() } }
        }
        val firstChunk = initialChunks.first()
        val remainder = initialChunks.drop(1).joinToString(" ")
        val tailChunks = HinglishTtsNormalizer.splitSpeechChunks(remainder, maxChars = 135)
        return (listOf(firstChunk) + tailChunks)
            .mapNotNull { normalizeForPack(it, kind).takeIf { s -> s.isNotBlank() } }
    }

    private sealed class PcmFrame {
        data class Audio(val samples: FloatArray, val clauseIndex: Int = -1) : PcmFrame()
        data class Pause(val durationMs: Int) : PcmFrame()
    }

    private fun createSharedAudioSink(sampleRate: Int, myToken: Long): AudioSink? {
        val testFactory = audioSinkFactoryForTests
        if (testFactory != null) {
            val testSink = testFactory(sampleRate, myToken) ?: return null
            synchronized(playbackLock) {
                if (playbackToken.get() != myToken) {
                    runCatching { testSink.release() }
                    return null
                }
                activeAudioSink = testSink
            }
            return testSink
        }
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(sampleRate / 4 * 2)
        val ringBufferBytes = maxOf(minBuf * 6, sampleRate * 3 * 2)

        val created = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(ringBufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        val sink = object : AudioSink {
            override fun writeBlocking(pcm: ByteArray, offset: Int, size: Int): Int =
                created.write(pcm, offset, size, AudioTrack.WRITE_BLOCKING)

            override fun playbackHeadFrames(fallback: Long): Long =
                runCatching { created.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(fallback)

            override fun interruptAndStop() {
                runCatching { created.pause() }
                runCatching { created.flush() }
                runCatching { created.stop() }
            }

            override fun release() {
                runCatching { created.stop() }
                runCatching { created.release() }
            }

            override fun isPlaying(): Boolean =
                runCatching { created.playState == AudioTrack.PLAYSTATE_PLAYING }.getOrDefault(false)
        }

        synchronized(playbackLock) {
            if (playbackToken.get() != myToken) {
                runCatching { created.release() }
                return null
            }
            activeAudioSink = sink
        }
        created.play()
        return sink
    }

    private suspend fun drainAndWritePcmFrames(
        sink: AudioSink,
        sampleRate: Int,
        frameChannel: Channel<PcmFrame>,
        synthActive: AtomicBoolean,
        myToken: Long,
        onFirstAudio: (() -> Unit)?,
        onAudioLevel: ((Float) -> Unit)?,
        onClauseStarted: ((Int) -> Unit)? = null,
        onProgress: (firstFired: Boolean, framesWritten: Long) -> Unit,
    ) {
        val prevPriority = Process.getThreadPriority(Process.myTid())
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        var firstAudioFired = false
        var totalFramesWritten = 0L
        var lastNotifiedClause = -1
        try {
            for (item in frameChannel) {
                currentCoroutineContext().ensureActive()
                if (playbackToken.get() != myToken) break
                when (item) {
                    is PcmFrame.Audio -> {
                        val samples = item.samples
                        if (samples.isEmpty()) continue
                        if (!firstAudioFired) {
                            firstAudioFired = true
                            onFirstAudio?.invoke()
                        }
                        if (item.clauseIndex >= 0 && item.clauseIndex > lastNotifiedClause) {
                            lastNotifiedClause = item.clauseIndex
                            onClauseStarted?.invoke(item.clauseIndex)
                        }
                        val pcm = floatPcmTo16BitPcm(samples)
                        val sliceSamples = (sampleRate / 25).coerceAtLeast(512)
                        var sampleOffset = 0
                        while (sampleOffset < samples.size) {
                            currentCoroutineContext().ensureActive()
                            if (playbackToken.get() != myToken) return
                            val count = minOf(sliceSamples, samples.size - sampleOffset)
                            onAudioLevel?.invoke(computeRmsLevel(samples, sampleOffset, count))
                            val written = sink.writeBlocking(pcm, sampleOffset * 2, count * 2)
                            if (written < 0 || playbackToken.get() != myToken) return
                            totalFramesWritten += written / 2L
                            sampleOffset += count
                        }
                    }
                    is PcmFrame.Pause -> {
                        if (!firstAudioFired || item.durationMs <= 0) continue
                        val pauseSamples = ((sampleRate * item.durationMs) / 1000).coerceAtLeast(0)
                        if (pauseSamples > 0) {
                            onAudioLevel?.invoke(0.05f)
                            val silence = ByteArray(pauseSamples * 2)
                            val written = sink.writeBlocking(silence, 0, silence.size)
                            if (written > 0) totalFramesWritten += written / 2L
                        }
                    }
                }
            }
        } finally {
            synthActive.set(false)
            frameChannel.cancel()
            runCatching { Process.setThreadPriority(prevPriority) }
            onProgress(firstAudioFired, totalFramesWritten)
        }
    }

    private suspend fun drainAudioTrackTail(sink: AudioSink, sampleRate: Int, totalFramesWritten: Long, myToken: Long) {
        if (totalFramesWritten <= 0L) return
        val maxDrainMs = (((totalFramesWritten * 1000L) / sampleRate) + 400L).coerceIn(180L, 4_000L)
        val deadline = System.currentTimeMillis() + maxDrainMs
        while (playbackToken.get() == myToken && System.currentTimeMillis() < deadline) {
            val head = sink.playbackHeadFrames(totalFramesWritten)
            if (head >= totalFramesWritten) break
            delay(20L)
        }
    }

    private fun releaseSinkCleanly(sink: AudioSink?, completedNormally: Boolean, myToken: Long) {
        sink?.let { s ->
            synchronized(playbackLock) {
                if (activeAudioSink === s) activeAudioSink = null
            }
            if (!completedNormally || playbackToken.get() != myToken) {
                s.interruptAndStop()
            }
            s.release()
        }
    }

    private fun generateClauseWithTts(
        tts: OfflineTts,
        spec: VoicePackSpec,
        clause: String,
        effectiveSpeed: Float,
        onSlice: (FloatArray) -> Int,
    ) = if (spec.kind == PackKind.SUPERTONIC) {
        val genCfg = GenerationConfig(
            silenceScale = 0.2f,
            speed = effectiveSpeed,
            sid = spec.defaultSpeakerId,
            numSteps = 5,
            extra = mapOf("lang" to "en"),
        )
        tts.generateWithConfigAndCallback(clause, genCfg, onSlice)
    } else {
        tts.generateWithCallback(clause, spec.defaultSpeakerId, effectiveSpeed, onSlice)
    }

    private suspend fun synthesizeAndStreamClauses(
        tts: OfflineTts,
        spec: VoicePackSpec,
        effectiveSpeed: Float,
        myToken: Long,
        onFirstAudio: (() -> Unit)?,
        onAudioLevel: ((Float) -> Unit)?,
        onClauseStarted: ((Int) -> Unit)? = null,
        clauses: Flow<StreamClause>,
    ): Boolean = withContext(Dispatchers.IO) {
        var sink: AudioSink? = null
        var firstAudioFired = false
        var completedNormally = false
        var totalFramesWritten = 0L
        val sampleRate = runCatching { tts.sampleRate() }.getOrDefault(24_000).coerceIn(8_000, 48_000)

        try {
            val created = createSharedAudioSink(sampleRate, myToken) ?: return@withContext false
            sink = created

            val frameChannel = Channel<PcmFrame>(capacity = 64)
            val clauseChannel = Channel<Pair<Int, StreamClause>>(capacity = 16)
            val synthActive = AtomicBoolean(true)
            val abortHook = {
                synthActive.set(false)
                frameChannel.cancel()
                clauseChannel.cancel()
                Unit
            }
            activePlaybackAbort = abortHook

            try {
                coroutineScope {
                    val producerJob = launch(Dispatchers.IO) {
                        try {
                            var index = 0
                            clauses.collect { rawClause ->
                                ensureActive()
                                if (playbackToken.get() != myToken || !synthActive.get()) return@collect
                                val clean = normalizeForPack(rawClause.text, spec.kind)
                                if (clean.isNotBlank() && !HinglishTtsNormalizer.hasDevanagari(rawClause.text)) {
                                    clauseChannel.send(index to StreamClause(clean, rawClause.pauseAfterMs))
                                    index++
                                }
                            }
                        } finally {
                            clauseChannel.close()
                        }
                    }

                    val playerJob = launch(Dispatchers.IO) {
                        drainAndWritePcmFrames(
                            sink = created,
                            sampleRate = sampleRate,
                            frameChannel = frameChannel,
                            synthActive = synthActive,
                            myToken = myToken,
                            onFirstAudio = onFirstAudio,
                            onAudioLevel = onAudioLevel,
                            onClauseStarted = onClauseStarted,
                        ) { fired, frames ->
                            firstAudioFired = fired
                            totalFramesWritten = frames
                        }
                    }

                    try {
                        for ((firstIdx, firstItem) in clauseChannel) {
                            ensureActive()
                            if (playbackToken.get() != myToken || !synthActive.get()) break

                            val mergedText = StringBuilder(firstItem.text)
                            var mergedPauseMs = firstItem.pauseAfterMs
                            var lastClauseIdx = firstIdx

                            // Coalesce any immediately buffered clauses up to 180 chars, preserving the last item's pause.
                            while (mergedText.length < 180) {
                                val nextPair = clauseChannel.tryReceive().getOrNull() ?: break
                                val candidate = nextPair.second.text
                                if (mergedText.length + 1 + candidate.length > 180) {
                                    val textToSpeak = mergedText.toString()
                                    val pauseToEmit = mergedPauseMs
                                    val idxForBatch = lastClauseIdx
                                    synthesizeSingleClause(
                                        tts = tts,
                                        spec = spec,
                                        clause = textToSpeak,
                                        clauseIdx = idxForBatch,
                                        pauseAfterMs = pauseToEmit,
                                        effectiveSpeed = effectiveSpeed,
                                        myToken = myToken,
                                        synthActive = synthActive,
                                        frameChannel = frameChannel,
                                    )
                                    mergedText.setLength(0)
                                    mergedText.append(candidate)
                                    mergedPauseMs = nextPair.second.pauseAfterMs
                                    lastClauseIdx = nextPair.first
                                } else {
                                    mergedText.append(' ').append(candidate)
                                    mergedPauseMs = nextPair.second.pauseAfterMs
                                    lastClauseIdx = nextPair.first
                                }
                            }

                            if (mergedText.isNotEmpty() && playbackToken.get() == myToken && synthActive.get()) {
                                synthesizeSingleClause(
                                    tts = tts,
                                    spec = spec,
                                    clause = mergedText.toString(),
                                    clauseIdx = lastClauseIdx,
                                    pauseAfterMs = mergedPauseMs,
                                    effectiveSpeed = effectiveSpeed,
                                    myToken = myToken,
                                    synthActive = synthActive,
                                    frameChannel = frameChannel,
                                )
                            }
                        }
                    } finally {
                        producerJob.cancel()
                        clauseChannel.cancel()
                        frameChannel.close()
                    }

                    playerJob.join()
                }
            } finally {
                if (activePlaybackAbort === abortHook) activePlaybackAbort = null
            }

            completedNormally = playbackToken.get() == myToken && firstAudioFired
            if (completedNormally) {
                drainAudioTrackTail(created, sampleRate, totalFramesWritten, myToken)
            }
            firstAudioFired
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            false
        } catch (_: Throwable) {
            false
        } finally {
            onAudioLevel?.invoke(0f)
            releaseSinkCleanly(sink, completedNormally, myToken)
        }
    }

    private suspend fun synthesizeSingleClause(
        tts: OfflineTts,
        spec: VoicePackSpec,
        clause: String,
        clauseIdx: Int,
        pauseAfterMs: Long,
        effectiveSpeed: Float,
        myToken: Long,
        synthActive: AtomicBoolean,
        frameChannel: Channel<PcmFrame>,
    ) {
        var streamedAny = false
        val generated = generateClauseWithTts(tts, spec, clause, effectiveSpeed) { slice ->
            if (playbackToken.get() != myToken || !synthActive.get()) {
                0
            } else {
                if (slice.isNotEmpty()) {
                    streamedAny = true
                    val copy = slice.copyOf()
                    if (frameChannel.trySend(PcmFrame.Audio(copy, clauseIdx)).isFailure) {
                        if (playbackToken.get() != myToken || !synthActive.get()) {
                            return@generateClauseWithTts 0
                        }
                        val sent = runCatching {
                            runBlocking { frameChannel.send(PcmFrame.Audio(copy, clauseIdx)) }
                        }.isSuccess
                        if (!sent || playbackToken.get() != myToken || !synthActive.get()) {
                            return@generateClauseWithTts 0
                        }
                    }
                }
                if (playbackToken.get() != myToken || !synthActive.get()) 0 else 1
            }
        }
        if (!streamedAny && generated.samples.isNotEmpty() && playbackToken.get() == myToken && synthActive.get()) {
            frameChannel.send(PcmFrame.Audio(generated.samples, clauseIdx))
        }
        if (pauseAfterMs > 0L && playbackToken.get() == myToken && synthActive.get()) {
            frameChannel.send(PcmFrame.Pause(pauseAfterMs.toInt()))
        }
    }

    private suspend fun fetchAndDecodeRemoteClause(
        context: Context,
        isEdge: Boolean,
        text: String,
        speed: Float,
        myToken: Long,
    ): DecodedPcm {
        val isCancelled = { playbackToken.get() != myToken }
        return if (isEdge) {
            val voice = EdgeTtsClient.selectedEdgeVoice(context)
            val mp3 = EdgeTtsClient.synthesizeMp3(text, voice, speed)
            RemoteAudioDecoder.decodeToMonoPcm(mp3, "mp3", isCancelled)
        } else {
            val (audioBytes, fmt) = CustomTtsClient.synthesizeAudio(context, text, speed)
            RemoteAudioDecoder.decodeToMonoPcm(audioBytes, fmt, isCancelled)
        }
    }

    private fun resampleLinear(samples: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (fromRate == toRate || samples.isEmpty()) return samples
        val ratio = fromRate.toDouble() / toRate.toDouble()
        val outLen = ((samples.size / ratio).toInt()).coerceAtLeast(1)
        return FloatArray(outLen) { i ->
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, samples.lastIndex)
            val idx1 = (idx0 + 1).coerceAtMost(samples.lastIndex)
            val frac = (srcPos - idx0).toFloat()
            samples[idx0] * (1f - frac) + samples[idx1] * frac
        }
    }

    private suspend fun speakRemoteClauses(
        context: Context,
        isEdge: Boolean,
        speed: Float,
        strictDiagnostic: Boolean,
        onFirstAudio: (() -> Unit)?,
        onAudioLevel: ((Float) -> Unit)?,
        onClauseStarted: ((Int) -> Unit)?,
        clauses: Flow<StreamClause>,
    ): Boolean = withContext(Dispatchers.IO) {
        val myToken = playbackToken.incrementAndGet()
        val effectiveSpeed = speed.coerceIn(0.75f, 1.50f)
        var sink: AudioSink? = null
        var firstAudioFired = false
        var completedNormally = false
        var totalFramesWritten = 0L
        var trackSampleRate = 24_000

        try {
            data class PrefetchedClause(
                val clauseIndex: Int,
                val pauseAfterMs: Long,
                val decoded: Deferred<DecodedPcm>,
            )

            val prefetchChannel = Channel<PrefetchedClause>(capacity = 2)
            val frameChannel = Channel<PcmFrame>(capacity = 64)
            val synthActive = AtomicBoolean(true)
            val firstTrackReady = CompletableDeferred<AudioSink?>()
            val remoteScopeJob = Job(currentCoroutineContext()[Job])
            val abortHook = {
                synthActive.set(false)
                frameChannel.cancel()
                prefetchChannel.cancel()
                firstTrackReady.complete(null)
                remoteScopeJob.cancel()
                Unit
            }
            activePlaybackAbort = abortHook

            try {
                withContext(remoteScopeJob) {
                    coroutineScope {
                        val producerJob = launch(Dispatchers.IO) {
                            val clauseChannel = Channel<Pair<Int, StreamClause>>(capacity = 16)
                            val collectorJob = launch {
                                try {
                                    var idx = 0
                                    clauses.collect { raw ->
                                        ensureActive()
                                        if (playbackToken.get() != myToken || !synthActive.get()) return@collect
                                        val clean = HinglishTtsNormalizer.sanitizeForSpeech(raw.text)
                                        if (clean.isNotBlank()) {
                                            clauseChannel.send(idx to StreamClause(clean, raw.pauseAfterMs))
                                            idx++
                                        }
                                    }
                                } finally {
                                    clauseChannel.close()
                                }
                            }

                            try {
                                for ((firstIdx, firstItem) in clauseChannel) {
                                    ensureActive()
                                    if (playbackToken.get() != myToken || !synthActive.get()) break
                                    val merged = StringBuilder(firstItem.text)
                                    var pauseMs = firstItem.pauseAfterMs
                                    var lastIdx = firstIdx
                                    while (merged.length < 320) {
                                        val next = clauseChannel.tryReceive().getOrNull() ?: break
                                        if (merged.length + 1 + next.second.text.length > 320) {
                                            val textToSend = merged.toString()
                                            val deferred = async(start = CoroutineStart.DEFAULT) {
                                                fetchAndDecodeRemoteClause(context, isEdge, textToSend, effectiveSpeed, myToken)
                                            }
                                            prefetchChannel.send(PrefetchedClause(lastIdx, pauseMs, deferred))
                                            merged.setLength(0)
                                            merged.append(next.second.text)
                                            pauseMs = next.second.pauseAfterMs
                                            lastIdx = next.first
                                        } else {
                                            merged.append(' ').append(next.second.text)
                                            pauseMs = next.second.pauseAfterMs
                                            lastIdx = next.first
                                        }
                                    }
                                    if (merged.isNotEmpty() && playbackToken.get() == myToken && synthActive.get()) {
                                        val textToSend = merged.toString()
                                        val deferred = async(start = CoroutineStart.DEFAULT) {
                                            fetchAndDecodeRemoteClause(context, isEdge, textToSend, effectiveSpeed, myToken)
                                        }
                                        prefetchChannel.send(PrefetchedClause(lastIdx, pauseMs, deferred))
                                    }
                                }
                            } finally {
                                collectorJob.cancel()
                                clauseChannel.cancel()
                                prefetchChannel.close()
                            }
                        }

                        val decoderJob = launch(Dispatchers.IO) {
                            try {
                                for (item in prefetchChannel) {
                                    ensureActive()
                                    if (playbackToken.get() != myToken || !synthActive.get()) break
                                    val pcm = item.decoded.await()
                                    if (pcm.samples.isEmpty()) continue
                                    if (!firstTrackReady.isCompleted) {
                                        trackSampleRate = pcm.sampleRate.coerceIn(8_000, 48_000)
                                        val created = createSharedAudioSink(trackSampleRate, myToken)
                                        sink = created
                                        firstTrackReady.complete(created)
                                        if (created == null) break
                                    }
                                    val aligned = resampleLinear(pcm.samples, pcm.sampleRate, trackSampleRate)
                                    frameChannel.send(PcmFrame.Audio(aligned, item.clauseIndex))
                                    if (item.pauseAfterMs > 0L) {
                                        frameChannel.send(PcmFrame.Pause(item.pauseAfterMs.toInt()))
                                    }
                                }
                            } finally {
                                if (!firstTrackReady.isCompleted) firstTrackReady.complete(null)
                                if (playbackToken.get() != myToken || !synthActive.get()) {
                                    prefetchChannel.cancel()
                                }
                                frameChannel.close()
                            }
                        }

                        val createdSink = firstTrackReady.await()
                        try {
                            if (createdSink != null) {
                                drainAndWritePcmFrames(
                                    sink = createdSink,
                                    sampleRate = trackSampleRate,
                                    frameChannel = frameChannel,
                                    synthActive = synthActive,
                                    myToken = myToken,
                                    onFirstAudio = onFirstAudio,
                                    onAudioLevel = onAudioLevel,
                                    onClauseStarted = onClauseStarted,
                                ) { fired, frames ->
                                    firstAudioFired = fired
                                    totalFramesWritten = frames
                                }
                            }
                        } finally {
                            if (createdSink == null || playbackToken.get() != myToken || !synthActive.get()) {
                                frameChannel.cancel()
                                prefetchChannel.cancel()
                                decoderJob.cancel()
                                producerJob.cancel()
                            }
                        }
                        decoderJob.join()
                        producerJob.join()
                    }
                }
            } finally {
                if (activePlaybackAbort === abortHook) activePlaybackAbort = null
                remoteScopeJob.cancel()
            }

            completedNormally = playbackToken.get() == myToken && firstAudioFired
            val activeSink = sink
            if (completedNormally && activeSink != null) {
                drainAudioTrackTail(activeSink, trackSampleRate, totalFramesWritten, myToken)
            }
            firstAudioFired
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            false
        } catch (t: Throwable) {
            if (strictDiagnostic) throw t
            false
        } finally {
            onAudioLevel?.invoke(0f)
            releaseSinkCleanly(sink, completedNormally, myToken)
        }
    }

    suspend fun speakNeural(
        context: Context,
        text: String,
        speed: Float = IslandAppearance.prefs(context).getFloat(IslandSpeech.SPEED_KEY, 1.06f).coerceIn(0.80f, 1.45f),
        onFirstAudio: (() -> Unit)? = null,
        onAudioLevel: ((Float) -> Unit)? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        if (text.isBlank()) return@withContext false
        val selected = selectedPackId(context)
        if (selected == MODE_EDGE_NEURAL || selected == MODE_CUSTOM_API) {
            val isEdge = selected == MODE_EDGE_NEURAL
            val remoteChunks = HinglishTtsNormalizer.splitSpeechChunks(text.take(2400), maxChars = 1200)
                .ifEmpty { listOf(HinglishTtsNormalizer.sanitizeForSpeech(text)) }
                .filter { it.isNotBlank() }
            if (remoteChunks.isEmpty()) return@withContext false
            val flow = kotlinx.coroutines.flow.flow {
                for (chunk in remoteChunks) {
                    emit(StreamClause(chunk, 55L))
                }
            }
            return@withContext speakRemoteClauses(
                context = context,
                isEdge = isEdge,
                speed = speed,
                strictDiagnostic = false,
                onFirstAudio = onFirstAudio,
                onAudioLevel = onAudioLevel,
                onClauseStarted = null,
                clauses = flow,
            )
        }

        val route = resolveRoute(context, text) ?: return@withContext false
        val chunks = splitFastTtsChunks(text, route.spec.kind).ifEmpty { listOf(route.normalizedText) }
        val tts = getOrCreateTts(context, route.spec, route.artifacts) ?: return@withContext false
        val myToken = playbackToken.incrementAndGet()
        val effectiveSpeed = speed.coerceIn(0.75f, 1.50f)

        val flow = kotlinx.coroutines.flow.flow {
            for ((idx, chunk) in chunks.withIndex()) {
                val pause = if (idx < chunks.lastIndex) 55L else 0L
                emit(StreamClause(chunk, pause))
            }
        }
        synthesizeAndStreamClauses(
            tts = tts,
            spec = route.spec,
            effectiveSpeed = effectiveSpeed,
            myToken = myToken,
            onFirstAudio = onFirstAudio,
            onAudioLevel = onAudioLevel,
            clauses = flow,
        )
    }

    /**
     * Streams a multi-clause reply flow continuously over one shared AudioTrack, routing to
     * Edge Neural, Custom TTS API, or downloaded/imported offline sherpa-onnx packs.
     */
    suspend fun speakNeuralStream(
        context: Context,
        clauses: Flow<String>,
        speed: Float = IslandAppearance.prefs(context).getFloat(IslandSpeech.SPEED_KEY, 1.06f).coerceIn(0.80f, 1.45f),
        onFirstAudio: (() -> Unit)? = null,
        onAudioLevel: ((Float) -> Unit)? = null,
    ): Boolean = speakNeuralClauseStream(
        context = context,
        clauses = clauses.map { StreamClause(it, 55L) },
        speed = speed,
        onFirstAudio = onFirstAudio,
        onAudioLevel = onAudioLevel,
    )

    suspend fun speakNeuralClauseStream(
        context: Context,
        clauses: Flow<StreamClause>,
        speed: Float = IslandAppearance.prefs(context).getFloat(IslandSpeech.SPEED_KEY, 1.06f).coerceIn(0.80f, 1.45f),
        onFirstAudio: (() -> Unit)? = null,
        onAudioLevel: ((Float) -> Unit)? = null,
        onClauseStarted: ((Int) -> Unit)? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val selected = selectedPackId(context)
        if (selected == MODE_SYSTEM) return@withContext false
        if (selected == MODE_EDGE_NEURAL || selected == MODE_CUSTOM_API) {
            return@withContext speakRemoteClauses(
                context = context,
                isEdge = selected == MODE_EDGE_NEURAL,
                speed = speed,
                strictDiagnostic = false,
                onFirstAudio = onFirstAudio,
                onAudioLevel = onAudioLevel,
                onClauseStarted = onClauseStarted,
                clauses = clauses,
            )
        }

        val allSpecs = allOfflineSpecs(context)
        val spec = if (selected != MODE_AUTO) {
            specFor(context, selected) ?: return@withContext false
        } else {
            allSpecs.firstOrNull { isPackDownloaded(context, it.id) } ?: return@withContext false
        }
        val artifacts = resolvePackArtifacts(packDir(context, spec.id), spec) ?: return@withContext false
        val tts = getOrCreateTts(context, spec, artifacts) ?: return@withContext false
        val myToken = playbackToken.incrementAndGet()
        val effectiveSpeed = speed.coerceIn(0.75f, 1.50f)

        synthesizeAndStreamClauses(
            tts = tts,
            spec = spec,
            effectiveSpeed = effectiveSpeed,
            myToken = myToken,
            onFirstAudio = onFirstAudio,
            onAudioLevel = onAudioLevel,
            onClauseStarted = onClauseStarted,
            clauses = clauses,
        )
    }

    /**
     * Strict diagnostic voice test used by Voice Studio "Test Voice": never hides HTTP 4xx/5xx,
     * DNS, or missing-artifact errors behind a silent fallback.
     */
    suspend fun testVoiceSource(
        context: Context,
        sourceId: String,
        sampleText: String = "Hi, Task AI voice is ready.",
    ): VoiceTestResult = withContext(Dispatchers.IO) {
        val target = sourceId.trim().ifEmpty { selectedPackId(context) }
        val speed = IslandAppearance.prefs(context)
            .getFloat(IslandSpeech.SPEED_KEY, 1.06f)
            .coerceIn(0.80f, 1.45f)

        when (target) {
            MODE_EDGE_NEURAL -> {
                try {
                    val flow = kotlinx.coroutines.flow.flow { emit(StreamClause(sampleText, 0L)) }
                    val ok = speakRemoteClauses(
                        context = context,
                        isEdge = true,
                        speed = speed,
                        strictDiagnostic = true,
                        onFirstAudio = null,
                        onAudioLevel = null,
                        onClauseStarted = null,
                        clauses = flow,
                    )
                    if (ok) {
                        VoiceTestResult(true, "Microsoft Edge Neural voice is working.")
                    } else {
                        VoiceTestResult(false, "Edge Neural TTS returned no playable audio.")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    VoiceTestResult(false, t.message ?: "Edge Neural TTS failed.")
                }
            }
            MODE_CUSTOM_API -> {
                try {
                    val cfg = CustomTtsClient.loadConfig(context)
                    CustomTtsClient.normalizeEndpointUrl(cfg.endpoint)
                    val flow = kotlinx.coroutines.flow.flow { emit(StreamClause(sampleText, 0L)) }
                    val ok = speakRemoteClauses(
                        context = context,
                        isEdge = false,
                        speed = speed,
                        strictDiagnostic = true,
                        onFirstAudio = null,
                        onAudioLevel = null,
                        onClauseStarted = null,
                        clauses = flow,
                    )
                    if (ok) {
                        VoiceTestResult(true, "Custom TTS API (${cfg.model}) is working.")
                    } else {
                        VoiceTestResult(false, "Custom TTS API returned no playable audio.")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    VoiceTestResult(false, t.message ?: "Custom TTS API failed.")
                }
            }
            MODE_SYSTEM -> VoiceTestResult(true, "Built-in System TTS selected.")
            else -> {
                val spec = if (target == MODE_AUTO) {
                    allOfflineSpecs(context).firstOrNull { isPackDownloaded(context, it.id) }
                } else {
                    specFor(context, target)
                }
                if (spec == null) {
                    return@withContext VoiceTestResult(false, "No offline neural voice pack is downloaded.")
                }
                val artifacts = resolvePackArtifacts(packDir(context, spec.id), spec)
                    ?: return@withContext VoiceTestResult(false, "${spec.displayName} is not downloaded.")
                val tts = getOrCreateTts(context, spec, artifacts)
                    ?: return@withContext VoiceTestResult(false, "Could not initialize ${spec.displayName} engine.")
                val myToken = playbackToken.incrementAndGet()
                val ok = synthesizeAndStreamClauses(
                    tts = tts,
                    spec = spec,
                    effectiveSpeed = speed,
                    myToken = myToken,
                    onFirstAudio = null,
                    onAudioLevel = null,
                    clauses = kotlinx.coroutines.flow.flow { emit(StreamClause(sampleText, 0L)) },
                )
                if (ok) {
                    VoiceTestResult(true, "${spec.displayName} is working.")
                } else {
                    VoiceTestResult(false, "${spec.displayName} playback failed.")
                }
            }
        }
    }
}
