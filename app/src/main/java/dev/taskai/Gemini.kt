package dev.taskai

import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext

/**
 * Offline-only stub preserving compile compatibility while ensuring zero external cloud/HTTP calls.
 */
class Gemini(private val app: TaskApp) {
    private val field = stringPreferencesKey("gemini_key_ciphertext")
    val configured: Flow<Boolean> = flowOf(false)

    suspend fun setKey(value: String) {
        withContext(Dispatchers.IO) {
            app.prefs.edit { it.remove(field) }
        }
    }

    suspend fun answer(question: String, instruction: String, history: List<Entry>): String {
        error("Task AI runs 100% offline. Cloud Gemini is disabled.")
    }

    suspend fun transcribe(wav: ByteArray): String {
        error("Task AI runs 100% offline. Cloud Gemini transcription is disabled.")
    }

    suspend fun analyzePhoto(question: String, uri: Uri): PhotoAnalysis =
        analyzePhotos(question, listOf(uri))

    suspend fun analyzePhotos(question: String, uris: List<Uri>): PhotoAnalysis {
        error("Task AI runs 100% offline. Use offline OCR.")
    }

    suspend fun extractMemories(response: String): List<String> = emptyList()

    suspend fun speech(text: String): ByteArray {
        error("Task AI runs 100% offline. Cloud Gemini voice is disabled.")
    }
}

data class PhotoAnalysis(val type: String, val summary: String, val deadlineLines: List<String>)
