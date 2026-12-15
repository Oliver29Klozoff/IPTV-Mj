package com.iptvapp.data.moviechannels

import kotlin.math.ln

/**
 * Smart Movie Channels' choice of what a regular movie channel plays, before the schedule engine
 * ([MovieChannelSchedule.lineup]) times it. Free of Android so it can be tested.
 *
 * Which movies may play is decided by [SmartPrefs.allows]. Which come up first is a weighted draw:
 * a favoured decade, a provider-listed popular film, a well-rated one or (when asked) a newer one
 * weighs more, but every allowed movie keeps a chance, so the channel doesn't play the same top
 * titles over and over. The draw is seeded by the channel and the day, so every device and every
 * reopen gets the same schedule.
 *
 * Repeats: with [SmartPrefs.reduceRepeats] a draw is shared by up to [MAX_EPOCH_DAYS] days, each
 * day carrying on [PER_DAY] titles further down it, so a movie doesn't come back within those days
 * unless the channel has too few to fill them.
 */
object SmartSelection {

    /** What's known about one movie (null = unknown). */
    data class Facts(val year: Int?, val rating: Double?, val popular: Boolean)

    /**
     * The most titles one schedule day can hold (24 h of the shortest running time the schedule
     * accepts), so the next day never starts on one already shown, however short the films.
     */
    // The longest schedule day: 25 hours, when the clocks go back.
    const val PER_DAY = 25 * 3600 / MovieChannelSchedule.MIN_SEC
    const val MAX_EPOCH_DAYS = 7

    /** How strongly a movie is favoured: 1 for an ordinary one, up to about 7. */
    fun weight(f: Facts, prefs: SmartPrefs): Double {
        var w = 1.0
        if (prefs.favoursDecade(f.year)) w += 1.5
        if (prefs.preferPopular && f.popular) w += 1.5
        // Above 6/10 counts; an unknown rating is neither good nor bad.
        if (prefs.preferRated && f.rating != null && f.rating > 6.0) w += (f.rating - 6.0) / 2.0
        if (prefs.preferNewer && f.year != null) w += (f.year - 1980).coerceIn(0, 50) / 25.0
        return w
    }

    /**
     * [items] in a weighted random order that depends only on their ids, weights and [seed]: each
     * gets the key ln(u) / weight for its own u (Efraimidis–Spirakis), highest first.
     */
    fun <T> weightedOrder(items: List<T>, id: (T) -> String, weight: (T) -> Double, seed: Long): List<T> =
        items.map { item ->
            val key = id(item)
            val u = unit(mix(seed * 31 + stableHash(key))).coerceIn(1e-12, 1.0)
            Triple(item, ln(u) / weight(item).coerceAtLeast(0.01), key)
        }.sortedWith(compareByDescending<Triple<T, Double, String>> { it.second }.thenBy { it.third }).map { it.first }

    /**
     * What [channelKey] plays on [day], first to last: a weighted draw shared by the days of its
     * stretch (see the class notes), started where the day before left off.
     */
    fun <T> dayOrder(
        items: List<T>,
        id: (T) -> String,
        weight: (T) -> Double,
        channelKey: String,
        day: Long,
        reduceRepeats: Boolean,
    ): List<T> {
        val n = items.size
        if (n == 0) return emptyList()
        val days = stretchDays(n, reduceRepeats)
        val stretch = Math.floorDiv(day, days.toLong())
        val order = weightedOrder(items, id, weight, MovieChannelSchedule.seed("$channelKey#smart", stretch))
        val offset = (((day - stretch * days) * PER_DAY) % n).toInt()
        return if (offset == 0) order else order.drop(offset) + order.take(offset)
    }

    /** How many days share one draw: enough films for each of them, at most a week. */
    fun stretchDays(poolSize: Int, reduceRepeats: Boolean): Int =
        if (!reduceRepeats) 1 else (poolSize / PER_DAY).coerceIn(1, MAX_EPOCH_DAYS)

    /** SplitMix64: neighbouring seeds give unrelated numbers (java.util.Random's first draws don't). */
    private fun mix(x0: Long): Long {
        var z = x0 + -7046029254386353131L
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }

    /** A number in [0, 1) from [bits]. */
    private fun unit(bits: Long): Double = (bits ushr 11).toDouble() / (1L shl 53).toDouble()

    /** A hash that is the same on every device (String.hashCode is defined by the language). */
    private fun stableHash(s: String): Long = s.hashCode().toLong()
}
