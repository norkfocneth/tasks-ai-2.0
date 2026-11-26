package dev.taskai.domain

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class PlannerTest {
    private val now = ZonedDateTime.parse("2026-11-24T23:50:00+05:30[Asia/Kolkata]")

    private fun plan(s: String) = Planner.parse(s, now)

    @Test
    fun taskKeepsTitleCase() {
        assertEquals(Plan("Task", "Review OOP"), plan("Add task Review OOP"))
    }

    @Test
    fun minutesCrossMidnight() {
        assertEquals(
            now.plusMinutes(20).toInstant().toEpochMilli(),
            plan("Remind me to study in 20 minutes")?.due,
        )
    }

    @Test
    fun noonAndMidnight() {
        assertEquals(
            now.plusDays(1).toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli(),
            plan("alarm at 12:00 am")?.due,
        )
        assertEquals(
            now.plusDays(1).toLocalDate().atTime(12, 0).atZone(now.zone).toInstant().toEpochMilli(),
            plan("alarm at 12:00 pm")?.due,
        )
    }

    @Test
    fun rejectImpossibleTimes() {
        listOf("alarm at 24:15", "alarm at 8:60", "alarm at 0:00 am", "remind me to eat in 0 hours")
            .forEach { assertNull(plan(it)) }
    }

    @Test
    fun casualMentionIsNotCommand() {
        assertNull(plan("How do I open Maps?"))
        assertNull(plan("add task "))
    }

    @Test
    fun rememberAndOpen() {
        assertEquals(Plan("Memory", "I like chai"), plan("Remember I like chai"))
        assertEquals(Plan("App", "Maps"), plan("open Maps"))
    }
}
