package com.iptvapp.ui.moviechannels

import android.content.Context

/** One-time tips on Movie Channels screens, each hidden for good once seen or dismissed. */
object MovieChannelTips {
    const val PLAY_NOW = "play_now"
    private const val PREFS = "movie_channel_tips"

    fun seen(context: Context, tip: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(tip, false)

    fun markSeen(context: Context, tip: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(tip, true).apply()
    }
}
