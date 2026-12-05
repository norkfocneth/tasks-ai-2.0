package dev.taskai.domain

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class DeviceCommandsTest {
    private val now = ZonedDateTime.parse("2026-11-25T16:00:00+05:30[Asia/Kolkata]")

    private fun plan(text: String) = (DeviceCommands.resolve(text, now) as DeviceCommands.Result.Ready).plan

    @Test fun alarmsHaveTheSameExactDateAcrossLanguages() {
        val expected = now.plusDays(1).withHour(6).withMinute(30).toInstant().toEpochMilli()
        listOf("Set an alarm for tomorrow at 6:30 AM", "kal subah 6:30 baje alarm laga do",
            "कल सुबह ६:३० बजे का अलार्म लगा दो।").forEach {
            assertEquals(it, expected, plan(it).due)
            assertEquals(it, DeviceCommands.scheduledAlarm, plan(it).kind)
        }
    }

    @Test fun acceptsAnExplicitPmReminderAndAnUnambiguous24HourAlarm() {
        assertEquals(now.withHour(17).withMinute(17).toInstant().toEpochMilli(),
            plan("remind me today at 5:17 pm for workout").due)
        assertEquals("workout", plan("आज शाम ५ बजे workout याद दिला दो।").title)
        assertEquals(now.withHour(18).withMinute(45).toInstant().toEpochMilli(),
            plan("set an alarm for today 18:45").due)
    }

    @Test fun clarifiesAmbiguousPeriodAndBindsTheDirectReply() {
        val question = DeviceCommands.resolve("set an alarm for tomorrow 6:30", now) as DeviceCommands.Result.Clarify
        assertEquals("AM or PM?", question.question)
        val resolved = DeviceCommands.completePeriod(requireNotNull(question.meridiemDraft), "nahi, PM")!!
        assertEquals(now.plusDays(1).withHour(18).withMinute(30).toInstant().toEpochMilli(), plan(resolved).due)
        assertNull(DeviceCommands.completePeriod(requireNotNull(question.meridiemDraft), "open ChatGPT"))
    }

    @Test fun conversationalAndUnsafeToGuessPhrasesNeverProduceAnAction() {
        listOf("how do I set an alarm?", "don't set an alarm at 5 PM", "set alarm for today 5 AM",
            "set alarm for tomorrow morning 5 PM", "I might need an alarm tomorrow 5 PM",
            "remind me 5:17 pm").forEach { text ->
            assertFalse(text, DeviceCommands.resolve(text, now) is DeviceCommands.Result.Ready)
        }
    }

    @Test fun keepsAppAndTaskCommandsOffline() {
        assertEquals(Plan("App", "Chat GPT"), plan("Chat GPT kholo"))
        assertEquals(Plan("Task", "finish assignment"), plan("add task finish assignment"))
        assertEquals("medicine", plan("set reminder for medicine at 2 pm").title)
        assertEquals(SpokenReminder.kind, plan("set reminder for medicine at 2 pm").kind)
        assertEquals("medicine", plan("set reminder for medicine in 15 minutes").title)
    }
}
