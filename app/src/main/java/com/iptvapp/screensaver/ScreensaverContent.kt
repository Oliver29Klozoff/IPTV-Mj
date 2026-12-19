package com.iptvapp.screensaver

import com.iptvapp.data.moviechannels.MovieFacts
import com.iptvapp.data.moviechannels.MovieGenres
import com.iptvapp.util.CategoryLanguage
import com.iptvapp.util.KidsFilter
import kotlin.random.Random

/** A programme in the guide. Times in milliseconds. */
data class SsProgram(val title: String, val description: String, val startMs: Long, val stopMs: Long) {
    fun progress(nowMs: Long): Float =
        if (stopMs <= startMs) 0f else ((nowMs - startMs).toFloat() / (stopMs - startMs)).coerceIn(0f, 1f)
    fun isOn(nowMs: Long) = startMs <= nowMs && nowMs < stopMs
}

/** A favourite channel with what's on it, from the guide already on the device. */
data class SsChannel(
    val streamId: Int,
    val name: String,
    val logo: String?,
    val now: SsProgram?,
    val next: SsProgram?,
)

enum class SsKind { MOVIE, SERIES }

/** A movie or series from the person's own library. Unknown facts stay null; nothing is invented. */
data class SsFeature(
    val kind: SsKind,
    val id: Int,
    val title: String,
    val year: Int?,
    val genres: List<String>,
    val rating: Double?,
    val description: String?,
    val art: String?,
    val backdrop: String? = null,
    val containerExtension: String = "mp4",
    val favorite: Boolean = false,
    val rawRating: String? = null,
)

/** Something half-watched. [resumeMs] = where it picks up. */
data class SsResume(
    val kind: SsKind,
    val id: Int,
    val title: String,
    val art: String?,
    val progress: Float,
    val resumeMs: Long,
    val containerExtension: String = "mp4",
    val season: Int = 0,
    val episode: Int = 0,
)

/** A game in the guide: which channel carries it and when. */
data class SsSports(
    val league: String,
    val title: String,
    val startMs: Long,
    val stopMs: Long,
    val channelName: String,
    val streamId: Int,
    val serverIndex: Int,
)

/** A score from the live-scores feed (only while one is known; never guessed). */
data class SsScore(val league: String, val line: String, val detail: String, val live: Boolean)

enum class WeatherState { NOT_SET, OK, UNAVAILABLE }

/** Everything the screensaver shows, loaded together and refreshed now and then. */
data class ScreensaverSnapshot(
    val features: List<SsFeature> = emptyList(),
    val channels: List<SsChannel> = emptyList(),
    val resume: List<SsResume> = emptyList(),
    val sports: List<SsSports> = emptyList(),
    val scores: List<SsScore> = emptyList(),
    val weather: ScreensaverWeather.Now? = null,
    val weatherState: WeatherState = WeatherState.NOT_SET,
    val loadedAtMs: Long = 0L,
) {
    val isEmpty: Boolean get() = features.isEmpty() && channels.isEmpty() && resume.isEmpty() && sports.isEmpty()
}

/** One library title before picking: just the catalog's own fields. */
data class SsCandidate(
    val kind: SsKind,
    val id: Int,
    val title: String,
    val categoryName: String?,
    /** Series carry a genre text; movies only have their category's name. */
    val genreText: String?,
    val rating: String?,
    val art: String?,
    val description: String?,
    val containerExtension: String = "mp4",
    val favorite: Boolean = false,
    val releaseDate: String? = null,
)

/**
 * Picks the showcase titles from the library: only ones with artwork, never adult categories,
 * from the person's decades (1980 on by default; a title with no year shown only when there
 * aren't enough with one) and genres, rated and English-language ones first.
 */
object MoviePicker {

    fun genreIds(c: SsCandidate): Set<String> =
        (MovieGenres.genresOf(c.categoryName.orEmpty()) + MovieGenres.genresOf(c.genreText.orEmpty()))
            .map { it.id }.filter { it != MovieGenres.CHRISTMAS }.toSet()

    fun yearOf(c: SsCandidate, currentYear: Int): Int? =
        MovieFacts.yearFromReleaseDate(c.releaseDate, currentYear) ?: MovieFacts.yearFromTitle(c.title, currentYear)

    fun cleanTitle(title: String): String {
        var t = MovieGenres.withoutLanguageTag(title)
        t = t.replace(Regex("""\s*[(\[]\s*(19|20)\d\d\s*[)\]]"""), "")
        t = t.replace(Regex("""\s+[-–—]\s*(19|20)\d\d\b.*$"""), "")
        t = t.replace(Regex("""\s*\b(4k|uhd|fhd|hdr|1080p|720p|2160p)\b""", RegexOption.IGNORE_CASE), "")
        return t.trim().ifEmpty { title.trim() }
    }

    fun pick(
        candidates: List<SsCandidate>,
        settings: ScreensaverSettings,
        currentYear: Int,
        count: Int = 24,
        random: Random = Random.Default,
    ): List<SsFeature> {
        val decades = settings.decades.ifEmpty { ScreensaverSettings.DEFAULT_DECADES }
        data class Scored(val c: SsCandidate, val year: Int?, val genres: Set<String>, val rating: Double?, val score: Double)
        val usable = candidates.asSequence()
            .filter { !it.art.isNullOrBlank() && it.title.isNotBlank() }
            .filter { !KidsFilter.isAdult(it.categoryName) && !KidsFilter.isAdult(it.title) && !KidsFilter.isAdult(it.genreText) }
            .distinctBy { it.kind to cleanTitle(it.title).lowercase() + "|" + yearOf(it, currentYear) }
            .mapNotNull { c ->
                val year = yearOf(c, currentYear)
                if (year != null && MovieFacts.decadeOf(year) !in decades) return@mapNotNull null
                val genres = genreIds(c)
                if (settings.genres.isNotEmpty() && genres.none { it in settings.genres }) return@mapNotNull null
                val rating = MovieFacts.rating10(c.rating)
                var score = random.nextDouble() * 2.0
                if (year != null) score += 3.0
                if (rating != null) score += rating / 2.5
                if (CategoryLanguage.isEnglish(c.categoryName)) score += 1.5
                if (c.favorite) score += 1.0
                Scored(c, year, genres, rating, score)
            }
            .toList()
        // A title with no year can't be checked against the decades: used only to fill up.
        val dated = usable.filter { it.year != null }.sortedByDescending { it.score }
        val undated = usable.filter { it.year == null }.sortedByDescending { it.score }
        val chosen = (dated + undated).take(count)
        return chosen.map { s ->
            SsFeature(
                kind = s.c.kind,
                id = s.c.id,
                title = cleanTitle(s.c.title),
                year = s.year,
                genres = s.genres.mapNotNull { MovieGenres.byId(it)?.name }.take(3),
                rating = s.rating,
                description = s.c.description?.trim()?.takeIf { it.isNotEmpty() }?.let { clip(it, 260) },
                art = s.c.art,
                containerExtension = s.c.containerExtension,
                favorite = s.c.favorite,
                rawRating = s.c.rating,
            )
        }
    }

    fun clip(text: String, max: Int): String {
        val t = text.replace(Regex("\\s+"), " ").trim()
        if (t.length <= max) return t
        val cut = t.take(max)
        val end = maxOf(cut.lastIndexOf(". "), cut.lastIndexOf(' '))
        return (if (end > max / 2) cut.take(end + 1).trimEnd() else cut).trimEnd('.', ',', ' ') + "…"
    }
}
