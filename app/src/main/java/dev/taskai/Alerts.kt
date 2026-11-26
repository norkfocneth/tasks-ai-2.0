package dev.taskai

import android.app.*
import android.content.*
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.*
import kotlinx.coroutines.launch
import dev.taskai.domain.SpokenReminder
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object Alerts {
    const val channel = "reminders"
    private const val voiceChannel = "voice_alarms"
    const val voiceKind = dev.taskai.domain.DeviceCommands.scheduledAlarm
    fun canScheduleVoice(ctx: Context): Boolean {
        val alarms = ctx.getSystemService(AlarmManager::class.java)
        return android.os.Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
    }

    fun canNotifyVoice(ctx: Context): Boolean {
        channels(ctx)
        val channel = ctx.getSystemService(NotificationManager::class.java).getNotificationChannel(voiceChannel)
        return NotificationManagerCompat.from(ctx).areNotificationsEnabled() &&
            channel != null && channel.importance >= NotificationManager.IMPORTANCE_HIGH && channel.sound != null
    }

    fun scheduleVoice(ctx: Context, id: Long, time: Long) {
        val show = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        ctx.getSystemService(AlarmManager::class.java).setAlarmClock(AlarmManager.AlarmClockInfo(time, show),
            token(ctx, id, time, "voice_alarm"))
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
        check(row != null && row.kind == voiceKind && !row.done && !row.notified &&
            row.due == expected && expected > System.currentTimeMillis()) {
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
        check(canScheduleVoice(app)) { "Allow exact alarms before setting a Task AI alarm." }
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
        alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(at, System.currentTimeMillis() + 500),
            token(ctx, id, at, "speak"))
    }

    suspend fun createSpoken(app: TaskApp, title: String, due: Long) = lock.withLock {
        require(due > System.currentTimeMillis()) { "Choose a future time." }
        check(canScheduleVoice(app)) { "Allow exact alarms in Settings → Spoken reminders." }
        check(NotificationManagerCompat.from(app).areNotificationsEnabled()) { "Allow notifications to use spoken reminders." }
        val id = app.add(SpokenReminder.kind, title, due)
        try {
            scheduleSpoken(app, id, due)
            runCatching { app.brain.recordItemCreated(id, SpokenReminder.kind, title, due) }
        } catch (e: Exception) {
            app.rows.finish(id, "Scheduling failed")
            throw e
        }
    }

    suspend fun rescheduleSpoken(app: TaskApp, id: Long, due: Long) = lock.withLock {
        require(due > System.currentTimeMillis()) { "Choose a future time." }
        require(canScheduleVoice(app)) { "Allow exact alarms in Settings → Spoken reminders." }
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
        ReminderSpeechService.stopReminder(id)
        NotificationManagerCompat.from(app).cancel("task-$id", 1)
    }

    suspend fun restoreSpoken(app: TaskApp, id: Long) = lock.withLock {
        val row = app.rows.get(id) ?: return@withLock
        if (row.done || row.kind != SpokenReminder.kind || !canScheduleVoice(app)) return@withLock
        (row.nextAlert ?: row.due)?.let { scheduleSpoken(app, id, it) }
    }

    suspend fun finishSpoken(app: TaskApp, id: Long): Boolean = lock.withLock {
        val row = app.rows.get(id) ?: return@withLock false
        if (row.done || row.kind != SpokenReminder.kind) return@withLock false
        app.rows.finish(id, "Done")
        runCatching { app.brain.recordItemCompleted(id, row.kind, app.vault.open(row.body), row.due, skipped = false) }
        (row.nextAlert ?: row.due)?.let { cancelSpoken(app, id, it) }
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
        val next = System.currentTimeMillis() + SpokenReminder.interval
        if (app.rows.advanceSpoken(id, at, next) == 0) return@withLock null
        val repeatScheduled = runCatching { scheduleSpoken(app, id, next) }.isSuccess
        val title = app.vault.open(row.body)
        val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java)
            .setAction(MainActivity.OPEN_SPOKEN_REMINDER)
            .setData(Uri.parse("taskai://spoken/$id")).putExtra("spoken_id", id)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val nm = NotificationManagerCompat.from(app)
        if (nm.areNotificationsEnabled()) {
            nm.notify("task-$id", 1, NotificationCompat.Builder(app, channel)
                .setSmallIcon(R.drawable.orb_notification).setContentTitle("Spoken reminder")
                .setContentText(title).setOnlyAlertOnce(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(open)
                .addAction(0, "Done", token(app, id, at, "done"))
                .addAction(0, "Snooze 5 min", token(app, id, at, "spoken_snooze"))
                .addAction(0, "Pick a time", open)
                .setSubText(if (repeatScheduled) "Repeats until done" else "Repeat needs exact alarm access")
                .build())
        }
        val lead = if (repeat) "Hello sir, checking in." else "Hello sir."
        val reminder = if (title.equals("work out", true) || title.equals("workout", true))
            "It's time for your workout." else "Reminder: $title."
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
                setSound(sound, android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_ALARM).build())
            })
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
            0,
            i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    fun schedule(ctx: Context, id: Long, time: Long) {
        ctx.getSystemService(AlarmManager::class.java)
            .setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                maxOf(System.currentTimeMillis() + 500, time),
                token(ctx, id, time, "deliver"),
            )
    }

    suspend fun finish(app: TaskApp, id: Long, skip: Boolean = false) =
        lock.withLock {
            app.rows.get(id)?.let { row ->
                app.rows.finish(id, if(skip) "Skipped" else if(row.kind=="Hackathon") "Registered" else "Done")
                runCatching { app.brain.recordItemCompleted(id, row.kind, app.vault.open(row.body), row.due, skipped = skip) }
                (row.nextAlert ?: row.due)?.let {
                    app.getSystemService(AlarmManager::class.java)
                        .cancel(token(app, id, it, if (row.kind == voiceKind) "voice_alarm" else "deliver"))
                }
                NotificationManagerCompat.from(app).cancel("task-$id", 1)
            }
        }

    suspend fun handle(app: TaskApp, id: Long, time: Long, action: String) {
        if (action == "spoken_snooze") {
            runCatching { app.brain.recordItemSnoozed(SpokenReminder.kind) }
            runCatching { rescheduleSpoken(app, id, System.currentTimeMillis() + SpokenReminder.interval) }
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
            if (r.kind == voiceKind && action == "voice_alarm") {
                if (!r.notified && canNotifyVoice(app)) {
                    val notification = NotificationCompat.Builder(app, voiceChannel)
                        .setSmallIcon(R.drawable.orb_notification).setContentTitle("Task AI alarm")
                        .setContentText(app.vault.open(r.body)).setCategory(NotificationCompat.CATEGORY_ALARM)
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
                        0,
                        Intent(app, MainActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                val builder =
                    NotificationCompat.Builder(app, channel)
                        .setSmallIcon(R.drawable.orb_notification)
                        .setContentTitle(if (staged) r.kind + " · " + dev.taskai.domain.Deadlines.countdown(requireNotNull(r.due)) else "Task AI reminder")
                        .setContentText(app.vault.open(r.body))
                        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                        .setContentIntent(open)
                        .setAutoCancel(true)
                        .addAction(0, if(r.kind == "Hackathon") "Registered" else "Done", token(app, id, time, "done"))
                if (r.kind=="Hackathon") builder.addAction(0,"Skip",token(app,id,time,"skip"))
                if (!staged) builder.addAction(0, "Snooze 10 min", token(app, id, time, "snooze"))
                nm.notify("task-$id", 1, builder.build())
                if (staged) {
                    val next = dev.taskai.domain.Deadlines.next(requireNotNull(r.due), maxOf(time,System.currentTimeMillis()))
                    if (app.rows.advance(id,time,next)>0 && next != null) schedule(app,id,next)
                } else app.rows.notified(id, time)
            }
        }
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
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action == "speak") {
            val app = ctx.applicationContext as TaskApp
            val id = i.getLongExtra("id", -1)
            val due = i.getLongExtra("due", 0)
            val started = runCatching {
                androidx.core.content.ContextCompat.startForegroundService(ctx,
                    Intent(ctx, ReminderSpeechService::class.java).putExtra("id", id).putExtra("due", due))
            }.isSuccess
            if (!started) {
                val pending = goAsync()
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    try { Alerts.dueSpoken(app, id, due) } finally { pending.finish() }
                }
            }
            return
        }
        if (i.action == "voice_alarm") {
            val pending = goAsync()
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                try {
                    Alerts.handle(ctx.applicationContext as TaskApp, i.getLongExtra("id", -1),
                        i.getLongExtra("due", 0), "voice_alarm")
                } finally {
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
