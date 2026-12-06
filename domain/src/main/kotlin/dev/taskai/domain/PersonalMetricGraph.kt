package dev.taskai.domain

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Engine 1: Encrypted local 12-domain Personal Fact, Bio, Project Cursor & Time-Series Metric Graph.
 * Tracks weight, sleep, hydration, and study hours with trend deltas and 12 life domains.
 */
class PersonalMetricGraph {
    enum class Domain(val key: String, val label: String) {
        IDENTITY("identity", "Identity & Bio"),
        PROJECTS("projects", "Projects & Where I Left Off"),
        ACADEMICS("academics", "Academics & Exams"),
        ROUTINE("routine", "Daily Routine"),
        HEALTH("health", "Health & Recovery"),
        FITNESS("fitness", "Fitness & Metrics"),
        FAMILY("family", "Family & Friends"),
        PASSIONS("passions", "Interests & Passions"),
        CHILDHOOD("childhood", "Roots & Background"),
        RULES("rules", "Personal Rules"),
        PREFERENCES("preferences", "Preferences & Style"),
        CHALLENGES("challenges", "Blockers & Weak Areas"),
    }

    data class MetricSample(
        val metric: String,
        val value: Double,
        val unit: String,
        val timestamp: Long,
    )

    data class MetricLogResult(
        val sample: MetricSample,
        val previousValue: Double?,
        val delta: Double?,
        val reply: String,
        val followUpOffer: DialogueState.Offer? = null,
    )

    data class DomainFact(
        val domain: String,
        val text: String,
        val timestamp: Long,
    )

    private val metrics = LinkedHashMap<String, MutableList<MetricSample>>()
    private val domainFacts = LinkedHashMap<String, MutableList<DomainFact>>()
    var activeProjectName: String = ""
        private set
    var activeProjectCursor: String = ""
        private set
    var activeProjectUpdatedAt: Long = 0L
        private set

    private val weightRx = Regex(
        """(?i)(?:^|\b)(?:aaj\s+)?(?:my\s+|mera\s+)?(?:weight|wazan|vajan)(?:\s+is|\s+hai|\s+ho\s+gaya|:|=)?\s*(\d{2,3}(?:\.\d{1,2})?)\s*(?:kg|kgs|kilo)?\b|(\d{2,3}(?:\.\d{1,2})?)\s*(?:kg|kgs)\s+(?:weight|wazan)\b"""
    )
    private val sleepRx = Regex(
        """(?i)(?:^|\b)(?:aaj\s+|last\s+night\s+)?(?:sirf\s+|only\s+)?(?:slept|sleep|soya|soyi|neend(?:\s+hui)?)(?:\s+for|\s+approx)?\s*(\d{1,2}(?:\.\d{1,2})?)\s*(?:hours?|hrs?|ghante|ghanta)\b|(\d{1,2}(?:\.\d{1,2})?)\s*(?:hours?|hrs?|ghante)\s*(?:slept|soya|soyi|neend|sleep)\b"""
    )
    private val waterRx = Regex(
        """(?i)(?:drank|piya|paani|pani|water|hydrat\w*)(?:\s+about)?\s*(\d{1,2}(?:\.\d{1,2})?)\s*(?:litres?|liters?|l)\b|(\d{1,2}(?:\.\d{1,2})?)\s*(?:litres?|liters?|l)\s*(?:water|paani|pani)\b"""
    )
    private val studyRx = Regex(
        """(?i)(?:studied|study|padhai(?:\s+ki)?|coding(?:\s+kiya)?|coded)\s*(?:for\s+)?(\d{1,2}(?:\.\d{1,2})?)\s*(?:hours?|hrs?|ghante|ghanta)\b|(\d{1,2}(?:\.\d{1,2})?)\s*(?:hours?|hrs?|ghante)\s*(?:studied|padhai|coding)\b"""
    )
    private val projectCursorWithPrepRx = Regex(
        """(?i)project\s+([A-Za-z0-9_.-]{2,32})\s+(?:mein|me|in)\s+(?:abhi\s+)?(.{3,90}?)\s+(?:pe|par|at)\s+(?:chhoota|chhoda|ruka|stopped|paused|left\s+off)"""
    )
    private val projectCursorFallbackRx = Regex(
        """(?i)(?:stopped|left\s+off|paused)\s+(?:at|on)\s+(.{3,90})"""
    )

    @Synchronized
    fun observeAndExtractMetric(
        rawQuery: String,
        hinglish: Boolean,
        nameSuffix: String,
        nowMillis: Long,
    ): MetricLogResult? {
        val text = rawQuery.trim()
        if (text.isEmpty() || text.endsWith('?')) return null

        detectMetricSample(text, nowMillis)?.let { sample ->
            val list = metrics.getOrPut(sample.metric) { mutableListOf() }
            val previous = list.lastOrNull()?.value
            list.add(sample)
            if (list.size > 90) list.removeAt(0)

            val targetDomain = if (sample.metric == "study_hours") Domain.ACADEMICS else Domain.FITNESS
            recordDomainFact(targetDomain.key, "${sample.metric}: ${formatNum(sample.value)} ${sample.unit}", nowMillis)

            val delta = previous?.let { sample.value - it }
            val reply = buildMetricReply(sample, previous, delta, hinglish, nameSuffix)
            val offer = buildMetricOffer(sample, hinglish)
            return MetricLogResult(sample, previous, delta, reply, offer)
        }
        return null
    }

    @Synchronized
    fun observeMemoryNote(text: String, nowMillis: Long) {
        val clean = text.trim()
        if (clean.length < 3) return
        val domain = classifyDomain(clean)
        recordDomainFact(domain.key, clean.take(180), nowMillis)

        val m1 = projectCursorWithPrepRx.find(clean)
        if (m1 != null) {
            val proj = m1.groupValues[1].trim().ifBlank { activeProjectName.ifBlank { "Current Project" } }
            val step = m1.groupValues[2].trim().take(90)
            if (step.length >= 3) {
                activeProjectName = proj.take(40)
                activeProjectCursor = step
                activeProjectUpdatedAt = nowMillis
            }
            return
        }
        projectCursorFallbackRx.find(clean)?.let { m2 ->
            val step = m2.groupValues[1].trim().take(90)
            if (step.length >= 3) {
                activeProjectName = activeProjectName.ifBlank { "Current Project" }
                activeProjectCursor = step
                activeProjectUpdatedAt = nowMillis
            }
        }
    }

    @Synchronized
    fun latestMetric(metricName: String): MetricSample? = metrics[metricName]?.lastOrNull()

    @Synchronized
    fun history(metricName: String): List<MetricSample> = metrics[metricName]?.toList().orEmpty()

    @Synchronized
    fun domainCount(): Int = domainFacts.count { it.value.isNotEmpty() }

    @Synchronized
    fun buildMetricsAndVaultSummary(hinglish: Boolean, nowMillis: Long): String {
        val hasMetrics = metrics.any { it.value.isNotEmpty() }
        val hasDomains = domainCount() > 0
        if (!hasMetrics && !hasDomains && activeProjectCursor.isBlank()) {
            return if (hinglish) {
                "Abhi koi personal metric ya domain vault entry save nahi hai. Jaise hi tum 'Aaj weight 73.8 hai' ya '6.5 ghante soya' likhoge, main trends compare karne lagunga!"
            } else {
                "No personal metrics or vault trends logged yet. Try saying 'Weight is 73.8 kg' or 'Slept 7 hours' and I'll track changes offline."
            }
        }
        return buildString {
            append(if (hinglish) "Tumhara Local Metric & Vault Graph:" else "Your Local Metric & Vault Graph:")
            for ((name, list) in metrics) {
                val latest = list.lastOrNull() ?: continue
                val prev = if (list.size >= 2) list[list.size - 2] else null
                val deltaStr = prev?.let {
                    val d = latest.value - it.value
                    val sign = if (d >= 0) "+" else ""
                    " (${sign}${formatNum(d)} ${latest.unit} vs last)"
                }.orEmpty()
                append("\n• ${prettyMetricName(name)}: ${formatNum(latest.value)} ${latest.unit}$deltaStr (${list.size} logs)")
            }
            if (activeProjectCursor.isNotBlank()) {
                append("\n• Resume Cursor: $activeProjectName -> $activeProjectCursor")
            }
            val filledDomains = domainFacts.filterValues { it.isNotEmpty() }.keys
            if (filledDomains.isNotEmpty()) {
                append("\n• Active Vault Domains (${filledDomains.size}/12): ${filledDomains.take(6).joinToString(", ")}")
            }
        }
    }

    private fun detectMetricSample(text: String, nowMillis: Long): MetricSample? {
        weightRx.find(text)?.let { m ->
            val v = (m.groupValues[1].ifBlank { m.groupValues[2] }).toDoubleOrNull()
            if (v != null && v in 25.0..250.0) return MetricSample("weight", v, "kg", nowMillis)
        }
        sleepRx.find(text)?.let { m ->
            val v = (m.groupValues[1].ifBlank { m.groupValues[2] }).toDoubleOrNull()
            if (v != null && v in 0.5..20.0) return MetricSample("sleep", v, "hrs", nowMillis)
        }
        waterRx.find(text)?.let { m ->
            val v = (m.groupValues[1].ifBlank { m.groupValues[2] }).toDoubleOrNull()
            if (v != null && v in 0.2..12.0) return MetricSample("water", v, "L", nowMillis)
        }
        studyRx.find(text)?.let { m ->
            val v = (m.groupValues[1].ifBlank { m.groupValues[2] }).toDoubleOrNull()
            if (v != null && v in 0.2..20.0) return MetricSample("study_hours", v, "hrs", nowMillis)
        }
        return null
    }

    private fun buildMetricReply(
        sample: MetricSample,
        prev: Double?,
        delta: Double?,
        hinglish: Boolean,
        nameSuffix: String,
    ): String {
        val curStr = "${formatNum(sample.value)} ${sample.unit}"
        return when (sample.metric) {
            "weight" -> {
                if (delta != null && abs(delta) >= 0.05) {
                    val diffStr = formatNum(abs(delta))
                    when {
                        delta < 0 -> if (hinglish) {
                            "Note kar liya$nameSuffix! Aaj weight **$curStr** — pichhli entry se **$diffStr kg kam** hua hai, mast progress chal rahi hai! Shaam 6 baje walk reminder rakhun?"
                        } else {
                            "Logged$nameSuffix: weight is **$curStr** (**$diffStr kg down** from last log). Want an evening walk reminder?"
                        }
                        else -> if (hinglish) {
                            "Note kar liya$nameSuffix: weight **$curStr** (+$diffStr kg vs last). Steady rehna zaroori hai — kal ke liye walk/hydration reminder laga doon?"
                        } else {
                            "Logged$nameSuffix: weight **$curStr** (+$diffStr kg vs last log). Want me to set a walk reminder?"
                        }
                    }
                } else if (hinglish) {
                    "Note kar liya$nameSuffix! Baseline weight **$curStr** save ho gaya hai. Agli baar log karoge toh trend compare karke bataunga."
                } else {
                    "Saved baseline weight **$curStr**$nameSuffix. Next time you log it, I'll compare your trend."
                }
            }
            "sleep" -> {
                if (sample.value < 6.0) {
                    if (hinglish) "Note kar liya$nameSuffix: **$curStr** neend thodi kam rahi. Aaj pace light rakho — raat 11 PM wind-down reminder rakhun?"
                    else "Logged **$curStr** sleep$nameSuffix—that's a bit short. Keep today light; want an 11 PM wind-down reminder?"
                } else {
                    if (hinglish) "Badhiya$nameSuffix! **$curStr** solid sleep log ho gayi — aaj energy acchi rahegi."
                    else "Nice$nameSuffix! Logged **$curStr** sleep—solid recovery."
                }
            }
            "water" -> if (hinglish) "Hydration logged$nameSuffix: **$curStr** paani! Shaam ko ek aur glass yaad dila doon?" else "Hydration logged$nameSuffix: **$curStr** water."
            else -> if (hinglish) "Zabardast$nameSuffix! **$curStr** focused study/coding log ho gayi." else "Awesome$nameSuffix! Logged **$curStr** focused work."
        }
    }

    private fun buildMetricOffer(sample: MetricSample, hinglish: Boolean): DialogueState.Offer? = when (sample.metric) {
        "weight" -> DialogueState.Offer(SpokenReminder.kind, "Evening walk", 180)
        "sleep" -> if (sample.value < 6.0) DialogueState.Offer(SpokenReminder.kind, "Sleep wind-down", 120) else null
        "water" -> DialogueState.Offer(SpokenReminder.kind, "Drink water", 60)
        else -> null
    }

    private fun classifyDomain(text: String): Domain {
        val low = text.lowercase(Locale.ROOT)
        return when {
            low.startsWith("name:") || Regex("""\b(?:age|birthday|hostel|room|hometown|college)\b""").containsMatchIn(low) -> Domain.IDENTITY
            Regex("""\b(?:project|github|repo|app|code|chhoota|paused|stopped at)\b""").containsMatchIn(low) -> Domain.PROJECTS
            Regex("""\b(?:exam|viva|dbms|os|dsa|assignment|syllabus|degree|branch|marks|gate)\b""").containsMatchIn(low) -> Domain.ACADEMICS
            Regex("""\b(?:wake|sleep|uthta|sota|daily|routine|habit|medicine|2 pm)\b""").containsMatchIn(low) -> Domain.ROUTINE
            Regex("""\b(?:weight|wazan|gym|workout|run|walk|exercise)\b""").containsMatchIn(low) -> Domain.FITNESS
            Regex("""\b(?:water|paani|health|doctor|sick|fever|headache|medicine)\b""").containsMatchIn(low) -> Domain.HEALTH
            Regex("""\b(?:mom|dad|mummy|papa|brother|sister|family|friend|dost)\b""").containsMatchIn(low) -> Domain.FAMILY
            Regex("""\b(?:music|game|chess|cricket|hobby|passion|love|photography)\b""").containsMatchIn(low) -> Domain.PASSIONS
            Regex("""\b(?:childhood|bachpan|school|hometown)\b""").containsMatchIn(low) -> Domain.CHILDHOOD
            Regex("""\b(?:rule|never|always|principle|strictly)\b""").containsMatchIn(low) -> Domain.RULES
            Regex("""\b(?:tough|weak|hard|mushkil|distract|struggl\w*|challenge)\b""").containsMatchIn(low) -> Domain.CHALLENGES
            else -> Domain.PREFERENCES
        }
    }

    private fun recordDomainFact(domainKey: String, text: String, nowMillis: Long) {
        val list = domainFacts.getOrPut(domainKey) { mutableListOf() }
        if (list.any { it.text.equals(text, ignoreCase = true) }) return
        list.add(DomainFact(domainKey, text, nowMillis))
        if (list.size > 20) list.removeAt(0)
    }

    private fun prettyMetricName(k: String) = when (k) {
        "weight" -> "Weight"
        "sleep" -> "Sleep"
        "water" -> "Water"
        "study_hours" -> "Study Hours"
        else -> k.replaceFirstChar { it.uppercase(Locale.ROOT) }
    }

    private fun formatNum(v: Double): String {
        val rounded = (v * 100.0).roundToInt() / 100.0
        return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString()
    }

    @Synchronized
    fun toJson(): String {
        val mJson = metrics.mapValues { (_, list) ->
            list.map { s -> mapOf("v" to s.value, "u" to s.unit, "ts" to s.timestamp) }
        }
        val dJson = domainFacts.mapValues { (_, list) ->
            list.map { f -> mapOf("txt" to f.text, "ts" to f.timestamp) }
        }
        return MiniJson.stringify(
            mapOf(
                "metrics" to mJson,
                "domains" to dJson,
                "projName" to activeProjectName,
                "projCursor" to activeProjectCursor,
                "projTs" to activeProjectUpdatedAt,
            )
        )
    }

    @Synchronized
    fun loadJson(json: String) {
        if (json.isBlank()) return
        runCatching {
            val root = MiniJson.parse(json).asObj()
            activeProjectName = root["projName"].asStr("")
            activeProjectCursor = root["projCursor"].asStr("")
            activeProjectUpdatedAt = root["projTs"].asLong(0L)
            metrics.clear()
            root["metrics"].asObj().forEach { (k, rawList) ->
                val list = mutableListOf<MetricSample>()
                rawList.asArr().forEach { elem ->
                    val o = elem.asObj()
                    list.add(MetricSample(k, o["v"].asDbl(), o["u"].asStr(""), o["ts"].asLong()))
                }
                if (list.isNotEmpty()) metrics[k] = list
            }
            domainFacts.clear()
            root["domains"].asObj().forEach { (k, rawList) ->
                val list = mutableListOf<DomainFact>()
                rawList.asArr().forEach { elem ->
                    val o = elem.asObj()
                    list.add(DomainFact(k, o["txt"].asStr(""), o["ts"].asLong()))
                }
                if (list.isNotEmpty()) domainFacts[k] = list
            }
        }
    }
}
