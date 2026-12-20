package com.iptvapp.data.concierge

import com.iptvapp.data.moviechannels.MovieFacts
import com.iptvapp.data.moviechannels.MovieGenres
import com.iptvapp.data.moviechannels.SmartNames
import java.util.Locale

/**
 * The Concierge's decisions that don't need Android: whether a series or a movie's running time
 * fits, which favorite actors to use, and the plain-words reasons shown on each result. Each
 * answer separates "doesn't fit" from "can't tell" (the provider doesn't say), so nothing unknown
 * is passed off as a match.
 */
object ConciergeMatch {

    enum class Fit { YES, NO, UNKNOWN }

    /** What a series is known to be, from its provider's list. */
    data class SeriesFacts(
        val name: String,
        /** The provider's genre text ("Comedy, Drama"), or null. */
        val genreText: String?,
        val categoryName: String?,
        val ratingRaw: String?,
        val favorite: Boolean,
        /** Null when this provider doesn't record watching (other providers' series). */
        val watched: Boolean?,
    )

    /** Whether a series fits [q]. Unknown when the provider doesn't say what a filter needs. */
    fun seriesFit(q: ConciergeQuery, s: SeriesFacts, currentYear: Int): Fit {
        if (!titleFits(q, s.name)) return Fit.NO
        if (q.favoritesOnly && !s.favorite) return Fit.NO
        if (q.unwatched) when (s.watched) {
            true -> return Fit.NO
            null -> return Fit.UNKNOWN
            false -> Unit
        }
        var unknown = false
        val genres = (MovieGenres.genresOf(s.genreText.orEmpty()) + MovieGenres.genresOf(s.categoryName.orEmpty())).map { it.id }.toSet()
        if (q.excludeGenres.any { it in genres }) return Fit.NO
        if (q.genres.isNotEmpty() && q.genres.none { it in genres }) {
            // A series whose provider lists no genre at all can't be told; one that lists others doesn't fit.
            if (s.genreText.isNullOrBlank() && MovieGenres.genresOf(s.categoryName.orEmpty()).isEmpty()) unknown = true else return Fit.NO
        }
        if (q.hasYears) {
            val y = MovieFacts.yearFromTitle(s.name, currentYear)
            if (y == null) unknown = true else if (!yearFits(q, y)) return Fit.NO
        }
        q.minRating?.let { min ->
            val r = MovieFacts.rating10(s.ratingRaw)
            if (r == null) unknown = true else if (r + 1e-9 < min) return Fit.NO
        }
        return if (unknown) Fit.UNKNOWN else Fit.YES
    }

    fun yearFits(q: ConciergeQuery, year: Int): Boolean {
        if (!q.hasYears) return true
        if (q.decades.any { MovieFacts.decadeOf(year) == it }) return true
        if (q.minYear == null && q.maxYear == null) return false
        return (q.minYear == null || year >= q.minYear) && (q.maxYear == null || year <= q.maxYear)
    }

    /** Title words: every word of [ConciergeQuery.words] in the title, and none of the left-out phrases. */
    fun titleFits(q: ConciergeQuery, title: String): Boolean {
        val key = SmartNames.key(MovieGenres.withoutLanguageTag(title))
        val words = q.words?.let { SmartNames.words(it) }.orEmpty()
        if (words.isNotEmpty() && !words.all { SmartNames.hasWord(key, it) }) return false
        return q.excludeWords.none { phrase -> SmartNames.words(phrase).let { w -> w.isNotEmpty() && w.all { SmartNames.hasWord(key, it) } } }
    }

    /**
     * Whether a running time fits. [runtimeSec] null: never looked up; 0: the provider doesn't say.
     * Both bounds include their end: "under two hours" keeps a film of exactly 2:00:00.
     */
    fun runtimeFit(q: ConciergeQuery, runtimeSec: Int?): Fit {
        if (!q.hasRuntime) return Fit.YES
        if (runtimeSec == null || runtimeSec <= 0) return Fit.UNKNOWN
        val minutes = (runtimeSec + 30) / 60
        if (q.maxMinutes != null && minutes > q.maxMinutes) return Fit.NO
        if (q.minMinutes != null && minutes < q.minMinutes) return Fit.NO
        return Fit.YES
    }

    /**
     * "My favorite actors": those in the most favorite movies. People in two or more of them first;
     * when nobody is, the most frequent few (the viewer sees and can change them before saving).
     * [casts] is each favorite movie's cast.
     */
    fun favoriteActors(casts: Collection<List<String>>, max: Int = MAX_FAVORITE_ACTORS): List<String> {
        val count = HashMap<String, Int>()
        val shown = HashMap<String, String>()
        for (cast in casts) {
            // Billing order: only the leads count (an extra in one film isn't a favorite).
            for (name in cast.take(LEADS).distinctBy { SmartNames.key(it) }) {
                val k = SmartNames.key(name)
                if (k.isEmpty()) continue
                count[k] = (count[k] ?: 0) + 1
                shown.putIfAbsent(k, name)
            }
        }
        val ranked = count.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        val repeat = ranked.filter { it.value >= 2 }
        return (repeat.ifEmpty { ranked }).take(max).map { shown.getValue(it.key) }
    }

    /** "Matches 1990s + Comedy + Up to 2 h": the filters a catalog result was chosen by. */
    fun movieReason(q: ConciergeQuery): String? {
        val parts = ArrayList<String>()
        if (q.genres.isNotEmpty()) parts += q.genres.joinToString(" or ") { com.iptvapp.data.moviechannels.SmartRules.genreName(it) }
        if (q.hasYears) parts += q.yearsLabel()
        q.minRating?.let { parts += "rated ${ConciergeQuery.ratingText(it)}+" }
        if (q.hasRuntime) parts += q.runtimeLabel().replaceFirstChar { it.lowercase(Locale.US) }
        if (q.actors.isNotEmpty()) parts += "with " + q.actors.joinToString(" or ")
        if (q.directors.isNotEmpty()) parts += "by " + q.directors.joinToString(" or ")
        if (q.unwatched) parts += "not watched yet"
        q.words?.let { parts += "“$it” in the title" }
        return if (parts.isEmpty()) null else "Matches " + parts.joinToString(" + ")
    }

    /** 6720 s → "1 h 52 min"; null or 0 → null. */
    fun runtimeText(sec: Int?): String? = sec?.takeIf { it > 0 }?.let { ConciergeQuery.minutesText((it + 30) / 60) }

    fun ratingText(r: Double?): String? = r?.let { "★ " + "%.1f".format(Locale.US, it) }

    /** At most this many results of one kind on screen (the rest are counted, not drawn). */
    const val MAX_SHOWN = 40
    const val MAX_FAVORITE_ACTORS = 5
    private const val LEADS = 4
}
