package dev.taskai

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.taskai.domain.AmbientCaptureEngine
import dev.taskai.domain.Deadlines
import dev.taskai.domain.SpokenReminder
import java.time.ZonedDateTime
import org.json.JSONObject

/**
 * Encrypted queue + notification action bridge for zero-friction captured commitments
 * (from notifications, shared images/text, and background screenshot OCR scans).
 */
internal object CaptureStore {
    const val KIND_CAPTURED = "Captured"
    private const val CAPTURE_CHANNEL = "captured_commitments"
    private const val DEDUP_PREFS = "captured_fingerprints"
    private const val DEDUP_TTL_MS = 12 * 3_600_000L

    data class CapturedCommit(
        val id: Long,
        val title: String,
        val suggestedKind: String,
        val dueMillis: Long?,
        val sourceLabel: String,
        val snippet: String,
        val fingerprint: String,
    )

    fun encodePayload(candidate: AmbientCaptureEngine.CaptureCandidate): String =
        JSONObject()
            .put("title", candidate.title)
            .put("suggestedKind", candidate.suggestedKind)
            .put("sourceLabel", candidate.sourceLabel)
            .put("snippet", candidate.snippet)
            .put("fingerprint", candidate.fingerprint)
            .apply { candidate.dueMillis?.let { put("due", it) } }
            .toString()

    fun decodeEntry(entry: Entry): CapturedCommit? {
        if (entry.kind != KIND_CAPTURED) return null
        return runCatching {
            val obj = JSONObject(entry.text)
            val title = obj.optString("title").trim().ifBlank { return null }
            CapturedCommit(
                id = entry.id,
                title = title,
                suggestedKind = obj.optString("suggestedKind", SpokenReminder.kind),
                dueMillis = entry.due ?: if (obj.has("due")) obj.optLong("due") else null,
                sourceLabel = obj.optString("sourceLabel", "Auto-Captured"),
                snippet = obj.optString("snippet"),
                fingerprint = obj.optString("fingerprint"),
            )
        }.getOrNull()
    }

    private fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CAPTURE_CHANNEL, "Auto-Captured Commitments", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    private fun isRecentlySeen(context: Context, fingerprint: String, nowMs: Long): Boolean {
        val p = context.getSharedPreferences(DEDUP_PREFS, Context.MODE_PRIVATE)
        val seenAt = p.getLong(fingerprint, 0L)
        if (seenAt > 0L && (nowMs - seenAt) < DEDUP_TTL_MS) return true
        // Opportunistic prune when map grows
        if (p.all.size > 120) {
            p.edit().apply {
                p.all.forEach { (k, v) -> if ((v as? Long ?: 0L) < nowMs - DEDUP_TTL_MS) remove(k) }
            }.apply()
        }
        p.edit().putLong(fingerprint, nowMs).apply()
        return false
    }

    suspend fun enqueueCandidate(
        app: TaskApp,
        candidate: AmbientCaptureEngine.CaptureCandidate,
        postNotification: Boolean = true,
    ): Long? {
        val nowMs = System.currentTimeMillis()
        if (isRecentlySeen(app, candidate.fingerprint, nowMs)) return null
        val existingActive = app.rows.activeCaptures().any { row ->
            runCatching { JSONObject(app.vault.open(row.body)).optString("fingerprint") == candidate.fingerprint }.getOrDefault(false)
        }
        if (existingActive) return null

        val encoded = encodePayload(candidate)
        val rowId = app.add(KIND_CAPTURED, encoded, candidate.dueMillis)
        GuardianManager.recordCaptureFound(app)
        if (postNotification) postCaptureNotification(app, rowId, candidate)
        return rowId
    }

    private fun postCaptureNotification(
        app: TaskApp,
        rowId: Long,
        candidate: AmbientCaptureEngine.CaptureCandidate,
    ) {
        val nm = NotificationManagerCompat.from(app)
        if (!nm.areNotificationsEnabled()) return
        ensureChannel(app)

        val dueText = candidate.dueMillis?.let { " · ${timestamp(it)}" }.orEmpty()
        val openIntent = PendingIntent.getActivity(
            app,
            rowId.toInt(),
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val lockIntent = PendingIntent.getBroadcast(
            app,
            (rowId * 3 + 1).toInt(),
            Intent(app, DueReceiver::class.java)
                .setAction("lock_capture")
                .setData(Uri.parse("taskai://capture/lock/$rowId"))
                .putExtra("id", rowId)
                .putExtra("due", candidate.dueMillis ?: 0L),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val dismissIntent = PendingIntent.getBroadcast(
            app,
            (rowId * 3 + 2).toInt(),
            Intent(app, DueReceiver::class.java)
                .setAction("dismiss_capture")
                .setData(Uri.parse("taskai://capture/dismiss/$rowId"))
                .putExtra("id", rowId)
                .putExtra("due", 0L),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val notif = NotificationCompat.Builder(app, CAPTURE_CHANNEL)
            .setSmallIcon(R.drawable.orb_notification)
            .setContentTitle("Captured from ${candidate.sourceLabel}")
            .setContentText("${candidate.title}$dueText")
            .setStyle(NotificationCompat.BigTextStyle().bigText("${candidate.title}$dueText\n\"${candidate.snippet}\""))
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .addAction(0, "Lock In", lockIntent)
            .addAction(0, "Dismiss", dismissIntent)
            .build()
        runCatching { nm.notify("capture-$rowId", 2, notif) }
    }

    /** Locks a captured item into a persistent Spoken Reminder / Deadline / Task cleanly. */
    suspend fun lockIn(app: TaskApp, rowId: Long): String? {
        val row = app.rows.get(rowId) ?: return null
        if (row.kind != KIND_CAPTURED) return null
        val commit = decodeEntry(Entry(row.id, row.kind, app.vault.open(row.body), row.due, row.done))
            ?: return null

        val nowMs = System.currentTimeMillis()
        val futureDue = commit.dueMillis?.takeIf { it > nowMs + 15_000L } ?: (nowMs + 15 * 60_000L)

        if (commit.suggestedKind in Deadlines.kinds) {
            val next = Deadlines.next(futureDue, nowMs)
            val newId = app.rows.insert(
                RowData(kind = commit.suggestedKind, body = app.vault.seal(commit.title), due = futureDue, nextAlert = next)
            )
            next?.let { Alerts.schedule(app, newId, it) }
            runCatching { app.brain.recordItemCreated(newId, commit.suggestedKind, commit.title, futureDue) }
        } else if (Alerts.canScheduleVoice(app) && NotificationManagerCompat.from(app).areNotificationsEnabled()) {
            Alerts.createSpoken(app, commit.title, futureDue)
        } else {
            val newId = app.add("Task", commit.title, futureDue)
            runCatching { app.brain.recordItemCreated(newId, "Task", commit.title, futureDue) }
        }
        app.rows.dismissCaptured(rowId)
        NotificationManagerCompat.from(app).cancel("capture-$rowId", 2)
        GuardianManager.recordCaptureLocked(app)
        return commit.title
    }

    suspend fun dismiss(app: TaskApp, rowId: Long) {
        app.rows.dismissCaptured(rowId)
        NotificationManagerCompat.from(app).cancel("capture-$rowId", 2)
    }

    suspend fun scanImageUri(
        app: TaskApp,
        uri: Uri,
        sourceLabel: String = "Screenshot",
        postNotification: Boolean = false,
    ): List<AmbientCaptureEngine.CaptureCandidate> {
        val text = runCatching { sheetText(app, uri) }.getOrDefault("").trim()
        if (text.isBlank()) return emptyList()
        val candidates = AmbientCaptureEngine.extractFromOcrText(sourceLabel, text, ZonedDateTime.now())
        for (c in candidates) {
            enqueueCandidate(app, c, postNotification = postNotification)
        }
        return candidates
    }
}
