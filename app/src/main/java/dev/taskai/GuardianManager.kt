package dev.taskai

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Permission-clean manager for Share-Capture telemetry and local user display name
 * without background NotificationListener, UsageStats, or Focus Sprint timers.
 */
internal object GuardianManager {
    private const val PREFS = "focus_guardian_prefs"
    private const val KEY_STATS_FOUND = "stats_captures_found"
    private const val KEY_STATS_LOCKED = "stats_captures_locked"
    private const val KEY_USER_NAME = "user_display_name"

    data class GuardianStats(
        val capturesFound: Int = 0,
        val capturesLocked: Int = 0,
    )

    private val _stats = MutableStateFlow(GuardianStats())
    val stats: StateFlow<GuardianStats> = _stats.asStateFlow()

    @Volatile private var hydrated = false

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun setUserName(context: Context, name: String) {
        val clean = name.trim().take(28)
        if (clean.isNotBlank()) prefs(context).edit().putString(KEY_USER_NAME, clean).apply()
    }

    fun clearUserName(context: Context) {
        prefs(context).edit().remove(KEY_USER_NAME).apply()
    }

    fun savedUserName(context: Context): String? =
        prefs(context).getString(KEY_USER_NAME, null)?.takeIf { it.isNotBlank() }

    fun hydrate(context: Context) {
        if (hydrated) return
        synchronized(this) {
            if (hydrated) return
            val p = prefs(context.applicationContext)
            _stats.value = GuardianStats(
                capturesFound = p.getInt(KEY_STATS_FOUND, 0),
                capturesLocked = p.getInt(KEY_STATS_LOCKED, 0),
            )
            hydrated = true
        }
    }

    fun recordCaptureFound(context: Context) {
        hydrate(context)
        val next = _stats.value.capturesFound + 1
        prefs(context).edit().putInt(KEY_STATS_FOUND, next).apply()
        _stats.value = _stats.value.copy(capturesFound = next)
    }

    fun recordCaptureLocked(context: Context) {
        hydrate(context)
        val next = _stats.value.capturesLocked + 1
        prefs(context).edit().putInt(KEY_STATS_LOCKED, next).apply()
        _stats.value = _stats.value.copy(capturesLocked = next)
    }

    internal fun resetForTests() {
        hydrated = false
        _stats.value = GuardianStats()
    }
}
