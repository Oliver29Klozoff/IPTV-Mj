package com.iptvapp.util

import android.content.Context
import android.os.Process
import android.os.SystemClock
import com.iptvapp.IptvApplication

/**
 * How long opening MKTV and the guide took on this device, one line each in the playback log (it
 * goes with a debug report). Times and counts only.
 */
object OpenTimes {
    /** Work the first screen doesn't need waits this long after the app starts, so the two don't
     * share a slow device's storage and processor. */
    const val SETTLED_MS = 8_000L

    private var homeDone = false

    /** Home has something to show. Only the first time, and only when this start opened a screen. */
    fun homeShown(context: Context) {
        if (homeDone) return
        homeDone = true
        val ms = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
        if (ms in 0..60_000) IptvApplication.logPlaybackEvent(context, "OPENED: Home ready after $ms ms")
    }

    fun guideShown(context: Context, sinceElapsed: Long, channels: Int) =
        IptvApplication.logPlaybackEvent(context, "OPENED: guide with $channels channels after ${SystemClock.elapsedRealtime() - sinceElapsed} ms")
}
