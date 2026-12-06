package dev.taskai.domain

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class PersonalJarvisEnginesTest {
    @Test
    fun metricGraphExtractsTrendsDomainsAndProjectCursorWithJsonRoundTrip() {
        val g = PersonalMetricGraph()
        val t1 = 1_760_000_000_000L
        val t2 = t1 + 5 * 86_400_000L

        val first = g.observeAndExtractMetric("Aaj weight 74.2 hai", hinglish = true, nameSuffix = ", Kabir", nowMillis = t1)
        assertNotNull(first)
        assertEquals(74.2, first!!.sample.value, 0.001)
        assertNull(first.delta)

        val second = g.observeAndExtractMetric("Aaj weight 73.1 hai", hinglish = true, nameSuffix = ", Kabir", nowMillis = t2)
        assertNotNull(second)
        assertEquals(-1.1, second!!.delta!!, 0.05)
        assertTrue(second.reply.contains("1.1 kg kam"))
        assertEquals(SpokenReminder.kind, second.followUpOffer?.kind)

        val sleep = g.observeAndExtractMetric("aaj sirf 5 hours soya", hinglish = true, nameSuffix = "", nowMillis = t2)
        assertNotNull(sleep)
        assertEquals("sleep", sleep!!.sample.metric)
        assertTrue(sleep.reply.contains("neend thodi kam", ignoreCase = true))

        g.observeMemoryNote("Project TaskAI mein LinUCB RL engine pe chhoota tha", t2)
        assertEquals("TaskAI", g.activeProjectName)
        assertTrue(g.activeProjectCursor.contains("LinUCB", ignoreCase = true))
        assertTrue(g.domainCount() >= 2)

        val restored = PersonalMetricGraph().apply { loadJson(g.toJson()) }
        assertEquals(73.1, restored.latestMetric("weight")!!.value, 0.001)
        assertEquals(2, restored.history("weight").size)
        assertEquals("TaskAI", restored.activeProjectName)
        assertEquals(g.activeProjectCursor, restored.activeProjectCursor)
    }

    @Test
    fun habitSequencePredictorDetectsExamAfterLateStudyAndAfternoonResume() {
        val p = HabitSequencePredictor()
        val g = PersonalMetricGraph()
        val lateNight = ZonedDateTime.parse("2026-12-05T23:15:00+05:30[Asia/Kolkata]")
        val morningExam = ZonedDateTime.parse("2026-12-06T07:30:00+05:30[Asia/Kolkata]")

        p.observeTurn("PLAN_SCHEDULE", "dbms", lateNight.toInstant().toEpochMilli(), lateNight.zone)
        val liveExam = listOf(
            OfflineBrain.LiveItem(1L, "Exam", "DBMS Endsem", morningExam.plusHours(2).toInstant().toEpochMilli(), false),
        )
        val pred = p.predictNext(liveExam, g, hinglish = true, now = morningExam, nameSuffix = "")
        assertNotNull(pred)
        assertTrue(pred!!.headline.contains("naya chapter mat kholna", ignoreCase = true))

        val afternoon = ZonedDateTime.parse("2026-12-06T16:15:00+05:30[Asia/Kolkata]")
        g.observeMemoryNote("Project TaskAI mein Aurora UI pe chhoota tha", afternoon.toInstant().toEpochMilli())
        val predProj = p.predictNext(emptyList(), g, hinglish = true, now = afternoon, nameSuffix = "")
        assertNotNull(predProj)
        assertTrue(predProj!!.headline.contains("Aurora UI"))

        val roundTrip = HabitSequencePredictor().apply { loadJson(p.toJson()) }
        val pred2 = roundTrip.predictNext(liveExam, g, hinglish = true, now = morningExam, nameSuffix = "")
        assertNotNull(pred2)
    }

    @Test
    fun contextualBanditLinUcbLearnsPreferencesAndRunsSubMillisecond() {
        val bandit = ContextualBanditEngine()
        val lateStress = ZonedDateTime.parse("2026-12-05T23:30:00+05:30[Asia/Kolkata]")

        val t0 = System.nanoTime()
        repeat(60) {
            val chosen = bandit.selectArm(lateStress, "STRESSED_ANXIOUS", engagementSignal = 0.4)
            val reward = when (chosen) {
                ContextualBanditEngine.Arm.EMPATHY_FIRST -> 1.0
                ContextualBanditEngine.Arm.BRIEF_COMPANION -> 0.4
                else -> -1.0
            }
            bandit.recordReward(reward, "sim")
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        assertTrue("Expected < 25ms for 60 LinUCB turns, took $elapsedMs ms", elapsedMs < 25.0)

        assertEquals(60, bandit.totalUpdates)
        assertEquals(ContextualBanditEngine.Arm.EMPATHY_FIRST, bandit.selectArm(lateStress, "STRESSED_ANXIOUS", 0.4))
        assertEquals(-1.0, bandit.classifyFeedbackReward("chhota bol yaar"))
        assertEquals(1.0, bandit.classifyFeedbackReward("sahi bola mast advice"))

        val restored = ContextualBanditEngine().apply { loadStateJson(bandit.toJson()) }
        assertEquals(60, restored.totalUpdates)
        assertEquals(ContextualBanditEngine.Arm.EMPATHY_FIRST, restored.selectArm(lateStress, "STRESSED_ANXIOUS", 0.4))
    }

    @Test
    fun offlineBrainIntegratesMetricsRlAndSequencePredictorEndToEnd() {
        val brain = OfflineBrain()
        val style = LocalStyle(address = "Kabir")
        val now = ZonedDateTime.parse("2026-12-05T15:00:00+05:30[Asia/Kolkata]")

        val r1 = brain.processChat("Aaj weight 74.0 hai", style, emptyList(), now = now)
        assertEquals("ASK_HABITS", r1.handledIntent)
        val r2 = brain.processChat("Aaj weight 73.2 hai", style, emptyList(), now = now.plusDays(3))
        assertTrue(r2.reply.orEmpty().contains("0.8 kg kam"))

        val summary = brain.processChat("TaskAI kya seekha hai mere baare mein", style, emptyList(), now = now.plusDays(3))
        assertEquals("ASK_HABITS", summary.handledIntent)
        assertTrue(summary.reply.orEmpty().contains("73.2 kg"))
        assertFalse(summary.reply.orEmpty().contains("Jarvis", ignoreCase = true))

        val insights = brain.processChat("taskai insights", style, emptyList(), now = now.plusDays(3))
        assertEquals("ASK_HABITS", insights.handledIntent)
        assertFalse(insights.reply.orEmpty().contains("Jarvis", ignoreCase = true))

        // Schedule reply with sequence prediction uses "Next:" and never "Jarvis Next:"
        val afternoon = ZonedDateTime.parse("2026-12-06T16:15:00+05:30[Asia/Kolkata]")
        brain.metrics.observeMemoryNote("Project TaskAI mein Aurora UI pe chhoota tha", afternoon.toInstant().toEpochMilli())
        val items = listOf(OfflineBrain.LiveItem(1L, "Task", "Polish UI", afternoon.plusHours(3).toInstant().toEpochMilli(), false))
        val sched = brain.processChat("plan my day", style, items, now = afternoon)
        assertEquals("PLAN_SCHEDULE", sched.handledIntent)
        assertFalse(sched.reply.orEmpty().contains("Jarvis", ignoreCase = true))
        assertTrue(sched.reply.orEmpty().contains("Next:"))
    }
}
