package dev.taskai.domain

import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenReminderTest {
    private val now = ZonedDateTime.parse("2026-11-25T17:16:00+05:30[Asia/Kolkata]")

    @Test fun timeFirstPromptFromScreenshot() {
        val plan = requireNotNull(SpokenReminder.parse("remind me today at 5:17 pm for workout", now))
        assertEquals("workout", plan.title)
        assertEquals(now.plusMinutes(1).toInstant().toEpochMilli(), plan.due)
    }

    @Test fun supportsBothWordOrdersAndExplicitTomorrow() {
        val due = now.plusDays(1).plusMinutes(1).toInstant().toEpochMilli()
        assertEquals(due, SpokenReminder.parse("Remind me to Work Out tomorrow at 5:17 PM", now)?.due)
        assertEquals(due, SpokenReminder.parse("Remind me at 5:17 p.m. tomorrow about Maths", now)?.due)
        assertEquals("Maths", SpokenReminder.parse("Remind me at 5:17 PM tomorrow about Maths", now)?.title)
        assertEquals(due, SpokenReminder.parse("Kal 5:17 pm Maths yaad dila dena", now)?.due)
    }

    @Test fun futureTimeTodayWorksWithoutRepeatingDay() {
        assertEquals(now.plusMinutes(1).toInstant().toEpochMilli(),
            SpokenReminder.parse("Remind me at 5:17 PM for workout", now)?.due)
    }

    @Test fun explainsPastAndAmbiguousTimesDifferently() {
        assertEquals(SpokenReminder.Problem.PAST_TIME,
            SpokenReminder.resolve("remind me today at 5:17 pm for workout", now.plusMinutes(2)).problem)
        assertEquals(SpokenReminder.Problem.AMBIGUOUS_TIME,
            SpokenReminder.resolve("remind me today at 5:17 for workout", now).problem)
        assertEquals(SpokenReminder.Problem.MISSING_SUBJECT,
            SpokenReminder.resolve("remind me today at 5:17 pm", now).problem)
    }
}
