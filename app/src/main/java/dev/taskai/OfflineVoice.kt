package dev.taskai

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import dev.ffmpegkit.whisper.Whisper
import dev.ffmpegkit.whisper.WhisperConfig
import java.io.File
import java.io.RandomAccessFile
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object OfflineVoice {
    private const val SAMPLE_RATE = 16_000
    private const val MAX_SAMPLES = SAMPLE_RATE * 18
    data class Model(val id: String, val sizeLabel: String, val sha1: String) {
        val englishOnly get() = ".en" in id
    }

    val models = listOf(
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
    fun selected(context: Context): Model = models.firstOrNull {
        it.id == IslandAppearance.prefs(context).getString(MODEL_KEY, "base")
    } ?: models[2]

    private fun file(context: Context, model: Model) = File(context.filesDir, "whisper-${model.id}-verified.bin")
    fun ready(context: Context, model: Model = selected(context)) = file(context, model).let {
        if (model.id == "base") it.length() == 147_951_465L else it.isFile && it.length() > 1_000_000L
    }

    suspend fun install(context: Context, model: Model, onProgress: (Int) -> Unit) = modelLock.withLock {
        withContext(Dispatchers.IO) {
            if (ready(context, model)) return@withContext
            val target = file(context, model)
            val temp = File.createTempFile("whisper-", ".download", context.filesDir)
            val connection = URL("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-${model.id}.bin").openConnection() as HttpsURLConnection
            try {
                connection.connectTimeout = 20_000
                connection.readTimeout = 25_000
                val digest = MessageDigest.getInstance("SHA-1")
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
                check(temp.renameTo(target)) { "Could not save the voice model." }
            } finally {
                connection.disconnect()
                temp.delete()
            }
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    suspend fun captureAndTranscribe(context: Context, stopped: () -> Boolean, cloud: Boolean, onLevel: (Float) -> Unit, onDecode: () -> Unit): String =
        withContext(Dispatchers.IO) {
            val selected = selected(context)
            check(cloud || ready(context, selected)) { "Download the offline voice model first." }
            val wav = File.createTempFile("voice-", ".wav", context.cacheDir)
            try {
                record(wav, stopped, onLevel)
                ensureActive()
                onDecode()
                if (cloud) {
                    try {
                        val result = (context.applicationContext as TaskApp).gemini.transcribe(wav.readBytes())
                        check(result.isNotBlank()) { "Gemini returned no transcript." }
                        return@withContext result
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (!ready(context, selected)) throw e
                    }
                }
                val loaded = Whisper.loadModel(context, file(context, selected).absolutePath)
                try {
                    Whisper.transcribe(loaded, wav.absolutePath, WhisperConfig(language = if (selected.englishOnly) "en" else "auto", threads = 4)).text.trim()
                } finally {
                    Whisper.releaseModel(loaded)
                }
            } finally {
                wav.delete()
            }
        }

    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun record(file: File, stopped: () -> Boolean, onLevel: (Float) -> Unit) {
        val scope = currentCoroutineContext()
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minBuffer > 0) { "Microphone format is unavailable." }
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(4096, minBuffer))
        var suppression: android.media.audiofx.NoiseSuppressor? = null
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { "Microphone is unavailable." }
            if (android.media.audiofx.NoiseSuppressor.isAvailable()) {
                suppression = runCatching { android.media.audiofx.NoiseSuppressor.create(recorder.audioSessionId) }.getOrNull()
                runCatching { suppression?.setEnabled(true) }
            }
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone could not start." }
            RandomAccessFile(file, "rw").use { output ->
                output.seek(44)
                val bytes = ByteArray(2048)
                var written = 0
                val endpoint = dev.taskai.domain.VoiceEndpoint()
                while (!stopped() && written < MAX_SAMPLES * 2) {
                    scope.ensureActive()
                    val count = recorder.read(bytes, 0, minOf(bytes.size, MAX_SAMPLES * 2 - written), AudioRecord.READ_BLOCKING)
                    check(count > 0) { "Microphone recording stopped." }
                    var energy = 0.0
                    for (i in 0 until count - 1 step 2) {
                        val sample = ((bytes[i].toInt() and 255) or (bytes[i + 1].toInt() shl 8)).toShort()
                        energy += sample.toDouble() * sample

                    }
                    val samples = (count / 2).coerceAtLeast(1)
                    val rms = kotlin.math.sqrt(energy / samples)
                    onLevel((rms / 3500).toFloat().coerceIn(0f, 1f))
                    output.write(bytes, 0, count)
                    written += count
                    if (endpoint.frame(rms, samples)) break
                }
                require(endpoint.heardSpeech) { "No clear speech detected. Try again." }
                val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                header.put("RIFF".toByteArray()).putInt(36 + written).put("WAVEfmt ".toByteArray())
                    .putInt(16).putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2)
                    .putShort(2).putShort(16).put("data".toByteArray()).putInt(written)
                output.seek(0)
                output.write(header.array())
            }
        } finally {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
            suppression?.release()
            recorder.release()
        }
    }
}
