package dev.taskai.domain

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class AmbientCaptureEngineTest {
    private val now = ZonedDateTime.parse("2026-11-28T16:30:00+05:30[Asia/Kolkata]")

    @Test
    fun extractsHinglishMeetingCallsMedicineAndBillsFromNotifications() {
        val callHit = requireNotNull(
            AmbientCaptureEngine.extractFromNotification(
                sourceApp = "WhatsApp",
                sender = "Rahul",
                body = "kal 4 pm call karte hain proposal ke liye",
                now = now,
            )
        )
        assertTrue(callHit.title.contains("Rahul"))
        assertEquals(SpokenReminder.kind, callHit.suggestedKind)
        assertEquals(now.plusDays(1).withHour(16).withMinute(0).toInstant().toEpochMilli(), callHit.dueMillis)

        val medHit = requireNotNull(
            AmbientCaptureEngine.extractFromNotification(
                sourceApp = "Messages",
                sender = "Mom",
                body = "take medicine at 9 pm",
                now = now,
            )
        )
        assertEquals(now.withHour(21).withMinute(0).toInstant().toEpochMilli(), medHit.dueMillis)

        val billHit = requireNotNull(
            AmbientCaptureEngine.extractFromNotification(
                sourceApp = "Gmail",
                sender = "BSES Power",
                body = "Electricity bill payment due on 30 Nov 2026",
                now = now,
            )
        )
        assertEquals(SpokenReminder.kind, billHit.suggestedKind)
        assertNotNull(billHit.dueMillis)
    }

    @Test
    fun blocksOtpsPromosAndTrivialChatBanter() {
        assertNull(AmbientCaptureEngine.extractFromNotification("Messages", "HDFCBK", "Your OTP is 492817 for transaction", now))
        assertNull(AmbientCaptureEngine.extractFromNotification("Swiggy", "Swiggy", "Flat 50% off coupon tonight only!", now))
        assertNull(AmbientCaptureEngine.extractFromNotification("WhatsApp", "Aman", "haan ok", now))
        assertNull(AmbientCaptureEngine.extractFromNotification("WhatsApp", "Aman", "missed voice call", now))
    }

    @Test
    fun extractsDeadlinesAndDeduplicatesFromOcrScreenshots() {
        val ocr = """
            DBMS Endsem Exam 29 Nov 2026 9:00 AM
            DBMS Endsem Exam 29 Nov 2026 9:00 AM
            OS Assignment submission tomorrow 6 pm
        """.trimIndent()
        val hits = AmbientCaptureEngine.extractFromOcrText("Screenshot", ocr, now)
        assertEquals(2, hits.size)
        assertTrue(hits.any { it.suggestedKind == "Exam" && it.title.contains("DBMS", ignoreCase = true) })
        assertTrue(hits.any { it.suggestedKind == "Assignment" && it.title.contains("OS", ignoreCase = true) })
    }
}
