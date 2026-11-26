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
}
