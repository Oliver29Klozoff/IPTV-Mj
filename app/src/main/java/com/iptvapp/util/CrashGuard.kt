package com.iptvapp.util

import android.content.Context

/**
 * Breaks a crash-and-restart loop. MKTV can open a channel full screen on its own when it starts
 * (TV: Customize Home → Start on → Full-Screen Live TV). If that playback is what crashed, every
 * start crashed again, and the TV could only be rescued by clearing MKTV's data.
 *
 * A crash is noted synchronously by the crash handler (the process dies right after). The next
 * start is a "safe start": nothing opens full screen by itself. A process that stays up for a
 * minute counts as stable and clears the note. Settings, providers and favorites are untouched.
 */
object CrashGuard {
    private const val PREFS = "crash_guard"
    private const val KEY_STREAK = "streak"
    const val STABLE_AFTER_MS = 60_000L

    /** From the uncaught-exception handler: written now, the process is about to end. */
    fun recordCrash(context: Context) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putInt(KEY_STREAK, p.getInt(KEY_STREAK, 0) + 1).commit()
    }

    /** The last run ended in a crash, and nothing has run stably since. */
    fun safeStart(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_STREAK, 0) > 0

    /** This run stayed up long enough: back to normal starts. */
    fun markStable(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_STREAK, 0).apply()
    }
}
