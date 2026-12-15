package com.iptvapp.data.moviechannels

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Smart Movie Channels: what the regular automatic movie channels pick from and favour.
 *
 * - [minYear] / [maxYear] decide which movies may play at all (0 = no limit). Default 1980 and newer.
 * - [decades] only favour: a movie from one of them comes up more often ([EARLIER] = before 1980).
 * - The quality switches favour too; [minRating] (0 = off) and the two "unknown" switches filter.
 */
data class SmartPrefs(
    val minYear: Int = DEFAULT_MIN_YEAR,
    val maxYear: Int = 0,
    val decades: Set<Int> = emptySet(),
    val preferPopular: Boolean = true,
    val preferRated: Boolean = true,
    val preferNewer: Boolean = false,
    val minRating: Double = 0.0,
    val includeUnknownRating: Boolean = true,
    val includeUnknownYear: Boolean = true,
    val reduceRepeats: Boolean = true,
) {
    /** Whether a movie of [year] (null = unknown) and [rating] (0–10, null = unknown) may play. */
    fun allows(year: Int?, rating: Double?): Boolean {
        if (year == null) { if (!includeUnknownYear) return false }
        else {
            if (minYear > 0 && year < minYear) return false
            if (maxYear > 0 && year > maxYear) return false
        }
        if (minRating > 0.0) {
            if (rating == null) { if (!includeUnknownRating) return false }
            else if (rating < minRating) return false
        } else if (rating == null && !includeUnknownRating) return false
        return true
    }

    /** Whether a movie of [year] is in one of the favoured decades. */
    fun favoursDecade(year: Int?): Boolean {
        if (year == null || decades.isEmpty()) return false
        val d = MovieFacts.decadeOf(year)
        return d in decades || (d < 1980 && EARLIER in decades)
    }

    /** A short stable summary: part of a line-up's cache key, so a change never serves an old day. */
    val signature: String get() = toJson().toString()

    fun toJson(): JSONObject = JSONObject()
        .put("minYear", minYear).put("maxYear", maxYear)
        .put("decades", JSONArray(decades.sorted()))
        .put("popular", preferPopular).put("rated", preferRated).put("newer", preferNewer)
        .put("minRating", minRating)
        .put("unknownRating", includeUnknownRating).put("unknownYear", includeUnknownYear)
        .put("repeats", reduceRepeats)

    /** The year choice as the screen shows it. */
    val yearLabel: String get() = when {
        minYear <= 0 && maxYear <= 0 -> "All years"
        maxYear <= 0 -> "$minYear and newer"
        minYear <= 0 -> "Up to $maxYear"
        else -> "$minYear – $maxYear"
    }

    companion object {
        const val DEFAULT_MIN_YEAR = 1980
        /** "Earlier decades" in [decades]. */
        const val EARLIER = 0
        val DECADES = listOf(1980, 1990, 2000, 2010, 2020, EARLIER)
        /** The year choices offered: 0 = all years. */
        val YEAR_STEPS = listOf(0, 1980, 1990, 2000, 2010, 2020)
        val RATING_STEPS = listOf(0.0, 5.0, 5.5, 6.0, 6.5, 7.0, 7.5, 8.0)

        fun decadeLabel(d: Int) = when { d == EARLIER -> "Earlier"; d < 2000 -> "${d % 100}s"; else -> "${d}s" }

        fun fromJson(o: JSONObject?): SmartPrefs {
            if (o == null) return SmartPrefs()
            val decades = o.optJSONArray("decades")?.let { a -> (0 until a.length()).map { a.optInt(it) }.toSet() } ?: emptySet()
            return SmartPrefs(
                minYear = o.optInt("minYear", DEFAULT_MIN_YEAR),
                maxYear = o.optInt("maxYear", 0),
                decades = decades.filter { it in DECADES }.toSet(),
                preferPopular = o.optBoolean("popular", true),
                preferRated = o.optBoolean("rated", true),
                preferNewer = o.optBoolean("newer", false),
                minRating = o.optDouble("minRating", 0.0).takeIf { !it.isNaN() } ?: 0.0,
                includeUnknownRating = o.optBoolean("unknownRating", true),
                includeUnknownYear = o.optBoolean("unknownYear", true),
                reduceRepeats = o.optBoolean("repeats", true),
            )
        }
    }
}

/**
 * A setting that changes on schedule days: each value with the day it starts ([entries], oldest
 * first; the first counts from always). A change starts tomorrow, or today with "Apply now", and
 * every day before keeps the value it had, so a change never rewrites a day already on screen,
 * not even yesterday's that a started-over channel may still be playing. Days more than
 * [KEEP_DAYS] back are forgotten.
 */
data class Dated<T>(val entries: List<Pair<Long, T>>) {
    fun on(day: Long): T = entries.last { it.first <= day || it === entries.first() }.second
    /** The value last chosen (what a settings screen shows). */
    val current: T get() = entries.last().second
    fun pendingAfter(today: Long) = entries.any { it.first > today }

    /** Every change waiting for a later day counts from [today]. */
    fun applyNow(today: Long): Dated<T> {
        if (!pendingAfter(today)) return this
        return Dated(entries.filter { it.first < today } + (today to current))
    }

    companion object {
        const val KEEP_DAYS = 7L

        fun <T> of(value: T) = Dated(listOf(Long.MIN_VALUE to value))

        /** [old] changed to [value] on [today]: from tomorrow, or from today with [now]. */
        fun <T> change(old: Dated<T>?, fallback: T, value: T, today: Long, now: Boolean): Dated<T> {
            val from = if (now) today else today + 1
            val kept = (old?.entries ?: listOf(Long.MIN_VALUE to fallback)).filter { it.first < from }
                .ifEmpty { listOf(Long.MIN_VALUE to (old?.on(from - 1) ?: fallback)) }
            // Forget what no schedule can still show: the value on the oldest kept day counts from always.
            val horizon = today - KEEP_DAYS
            val base = kept.last { it.first <= horizon || it === kept.first() }
            val recent = kept.filter { it.first > horizon && it !== base }
            return Dated(listOf(Long.MIN_VALUE to base.second) + recent + (from to value))
        }

        fun <T> toJson(d: Dated<T>, write: (T) -> JSONObject?): JSONArray = JSONArray(d.entries.map { (from, v) ->
            JSONObject().put("from", from).also { o -> write(v)?.let { o.put("v", it) } }
        })

        fun <T> fromJson(a: JSONArray?, read: (JSONObject?) -> T): Dated<T>? {
            if (a == null || a.length() == 0) return null
            val list = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { it.optLong("from") to read(it.optJSONObject("v")) }
            return if (list.isEmpty()) null else Dated(list.sortedBy { it.first })
        }
    }
}

/** A movie the user isn't interested in: never put on an automatic channel from [fromDay]. */
/**
 * A Not Interested movie: left out of schedule days from [fromDay], until [untilDay] (exclusive;
 * [FOREVER] until restored). Restoring one that already counts today ends it from tomorrow, so
 * today's schedule stays as shown.
 */
data class Excluded(val streamId: Int, val filmKey: String, val name: String, val fromDay: Long, val untilDay: Long = FOREVER) {
    fun on(day: Long) = day >= fromDay && day < untilDay
    /** Still on the Not Interested list (not being restored). */
    val listed get() = untilDay == FOREVER

    fun toJson(): JSONObject = JSONObject().put("id", streamId).put("film", filmKey).put("name", name).put("from", fromDay)
        .also { if (untilDay != FOREVER) it.put("until", untilDay) }

    companion object {
        fun fromJson(o: JSONObject): Excluded? {
            val id = o.optInt("id", -1)
            if (id < 0) return null
            return Excluded(id, o.optString("film"), o.optString("name"), o.optLong("from"), o.optLong("until", FOREVER))
        }

        const val FOREVER = Long.MAX_VALUE

        /**
         * [list] with [ids] restored (all when null) as of [today]: one not counting yet (marked
         * today, for tomorrow) goes at once; one already counting ends from tomorrow.
         */
        fun restored(list: List<Excluded>, ids: Set<Int>?, today: Long): List<Excluded> = list.mapNotNull {
            when {
                ids != null && it.streamId !in ids -> it
                it.fromDay > today -> null
                else -> it.copy(untilDay = minOf(it.untilDay, today + 1))
            }
        }
    }
}

/**
 * Where Smart Movie Channels' choices are kept (SharedPreferences, no database):
 * - preferences: per profile ([global]); a channel's own ([override]) per provider login and
 *   profile, under its stable key (never its number or name);
 * - Not Interested ([excluded]): per provider login and profile;
 * - decade channels switched on ([decadeChannels]): per profile.
 * Provider logins are only ever stored as a hash.
 */
class SmartPrefsStore(private val prefs: SharedPreferences) {

    private fun datedPrefs(key: String): Dated<SmartPrefs>? =
        Dated.fromJson(prefs.getString(key, null)?.let { runCatching { JSONArray(it) }.getOrNull() }) { SmartPrefs.fromJson(it) }

    private fun saveDated(key: String, d: Dated<SmartPrefs>) {
        prefs.edit().putString(key, Dated.toJson(d) { it.toJson() }.toString()).commit()
    }

    /** A channel's own preferences over the days; null values = the global ones then. */
    private fun datedOverride(provider: String, profile: String, channel: String): Dated<SmartPrefs?>? =
        Dated.fromJson(prefs.getString(overrideKey(provider, profile, channel), null)?.let { runCatching { JSONArray(it) }.getOrNull() }) { o ->
            o?.let { SmartPrefs.fromJson(it) }
        }

    private fun saveOverride(provider: String, profile: String, channel: String, d: Dated<SmartPrefs?>) {
        val key = overrideKey(provider, profile, channel)
        // Global on every day kept: nothing to keep.
        if (d.entries.all { it.second == null }) prefs.edit().remove(key).commit()
        else prefs.edit().putString(key, Dated.toJson(d) { it?.toJson() }.toString()).commit()
    }

    private fun globalKey(profile: String) = "global/$profile"
    private fun overrideKey(provider: String, profile: String, channel: String) = "channel/${CustomChannelStore.hash(provider)}/$profile/$channel"
    private fun excludedKey(provider: String, profile: String) = "excluded/${CustomChannelStore.hash(provider)}/$profile"
    private fun decadesKey(profile: String) = "decades/$profile"

    @Synchronized fun global(profile: String): Dated<SmartPrefs> = datedPrefs(globalKey(profile)) ?: Dated.of(SmartPrefs())

    @Synchronized fun setGlobal(profile: String, value: SmartPrefs, today: Long, now: Boolean) {
        val old = datedPrefs(globalKey(profile))
        saveDated(globalKey(profile), Dated.change(old, SmartPrefs(), value, today, now))
        // Saved before any schedule was built: Smart Movie Channels starts when promised.
        if (now) startNow(today, profile) else smartFromDay(today)
    }

    /**
     * [channel]'s own preferences on [day], or null when it uses the global ones then. Stored as
     * the current choice, the one before it and the day the current one starts.
     */
    @Synchronized fun overrideOn(provider: String, profile: String, channel: String, day: Long): SmartPrefs? =
        datedOverride(provider, profile, channel)?.on(day)

    /** [channel]'s own preferences as last chosen (the screen shows these), or null for global. */
    @Synchronized fun overrideChosen(provider: String, profile: String, channel: String): SmartPrefs? =
        datedOverride(provider, profile, channel)?.current

    /**
     * Sets (or, with null, drops) [channel]'s own preferences, from tomorrow or [now]. [now] is this
     * channel only: Smart Movie Channels as a whole keeps its own start day.
     */
    @Synchronized fun setOverride(provider: String, profile: String, channel: String, value: SmartPrefs?, today: Long, now: Boolean) {
        smartFromDay(today)
        saveOverride(provider, profile, channel, Dated.change(datedOverride(provider, profile, channel), null, value, today, now))
    }

    /** Every channel key with its own preferences chosen (for this login and profile). */
    @Synchronized fun overriddenChannels(provider: String, profile: String): Set<String> {
        val prefix = "channel/${CustomChannelStore.hash(provider)}/$profile/"
        return prefs.all.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.toSet()
    }

    @Synchronized fun excluded(provider: String, profile: String): List<Excluded> {
        val raw = prefs.getString(excludedKey(provider, profile), null) ?: return emptyList()
        val a = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Excluded::fromJson) }
    }

    @Synchronized fun setExcluded(provider: String, profile: String, list: List<Excluded>, today: Long? = null) {
        val key = excludedKey(provider, profile)
        // Restores that took effect before any day a schedule can still show are forgotten.
        @Suppress("NAME_SHADOWING") val list = if (today == null) list else list.filter { it.untilDay > today - Dated.KEEP_DAYS }
        if (list.isEmpty()) prefs.edit().remove(key).commit()
        else prefs.edit().putString(key, JSONArray(list.takeLast(MAX_EXCLUDED).map { it.toJson() }).toString()).commit()
    }

    @Synchronized fun decadeChannels(profile: String): Set<Int> =
        prefs.getString(decadesKey(profile), null)?.split(',')?.mapNotNull { it.toIntOrNull() }?.toSet() ?: emptySet()

    @Synchronized fun setDecadeChannels(profile: String, decades: Set<Int>) {
        prefs.edit().putString(decadesKey(profile), decades.sorted().joinToString(",")).commit()
    }

    /**
     * The first schedule day Smart Movie Channels picks for. Set to tomorrow the first time it's
     * asked, so updating MKTV never changes a day already on screen. With [profile]: that
     * profile's own start, earlier when it chose Apply now (other profiles keep theirs).
     */
    @Synchronized fun smartFromDay(today: Long, profile: String? = null): Long {
        val all = if (prefs.contains(KEY_FROM_DAY)) prefs.getLong(KEY_FROM_DAY, today + 1)
            else (today + 1).also { prefs.edit().putLong(KEY_FROM_DAY, it).commit() }
        if (profile == null) return all
        val own = profileFromKey(profile)
        return if (prefs.contains(own)) minOf(all, prefs.getLong(own, all)) else all
    }

    private fun profileFromKey(profile: String) = "$KEY_FROM_DAY/$profile"

    /**
     * Apply now: every change waiting for tomorrow (preferences, a channel's own, Not Interested,
     * Smart Movie Channels itself) counts from [today] instead.
     */
    @Synchronized fun applyNow(provider: String, profile: String, today: Long) {
        datedPrefs(globalKey(profile))?.let { if (it.pendingAfter(today)) saveDated(globalKey(profile), it.applyNow(today)) }
        for (channel in overriddenChannels(provider, profile)) {
            val d = datedOverride(provider, profile, channel) ?: continue
            if (d.pendingAfter(today)) saveOverride(provider, profile, channel, d.applyNow(today))
        }
        val ex = excluded(provider, profile)
        if (ex.any { it.fromDay > today || (it.untilDay != Excluded.FOREVER && it.untilDay > today) }) {
            setExcluded(provider, profile, ex.mapNotNull {
                when {
                    // A restore waiting for tomorrow: done now (yesterday keeps it out).
                    it.untilDay != Excluded.FOREVER && it.untilDay > today -> it.copy(untilDay = today)
                    it.fromDay > today -> it.copy(fromDay = today)
                    else -> it
                }
            })
        }
        startNow(today, profile)
    }

    /**
     * Smart Movie Channels itself counts from [today] for [profile], whether or not a schedule has
     * been built yet. Other profiles keep the start they had.
     */
    @Synchronized fun startNow(today: Long, profile: String) {
        if (smartFromDay(today, profile) > today) prefs.edit().putLong(profileFromKey(profile), today).commit()
    }

    /** Whether anything waits for tomorrow (the screen then offers Apply now). */
    @Synchronized fun hasPending(provider: String, profile: String, today: Long): Boolean =
        datedPrefs(globalKey(profile))?.pendingAfter(today) == true ||
            overriddenChannels(provider, profile).any { datedOverride(provider, profile, it)?.pendingAfter(today) == true } ||
            excluded(provider, profile).any { it.fromDay > today || (it.untilDay != Excluded.FOREVER && it.untilDay > today) }

    companion object {
        const val PREFS = "movie_channel_smart"
        private const val KEY_FROM_DAY = "smart_from_day"
        /** Kept bounded: the oldest Not Interested entries go first past this. */
        const val MAX_EXCLUDED = 2000
    }
}
