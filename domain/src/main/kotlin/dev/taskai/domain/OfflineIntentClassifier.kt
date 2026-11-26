package dev.taskai.domain

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Pure-Kotlin scikit-learn compatible TF-IDF (word 1..3 + char_wb 3..5) + Logistic Regression
 * classifier with continual online per-phrase and token bias adaptation.
 */
class OfflineIntentClassifier private constructor(
    private val classes: List<String>,
    private val wordMinN: Int,
    private val wordMaxN: Int,
    private val charMinN: Int,
    private val charMaxN: Int,
    private val wordVocab: Map<String, Int>,
    private val wordIdf: FloatArray,
    private val charVocab: Map<String, Int>,
    private val charIdf: FloatArray,
    private val coef: Array<FloatArray>,
    private val intercept: FloatArray,
) {
    data class Prediction(
        val intent: String,
        val confidence: Double,
        val probabilities: Map<String, Double>,
    )

    private val wordTokenRegex = Regex("""[\p{L}\p{N}':.-]+""")
    private val whitespace = Regex("""\s+""")

    // Continual user-specific phrase overrides & incremental per-token bias weights
    private val phraseOverrides = LinkedHashMap<String, String>()
    private val onlineTokenWeights = HashMap<String, FloatArray>()

    fun predict(rawText: String, customAliases: Map<String, String> = emptyMap()): Prediction {
        val normKey = HinglishNormalizer.normalize(rawText)
        phraseOverrides[normKey]?.let { forced ->
            val probs = classes.associateWith { if (it == forced) 0.96 else 0.04 / (classes.size - 1).coerceAtLeast(1) }
            return Prediction(forced, 0.96, probs)
        }
        val expanded = HinglishNormalizer.expandForSemantic(rawText, customAliases)
        if (expanded.isBlank()) {
            val probs = classes.associateWith { if (it == "NO_ACTION") 1.0 else 0.0 }
            return Prediction("NO_ACTION", 1.0, probs)
        }

        val wordVec = buildWordTfIdf(expanded)
        val charVec = buildCharWbTfIdf(expanded)
        val wordOffset = wordIdf.size
        val logits = DoubleArray(classes.size)
        for (c in classes.indices) {
            val w = coef[c]
            var z = intercept[c].toDouble()
            for ((idx, v) in wordVec) z += w[idx] * v
            for ((idx, v) in charVec) z += w[wordOffset + idx] * v
            logits[c] = z
        }
        // Apply online adaptation weights learned from user corrections
        val tokens = expanded.split(' ').filter { it.isNotBlank() }.distinct()
        for (tok in tokens) {
            val delta = onlineTokenWeights[tok] ?: continue
            for (c in classes.indices) logits[c] += delta[c]
        }

        val maxLogit = logits.maxOrNull() ?: 0.0
        val exps = DoubleArray(classes.size) { exp(logits[it] - maxLogit) }
        val sum = exps.sum().coerceAtLeast(1e-12)
        val probs = LinkedHashMap<String, Double>(classes.size)
        var bestIdx = 0
        for (c in classes.indices) {
            val p = exps[c] / sum
            probs[classes[c]] = p
            if (p > exps[bestIdx] / sum) bestIdx = c
        }
        return Prediction(classes[bestIdx], exps[bestIdx] / sum, probs)
    }

    /** Online perceptron-style continual learning update when the user corrects or confirms an intent. */
    fun learnCorrection(rawText: String, correctIntent: String, step: Float = 0.65f) {
        val targetIdx = classes.indexOf(correctIntent)
        if (targetIdx < 0) return
        val normKey = HinglishNormalizer.normalize(rawText)
        if (normKey.isNotBlank()) phraseOverrides[normKey] = correctIntent
        val tokens = HinglishNormalizer.expandForSemantic(rawText).split(' ').filter { it.length >= 2 }.distinct()
        val pred = predict(rawText)
        val predIdx = classes.indexOf(pred.intent)
        for (tok in tokens) {
            val w = onlineTokenWeights.getOrPut(tok) { FloatArray(classes.size) }
            w[targetIdx] = (w[targetIdx] + step).coerceIn(-3.0f, 3.0f)
            if (predIdx >= 0 && predIdx != targetIdx) {
                w[predIdx] = (w[predIdx] - step * 0.7f).coerceIn(-3.0f, 3.0f)
            }
        }
    }

    fun exportOnlineState(): Map<String, Any> = mapOf(
        "overrides" to phraseOverrides.toMap(),
        "tokenWeights" to onlineTokenWeights.mapValues { (_, arr) -> arr.toList() },
    )

    fun exportOnlineStateJson(): String = MiniJson.stringify(exportOnlineState())

    fun importOnlineStateJson(json: String) {
        if (json.isBlank()) return
        runCatching { importOnlineState(MiniJson.parse(json).asObj()) }
    }

    fun importOnlineState(state: Map<String, Any?>) {
        phraseOverrides.clear()
        state["overrides"].asObj().forEach { (k, v) -> phraseOverrides[k] = v.asStr() }
        onlineTokenWeights.clear()
        state["tokenWeights"].asObj().forEach { (tok, raw) ->
            val list = raw.asArr()
            if (list.size == classes.size) {
                onlineTokenWeights[tok] = FloatArray(classes.size) { idx -> list[idx].asDbl().toFloat() }
            }
        }
    }

    private fun buildWordTfIdf(text: String): List<Pair<Int, Double>> {
        val base = wordTokenRegex.findAll(text).map { it.value }.toList()
        if (base.isEmpty()) return emptyList()
        val counts = HashMap<Int, Int>()
        for (n in wordMinN..wordMaxN) {
            for (i in 0..base.size - n) {
                val gram = if (n == 1) base[i] else base.subList(i, i + n).joinToString(" ")
                val idx = wordVocab[gram] ?: continue
                counts[idx] = (counts[idx] ?: 0) + 1
            }
        }
        return normalizeTfIdf(counts, wordIdf)
    }

    private fun buildCharWbTfIdf(text: String): List<Pair<Int, Double>> {
        val words = text.split(whitespace).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val counts = HashMap<Int, Int>()
        for (w in words) {
            val padded = " $w "
            for (n in charMinN..charMaxN) {
                if (padded.length < n) continue
                for (i in 0..padded.length - n) {
                    val gram = padded.substring(i, i + n)
                    val idx = charVocab[gram] ?: continue
                    counts[idx] = (counts[idx] ?: 0) + 1
                }
            }
        }
        return normalizeTfIdf(counts, charIdf)
    }

    private fun normalizeTfIdf(counts: Map<Int, Int>, idf: FloatArray): List<Pair<Int, Double>> {
        if (counts.isEmpty()) return emptyList()
        val weighted = ArrayList<Pair<Int, Double>>(counts.size)
        var normSq = 0.0
        for ((idx, tf) in counts) {
            val w = (1.0 + ln(tf.toDouble())) * idf[idx]
            weighted.add(idx to w)
            normSq += w * w
        }
        val norm = sqrt(normSq).coerceAtLeast(1e-12)
        return weighted.map { (idx, w) -> idx to (w / norm) }
    }

    companion object {
        fun fromJson(jsonText: String): OfflineIntentClassifier {
            val root = MiniJson.parse(jsonText).asObj()
            val classes = root["classes"].asArr().map { it.asStr() }
            val wRange = root["wordNgramRange"].asArr()
            val cRange = root["charNgramRange"].asArr()
            val wordVocab = root["wordVocab"].asObj().mapValues { (_, v) -> v.asInt() }
            val charVocab = root["charVocab"].asObj().mapValues { (_, v) -> v.asInt() }
            val wordIdfArr = root["wordIdf"].asArr()
            val wordIdf = FloatArray(wordIdfArr.size) { wordIdfArr[it].asDbl().toFloat() }
            val charIdfArr = root["charIdf"].asArr()
            val charIdf = FloatArray(charIdfArr.size) { charIdfArr[it].asDbl().toFloat() }
            val coefRows = root["coef"].asArr()
            val coef = Array(coefRows.size) { r ->
                val row = coefRows[r].asArr()
                FloatArray(row.size) { c -> row[c].asDbl().toFloat() }
            }
            val interceptArr = root["intercept"].asArr()
            val intercept = FloatArray(interceptArr.size) { interceptArr[it].asDbl().toFloat() }
            return OfflineIntentClassifier(
                classes = classes,
                wordMinN = wRange.getOrNull(0).asInt(1),
                wordMaxN = wRange.getOrNull(1).asInt(3),
                charMinN = cRange.getOrNull(0).asInt(3),
                charMaxN = cRange.getOrNull(1).asInt(5),
                wordVocab = wordVocab,
                wordIdf = wordIdf,
                charVocab = charVocab,
                charIdf = charIdf,
                coef = coef,
                intercept = intercept,
            )
        }
    }
}
