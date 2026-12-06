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
        val moodClf = OfflineIntentClassifier.fromJson(File(dir, "mood_model.json").readText())
        val svd = SvdEmbedder.load(
            File(dir, "svd_embedder.json").readText(),
            File(dir, "svd_embedder.bin").readBytes(),
        )
        val rag = HybridRagEngine(svd = svd).apply {
            loadKnowledgeBase(File(dir, "rag_kb.json").readText())
            loadDialogueBank(File(dir, "dialogue_bank.json").readText())
        }
        return OfflineBrain(classifier = clf, rag = rag, moodClassifier = moodClf)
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

    @Test
    fun humanDialogueHandlesMoodVariantsAnaphoraOffersAndMemoryCallbacks() {
        val brain = buildRealBrain()
        val style = LocalStyle()
        val moodClf = requireNotNull(brain.moodClassifier)

        // 1. Mood classification across Hinglish/English emotional states
        assertEquals("TIRED_LOW", moodClf.predict("bahut thak gaya hoon neend aa rahi hai").intent)
        assertEquals("STRESSED_ANXIOUS", moodClf.predict("exam ki tension ho rahi hai bahut panic ho raha").intent)
        assertEquals("HAPPY_WIN", moodClf.predict("finally bug fix ho gaya code chal gaya yay").intent)

        // 2. Non-repeating natural banter variants + user name personalization
        brain.processChat("Mera naam Arnav hai.", style, emptyList(), now = now)
        val g1 = brain.processChat("kaise ho", style, emptyList(), now = now).reply.orEmpty()
        val g2 = brain.processChat("kaise ho", style, emptyList(), now = now).reply.orEmpty()
        assertTrue(g1.contains("Arnav"))
        assertNotEquals(g1, g2)

        // 3. Multi-turn pronoun/anaphora resolution ("Kal DBMS exam hai" -> "uske liye tips do")
        brain.processChat("Kal DBMS exam hai", style, emptyList(), now = now)
        val tips = brain.processChat("uske liye tips do", style, emptyList(), now = now).reply.orEmpty()
        assertTrue(tips.contains("BCNF", ignoreCase = true) || tips.contains("DBMS", ignoreCase = true))

        // 4. Conversational offer followed by "haan laga do" produces actionable Plan
        val lowFocus = brain.processChat("padhai mein mann nahi lag raha yaar", style, emptyList(), now = now)
        assertTrue(lowFocus.reply.orEmpty().contains("5-Minute", ignoreCase = true))
        val accepted = brain.processChat("haan laga do", style, emptyList(), now = now)
        assertNotNull(accepted.plan)
        assertEquals(SpokenReminder.kind, accepted.plan!!.kind)

        // 5. Proactive memory callback inside PLAN_SCHEDULE
        brain.processChat("Mera DBMS subject bahut tough lagta hai.", style, emptyList(), now = now)
        val items = listOf(
            OfflineBrain.LiveItem(1, "Task", "Buy notebooks", now.plusHours(6).toInstant().toEpochMilli(), false),
            OfflineBrain.LiveItem(2, "Exam", "DBMS Exam", now.plusHours(8).toInstant().toEpochMilli(), false),
        )
        val sched = brain.processChat("Aaj kya karu plan my day", style, items, now = now).reply.orEmpty()
        assertTrue(sched.contains("DBMS Exam"))
        assertTrue(sched.contains("tough", ignoreCase = true))
    }

    @Test
    fun hinglishTtsNormalizerConvertsHindiAndPreservesEnglishAcronyms() {
        val sample = "**Arre yaar**, kal subah 10 min ka DBMS revision reminder lagao!"
        assertTrue(HinglishTtsNormalizer.shouldUseHindiVoice(sample))
        val hindiReady = HinglishTtsNormalizer.prepareForHindiVoice(sample)
        assertTrue(hindiReady.contains("यार"))
        assertTrue(hindiReady.contains("कल"))
        assertTrue(hindiReady.contains("सुबह"))
        assertTrue(hindiReady.contains("DBMS"))
        assertTrue(hindiReady.contains("minutes"))
        assertFalse(hindiReady.contains("**"))

        val chunks = HinglishTtsNormalizer.splitSpeechChunks("First sentence. Second sentence here! Third clause?", maxChars = 28)
        assertEquals(3, chunks.size)

        val transliterated = HinglishTtsNormalizer.prepareForHindiVoice("kal main padhunga aur thakawat kam hogi DBMS pe")
        assertTrue(transliterated.contains("पढूँगा"))
        assertTrue(transliterated.contains("थकावट"))
        assertTrue(transliterated.contains("DBMS"))
    }

    @Test
    fun proactiveCheckInFollowUpMemoryAndEpisodePersistenceWorkCleanly() {
        val brain = buildRealBrain()
        val style = LocalStyle()
        brain.processChat("Mera naam Arnav hai.", style, emptyList(), now = now)

        // 1. Open-ended fallback uses CompositionalReplyEngine and tracks follow-up question
        val openResp = brain.processChat("random soch raha hoon yaar aaj", style, emptyList(), now = now)
        assertTrue("handled=${openResp.handledIntent}, reply=${openResp.reply}", openResp.openEndedFallback)
        assertNotNull(openResp.reply)

        // 2. Follow-up question memory + DialogueState persistence round-trip
        brain.dialogue.setLastQuestion("ASK_TOP_TASK")
        val answered = brain.processChat("OS assignment", style, emptyList(), now = now)
        assertTrue(answered.reply.orEmpty().contains("OS assignment"))
        val acceptedFocus = brain.processChat("haan laga do", style, emptyList(), now = now)
        assertNotNull(acceptedFocus.plan)
        assertEquals(SpokenReminder.kind, acceptedFocus.plan!!.kind)

        val serializedDlg = brain.dialogue.exportJson()
        val restoredDlg = DialogueState().apply { importJson(serializedDlg) }
        assertTrue(restoredDlg.turns().isNotEmpty())
        assertEquals(brain.dialogue.activeTopic, restoredDlg.activeTopic)

        // 3. Proactive post-exam check-in respects once-per-day guard
        val passedExam = listOf(
            OfflineBrain.LiveItem(10, "Exam", "DBMS Endsem", now.minusHours(3).toInstant().toEpochMilli(), false),
        )
        val checkIn = brain.buildProactiveCheckIn(passedExam, style, now, respectOncePerDay = true)
        assertNotNull(checkIn)
        assertTrue(checkIn!!.contains("Kaisa gaya", ignoreCase = true) || checkIn.contains("How did", ignoreCase = true))
        assertNull(brain.buildProactiveCheckIn(passedExam, style, now, respectOncePerDay = true))

        // 4. Multi-day timeline summary
        val summary = brain.processChat("Pichhle dino ka summary dikhao", style, emptyList(), now = now)
        assertEquals("ASK_HABITS", summary.handledIntent)
        assertTrue(summary.reply.orEmpty().contains(now.toLocalDate().toString()))

        // 5. Natural companion conversation ("how are you", "kaise ho tum", joke, fine reply)
        val howAreYou = brain.processChat("how are you", style, emptyList(), now = now).reply.orEmpty()
        assertFalse(howAreYou.contains("Balanced", ignoreCase = true))
        assertFalse(howAreYou.contains("I'm Task AI", ignoreCase = true))

        val kaiseHo = brain.processChat("kaise ho tum", style, emptyList(), now = now).reply.orEmpty()
        assertFalse(kaiseHo.contains("cloud bot", ignoreCase = true))

        val joke = brain.processChat("tell me a joke", style, emptyList(), now = now).reply.orEmpty()
        assertTrue(joke.contains("dark mode", ignoreCase = true) || joke.contains("KitKat", ignoreCase = true) || joke.contains("programmer", ignoreCase = true))
    }

    @Test
    fun multiTurnExamSlotFillingAsksSubjectAndTimeThenAutoCommitsExactAlarm() {
        val brain = buildRealBrain()
        val style = LocalStyle(customPrompt = "talk like my chill friend, call me bhai, keep replies crisp")

        // Turn 1: vague exam statement must ask subject cleanly (never save "kal mera exam hai" as alarm)
        val t1 = brain.processChat("kal mera exam hai", style, emptyList(), now = now)
        assertNull(t1.plan)
        assertFalse(t1.autoCommit)
        assertTrue(t1.reply.orEmpty().contains("subject", ignoreCase = true))

        // Turn 2: supply subject only -> asks time for alarm/reminder
        val t2 = brain.processChat("Data Structures", style, emptyList(), now = now)
        assertNull(t2.plan)
        assertFalse(t2.autoCommit)
        assertTrue(t2.reply.orEmpty().contains("Data Structures"))
        assertTrue(t2.reply.orEmpty().contains("baje", ignoreCase = true) || t2.reply.orEmpty().contains("time", ignoreCase = true))

        // Turn 3: supply morning time -> auto-commits exact 7:00:00 AM Voice alarm + clean Exam tracker
        val t3 = brain.processChat("subah 7 baje", style, emptyList(), now = now)
        assertTrue(t3.autoCommit)
        val alarm = requireNotNull(t3.plan)
        assertEquals(DeviceCommands.scheduledAlarm, alarm.kind)
        assertEquals("Data Structures Exam", alarm.title)
        val zdt = java.time.Instant.ofEpochMilli(requireNotNull(alarm.due)).atZone(now.zone)
        assertEquals(now.toLocalDate().plusDays(1), zdt.toLocalDate())
        assertEquals(7, zdt.hour)
        assertEquals(0, zdt.minute)
        assertEquals(0, zdt.second)
        val exam = requireNotNull(t3.extraPlan)
        assertEquals("Exam", exam.kind)
        assertEquals("Data Structures Exam", exam.title)

        // Zero-GK guard keeps assistant focused on personal schedule/tools
        val gk = brain.processChat("who invented the steam engine", style, emptyList(), now = now)
        assertNull(gk.plan)
        assertTrue(gk.reply.orEmpty().contains("personal", ignoreCase = true))

        // Exact natural Hinglish reminder from user bug screenshot (never triggers RAG lecture or stale reminder noise!)
        val dayNow = ZonedDateTime.parse("2026-12-02T16:18:00+05:30[Asia/Kolkata]")
        val staleItems = listOf(
            OfflineBrain.LiveItem(99, SpokenReminder.kind, "Focus complete: mera exam Parso date kya", dayNow.minusDays(1).toInstant().toEpochMilli(), false),
        )
        val natRem = brain.processChat(
            "remind karna aaj raat me 11 baje ki kal Mera oops ka exam hai",
            style,
            staleItems,
            now = dayNow,
        )
        assertTrue(natRem.autoCommit)
        val remPlan = requireNotNull(natRem.plan)
        assertEquals(SpokenReminder.kind, remPlan.kind)
        assertTrue(remPlan.title.contains("oops", ignoreCase = true))
        assertFalse(remPlan.title.contains("remind", ignoreCase = true))
        val remDue = java.time.Instant.ofEpochMilli(requireNotNull(remPlan.due)).atZone(dayNow.zone)
        assertEquals(dayNow.toLocalDate(), remDue.toLocalDate())
        assertEquals(23, remDue.hour)
        assertEquals(0, remDue.minute)
        assertFalse(natRem.reply.orEmpty().contains("Best time woh nahi", ignoreCase = true))
        assertFalse(natRem.reply.orEmpty().contains("Focus complete", ignoreCase = true))
    }

    @Test
    fun personalDatasetImporterParsesChatGptJsonAndStyleWithoutTrivia() {
        val sampleChatGptExport = """
            [
              {
                "title": "Daily routine",
                "mapping": {
                  "n1": {
                    "message": {
                      "author": {"role": "user"},
                      "content": {"parts": ["bhai mera naam Arnav hai aur main subah 7 baje uthta hu"]}
                    }
                  },
                  "n2": {
                    "message": {
                      "author": {"role": "assistant"},
                      "content": {"parts": ["Noted."]}
                    }
                  },
                  "n3": {
                    "message": {
                      "author": {"role": "user"},
                      "content": {"parts": ["who invented quantum physics and explain quantum theory"]}
                    }
                  },
                  "n4": {
                    "message": {
                      "author": {"role": "user"},
                      "content": {"parts": ["bhai mujhe raat ko DBMS padhna tough lagta hai"]}
                    }
                  }
                }
              }
            ]
        """.trimIndent()
        val imported = PersonalDatasetImporter.importRaw(sampleChatGptExport)
        assertEquals("ChatGPT Export", imported.detectedFormat)
        assertEquals(3, imported.parsedUserMessages)
        assertTrue(imported.styleSignature.contains("bhai"))
        assertTrue(imported.extractedMemories.any { it.contains("Arnav") })
        assertTrue(imported.extractedMemories.any { it.contains("DBMS", ignoreCase = true) })
        assertFalse(imported.extractedMemories.any { it.contains("quantum", ignoreCase = true) })
    }

    @Test
    fun memoryExtractorRejectsEmotionalStatesAndPreservesValidNamesAndLocations() {
        val falsePositives = listOf(
            "I am bored",
            "I am stuck",
            "I am sleepy",
            "I am hungry",
            "I am confused",
            "I am tired",
            "I am okay",
            "I am done",
            "I am at home",
            "I am going to library",
            "I'm really frustrated right now",
            "Call me later",
        )
        for (msg in falsePositives) {
            val facts = MemoryExtractor.extract(msg)
            assertFalse("Should not extract Name from '$msg': $facts", facts.any { it.slotKey == "identity.name" })
        }

        val hi = MemoryExtractor.extract("Mera naam Priya hai")
        assertTrue(hi.any { it.slotKey == "identity.name" && it.note == "Name: Priya" })

        val en = MemoryExtractor.extract("My name is Priya")
        assertTrue(en.any { it.slotKey == "identity.name" && it.note == "Name: Priya" })

        val withLoc = MemoryExtractor.extract("I am Priya from Delhi")
        assertTrue(withLoc.any { it.slotKey == "identity.name" && it.note == "Name: Priya" })
        assertTrue(withLoc.any { it.slotKey == "context.location" && it.note.contains("Delhi") })
    }

    @Test
    fun hinglishTtsNormalizerPreservesEnglishWordsWhileConvertingHinglish() {
        val englishWords = listOf(
            "data", "date", "create", "complete", "medicine", "routine", "website", "deadline",
            "accurate", "examine", "online", "offline", "question", "phone", "minute",
        )
        for (w in englishWords) {
            val out = HinglishTtsNormalizer.prepareForHindiVoice("kal $w check karna hai")
            assertTrue("English word '$w' was corrupted in '$out'", out.contains(w))
        }
        val devanagariCheck = HinglishTtsNormalizer.prepareForHindiVoice("kal main padhunga aur sochta hoon")
        assertTrue(devanagariCheck.contains("कल"))
        assertTrue(devanagariCheck.contains("पढूँगा"))
        assertTrue(devanagariCheck.contains("सोचता"))
    }

    @Test
    fun localStyleDynamicCallMeWorksWithoutHardcodedName() {
        val base = LocalStyle()
        assertEquals("Priya", base.correction("Call me Priya")?.address)
        assertEquals("Rahul", base.correction("mujhe Rahul bulao")?.address)
        assertEquals("sir", base.correction("call me sir")?.address)
        assertEquals("bhai", base.correction("mujhe bhai bulao")?.address)
        assertNull(base.correction("call me later"))
    }

    @Test
    fun relativeClockExamAutoCommitsWithVenueAndDailyBareErrandsHaveGuards() {
        val brain = buildRealBrain()
        val style = LocalStyle()
        val dayNow = ZonedDateTime.parse("2026-11-26T10:00:00+05:30[Asia/Kolkata]")

        // Single-turn relative day + clock exam auto-commits exact alarm + Exam with location preserved
        val examResp = brain.processChat("kal subah 7 baje mera DBMS exam hai in Room 204", style, emptyList(), now = dayNow)
        assertTrue(examResp.autoCommit)
        val alarm = requireNotNull(examResp.plan)
        assertEquals(DeviceCommands.scheduledAlarm, alarm.kind)
        assertTrue("Expected Room 204 in '${alarm.title}'", alarm.title.contains("Room 204"))
        assertTrue(alarm.title.contains("DBMS", ignoreCase = true))
        val zdt = java.time.Instant.ofEpochMilli(requireNotNull(alarm.due)).atZone(dayNow.zone)
        assertEquals(dayNow.toLocalDate().plusDays(1), zdt.toLocalDate())
        assertEquals(7, zdt.hour)
        assertEquals(0, zdt.minute)
        assertEquals("Exam", examResp.extraPlan?.kind)

        // Daily recurring & bare errands
        val dailyResp = brain.processChat("roz 2 pm medicine", style, emptyList(), now = dayNow)
        assertTrue(dailyResp.autoCommit)
        assertEquals(SpokenReminder.kind, dailyResp.plan?.kind)
        assertEquals("DAILY", dailyResp.plan?.recurrenceRule)
        assertEquals("medicine", dailyResp.plan?.title)

        val errandResp = brain.processChat("4:00 PM spiral binding", style, emptyList(), now = dayNow)
        assertTrue(errandResp.autoCommit)
        assertEquals(SpokenReminder.kind, errandResp.plan?.kind)
        assertNull(errandResp.plan?.recurrenceRule)
        assertEquals("spiral binding", errandResp.plan?.title)

        // Guards prevent false reminders on habits, past tense, and questions
        listOf(
            "I wake up at 7 am",
            "main 7 baje uthta hu",
            "my meeting was at 4 pm",
            "what happens at 4 pm?",
        ).forEach { guarded ->
            val r = brain.processChat(guarded, style, emptyList(), now = dayNow)
            assertNull("Should not schedule plan for '$guarded'", r.plan)
        }
    }

    @Test
    fun forgetMemoryAndHybridRagCacheAndDialogueReplaceWorkCleanly() {
        val brain = buildRealBrain()
        val style = LocalStyle()
        brain.processChat("Mera naam Priya hai aur DS matlab Data Structures.", style, emptyList(), now = now)
        brain.processChat("Mera goal GATE CS crack karna hai.", style, emptyList(), now = now)
        assertEquals("Data Structures", brain.rag.aliases()["ds"])

        brain.forgetMemory("Name: Priya", listOf("Goal: GATE CS crack karna"))
        brain.forgetMemory("ds means Data Structures", listOf("Goal: GATE CS crack karna"))
        assertNull(brain.rag.aliases()["ds"])
        assertFalse(brain.rag.episodeTexts().any { it.contains("Priya") })
        val afterForget = brain.processChat("kaise ho", style, emptyList(), now = now).reply.orEmpty()
        assertFalse("Forgotten name must not appear in '$afterForget'", afterForget.contains("Priya"))

        // DialogueState replaceLastAssistantTurn updates without double-recording
        val dlg = DialogueState()
        dlg.recordTurn("user", "hello", "NO_ACTION", "NEUTRAL", 1L)
        dlg.recordTurn("assistant", "draft", "NO_ACTION", "NEUTRAL", 2L)
        dlg.replaceLastAssistantTurn("final llm reply", "NO_ACTION", "NEUTRAL", 3L)
        assertEquals(2, dlg.turns().size)
        assertEquals("final llm reply", dlg.turns().last().text)

        // Verbal completion detects recently due SpokenReminder
        val recentReminder = OfflineBrain.LiveItem(42L, SpokenReminder.kind, "medicine", now.minusMinutes(2).toInstant().toEpochMilli(), false)
        val doneResp = brain.processChat("le li thank you", style, listOf(recentReminder), now = now)
        assertEquals(42L, doneResp.markDoneItem?.id)
        assertEquals("COMPLETE_REMINDER", doneResp.handledIntent)
    }

    @Test
    fun hybridRagCachesLiveDocsAndPrefiltersBeforeExternalEmbedder() {
        val dir = assetsDir()
        val svd = SvdEmbedder.load(
            File(dir, "svd_embedder.json").readText(),
            File(dir, "svd_embedder.bin").readBytes(),
        )
        var embedCalls = 0
        val rag = HybridRagEngine(svd = svd) { text ->
            embedCalls++
            FloatArray(8) { idx -> ((text.hashCode() + idx) % 17) / 17f }
        }.apply {
            loadDialogueBank(File(dir, "dialogue_bank.json").readText())
        }
        val liveDocs = (1..60).map { idx ->
            Triple("doc_$idx", "Task $idx study DBMS and OS notes chapter $idx", 1000L + idx)
        }
        rag.retrieve("DBMS notes", liveDocs, nowMillis = 2000L, topK = 5)
        // 1 query + at most 12 pre-filtered top candidates
        assertTrue("Expected <= 13 external embedder calls, got $embedCalls", embedCalls <= 13)

        val callsAfterFirst = embedCalls
        // Repeating retrieve + retrieveDialogue with same query & liveDocs hits cache (0 extra calls)
        rag.retrieve("DBMS notes", liveDocs, nowMillis = 2000L, topK = 5)
        rag.retrieveDialogue("DBMS notes", "NEUTRAL")
        assertEquals(callsAfterFirst, embedCalls)
    }

    @Test
    fun spokenTypoHinglishExamAndReminderPhrasesAutoCommitCleanlyWithoutRagOrStaleHijack() {
        val brain = buildRealBrain()
        val style = LocalStyle()
        val dayNow = ZonedDateTime.parse("2026-12-02T16:18:00+05:30[Asia/Kolkata]")
        val staleItems = listOf(
            OfflineBrain.LiveItem(1L, "Memory", "Focus complete: old focus sprint", dayNow.minusDays(2).toInstant().toEpochMilli(), false),
            OfflineBrain.LiveItem(2L, "Task", "Focus complete: OS study block", dayNow.minusDays(1).toInstant().toEpochMilli(), true),
        )

        // 1. Typo/spoken Hinglish exam phrase with pre-"ki" forget-prevention + second "kal"
        val os1 = brain.processChat(
            "kal me karna bhul naa rha 10 baje ki kal Mera paper os exam hai",
            style,
            staleItems,
            now = dayNow,
        )
        assertTrue("Expected autoCommit for OS exam phrase: $os1", os1.autoCommit)
        assertEquals(DeviceCommands.scheduledAlarm, os1.plan?.kind)
        assertEquals("OS Exam", os1.plan?.title)
        assertEquals("Exam", os1.extraPlan?.kind)
        assertEquals("OS Exam", os1.extraPlan?.title)
        val os1Due = java.time.Instant.ofEpochMilli(requireNotNull(os1.plan?.due)).atZone(dayNow.zone)
        assertEquals(dayNow.toLocalDate().plusDays(1), os1Due.toLocalDate())
        assertEquals(10, os1Due.hour)
        assertEquals(0, os1Due.minute)
        assertFalse(os1.reply.orEmpty().contains("Focus complete", ignoreCase = true))

        // 2. "kal subah 10 baje bhul na jau ki OS paper hai"
        val os2 = brain.processChat("kal subah 10 baje bhul na jau ki OS paper hai", style, staleItems, now = dayNow)
        assertTrue(os2.autoCommit)
        assertEquals("OS Exam", os2.plan?.title)
        assertEquals("Exam", os2.extraPlan?.kind)
        val os2Due = java.time.Instant.ofEpochMilli(requireNotNull(os2.plan?.due)).atZone(dayNow.zone)
        assertEquals(dayNow.toLocalDate().plusDays(1), os2Due.toLocalDate())
        assertEquals(10, os2Due.hour)

        // 3. Explicit earlier reminder time before "remind karna kal mera DBMS exam hai" -> today 23:00 Spoken reminder
        val dbmsRem = brain.processChat("aaj raat 11 baje remind karna kal mera DBMS exam hai", style, staleItems, now = dayNow)
        assertTrue(dbmsRem.autoCommit)
        assertEquals(SpokenReminder.kind, dbmsRem.plan?.kind)
        assertEquals("DBMS Exam", dbmsRem.plan?.title)
        val dbmsDue = java.time.Instant.ofEpochMilli(requireNotNull(dbmsRem.plan?.due)).atZone(dayNow.zone)
        assertEquals(dayNow.toLocalDate(), dbmsDue.toLocalDate())
        assertEquals(23, dbmsDue.hour)
        assertEquals(0, dbmsDue.minute)

        // 4. Assignment with forget-prevention phrase
        val assign = brain.processChat("kal 9 baje assignment submit karna bhool na jaaun", style, staleItems, now = dayNow)
        assertTrue(assign.autoCommit)
        assertEquals(DeviceCommands.scheduledAlarm, assign.plan?.kind)
        assertEquals("Assignment", assign.extraPlan?.kind)
        assertTrue("Expected Assignment in '${assign.plan?.title}'", assign.plan?.title.orEmpty().contains("Assignment", ignoreCase = true))
        assertFalse(assign.plan?.title.orEmpty().contains("bhool", ignoreCase = true))
        val assignDue = java.time.Instant.ofEpochMilli(requireNotNull(assign.plan?.due)).atZone(dayNow.zone)
        assertEquals(dayNow.toLocalDate().plusDays(1), assignDue.toLocalDate())
        assertEquals(9, assignDue.hour)
        assertEquals(0, assignDue.minute)

        // 5. Non-deadline forget-prevention reminder with separated "kal" and "10 baje"
        val doc = brain.processChat("kal me bhul na jau 10 baje doctor appointment hai", style, staleItems, now = dayNow)
        assertTrue(doc.autoCommit)
        assertEquals(SpokenReminder.kind, doc.plan?.kind)
        assertTrue("Expected Doctor appointment in '${doc.plan?.title}'", doc.plan?.title.orEmpty().equals("Doctor appointment", ignoreCase = true))
        val docDue = java.time.Instant.ofEpochMilli(requireNotNull(doc.plan?.due)).atZone(dayNow.zone)
        assertEquals(dayNow.toLocalDate().plusDays(1), docDue.toLocalDate())
        assertEquals(10, docDue.hour)
        assertEquals(0, docDue.minute)

        // 6. Speech typos (bje, exm, papr)
        val typoExm = brain.processChat("kal 10 bje OS exm hai", style, staleItems, now = dayNow)
        assertTrue(typoExm.autoCommit)
        assertEquals("OS Exam", typoExm.plan?.title)

        // 7. Stale activeSlotDraft and stale lastQuestion must not hijack a fresh Hinglish exam phrase
        brain.processChat("kal mera exam hai", style, staleItems, now = dayNow) // opens SUBJECT slot draft
        brain.dialogue.setLastQuestion("ASK_TOP_TASK")
        val freshAfterStale = brain.processChat(
            "kal me karna bhul naa rha 10 baje ki kal Mera paper os exam hai",
            style,
            staleItems,
            now = dayNow,
        )
        assertTrue(freshAfterStale.autoCommit)
        assertEquals("OS Exam", freshAfterStale.plan?.title)

        // 8. "Focus complete" memories/tasks are excluded from memory recall & RAG
        val recall = brain.processChat("What did I tell you about focus sprint?", style, staleItems, now = dayNow)
        assertFalse(recall.reply.orEmpty().contains("Focus complete", ignoreCase = true))
        val genericRecall = brain.processChat("show my memories", style, staleItems, now = dayNow)
        assertFalse(genericRecall.reply.orEmpty().contains("Focus complete", ignoreCase = true))
    }

    @Test
    fun hinglishTtsNormalizerSanitizesMarkdownAbbreviationsAndChunksCalmly() {
        val raw = "### [Exam] Plan • **OS Exam** | 10:30 AM — Room 204 → approx 45 mins, 1 hr 20 min total; revise 73.2% notes! [Guide](https://example.com)"
        val clean = HinglishTtsNormalizer.sanitizeForSpeech(raw)
        assertFalse(clean.contains("#"))
        assertFalse(clean.contains("**"))
        assertFalse(clean.contains("|"))
        assertFalse(clean.contains("→"))
        assertFalse(clean.contains("—"))
        assertFalse(clean.contains("https://"))
        assertFalse(clean.contains(".."))
        assertTrue(clean.contains("Exam:"))
        assertTrue(clean.contains("10:30 AM"))
        assertTrue(clean.contains("73.2%"))
        assertTrue(clean.contains("approximately 45 minutes"))
        assertTrue(clean.contains("1 hour 20 minutes"))
        assertTrue(clean.contains("Guide"))
        assertFalse(HinglishTtsNormalizer.hasDevanagari(clean))

        val longReply = "First calm sentence about your schedule today. Then a much longer second clause with several details, including morning revision notes, afternoon practice problems, and evening rest time so everything stays balanced."
        val chunks = HinglishTtsNormalizer.splitSpeechChunks(longReply)
        assertTrue("Expected >= 3 chunks, got ${chunks.size}: $chunks", chunks.size >= 3)
        assertTrue("Expected all chunks <= 135 chars, got ${chunks.map { it.length }}", chunks.all { it.length <= 135 })
    }
}
