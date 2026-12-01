package com.iptvapp.data.moviechannels

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Movie Channels' schedule: which title a channel shows when, worked out from the clock alone so
 * every device (and every reopen) agrees without storing anything.
 *
 * A channel's day runs from [DAY_START_HOUR] (5 a.m.) to 5 a.m. the next day. Its titles are put in
 * an order fixed by the channel and the day, then played back to back with their real running
 * times; one without a known running time gets a default ([DEFAULT_MOVIE_SEC] for a movie,
 * [DEFAULT_EPISODE_SEC] for an episode). The day's last title stops at 5 a.m., when the next day's
 * line-up starts.
 */
object MovieChannelSchedule {

    const val DAY_START_HOUR = 5
    const val DEFAULT_MOVIE_SEC = 2 * 3600
    const val DEFAULT_EPISODE_SEC = 45 * 60
    /** Running times outside this are someone's typo (a trailer's 0:02, or 900 hours): use the default. */
    const val MIN_SEC = 10 * 60
    const val MAX_SEC = 5 * 3600

    data class Slot<T>(val item: T, val startMs: Long, val endMs: Long) {
        fun contains(ms: Long) = ms in startMs until endMs
        fun progressMs(nowMs: Long) = (nowMs - startMs).coerceIn(0L, endMs - startMs)
    }

    /** The start (5 a.m.) of the schedule day [nowMs] falls in. */
    fun dayStartMs(nowMs: Long, zone: ZoneId): Long {
        val local = Instant.ofEpochMilli(nowMs).atZone(zone)
        var date = local.toLocalDate()
        if (local.hour < DAY_START_HOUR) date = date.minusDays(1)
        return date.atTime(DAY_START_HOUR, 0).atZone(zone).toInstant().toEpochMilli()
    }

    /** The day after [dayStartMs]'s day, at 5 a.m. (23 or 25 hours on a clock change). */
    fun nextDayStartMs(dayStartMs: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(dayStartMs).atZone(zone).toLocalDate().plusDays(1)
            .atTime(DAY_START_HOUR, 0).atZone(zone).toInstant().toEpochMilli()

    /** A number for the schedule day, the same everywhere for the same date. */
    fun dayNumber(dayStartMs: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(dayStartMs).atZone(zone).toLocalDate().toEpochDay()

    fun dateOf(dayNumber: Long): LocalDate = LocalDate.ofEpochDay(dayNumber)

    /**
     * [items] in the order [channelKey] plays them on [day]. Sorted by [key] first, so the order
     * doesn't depend on how the database happened to return them. A title added to or removed from
     * the category changes the shuffle, so [MovieChannels] keeps each day's line-up once built
     * rather than reshuffling what's on after a catalog refresh.
     */
    fun <T> order(items: List<T>, key: (T) -> String, channelKey: String, day: Long): List<T> {
        val sorted = items.sortedBy(key)
        return sorted.shuffled(java.util.Random(seed(channelKey, day)))
    }

    /** A stable seed: String.hashCode is defined by the language, not the device. */
    fun seed(channelKey: String, day: Long): Long = channelKey.hashCode().toLong() * 1_000_003L + day

    /** A running time as used: the default when unknown or implausible. */
    fun usableSec(sec: Int?, defaultSec: Int): Int = if (sec == null || sec < MIN_SEC || sec > MAX_SEC) defaultSec else sec

    /**
     * Plays [order] back to back from [startMs] until [endMs], starting over at the top if the
     * list runs out first; the last title is cut at [endMs]. [durationSec] gives each title's
     * running time (null = unknown, [defaultSec] is used). Asked once per slot, in order, so a
     * caller can look running times up only as far as the day actually reaches.
     */
    suspend fun <T> lineup(
        order: List<T>,
        startMs: Long,
        endMs: Long,
        defaultSec: Int,
        durationSec: suspend (T) -> Int?,
    ): List<Slot<T>> {
        if (order.isEmpty() || endMs <= startMs) return emptyList()
        val slots = ArrayList<Slot<T>>()
        var at = startMs
        var i = 0
        while (at < endMs) {
            val item = order[i % order.size]
            val sec = usableSec(durationSec(item), defaultSec)
            val end = minOf(at + sec * 1000L, endMs)
            slots += Slot(item, at, end)
            at = end
            i++
        }
        return slots
    }

    /** The slot playing at [nowMs], or null when the line-up doesn't cover it. */
    fun <T> playingAt(slots: List<Slot<T>>, nowMs: Long): Slot<T>? = slots.firstOrNull { it.contains(nowMs) }

    /** The slot after the one playing at [nowMs]. */
    fun <T> nextAfter(slots: List<Slot<T>>, nowMs: Long): Slot<T>? {
        val i = slots.indexOfFirst { it.contains(nowMs) }
        return if (i < 0) null else slots.getOrNull(i + 1)
    }

    /** A field that is always seconds (`duration_secs`): "900", 900 or "900.0", or null. */
    fun parseSeconds(raw: String?): Int? = raw?.trim()?.toDoubleOrNull()?.toInt()?.takeIf { it > 0 }

    /**
     * "1:52:30", "112 min", "01:52", "6750" (seconds) or "112" (minutes): a provider's running time
     * in seconds, or null when it can't be read.
     */
    fun parseDuration(raw: String?): Int? {
        val s = raw?.trim()?.lowercase() ?: return null
        if (s.isEmpty()) return null
        if (':' in s) {
            val parts = s.split(':').map { it.trim().toIntOrNull() ?: return null }
            return when (parts.size) {
                3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
                // "01:52" is a film's hours and minutes; "45:00" an episode's minutes and seconds.
                2 -> if (parts[0] < 5) parts[0] * 3600 + parts[1] * 60 else parts[0] * 60 + parts[1]
                else -> null
            }.takeIf { it != null && it > 0 }
        }
        Regex("^(\\d+)\\s*(h|hr|hrs|hours?)\\s*(\\d+)?\\s*(m|min|mins|minutes?)?$").find(s)?.let { m ->
            return m.groupValues[1].toInt() * 3600 + (m.groupValues[3].toIntOrNull() ?: 0) * 60
        }
        Regex("^(\\d+)\\s*(m|min|mins|minutes?)$").find(s)?.let { return it.groupValues[1].toInt() * 60 }
        val n = s.toIntOrNull() ?: return null
        // A bare number: seconds when it's long enough to be seconds, otherwise minutes.
        return when {
            n <= 0 -> null
            n >= 1000 -> n
            else -> n * 60
        }
    }
}
