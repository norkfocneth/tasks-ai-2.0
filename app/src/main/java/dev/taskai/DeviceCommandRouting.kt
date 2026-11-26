package dev.taskai

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.taskai.domain.AlarmFollowUp
import dev.taskai.domain.DeviceCommands
import java.time.ZonedDateTime

internal suspend fun resolveDeviceCommand(
    app: TaskApp,
    text: String,
    now: ZonedDateTime,
): DeviceCommands.Result {
    val direct = DeviceCommands.resolve(text, now)
    if (direct != DeviceCommands.Result.Unhandled) return direct
    val target = AlarmFollowUp.resolve(text, now) { null }
    if (target == DeviceCommands.Result.Unhandled) return target
    val alarm = Alerts.alarmTarget(app, now.toInstant().toEpochMilli())
    return AlarmFollowUp.resolve(text, now) { alarm }
}

internal fun openYouTubeSearch(context: Context, query: String): Boolean {
    val url = Uri.Builder().scheme("https").authority("www.youtube.com")
        .appendPath("results").appendQueryParameter("search_query", query).build()
    return try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url).setPackage("com.google.android.youtube"))
        true
    } catch (_: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, url))
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}
