package dev.taskai

import android.app.*
import android.content.*
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.*
import dev.taskai.domain.SpokenReminder
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ActiveSpokenAlert(
    val id: Long,
    val title: String,
    val due: Long,
    val isRecurring: Boolean,
    val triggeredAt: Long,
)

object Alerts {
    const val channel = "reminders"
    private const val voiceChannel = "voice_alarms"
    const val voiceKind = dev.taskai.domain.DeviceCommands.scheduledAlarm

    private val _activeProactiveAlert = MutableStateFlow<ActiveSpokenAlert?>(null)
    val activeProactiveAlert: StateFlow<ActiveSpokenAlert?> = _activeProactiveAlert.asStateFlow()

    private val _exactAlarmPromptNeeded = MutableStateFlow(false)
    val exactAlarmPromptNeeded: StateFlow<Boolean> = _exactAlarmPromptNeeded.asStateFlow()

    fun dismissExactAlarmPrompt() {
        _exactAlarmPromptNeeded.value = false
    }

    fun clearActiveProactiveAlert(id: Long? = null) {
        if (id == null || _activeProactiveAlert.value?.id == id) {
            _activeProactiveAlert.value = null
        }
    }

    suspend fun syncActiveProactiveAlert(app: TaskApp) {
        val existing = _activeProactiveAlert.value
        if (existing != null) {
            val row = app.rows.get(existing.id)
            if (row != null && !row.done && row.lastTriggeredAt != null) return
            _activeProactiveAlert.value = null
        }
        val now = System.currentTimeMillis()
        val pendingTriggered = app.rows.activeSpokenRows()
            .filter { !it.done && it.lastTriggeredAt != null && (now - it.lastTriggeredAt) in 0L..7_200_000L }
            .maxByOrNull { it.lastTriggeredAt ?: 0L }
            ?: return
        _activeProactiveAlert.value = ActiveSpokenAlert(
            id = pendingTriggered.id,
            title = app.openBodySafe(pendingTriggered.id, pendingTriggered.body),
            due = pendingTriggered.due ?: pendingTriggered.lastTriggeredAt!!,
            isRecurring = pendingTriggered.recurrenceRule == "DAILY",
            triggeredAt = pendingTriggered.lastTriggeredAt!!,
        )
    }

    fun canScheduleVoice(ctx: Context): Boolean {
        val alarms = ctx.getSystemService(AlarmManager::class.java)
        return Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
    }

    fun canNotifyVoice(ctx: Context): Boolean {
        channels(ctx)
        val channel = ctx.getSystemService(NotificationManager::class.java).getNotificationChannel(voiceChannel)
        return NotificationManagerCompat.from(ctx).areNotificationsEnabled() &&
            channel != null && channel.importance >= NotificationManager.IMPORTANCE_HIGH && channel.sound != null
    }

    internal fun requestCodeFor(id: Long, time: Long, action: String): Int =
        0x40000000 or (((id * 31L + time) * 31L + action.hashCode()).toInt() and 0x3FFFFFFF)

    fun scheduleVoice(ctx: Context, id: Long, time: Long) {
        val show = PendingIntent.getActivity(
            ctx,
            requestCodeFor(id, time, "voice_show"),
            Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val alarms = ctx.getSystemService(AlarmManager::class.java)
        try {
            alarms.setAlarmClock(
                AlarmManager.AlarmClockInfo(time, show),
                token(ctx, id, time, "voice_alarm"),
            )
        } catch (e: SecurityException) {
            _exactAlarmPromptNeeded.value = true
            throw e
        }
    }

    private val lock = Mutex()

    private fun alarmContext(app: TaskApp) =
        app.getSharedPreferences("device_alarm_context", Context.MODE_PRIVATE)

    private fun rememberDeviceAlarm(app: TaskApp, id: Long) {
        alarmContext(app).edit().putLong("id", id).putLong("at", System.currentTimeMillis()).apply()
    }

    suspend fun alarmTarget(app: TaskApp, now: Long): dev.taskai.domain.AlarmFollowUp.Target? = lock.withLock {
        val context = alarmContext(app)
        val recent = if (now - context.getLong("at", 0) in 0..600_000) {
            app.rows.get(context.getLong("id", -1))
        } else null
        val row = recent?.takeIf {
            it.kind == voiceKind && !it.done && !it.notified && (it.due ?: 0) > now
        } ?: app.rows.upcomingDeviceAlarms(now).singleOrNull()
        row?.due?.let { dev.taskai.domain.AlarmFollowUp.Target(row.id, it) }
    }

    suspend fun changeDeviceAlarm(app: TaskApp, id: Long, expected: Long, due: Long?) = lock.withLock {
        val row = app.rows.get(id)
        check(
            row != null && row.kind == voiceKind && !row.done && !row.notified &&
                row.due == expected && expected > System.currentTimeMillis()
        ) {
            "That alarm changed or already rang. Please select it again."
        }
        val alarms = app.getSystemService(AlarmManager::class.java)
        if (due == null) {
            app.rows.finish(id, "Canceled")
            alarms.cancel(token(app, id, expected, "voice_alarm"))
            alarmContext(app).edit().clear().apply()
        } else if (due != expected) {
            require(due > System.currentTimeMillis()) { "Choose a future time." }
            check(canScheduleVoice(app) && canNotifyVoice(app)) { "Enable exact alarms and audible alarm notifications." }
            check(app.rows.pendingVoiceAlarm(due) == null) { "Another Task AI alarm already uses that time." }
            scheduleVoice(app, id, due)
            if (app.rows.moveDeviceAlarm(id, expected, due) != 1) {
                alarms.cancel(token(app, id, due, "voice_alarm"))
                error("That alarm changed. Please select it again.")
            }
            alarms.cancel(token(app, id, expected, "voice_alarm"))
            rememberDeviceAlarm(app, id)
        }
    }

    suspend fun createDeviceAlarm(app: TaskApp, due: Long) = lock.withLock {
        require(due > System.currentTimeMillis()) { "That alarm time has passed." }
        check(canScheduleVoice(app)) {
            _exactAlarmPromptNeeded.value = true
            "Allow exact alarms before setting a Task AI alarm."
        }
        check(canNotifyVoice(app)) { "Enable audible Voice alarms notifications before setting a Task AI alarm." }
        val existing = app.rows.pendingVoiceAlarm(due)
        val id = existing ?: app.add(voiceKind, "Task AI alarm", due)
        try {
            scheduleVoice(app, id, due)
        } catch (e: SecurityException) {
            if (existing == null) app.rows.finish(id, "Scheduling failed")
            throw e
        }
        rememberDeviceAlarm(app, id)
        if (existing == null) runCatching { app.brain.recordItemCreated(id, voiceKind, "Task AI alarm", due) }
    }

    fun scheduleSpoken(ctx: Context, id: Long, at: Long) {
        val alarm = ctx.getSystemService(AlarmManager::class.java)
        val targetAt = maxOf(at, System.currentTimeMillis() + 500)
        val pi = token(ctx, id, at, "speak")
        if (canScheduleVoice(ctx)) {
            val show = PendingIntent.getActivity(
                ctx,
                requestCodeFor(id, at, "speak_show"),
                Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
            try {
                alarm.setAlarmClock(AlarmManager.AlarmClockInfo(targetAt, show), pi)
                return
            } catch (_: SecurityException) {
                _exactAlarmPromptNeeded.value = true
            }
        } else if (Build.VERSION.SDK_INT >= 31) {
            _exactAlarmPromptNeeded.value = true
        }
        runCatching { alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, targetAt, pi) }
    }

    suspend fun createSpoken(
        app: TaskApp,
        title: String,
        due: Long,
        recurrenceRule: String? = null,
    ): Long = lock.withLock {
        require(due > System.currentTimeMillis()) { "Choose a future time." }
        val id = app.add(SpokenReminder.kind, title, due, recurrenceRule = recurrenceRule)
        try {
            scheduleSpoken(app, id, due)
            runCatching { app.brain.recordItemCreated(id, SpokenReminder.kind, title, due) }
            id
        } catch (e: Exception) {
            app.rows.finish(id, "Scheduling failed")
            throw e
        }
    }

    suspend fun rescheduleSpoken(app: TaskApp, id: Long, due: Long) = lock.withLock {
        require(due > System.currentTimeMillis()) { "Choose a future time." }
        val row = app.rows.get(id)
        check(row != null && !row.done && row.kind == SpokenReminder.kind) { "That reminder is no longer active." }
        val old = row.nextAlert ?: requireNotNull(row.due)
        if (due != old) {
            scheduleSpoken(app, id, due)
            if (app.rows.rescheduleSpoken(id, due) == 0) {
                cancelSpoken(app, id, due)
                error("That reminder is no longer active.")
            }
            cancelSpoken(app, id, old)
        }
        clearActiveProactiveAlert(id)
        ReminderSpeechService.stopReminder(id)
        NotificationManagerCompat.from(app).cancel("task-$id", 1)
    }

    suspend fun snoozeSpoken(app: TaskApp, id: Long): Long? = lock.withLock {
        val row = app.rows.get(id) ?: return@withLock null
        if (row.done || row.kind != SpokenReminder.kind) return@withLock null
        val old = row.nextAlert ?: row.due
        val next = System.currentTimeMillis() + SpokenReminder.interval
        if (app.rows.snoozeSpoken(id, next) == 0) return@withLock null
        if (old != null && old != next) cancelSpoken(app, id, old)
        scheduleSpoken(app, id, next)
        runCatching { app.brain.recordItemSnoozed(SpokenReminder.kind) }
        clearActiveProactiveAlert(id)
        ReminderSpeechService.stopReminder(id)
        NotificationManagerCompat.from(app).cancel("task-$id", 1)
        next
    }

    suspend fun restoreSpoken(app: TaskApp, id: Long) = lock.withLock {
        val row = app.rows.get(id) ?: return@withLock
        if (row.done || row.kind != SpokenReminder.kind) return@withLock
        (row.nextAlert ?: row.due)?.let { scheduleSpoken(app, id, it) }
    }

    suspend fun finishSpoken(app: TaskApp, id: Long): Boolean = lock.withLock {
        val row = app.rows.get(id) ?: return@withLock false
        if (row.done || row.kind != SpokenReminder.kind) return@withLock false
        val title = app.openBodySafe(row.id, row.body)
        val prevAlert = row.nextAlert ?: row.due
        if (row.recurrenceRule == "DAILY" && row.due != null) {
            val zone = ZoneId.systemDefault()
            val nowZdt = ZonedDateTime.now(zone)
            var nextDue = Instant.ofEpochMilli(row.due).atZone(zone)
            do {
                nextDue = nextDue.plusDays(1)
            } while (!nextDue.isAfter(nowZdt))
            val nextDueMs = nextDue.toInstant().toEpochMilli()
            app.rows.advanceRecurringSpoken(id, nextDueMs)
            if (prevAlert != null && prevAlert != nextDueMs) cancelSpoken(app, id, prevAlert)
            runCatching { scheduleSpoken(app, id, nextDueMs) }
            runCatching { app.brain.recordItemCompleted(id, row.kind, title, row.due, skipped = false) }
        } else {
            app.rows.finish(id, "Done")
            runCatching { app.brain.recordItemCompleted(id, row.kind, title, row.due, skipped = false) }
            prevAlert?.let { cancelSpoken(app, id, it) }
        }
        clearActiveProactiveAlert(id)
        ReminderSpeechService.stopReminder(id)
        NotificationManagerCompat.from(app).cancel("task-$id", 1)
        true
    }

    private fun cancelSpoken(ctx: Context, id: Long, at: Long) {
        ctx.getSystemService(AlarmManager::class.java).cancel(token(ctx, id, at, "speak"))
    }

    suspend fun dueSpoken(app: TaskApp, id: Long, at: Long): String? = lock.withLock {
        val row = app.rows.get(id) ?: return@withLock null
        if (row.done || row.kind != SpokenReminder.kind || (row.nextAlert ?: row.due) != at) return@withLock null
        val repeat = row.nextAlert != null
        val now = System.currentTimeMillis()
        val next = now + SpokenReminder.interval
        if (app.rows.markSpokenTriggered(id, at, next, now) == 0) return@withLock null
        val repeatScheduled = runCatching { scheduleSpoken(app, id, next) }.isSuccess
        val title = app.openBodySafe(row.id, row.body)
        _activeProactiveAlert.value = ActiveSpokenAlert(
            id = id,
            title = title,
            due = row.due ?: at,
            isRecurring = row.recurrenceRule == "DAILY",
            triggeredAt = now,
        )
        val open = PendingIntent.getActivity(
            app,
            requestCodeFor(id, at, "spoken_open"),
            Intent(app, MainActivity::class.java)
                .setAction(MainActivity.OPEN_SPOKEN_REMINDER)
                .setData(Uri.parse("taskai://spoken/$id")).putExtra("spoken_id", id)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val nm = NotificationManagerCompat.from(app)
        if (nm.areNotificationsEnabled()) {
            nm.notify(
                "task-$id",
                1,
                NotificationCompat.Builder(app, channel)
                    .setSmallIcon(R.drawable.orb_notification)
                    .setContentTitle(if (row.recurrenceRule == "DAILY") "Daily spoken reminder" else "Spoken reminder")
                    .setContentText(title)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_REMINDER)
                    .setOnlyAlertOnce(false)
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setContentIntent(open)
                    .addAction(0, "Done · Thanks", token(app, id, at, "done"))
                    .addAction(0, "Snooze 5 min", token(app, id, at, "spoken_snooze"))
                    .addAction(0, "Pick time", open)
                    .setSubText(if (repeatScheduled) "Repeats every 5 min until done" else "Open app to manage repeat")
                    .build(),
            )
        }
        val lead = run {
            val prefix = GuardianManager.savedUserName(app)?.let { "Hey $it" } ?: "Hey"
            if (repeat) "$prefix, checking in." else "$prefix,"
        }
        val reminder = if (title.equals("work out", true) || title.equals("workout", true)) {
            "It's time for your workout."
        } else {
            "Reminder: $title."
        }
        "$lead $reminder Mark it done, or choose another time."
    }

    fun channels(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(
                NotificationChannel(channel, "Reminders", NotificationManager.IMPORTANCE_HIGH)
            )
        val sound = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(voiceChannel, "Voice alarms", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(
                    sound,
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ALARM).build(),
                )
            }
        )
    }

    private fun token(ctx: Context, id: Long, time: Long, action: String): PendingIntent {
        val i =
            Intent(ctx, DueReceiver::class.java)
                .setAction(action)
                .setData(Uri.parse("taskai://reminder/$id/$time/$action"))
                .putExtra("id", id)
                .putExtra("due", time)
        return PendingIntent.getBroadcast(
            ctx,
            requestCodeFor(id, time, action),
            i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    fun schedule(ctx: Context, id: Long, time: Long) {
        val alarms = ctx.getSystemService(AlarmManager::class.java)
        val targetAt = maxOf(System.currentTimeMillis() + 500, time)
        val pi = token(ctx, id, time, "deliver")
        if (canScheduleVoice(ctx)) {
            val show = PendingIntent.getActivity(
                ctx,
                requestCodeFor(id, time, "deliver_show"),
                Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
            try {
                alarms.setAlarmClock(AlarmManager.AlarmClockInfo(targetAt, show), pi)
                return
            } catch (_: SecurityException) {
                _exactAlarmPromptNeeded.value = true
            }
        } else if (Build.VERSION.SDK_INT >= 31) {
            _exactAlarmPromptNeeded.value = true
        }
        runCatching { alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, targetAt, pi) }
    }

    suspend fun finish(app: TaskApp, id: Long, skip: Boolean = false) =
        lock.withLock {
            app.rows.get(id)?.let { row ->
                app.rows.finish(id, if (skip) "Skipped" else if (row.kind == "Hackathon") "Registered" else "Done")
                runCatching { app.brain.recordItemCompleted(id, row.kind, app.openBodySafe(row.id, row.body), row.due, skipped = skip) }
                (row.nextAlert ?: row.due)?.let {
                    app.getSystemService(AlarmManager::class.java)
                        .cancel(token(app, id, it, if (row.kind == voiceKind) "voice_alarm" else "deliver"))
                }
                NotificationManagerCompat.from(app).cancel("task-$id", 1)
            }
        }

    suspend fun handle(app: TaskApp, id: Long, time: Long, action: String) {
        if (action == "lock_capture") {
            CaptureStore.lockIn(app, id)
            return
        }
        if (action == "dismiss_capture") {
            CaptureStore.dismiss(app, id)
            return
        }
        if (action == "spoken_snooze") {
            snoozeSpoken(app, id)
            return
        }
        if (action == "done" || action == "skip") {
            if (!finishSpoken(app, id)) finish(app, id, action == "skip")
            return
        }
        lock.withLock {
            val r = app.rows.get(id) ?: return
            val staged = r.kind in dev.taskai.domain.Deadlines.kinds
            if (r.done || (if (staged) r.nextAlert else r.due) != time) return
            val nm = NotificationManagerCompat.from(app)
            val bodyText = app.openBodySafe(r.id, r.body)
            if (r.kind == voiceKind && action == "voice_alarm") {
                if (!r.notified && canNotifyVoice(app)) {
                    val notification = NotificationCompat.Builder(app, voiceChannel)
                        .setSmallIcon(R.drawable.orb_notification).setContentTitle("Task AI alarm")
                        .setContentText(bodyText).setCategory(NotificationCompat.CATEGORY_ALARM)
                        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setAutoCancel(true)
                        .addAction(0, "Dismiss", token(app, id, time, "done")).build()
                    nm.notify("task-$id", 1, notification)
                    app.rows.notified(id, time)
                }
                return
            }
            if (action == "snooze") {
                val next = System.currentTimeMillis() + 600000
                if (app.rows.snooze(id, time, next) > 0) {
                    runCatching { app.brain.recordItemSnoozed(r.kind) }
                    schedule(app, id, next)
                    nm.cancel("task-$id", 1)
                }
            } else if (
                !r.notified &&
                    nm.areNotificationsEnabled() &&
                    app.getSystemService(NotificationManager::class.java)
                        .getNotificationChannel(channel)
                        ?.importance != NotificationManager.IMPORTANCE_NONE
            ) {
                val open =
                    PendingIntent.getActivity(
                        app,
                        requestCodeFor(id, time, "open"),
                        Intent(app, MainActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                val countdown = if (staged) dev.taskai.domain.Deadlines.countdown(requireNotNull(r.due)) else ""
                val builder =
                    NotificationCompat.Builder(app, channel)
                        .setSmallIcon(R.drawable.orb_notification)
                        .setContentTitle(if (staged) r.kind + " · " + countdown else "Task AI reminder")
                        .setContentText(bodyText)
                        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                        .setContentIntent(open)
                        .setAutoCancel(true)
                        .addAction(0, if (r.kind == "Hackathon") "Registered" else "Done", token(app, id, time, "done"))
                if (r.kind == "Hackathon") builder.addAction(0, "Skip", token(app, id, time, "skip"))
                if (!staged) builder.addAction(0, "Snooze 10 min", token(app, id, time, "snooze"))
                nm.notify("task-$id", 1, builder.build())
                if (staged) {
                    val next = dev.taskai.domain.Deadlines.next(requireNotNull(r.due), maxOf(time, System.currentTimeMillis()))
                    if (app.rows.advance(id, time, next) > 0 && next != null) schedule(app, id, next)
                    speakAdvanceDeadlineIfAudible(app, bodyText, countdown)
                } else app.rows.notified(id, time)
            } else if (staged) {
                val next = dev.taskai.domain.Deadlines.next(requireNotNull(r.due), maxOf(time, System.currentTimeMillis()))
                if (app.rows.advance(id, time, next) > 0 && next != null) schedule(app, id, next)
                speakAdvanceDeadlineIfAudible(app, bodyText, dev.taskai.domain.Deadlines.countdown(requireNotNull(r.due)))
            }
        }
    }

    private fun speakAdvanceDeadlineIfAudible(app: TaskApp, bodyText: String, countdown: String) {
        val audio = app.getSystemService(AudioManager::class.java)
        val notifMgr = app.getSystemService(NotificationManager::class.java)
        val dnd = notifMgr.currentInterruptionFilter
        val audible = audio.ringerMode == AudioManager.RINGER_MODE_NORMAL &&
            (dnd == NotificationManager.INTERRUPTION_FILTER_ALL || dnd == NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
        if (!audible) return
        val cleanBody = bodyText.replace('\n', ' ').replace("·", ",").replace(Regex("""\s+"""), " ").trim()
        if (cleanBody.isBlank()) return
        val prefix = GuardianManager.savedUserName(app)?.let { "Hey $it," } ?: "Hey,"
        val spokenLine = when {
            countdown.equals("Aaj", true) -> "$prefix your $cleanBody is today."
            countdown.equals("Kal", true) -> "$prefix your $cleanBody is tomorrow."
            countdown.endsWith("din", true) -> {
                val days = countdown.removeSuffix("din").trim()
                "$prefix your $cleanBody is in $days days."
            }
            else -> "$prefix reminder for $cleanBody."
        }
        ReminderSpeechService.speakText(app, spokenLine)
    }
}

class RestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        RestoreWorker.enqueue(context)
    }
}

class RestoreWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val app = applicationContext as TaskApp
        app.rows.pending().forEach { row ->
            val due = row.nextAlert ?: row.due ?: return@forEach
            if (row.kind == SpokenReminder.kind) {
                runCatching { Alerts.restoreSpoken(app, row.id) }
            } else if (row.kind == Alerts.voiceKind) {
                if (due > System.currentTimeMillis() && Alerts.canScheduleVoice(app)) {
                    runCatching { Alerts.scheduleVoice(app, row.id, due) }
                }
            } else Alerts.schedule(app, row.id, due)
        }
        return Result.success()
    }

    companion object {
        fun enqueue(ctx: Context) {
            WorkManager.getInstance(ctx)
                .enqueueUniqueWork(
                    "restore-reminders",
                    ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<RestoreWorker>().build(),
                )
        }
    }
}

class DueReceiver : BroadcastReceiver() {
    companion object {
        internal const val WAKELOCK_TAG = "TaskAI:DueReceiver"
        internal const val WAKELOCK_TIMEOUT_MS = 60_000L

        private fun releaseWakeLock(wl: PowerManager.WakeLock?) {
            if (wl != null) {
                runCatching {
                    if (wl.isHeld) wl.release()
                }
            }
        }
    }

    override fun onReceive(ctx: Context, i: Intent) {
        val pm = ctx.getSystemService(PowerManager::class.java)
        val wl = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG)?.apply {
                setReferenceCounted(false)
                acquire(WAKELOCK_TIMEOUT_MS)
            }
        }.getOrNull()
        var asyncDelegated = false
        try {
            if (i.action == "speak") {
                val app = ctx.applicationContext as TaskApp
                val id = i.getLongExtra("id", -1)
                val due = i.getLongExtra("due", 0)
                val started = runCatching {
                    androidx.core.content.ContextCompat.startForegroundService(
                        ctx,
                        Intent(ctx, ReminderSpeechService::class.java).putExtra("id", id).putExtra("due", due),
                    )
                }.isSuccess
                if (!started) {
                    val pending = goAsync()
                    asyncDelegated = true
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                        try {
                            Alerts.dueSpoken(app, id, due)
                        } finally {
                            releaseWakeLock(wl)
                            pending.finish()
                        }
                    }
                }
                return
            }
            if (i.action == "voice_alarm" || i.action == "deliver") {
                val action = i.action!!
                val pending = goAsync()
                asyncDelegated = true
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    try {
                        Alerts.handle(
                            ctx.applicationContext as TaskApp,
                            i.getLongExtra("id", -1),
                            i.getLongExtra("due", 0),
                            action,
                        )
                    } finally {
                        releaseWakeLock(wl)
                        pending.finish()
                    }
                }
                return
            }
            val data =
                workDataOf(
                    "id" to i.getLongExtra("id", -1),
                    "due" to i.getLongExtra("due", 0),
                    "action" to i.action,
                )
            val request =
                OneTimeWorkRequestBuilder<DueWorker>()
                    .setInputData(data)
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build()
            WorkManager.getInstance(ctx).enqueue(request)
        } finally {
            if (!asyncDelegated) {
                releaseWakeLock(wl)
            }
        }
    }
}

class DueWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val info =
            NotificationCompat.Builder(applicationContext, Alerts.channel)
                .setSmallIcon(R.drawable.orb_notification)
                .setContentTitle("Checking reminder")
                .build()
        return ForegroundInfo(9, info)
    }

    override suspend fun doWork(): Result {
        Alerts.handle(
            applicationContext as TaskApp,
            inputData.getLong("id", -1),
            inputData.getLong("due", 0),
            inputData.getString("action") ?: return Result.failure(),
        )
        return Result.success()
    }
}
