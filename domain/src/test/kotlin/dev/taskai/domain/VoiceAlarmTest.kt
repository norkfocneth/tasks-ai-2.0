package dev.taskai.domain

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class VoiceAlarmTest {
    private val now = ZonedDateTime.parse("2026-11-25T16:00:00+05:30[Asia/Kolkata]")
    @Test fun exactTomorrowInEnglishAndHindi() {
        val due = now.plusDays(1).withHour(5)
        assertEquals(due, VoiceAlarm.parse("Set an alarm for tomorrow morning 5 AM.", now))
        assertEquals(due, VoiceAlarm.parse("कल सुबह ५ बजे का अलार्म लगा दो।", now))
    }
    @Test fun rejectsAmbiguousOrNonCommands() {
        listOf("set an alarm for 5", "don't set an alarm for 5 am", "set an alarm for today 5 am",
            "set an alarm for tomorrow morning 5 pm", "set an alarm for tomorrow 15 pm").forEach {
            assertNull(it, VoiceAlarm.parse(it, now))
        }
    }
    @Test fun waitsThroughShortPauseAndStopsOnLongOne() {
        val endpoint = VoiceEndpoint()
        repeat(14) { assertFalse(endpoint.frame(80.0, 1024)) }
        repeat(5) { assertFalse(endpoint.frame(1000.0, 1024)) }
        assertTrue(endpoint.heardSpeech)
        repeat(21) { assertFalse(endpoint.frame(80.0, 1024)) }
        assertTrue(endpoint.frame(80.0, 1024))
    }
    @Test fun silenceTimesOutWithoutSpeech() {
        val endpoint = VoiceEndpoint()
        repeat(109) { assertFalse(endpoint.frame(80.0, 1024)) }
        assertTrue(endpoint.frame(80.0, 1024))
        assertFalse(endpoint.heardSpeech)
    }
}
