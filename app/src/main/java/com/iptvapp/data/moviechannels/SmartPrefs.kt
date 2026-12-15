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
 * A setting that changes on a schedule day: days before [fromDay] keep [previous], so a change
 * never rewrites a day already on screen. "Apply now" sets [fromDay] to today.
 */
data class Dated<T>(val current: T, val previous: T?, val fromDay: Long) {
    fun on(day: Long): T = if (previous != null && day < fromDay) previous else current

    companion object {
        /** [old] changed to [value] on [today]: from tomorrow, or from today with [now]. */
        fun <T> change(old: Dated<T>?, fallback: T, value: T, today: Long, now: Boolean): Dated<T> =
            if (now) Dated(value, null, today)
            else Dated(value, old?.on(today) ?: fallback, today + 1)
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

    private fun datedPrefs(key: String): Dated<SmartPrefs>? {
        val o = prefs.getString(key, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        val prev = o.optJSONObject("prev")?.let { SmartPrefs.fromJson(it) }
        return Dated(SmartPrefs.fromJson(o.optJSONObject("cur")), prev, o.optLong("from"))
    }

    private fun saveDated(key: String, d: Dated<SmartPrefs>?) {
        val e = prefs.edit()
        if (d == null) e.remove(key)
        else e.putString(key, JSONObject().put("cur", d.current.toJson()).put("prev", d.previous?.toJson()).put("from", d.fromDay).toString())
        e.commit()
    }

    private fun globalKey(profile: String) = "global/$profile"
    private fun overrideKey(provider: String, profile: String, channel: String) = "channel/${CustomChannelStore.hash(provider)}/$profile/$channel"
    private fun excludedKey(provider: String, profile: String) = "excluded/${CustomChannelStore.hash(provider)}/$profile"
    private fun decadesKey(profile: String) = "decades/$profile"

    @Synchronized fun global(profile: String): Dated<SmartPrefs> = datedPrefs(globalKey(profile)) ?: Dated(SmartPrefs(), null, Long.MIN_VALUE)

    @Synchronized fun setGlobal(profile: String, value: SmartPrefs, today: Long, now: Boolean) {
        val old = datedPrefs(globalKey(profile))
        saveDated(globalKey(profile), Dated.change(old, SmartPrefs(), value, today, now))
        // Saved before any schedule was built: Smart Movie Channels starts when promised.
        if (now) startNow(today) else smartFromDay(today)
    }

    /**
     * [channel]'s own preferences on [day], or null when it uses the global ones then. Stored as
     * the current choice, the one before it and the day the current one starts.
     */
    @Synchronized fun overrideOn(provider: String, profile: String, channel: String, day: Long): SmartPrefs? {
        val o = readOverride(provider, profile, channel) ?: return null
        val cur = o.optJSONObject("cur")?.let { SmartPrefs.fromJson(it) }
        if (day >= o.optLong("from")) return cur
        return o.optJSONObject("prev")?.let { SmartPrefs.fromJson(it) }
    }

    /** [channel]'s own preferences as last chosen (the screen shows these), or null for global. */
    @Synchronized fun overrideChosen(provider: String, profile: String, channel: String): SmartPrefs? =
        readOverride(provider, profile, channel)?.optJSONObject("cur")?.let { SmartPrefs.fromJson(it) }

    private fun readOverride(provider: String, profile: String, channel: String): JSONObject? =
        prefs.getString(overrideKey(provider, profile, channel), null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    /** Sets (or, with null, drops) [channel]'s own preferences, from tomorrow or [now]. */
    @Synchronized fun setOverride(provider: String, profile: String, channel: String, value: SmartPrefs?, today: Long, now: Boolean) {
        val key = overrideKey(provider, profile, channel)
        val before = overrideOn(provider, profile, channel, today)
        if (now) startNow(today) else smartFromDay(today)
        if (value == null && (now || before == null)) { prefs.edit().remove(key).commit(); return }
        val o = JSONObject().put("from", if (now) today else today + 1)
        if (value != null) o.put("cur", value.toJson())
        if (!now && before != null) o.put("prev", before.toJson())
        prefs.edit().putString(key, o.toString()).commit()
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
        // Restores that have taken effect are forgotten.
        @Suppress("NAME_SHADOWING") val list = if (today == null) list else list.filter { it.untilDay > today }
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
     * asked, so updating MKTV never changes a day already on screen.
     */
    @Synchronized fun smartFromDay(today: Long): Long {
        if (prefs.contains(KEY_FROM_DAY)) return prefs.getLong(KEY_FROM_DAY, today + 1)
        prefs.edit().putLong(KEY_FROM_DAY, today + 1).commit()
        return today + 1
    }

    /**
     * Apply now: every change waiting for tomorrow (preferences, a channel's own, Not Interested,
     * Smart Movie Channels itself) counts from [today] instead.
     */
    @Synchronized fun applyNow(provider: String, profile: String, today: Long) {
        datedPrefs(globalKey(profile))?.let { if (it.fromDay > today) saveDated(globalKey(profile), Dated(it.current, null, today)) }
        for (channel in overriddenChannels(provider, profile)) {
            val o = readOverride(provider, profile, channel) ?: continue
            if (o.optLong("from") > today) {
                o.remove("prev")
                o.put("from", today)
                if (o.optJSONObject("cur") == null) prefs.edit().remove(overrideKey(provider, profile, channel)).commit()
                else prefs.edit().putString(overrideKey(provider, profile, channel), o.toString()).commit()
            }
        }
        val ex = excluded(provider, profile)
        if (ex.any { it.fromDay > today || (it.untilDay != Excluded.FOREVER && it.untilDay > today) }) {
            setExcluded(provider, profile, ex.mapNotNull {
                when {
                    // A restore waiting for tomorrow: done now.
                    it.untilDay != Excluded.FOREVER && it.untilDay > today -> null
                    it.fromDay > today -> it.copy(fromDay = today)
                    else -> it
                }
            })
        }
        startNow(today)
    }

    /** Smart Movie Channels itself counts from [today], whether or not a schedule has been built yet. */
    @Synchronized fun startNow(today: Long) {
        if (!prefs.contains(KEY_FROM_DAY) || prefs.getLong(KEY_FROM_DAY, Long.MIN_VALUE) > today) prefs.edit().putLong(KEY_FROM_DAY, today).commit()
    }

    /** Whether anything waits for tomorrow (the screen then offers Apply now). */
    @Synchronized fun hasPending(provider: String, profile: String, today: Long): Boolean =
        (datedPrefs(globalKey(profile))?.fromDay ?: Long.MIN_VALUE) > today ||
            overriddenChannels(provider, profile).any { (readOverride(provider, profile, it)?.optLong("from") ?: 0L) > today } ||
            excluded(provider, profile).any { it.fromDay > today || (it.untilDay != Excluded.FOREVER && it.untilDay > today) }

    companion object {
        const val PREFS = "movie_channel_smart"
        private const val KEY_FROM_DAY = "smart_from_day"
        /** Kept bounded: the oldest Not Interested entries go first past this. */
        const val MAX_EXCLUDED = 2000
    }
}
