package dev.taskai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.File
import java.nio.LongBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * On-device Multilingual MiniLM-L12-v2 ONNX encoder (384-dim semantic vectors, zero LLM/API).
 * Uses native mmap from a staged file in noBackupFilesDir and degrades safely to null if
 * native ONNX Runtime isn't available (e.g., JVM Robolectric tests).
 */
internal class OnnxSemanticEmbedder(private val context: Context) {
    @Volatile private var env: OrtEnvironment? = null
    @Volatile private var session: OrtSession? = null
    @Volatile private var tokenizer: UnigramTokenizer? = null
    private val initStarted = AtomicBoolean(false)
    private val initLock = Any()

    fun ensureInitialized() {
        if (session != null && tokenizer != null) return
        if (!initStarted.compareAndSet(false, true)) return
        synchronized(initLock) {
            runCatching {
                val modelFile = stageModelFile() ?: return@runCatching
                val ortEnv = OrtEnvironment.getEnvironment()
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                val ortSession = ortEnv.createSession(modelFile.absolutePath, opts)
                val tok = context.assets.open("ai/embedder/unigram_vocab.tsv").use {
                    UnigramTokenizer.load(it)
                }
                env = ortEnv
                session = ortSession
                tokenizer = tok
            }
        }
    }

    fun embed(text: String): FloatArray? {
        if (session == null || tokenizer == null) return null
        val ortEnv = env ?: return null
        val ortSession = session ?: return null
        val tok = tokenizer ?: return null
        return runCatching {
            val ids = tok.encode(text, maxLen = 128)
            val seqLen = ids.size.toLong()
            val mask = LongArray(ids.size) { 1L }
            val typeIds = LongArray(ids.size) { 0L }
            val shape = longArrayOf(1L, seqLen)

            OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(ids), shape).use { tIds ->
                OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(mask), shape).use { tMask ->
                    OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(typeIds), shape).use { tTypes ->
                        val inputs = mapOf(
                            "input_ids" to tIds,
                            "attention_mask" to tMask,
                            "token_type_ids" to tTypes,
                        )
                        ortSession.run(inputs).use { outputs ->
                            @Suppress("UNCHECKED_CAST")
                            val hidden = outputs[0].value as Array<Array<FloatArray>>
                            val tokens = hidden[0]
                            val dims = tokens.firstOrNull()?.size ?: return@runCatching null
                            val pooled = FloatArray(dims)
                            for (t in tokens) {
                                for (d in 0 until dims) pooled[d] += t[d]
                            }
                            val denom = tokens.size.coerceAtLeast(1).toFloat()
                            var normSq = 0.0
                            for (d in 0 until dims) {
                                pooled[d] /= denom
                                normSq += pooled[d] * pooled[d]
                            }
                            val norm = sqrt(normSq).toFloat().coerceAtLeast(1e-6f)
                            for (d in 0 until dims) pooled[d] /= norm
                            pooled
                        }
                    }
                }
            }
        }.getOrNull()
    }

    private fun stageModelFile(): File? {
        val dst = File(context.noBackupFilesDir, "taskai_minilm_q8.onnx")
        if (dst.isFile && dst.length() > 10_000_000L) return dst
        val tmp = File(context.noBackupFilesDir, "taskai_minilm_q8.tmp")
        return runCatching {
            context.assets.open("ai/embedder/model_quantized.onnx").use { input ->
                tmp.outputStream().buffered(65536).use { output -> input.copyTo(output, 65536) }
            }
            if (dst.exists()) dst.delete()
            check(tmp.renameTo(dst)) { "Failed to stage ONNX model" }
            dst
        }.onFailure { tmp.delete() }.getOrNull()
    }
}
