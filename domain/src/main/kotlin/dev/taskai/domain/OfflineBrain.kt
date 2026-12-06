package dev.taskai.domain

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure-Kotlin offline AI brain combining ML intent classification, continual RAG,
 * automatic memory extraction, behavioral pattern learning, and style-grounded responses.
 */
class OfflineBrain(
    val classifier: OfflineIntentClassifier? = null,
    val rag: HybridRagEngine = HybridRagEngine(),
    val behavior: BehaviorPatternEngine = BehaviorPatternEngine(),
    val moodClassifier: OfflineIntentClassifier? = null,
    val dialogue: DialogueState = DialogueState(),
    val metrics: PersonalMetricGraph = PersonalMetricGraph(),
    val habitPredictor: HabitSequencePredictor = HabitSequencePredictor(),
    val bandit: ContextualBanditEngine = ContextualBanditEngine(),
) {
    data class LiveItem(
        val id: Long,
        val kind: String,
        val text: String,
        val due: Long?,
        val done: Boolean,
    )

    data class BrainResponse(
        val reply: String? = null,
        val plan: Plan? = null,
        val extraPlan: Plan? = null,
        val autoCommit: Boolean = false,
        val extractedMemories: List<MemoryExtractor.ExtractedFact> = emptyList(),
        val markDoneItem: LiveItem? = null,
        val openSheetCategory: String? = null,
        val meridiemDraft: String? = null,
        val handledIntent: String = "NO_ACTION",
        val detectedMood: String = "NEUTRAL",
        val openEndedFallback: Boolean = false,
    )

    private var lastUserMessage: String = ""
    private var lastPredictedIntent: String = "NO_ACTION"
    private var cachedUserName: String? = null
    private var cachedGoal: String? = null
    private val cachedDifficulties = LinkedHashSet<String>()

    fun forgetMemory(text: String, remainingLiveItems: List<String> = emptyList()) {
        cachedUserName = null
        cachedGoal = null
        cachedDifficulties.clear()
        rag.removeEpisodeMatching(text)
        val combinedNotes = (remainingLiveItems + rag.episodeTexts()).distinct()
        val syntheticItems = combinedNotes.mapIndexed { idx, note ->
            LiveItem(id = -(idx + 1L), kind = "Profile", text = note, due = null, done = false)
        }
        syncPersonalContext(emptyList(), syntheticItems)
    }

    @JvmName("forgetMemoryFromItems")
    fun forgetMemoryFromItems(text: String, remainingLiveItems: List<LiveItem>) {
        cachedUserName = null
        cachedGoal = null
        cachedDifficulties.clear()
        rag.removeEpisodeMatching(text)
        val extraEpisodeItems = rag.episodeTexts().mapIndexed { idx, note ->
            LiveItem(id = -(idx + 1000L), kind = "Profile", text = note, due = null, done = false)
        }
        syncPersonalContext(emptyList(), remainingLiveItems + extraEpisodeItems)
    }

    fun processChat(
        rawQuery: String,
        style: LocalStyle,
        liveItems: List<LiveItem>,
        installedAppLabels: List<Pair<String, String>> = emptyList(), // (label, packageName)
        now: ZonedDateTime = ZonedDateTime.now(),
    ): BrainResponse {
        val q = rawQuery.trim()
        if (q.isEmpty()) return BrainResponse(reply = "Bolo, kya help kar sakta hoon?")
        val nowMillis = now.toInstant().toEpochMilli()
        val aliases = rag.aliases()

        // 1. Continually observe message language, hour, and topics
        behavior.recordMessage(q, nowMillis, now.zone)
        val useHinglish = when (HinglishNormalizer.detectLanguage(q)) {
            "hi", "hinglish" -> true
            else -> behavior.preferredLanguage() == "hinglish" && q.length <= 16
        }

        // 2. Automatic continual memory & alias extraction + user context sync
        val memories = MemoryExtractor.extract(q, fromProfileSetup = false)
        memories.forEach { fact ->
            rag.learnEpisode(
                text = fact.note,
                kind = if (fact.aliasPair != null) "Alias" else "Fact",
                tags = fact.tags,
                nowMillis = nowMillis,
                salience = fact.salience,
                aliasPair = fact.aliasPair,
            )
            metrics.observeMemoryNote(fact.note, nowMillis)
        }
        syncPersonalContext(memories, liveItems)

        // 2b. Continual Contextual Bandit RL reward signal (delayed continuation or explicit feedback)
        val explicitReward = bandit.classifyFeedbackReward(q)
        if (explicitReward != null) {
            bandit.recordReward(explicitReward, if (explicitReward > 0) "explicit_pos" else "explicit_neg")
        } else {
            bandit.settlePendingContinuationIfAny()
        }

        val userName = cachedUserName ?: style.address.takeIf { it.isNotBlank() }
        val nameSuffix = userName?.let { ", $it" }.orEmpty()
        val doneToday = countCompletedToday(liveItems, now)
        val timeVibe = timeOfDayVibe(now, useHinglish)
        val progressLine = buildProgressLine(doneToday, useHinglish)

        // 3. Check affirmative/negative response to a previous actionable offer ("haan laga do", "no thanks")
        when (val decision = dialogue.evaluateOfferReply(q)) {
            is DialogueState.OfferDecision.Accepted -> {
                bandit.recordReward(1.0, "offer_accepted")
                val offer = decision.offer
                val due = nowMillis + offer.minutes * 60_000L
                val msg = if (useHinglish) {
                    "Done$nameSuffix! ${offer.minutes} min ke liye \"${offer.title}\" (${offer.kind.lowercase()}) ready hai — confirm kar do."
                } else {
                    "Got it$nameSuffix! Ready to set \"${offer.title}\" (${offer.kind.lowercase()}) in ${offer.minutes} min — review to confirm."
                }
                dialogue.setLastQuestion(null)
                dialogue.recordTurn("user", q, "ACCEPT_OFFER", "HAPPY_WIN", nowMillis)
                dialogue.recordTurn("assistant", msg, "ACCEPT_OFFER", "HAPPY_WIN", nowMillis)
                return BrainResponse(
                    reply = msg,
                    plan = Plan(offer.kind, offer.title, due),
                    extractedMemories = memories,
                    handledIntent = if (offer.kind == AlertsKindAlias) "SET_ALARM" else "SET_REMINDER",
                    detectedMood = "HAPPY_WIN",
                )
            }
            DialogueState.OfferDecision.Declined -> {
                bandit.recordReward(-0.6, "offer_declined")
                val msg = if (useHinglish) {
                    "Bilkul chill$nameSuffix, nahi laga raha. Jab mann ho tab bol dena!"
                } else {
                    "No worries$nameSuffix—skipped it. Just ping me whenever you're ready."
                }
                dialogue.setLastQuestion(null)
                dialogue.recordTurn("user", q, "DECLINE_OFFER", "NEUTRAL", nowMillis)
                dialogue.recordTurn("assistant", msg, "DECLINE_OFFER", "NEUTRAL", nowMillis)
                return BrainResponse(
                    reply = msg,
                    extractedMemories = memories,
                    handledIntent = "NO_ACTION",
                )
            }
            DialogueState.OfferDecision.Unrelated -> Unit
        }

        // 4. Multi-turn anaphora & topic tracking ("uske liye tips do" -> "... DBMS")
        val resolvedQuery = dialogue.resolveAnaphora(q)
        dialogue.observeTopic(q)

        // 5. Check for online user correction ("galat samjhe", "no I meant ...", "actually remind me")
        val correctionIntent = detectCorrectionFeedback(q)
        if (correctionIntent != null && lastUserMessage.isNotBlank()) {
            classifier?.learnCorrection(lastUserMessage, correctionIntent)
        }

        // 6. Preprocess natural Hinglish time idioms and predict command intent + emotional mood
        val timeNormalized = HinglishNormalizer.preprocessTimeIdiomsSafe(q)
        val prediction = classifier?.predict(q, aliases)
        val mlIntent = prediction?.intent ?: "NO_ACTION"
        val mlConf = prediction?.confidence ?: 0.0

        val moodPrediction = moodClassifier?.predict(resolvedQuery, aliases)
        val detectedMood = detectEffectiveMood(resolvedQuery, moodPrediction)
        val dateStr = now.toLocalDate().toString()
        dialogue.recordTurn("user", q, mlIntent, detectedMood, nowMillis)
        dialogue.recordDailyActivity(dateStr, detectedMood)
        habitPredictor.observeTurn(mlIntent, dialogue.activeTopic, nowMillis, now.zone)

        // 6a.3 Time-series metric logging ("Aaj weight 73.8 hai", "6.5 hours soya", "drank 2.5 L water")
        if (dialogue.activeSlotDraft == null) {
            metrics.observeAndExtractMetric(q, useHinglish, nameSuffix, nowMillis)?.let { logged ->
                logged.followUpOffer?.let { dialogue.offerAction(it) }
                bandit.recordReward(1.0, "metric_log")
                dialogue.recordTurn("assistant", logged.reply, "ASK_HABITS", "HAPPY_WIN", nowMillis)
                return BrainResponse(
                    reply = logged.reply,
                    extractedMemories = memories,
                    handledIntent = "ASK_HABITS",
                    detectedMood = "HAPPY_WIN",
                )
            }
        }

        // 6a.4 Verbal spoken-reminder completion ("done", "thank you", "ho gaya", "le li", "band karo")
        if (dialogue.activeSlotDraft == null && isReminderCompletionPhrase(q)) {
            findCompletableSpokenReminder(q, liveItems, nowMillis)?.let { matched ->
                bandit.recordReward(1.0, "spoken_completed")
                val cleanTitle = matched.text.substringBefore('\n')
                val msg = if (useHinglish) {
                    "Badhiya$nameSuffix! \"$cleanTitle\" done mark kar diya hai."
                } else {
                    "Great$nameSuffix! Marked \"$cleanTitle\" as done."
                }
                dialogue.recordTurn("assistant", msg, "COMPLETE_REMINDER", "HAPPY_WIN", nowMillis)
                return BrainResponse(
                    reply = msg,
                    extractedMemories = memories,
                    markDoneItem = matched,
                    handledIntent = "COMPLETE_REMINDER",
                    detectedMood = "HAPPY_WIN",
                )
            }
        }

        // 6a.5 Active multi-turn slot-filling (Subject -> Date -> Alarm Time -> Auto-Commit)
        if (dialogue.activeSlotDraft != null) {
            handleActiveSlotDraft(
                raw = q,
                timeNormalized = timeNormalized,
                useHinglish = useHinglish,
                nameSuffix = nameSuffix,
                memories = memories,
                detectedMood = detectedMood,
                mlIntent = mlIntent,
                mlConf = mlConf,
                now = now,
            )?.let { slotResponse ->
                dialogue.recordTurn("assistant", slotResponse.reply.orEmpty(), slotResponse.handledIntent, detectedMood, nowMillis)
                return slotResponse
            }
        }

        // 6b. Answer directly to AI's previous follow-up question when user gives a focused short reply
        val prevQuestion = dialogue.consumeLastQuestion()
        val nluCheck = normalizeEventTypos(timeNormalized)
        val hasNewScheduleExpr = Deadlines.kind(nluCheck) != null &&
            (hasExplicitClock(nluCheck) || extractDateIsoAndLabel(nluCheck, now).first != null)
        val allowFollowUp = prevQuestion.isNotEmpty() && memories.isEmpty() && !q.endsWith('?') &&
            !hasNewScheduleExpr &&
            !hasReminderCue(nluCheck) &&
            !hasForgetPreventionCue(nluCheck) &&
            !hasExplicitClock(nluCheck) && (
                mlIntent == "NO_ACTION" || (
                    mlIntent !in setOf("CANCEL_ALARM", "OPEN_APP", "SEARCH_IN_APP", "SET_ALARM") &&
                        !isWeeklySummaryQuery(q) && !isPlanningQuery(q) && !isExplicitHabitQuery(q) && !isExplicitMemoryRecall(q) &&
                        extractTaskTitle(q) == null
                    )
                )
        if (allowFollowUp) {
            CompositionalReplyEngine.respondToFollowUpAnswer(q, prevQuestion, useHinglish, userName, dialogue)?.let { followUp ->
                dialogue.recordTurn("assistant", followUp, "FOLLOW_UP", detectedMood, nowMillis)
                return BrainResponse(
                    reply = followUp,
                    extractedMemories = memories,
                    handledIntent = "NO_ACTION",
                    detectedMood = detectedMood,
                )
            }
        }

        // 6c. Weekly / Recent Daily Episode Timeline query
        if (isWeeklySummaryQuery(q)) {
            val summary = dialogue.weeklyEpisodesSummary(useHinglish)
            dialogue.recordTurn("assistant", summary, "ASK_HABITS", detectedMood, nowMillis)
            return BrainResponse(
                reply = summary,
                extractedMemories = memories,
                handledIntent = "ASK_HABITS",
                detectedMood = detectedMood,
            )
        }

        lastUserMessage = q
        lastPredictedIntent = mlIntent

        // 7. Explicit memory recall ("mere baare mein kya yaad hai", "what did I say about goal", etc.)
        if (mlIntent == "RECALL_MEMORY" && mlConf >= 0.42 || isExplicitMemoryRecall(q)) {
            val recallReply = answerMemoryRecall(resolvedQuery, liveItems, style, useHinglish, nowMillis)
            dialogue.recordTurn("assistant", recallReply, "RECALL_MEMORY", detectedMood, nowMillis)
            return BrainResponse(
                reply = recallReply,
                extractedMemories = memories,
                handledIntent = "RECALL_MEMORY",
                detectedMood = detectedMood,
            )
        }

        // 8. Behavioral Habit, Metric Graph, Sequence Prediction & LinUCB RL Introspection
        if (isMetricsOrInsightsQuery(q)) {
            val metricsPart = metrics.buildMetricsAndVaultSummary(useHinglish, nowMillis)
            val rlPart = bandit.preferredArmSummary(useHinglish)
            val predPart = habitPredictor.predictNext(liveItems, metrics, useHinglish, now, nameSuffix)?.headline
            val combined = listOfNotNull(metricsPart, predPart, "• RL Personalization: $rlPart").joinToString("\n\n")
            dialogue.recordTurn("assistant", combined, "ASK_HABITS", detectedMood, nowMillis)
            return BrainResponse(
                reply = combined,
                extractedMemories = memories,
                handledIntent = "ASK_HABITS",
                detectedMood = detectedMood,
            )
        }
        if ((mlIntent == "ASK_HABITS" && mlConf >= 0.45) || isExplicitHabitQuery(q)) {
            val report = behavior.buildHabitReport(useHinglish)
            val extraInsights = buildList {
                if (metrics.domainCount() > 0 || metrics.latestMetric("weight") != null || metrics.latestMetric("sleep") != null) {
                    add(metrics.buildMetricsAndVaultSummary(useHinglish, nowMillis))
                }
                add(bandit.preferredArmSummary(useHinglish))
            }.joinToString("\n\n")
            val combined = adaptLength(if (extraInsights.isNotBlank()) "$report\n\n$extraInsights" else report, style)
            dialogue.recordTurn("assistant", combined, "ASK_HABITS", detectedMood, nowMillis)
            return BrainResponse(
                reply = combined,
                extractedMemories = memories,
                handledIntent = "ASK_HABITS",
                detectedMood = detectedMood,
            )
        }

        // 9. Explicit "Remember ..." / "Yaad rakhna ..." command
        if (mlIntent == "SAVE_MEMORY" && mlConf >= 0.55 && memories.isNotEmpty()) {
            val savedSummary = memories.joinToString("; ") { it.note }
            val msg = if (useHinglish) "Yaad rakh liya$nameSuffix: $savedSummary" else "Got it$nameSuffix, I'll remember: $savedSummary"
            return BrainResponse(
                reply = msg,
                extractedMemories = memories,
                handledIntent = "SAVE_MEMORY",
            )
        }

        // 10. Natural Hinglish/English conversational task creation if strict Planner didn't catch it
        if (mlIntent == "ADD_TASK" && mlConf >= 0.60) {
            extractTaskTitle(q)?.let { title ->
                return BrainResponse(
                    reply = if (useHinglish) "Naya task review ke liye ready hai$nameSuffix." else "Review the proposed task.",
                    plan = Plan("Task", title),
                    extractedMemories = memories,
                    handledIntent = "ADD_TASK",
                )
            }
        }

        // 11. Planning / Schedule / Upcoming deadlines / Priority recommendation (with proactive memory callbacks)
        if ((mlIntent == "PLAN_SCHEDULE" && mlConf >= 0.48) || isPlanningQuery(q)) {
            val planReply = buildSmartScheduleReply(resolvedQuery, liveItems, style, useHinglish, now, nameSuffix)
            return BrainResponse(
                reply = planReply,
                extractedMemories = memories,
                handledIntent = "PLAN_SCHEDULE",
            )
        }

        // 12. Fuzzy App launch fallback for voice/typo requests ("watsapp kholo", "open spotyfi")
        if (mlIntent == "OPEN_APP" && mlConf >= 0.55 && installedAppLabels.isNotEmpty()) {
            val requested = AppNames.requestedApp(timeNormalized) ?: q
            val best = installedAppLabels
                .map { (label, pkg) -> label to AppNames.fuzzyRank(label, pkg, requested) }
                .filter { it.second <= 3 }
                .minByOrNull { it.second }
            if (best != null) {
                return BrainResponse(
                    reply = if (useHinglish) "${best.first} open karne ke liye ready hai$nameSuffix — confirm karo." else "Prepared to open ${best.first}. Review before continuing.",
                    plan = Plan("App", best.first),
                    extractedMemories = memories,
                    handledIntent = "OPEN_APP",
                )
            }
        }

        // 13. Smart multi-turn slot filling for vague Exams / Assignments / Alarms / Reminders (auto-commits when filled!)
        maybeStartSlotDraft(
            raw = q,
            timeNormalized = timeNormalized,
            useHinglish = useHinglish,
            nameSuffix = nameSuffix,
            memories = memories,
            detectedMood = detectedMood,
            mlIntent = mlIntent,
            mlConf = mlConf,
            now = now,
        )?.let { draftResponse ->
            dialogue.recordTurn("assistant", draftResponse.reply.orEmpty(), draftResponse.handledIntent, detectedMood, nowMillis)
            return draftResponse
        }

        // 13b. Keep TaskAI strictly personal (redirect unrelated world history / GK / live news queries)
        if (isWorldTriviaOrNewsQuery(q)) {
            val redirectReply = if (useHinglish) {
                "Main tumhara personal AI dost aur daily scheduler hoon$nameSuffix — history ya live news ke bajay tumhare alarms, exams, reminders aur daily kaam handle karta hoon. Koi kaam ya schedule set karein?"
            } else {
                "I focus strictly on your personal schedule, alarms, reminders, and goals$nameSuffix—not general history or news trivia. Want to set up a reminder or check today's plan?"
            }
            dialogue.recordTurn("assistant", redirectReply, "NO_ACTION", detectedMood, nowMillis)
            return BrainResponse(reply = redirectReply, extractedMemories = memories, handledIntent = "NO_ACTION", detectedMood = detectedMood)
        }

        // 14. Continual RAG Knowledge + Human-Like Dialogue Bank + Empathetic Micro-Composer (ZERO LLM!)
        val liveDocs = buildLiveRagDocs(liveItems, now.zone)
        val hits = rag.retrieve(resolvedQuery, liveDocs, nowMillis, topK = 5)
        val dialogueMatch = rag.retrieveDialogue(resolvedQuery, detectedMood)

        // Learn meaningful declarative statements into episodic store for future queries
        if (memories.isEmpty() && !q.endsWith('?') && q.split(' ').size >= 5 && mlIntent == "NO_ACTION") {
            rag.learnEpisode(q.take(240), "Episode", MemoryExtractor.keywordTags(q), nowMillis, salience = 0.75)
        }

        val (composed, isOpenEnded) = composeRagResponse(
            query = q,
            resolvedQuery = resolvedQuery,
            hits = hits,
            dialogueMatch = dialogueMatch,
            detectedMood = detectedMood,
            style = style,
            hinglish = useHinglish,
            justLearned = memories,
            userName = userName,
            nameSuffix = nameSuffix,
            timeVibe = timeVibe,
            progressLine = progressLine,
            doneToday = doneToday,
            now = now,
            liveItems = liveItems,
        )
        dialogue.recordTurn("assistant", composed, mlIntent, detectedMood, nowMillis)
        return BrainResponse(
            reply = composed,
            extractedMemories = memories,
            handledIntent = mlIntent,
            detectedMood = detectedMood,
            openEndedFallback = isOpenEnded,
        )
    }

    /**
     * Generates a contextual, human-like proactive check-in greeting for morning/exam prep,
     * post-exam reflection, late-night sleep care, or productivity streaks (at most once per day).
     */
    fun buildProactiveCheckIn(
        liveItems: List<LiveItem>,
        style: LocalStyle = LocalStyle(),
        now: ZonedDateTime = ZonedDateTime.now(),
        respectOncePerDay: Boolean = true,
    ): String? {
        syncPersonalContext(emptyList(), liveItems)
        val dateStr = now.toLocalDate().toString()
        if (respectOncePerDay && dialogue.lastProactiveDate == dateStr) return null

        val nowMs = now.toInstant().toEpochMilli()
        val hinglish = behavior.preferredLanguage() == "hinglish" ||
            liveItems.any { it.kind == "You" && HinglishNormalizer.detectLanguage(it.text) in setOf("hi", "hinglish") }
        val userName = cachedUserName ?: style.address.takeIf { it.isNotBlank() }
        val nameSuffix = userName?.let { ", $it" }.orEmpty()

        // 1. Overdue Exam / Hackathon finished recently -> ask how it went!
        val justFinished = liveItems.firstOrNull {
            !it.done && it.kind in setOf("Exam", "Hackathon") &&
                it.due != null && (nowMs - it.due) in 3_600_000L..50_400_000L
        }
        if (justFinished != null) {
            val title = justFinished.text.substringBefore('\n')
            dialogue.setLastQuestion("CHECKIN_OUTCOME")
            if (respectOncePerDay) dialogue.markProactiveShown(dateStr)
            return if (hinglish) {
                "Hey$nameSuffix! Kaisa gaya **$title**? Batana zaroor — done mark kar doon ya thoda chill kar rahe ho?"
            } else {
                "Hey$nameSuffix! How did **$title** go? Want me to mark it done or just take a breather?"
            }
        }

        // 2. Urgent exam / deadline coming up in 1..14 hours -> calm focused encouragement + sequence predictor check
        val urgentUpcoming = liveItems.filter {
            !it.done && it.kind in Deadlines.kinds && it.due != null && (it.due - nowMs) in 3_600_000L..50_400_000L
        }.minByOrNull { it.due!! }
        if (urgentUpcoming != null) {
            habitPredictor.predictNext(liveItems, metrics, hinglish, now, nameSuffix)?.let { pred ->
                if (pred.suggestedTitle != null && pred.headline.contains(urgentUpcoming.text.substringBefore('\n'), ignoreCase = true)) {
                    if (respectOncePerDay) dialogue.markProactiveShown(dateStr)
                    return pred.headline
                }
            }
            val title = urgentUpcoming.text.substringBefore('\n')
            dialogue.observeTopic(title)
            if (respectOncePerDay) dialogue.markProactiveShown(dateStr)
            val isTough = cachedDifficulties.any { d ->
                val dTags = MemoryExtractor.keywordTags(d).toSet()
                MemoryExtractor.keywordTags(title).any { it in dTags }
            }
            return if (hinglish) {
                val extra = if (isTough) " Yaad hai tumne bataya tha isme extra dhyan dena hai — panic bilkul mat karna." else ""
                "Hey$nameSuffix! Aaj **$title** hai.$extra Bas subah 15-20 min core points aur formulas revise kar lo, you've got this!"
            } else {
                val extra = if (isTough) " Since you flagged it as tough earlier, keep it simple and calm." else ""
                "Heads up$nameSuffix—**$title** is coming up today.$extra Spend 15 minutes skimming core concepts, you've got this!"
            }
        }

        // 3. Late-night care when user is awake between 23:00 and 03:30 and has upcoming work
        if (now.hour >= 23 || now.hour <= 3) {
            val pendingTomorrow = liveItems.firstOrNull { !it.done && it.due != null && (it.due - nowMs) in 14_400_000L..64_800_000L }
            if (pendingTomorrow != null) {
                if (respectOncePerDay) dialogue.markProactiveShown(dateStr)
                val title = pendingTomorrow.text.substringBefore('\n')
                return if (hinglish) {
                    "Raat ke ${now.hour} baj rahe hain$nameSuffix — aage **$title** bhi hai. Ab phone side rakh kar neend le lo, baaki subah fresh dekh lenge?"
                } else {
                    "It's getting late$nameSuffix and **$title** is waiting tomorrow. Call it a night and tackle the rest with a rested brain?"
                }
            }
        }

        // 4. Today productivity streak check
        val doneToday = countCompletedToday(liveItems, now)
        if (doneToday >= 3) {
            if (respectOncePerDay) dialogue.markProactiveShown(dateStr)
            return if (hinglish) {
                "Arre wah$nameSuffix! Aaj already **$doneToday kaam** complete kar liye — zabardast flow hai! Ek 10 min break zaroor lena."
            } else {
                "Nice momentum$nameSuffix! You already knocked out **$doneToday items** today—take a short 10-minute breather!"
            }
        }

        // 5. Multi-day topic continuity OR sequence predictor check-in
        habitPredictor.predictNext(liveItems, metrics, hinglish, now, nameSuffix)?.let { pred ->
            if (respectOncePerDay) dialogue.markProactiveShown(dateStr)
            if (pred.suggestedKind != null && pred.suggestedTitle != null && pred.suggestedMinutes != null) {
                dialogue.offerAction(DialogueState.Offer(pred.suggestedKind, pred.suggestedTitle, pred.suggestedMinutes))
            }
            return pred.headline
        }
        val prevDay = dialogue.previousDayEpisode(dateStr)
        if (prevDay != null) {
            if (respectOncePerDay) dialogue.markProactiveShown(dateStr)
            val prevTopic = prevDay.topics.last()
            dialogue.setLastQuestion("ASK_TOP_TASK")
            return if (hinglish) {
                "Good ${if (now.hour < 12) "morning" else "day"}$nameSuffix! Kal hum **$prevTopic** par lage hue the — aaj wahin se continue karein ya naya target pakdein?"
            } else {
                "Hey$nameSuffix! Yesterday we focused on **$prevTopic**—pick up where we left off or tackle something new today?"
            }
        }
        return null
    }

    private fun answerMemoryRecall(
        query: String,
        liveItems: List<LiveItem>,
        style: LocalStyle,
        hinglish: Boolean,
        nowMillis: Long,
    ): String {
        val memNotes = liveItems.filter {
            (it.kind == "Memory" || it.kind == "Profile") &&
                !it.text.contains("Focus complete", ignoreCase = true)
        }
        val genericRecall = HinglishNormalizer.normalize(query) in setOf(
            "what do you remember about me", "show my memories", "mere baare mein kya yaad hai",
            "show saved notes", "tell me everything you know about me", "tumhe mere baare mein kya kya yaad hai",
            "recall my saved profile notes", "meri purani baatein dikhao",
        )
        if (genericRecall) {
            val limit = if (style.length == "short") 4 else 8
            val combined = memNotes.map { it.text }.distinct().takeLast(limit)
            if (combined.isEmpty() && rag.episodeCount() == 0) {
                return if (hinglish) "Abhi mere paas koi saved memory nahi hai. Mujhse apna goal, study timing, ya koi baat share karo — main apne aap yaad rakh lunga!"
                else "I don't have any saved notes yet. Share your goals, routines, or say \"Remember …\" and I'll learn them."
            }
            return if (hinglish) {
                "Mujhe tumhare baare mein yeh baatein yaad hain:\n" + combined.joinToString("\n") { "• ${it.take(220)}" }
            } else {
                "Here is what I remember about you:\n" + combined.joinToString("\n") { "• ${it.take(220)}" }
            }
        }

        val memDocs = memNotes.map { Triple("mem:${it.id}", it.text, null as Long?) }
        val hits = rag.retrieve(query, memDocs, nowMillis, topK = 4)
            .filter { it.source == "episode" || it.source == "live" }
            .filter { it.score >= 0.18 }
        if (hits.isEmpty()) {
            return if (hinglish) "Is topic par mujhe abhi koi purani memory nahi mili. Tum mujhe abhi bata sakte ho, main yaad rakh lunga!"
            else "I couldn't find a saved memory matching that topic yet. Tell me now and I'll remember it!"
        }
        val lines = hits.take(if (style.length == "short") 2 else 4).joinToString("\n") { "• ${it.text.take(220)}" }
        return if (hinglish) "Yeh dekho mujhe iske baare mein kya yaad hai:\n$lines"
        else "Here's what I found in your memory:\n$lines"
    }

    private fun buildSmartScheduleReply(
        query: String,
        liveItems: List<LiveItem>,
        style: LocalStyle,
        hinglish: Boolean,
        now: ZonedDateTime,
        nameSuffix: String,
    ): String {
        val pending = liveItems.filter { !it.done && (it.kind in Deadlines.kinds || it.kind in setOf("Task", "Reminder", SpokenReminder.kind, AlertsKindAlias)) }
        if (pending.isEmpty()) {
            return if (hinglish) "Abhi tumhari list bilkul clear hai$nameSuffix! Koi pending deadline ya task nahi hai — aaj apni skill/DSA ya rest par focus kar sakte ho."
            else "Your schedule is clear right now$nameSuffix—no pending tasks or deadlines."
        }
        val plans = pending.map { it.id to Plan(it.kind, it.text.substringBefore('\n'), it.due) }
        val ranked = behavior.prioritizeItems(plans, now.toInstant().toEpochMilli(), now.zone)
        val (chrono, peaks) = behavior.chronotypeSummary()
        val limit = if (style.length == "short") 3 else 5
        val fmt = DateTimeFormatter.ofPattern("EEE, d MMM · h:mm a")
        val bullets = ranked.take(limit).mapIndexed { idx, r ->
            val dueStr = r.due?.let { Instant.ofEpochMilli(it).atZone(now.zone).format(fmt) } ?: "anytime"
            "${idx + 1}. [${r.kind}] ${r.title} ($dueStr — ${r.reason})"
        }.joinToString("\n")

        val memoryNudge = buildScheduleMemoryCallback(ranked.take(limit).map { it.title }, hinglish)
        val seqPred = habitPredictor.predictNext(liveItems, metrics, hinglish, now, nameSuffix)?.let { "\nNext: ${it.headline}" }.orEmpty()
        val peakText = formatHour12(peaks.firstOrNull() ?: 19)
        return if (hinglish) {
            "Tumhare $chrono pattern ke hisaab se$nameSuffix (peak focus ~ $peakText) aaj ki top priorities:\n$bullets\n\nTip: Sabse pehle #1 niptao, phir 10 min break lena.$memoryNudge$seqPred"
        } else {
            "Prioritized for your $chrono rhythm$nameSuffix (peak around $peakText):\n$bullets\n\nTip: Knock out #1 first while energy is high.$memoryNudge$seqPred"
        }
    }

    private fun composeRagResponse(
        query: String,
        resolvedQuery: String,
        hits: List<HybridRagEngine.RagCandidate>,
        dialogueMatch: Pair<HybridRagEngine.DialogueCard, Double>?,
        detectedMood: String,
        style: LocalStyle,
        hinglish: Boolean,
        justLearned: List<MemoryExtractor.ExtractedFact>,
        userName: String?,
        nameSuffix: String,
        timeVibe: String,
        progressLine: String,
        doneToday: Int,
        now: ZonedDateTime,
        liveItems: List<LiveItem> = emptyList(),
    ): Pair<String, Boolean> {
        val chosenArm = bandit.selectArm(
            now = now,
            mood = detectedMood,
            engagementSignal = (doneToday.coerceAtMost(4) * 0.15 + 0.35).coerceIn(0.2, 0.95),
        )
        val hasExplicitStudyHelpCue = query.contains('?') ||
            Regex("""(?i)\b(?:how|why|what|explain|revise|revision|difference|tips|suggest|guide|advice|kaise|kya|kyu|kyon|samjhao|batao|bata|mann nahi|procrastin|demotivat|focus|cram|pomodoro|bcnf|acid|tcp|udp|dfs|bfs|dijkstra|leetcode|viva)\b""")
                .containsMatchIn(query)
        val looksLikeSchedulingDeclaration = hasForgetPreventionCue(query) ||
            hasExplicitClock(HinglishNormalizer.preprocessTimeIdiomsSafe(query)) ||
            (Regex("""(?i)\b(?:kal|aaj|parso|tomorrow|today)\b""").containsMatchIn(query) &&
                Regex("""(?i)\b(?:hai|hoga|exam|exm|paper|papr|assignment|hackathon)\b""").containsMatchIn(query))
        val asksStudyOrAdvice = hasExplicitStudyHelpCue ||
            (!looksLikeSchedulingDeclaration &&
                Regex("""(?i)\b(?:dsa|dbms|os|cn|oops)\b""").containsMatchIn(query))
        val bestKb = if (asksStudyOrAdvice) hits.firstOrNull { it.source == "kb" && it.score >= 0.28 } else null
        val bestDlg = dialogueMatch?.takeIf { it.second >= 0.50 }
        val relevantMem = hits.firstOrNull {
            (it.source == "episode" || (it.source == "live" && (it.text.startsWith("Memory:") || it.text.startsWith("Profile:")))) &&
                it.score >= 0.34
        }

        val pickDialogue = when {
            bestDlg == null -> false
            bestKb == null -> true
            bestDlg.first.mood == "CASUAL_BANTER" && bestDlg.second >= bestKb.score + 0.05 -> true
            bestDlg.second >= bestKb.score + 0.14 -> true
            else -> false
        }

        var openEnded = false
        val core = if (pickDialogue && bestDlg != null) {
            val card = bestDlg.first
            dialogue.offerAction(card.offer)
            val variants = if (hinglish) card.variantsHi.ifEmpty { card.variantsEn } else card.variantsEn.ifEmpty { card.variantsHi }
            val chosen = dialogue.pickVariant(card.id, variants)
            formatDialogueTemplate(chosen, nameSuffix, timeVibe, progressLine)
        } else if (bestKb != null) {
            val cardOffer = rag.findKbCard(bestKb.id)?.offer
            dialogue.offerAction(cardOffer)
            val kbText = if (hinglish) bestKb.hinglishText ?: bestKb.text else bestKb.enText ?: bestKb.text
            val empathy = if (style.length != "short") moodEmpathyPrefix(detectedMood, hinglish) else ""
            val topicHint = if (resolvedQuery != query && dialogue.activeTopic.isNotBlank() && !kbText.contains(dialogue.activeTopic, true)) {
                if (hinglish) "${dialogue.activeTopic} ke liye: " else "For ${dialogue.activeTopic}: "
            } else ""
            "$empathy$topicHint$kbText"
        } else if (relevantMem != null) {
            openEnded = true
            if (hinglish) "Tumhare context se related yeh note mila$nameSuffix: ${relevantMem.text}"
            else "From your saved context$nameSuffix: ${relevantMem.text}"
        } else if (justLearned.isNotEmpty()) {
            val saved = justLearned.joinToString("; ") { it.note }
            if (hinglish) "Samajh gaya$nameSuffix! Maine yeh baat yaad rakh li hai: $saved."
            else "Got it$nameSuffix! I've remembered: $saved."
        } else {
            openEnded = true
            val (chrono, peaks) = behavior.chronotypeSummary()
            val (composedOpen, qIntent) = CompositionalReplyEngine.composeOpenFallback(
                query = query,
                hinglish = hinglish,
                mood = detectedMood,
                userName = userName,
                dialogue = dialogue,
                chronotype = chrono,
                peakHourLabel = formatHour12(peaks.first()),
                goal = cachedGoal,
                now = now,
                recentTopics = dialogue.topicHistory(),
                doneToday = doneToday,
                preferredSlang = style.preferredSlang,
            )
            dialogue.setLastQuestion(qIntent)
            composedOpen
        }

        val withMemory = if (!pickDialogue && bestKb != null && relevantMem != null && !style.effectiveShort && chosenArm != ContextualBanditEngine.Arm.BRIEF_COMPANION) {
            val prefix = if (hinglish) "\n\nTumhare saved context se: " else "\n\nRelated note from your memory: "
            core + prefix + relevantMem.text.take(140)
        } else if (!pickDialogue && bestKb != null && justLearned.isNotEmpty() && !style.effectiveShort && chosenArm != ContextualBanditEngine.Arm.BRIEF_COMPANION) {
            val prefix = if (hinglish) "\n\n(Yaad rakh liya: " else "\n\n(Remembered: "
            "$core$prefix${justLearned.first().note.take(100)})"
        } else if (chosenArm == ContextualBanditEngine.Arm.ACTION_NUDGE && !pickDialogue && bestKb == null && dialogue.pendingOffer == null) {
            val seq = habitPredictor.predictNext(liveItems, metrics, hinglish, now, nameSuffix)
            if (seq?.suggestedKind != null && seq.suggestedTitle != null && seq.suggestedMinutes != null) {
                dialogue.offerAction(DialogueState.Offer(seq.suggestedKind, seq.suggestedTitle, seq.suggestedMinutes))
                "$core\n${seq.headline}"
            } else core
        } else core

        val effectiveStyle = if (chosenArm == ContextualBanditEngine.Arm.BRIEF_COMPANION && !pickDialogue && bestKb == null) {
            style.copy(length = "short")
        } else style
        return adaptLength(mirrorUserCadence(withMemory, query), effectiveStyle) to openEnded
    }

    private fun adaptLength(text: String, style: LocalStyle): String {
        val maxLen = if (style.effectiveShort) 150 else 240
        if ((style.effectiveShort || style.length == "short") && text.length > maxLen) {
            val cut = text.indexOf('.', 75).takeIf { it in 75..maxLen } ?: maxLen
            return text.substring(0, cut).trimEnd() + "."
        }
        return text
    }

    private fun mirrorUserCadence(text: String, query: String): String {
        val qWords = query.trim().split(Regex("""\s+""")).count { it.isNotBlank() }
        if (qWords > 3 || text.length <= 240 || text.contains("\n1.") || text.contains("\n•")) return text
        val cut = text.indexOf('.', 90).takeIf { it in 90..220 } ?: return text
        return text.substring(0, cut + 1).trim()
    }

    private fun syncPersonalContext(memories: List<MemoryExtractor.ExtractedFact>, liveItems: List<LiveItem>) {
        memories.forEach { fact ->
            metrics.observeMemoryNote(fact.note, System.currentTimeMillis())
            when {
                fact.slotKey == "identity.name" ->
                    cachedUserName = fact.note.removePrefix("Name:").trim().takeIf { it.isNotBlank() }
                fact.slotKey == "goal.primary" ->
                    cachedGoal = fact.note.removePrefix("Goal:").trim().takeIf { it.isNotBlank() }
                fact.slotKey.startsWith("context.tough:") ->
                    cachedDifficulties.add(fact.note)
            }
        }
        for (item in liveItems) {
            if (item.kind != "Profile" && item.kind != "Memory") continue
            if (item.text.contains("Focus complete", ignoreCase = true)) continue
            val t = item.text.trim()
            if (cachedUserName == null) {
                Regex("""(?i)\bName\s*:\s*([A-Za-z][A-Za-z .'-]{1,28})""").find(t)?.groupValues?.getOrNull(1)?.let {
                    cachedUserName = it.trim()
                }
            }
            if (cachedGoal == null) {
                Regex("""(?i)\bGoal\s*:\s*(.{3,120})""").find(t)?.groupValues?.getOrNull(1)?.let {
                    cachedGoal = it.trim()
                }
            }
            if (Regex("""(?i)\b(?:tough|hard|difficult|weak|mushkil|challenges?|struggl\w*)\b""").containsMatchIn(t)) {
                cachedDifficulties.add(t.take(140))
            }
        }
    }

    private fun buildScheduleMemoryCallback(
        titles: List<String>,
        hinglish: Boolean,
    ): String {
        if (titles.isEmpty()) return ""
        for (diff in cachedDifficulties) {
            val diffWords = MemoryExtractor.keywordTags(diff).toSet()
            val match = titles.firstOrNull { title ->
                MemoryExtractor.keywordTags(title).any { it in diffWords }
            }
            if (match != null) {
                return if (hinglish) {
                    "\nNote: Yaad hai tumne bataya tha \"${diff.take(75)}\" — isliye **$match** ko aaj extra focus dena!"
                } else {
                    "\nFrom your notes: you flagged \"${diff.take(75)}\" — give **$match** a bit more breathing room today."
                }
            }
        }
        val goal = cachedGoal ?: return ""
        val goalWords = MemoryExtractor.keywordTags(goal).toSet()
        val goalMatch = titles.firstOrNull { title -> MemoryExtractor.keywordTags(title).any { it in goalWords } }
        return if (goalMatch != null) {
            if (hinglish) "\nGoal check: **$goalMatch** seedha tumhare target (${goal.take(60)}) se juda hai!"
            else "\nGoal link: **$goalMatch** moves you toward ${goal.take(60)}."
        } else ""
    }

    private fun detectEffectiveMood(resolvedQuery: String, pred: OfflineIntentClassifier.Prediction?): String {
        if (pred != null && pred.confidence >= 0.38) return pred.intent
        val n = HinglishNormalizer.normalize(resolvedQuery)
        return when {
            Regex("""\b(?:thak|neend|sleepy|exhausted|tired|burnout|low energy|demotivated|udas)\b""").containsMatchIn(n) -> "TIRED_LOW"
            Regex("""\b(?:tension|stress|ghabrahat|anxious|overwhelmed|panic|syllabus|dar)\b""").containsMatchIn(n) -> "STRESSED_ANXIOUS"
            Regex("""\b(?:bug|error|stuck|dimag kharab|frustrated|irritate|crash|reels|scroll)\b""").containsMatchIn(n) -> "FRUSTRATED_STUCK"
            Regex("""\b(?:chal gaya|fixed|cleared|happy|yay|awesome|maza aa|won|badhai|workout ho|khatam ho)\b""").containsMatchIn(n) -> "HAPPY_WIN"
            Regex("""\b(?:hi|hello|hey|kaise ho|kya haal|thanks|shukriya|chai|coffee|bore|good morning|good night|kaun ho)\b""").containsMatchIn(n) -> "CASUAL_BANTER"
            else -> "NEUTRAL"
        }
    }

    private fun formatDialogueTemplate(
        template: String,
        nameSuffix: String,
        timeVibe: String,
        progressLine: String,
    ): String = template
        .replace("{name_suffix}", nameSuffix)
        .replace("{time_vibe}", timeVibe)
        .replace("{progress_line}", progressLine)
        .replace(Regex(""" {2,}"""), " ")
        .trim()

    private fun moodEmpathyPrefix(mood: String, hinglish: Boolean): String = when (mood) {
        "STRESSED_ANXIOUS" -> if (hinglish) "Pehle ek gehri saans lo, ghabrao mat — " else "Take one slow breath first—no need to panic: "
        "TIRED_LOW" -> if (hinglish) "Thoda gentle pace rakhte hain — " else "Keep the pace gentle right now— "
        "FRUSTRATED_STUCK" -> if (hinglish) "Samajh sakta hoon frustration — " else "I hear the frustration— "
        "HAPPY_WIN" -> if (hinglish) "Kya baat hai! " else "Awesome energy! "
        else -> ""
    }

    private fun countCompletedToday(liveItems: List<LiveItem>, now: ZonedDateTime): Int {
        val today = now.toLocalDate()
        return liveItems.count { item ->
            item.done &&
                item.kind !in setOf("You", "Assistant", "Memory", "Profile") &&
                (item.due == null || Instant.ofEpochMilli(item.due).atZone(now.zone).toLocalDate() == today)
        }
    }

    private fun buildProgressLine(doneToday: Int, hinglish: Boolean): String {
        if (doneToday <= 0) return ""
        return if (hinglish) "Aaj $doneToday kaam already done kar chuke ho! "
        else "You've already knocked out $doneToday item(s) today! "
    }

    private fun timeOfDayVibe(now: ZonedDateTime, hinglish: Boolean): String = when (now.hour) {
        in 5..11 -> if (hinglish) "aaj subah" else "this morning"
        in 12..16 -> if (hinglish) "aaj dophar" else "this afternoon"
        in 17..20 -> if (hinglish) "aaj shaam" else "this evening"
        else -> if (hinglish) "is late-night hour mein" else "tonight"
    }

    private fun buildLiveRagDocs(items: List<LiveItem>, zone: ZoneId): List<Triple<String, String, Long?>> {
        val fmt = DateTimeFormatter.ofPattern("d MMM h:mm a")
        return items.filter {
            it.kind !in setOf("You", "Assistant", SpokenReminder.kind, AlertsKindAlias) &&
                !it.text.contains("Focus complete", ignoreCase = true)
        }.takeLast(60).map { item ->
            val dueTxt = item.due?.let { " due " + Instant.ofEpochMilli(it).atZone(zone).format(fmt) }.orEmpty()
            val status = if (item.done) " [completed]" else ""
            Triple("${item.kind}:${item.id}", "${item.kind}: ${item.text}$dueTxt$status", item.due)
        }
    }

    private fun detectCorrectionFeedback(q: String): String? {
        val norm = HinglishNormalizer.normalize(q)
        if (!Regex("""\b(?:galat|wrong|nahi mera matlab|no i meant|actually|not that)\b""").containsMatchIn(norm)) return null
        return when {
            Regex("""\balarm\b""").containsMatchIn(norm) -> "SET_ALARM"
            Regex("""\b(?:remind|reminder|yaad dila)\b""").containsMatchIn(norm) -> "SET_REMINDER"
            Regex("""\b(?:task|todo)\b""").containsMatchIn(norm) -> "ADD_TASK"
            Regex("""\b(?:remember|memory|yaad rakh)\b""").containsMatchIn(norm) -> "SAVE_MEMORY"
            else -> "NO_ACTION"
        }
    }

    private fun isExplicitMemoryRecall(q: String): Boolean =
        Regex("""(?i)\b(?:remember about|my memories|mere baare mein kya yaad|kya yaad hai|maine kya bataya|show saved notes|what did i say about|recall my)\b""")
            .containsMatchIn(q)

    private fun isExplicitHabitQuery(q: String): Boolean =
        Regex("""(?i)\b(?:working style|meri habits|my habits|aadatein|what patterns|learned about me|kab productive|most productive|snooze pattern|kaam karne ka tareeka|behavior pattern)\b""")
            .containsMatchIn(q)

    private fun isMetricsOrInsightsQuery(q: String): Boolean =
        Regex("""(?i)\b(?:task\s*ai kya seekha|task\s*ai insights|kya seekha hai mere baare mein|my insights|jarvis kya seekha|jarvis insights|my metrics|show my metrics|weight history|weight trend|sleep trend|water trend|mere metrics)\b""")
            .containsMatchIn(q)

    private fun isWeeklySummaryQuery(q: String): Boolean =
        Regex("""(?i)\b(?:pichhle hafte|pichhle dino|weekly summary|what did i do this week|recent days|daily timeline|mera summary)\b""")
            .containsMatchIn(q)

    private fun isPlanningQuery(q: String): Boolean =
        Regex("""(?i)\b(?:plan my day|plan my study|what should i do next|aaj kya karu|prioritize|upcoming deadlines|pending tasks|sabse zaroori kaam)\b""")
            .containsMatchIn(q)

    private fun isWorldTriviaOrNewsQuery(q: String): Boolean =
        Regex("""(?i)\b(?:who invented|who was the first|prime minister|president of|capital of|world war|mughal|history of|ancient india|latest news|breaking news|cricket score|ipl score|stock market price|gdp of)\b""")
            .containsMatchIn(q)

    private fun maybeStartSlotDraft(
        raw: String,
        timeNormalized: String,
        useHinglish: Boolean,
        nameSuffix: String,
        memories: List<MemoryExtractor.ExtractedFact>,
        detectedMood: String,
        mlIntent: String,
        mlConf: Double,
        now: ZonedDateTime,
    ): BrainResponse? {
        val trimmed = raw.trim()
        if (trimmed.endsWith('?') || isPlanningQuery(trimmed) || isExplicitHabitQuery(trimmed) || isWeeklySummaryQuery(trimmed)) {
            return null
        }

        val nluText = normalizeEventTypos(timeNormalized)

        // First: handle complete natural Hinglish reminder/alarm sentences directly
        // e.g. "remind karna aaj raat me 11 baje ki kal Mera oops ka exam hai"
        tryResolveNaturalHinglishReminderOrAlarm(trimmed, nluText, useHinglish, nameSuffix, memories, detectedMood, now)?.let {
            return it
        }

        val deadlineKind = Deadlines.kind(nluText)
        if (deadlineKind != null) {
            // Do not hijack structured multi-line datesheets or pipe-delimited schedules
            val hasClock = hasExplicitClock(nluText)
            val hasNumericDate = Regex("""\b\d{1,2}[./-]\d{1,2}[./-]\d{4}\b|\b\d{4}-\d{1,2}-\d{1,2}\b""").containsMatchIn(nluText)
            if (hasClock && hasNumericDate && nluText.contains('|')) return null

            val (dateIso, dayLabel) = extractDateIsoAndLabel(nluText, now)
            val venue = extractEventVenue(nluText)
            val subject = extractCleanEventSubject(nluText, deadlineKind)
            if (subject.isBlank()) {
                val dayPhrase = dayLabel ?: if (useHinglish) "kal" else "soon"
                val draft = DialogueState.SlotDraft(
                    intentKind = deadlineKind,
                    dateIso = dateIso,
                    dayLabel = dayPhrase,
                    awaitingSlot = "SUBJECT",
                    venue = venue,
                )
                dialogue.updateSlotDraft(draft)
                val msg = if (useHinglish) {
                    "All the best$nameSuffix! $dayPhrase kis **subject** ka ${deadlineKind.lowercase()} hai?"
                } else {
                    "Got it$nameSuffix! Which **subject** is your $dayPhrase ${deadlineKind.lowercase()} for?"
                }
                return BrainResponse(
                    reply = msg,
                    extractedMemories = memories,
                    handledIntent = "ADD_DEADLINE",
                    detectedMood = detectedMood,
                )
            }
            if (hasClock && dateIso != null) {
                val parsedClock = parseFlexibleTime(nluText, now) ?: parseDeadlineBareBaje(nluText)
                if (parsedClock != null) {
                    val draft = DialogueState.SlotDraft(
                        intentKind = deadlineKind,
                        subject = subject,
                        dateIso = dateIso,
                        dayLabel = dayLabel ?: dateIso,
                        hour24 = parsedClock.first,
                        minute = parsedClock.second,
                        awaitingSlot = "TIME",
                        venue = venue,
                    )
                    return finalizeSlotDraft(draft, useHinglish, nameSuffix, memories, detectedMood, now)
                }
            }
            if (!hasClock && dateIso != null) {
                val dayPhrase = dayLabel ?: dateIso
                val draft = DialogueState.SlotDraft(
                    intentKind = deadlineKind,
                    subject = subject,
                    dateIso = dateIso,
                    dayLabel = dayPhrase,
                    awaitingSlot = "TIME",
                    venue = venue,
                )
                dialogue.updateSlotDraft(draft)
                val msg = if (useHinglish) {
                    "Note kar raha hoon$nameSuffix — **$subject ${deadlineKind.lowercase()}** ($dayPhrase). Kitne baje ka alarm ya reminder lagana hai? (jaise 'subah 7 baje' ya 'nahi')"
                } else {
                    "Got it$nameSuffix — **$subject ${deadlineKind.lowercase()}** ($dayPhrase). What time should I set an alarm or reminder? (e.g. '7 AM' or 'no')"
                }
                return BrainResponse(
                    reply = msg,
                    extractedMemories = memories,
                    handledIntent = "ADD_DEADLINE",
                    detectedMood = detectedMood,
                )
            }
        }

        // Vague Alarm request without clock ("alarm set karna hai", "kal alarm laga do")
        val wantsAlarm = Regex("""(?i)\b(?:alarm|utha\s+d|wake\s+me)\b""").containsMatchIn(nluText)
        if (wantsAlarm && !hasExplicitClock(nluText)) {
            val (dateIso, dayLabel) = extractDateIsoAndLabel(nluText, now)
            val draft = DialogueState.SlotDraft(
                intentKind = DeviceCommands.scheduledAlarm,
                subject = "Task AI alarm",
                dateIso = dateIso,
                dayLabel = dayLabel,
                awaitingSlot = "TIME",
            )
            dialogue.updateSlotDraft(draft)
            val msg = if (useHinglish) {
                "Zaroor$nameSuffix! Kitne baje ka alarm lagana hai? (jaise 'subah 6:30 baje' ya '7 AM')"
            } else {
                "Sure$nameSuffix! What time should I set the alarm for? (e.g. '6:30 AM')"
            }
            return BrainResponse(
                reply = msg,
                extractedMemories = memories,
                handledIntent = "SET_ALARM",
                detectedMood = detectedMood,
            )
        }

        // Guarded bare <time> <task> / <task> <time> errands and daily recurring reminders
        if (deadlineKind == null && !wantsAlarm) {
            tryResolveBareOrDailyReminder(nluText, useHinglish, nameSuffix, memories, detectedMood, now)?.let {
                return it
            }
        }

        // Vague Reminder request without explicit clock
        if (hasReminderCue(nluText) && !hasExplicitClock(nluText)) {
            val (dateIso, dayLabel) = extractDateIsoAndLabel(nluText, now)
            val cleanSubj = extractReminderSubject(nluText).takeUnless {
                it.lowercase(Locale.ROOT) in setOf("study", "ek", "kuch", "set", "karna", "krna", "kar", "karo", "do", "lagana", "rakhna", "hai", "reminder", "remind", "me", "mujhe")
            }
            val draft = DialogueState.SlotDraft(
                intentKind = SpokenReminder.kind,
                subject = cleanSubj,
                dateIso = dateIso,
                dayLabel = dayLabel,
                awaitingSlot = if (cleanSubj.isNullOrBlank()) "SUBJECT" else "TIME",
            )
            dialogue.updateSlotDraft(draft)
            val bestHour = formatHour12(behavior.suggestBestHour(SpokenReminder.kind))
            val msg = if (cleanSubj.isNullOrBlank()) {
                if (useHinglish) "Kis cheez ke baare mein aur kitne baje yaad dilana hai$nameSuffix? (jaise 'kal OOPS ka exam — aaj raat 11 baje')"
                else "What should I remind you about and at what time$nameSuffix?"
            } else {
                if (useHinglish) "Theek hai$nameSuffix — **$cleanSubj**. Kitne baje yaad dilaun? ($bestHour best rahega)"
                else "Got it$nameSuffix — **$cleanSubj**. What time should I remind you? ($bestHour works well)"
            }
            return BrainResponse(
                reply = msg,
                extractedMemories = memories,
                handledIntent = "SET_REMINDER",
                detectedMood = detectedMood,
            )
        }

        return null
    }

    private fun tryResolveNaturalHinglishReminderOrAlarm(
        raw: String,
        timeNormalized: String,
        useHinglish: Boolean,
        nameSuffix: String,
        memories: List<MemoryExtractor.ExtractedFact>,
        detectedMood: String,
        now: ZonedDateTime,
    ): BrainResponse? {
        val hasExplicitRem = hasExplicitReminderCommandCue(timeNormalized)
        val hasForgetCue = hasForgetPreventionCue(timeNormalized)
        val hasRemCue = hasExplicitRem || hasForgetCue
        val hasAlarmCue = Regex("""(?i)\b(?:alarm|utha\s+d|wake\s+me)\b""").containsMatchIn(timeNormalized)
        if (!hasRemCue && !hasAlarmCue) return null

        val match = findDateAndTimeMatch(timeNormalized, now) ?: return null
        val targetZdt = match.target
        if (!targetZdt.isAfter(now)) return null

        val isDaily = dailyCue.containsMatchIn(timeNormalized)
        val normClean = if (isDaily) dailyCue.replace(timeNormalized, " ").replace(Regex("""\s+"""), " ").trim() else timeNormalized

        // Split payload cleanly after "ki" / "that" / matched time, or strip cue + time tokens
        val afterTime = normClean.substring(minOf(normClean.length, match.endCharIdx)).trim()
        val afterKi = Regex("""(?i)^[,:-]?\s*(?:ki|that|about|for|to|ke liye)\s+(.+)$""").find(afterTime)?.groupValues?.getOrNull(1)
        val remainderAfterTime = afterKi ?: afterTime
            .replace(Regex("""(?i)^[,:-]?\s*(?:remind\s+(?:me|karna|krna|kar\s+do|karo|de|dena)?|yaad\s+dila(?:na|\s+do|\s+dena)?)\b"""), "")
            .trim()

        val deadlineKind = Deadlines.kind(normClean)
        if (deadlineKind != null && !hasAlarmCue) {
            val remainderDate = extractDateIsoAndLabel(remainderAfterTime, now).first
            val matchDateStr = targetZdt.toLocalDate().toString()
            val hasSeparateReminderSchedule = hasExplicitRem && remainderDate != null && remainderDate != matchDateStr
            if (!hasSeparateReminderSchedule) {
                // Same/shared clause deadline (e.g. "kal me karna bhul naa rha 10 baje ki kal Mera paper os exam hai")
                // -> let the Deadlines.kind block create Voice alarm + Deadline tracker cleanly.
                return null
            }
        }

        val eventSeed = if (afterKi != null) {
            afterKi
        } else {
            var base = normClean.replace(match.matchedSubstring, " ")
            if (match.separatedDayPrefix != null) {
                base = base.replaceFirst(Regex("""(?i)\b${Regex.escape(match.separatedDayPrefix)}\b"""), " ")
            }
            base
        }

        val eventDeadlineKind = Deadlines.kind(eventSeed)
        val rawTitle = if (eventDeadlineKind != null && !hasAlarmCue) {
            val cleanSubj = extractCleanEventSubject(eventSeed, eventDeadlineKind)
            if (cleanSubj.isNotBlank()) {
                if (cleanSubj.contains(eventDeadlineKind, ignoreCase = true)) cleanSubj else "$cleanSubj $eventDeadlineKind"
            } else {
                eventDeadlineKind
            }
        } else {
            eventSeed
                .replace(Regex("""(?i)\b(?:please|mujhe|mere ko|remind\s+(?:me|karna|krna|kar\s+do|karo|de|dena)?|set\s+(?:a\s+|an?\s+)?reminder|reminder\s+(?:set\s+)?(?:karna|kar\s+do|laga\s+do|lagao)?|yaad\s+dila(?:na|\s+do|\s+dena)?|yaad\s+rakhna|utha\s+de(?:na)?|alarm\s+(?:set\s+)?(?:kar\s+do|laga\s+do|karna)?|bhul|bhool|na|naa|rha|raha|rahi|jau|jaaun|jaau|karna|krna|kar|miss|ho|me|mein|main|hai|hoga|kal|aaj|parso|tomorrow|today)\b"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim(' ', ',', '-', ':', '.')
                .replace(Regex("""(?i)^(?:ki|ka|ke)\s+"""), "")
                .trim()
        }

        val title = if (hasAlarmCue && !hasRemCue) {
            rawTitle.ifBlank { "Task AI alarm" }.take(120)
        } else {
            rawTitle.ifBlank { return null }.replaceFirstChar { it.uppercase(Locale.ROOT) }.take(140)
        }

        val kind = if (hasAlarmCue && !hasRemCue) DeviceCommands.scheduledAlarm else SpokenReminder.kind
        val recurrenceRule = if (isDaily && kind == SpokenReminder.kind) "DAILY" else null
        val dueMs = targetZdt.toInstant().toEpochMilli()
        val timeFmt = targetZdt.format(DateTimeFormatter.ofPattern("d MMM · h:mm a"))
        val reply = if (useHinglish) {
            if (recurrenceRule != null) "Done$nameSuffix! **$title** ke liye rozana ($timeFmt) ka reminder set kar diya hai."
            else "Done$nameSuffix! **$title** ke liye $timeFmt ka exact reminder set kar diya hai."
        } else {
            if (recurrenceRule != null) "Done$nameSuffix! Set a daily reminder for **$title** ($timeFmt)."
            else "Done$nameSuffix! Set an exact reminder for **$title** ($timeFmt)."
        }
        return BrainResponse(
            reply = reply,
            plan = Plan(kind, title, dueMs, recurrenceRule = recurrenceRule),
            autoCommit = true,
            extractedMemories = memories,
            handledIntent = if (kind == DeviceCommands.scheduledAlarm) "SET_ALARM" else "SET_REMINDER",
            detectedMood = detectedMood,
        )
    }

    private fun tryResolveBareOrDailyReminder(
        raw: String,
        useHinglish: Boolean,
        nameSuffix: String,
        memories: List<MemoryExtractor.ExtractedFact>,
        detectedMood: String,
        now: ZonedDateTime,
    ): BrainResponse? {
        if (raw.endsWith('?')) return null
        if (bareQuestionLead.containsMatchIn(raw)) return null
        if (barePastTenseGuard.containsMatchIn(raw)) return null
        if (bareHabitProfileGuard.containsMatchIn(raw)) return null
        if (memories.any { it.slotKey.startsWith("preference.") }) return null

        val resolved = SpokenReminder.resolve(raw, now).plan ?: return null
        val dueMs = resolved.due ?: return null
        val zdt = Instant.ofEpochMilli(dueMs).atZone(now.zone)
        val timeFmt = zdt.format(DateTimeFormatter.ofPattern("d MMM · h:mm a"))
        val reply = if (useHinglish) {
            if (resolved.recurrenceRule == "DAILY") {
                "Done$nameSuffix! **${resolved.title}** ke liye rozana ($timeFmt) ka reminder set kar diya hai."
            } else {
                "Done$nameSuffix! **${resolved.title}** ke liye $timeFmt ka reminder set kar diya hai."
            }
        } else {
            if (resolved.recurrenceRule == "DAILY") {
                "Done$nameSuffix! Set a daily reminder for **${resolved.title}** ($timeFmt)."
            } else {
                "Done$nameSuffix! Set a reminder for **${resolved.title}** ($timeFmt)."
            }
        }
        return BrainResponse(
            reply = reply,
            plan = resolved,
            autoCommit = true,
            extractedMemories = memories,
            handledIntent = "SET_REMINDER",
            detectedMood = detectedMood,
        )
    }

    private data class TimeMatch(
        val target: ZonedDateTime,
        val endCharIdx: Int,
        val matchedSubstring: String,
        val separatedDayPrefix: String? = null,
    )

    private fun findDateAndTimeMatch(normalized: String, now: ZonedDateTime): TimeMatch? {
        val relRx = Regex("""(?i)\b(\d{1,4})\s*(min|mins|minute|minutes|ghante|ghanta|hour|hours)\s*(?:baad|later)?\b""")
        relRx.find(normalized)?.let { m ->
            val n = m.groupValues[1].toLongOrNull()
            if (n != null && n in 1..1440) {
                val target = if (m.groupValues[2].startsWith("h", true) || m.groupValues[2].startsWith("g", true)) {
                    now.plusHours(n)
                } else {
                    now.plusMinutes(n)
                }
                return TimeMatch(target, m.range.last + 1, m.value)
            }
        }

        val rx = Regex(
            """(?i)(?:(aaj|today|kal|tomorrow|parso)\s+)?(?:(am|pm|subah|morning|savere|shaam|sham|evening|raat|night|dophar|dopahar|afternoon)\s*(?:ke|ko|me|mein|pe|par)?\s*)?(\d{1,2})(?::(\d{2}))?\s*(am|pm|baje|बजे)?(?:\s*(?:ke|ko|me|mein|pe|par))?(?:\s*(am|pm|subah|morning|savere|shaam|sham|evening|raat|night|dophar|dopahar|afternoon))?"""
        )
        for (m in rx.findAll(normalized)) {
            val inlineDay = m.groupValues[1].lowercase(Locale.ROOT)
            var separatedDay: String? = null
            val dayTok = if (inlineDay.isNotBlank()) {
                inlineDay
            } else {
                val prefix = normalized.substring(0, m.range.first)
                val lastDay = Regex("""(?i)\b(aaj|today|kal|tomorrow|parso)\b""").findAll(prefix).lastOrNull()
                if (lastDay != null) {
                    separatedDay = lastDay.value
                    lastDay.groupValues[1].lowercase(Locale.ROOT)
                } else ""
            }
            val prePeriod = m.groupValues[2].lowercase(Locale.ROOT)
            val hour = m.groupValues[3].toIntOrNull() ?: continue
            val min = m.groupValues[4].toIntOrNull() ?: 0
            val suffix = m.groupValues[5].lowercase(Locale.ROOT)
            val postPeriod = m.groupValues[6].lowercase(Locale.ROOT)
            if (suffix.isBlank() && prePeriod.isBlank() && postPeriod.isBlank()) continue
            if (min !in 0..59 || hour !in 0..23) continue

            val period = prePeriod.ifBlank { postPeriod }
            val h24 = when {
                suffix == "am" || period in setOf("am", "subah", "morning", "savere") -> {
                    if (hour !in 1..12) continue
                    hour % 12
                }
                suffix == "pm" || period in setOf("pm", "shaam", "sham", "evening", "raat", "night", "dophar", "dopahar", "afternoon") -> {
                    if (hour !in 1..12) continue
                    (hour % 12) + 12
                }
                hour in 13..23 -> hour
                suffix == "baje" || suffix == "बजे" -> when (hour) {
                    12 -> 12
                    in 7..11 -> hour
                    in 1..6 -> hour + 12
                    else -> continue
                }
                else -> {
                    if (hour !in 1..12) continue
                    val candAm = now.toLocalDate().atTime(hour % 12, min).atZone(now.zone)
                    if (dayTok.isBlank()) {
                        if (candAm.isAfter(now)) hour % 12 else (hour % 12) + 12
                    } else hour % 12
                }
            }

            val baseDate = when (dayTok) {
                "parso" -> now.toLocalDate().plusDays(2)
                "kal", "tomorrow" -> now.toLocalDate().plusDays(1)
                "aaj", "today" -> now.toLocalDate()
                else -> now.toLocalDate()
            }
            var zdt = baseDate.atTime(h24, min, 0, 0).atZone(now.zone)
            if (dayTok.isBlank() && !zdt.isAfter(now)) zdt = zdt.plusDays(1)
            return TimeMatch(zdt, m.range.last + 1, m.value, separatedDay)
        }
        return null
    }

    private fun handleActiveSlotDraft(
        raw: String,
        timeNormalized: String,
        useHinglish: Boolean,
        nameSuffix: String,
        memories: List<MemoryExtractor.ExtractedFact>,
        detectedMood: String,
        mlIntent: String,
        mlConf: Double,
        now: ZonedDateTime,
    ): BrainResponse? {
        val draft = dialogue.activeSlotDraft ?: return null
        val q = raw.trim()
        val nluQ = normalizeEventTypos(timeNormalized)
        val isCompleteNewExamOrReminder = (Deadlines.kind(nluQ) != null && (hasExplicitClock(nluQ) || extractDateIsoAndLabel(nluQ, now).first != null)) ||
            ((hasReminderCue(nluQ) || hasForgetPreventionCue(nluQ)) && hasExplicitClock(nluQ))
        // If user asks an unrelated question, starts a complete new exam/reminder, or triggers another topic, yield cleanly.
        if (q.endsWith('?') ||
            isCompleteNewExamOrReminder ||
            Regex("""(?i)\b(?:tips|explain|revise|notes|summary|schedule|pending|list|open|search|plan|working style)\b""").containsMatchIn(q) ||
            (mlIntent in setOf("ASK_HABITS", "RECALL_MEMORY", "OPEN_APP", "SEARCH_IN_APP", "PLAN_SCHEDULE") && mlConf >= 0.65)
        ) {
            dialogue.updateSlotDraft(null)
            return null
        }

        val cancelCue = Regex("""(?i)^(?:cancel|chhodo|mat\s+lagao|rehne\s+do|nope|nahi\s+chahiye|nahi|no|skip|nahin)[.!। ]*$""")
        if (cancelCue.matches(q)) {
            dialogue.updateSlotDraft(null)
            if (draft.intentKind in Deadlines.kinds && !draft.subject.isNullOrBlank()) {
                val d = runCatching { java.time.LocalDate.parse(draft.dateIso) }.getOrDefault(now.toLocalDate().plusDays(1))
                val dueMs = d.atTime(9, 0).atZone(now.zone).toInstant().toEpochMilli()
                val baseTitle = if (draft.subject!!.contains(draft.intentKind, ignoreCase = true)) {
                    draft.subject!!
                } else {
                    "${draft.subject} ${draft.intentKind}"
                }
                val title = if (!draft.venue.isNullOrBlank() && !baseTitle.contains(draft.venue!!, ignoreCase = true)) {
                    "$baseTitle · ${draft.venue}"
                } else baseTitle
                val msg = if (useHinglish) "Theek hai$nameSuffix — bina alarm ke **$title** (${draft.dayLabel ?: d}) save kar diya!" else "Saved **$title** without an alarm$nameSuffix!"
                return BrainResponse(
                    reply = msg,
                    plan = Plan(draft.intentKind, title, dueMs),
                    autoCommit = dueMs > now.toInstant().toEpochMilli(),
                    extractedMemories = memories,
                    handledIntent = "ADD_DEADLINE",
                    detectedMood = detectedMood,
                )
            }
            val msg = if (useHinglish) "Theek hai$nameSuffix, skip kar diya!" else "No worries$nameSuffix, skipped it!"
            return BrainResponse(reply = msg, extractedMemories = memories, handledIntent = "NO_ACTION", detectedMood = detectedMood)
        }

        if (draft.awaitingSlot == "PERIOD" && draft.pendingHour12 != null) {
            val h12 = draft.pendingHour12!!
            val periodPm = Regex("""(?i)\b(?:pm|p\.m\.|shaam|evening|raat|night|dophar|afternoon)\b""").containsMatchIn(q)
            val periodAm = Regex("""(?i)\b(?:am|a\.m\.|subah|morning|savere)\b""").containsMatchIn(q)
            if (periodPm || periodAm) {
                draft.hour24 = (h12 % 12) + if (periodPm) 12 else 0
                draft.minute = draft.minute ?: 0
                draft.pendingHour12 = null
                return finalizeSlotDraft(draft, useHinglish, nameSuffix, memories, detectedMood, now)
            }
        }

        if (draft.awaitingSlot == "SUBJECT") {
            val subj = extractCleanEventSubject(q, draft.intentKind)
                .ifBlank { q.replace(Regex("""(?i)\b(?:mera|meri|hai|ka|ki|ke|exam|paper|assignment|reminder)\b"""), " ").replace(Regex("""\s+"""), " ").trim() }
                .take(80)
            if (subj.isBlank()) {
                val retry = if (useHinglish) "Bas subject ya kaam ka naam bata do$nameSuffix (jaise 'Data Structures' ya 'Medicine')." else "Just tell me the subject or title$nameSuffix."
                return BrainResponse(reply = retry, extractedMemories = memories, handledIntent = "NO_ACTION", detectedMood = detectedMood)
            }
            draft.subject = subj
            draft.venue = draft.venue ?: extractEventVenue(q)
            // Did user mention time right in the same message (e.g. "Data Structures subah 7 baje")?
            val inlineTime = parseFlexibleTime(timeNormalized, now)
            if (inlineTime != null) {
                draft.hour24 = inlineTime.first
                draft.minute = inlineTime.second
                return finalizeSlotDraft(draft, useHinglish, nameSuffix, memories, detectedMood, now)
            }
            draft.awaitingSlot = "TIME"
            val msg = if (useHinglish) {
                "Done$nameSuffix — **$subj** (${draft.dayLabel ?: "kal"}). Iske liye kitne baje ka alarm ya reminder lagana hai? (e.g. 'subah 7 baje')"
            } else {
                "Locked **$subj** (${draft.dayLabel ?: "tomorrow"})$nameSuffix. What time should I set the alarm/reminder? (e.g. '7 AM')"
            }
            return BrainResponse(reply = msg, extractedMemories = memories, handledIntent = "NO_ACTION", detectedMood = detectedMood)
        }

        // Handle DATE / TIME slot
        val (optDate, optDayLabel) = extractDateIsoAndLabel(q, now)
        if (optDate != null) {
            draft.dateIso = optDate
            if (optDayLabel != null) draft.dayLabel = optDayLabel
        }
        val parsed = parseFlexibleTime(timeNormalized, now)
        if (parsed != null) {
            draft.hour24 = parsed.first
            draft.minute = parsed.second
            return finalizeSlotDraft(draft, useHinglish, nameSuffix, memories, detectedMood, now)
        }
        val bareHour = Regex("""(?i)^(?:haan\s+|yes\s+|ok\s+|at\s+)?(\d{1,2})(?::(\d{2}))?\s*(?:baje|बजे|o'?clock)?[!.]?$""").matchEntire(q.trim())
        if (bareHour != null) {
            val h = bareHour.groupValues[1].toIntOrNull()
            val m = bareHour.groupValues[2].toIntOrNull() ?: 0
            if (h != null && h in 1..23 && m in 0..59) {
                if (h in 13..23 || h == 0) {
                    draft.hour24 = h
                    draft.minute = m
                    return finalizeSlotDraft(draft, useHinglish, nameSuffix, memories, detectedMood, now)
                }
                if (draft.intentKind in Deadlines.kinds && h in 4..11) {
                    // Student morning exams/alarms between 4-11 naturally default to AM
                    draft.hour24 = h
                    draft.minute = m
                    return finalizeSlotDraft(draft, useHinglish, nameSuffix, memories, detectedMood, now)
                }
                draft.pendingHour12 = h
                draft.minute = m
                draft.awaitingSlot = "PERIOD"
                val ask = if (useHinglish) "$h:${"%02d".format(m)} subah (AM) ya shaam (PM)$nameSuffix?" else "$h:${"%02d".format(m)} AM or PM$nameSuffix?"
                return BrainResponse(reply = ask, extractedMemories = memories, handledIntent = "NO_ACTION", detectedMood = detectedMood)
            }
        }
        dialogue.updateSlotDraft(null)
        return null
    }

    private fun finalizeSlotDraft(
        draft: DialogueState.SlotDraft,
        useHinglish: Boolean,
        nameSuffix: String,
        memories: List<MemoryExtractor.ExtractedFact>,
        detectedMood: String,
        now: ZonedDateTime,
    ): BrainResponse {
        dialogue.updateSlotDraft(null)
        val h = requireNotNull(draft.hour24)
        val m = draft.minute ?: 0
        val baseDate = draft.dateIso?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() } ?: now.toLocalDate()
        var target = baseDate.atTime(h, m, 0, 0).atZone(now.zone)
        if (draft.dateIso == null && !target.isAfter(now)) {
            target = target.plusDays(1)
        }
        if (!target.isAfter(now)) {
            val err = if (useHinglish) "Woh time nikal chuka hai$nameSuffix — koi aane wala time batao!" else "That time has already passed$nameSuffix—pick a future time!"
            return BrainResponse(reply = err, extractedMemories = memories, handledIntent = "NO_ACTION", detectedMood = detectedMood)
        }
        val dueMs = target.toInstant().toEpochMilli()
        val timeFmt = target.format(DateTimeFormatter.ofPattern("d MMM · h:mm a"))
        val cleanTitle = draft.subject?.takeIf { it.isNotBlank() } ?: "Task AI alarm"
        val isDeadline = draft.intentKind in Deadlines.kinds
        val baseTitle = if (isDeadline && !cleanTitle.contains(draft.intentKind, ignoreCase = true)) {
            "$cleanTitle ${draft.intentKind}"
        } else cleanTitle
        val fullTitle = if (!draft.venue.isNullOrBlank() && !baseTitle.contains(draft.venue!!, ignoreCase = true)) {
            "$baseTitle · ${draft.venue}"
        } else baseTitle

        val primaryPlan = if (isDeadline || draft.intentKind == DeviceCommands.scheduledAlarm) {
            Plan(DeviceCommands.scheduledAlarm, fullTitle, dueMs)
        } else {
            Plan(SpokenReminder.kind, fullTitle, dueMs)
        }
        val secondaryPlan = if (isDeadline) Plan(draft.intentKind, fullTitle, dueMs) else null

        val reply = if (useHinglish) {
            if (isDeadline) "Done$nameSuffix! **$fullTitle** ($timeFmt) ke liye exact alarm aur reminder chain dono set kar diye!"
            else "Done$nameSuffix! **$fullTitle** ke liye $timeFmt ka exact alarm set kar diya!"
        } else {
            if (isDeadline) "Done$nameSuffix! Exact alarm and reminder tracker set for **$fullTitle** ($timeFmt)!"
            else "Done$nameSuffix! Exact alarm set for **$fullTitle** ($timeFmt)!"
        }
        return BrainResponse(
            reply = reply,
            plan = primaryPlan,
            extraPlan = secondaryPlan,
            autoCommit = true,
            extractedMemories = memories,
            handledIntent = if (draft.intentKind == SpokenReminder.kind) "SET_REMINDER" else "SET_ALARM",
            detectedMood = detectedMood,
        )
    }

    private fun extractDateIsoAndLabel(q: String, now: ZonedDateTime): Pair<String?, String?> {
        val today = now.toLocalDate()
        val fixed = q.map { c -> if (c in '०'..'९') ('0'.code + c.code - '०'.code).toChar() else c }.joinToString("")
            .replace("एक महीने", "1 month")
            .replace("एक माह", "1 month")
            .replace("दस दिन", "10 days")
            .replace(Regex("""(?i)\bek\s+(?:mahine|mahina)\b"""), "1 month")
            .replace(Regex("""(?i)\bek\s+(?:hafte|hafta)\b"""), "1 week")
            .replace(Regex("""(?i)\bek\s+din\b"""), "1 day")

        Regex("""\b(?:(\d{4})-(\d{1,2})-(\d{1,2})|(\d{1,2})[./-](\d{1,2})[./-](\d{4}))\b""").find(fixed)?.let { m ->
            val g = m.groupValues
            val date = runCatching {
                if (g[1].isNotEmpty()) java.time.LocalDate.of(g[1].toInt(), g[2].toInt(), g[3].toInt())
                else java.time.LocalDate.of(g[6].toInt(), g[5].toInt(), g[4].toInt())
            }.getOrNull()
            if (date != null) return date.toString() to m.value
        }

        Regex("""\b(\d{1,2})(?:st|nd|rd|th)?\s+(jan\w*|feb\w*|mar\w*|apr\w*|may|jun\w*|jul\w*|aug\w*|sep\w*|oct\w*|nov\w*|dec\w*)(?:[, ]+([0-9]{4}))?\b""", RegexOption.IGNORE_CASE)
            .find(fixed)?.let { m ->
                val date = runCatching {
                    val month = java.time.Month.values().first { it.name.startsWith(m.groupValues[2].take(3).uppercase(Locale.ROOT)) }
                    val d = java.time.LocalDate.of(m.groupValues[3].toIntOrNull() ?: today.year, month, m.groupValues[1].toInt())
                    if (m.groupValues[3].isEmpty() && d < today) d.plusYears(1) else d
                }.getOrNull()
                if (date != null) return date.toString() to m.value
            }

        Regex("""(?i)\b(\d+|one|two|five|ten|paanch|das)\s*(days?|din|weeks?|hafte?|hafta|months?|mahine?|mahina)\b(?:\s*(?:away|baad|later))?""")
            .find(fixed)?.let { m ->
                val count = when (val s = m.groupValues[1].lowercase(Locale.ROOT)) {
                    "one" -> 1L; "two" -> 2L; "five", "paanch" -> 5L; "ten", "das" -> 10L; else -> s.toLongOrNull() ?: 0L
                }
                if (count > 0L) {
                    val unit = m.groupValues[2].lowercase(Locale.ROOT)
                    val date = when {
                        unit.startsWith("m") -> today.plusMonths(count)
                        unit.startsWith("w") || unit.startsWith("h") -> today.plusWeeks(count)
                        else -> today.plusDays(count)
                    }
                    return date.toString() to m.value
                }
            }

        return when {
            Regex("""(?i)(?<![\p{L}\p{M}])(?:parso|day after tomorrow|परसों)(?![\p{L}\p{M}])""").containsMatchIn(fixed) ->
                today.plusDays(2).toString() to "parso"
            Regex("""(?i)(?<![\p{L}\p{M}])(?:kal|tomorrow|कल)(?![\p{L}\p{M}])""").containsMatchIn(fixed) ->
                today.plusDays(1).toString() to "kal"
            Regex("""(?i)(?<![\p{L}\p{M}])(?:aaj|today|आज)(?![\p{L}\p{M}])""").containsMatchIn(fixed) ->
                today.toString() to "aaj"
            else -> {
                val wMatch = Regex("""(?i)(?<![\p{L}\p{M}])(?:next\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday|somwar|mangalwar|budhwar|guruwar|shukrawar|shaniwar|ravivar)(?![\p{L}\p{M}])""")
                    .find(fixed)
                if (wMatch != null) {
                    val targetDow = when (wMatch.groupValues[1].lowercase(Locale.ROOT)) {
                        "monday", "somwar" -> java.time.DayOfWeek.MONDAY
                        "tuesday", "mangalwar" -> java.time.DayOfWeek.TUESDAY
                        "wednesday", "budhwar" -> java.time.DayOfWeek.WEDNESDAY
                        "thursday", "guruwar" -> java.time.DayOfWeek.THURSDAY
                        "friday", "shukrawar" -> java.time.DayOfWeek.FRIDAY
                        "saturday", "shaniwar" -> java.time.DayOfWeek.SATURDAY
                        else -> java.time.DayOfWeek.SUNDAY
                    }
                    var d = today.plusDays(1)
                    while (d.dayOfWeek != targetDow) d = d.plusDays(1)
                    d.toString() to wMatch.value
                } else null to null
            }
        }
    }

    private fun extractEventVenue(q: String): String? {
        for (m in venueRegex.findAll(q)) {
            val place = m.groupValues[2].trim()
            if (place.isBlank()) continue
            val lowerPlace = place.lowercase(Locale.ROOT)
            if (Regex("""^\d+\s*(?:am|pm|baje|days?|din|months?|mahine?|weeks?|min|mins|minutes?|hours?|hrs?)\b""").containsMatchIn(lowerPlace)) continue
            if (Regex("""^(?:subah|morning|savere|shaam|sham|evening|raat|night|dophar|dopahar|afternoon|today|tomorrow|kal|aaj|parso|the)\b""").matches(lowerPlace)) continue
            return "${m.groupValues[1].lowercase(Locale.ROOT)} $place"
        }
        return null
    }

    private fun extractCleanEventSubject(q: String, kind: String): String {
        var working = normalizeEventTypos(q.trim())
        extractEventVenue(working)?.let { venue ->
            working = working.replace(venue, " ", ignoreCase = true)
        }
        val kiMatch = Regex("""(?i)^(.+?)\b(?:ki|that)\s+(.+)$""").matchEntire(working)
        if (kiMatch != null) {
            val pre = kiMatch.groupValues[1]
            val post = kiMatch.groupValues[2]
            if (hasForgetPreventionCue(pre) || hasReminderCue(pre) ||
                Regex("""(?i)\b(?:bhul|bhool|karna|krna|rha|raha|rahi|jau|jaaun|jaau|yaad|remind)\b""").containsMatchIn(pre)
            ) {
                if (post.isNotBlank()) working = post
            }
        }
        val stripped = working
            .replace(Regex("""\b(?:\d{4}-\d{1,2}-\d{1,2}|\d{1,2}[./-]\d{1,2}[./-]\d{4})\b"""), " ")
            .replace(Regex("""(?i)\b\d+\s*(?:days?|din|weeks?|hafte?|hafta|months?|mahine?|mahina)\s*(?:away|baad|later)?\b"""), " ")
            .replace(Regex("""(?i)\b\d{1,2}(?::\d{2})?\s*(?:am|pm|baje|बजे)\b"""), " ")
            .replace(Regex("""(?i)\b(?:next\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|somwar|mangalwar|budhwar|guruwar|shukrawar|shaniwar|ravivar)\b"""), " ")
            .replace(Regex("""(?i)\b(?:kal|aaj|parso|tomorrow|today|day after tomorrow|subah|shaam|sham|raat|dophar|dopahar|morning|evening|night|afternoon|savere)\b"""), " ")
            .replace(Regex("""(?i)\b(?:mera|meri|mere|my|i|have|got|is|on|at|in|for|of|the|a|an|ka|ki|ke|ko|me|mein|main|pe|par|hai|hoga|lagana|laga|set|karna|krna|kar|do|ek|yaad|rakhna|dila|dilana|dilaun|bhul|bhool|na|naa|rha|raha|rahi|jau|jaaun|jaau|miss|ho|alarm|reminder|remind|paper|datesheet|away|baad|later)\b"""), " ")
            .replace(Regex("""(?i)\b${Regex.escape(kind)}\b"""), " ")
            .replace(Regex("""[^\p{L}\p{N} .&-]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return formatSubjectCasing(stripped).take(80)
    }

    private fun formatSubjectCasing(raw: String): String {
        if (raw.isBlank()) return ""
        val acronyms = setOf("os", "dbms", "cn", "dsa", "oops", "oop", "toc", "coa", "ai", "ml", "dl", "sql", "gate", "jee", "neet", "upsc", "cat", "gre")
        val stopLower = setOf("at", "in", "on", "near", "the", "a", "an", "and", "or", "for", "of", "to")
        return raw.split(' ').filter { it.isNotBlank() }.mapIndexed { idx, w ->
            val low = w.lowercase(Locale.ROOT)
            when {
                low in acronyms -> low.uppercase(Locale.ROOT)
                idx == 0 && low !in stopLower -> w.replaceFirstChar { it.uppercase(Locale.ROOT) }
                else -> w
            }
        }.joinToString(" ")
    }

    private fun normalizeEventTypos(raw: String): String = raw
        .replace(Regex("""(?i)\bexm\b"""), "exam")
        .replace(Regex("""(?i)\bpapr\b"""), "paper")
        .replace(Regex("""(?i)\bsubh\b"""), "subah")
        .replace(Regex("""(?i)\bsham\b"""), "shaam")
        .replace(Regex("""(?i)\b(?:assgn|assgnmnt|asignmnt)\b"""), "assignment")
        .replace(Regex("""(?i)\b(?:hackthon|hackaton)\b"""), "hackathon")

    private fun parseDeadlineBareBaje(normalized: String): Pair<Int, Int>? {
        val m = Regex("""(?i)\b(\d{1,2})(?::(\d{2}))?\s*(?:baje|बजे)\b""").find(normalized) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].toIntOrNull() ?: 0
        if (min !in 0..59) return null
        val h24 = when (h) {
            in 13..23 -> h
            12 -> 12
            in 7..11 -> h
            in 1..6 -> h + 12
            else -> return null
        }
        return h24 to min
    }

    private fun parseFlexibleTime(normalized: String, now: ZonedDateTime): Pair<Int, Int>? {
        val s = normalized.lowercase(Locale.ROOT)
        Regex("""\b(\d{1,2})(?::(\d{2}))?\s*(am|pm)\b""").find(s)?.let { m ->
            val h = m.groupValues[1].toIntOrNull() ?: return@let
            val min = m.groupValues[2].toIntOrNull() ?: 0
            if (h in 1..12 && min in 0..59) {
                val h24 = (h % 12) + if (m.groupValues[3] == "pm") 12 else 0
                return h24 to min
            }
        }
        Regex("""(?:am|subah|morning|savere)\s*(?:me|mein|ko|pe|par)?\s*(\d{1,2})(?::(\d{2}))?(?:\s*baje)?|(\d{1,2})(?::(\d{2}))?\s*(?:baje\s*)?(?:subah|morning|savere)""").find(s)?.let { m ->
            val h = (m.groupValues[1].ifBlank { m.groupValues[3] }).toIntOrNull()
            val min = (m.groupValues[2].ifBlank { m.groupValues[4] }).toIntOrNull() ?: 0
            if (h != null && h in 1..12 && min in 0..59) return (h % 12) to min
        }
        Regex("""(?:pm|shaam|sham|evening|raat|night|dophar|dopahar|afternoon)\s*(?:me|mein|ke|ko|pe|par)?\s*(\d{1,2})(?::(\d{2}))?(?:\s*baje)?|(\d{1,2})(?::(\d{2}))?\s*(?:baje\s*)?(?:shaam|sham|evening|raat|night|dophar|dopahar|afternoon)""").find(s)?.let { m ->
            val h = (m.groupValues[1].ifBlank { m.groupValues[3] }).toIntOrNull()
            val min = (m.groupValues[2].ifBlank { m.groupValues[4] }).toIntOrNull() ?: 0
            if (h != null && h in 1..12 && min in 0..59) return ((h % 12) + 12) to min
        }
        Regex("""\b(\d{1,5})\s*(?:min|mins|minute|minutes)\s*(?:baad|later)?\b""").find(s)?.let { m ->
            val mins = m.groupValues[1].toLongOrNull() ?: return@let
            if (mins in 1..1440) {
                val t = now.plusMinutes(mins)
                return t.hour to t.minute
            }
        }
        return null
    }

    private fun extractTaskTitle(q: String): String? {
        val stripped = q.trim()
            .replace(Regex("""(?i)^(?:add (?:this to my )?tasks?|create (?:a )?task|save (?:a )?task(?: for)?|to ?do mein daal do|mera kaam add karo|task add kar do|naya task|ek task likh lo)\s*[:,-]?\s*"""), "")
            .trim()
        return stripped.takeIf { it.length in 2..200 && it.length < q.trim().length }
    }

    private fun hasExplicitReminderCommandCue(q: String): Boolean =
        Regex("""(?i)\b(?:remind(?:\s+(?:me|karna|krna|kar|karo|dila|de|dena))?|reminder|yaad\s+dila(?:na|\s+do|\s+dena)?|yaad\s+rakhna)\b""").containsMatchIn(q)

    private fun hasForgetPreventionCue(q: String): Boolean =
        Regex("""(?i)\b(?:bhul\s*naa?|bhool\s*naa?|bhulna|bhoolna|miss\s+na\s+ho)\b""").containsMatchIn(q)

    private fun hasReminderCue(q: String): Boolean =
        hasExplicitReminderCommandCue(q) || hasForgetPreventionCue(q)

    private fun hasExplicitClock(q: String): Boolean =
        Regex("""(?i)\b(?:\d{1,2}(?::\d{2})?\s*(?:am|pm|baje|बजे)|(?:am|pm|subah|morning|savere|dophar|dopahar|afternoon|shaam|sham|evening|raat|night)\s*(?:me|mein|ke|ko|pe|par)?\s*\d{1,2}\b|in \d+ (?:min|mins|minute|minutes|hour|hours)|\d+\s*(?:min|minute|minutes|ghante|hour)\s*baad)\b""").containsMatchIn(q)

    private fun extractReminderSubject(q: String): String =
        q.replace(Regex("""(?i)\b(?:kal|aaj|parso|tomorrow|today|remind me|remind|to|for|about|karna|krna|kar do|karo|yaad dila do|yaad dilana|yaad dila dena|ka reminder|reminder|laga do|lagana|rakhna|mujhe|hai|ek)\b"""), " ")
            .replace(Regex("""\s+"""), " ").trim().take(60)

    private fun formatHour12(hour24: Int): String {
        val h = ((hour24 % 24) + 24) % 24
        return when {
            h == 0 -> "12 AM"
            h < 12 -> "$h AM"
            h == 12 -> "12 PM"
            else -> "${h - 12} PM"
        }
    }

    companion object {
        private const val AlertsKindAlias = "Voice alarm"
        private val dailyCue = Regex("""(?i)(?<![\p{L}\p{M}])(?:daily|every\s+day|each\s+day|everyday|har\s+roz|rozana|roz|नियमित|रोज़|रोज)(?![\p{L}\p{M}])""")
        private val bareQuestionLead = Regex("""(?i)^(?:what|when|where|who|why|how|kya|kab|kaise|kaun|kitne|is|are|do|does|did|can|will|should)\b""")
        private val barePastTenseGuard = Regex("""(?i)\b(?:was|were|did|had|finished|completed|done|went|came|attended|missed|tha|thi|the|gaya|gayi|gaye|chuka|chuki|kar\s+liya|ho\s+gaya|था|थी|थे|गया|गई)\b""")
        private val bareHabitProfileGuard = Regex("""(?i)\b(?:i\s+(?:usually\s+)?(?:wake\s+up|get\s+up|sleep|go|study|eat|work|leave|reach|take)|main\s+.*(?:uthta|uthti|sota|soti|padhta|padhti|jaata|jaati|karta|karti|khata|khati|peeta|peeti)|hota\s+hai|hoti\s+hai|hote\s+hain)\b""")
        private val venueRegex = Regex(
            """(?i)\b(at|in|near)\s+(?:the\s+)?([\p{L}\p{N}][\p{L}\p{N}.&-]{0,20}(?:\s+(?!at\b|in\b|on\b|by\b|hai\b|hoga\b|is\b)[\p{L}\p{N}.&-]{1,18}){0,3})(?=\s*(?:$|,|\.|on\b|by\b|hai\b|hoga\b|\|))"""
        )
        private val reminderCompletionRegex = Regex(
            """(?i)(?:^|\b)(?:done|thank\s*you|thanks|thnx|ty|shukriya|dhanyavaad|ho\s+gaya|kar\s+liya|le\s+li|le\s+liya|band\s+karo|band\s+kar\s+do|stop\s+reminders?|mark\s+(?:it\s+)?done|completed|finished)(?:\b|$)|हो\s+गया|कर\s+लिया|ले\s+ली|बंद\s+करो|बंद\s+कर\s+दो|धन्यवाद|शुक्रिया"""
        )
        private val completionStopwords = setOf(
            "done", "thank", "you", "thanks", "thnx", "ty", "shukriya", "dhanyavaad", "ho", "gaya",
            "kar", "liya", "le", "li", "band", "karo", "do", "stop", "reminder", "reminders",
            "mark", "it", "completed", "finished", "hai", "maine", "my", "the", "for", "a", "an", "is",
        )

        fun isReminderCompletionPhrase(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.endsWith('?') || trimmed.length > 80) return false
            if (Regex("""(?i)^(?:how|what|why|when|where|who)\b""").containsMatchIn(trimmed)) return false
            return reminderCompletionRegex.containsMatchIn(trimmed)
        }

        fun findCompletableSpokenReminder(
            raw: String,
            liveItems: List<LiveItem>,
            nowMillis: Long,
            lastTriggeredAt: (Long) -> Long? = { null },
        ): LiveItem? {
            if (!isReminderCompletionPhrase(raw)) return null
            val active = liveItems.filter { !it.done && it.kind == SpokenReminder.kind }
            if (active.isEmpty()) return null

            val words = HinglishNormalizer.normalize(raw)
                .split(Regex("""[^\p{L}\p{N}]+"""))
                .filter { it.length >= 3 && it !in completionStopwords }

            if (words.isNotEmpty()) {
                val titleMatch = active
                    .map { item -> item to words.count { w -> item.text.contains(w, ignoreCase = true) } }
                    .filter { it.second > 0 }
                    .maxByOrNull { it.second * 1000L + (lastTriggeredAt(it.first.id) ?: it.first.due ?: 0L) / 60_000L }
                if (titleMatch != null) return titleMatch.first
            }

            val windowMs = 30 * 60_000L
            return active
                .mapNotNull { item ->
                    val trig = lastTriggeredAt(item.id)
                    val due = item.due
                    val recentTrig = trig != null && (nowMillis - trig) in 0L..windowMs
                    val recentDue = due != null && (nowMillis - due) in 0L..windowMs
                    if (recentTrig || recentDue) {
                        item to (trig ?: due ?: 0L)
                    } else null
                }
                .maxByOrNull { it.second }
                ?.first
        }
    }
}

internal fun HinglishNormalizer.preprocessTimeIdiomsSafe(raw: String): String = normalizeTimeIdioms(raw)
