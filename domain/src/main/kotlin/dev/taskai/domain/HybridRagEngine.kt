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
        val offer: DialogueState.Offer? = null,
        val miniLmVec: FloatArray? = null,
        val svdVec: FloatArray? = null,
    )

    data class DialogueCard(
        val id: String,
        val mood: String,
        val tags: List<String>,
        val queries: List<String>,
        val variantsHi: List<String>,
        val variantsEn: List<String>,
        val offer: DialogueState.Offer? = null,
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

    private data class LiveDocKey(val id: String, val textHash: Int, val aliasEpoch: Int)
    private data class CachedDocVecs(val svdVec: FloatArray?, var miniVec: FloatArray? = null, var miniComputed: Boolean = false)
    private data class QueryCacheKey(val query: String, val aliasEpoch: Int)
    private data class CachedQueryVec(val expanded: String, val svdVec: FloatArray?, val miniVec: FloatArray?)

    private var kbCards: List<KbCard> = emptyList()
    private var dialogueCards: List<DialogueCard> = emptyList()
    private val episodes = ArrayList<Episode>()
    private val personalAliases = LinkedHashMap<String, String>()
    private var aliasEpoch: Int = 0
    private val episodeVecCache = HashMap<String, FloatArray>()
    private val episodeSvdCache = HashMap<String, FloatArray>()
    private val liveDocVecCache = object : LinkedHashMap<LiveDocKey, CachedDocVecs>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LiveDocKey, CachedDocVecs>?): Boolean = size > 320
    }
    private val queryVecCache = object : LinkedHashMap<QueryCacheKey, CachedQueryVec>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<QueryCacheKey, CachedQueryVec>?): Boolean = size > 8
    }

    private fun bumpAliasEpoch() {
        aliasEpoch++
        episodeVecCache.clear()
        episodeSvdCache.clear()
        liveDocVecCache.clear()
        queryVecCache.clear()
    }

    private fun getOrComputeQueryVec(query: String): CachedQueryVec {
        val key = QueryCacheKey(query, aliasEpoch)
        return queryVecCache.getOrPut(key) {
            val qExpanded = HinglishNormalizer.expandForSemantic(query, personalAliases)
            val qSvd = svd?.embed(query, personalAliases)
            val qMini = externalEmbedder?.invoke(qExpanded)
            CachedQueryVec(qExpanded, qSvd, qMini)
        }
    }

    @Synchronized
    fun loadKnowledgeBase(kbJson: String, miniLmBin: ByteArray? = null) {
        val arr = MiniJson.parse(kbJson).asArr()
        val miniVecs = decodeMiniLmMatrix(miniLmBin, arr.size)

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
                offer = parseOffer(o["offer"].asObj()),
                miniLmVec = mVec,
                svdVec = svd?.embed(searchDoc),
            )
        }
    }

    @Synchronized
    fun loadDialogueBank(dialogueJson: String, miniLmBin: ByteArray? = null) {
        val arr = MiniJson.parse(dialogueJson).asArr()
        val miniVecs = decodeMiniLmMatrix(miniLmBin, arr.size)
        dialogueCards = arr.mapIndexed { idx, raw ->
            val o = raw.asObj()
            val mood = o["mood"].asStr("CASUAL_BANTER")
            val tags = o["tags"].asArr().map { it.asStr() }
            val queries = o["queries"].asArr().map { it.asStr() }
            val vHi = o["variants_hi"].asArr().map { it.asStr() }.filter { it.isNotBlank() }
            val vEn = o["variants_en"].asArr().map { it.asStr() }.filter { it.isNotBlank() }
            val searchDoc = "$mood ${tags.joinToString(" ")} ${queries.joinToString(" ")} ${vEn.firstOrNull().orEmpty()} ${vHi.firstOrNull().orEmpty()}"
            DialogueCard(
                id = o["id"].asStr("dlg_$idx"),
                mood = mood,
                tags = tags,
                queries = queries,
                variantsHi = vHi,
                variantsEn = vEn,
                offer = parseOffer(o["offer"].asObj()),
                miniLmVec = miniVecs?.copyOfRange(idx * 384, (idx + 1) * 384),
                svdVec = svd?.embed(searchDoc),
            )
        }
    }

    private val dialogueStopwords = setOf(
        "yaar", "bhai", "bro", "dost", "aaj", "kal", "hai", "hain", "hoon", "hun", "ho",
        "raha", "rahi", "rahe", "ka", "ki", "ke", "ko", "se", "mein", "me", "bhi", "toh",
        "very", "bahut", "the", "is", "am", "are", "to", "in", "on", "for", "of", "my",
    )

    private val kbExpandedStopwords = setOf("friend", "buddy", "today", "tomorrow", "brother")

    @Synchronized
    fun retrieveDialogue(query: String, detectedMood: String): Pair<DialogueCard, Double>? {
        if (dialogueCards.isEmpty()) return null
        val normQuery = HinglishNormalizer.normalize(query)
        val cachedQ = getOrComputeQueryVec(query)
        val rawQTokens = tokenizeBm25(normQuery)
        val contentQTokens = rawQTokens.filter { it !in dialogueStopwords }.ifEmpty { rawQTokens }.toSet()
        val qSvd = cachedQ.svdVec
        val qMini = cachedQ.miniVec

        var best: Pair<DialogueCard, Double>? = null
        for (card in dialogueCards) {
            val normalizedQueries = card.queries.map { HinglishNormalizer.normalize(it) }
            val exactQueryHit = normalizedQueries.any { it == normQuery }
            val phraseTagHit = card.tags.any { tag ->
                val nt = HinglishNormalizer.normalize(tag)
                nt.contains(' ') && (normQuery == nt || normQuery.contains(nt))
            }
            val rawDocTokens = tokenizeBm25(
                HinglishNormalizer.normalize("${card.tags.joinToString(" ")} ${card.queries.joinToString(" ")}")
            )
            val contentDocTokens = rawDocTokens.filter { it !in dialogueStopwords }.ifEmpty { rawDocTokens }.toSet()
            val overlap = if (contentQTokens.isEmpty() || contentDocTokens.isEmpty()) 0.0
            else contentQTokens.count { it in contentDocTokens }.toDouble() / contentQTokens.size.coerceAtLeast(1)
            val svdSim = if (qSvd != null && card.svdVec != null) cosine(qSvd, card.svdVec).coerceAtLeast(0.0) else 0.0
            val miniSim = if (qMini != null && card.miniLmVec != null) cosine(qMini, card.miniLmVec).coerceAtLeast(0.0) else 0.0
            if (!exactQueryHit && !phraseTagHit && overlap == 0.0 && miniSim < 0.65) continue
            val moodBonus = if (card.mood == detectedMood && detectedMood != "NEUTRAL") 0.14 else 0.0
            val phraseBonus = when {
                exactQueryHit -> 0.50
                phraseTagHit -> 0.32
                else -> 0.0
            }
            val score = (if (qMini != null) 0.48 * miniSim + 0.24 * svdSim + 0.28 * overlap else 0.55 * svdSim + 0.45 * overlap) + moodBonus + phraseBonus
            if (best == null || score > best.second) best = card to score
        }
        return best
    }

    fun findKbCard(id: String): KbCard? = kbCards.firstOrNull { it.id == id }

    private fun decodeMiniLmMatrix(bin: ByteArray?, expectedCount: Int): FloatArray? {
        if (bin == null || expectedCount <= 0 || bin.size < expectedCount * 384 * 4) return null
        val all = FloatArray(bin.size / 4)
        ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(all)
        return all
    }

    private fun parseOffer(obj: Map<String, Any?>): DialogueState.Offer? {
        if (obj.isEmpty()) return null
        val kind = obj["kind"].asStr()
        val title = obj["title"].asStr()
        val mins = obj["minutes"].asInt()
        return if (kind.isNotBlank() && title.isNotBlank() && mins > 0) DialogueState.Offer(kind, title, mins) else null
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
            val k = short.trim().lowercase()
            val v = full.trim()
            if (personalAliases[k] != v) {
                personalAliases[k] = v
                bumpAliasEpoch()
            }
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
                episodeSvdCache.remove(victim.value.id)
                episodes.removeAt(victim.index)
            }
        }
    }

    @Synchronized
    fun removeEpisodeMatching(text: String): Int {
        val normTarget = HinglishNormalizer.normalize(text)
        if (normTarget.isBlank()) return 0
        val strippedTarget = HinglishNormalizer.normalize(
            text.replace(Regex("""(?i)^(?:name|goal|studying|location|favourite subject|dislikes|likes/prefers|profile|memory)\s*:\s*"""), "")
        )
        var removedCount = 0
        var aliasChanged = false
        val removedAliases = ArrayList<Episode>()
        val iter = episodes.iterator()
        while (iter.hasNext()) {
            val ep = iter.next()
            val normEp = HinglishNormalizer.normalize(ep.text)
            val strippedEp = HinglishNormalizer.normalize(
                ep.text.replace(Regex("""(?i)^(?:name|goal|studying|location|favourite subject|dislikes|likes/prefers|profile|memory)\s*:\s*"""), "")
            )
            val matches = normEp == normTarget ||
                (strippedTarget.length >= 3 && strippedEp == strippedTarget) ||
                (normTarget.length >= 6 && normEp.contains(normTarget)) ||
                (normEp.length >= 6 && normTarget.contains(normEp))
            if (matches) {
                iter.remove()
                episodeVecCache.remove(ep.id)
                episodeSvdCache.remove(ep.id)
                if (ep.kind == "Alias") removedAliases.add(ep)
                removedCount++
            }
        }
        val aliasIter = personalAliases.entries.iterator()
        while (aliasIter.hasNext()) {
            val (short, full) = aliasIter.next()
            val nShort = HinglishNormalizer.normalize(short)
            val nFull = HinglishNormalizer.normalize(full)
            val nPair = HinglishNormalizer.normalize("$short means $full")
            val hitByText = normTarget == nShort ||
                normTarget == nPair ||
                (nPair.length >= 6 && normTarget.contains(nPair)) ||
                (nFull.length >= 4 && normTarget == nFull) ||
                removedAliases.any { it.tags.any { tag -> tag.equals(short, ignoreCase = true) } || HinglishNormalizer.normalize(it.text) == nPair }
            if (hitByText) {
                aliasIter.remove()
                aliasChanged = true
            }
        }
        if (aliasChanged) {
            bumpAliasEpoch()
        }
        return removedCount
    }

    @Synchronized
    fun episodeTexts(): List<String> = episodes.map { it.text }

    /** Hybrid retrieval across static KB + saved user memories + learned episodes + live tasks/deadlines. */
    @Synchronized
    fun retrieve(
        query: String,
        liveDocs: List<Triple<String, String, Long?>> = emptyList(), // (id, text, timestamp)
        nowMillis: Long = System.currentTimeMillis(),
        topK: Int = 5,
    ): List<RagCandidate> {
        val cachedQ = getOrComputeQueryVec(query)
        val qExpanded = cachedQ.expanded
        val qTokens = tokenizeBm25(qExpanded)
        val qSvd = cachedQ.svdVec
        val qMini = cachedQ.miniVec

        val rawDocs = ArrayList<Triple<String, String, List<String>>>()
        val kbHeaderTokens = ArrayList<Set<String>>(kbCards.size)
        kbCards.forEach { card ->
            val header = "${card.topic} ${card.tags.joinToString(" ")} ${card.queries.joinToString(" ")}"
            kbHeaderTokens.add(tokenizeBm25(HinglishNormalizer.expandForSemantic(header)).toSet())
            val text = "$header ${card.en} ${card.hinglish}"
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

        val kbTerms = qTokens.filter { it !in dialogueStopwords && it !in kbExpandedStopwords }

        fun bm25(docTokens: List<String>, terms: List<String> = qTokens): Double {
            if (docTokens.isEmpty() || terms.isEmpty()) return 0.0
            val tfMap = HashMap<String, Int>()
            for (t in docTokens) tfMap[t] = (tfMap[t] ?: 0) + 1
            val dl = docTokens.size.toDouble()
            val k1 = 1.4
            val b = 0.75
            var score = 0.0
            for (qt in terms) {
                val tf = tfMap[qt]?.toDouble() ?: continue
                val d = df[qt]?.toDouble() ?: 0.5
                val idf = ln((nDocs - d + 0.5) / (d + 0.5) + 1.0)
                score += idf * (tf * (k1 + 1.0)) / (tf + k1 * (1.0 - b + b * dl / avgDl))
            }
            return (score / (terms.size.coerceAtLeast(1) * 2.5)).coerceIn(0.0, 1.5)
        }

        val candidates = ArrayList<RagCandidate>(rawDocs.size)
        var cursor = 0

        for ((kbIdx, card) in kbCards.withIndex()) {
            val bm = bm25(rawDocs[cursor++].third, kbTerms)
            val hasHeaderHit = kbTerms.any { it in kbHeaderTokens[kbIdx] }
            val svdSim = if (qSvd != null && card.svdVec != null) cosine(qSvd, card.svdVec).coerceAtLeast(0.0) else 0.0
            val miniSim = if (qMini != null && card.miniLmVec != null) cosine(qMini, card.miniLmVec).coerceAtLeast(0.0) else 0.0
            val rawScore = if (qMini != null) {
                0.50 * miniSim + 0.25 * svdSim + 0.25 * bm
            } else {
                0.52 * svdSim + 0.48 * bm
            }
            // Require topical overlap with card topic/tags/queries unless strong neural semantic similarity holds.
            val score = if ((!hasHeaderHit || bm == 0.0) && miniSim < 0.60 && svdSim < 0.60) rawScore * 0.25 else rawScore
            candidates.add(RagCandidate("kb", card.id, card.hinglish, card.hinglish, card.en, score))
        }

        // Stage 1: Fast BM25 + SVD scoring for episodes and liveDocs (using cached SVD vectors)
        class StageOneDoc(
            val isEpisode: Boolean,
            val ep: Episode?,
            val liveId: String?,
            val liveText: String?,
            val liveKey: LiveDocKey?,
            val liveEntry: CachedDocVecs?,
            val bm: Double,
            val svdSim: Double,
            val bonus: Double,
            val prelimScore: Double,
        )

        val stageOneDocs = ArrayList<StageOneDoc>(episodes.size + liveDocs.size)

        for (ep in episodes) {
            val bm = bm25(rawDocs[cursor++].third)
            val epSvd = if (svd != null) episodeSvdCache.getOrPut(ep.id) { svd.embed(ep.text, personalAliases) } else null
            val svdSim = if (qSvd != null && epSvd != null) cosine(qSvd, epSvd).coerceAtLeast(0.0) else 0.0
            val ageDays = ((nowMillis - ep.createdAt) / 86_400_000.0).coerceAtLeast(0.0)
            val recency = 1.0 / (1.0 + ageDays / 30.0)
            val boost = (ep.salience * 0.08 + recency * 0.07).coerceAtMost(0.25)
            val prelim = (0.45 * svdSim + 0.55 * bm) + boost
            stageOneDocs.add(StageOneDoc(true, ep, null, null, null, null, bm, svdSim, boost, prelim))
        }

        for ((id, text, ts) in liveDocs) {
            val bm = bm25(rawDocs[cursor++].third)
            val key = LiveDocKey(id, text.hashCode(), aliasEpoch)
            val cached = liveDocVecCache.getOrPut(key) {
                CachedDocVecs(svdVec = svd?.embed(text, personalAliases))
            }
            val liveSvd = cached.svdVec
            val svdSim = if (qSvd != null && liveSvd != null) cosine(qSvd, liveSvd).coerceAtLeast(0.0) else 0.0
            val recency = if (ts != null) 0.06 else 0.02
            val prelim = (0.42 * svdSim + 0.58 * bm) + recency
            stageOneDocs.add(StageOneDoc(false, null, id, text, key, cached, bm, svdSim, recency, prelim))
        }

        // Stage 2: Pre-filter top-12 BM25+SVD candidates before invoking any externalEmbedder
        val rerankSet: Set<StageOneDoc> = if (qMini != null && stageOneDocs.isNotEmpty()) {
            stageOneDocs.sortedByDescending { it.prelimScore }.take(12).toHashSet()
        } else {
            emptySet()
        }

        for (item in stageOneDocs) {
            val score = if (qMini != null && item in rerankSet) {
                val miniVec = if (item.isEpisode) {
                    val ep = requireNotNull(item.ep)
                    episodeVecCache.getOrPut(ep.id) {
                        externalEmbedder?.invoke(HinglishNormalizer.expandForSemantic(ep.text, personalAliases)) ?: FloatArray(0)
                    }
                } else {
                    val entry = requireNotNull(item.liveEntry)
                    if (!entry.miniComputed) {
                        entry.miniVec = externalEmbedder?.invoke(HinglishNormalizer.expandForSemantic(requireNotNull(item.liveText), personalAliases))
                        entry.miniComputed = true
                    }
                    entry.miniVec
                }
                val miniSim = if (miniVec != null && miniVec.size == qMini.size) cosine(qMini, miniVec).coerceAtLeast(0.0) else 0.0
                if (item.isEpisode) {
                    (0.48 * miniSim + 0.22 * item.svdSim + 0.30 * item.bm) + item.bonus
                } else {
                    (0.45 * miniSim + 0.20 * item.svdSim + 0.35 * item.bm) + item.bonus
                }
            } else if (qMini != null) {
                if (item.isEpisode) {
                    (0.22 * item.svdSim + 0.30 * item.bm) + item.bonus
                } else {
                    (0.20 * item.svdSim + 0.35 * item.bm) + item.bonus
                }
            } else {
                item.prelimScore
            }

            if (item.isEpisode) {
                val ep = requireNotNull(item.ep)
                candidates.add(RagCandidate("episode", ep.id, ep.text, score = score))
            } else {
                candidates.add(RagCandidate("live", requireNotNull(item.liveId), requireNotNull(item.liveText), score = score))
            }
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
            bumpAliasEpoch()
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
