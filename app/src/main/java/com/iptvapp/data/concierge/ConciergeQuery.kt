package com.iptvapp.data.concierge

import com.iptvapp.data.moviechannels.SmartRules
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * What the viewer asked the Concierge for, as filters they can see, change and remove one at a
 * time. Built by [ConciergeParser] from everyday words; run by ConciergeEngine against this
 * device's own catalog and guide. Nothing here is sent anywhere.
 *
 * Every filter narrows: a request never finds more than its filters allow. Unknown words become a
 * visible title filter ([words]) rather than being dropped.
 */
data class ConciergeQuery(
    val goal: Goal = Goal.FIND,
    /** Empty: whatever fits the other filters (movies and series; live TV when a time is named). */
    val types: Set<ContentType> = emptySet(),
    /** [com.iptvapp.data.moviechannels.MovieGenres] ids; any one is enough. */
    val genres: List<String> = emptyList(),
    val excludeGenres: List<String> = emptyList(),
    /** Title words to leave out ("not star wars"). */
    val excludeWords: List<String> = emptyList(),
    /** Decades by first year (1990 = the 90s); any one is enough, as is the year range. */
    val decades: List<Int> = emptyList(),
    val minYear: Int? = null,
    val maxYear: Int? = null,
    /** Lowest rating on a 0–10 scale. */
    val minRating: Double? = null,
    /** Running time bounds in minutes, both inclusive (movies only). */
    val maxMinutes: Int? = null,
    val minMinutes: Int? = null,
    val actors: List<String> = emptyList(),
    val allActors: Boolean = false,
    val directors: List<String> = emptyList(),
    /** "my favorite actors": the actors of the viewer's favorite movies (worked out by the engine). */
    val favoriteActors: Boolean = false,
    /** Leave out anything started or watched in this profile. */
    val unwatched: Boolean = false,
    /** Only favorites (channels, movies or series, by [types]). */
    val favoritesOnly: Boolean = false,
    /** Games only (live TV): from the guide's sports titles. */
    val sports: Boolean = false,
    val time: TimeWindow = TimeWindow.ANY,
    /** Words a title must have ("star wars", "yankees"); null for none. */
    val words: String? = null,
    /** [Goal.REMIND]: the team or show to remind about. */
    val remindAbout: String? = null,
    /** The reminder was worded for a team ("when the Yankees play", "the next Lakers game"). */
    val remindTeam: Boolean = false,
) {
    enum class Goal { FIND, CREATE_CHANNEL, REMIND }

    enum class ContentType(val label: String) { MOVIES("Movies"), SERIES("Series"), LIVE("Live TV") }

    /** Which part of the guide to look at. Its hours come from [range], in the device's time zone. */
    enum class TimeWindow(val label: String) {
        ANY(""), NOW("On now"), TONIGHT("Tonight"), TODAY("Rest of today"), TOMORROW("Tomorrow");

        /**
         * The window's start and end in ms. NOW is the moment itself. TONIGHT runs from 6 PM (or
         * now, if later) to 4 AM; after midnight and before 4 AM it is the rest of that night.
         * Built from local dates and times, so a daylight-saving change inside it is handled.
         */
        fun range(nowMs: Long, zone: ZoneId): LongRange {
            val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
            val today = now.toLocalDate()
            fun at(day: LocalDate, time: LocalTime) = ZonedDateTime.of(day, time, zone).toInstant().toEpochMilli()
            return when (this) {
                ANY, NOW -> nowMs..nowMs
                TODAY -> nowMs..at(today.plusDays(1), LocalTime.MIDNIGHT)
                TOMORROW -> at(today.plusDays(1), LocalTime.MIDNIGHT)..at(today.plusDays(2), LocalTime.MIDNIGHT)
                TONIGHT -> if (now.hour < NIGHT_ENDS_HOUR) nowMs..at(today, LocalTime.of(NIGHT_ENDS_HOUR, 0))
                else maxOf(nowMs, at(today, LocalTime.of(EVENING_HOUR, 0)))..at(today.plusDays(1), LocalTime.of(NIGHT_ENDS_HOUR, 0))
            }
        }
    }

    /** A filter as one removable chip. */
    data class Chip(val field: Field, val label: String)

    enum class Field { TYPES, GENRES, EXCLUDE_GENRES, EXCLUDE_WORDS, YEARS, RATING, RUNTIME, ACTORS, DIRECTORS, FAVORITE_ACTORS, UNWATCHED, FAVORITES, SPORTS, TIME, WORDS }

    /** Nothing asked yet (Start over). */
    val isEmpty: Boolean get() = this == ConciergeQuery()

    val hasYears: Boolean get() = decades.isNotEmpty() || minYear != null || maxYear != null
    val hasRuntime: Boolean get() = maxMinutes != null || minMinutes != null
    val hasPeople: Boolean get() = actors.isNotEmpty() || directors.isNotEmpty() || favoriteActors

    /** Filters the guide can't answer (it lists no genres, years, ratings, lengths or cast). */
    val needsCatalogFacts: Boolean
        get() = genres.isNotEmpty() || excludeGenres.isNotEmpty() || hasYears || minRating != null || hasRuntime || hasPeople

    /** Any filter at all besides plain title words. */
    val hasFilters: Boolean
        get() = needsCatalogFacts || unwatched || favoritesOnly || sports || time != TimeWindow.ANY || types.isNotEmpty()

    /** Which kinds this looks in, after working out the defaults. */
    fun lookIn(): Set<ContentType> {
        if (types.isNotEmpty()) return types
        val out = LinkedHashSet<ContentType>()
        // A time, a game or "my favorite channels": the guide. Catalog filters as well: movies and series too.
        if (time != TimeWindow.ANY || sports) out += ContentType.LIVE
        if (out.isEmpty() || needsCatalogFacts || unwatched) {
            out += ContentType.MOVIES
            // Cast and running times are only known for movies.
            if (!hasPeople && !hasRuntime) out += ContentType.SERIES
        }
        if (favoritesOnly && time == TimeWindow.ANY && !needsCatalogFacts && words == null && types.isEmpty()) out += ContentType.LIVE
        return out
    }

    /** The movie filters as Smart Channel rules (so a channel made from them plays the same films). */
    fun movieRules(extraActors: List<String> = emptyList()): SmartRules = SmartRules(
        actors = (actors + extraActors), allActors = allActors && extraActors.isEmpty(), directors = directors,
        genres = genres, decades = decades, minYear = minYear, maxYear = maxYear, minRating = minRating,
        keywords = listOfNotNull(words?.takeIf { it.isNotBlank() }), excludeGenres = excludeGenres,
        excludeKeywords = excludeWords,
    ).cleaned()

    fun chips(): List<Chip> {
        val out = ArrayList<Chip>()
        if (types.isNotEmpty()) out += Chip(Field.TYPES, types.joinToString(" + ") { it.label })
        if (time != TimeWindow.ANY) out += Chip(Field.TIME, time.label)
        if (sports) out += Chip(Field.SPORTS, "Games")
        if (favoritesOnly) out += Chip(Field.FAVORITES, "Favorites only")
        if (genres.isNotEmpty()) out += Chip(Field.GENRES, SmartRules.joinWords(genres.map { SmartRules.genreName(it) }, "or"))
        if (excludeGenres.isNotEmpty()) out += Chip(Field.EXCLUDE_GENRES, "No " + SmartRules.joinWords(excludeGenres.map { SmartRules.genreName(it) }, "or"))
        if (hasYears) out += Chip(Field.YEARS, yearsLabel())
        minRating?.let { out += Chip(Field.RATING, "Rated %s+".format(Locale.US, ratingText(it))) }
        if (hasRuntime) out += Chip(Field.RUNTIME, runtimeLabel())
        if (actors.isNotEmpty()) out += Chip(Field.ACTORS, "Starring " + SmartRules.joinWords(actors, if (allActors) "and" else "or"))
        if (favoriteActors) out += Chip(Field.FAVORITE_ACTORS, "Your favorite actors")
        if (directors.isNotEmpty()) out += Chip(Field.DIRECTORS, "Directed by " + SmartRules.joinWords(directors, "or"))
        if (unwatched) out += Chip(Field.UNWATCHED, "Not watched yet")
        words?.let { out += Chip(Field.WORDS, "Title has “$it”") }
        if (excludeWords.isNotEmpty()) out += Chip(Field.EXCLUDE_WORDS, "Title without " + SmartRules.joinWords(excludeWords.map { "“$it”" }, "or"))
        return out
    }

    /** This query with one filter taken off. */
    fun without(field: Field): ConciergeQuery = when (field) {
        Field.TYPES -> copy(types = emptySet())
        Field.GENRES -> copy(genres = emptyList())
        Field.EXCLUDE_GENRES -> copy(excludeGenres = emptyList())
        Field.EXCLUDE_WORDS -> copy(excludeWords = emptyList())
        Field.YEARS -> copy(decades = emptyList(), minYear = null, maxYear = null)
        Field.RATING -> copy(minRating = null)
        Field.RUNTIME -> copy(maxMinutes = null, minMinutes = null)
        Field.ACTORS -> copy(actors = emptyList(), allActors = false)
        Field.DIRECTORS -> copy(directors = emptyList())
        Field.FAVORITE_ACTORS -> copy(favoriteActors = false)
        Field.UNWATCHED -> copy(unwatched = false)
        Field.FAVORITES -> copy(favoritesOnly = false)
        Field.SPORTS -> copy(sports = false)
        Field.TIME -> copy(time = TimeWindow.ANY)
        Field.WORDS -> copy(words = null)
    }

    fun yearsLabel(): String {
        val d = decades.sorted().map { if (it < 2000) "${it % 100}s" else "${it}s" }
        val range = when {
            minYear != null && maxYear != null -> if (minYear == maxYear) "$minYear" else "$minYear–$maxYear"
            minYear != null -> "$minYear or later"
            maxYear != null -> "$maxYear or earlier"
            else -> null
        }
        return SmartRules.joinWords(d + listOfNotNull(range), "or")
    }

    fun runtimeLabel(): String = when {
        minMinutes != null && maxMinutes != null -> "${minutesText(minMinutes)} to ${minutesText(maxMinutes)}"
        maxMinutes != null -> "Up to ${minutesText(maxMinutes)}"
        minMinutes != null -> "At least ${minutesText(minMinutes)}"
        else -> ""
    }

    companion object {
        const val EVENING_HOUR = 18
        const val NIGHT_ENDS_HOUR = 4

        /** 7.0 → "7", 6.5 → "6.5". */
        fun ratingText(r: Double): String = if (r % 1.0 == 0.0) r.toInt().toString() else "%.1f".format(Locale.US, r)

        /** 120 → "2 h", 95 → "1 h 35 min", 45 → "45 min". */
        fun minutesText(m: Int): String = when {
            m < 60 -> "$m min"
            m % 60 == 0 -> "${m / 60} h"
            else -> "${m / 60} h ${m % 60} min"
        }
    }
}
