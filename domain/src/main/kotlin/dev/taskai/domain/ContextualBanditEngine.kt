package dev.taskai.domain

import java.time.ZonedDateTime
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Engine 3: Pure-Kotlin Disjoint LinUCB Contextual Multi-Armed Bandit (< 0.1 ms per decision).
 * Learns user preference across mood & time contexts from implicit/explicit rewards in [-1.0, +1.0].
 */
class ContextualBanditEngine {
    enum class Arm {
        EMPATHY_FIRST,
        ACTION_NUDGE,
        MEMORY_CALLBACK,
        CHALLENGE_PUSH,
        BRIEF_COMPANION,
    }

    companion object {
        const val DIM = 10 // [bias, morning, afternoon, evening, lateNight, stressed, tired, frust, positive, engage]

        fun buildContext(
            now: ZonedDateTime,
            mood: String,
            engagementSignal: Double = 0.5,
        ): DoubleArray {
            val x = DoubleArray(DIM)
            x[0] = 1.0
            when (now.hour) {
                in 5..11 -> x[1] = 1.0
                in 12..16 -> x[2] = 1.0
                in 17..21 -> x[3] = 1.0
                else -> x[4] = 1.0
            }
            when (mood) {
                "STRESSED_ANXIOUS" -> x[5] = 1.0
                "TIRED_LOW" -> x[6] = 1.0
                "FRUSTRATED_STUCK" -> x[7] = 1.0
                "HAPPY_WIN", "CASUAL_BANTER" -> x[8] = 1.0
            }
            x[9] = engagementSignal.coerceIn(0.0, 1.0)
            return x
        }
    }

    private class ArmState {
        val a = DoubleArray(DIM * DIM) { idx -> if (idx / DIM == idx % DIM) 1.0 else 0.0 }
        val b = DoubleArray(DIM)
        var pulls: Int = 0
        var totalReward: Double = 0.0
    }

    private val arms = Array(Arm.entries.size) { ArmState() }
    var alpha: Double = 0.65
        private set
    private var lastArmOrdinal: Int? = null
    private var lastContext: DoubleArray? = null
    private var lastReason: String = ""
    var totalUpdates: Int = 0
        private set

    private val strongNegativeRx = Regex(
        """(?i)\b(?:chhota bol|short bol|lamba mat|don't lecture|stop nagging|abhi mood nahi|not in the mood|bekar advice|bakwas|ye nahi|galat advice|too long|annoying)\b"""
    )
    private val strongPositiveRx = Regex(
        """(?i)\b(?:sahi bola|ekdam sahi|mast advice|spot on|helpful tha|exactly|thank you|thanks|shukriya|good job|perfect)\b|👍"""
    )

    @Synchronized
    fun classifyFeedbackReward(rawQuery: String): Double? {
        val q = rawQuery.trim()
        if (q.isEmpty() || q.length > 140) return null
        if (strongNegativeRx.containsMatchIn(q)) return -1.0
        if (strongPositiveRx.containsMatchIn(q)) return 1.0
        return null
    }

    @Synchronized
    fun selectArm(
        now: ZonedDateTime,
        mood: String,
        engagementSignal: Double = 0.5,
    ): Arm {
        val x = buildContext(now, mood, engagementSignal)
        val dynamicAlpha = (alpha / (1.0 + ln(1.0 + totalUpdates * 0.05))).coerceIn(0.18, 0.75)

        var bestIdx = 0
        var bestUcb = Double.NEGATIVE_INFINITY
        for (i in arms.indices) {
            val state = arms[i]
            val theta = solveLinear(state.a, state.b)
            val aInvX = solveLinear(state.a, x)
            var exploit = 0.0
            var variance = 0.0
            for (j in 0 until DIM) {
                exploit += theta[j] * x[j]
                variance += x[j] * aInvX[j]
            }
            val ucb = exploit + dynamicAlpha * sqrt(variance.coerceAtLeast(0.0))
            if (ucb > bestUcb) {
                bestUcb = ucb
                bestIdx = i
            }
        }
        lastArmOrdinal = bestIdx
        lastContext = x
        return Arm.entries[bestIdx]
    }

    @Synchronized
    fun recordReward(reward: Double, reason: String = "feedback") {
        val armIdx = lastArmOrdinal ?: return
        val x = lastContext ?: return
        val r = reward.coerceIn(-1.0, 1.0)
        val state = arms[armIdx]
        for (row in 0 until DIM) {
            val rowOff = row * DIM
            for (col in 0 until DIM) {
                state.a[rowOff + col] += x[row] * x[col]
            }
            state.b[row] += r * x[row]
        }
        state.pulls++
        state.totalReward += r
        totalUpdates++
        lastReason = reason
        lastArmOrdinal = null
        lastContext = null
    }

    /** Settles pending un-rewarded decision cleanly with mild +0.4 continuation reward before choosing next arm. */
    @Synchronized
    fun settlePendingContinuationIfAny() {
        if (lastArmOrdinal != null) {
            recordReward(0.4, "continuation")
        }
    }

    @Synchronized
    fun preferredArmSummary(hinglish: Boolean): String {
        val ranked = Arm.entries.indices
            .map { idx -> Arm.entries[idx] to arms[idx] }
            .filter { it.second.pulls > 0 }
            .sortedByDescending { it.second.totalReward / it.second.pulls.coerceAtLeast(1) }
        if (ranked.isEmpty()) {
            return if (hinglish) "RL Bandit warm prior ready hai — aapke reactions se personalize ho raha hai."
            else "RL Bandit warm prior is ready and personalizing from your reactions."
        }
        val top = ranked.first()
        val avg = top.second.totalReward / top.second.pulls.coerceAtLeast(1)
        val label = when (top.first) {
            Arm.EMPATHY_FIRST -> "Empathy First"
            Arm.ACTION_NUDGE -> "Action Nudge"
            Arm.MEMORY_CALLBACK -> "Memory Callback"
            Arm.CHALLENGE_PUSH -> "Momentum Push"
            Arm.BRIEF_COMPANION -> "Crisp 1-Line Companion"
        }
        return if (hinglish) {
            "$label top preference seekhi hai (updates: $totalUpdates, avg reward: ${"%.2f".format(avg)})"
        } else {
            "Learned top style: $label ($totalUpdates RL updates, avg reward ${"%.2f".format(avg)})"
        }
    }

    @Synchronized
    fun loadPriorJson(json: String) {
        if (json.isBlank()) return
        runCatching {
            val root = MiniJson.parse(json).asObj()
            alpha = root["alpha"].asDbl(0.65).coerceIn(0.1, 1.5)
            val armsObj = root["arms"].asObj()
            for (arm in Arm.entries) {
                val entry = armsObj[arm.name]?.asObj() ?: continue
                val state = arms[arm.ordinal]
                val aArr = entry["A"].asArr()
                val bArr = entry["b"].asArr()
                if (aArr.size == DIM * DIM) {
                    for (i in 0 until DIM * DIM) state.a[i] = aArr[i].asDbl(state.a[i])
                }
                if (bArr.size == DIM) {
                    for (i in 0 until DIM) state.b[i] = bArr[i].asDbl(0.0)
                }
            }
        }
    }

    @Synchronized
    fun toJson(): String {
        val armsMap = LinkedHashMap<String, Any>()
        for (arm in Arm.entries) {
            val s = arms[arm.ordinal]
            armsMap[arm.name] = mapOf(
                "A" to s.a.toList(),
                "b" to s.b.toList(),
                "pulls" to s.pulls,
                "rew" to s.totalReward,
            )
        }
        return MiniJson.stringify(
            mapOf(
                "alpha" to alpha,
                "updates" to totalUpdates,
                "arms" to armsMap,
            )
        )
    }

    @Synchronized
    fun loadStateJson(json: String) {
        if (json.isBlank()) return
        runCatching {
            val root = MiniJson.parse(json).asObj()
            alpha = root["alpha"].asDbl(alpha)
            totalUpdates = root["updates"].asInt(0)
            val armsObj = root["arms"].asObj()
            for (arm in Arm.entries) {
                val entry = armsObj[arm.name]?.asObj() ?: continue
                val state = arms[arm.ordinal]
                val aArr = entry["A"].asArr()
                val bArr = entry["b"].asArr()
                if (aArr.size == DIM * DIM) {
                    for (i in 0 until DIM * DIM) state.a[i] = aArr[i].asDbl(state.a[i])
                }
                if (bArr.size == DIM) {
                    for (i in 0 until DIM) state.b[i] = bArr[i].asDbl(0.0)
                }
                state.pulls = entry["pulls"].asInt(0)
                state.totalReward = entry["rew"].asDbl(0.0)
            }
        }
    }

    /** Fast 10x10 Gaussian elimination with partial pivoting (~0.02 ms). */
    private fun solveLinear(aFlat: DoubleArray, rhs: DoubleArray): DoubleArray {
        val m = Array(DIM) { r ->
            DoubleArray(DIM + 1) { c -> if (c < DIM) aFlat[r * DIM + c] else rhs[r] }
        }
        for (col in 0 until DIM) {
            var pivot = col
            var maxAbs = kotlin.math.abs(m[col][col])
            for (r in col + 1 until DIM) {
                val v = kotlin.math.abs(m[r][col])
                if (v > maxAbs) {
                    maxAbs = v
                    pivot = r
                }
            }
            if (pivot != col) {
                val tmp = m[col]
                m[col] = m[pivot]
                m[pivot] = tmp
            }
            val diag = if (kotlin.math.abs(m[col][col]) < 1e-8) 1e-8 else m[col][col]
            for (c in col..DIM) m[col][c] /= diag
            for (r in 0 until DIM) {
                if (r == col) continue
                val factor = m[r][col]
                if (factor != 0.0) {
                    for (c in col..DIM) m[r][c] -= factor * m[col][c]
                }
            }
        }
        return DoubleArray(DIM) { r -> m[r][DIM] }
    }
}
