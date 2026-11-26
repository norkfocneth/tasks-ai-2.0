package dev.taskai.domain

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class AlarmFollowUpTest {
    private val now = ZonedDateTime.parse("2026-11-26T21:00:00+05:30[Asia/Kolkata]")
    private val alarm = now.plusDays(1).withHour(6)
    private val target = AlarmFollowUp.Target(17, alarm.toInstant().toEpochMilli())

    @Test fun changesTheSameAlarmAndInheritsItsDayAndPeriod() {
        val result = AlarmFollowUp.resolve("Nahi, 6:30 kar do", now) { target } as DeviceCommands.Result.Ready
        assertEquals(AlarmFollowUp.move, result.plan.kind)
        assertEquals(17L, result.plan.targetId)
        assertEquals(target.due, result.plan.expectedDue)
        assertEquals(alarm.plusMinutes(30).toInstant().toEpochMilli(), result.plan.due)
    }

    @Test fun handlesRelativeTimeAndExplicitPeriod() {
        val delay = AlarmFollowUp.resolve("Usko aadha ghanta baad kar do", now) { target } as DeviceCommands.Result.Ready
        assertEquals(alarm.plusMinutes(30).toInstant().toEpochMilli(), delay.plan.due)
        val evening = AlarmFollowUp.resolve("Move the alarm to 6:30 PM", now) { target } as DeviceCommands.Result.Ready
        assertEquals(alarm.withHour(18).withMinute(30).toInstant().toEpochMilli(), evening.plan.due)
    }

    @Test fun cancellationRequiresAnIdentifiableAlarm() {
        assertTrue(AlarmFollowUp.resolve("Cancel my alarm", now) { null } is DeviceCommands.Result.Clarify)
        val result = AlarmFollowUp.resolve("Cancel my alarm", now) { target } as DeviceCommands.Result.Ready
        assertEquals(AlarmFollowUp.cancel, result.plan.kind)
        assertEquals(17L, result.plan.targetId)
        assertNull(result.plan.due)
    }

    @Test fun ignoresUnrelatedAndUnschedulableFollowUps() {
        assertEquals(DeviceCommands.Result.Unhandled, AlarmFollowUp.resolve("No thanks", now) { target })
        assertTrue(AlarmFollowUp.resolve("Move it to 27:00", now) { target } is DeviceCommands.Result.Clarify)
    }

    @Test fun extractsSearchWithoutChangingItsCase() {
        val action = DeviceCommands.resolve("YouTube pe GTA 6 ki videos dikhao", now) as DeviceCommands.Result.Ready
        assertEquals(Plan(DeviceCommands.youtubeSearch, "GTA 6"), action.plan)
        assertEquals(0, AppNames.rank("YouTube", "com.google.android.youtube", "YT"))
    }
}
