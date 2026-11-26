package dev.taskai.domain

import java.io.File
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class OfflineAiBrainTest {
    private val now = ZonedDateTime.parse("2026-11-26T21:00:00+05:30[Asia/Kolkata]")

    private fun assetsDir(): File {
        val candidates = listOf(
            File("app/src/main/assets/ai"),
            File("../app/src/main/assets/ai"),
        )
        return candidates.first { it.isDirectory }
    }

    private fun buildRealBrain(): OfflineBrain {
        val dir = assetsDir()
        HinglishNormalizer.loadLexicon(File(dir, "lexicon.json").readText())
        val clf = OfflineIntentClassifier.fromJson(File(dir, "intent_model.json").readText())
        val svd = SvdEmbedder.load(
            File(dir, "svd_embedder.json").readText(),
            File(dir, "svd_embedder.bin").readBytes(),
        )
        val rag = HybridRagEngine(svd = svd).apply {
            loadKnowledgeBase(File(dir, "rag_kb.json").readText())
        }
        return OfflineBrain(classifier = clf, rag = rag)
    }

    @Test
    fun intentClassifierHandlesHinglishHindiEnglishAndNegations() {
        val brain = buildRealBrain()
        val clf = requireNotNull(brain.classifier)
        assertEquals("SET_ALARM", clf.predict("kal subah 6:30 baje alarm laga do").intent)
        assertEquals("EDIT_ALARM", clf.predict("Usko 20 minute baad kar do").intent)
        assertEquals("CANCEL_ALARM", clf.predict("Alarm band karo").intent)
        assertEquals("OPEN_APP", clf.predict("Spotify kholo").intent)
        assertEquals("SEARCH_IN_APP", clf.predict("YouTube pe DSA binary trees search karo").intent)
        assertEquals("ASK_HABITS", clf.predict("Meri working style kaisi hai").intent)
        assertEquals("PLAN_SCHEDULE", clf.predict("Plan my day and upcoming deadlines").intent)
        assertEquals("NO_ACTION", clf.predict("YouTube mat kholo").intent)
    }

    @Test
    fun onlineCorrectionAdaptsClassifierContinually() {
        val brain = buildRealBrain()
        val clf = requireNotNull(brain.classifier)
        val phrase = "ping me for hydration break"
        clf.learnCorrection(phrase, "SET_REMINDER")
        val pred = clf.predict(phrase)
        assertEquals("SET_REMINDER", pred.intent)
        assertTrue(pred.confidence > 0.8)

        val serialized = clf.exportOnlineStateJson()
        val clf2 = OfflineIntentClassifier.fromJson(File(assetsDir(), "intent_model.json").readText())
        clf2.importOnlineStateJson(serialized)
        assertEquals("SET_REMINDER", clf2.predict(phrase).intent)
    }

    @Test
    fun extractsMemoriesResolvesAliasesAndRecallsViaRag() {
        val brain = buildRealBrain()
        val style = LocalStyle()
        val r1 = brain.processChat(
            "Mera naam Arnav hai aur mera goal Google summer internship crack karna hai. DS matlab Data Structures.",
            style,
            emptyList(),
            now = now,
        )
        assertTrue(r1.extractedMemories.any { it.slotKey == "identity.name" && it.note.contains("Arnav") })
        assertTrue(r1.extractedMemories.any { it.slotKey == "goal.primary" && it.note.contains("Google") })
        assertEquals("Data Structures", brain.rag.aliases()["ds"])

        val r2 = brain.processChat("What did I tell you about my goal?", style, emptyList(), now = now)
        assertEquals("RECALL_MEMORY", r2.handledIntent)
        assertTrue(r2.reply.orEmpty().contains("Google", ignoreCase = true))
    }

    @Test
    fun learnsWorkingPatternsAndPrioritizesAccordingly() {
        val brain = buildRealBrain()
        val zone = now.zone
        val night22 = now.withHour(22).withMinute(0).toInstant().toEpochMilli()
        val morning8 = now.withHour(8).withMinute(0).toInstant().toEpochMilli()

        // Simulate user completing tasks at night and snoozing morning reminders
        repeat(4) { idx ->
            brain.behavior.recordItemCreated(idx + 1L, "Assignment", "DBMS assignment $idx", night22 + 3600_000, morning8, zone)
            brain.behavior.recordItemCompleted(idx + 1L, "Assignment", "DBMS assignment $idx", night22 + 3600_000, night22, skipped = false, zone = zone)
        }
        repeat(3) {
            brain.behavior.recordItemCreated(100L + it, "Reminder", "Morning jog", morning8, morning8 - 3600_000, zone)
            brain.behavior.recordItemSnoozed("Reminder", morning8, zone)
        }

        val (chrono, peaks) = brain.behavior.chronotypeSummary()
        assertTrue(chrono.contains("Night Owl", ignoreCase = true))
        assertTrue(peaks.contains(22))

        val habitResponse = brain.processChat("Meri working style aur habits kaisi hai?", LocalStyle(), emptyList(), now = now)
        assertEquals("ASK_HABITS", habitResponse.handledIntent)
        assertTrue(habitResponse.reply.orEmpty().contains("Night Owl"))

        // Persist and reload behavior JSON
        val json = brain.behavior.toJson()
        val reloaded = BehaviorPatternEngine().apply { loadJson(json) }
        assertEquals(chrono, reloaded.chronotypeSummary().first)

        // Prioritization puts urgent high-risk item first
        val items = listOf(
            OfflineBrain.LiveItem(1, "Hackathon", "CodeFest", now.plusDays(6).toInstant().toEpochMilli(), false),
            OfflineBrain.LiveItem(2, "Exam", "DBMS Exam", now.plusHours(12).toInstant().toEpochMilli(), false),
        )
        val planResp = brain.processChat("Aaj mujhe kya karna chahiye?", LocalStyle(), items, now = now)
        assertEquals("PLAN_SCHEDULE", planResp.handledIntent)
        assertTrue(planResp.reply.orEmpty().indexOf("DBMS Exam") < planResp.reply.orEmpty().indexOf("CodeFest"))
    }

    @Test
    fun ragAnswersHinglishStudyQuestionsOfflineAndSupportsFuzzyAppsAndTimeIdioms() {
        val brain = buildRealBrain()
        val ragReply = brain.processChat("padhai mein mann nahi lag raha yaar", LocalStyle(), emptyList(), now = now)
        assertNotNull(ragReply.reply)
        assertTrue(ragReply.reply!!.contains("5-Minute", ignoreCase = true))

        val dbmsReply = brain.processChat("DBMS normalization quick revise karao", LocalStyle(), emptyList(), now = now)
        assertTrue(dbmsReply.reply.orEmpty().contains("BCNF"))

        val alarm = (DeviceCommands.resolve("kal subah sawa 6 baje alarm laga do", now) as DeviceCommands.Result.Ready).plan
        assertEquals(now.plusDays(1).withHour(6).withMinute(15).toInstant().toEpochMilli(), alarm.due)

        assertEquals(3, AppNames.fuzzyRank("WhatsApp", "com.whatsapp", "watsapp"))
        assertNotNull(Deadlines.parse("OS Exam parso 10am", "Exam", now))
    }
}
