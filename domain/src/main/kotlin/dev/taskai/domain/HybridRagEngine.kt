package dev.taskai.domain

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Pure-Kotlin 128-dim SVD Semantic Embedder (mirrors Python TruncatedSVD projection)
 * so semantic similarity works with zero JNI dependencies across both JVM tests and Android.
 */
class SvdEmbedder private constructor(
    private val dims: Int,
    private val vocab: Map<String, Int>,
    private val idf: FloatArray,
    private val proj: FloatArray, // flattened (vocabSize * dims)
) {
    private val tokenRegex = Regex("""[\p{L}\p{N}']+""")

    fun embed(text: String, customAliases: Map<String, String> = emptyMap()): FloatArray {
        val expanded = HinglishNormalizer.expandForSemantic(text, customAliases)
        val base = tokenRegex.findAll(expanded).map { it.value }.toList()
        val out = FloatArray(dims)
        if (base.isEmpty()) return out

        val counts = HashMap<Int, Int>()
        for (n in 1..2) {
            for (i in 0..base.size - n) {
                val gram = if (n == 1) base[i] else "${base[i]} ${base[i + 1]}"
                val idx = vocab[gram] ?: continue
                counts[idx] = (counts[idx] ?: 0) + 1
            }
        }
        if (counts.isEmpty()) return out

        var tfidfNormSq = 0.0
        val weighted = ArrayList<Pair<Int, Float>>(counts.size)
        for ((idx, tf) in counts) {
            val w = ((1.0 + ln(tf.toDouble())) * idf[idx]).toFloat()
            weighted.add(idx to w)
            tfidfNormSq += w * w
        }
        val tfidfNorm = sqrt(tfidfNormSq).toFloat().coerceAtLeast(1e-6f)
        for ((idx, w) in weighted) {
            val normW = w / tfidfNorm
            val baseOffset = idx * dims
            for (d in 0 until dims) {
                out[d] += normW * proj[baseOffset + d]
            }
        }
        l2Normalize(out)
        return out
    }

    companion object {
        fun load(metaJson: String, binBytes: ByteArray): SvdEmbedder {
            val root = MiniJson.parse(metaJson).asObj()
            val dims = root["dims"].asInt()
            val vocabArr = root["vocab"].asArr()
            val vocab = HashMap<String, Int>(vocabArr.size * 2)
            vocabArr.forEachIndexed { idx, v -> vocab[v.asStr()] = idx }
            val idfArr = root["idf"].asArr()
            val idf = FloatArray(idfArr.size) { idfArr[it].asDbl().toFloat() }
            val floats = FloatArray(binBytes.size / 4)
            ByteBuffer.wrap(binBytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(floats)
            return SvdEmbedder(dims, vocab, idf, floats)
        }
    }
}

internal fun l2Normalize(vec: FloatArray) {
    var sum = 0.0
    for (v in vec) sum += v * v
    val n = sqrt(sum).toFloat()
    if (n > 1e-6f) {
        for (i in vec.indices) vec[i] /= n
    }
}

internal fun cosine(a: FloatArray, b: FloatArray): Double {
    if (a.size != b.size || a.isEmpty()) return 0.0
    var dot = 0.0
    for (i in a.indices) dot += a[i] * b[i]
    return dot
}

/**
 * Continual Learning Hybrid RAG Engine combining:
 * 1) Optional high-dimensional Transformer embeddings (e.g., MiniLM-L12-v2 ONNX on Android)
 * 2) Pure-Kotlin bilingual SVD embeddings
 * 3) Hinglish-expanded BM25 lexical matching (augmented with user's learned aliases)
 * 4) Recency + Salience + Continual Episodic Memory persistence
 */
class HybridRagEngine(
    private val svd: SvdEmbedder? = null,
    private val externalEmbedder: ((String) -> FloatArray?)? = null,
) {
    data class KbCard(
        val id: String,
        val topic: String,
        val tags: List<String>,
        val queries: List<String>,
        val hinglish: String,
        val en: String,
        val miniLmVec: FloatArray? = null,
        val svdVec: FloatArray? = null,
    )

    data class Episode(
        val id: String,
        val text: String,
        val kind: String, // "Fact", "Episode", "Alias"
        val tags: List<String>,
        val createdAt: Long,
        var salience: Double = 1.0,
        var hitCount: Int = 0,
    )

    data class RagCandidate(
        val source: String, // "kb", "memory", "episode", "item"
        val id: String,
        val text: String,
        val hinglishText: String? = null,
        val enText: String? = null,
        val score: Double,
    )

    private var kbCards: List<KbCard> = emptyList()
    private val episodes = ArrayList<Episode>()
    private val personalAliases = LinkedHashMap<String, String>()
    private val episodeVecCache = HashMap<String, FloatArray>()

    @Synchronized
    fun loadKnowledgeBase(kbJson: String, miniLmBin: ByteArray? = null) {
        val arr = MiniJson.parse(kbJson).asArr()
        val miniVecs = if (miniLmBin != null && arr.isNotEmpty() && miniLmBin.size >= arr.size * 384 * 4) {
            val all = FloatArray(miniLmBin.size / 4)
            ByteBuffer.wrap(miniLmBin).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(all)
            all
        } else null

        kbCards = arr.mapIndexed { idx, raw ->
            val o = raw.asObj()
            val topic = o["topic"].asStr()
            val tags = o["tags"].asArr().map { it.asStr() }
            val queries = o["queries"].asArr().map { it.asStr() }
            val hi = o["hinglish"].asStr()
            val en = o["en"].asStr()
            val searchDoc = "$topic ${tags.joinToString(" ")} ${queries.joinToString(" ")} $en $hi"
            val mVec = miniVecs?.copyOfRange(idx * 384, (idx + 1) * 384)
            KbCard(
                id = o["id"].asStr("kb_$idx"),
                topic = topic,
                tags = tags,
                queries = queries,
                hinglish = hi,
                en = en,
                miniLmVec = mVec,
                svdVec = svd?.embed(searchDoc),
            )
        }
    }

    @Synchronized
    fun aliases(): Map<String, String> = personalAliases.toMap()

    /** Continually records extracted user facts, aliases, or meaningful conversational episodes. */
    @Synchronized
    fun learnEpisode(
        text: String,
        kind: String,
        tags: List<String>,
        nowMillis: Long,
        salience: Double = 1.0,
        aliasPair: Pair<String, String>? = null,
    ) {
        aliasPair?.let { (short, full) ->
            personalAliases[short.trim().lowercase()] = full.trim()
        }
        val norm = HinglishNormalizer.normalize(text)
        if (norm.length < 4) return
        val existing = episodes.indexOfFirst { HinglishNormalizer.normalize(it.text) == norm }
        if (existing >= 0) {
            val prev = episodes[existing]
            episodes[existing] = prev.copy(salience = maxOf(prev.salience, salience) + 0.1, createdAt = nowMillis)
            return
        }
        val ep = Episode("ep_${nowMillis}_${episodes.size}", text.trim().take(300), kind, tags, nowMillis, salience)
        episodes.add(ep)
        if (episodes.size > 250) {
            // Prune lowest-salience oldest non-alias episodes
            val victim = episodes.withIndex()
                .filter { it.value.kind != "Alias" }
                .minByOrNull { it.value.salience + it.value.hitCount * 0.25 }
            if (victim != null) {
                episodeVecCache.remove(victim.value.id)
                episodes.removeAt(victim.index)
            }
        }
    }

    /** Hybrid retrieval across static KB + saved user memories + learned episodes + live tasks/deadlines. */
    @Synchronized
    fun retrieve(
        query: String,
        liveDocs: List<Triple<String, String, Long?>> = emptyList(), // (id, text, timestamp)
        nowMillis: Long = System.currentTimeMillis(),
        topK: Int = 5,
    ): List<RagCandidate> {
        val qExpanded = HinglishNormalizer.expandForSemantic(query, personalAliases)
        val qTokens = tokenizeBm25(qExpanded)
        val qSvd = svd?.embed(query, personalAliases)
        val qMini = externalEmbedder?.invoke(qExpanded)

        val rawDocs = ArrayList<Triple<String, String, List<String>>>()
        kbCards.forEach { card ->
            val text = "${card.topic} ${card.tags.joinToString(" ")} ${card.queries.joinToString(" ")} ${card.en} ${card.hinglish}"
            rawDocs.add(Triple("kb:${card.id}", text, tokenizeBm25(HinglishNormalizer.expandForSemantic(text))))
        }
        episodes.forEach { ep ->
            val text = "${ep.text} ${ep.tags.joinToString(" ")}"
            rawDocs.add(Triple("ep:${ep.id}", text, tokenizeBm25(HinglishNormalizer.expandForSemantic(text, personalAliases))))
        }
        liveDocs.forEach { (id, text, _) ->
            rawDocs.add(Triple("live:$id", text, tokenizeBm25(HinglishNormalizer.expandForSemantic(text, personalAliases))))
        }
        if (rawDocs.isEmpty()) return emptyList()

        // Compute IDF over current unified corpus for BM25
        val df = HashMap<String, Int>()
        var totalLen = 0
        for ((_, _, toks) in rawDocs) {
            totalLen += toks.size
            for (t in toks.distinct()) df[t] = (df[t] ?: 0) + 1
        }
        val avgDl = (totalLen.toDouble() / rawDocs.size).coerceAtLeast(1.0)
        val nDocs = rawDocs.size.toDouble()

        fun bm25(docTokens: List<String>): Double {
            if (docTokens.isEmpty() || qTokens.isEmpty()) return 0.0
            val tfMap = HashMap<String, Int>()
            for (t in docTokens) tfMap[t] = (tfMap[t] ?: 0) + 1
            val dl = docTokens.size.toDouble()
            val k1 = 1.4
            val b = 0.75
            var score = 0.0
            for (qt in qTokens) {
                val tf = tfMap[qt]?.toDouble() ?: continue
                val d = df[qt]?.toDouble() ?: 0.5
                val idf = ln((nDocs - d + 0.5) / (d + 0.5) + 1.0)
                score += idf * (tf * (k1 + 1.0)) / (tf + k1 * (1.0 - b + b * dl / avgDl))
            }
            return (score / (qTokens.size.coerceAtLeast(1) * 2.5)).coerceIn(0.0, 1.5)
        }

        val candidates = ArrayList<RagCandidate>(rawDocs.size)
        var cursor = 0

        for (card in kbCards) {
            val bm = bm25(rawDocs[cursor++].third)
            val svdSim = if (qSvd != null && card.svdVec != null) cosine(qSvd, card.svdVec).coerceAtLeast(0.0) else 0.0
            val miniSim = if (qMini != null && card.miniLmVec != null) cosine(qMini, card.miniLmVec).coerceAtLeast(0.0) else 0.0
            val score = if (qMini != null) {
                0.50 * miniSim + 0.25 * svdSim + 0.25 * bm
            } else {
                0.52 * svdSim + 0.48 * bm
            }
            candidates.add(RagCandidate("kb", card.id, card.hinglish, card.hinglish, card.en, score))
        }

        for (ep in episodes) {
            val bm = bm25(rawDocs[cursor++].third)
            val epSvd = svd?.embed(ep.text, personalAliases)
            val svdSim = if (qSvd != null && epSvd != null) cosine(qSvd, epSvd).coerceAtLeast(0.0) else 0.0
            val epMini = if (qMini != null) episodeVecCache.getOrPut(ep.id) { externalEmbedder.invoke(HinglishNormalizer.expandForSemantic(ep.text, personalAliases)) ?: FloatArray(0) } else null
            val miniSim = if (qMini != null && epMini != null && epMini.size == qMini.size) cosine(qMini, epMini).coerceAtLeast(0.0) else 0.0
            val ageDays = ((nowMillis - ep.createdAt) / 86_400_000.0).coerceAtLeast(0.0)
            val recency = 1.0 / (1.0 + ageDays / 30.0)
            val boost = (ep.salience * 0.08 + recency * 0.07).coerceAtMost(0.25)
            val score = (if (qMini != null) 0.48 * miniSim + 0.22 * svdSim + 0.30 * bm else 0.45 * svdSim + 0.55 * bm) + boost
            candidates.add(RagCandidate("episode", ep.id, ep.text, score = score))
        }

        for ((id, text, ts) in liveDocs) {
            val bm = bm25(rawDocs[cursor++].third)
            val liveSvd = svd?.embed(text, personalAliases)
            val svdSim = if (qSvd != null && liveSvd != null) cosine(qSvd, liveSvd).coerceAtLeast(0.0) else 0.0
            val liveMini = if (qMini != null) externalEmbedder.invoke(HinglishNormalizer.expandForSemantic(text, personalAliases)) else null
            val miniSim = if (qMini != null && liveMini != null && liveMini.size == qMini.size) cosine(qMini, liveMini).coerceAtLeast(0.0) else 0.0
            val recency = if (ts != null) 0.06 else 0.02
            val score = (if (qMini != null) 0.45 * miniSim + 0.20 * svdSim + 0.35 * bm else 0.42 * svdSim + 0.58 * bm) + recency
            candidates.add(RagCandidate("live", id, text, score = score))
        }

        val top = candidates.sortedByDescending { it.score }.take(topK)
        // Reinforce hit count on retrieved continual episodes
        top.filter { it.source == "episode" && it.score >= 0.35 }.forEach { hit ->
            episodes.firstOrNull { it.id == hit.id }?.let { it.hitCount++ }
        }
        return top
    }

    @Synchronized
    fun episodeCount(): Int = episodes.size

    @Synchronized
    fun exportStateJson(): String = MiniJson.stringify(
        mapOf(
            "aliases" to personalAliases,
            "episodes" to episodes.map {
                mapOf(
                    "id" to it.id, "text" to it.text, "kind" to it.kind,
                    "tags" to it.tags, "createdAt" to it.createdAt,
                    "salience" to it.salience, "hitCount" to it.hitCount,
                )
            },
        )
    )

    @Synchronized
    fun importStateJson(json: String) {
        if (json.isBlank()) return
        runCatching {
            val root = MiniJson.parse(json).asObj()
            personalAliases.clear()
            root["aliases"].asObj().forEach { (k, v) -> personalAliases[k] = v.asStr() }
            episodes.clear()
            episodeVecCache.clear()
            root["episodes"].asArr().forEach { raw ->
                val o = raw.asObj()
                episodes.add(
                    Episode(
                        id = o["id"].asStr(),
                        text = o["text"].asStr(),
                        kind = o["kind"].asStr("Fact"),
                        tags = o["tags"].asArr().map { it.asStr() },
                        createdAt = o["createdAt"].asLong(),
                        salience = o["salience"].asDbl(1.0),
                        hitCount = o["hitCount"].asInt(0),
                    )
                )
            }
        }
    }

    private fun tokenizeBm25(text: String): List<String> =
        text.split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length >= 2 }
}
