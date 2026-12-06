package dev.taskai

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import dev.ffmpegkit.whisper.Whisper
import dev.ffmpegkit.whisper.WhisperConfig
import dev.ffmpegkit.whisper.WhisperModel
import java.io.File
import java.io.RandomAccessFile
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.resume
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object OfflineVoice {
    private const val SAMPLE_RATE = 16_000
    private const val MAX_SAMPLES = SAMPLE_RATE * 10
    private const val VAD_FRAME_SAMPLES = 512
    const val PREF_INSTANT_MIC = "hybrid_live_instant_mic"

    data class Model(
        val id: String,
        val sizeLabel: String,
        val sha1: String,
        val downloadUrl: String? = null,
        val useSha256: Boolean = false,
        val forceEnDecode: Boolean = false,
    ) {
        val englishOnly get() = ".en" in id || forceEnDecode
        val effectiveUrl get() = downloadUrl ?: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-$id.bin"
    }

    val models = listOf(
        Model(
            id = "hinglish-swift-q5_1",
            sizeLabel = "57 MiB · Hinglish Fast",
            sha1 = "30ba7b988bb0f7b3e3abc4b8aca1a5028cf56060d2142233d240c10f3d5b070a",
            downloadUrl = "https://huggingface.co/rohitag13/whisper-hindi2hinglish-swift-GGUF/resolve/main/ggml-hinglish-swift-q5_1.bin",
            useSha256 = true,
            forceEnDecode = true,
        ),
        Model("tiny", "75 MiB", "bd577a113a864445d4c299885e0cb97d4ba92b5f"),
        Model("tiny.en", "75 MiB", "c78c86eb1a8faa21b369bcd33207cc90d64ae9df"),
        Model("base", "142 MiB", "465707469ff3a37a2b9b8d8f89f2f99de7299dac"),
        Model("base.en", "142 MiB", "137c40403d78fd54d454da0f9bd998f78703390c"),
        Model("small", "466 MiB", "55356645c2b361a969dfd0ef2c5a50d530afd8d5"),
        Model("small.en", "466 MiB", "db8a495a91d927739e50b3fc1cc4c6b8f6c2d022"),
        Model("medium", "1.5 GiB", "fd9727b6e1217c2f614f9b698455c4ffd82463b4"),
        Model("medium.en", "1.5 GiB", "8c30f0e44ce9560643ebd10bbe50cd20eafd3723"),
        Model("large-v1", "2.9 GiB", "b1caaf735c4cc1429223d5a74f0f4d0b9b59a299"),
        Model("large-v2", "2.9 GiB", "0f4c8e34f21cf1a914c59d8b3ce882345ad349d6"),
        Model("large-v3", "2.9 GiB", "ad82bf6a9043ceed055076d0fd39f5f186ff8062"),
        Model("large-v3-turbo", "1.5 GiB", "4af2b29d7ec73d781377bfd1758ca957a807e941"),
    )
    const val MODEL_KEY = "whisper_model"
    private val modelLock = Mutex()
    private val decodeLock = Mutex()
    @Volatile private var cachedModelId: String? = null
    @Volatile private var cachedModel: WhisperModel? = null

    fun selected(context: Context): Model {
        val saved = IslandAppearance.prefs(context).getString(MODEL_KEY, null)
        if (saved != null) {
            return models.firstOrNull { it.id == saved } ?: models.first()
        }
        val hinglish = models.first()
        val legacyBase = models.first { it.id == "base" }
        return if (!ready(context, hinglish) && ready(context, legacyBase)) legacyBase else hinglish
    }

    private fun file(context: Context, model: Model) = File(context.filesDir, "whisper-${model.id}-verified.bin")
    fun ready(context: Context, model: Model = selected(context)) = file(context, model).let {
        when (model.id) {
            "base" -> it.length() == 147_951_465L
            "hinglish-swift-q5_1" -> it.length() == 59_707_625L
            else -> it.isFile && it.length() > 1_000_000L
        }
    }

    suspend fun releaseCachedModel() = decodeLock.withLock {
        runCatching { cachedModel?.let { Whisper.releaseModel(it) } }
        cachedModel = null
        cachedModelId = null
    }

    suspend fun install(context: Context, model: Model, onProgress: (Int) -> Unit) = modelLock.withLock {
        withContext(Dispatchers.IO) {
            if (ready(context, model)) {
                onProgress(100)
                return@withContext
            }
            val target = file(context, model)
            val temp = File.createTempFile("whisper-", ".download", context.filesDir)
            val connection = URL(model.effectiveUrl).openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = true
                connection.connectTimeout = 20_000
                connection.readTimeout = 25_000
                val code = connection.responseCode
                check(code in 200..299) { "Download failed (HTTP $code)." }
                val digest = MessageDigest.getInstance(if (model.useSha256) "SHA-256" else "SHA-1")
                var total = 0L
                val expectedSize = connection.contentLengthLong
                connection.inputStream.use { input ->
                    temp.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var lastProgress = -1
                        while (true) {
                            ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            check(total <= 3_300_000_000L) { "Unexpected model size." }
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                            val progress = if (expectedSize > 0) (total * 100 / expectedSize).toInt().coerceIn(0, 100) else 0
                            if (progress != lastProgress) {
                                onProgress(progress)
                                lastProgress = progress
                            }
                        }
                    }
                }
                val checksum = digest.digest().joinToString("") { "%02x".format(it) }
                check(checksum == model.sha1) { "Model verification failed. Try again." }
                if (target.exists()) target.delete()
                check(temp.renameTo(target)) { "Could not save the voice model." }
            } finally {
                connection.disconnect()
                temp.delete()
            }
        }
    }

    /** Preloads Silero VAD asset and selected Whisper model into memory so live voice turns respond fast. */
    suspend fun warmUp(context: Context) = withContext(Dispatchers.IO) {
        runCatching { VoicePackManager.ensureSileroVadPath(context) }
        val selected = selected(context)
        if (!ready(context, selected)) return@withContext
        decodeLock.withLock {
            if (cachedModel == null || cachedModelId != selected.id) {
                cachedModel?.let { runCatching { Whisper.releaseModel(it) } }
                cachedModel = null
                cachedModelId = null
                runCatching {
                    Whisper.loadModel(context, file(context, selected).absolutePath).also {
                        cachedModel = it
                        cachedModelId = selected.id
                    }
                }
            }
        }
    }

    private fun cleanTranscript(raw: String): String = raw
        .replace(Regex("""\[(?:BLANK_AUDIO|blank audio|inaudible|music|applause|laughter|silence|noise|sound)\]""", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("""\((?:music|applause|laughter|speaking[^)]*|inaudible|silence|noise)\)""", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()

    fun hasMicPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun safeAudioLevel(raw: Float, minVal: Float = 0.0f): Float =
        if (raw.isFinite()) raw.coerceIn(minVal, 1.0f) else minVal

    /** Fast turn capture using Android built-in SpeechRecognizer with 1450ms partial stabilization tail. */
    suspend fun captureWithSystemMic(
        context: Context,
        stopped: () -> Boolean = { false },
        onPartial: ((String) -> Unit)? = null,
        onLevel: (Float) -> Unit,
    ): String = withContext(Dispatchers.Main.immediate) {
        if (!hasMicPermission(context)) {
            error("Microphone permission is required.")
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            error("System speech recognizer unavailable.")
        }
        coroutineScope {
            var recognizerRef: SpeechRecognizer? = null
            var latestPartial = ""
            var lastPartialChangedMs = 0L
            var earlyStopped = false
            var stopSentAtMs = 0L
            var forceResolveAfterStop: (() -> Unit)? = null
            val stopWatcher = launch {
                while (isActive) {
                    delay(60)
                    val nowMs = System.currentTimeMillis()
                    if (!earlyStopped && (stopped() || (latestPartial.length >= 2 && lastPartialChangedMs > 0L && nowMs - lastPartialChangedMs >= 1450L))) {
                        earlyStopped = true
                        stopSentAtMs = nowMs
                        runCatching { recognizerRef?.stopListening() }
                    } else if (earlyStopped && stopSentAtMs > 0L && nowMs - stopSentAtMs >= 2500L) {
                        forceResolveAfterStop?.invoke()
                        break
                    }
                }
            }
            try {
                suspendCancellableCoroutine { cont ->
                    val finished = java.util.concurrent.atomic.AtomicBoolean(false)
                    val recognizer = runCatching {
                        SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
                    }.getOrElse { err ->
                        onLevel(0f)
                        if (cont.isActive) cont.resumeWith(Result.failure(IllegalStateException("System speech recognizer unavailable.", err)))
                        return@suspendCancellableCoroutine
                    }
                    recognizerRef = recognizer
                    fun finishSuccess(text: String) {
                        if (finished.compareAndSet(false, true)) {
                            runCatching { recognizer.destroy() }
                            onLevel(0f)
                            if (cont.isActive) cont.resume(text.trim())
                        }
                    }
                    fun finishFailure(errorCode: Int) {
                        if (finished.compareAndSet(false, true)) {
                            runCatching { recognizer.destroy() }
                            onLevel(0f)
                            if (cont.isActive) {
                                cont.resumeWith(Result.failure(IllegalStateException("System speech error $errorCode")))
                            }
                        }
                    }
                    forceResolveAfterStop = {
                        finishSuccess(latestPartial)
                    }
                    recognizer.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) = Unit
                        override fun onBeginningOfSpeech() = onLevel(0.35f)
                        override fun onRmsChanged(rmsdB: Float) {
                            val normalized = if (rmsdB.isFinite()) (rmsdB + 2f) / 12f else 0.05f
                            onLevel(safeAudioLevel(normalized, minVal = 0.05f))
                        }
                        override fun onBufferReceived(buffer: ByteArray?) = Unit
                        override fun onEndOfSpeech() = onLevel(0f)
                        override fun onPartialResults(partialResults: Bundle?) {
                            val partial = partialResults
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                                ?.trim()
                                .orEmpty()
                            if (partial.isNotEmpty() && partial != latestPartial) {
                                latestPartial = partial
                                lastPartialChangedMs = System.currentTimeMillis()
                                onPartial?.invoke(partial)
                            }
                        }
                        override fun onEvent(eventType: Int, params: Bundle?) = Unit
                        override fun onError(error: Int) {
                            if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                                finishSuccess(latestPartial)
                            } else {
                                finishFailure(error)
                            }
                        }
                        override fun onResults(results: Bundle?) {
                            val spoken = results
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                                ?.trim()
                                .orEmpty()
                                .ifBlank { latestPartial }
                            finishSuccess(spoken)
                        }
                    })
                    cont.invokeOnCancellation {
                        if (finished.compareAndSet(false, true)) {
                            Handler(Looper.getMainLooper()).post {
                                runCatching {
                                    recognizer.cancel()
                                    recognizer.destroy()
                                }
                            }
                        }
                    }
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale("en", "IN").toLanguageTag())
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1400L)
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1100L)
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 800L)
                    }
                    runCatching { recognizer.startListening(intent) }.onFailure { finishFailure(-1) }
                }
            } finally {
                stopWatcher.cancel()
            }
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    suspend fun captureAndTranscribe(
        context: Context,
        stopped: () -> Boolean,
        onLevel: (Float) -> Unit,
        onDecode: () -> Unit,
    ): String = withContext(Dispatchers.IO) {
        check(hasMicPermission(context)) { "Microphone permission is required." }
        val selected = selected(context)
        check(ready(context, selected)) { "Download the offline voice model first." }
        val wav = File.createTempFile("voice-", ".wav", context.cacheDir)
        try {
            record(context, wav, stopped, onLevel)
            ensureActive()
            onDecode()
            decodeLock.withLock {
                val loaded = if (cachedModel != null && cachedModelId == selected.id) {
                    cachedModel!!
                } else {
                    cachedModel?.let { runCatching { Whisper.releaseModel(it) } }
                    cachedModel = null
                    cachedModelId = null
                    Whisper.loadModel(context, file(context, selected).absolutePath).also {
                        cachedModel = it
                        cachedModelId = selected.id
                    }
                }
                val cpuThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
                val cfg = WhisperConfig(
                    language = if (selected.englishOnly) "en" else "auto",
                    threads = cpuThreads,
                )
                cleanTranscript(Whisper.transcribe(loaded, wav.absolutePath, cfg).text)
            }
        } finally {
            wav.delete()
        }
    }

    /**
     * Monitors microphone with Silero VAD during TTS playback when user enables Barge-In,
     * gated tightly so speaker playback does not false-trigger self-interruption.
     */
    @android.annotation.SuppressLint("MissingPermission")
    suspend fun monitorSpeechBargeIn(
        context: Context,
        onBargeIn: () -> Unit,
    ) = withContext(Dispatchers.IO) {
        if (!hasMicPermission(context)) return@withContext
        delay(650)
        val vad = runCatching {
            createSileroVad(context, threshold = 0.78f, minSilenceSec = 0.25f, minSpeechSec = 0.22f)
        }.getOrNull()
        val minBuffer = runCatching {
            AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        }.getOrDefault(-1)
        if (minBuffer <= 0) {
            runCatching { vad?.release() }
            return@withContext
        }
        val recorder = runCatching { openRecorder(maxOf(4096, minBuffer)) }.getOrNull()
        if (recorder == null) {
            runCatching { vad?.release() }
            return@withContext
        }
        var suppression: NoiseSuppressor? = null
        var echoCanceler: AcousticEchoCanceler? = null
        try {
            if (recorder.state != AudioRecord.STATE_INITIALIZED) return@withContext
            if (NoiseSuppressor.isAvailable()) {
                suppression = runCatching { NoiseSuppressor.create(recorder.audioSessionId).apply { enabled = true } }.getOrNull()
            }
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = runCatching { AcousticEchoCanceler.create(recorder.audioSessionId).apply { enabled = true } }.getOrNull()
            }
            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) return@withContext

            val bytes = ByteArray(VAD_FRAME_SAMPLES * 2)
            val floats = FloatArray(VAD_FRAME_SAMPLES)
            var speechFrames = 0
            while (currentCoroutineContext().isActive) {
                val count = recorder.read(bytes, 0, bytes.size, AudioRecord.READ_BLOCKING)
                if (count <= 0) break
                val samples = count / 2
                var energy = 0.0
                for (i in 0 until samples) {
                    val s = ((bytes[i * 2].toInt() and 255) or (bytes[i * 2 + 1].toInt() shl 8)).toShort()
                    floats[i] = s / 32768.0f
                    energy += s.toDouble() * s
                }
                val rms = kotlin.math.sqrt(energy / samples.coerceAtLeast(1))
                val frame = if (samples == VAD_FRAME_SAMPLES) floats else floats.copyOf(samples)
                val vadSpeech = if (vad != null) {
                    runCatching {
                        vad.acceptWaveform(frame)
                        vad.isSpeechDetected()
                    }.getOrDefault(false)
                } else {
                    rms > 2200.0
                }
                if (vadSpeech && rms > 1800.0) {
                    speechFrames++
                    if (speechFrames >= 6) {
                        onBargeIn()
                        break
                    }
                } else {
                    speechFrames = 0
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Mic contention or OEM AudioRecord restrictions must never crash live speech playback.
        } finally {
            runCatching {
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
            }
            runCatching { echoCanceler?.release() }
            runCatching { suppression?.release() }
            runCatching { recorder.release() }
            runCatching { vad?.release() }
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun record(
        context: Context,
        file: File,
        stopped: () -> Boolean,
        onLevel: (Float) -> Unit,
    ) {
        val scope = currentCoroutineContext()
        val vad = createSileroVad(context, threshold = 0.34f, minSilenceSec = 0.32f, minSpeechSec = 0.08f)
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minBuffer > 0) { "Microphone format is unavailable." }
        val recorder = openRecorder(maxOf(4096, minBuffer))
        var suppression: NoiseSuppressor? = null
        var echoCanceler: AcousticEchoCanceler? = null
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { "Microphone is unavailable." }
            if (NoiseSuppressor.isAvailable()) {
                suppression = runCatching { NoiseSuppressor.create(recorder.audioSessionId).apply { enabled = true } }.getOrNull()
            }
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = runCatching { AcousticEchoCanceler.create(recorder.audioSessionId).apply { enabled = true } }.getOrNull()
            }
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone could not start." }
            RandomAccessFile(file, "rw").use { output ->
                output.seek(44)
                val bytes = ByteArray(VAD_FRAME_SAMPLES * 2)
                val floats = FloatArray(VAD_FRAME_SAMPLES)
                val preSpeechRing = ArrayDeque<ByteArray>(10)
                var written = 0
                var leadSamples = 0
                var peakRms = 0.0
                val endpoint = dev.taskai.domain.VoiceEndpoint()
                var heardSpeech = false
                var trailingSilenceSamples = 0
                val maxLeadWaitSamples = SAMPLE_RATE * 6
                val trailingStopSamples = SAMPLE_RATE * 36 / 100
                while (!stopped() && written < MAX_SAMPLES * 2) {
                    scope.ensureActive()
                    val count = recorder.read(bytes, 0, bytes.size, AudioRecord.READ_BLOCKING)
                    check(count > 0) { "Microphone recording stopped." }
                    val samples = (count / 2).coerceAtLeast(1)
                    var energy = 0.0
                    for (i in 0 until samples) {
                        val s = ((bytes[i * 2].toInt() and 255) or (bytes[i * 2 + 1].toInt() shl 8)).toShort()
                        if (i < floats.size) floats[i] = s / 32768.0f
                        energy += s.toDouble() * s
                    }
                    val rms = kotlin.math.sqrt(energy / samples)
                    if (rms > peakRms) peakRms = rms
                    onLevel(safeAudioLevel((rms / 2800).toFloat()))

                    endpoint.frame(rms, samples)
                    val vadActive = if (vad != null && samples == VAD_FRAME_SAMPLES) {
                        runCatching {
                            vad.acceptWaveform(floats)
                            vad.isSpeechDetected()
                        }.getOrDefault(false)
                    } else false

                    if (!heardSpeech) {
                        if (vadActive || endpoint.heardSpeech) {
                            heardSpeech = true
                            trailingSilenceSamples = 0
                            while (preSpeechRing.isNotEmpty()) {
                                val lead = preSpeechRing.removeFirst()
                                output.write(lead, 0, lead.size)
                                written += lead.size
                            }
                            output.write(bytes, 0, count)
                            written += count
                        } else {
                            if (preSpeechRing.size >= 12) preSpeechRing.removeFirst()
                            preSpeechRing.addLast(bytes.copyOf(count))
                            leadSamples += samples
                            if (leadSamples >= maxLeadWaitSamples) break
                        }
                    } else {
                        output.write(bytes, 0, count)
                        written += count
                        val quietNow = if (vad != null) !vadActive && rms < 260.0 else rms < 220.0
                        if (quietNow) {
                            trailingSilenceSamples += samples
                            if (trailingSilenceSamples >= trailingStopSamples) break
                        } else {
                            trailingSilenceSamples = 0
                        }
                    }
                }
                if (!heardSpeech && stopped() && peakRms >= 85.0 && preSpeechRing.isNotEmpty()) {
                    while (preSpeechRing.isNotEmpty()) {
                        val tail = preSpeechRing.removeFirst()
                        output.write(tail, 0, tail.size)
                        written += tail.size
                    }
                    if (written >= SAMPLE_RATE / 2) heardSpeech = true
                }
                require(heardSpeech && written >= SAMPLE_RATE / 3) { "No clear speech detected. Try again." }
                val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                header.put("RIFF".toByteArray()).putInt(36 + written).put("WAVEfmt ".toByteArray())
                    .putInt(16).putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2)
                    .putShort(2).putShort(16).put("data".toByteArray()).putInt(written)
                output.seek(0)
                output.write(header.array())
            }
        } finally {
            runCatching {
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
            }
            runCatching { echoCanceler?.release() }
            runCatching { suppression?.release() }
            runCatching { recorder.release() }
            runCatching { vad?.release() }
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun openRecorder(bufferSize: Int): AudioRecord {
        // VOICE_RECOGNITION gives full phone-mic gain even when Bluetooth audio is paired.
        val recog = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
            )
        }.getOrNull()
        if (recog != null && recog.state == AudioRecord.STATE_INITIALIZED) return recog
        recog?.release()
        return AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
        )
    }

    private suspend fun createSileroVad(
        context: Context,
        threshold: Float,
        minSilenceSec: Float,
        minSpeechSec: Float,
    ): Vad? {
        val path = VoicePackManager.ensureSileroVadPath(context) ?: return null
        return runCatching {
            val cfg = VadModelConfig().apply {
                sileroVadModelConfig = SileroVadModelConfig().apply {
                    model = path
                    this.threshold = threshold
                    minSilenceDuration = minSilenceSec
                    minSpeechDuration = minSpeechSec
                    windowSize = VAD_FRAME_SAMPLES
                    maxSpeechDuration = 10.0f
                }
                sampleRate = SAMPLE_RATE
                numThreads = 1
                provider = "cpu"
                debug = false
            }
            Vad(null, cfg)
        }.getOrNull()
    }
}
