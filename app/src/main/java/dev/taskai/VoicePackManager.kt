package dev.taskai

import android.content.Context
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Manages bundled Silero VAD staging, live-voice preferences, and one-time cleanup
 * of legacy heavyweight neural voice directories.
 */
internal object VoicePackManager {
    const val PREF_LIVE_LOOP = "hybrid_live_voice_loop"
    const val PREF_BARGE_IN = "hybrid_live_barge_in"

    private val vadLock = Mutex()

    /** Deletes legacy downloaded Kokoro/Piper packs on disk to keep storage light. */
    fun clearLegacyVoicePacks(context: Context) {
        val dir = File(context.filesDir, "voice_packs")
        if (dir.exists()) runCatching { dir.deleteRecursively() }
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
}
