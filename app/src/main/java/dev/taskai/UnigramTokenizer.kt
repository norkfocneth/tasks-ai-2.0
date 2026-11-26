package dev.taskai

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

/**
 * Pure-Kotlin SentencePiece Unigram Viterbi tokenizer matching XLM-RoBERTa / Multilingual MiniLM.
 */
internal class UnigramTokenizer private constructor(
    private val vocabIds: HashMap<String, Int>,
    private val vocabScores: HashMap<String, Float>,
    private val unkId: Int = 3,
    private val bosId: Int = 0,
    private val eosId: Int = 2,
) {
    private val whitespace = Regex("""\s+""")

    fun encode(text: String, maxLen: Int = 128): LongArray {
        val words = text.trim().split(whitespace).filter { it.isNotEmpty() }
        val ids = ArrayList<Int>(minOf(maxLen, words.size * 3 + 4))
        ids.add(bosId)
        for (w in words) {
            val piece = "\u2581$w"
            viterbi(piece, ids)
            if (ids.size >= maxLen - 1) break
        }
        val capped = if (ids.size > maxLen - 1) ids.subList(0, maxLen - 1) else ids
        return LongArray(capped.size + 1) { idx ->
            if (idx < capped.size) capped[idx].toLong() else eosId.toLong()
        }
    }

    private fun viterbi(pieceStr: String, out: MutableList<Int>) {
        val n = pieceStr.length
        if (n == 0) return
        val bestScore = DoubleArray(n + 1) { -1e18 }
        val bestLen = IntArray(n + 1) { 1 }
        val bestId = IntArray(n + 1) { unkId }
        bestScore[0] = 0.0
        val maxPiece = 16

        for (i in 0 until n) {
            if (bestScore[i] <= -1e17) continue
            val limit = minOf(n, i + maxPiece)
            var matched = false
            for (j in i + 1..limit) {
                val sub = pieceStr.substring(i, j)
                val pid = vocabIds[sub]
                if (pid != null) {
                    matched = true
                    val cand = bestScore[i] + (vocabScores[sub] ?: -10.0f)
                    if (cand > bestScore[j]) {
                        bestScore[j] = cand
                        bestLen[j] = j - i
                        bestId[j] = pid
                    }
                }
            }
            if (!matched) {
                val cand = bestScore[i] - 10.0
                if (cand > bestScore[i + 1]) {
                    bestScore[i + 1] = cand
                    bestLen[i + 1] = 1
                    bestId[i + 1] = unkId
                }
            }
        }

        val reversed = ArrayList<Int>(n)
        var pos = n
        while (pos > 0) {
            reversed.add(bestId[pos])
            pos -= bestLen[pos]
        }
        var lastWasUnk = false
        for (k in reversed.size - 1 downTo 0) {
            val tid = reversed[k]
            if (tid == unkId && lastWasUnk) continue
            lastWasUnk = (tid == unkId)
            out.add(tid)
        }
    }

    companion object {
        fun load(tsvStream: InputStream): UnigramTokenizer {
            val ids = HashMap<String, Int>(262144)
            val scores = HashMap<String, Float>(262144)
            BufferedReader(InputStreamReader(tsvStream, Charsets.UTF_8), 65536).use { reader ->
                var idx = 0
                while (true) {
                    val line = reader.readLine() ?: break
                    val tab = line.lastIndexOf('\t')
                    if (tab > 0) {
                        val piece = line.substring(0, tab)
                        val score = line.substring(tab + 1).toFloatOrNull() ?: 0f
                        ids[piece] = idx
                        scores[piece] = score
                    }
                    idx++
                }
            }
            return UnigramTokenizer(ids, scores)
        }
    }
}
