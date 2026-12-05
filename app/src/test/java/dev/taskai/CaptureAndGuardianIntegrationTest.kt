package dev.taskai

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.taskai.domain.AmbientCaptureEngine
import dev.taskai.domain.SpokenReminder
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CaptureAndGuardianIntegrationTest {
    @Test
    fun captureCodecAndCaptureTelemetryWorkCleanlyWithoutFocusSprintOrSensitivePermissions() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val now = ZonedDateTime.parse("2026-11-28T20:00:00+05:30[Asia/Kolkata]")
        val candidate = requireNotNull(
            AmbientCaptureEngine.extractFromNotification(
                sourceApp = "Shared",
                sender = "Mentor",
                body = "kal 11 am project demo call hai",
                now = now,
            )
        )
        val encoded = CaptureStore.encodePayload(candidate)
        val decoded = requireNotNull(
            CaptureStore.decodeEntry(
                Entry(id = 42L, kind = CaptureStore.KIND_CAPTURED, text = encoded, due = candidate.dueMillis, done = false)
            )
        )
        assertEquals(42L, decoded.id)
        assertEquals(candidate.title, decoded.title)
        assertEquals("Shared · Mentor", decoded.sourceLabel)
        assertEquals(SpokenReminder.kind, decoded.suggestedKind)
        assertEquals(candidate.fingerprint, decoded.fingerprint)

        // Capture telemetry & dynamic user display name persistence
        GuardianManager.hydrate(ctx)
        GuardianManager.setUserName(ctx, "Priya")
        assertEquals("Priya", GuardianManager.savedUserName(ctx))

        GuardianManager.recordCaptureFound(ctx)
        GuardianManager.recordCaptureLocked(ctx)
        val stats = GuardianManager.stats.value
        assertTrue(stats.capturesFound >= 1)
        assertTrue(stats.capturesLocked >= 1)

        GuardianManager.clearUserName(ctx)
        assertNull(GuardianManager.savedUserName(ctx))
    }
}
