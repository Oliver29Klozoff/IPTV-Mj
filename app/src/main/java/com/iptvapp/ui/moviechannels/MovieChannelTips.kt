package com.iptvapp.ui.moviechannels

import android.content.Context

/** One-time tips on Movie Channels screens, each hidden for good once seen or dismissed. */
object MovieChannelTips {
    const val PLAY_NOW = "play_now"
    /** v8.36: Smart Channels can be built from actors, directors, genres, decades and ratings. */
    const val SMART_CHANNELS = "smart_channels"
    private const val PREFS = "movie_channel_tips"

    fun seen(context: Context, tip: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(tip, false)

    fun markSeen(context: Context, tip: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(tip, true).apply()
    }

    /** What Smart Channels are and how their rules work, for the HOW IT WORKS buttons. */
    fun explainSmart(activity: android.app.Activity) {
        android.app.AlertDialog.Builder(activity)
            .setTitle("Smart Channels")
            .setMessage(SMART_HELP)
            .setPositiveButton("OK", null)
            .show()
    }

    const val SMART_HELP =
        "A Smart Channel plays every movie on your providers that matches its rules, around the clock.\n\n" +
        "• Rules: actors, directors, genres, decades or exact years, a minimum rating, and words in the title. Advanced Filters leave actors, genres or words out, and choose which providers to play from.\n" +
        "• Any one choice inside a group is enough (Tom Hanks or Meg Ryan); every group you fill in must match (and a comedy, and from the 90s). For actors you can ask for all of them together instead.\n" +
        "• Or just describe it, like \u201c90s action movies with Bruce Willis rated over 7\u201d. MKTV shows how it read it before using it.\n\n" +
        "Actors and directors: providers only list them movie by movie, so MKTV checks a limited number of movies a day and the channel grows as it learns. Movies the provider says nothing about can't match people rules. Nothing is guessed.\n\n" +
        "Keeping up to date: new movies that match join from the next day's schedule, so what's on today never changes under you. Movies you untick in the preview stay out of that channel only; Not Interested keeps a movie off all your channels. Kids profiles still only see movies for kids.\n\n" +
        "SAVE & SEND TO TV sends the rules, not the movie list: the TV finds its own matches. A TV with an older MKTV shows the channel but plays nothing until it's updated."

    /** Someone made a Smart Channel: the tip about them isn't needed any more. */
    fun markSmartSeen(context: Context) = markSeen(context, SMART_CHANNELS)

    /**
     * Asks which kind of channel to make: a Smart Channel (rules) or one picked by hand. The first
     * time, the Smart Channel line says what's new.
     */
    fun chooseKind(activity: android.app.Activity, smart: () -> Unit, picked: () -> Unit) {
        val fresh = !seen(activity, SMART_CHANNELS)
        val items = arrayOf(
            (if (fresh) "NEW · " else "") + "Smart Channel\nActors, directors, genres, decades and ratings. It keeps itself up to date.",
            "Pick it yourself\nChosen movies and series, whole categories, favorites or title words.",
        )
        android.app.AlertDialog.Builder(activity)
            .setTitle("What kind of channel?")
            .setItems(items) { _, i -> if (i == 0) smart() else picked() }
            .setNegativeButton("CANCEL", null)
            .show()
    }
}
