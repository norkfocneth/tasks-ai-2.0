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

    @Test fun supportsNaturalSetReminderPhrasingAndRolloverWhenNoDaySpecified() {
        val med = requireNotNull(SpokenReminder.parse("set reminder for medicine at 2 pm", now))
        assertEquals("medicine", med.title)
        assertEquals(now.plusDays(1).withHour(14).withMinute(0).toInstant().toEpochMilli(), med.due)

        val hindiCard = requireNotNull(SpokenReminder.parse("medicine ka reminder 7 pm laga do", now))
        assertEquals("medicine", hindiCard.title)
        assertEquals(now.withHour(19).withMinute(0).toInstant().toEpochMilli(), hindiCard.due)
    }

    @Test fun supportsDailyRecurringAndBareTimeErrandsWithGuards() {
        val dailyEn = requireNotNull(SpokenReminder.parse("daily at 2 pm medicine", now))
        assertEquals("DAILY", dailyEn.recurrenceRule)
        assertEquals("medicine", dailyEn.title)

        val dailyHi = requireNotNull(SpokenReminder.parse("roz 2 pm medicine", now))
        assertEquals("DAILY", dailyHi.recurrenceRule)
        assertEquals("medicine", dailyHi.title)

        val harRoz = requireNotNull(SpokenReminder.parse("har roz subah 8 baje walk", now))
        assertEquals("DAILY", harRoz.recurrenceRule)
        assertEquals("walk", harRoz.title)
        assertEquals(8, java.time.Instant.ofEpochMilli(harRoz.due!!).atZone(now.zone).hour)

        val bareMed = requireNotNull(SpokenReminder.parse("2:00 PM medicine", now))
        assertEquals(null, bareMed.recurrenceRule)
        assertEquals("medicine", bareMed.title)

        val bareBind = requireNotNull(SpokenReminder.parse("4:00 PM spiral binding", now))
        assertEquals(null, bareBind.recurrenceRule)
        assertEquals("spiral binding", bareBind.title)

        val taskFirst = requireNotNull(SpokenReminder.parse("spiral binding at 6:00 PM", now))
        assertEquals("spiral binding", taskFirst.title)
        assertEquals(18, java.time.Instant.ofEpochMilli(taskFirst.due!!).atZone(now.zone).hour)

        assertEquals(null, SpokenReminder.parse("I wake up at 7 am", now))
        assertEquals(null, SpokenReminder.parse("meeting was at 4 pm", now))
        assertEquals(null, SpokenReminder.parse("what happens at 4 pm?", now))
    }
}
