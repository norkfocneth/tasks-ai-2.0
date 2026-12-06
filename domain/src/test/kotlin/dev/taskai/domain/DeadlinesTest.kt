package dev.taskai.domain

import java.time.*
import org.junit.Assert.*
import org.junit.Test

class DeadlinesTest {
    private val now = ZonedDateTime.parse("2026-01-31T11:00+05:30[Asia/Kolkata]")
    @Test fun monthAndIndianDate() {
        val a = Deadlines.parse("Assignment ek mahine baad", null,now)!!
        assertEquals(28,Instant.ofEpochMilli(a.due!!).atZone(now.zone).dayOfMonth)
        val b = Deadlines.parse("CodeFest 12/03/2026 5pm | Overnight · ₹50k","Hackathon",now)!!
        assertEquals(17, Instant.ofEpochMilli(b.due!!).atZone(now.zone).hour)
        assertTrue(b.title.contains("₹50k"))
        assertNull(Deadlines.parse("Maths 31/02/2026","Exam",now))
    }
    @Test fun reminderSeriesEndsAndSkipsMissedDays() {
        val end = now.plusDays(35)
        var cursor = now.toInstant().toEpochMilli()
        val offsets = mutableListOf<Long>()
        while(true) {
            cursor = Deadlines.next(end.toInstant().toEpochMilli(),cursor,now.zone) ?: break
            offsets.add(java.time.temporal.ChronoUnit.DAYS.between(Instant.ofEpochMilli(cursor).atZone(now.zone).toLocalDate(),end.toLocalDate()))
        }
        assertEquals(listOf(10L,5L,2L,1L,0L),offsets)
    }

    @Test fun preservesLocationStripsAwayAndParsesIndianBajeClock() {
        val gate = requireNotNull(Deadlines.parse("my GATE exam is 1 month away at IIT Delhi", "Exam", now))
        assertEquals("Exam", gate.kind)
        assertTrue("Expected venue preserved in '${gate.title}'", gate.title.contains("at IIT Delhi"))
        assertFalse("Expected 'away' stripped in '${gate.title}'", gate.title.contains("away", ignoreCase = true))
        assertEquals(now.toLocalDate().plusMonths(1), Instant.ofEpochMilli(gate.due!!).atZone(now.zone).toLocalDate())

        val dbms30 = requireNotNull(Deadlines.parse("DBMS exam in 30 days at LH-1", "Exam", now))
        assertTrue("Expected 'at LH-1' preserved in '${dbms30.title}'", dbms30.title.contains("at LH-1"))

        val kalExam = requireNotNull(Deadlines.parse("kal subah 7 baje mera DBMS exam hai in Room 204", "Exam", now))
        val zdt = Instant.ofEpochMilli(kalExam.due!!).atZone(now.zone)
        assertEquals(now.toLocalDate().plusDays(1), zdt.toLocalDate())
        assertEquals(7, zdt.hour)
        assertEquals(0, zdt.minute)
        assertTrue("Expected 'in Room 204' preserved in '${kalExam.title}'", kalExam.title.contains("in Room 204"))

        val idiom = requireNotNull(Deadlines.parse("parso dophar sawa 2 baje OS assignment submission", null, now))
        assertEquals("Assignment", idiom.kind)
        val idiomZdt = Instant.ofEpochMilli(idiom.due!!).atZone(now.zone)
        assertEquals(now.toLocalDate().plusDays(2), idiomZdt.toLocalDate())
        assertEquals(14, idiomZdt.hour)
        assertEquals(15, idiomZdt.minute)
    }

    @Test fun parsesHinglishForgetPreventionAndSpeechTyposCleanly() {
        val os1 = requireNotNull(Deadlines.parse("kal me karna bhul naa rha 10 baje ki kal Mera paper os exam hai", null, now))
        assertEquals("Exam", os1.kind)
        assertEquals("OS Exam", os1.title)
        val os1Zdt = Instant.ofEpochMilli(os1.due!!).atZone(now.zone)
        assertEquals(now.toLocalDate().plusDays(1), os1Zdt.toLocalDate())
        assertEquals(10, os1Zdt.hour)
        assertEquals(0, os1Zdt.minute)

        val os2 = requireNotNull(Deadlines.parse("kal subah 10 baje bhul na jau ki OS paper hai", null, now))
        assertEquals("Exam", os2.kind)
        assertEquals("OS Exam", os2.title)

        val assign = requireNotNull(Deadlines.parse("kal 9 baje assignment submit karna bhool na jaaun", null, now))
        assertEquals("Assignment", assign.kind)
        assertEquals("Submit Assignment", assign.title)
        val assignZdt = Instant.ofEpochMilli(assign.due!!).atZone(now.zone)
        assertEquals(now.toLocalDate().plusDays(1), assignZdt.toLocalDate())
        assertEquals(9, assignZdt.hour)

        val typo = requireNotNull(Deadlines.parse("kal 10 bje OS exm hai", null, now))
        assertEquals("Exam", typo.kind)
        assertEquals("OS Exam", typo.title)
    }
}
