package com.iptvapp.data.moviechannels

import java.util.Locale

/**
 * Reads a description ("80s and 90s action movies", "Movies starring Tom Hanks", "Spielberg movies
 * rated 7 or higher") into [SmartRules] the user sees and can change before saving. Runs on the
 * device; nothing is sent anywhere. Anything it doesn't understand is listed, never guessed at.
 */
object SmartRuleParser {

    data class Result(
        val rules: SmartRules,
        /** What each understood part became, in plain words. */
        val understood: List<String>,
        /** Words it couldn't place (the user decides). */
        val notUnderstood: List<String>,
        /** Choices it made that the user may want to change ("Read Spielberg as a director"). */
        val notes: List<String>,
    ) {
        val isEmpty: Boolean get() = rules.isEmpty
    }

    private val decadeWords = mapOf(
        "fifties" to 1950, "sixties" to 1960, "seventies" to 1970, "eighties" to 1980, "nineties" to 1990,
    )
    private val stop = setOf(
        "and", "or", "rated", "rating", "from", "in", "movies", "movie", "films", "film", "with", "starring",
        "featuring", "directed", "by", "before", "after", "since", "between", "until", "the", "a", "an", "of",
        "that", "are", "is", "only", "higher", "above", "over", "at", "least", "plus", "up", "to", "made",
        "released", "set", "about", "top", "best", "highly", "good", "great", "new", "recent", "old", "all",
        "some", "any", "me", "show", "play", "channel", "for", "on", "my",
    )
    // Genre words people use, mapped to MovieGenres ids (the category regexes cover the rest).
    private val genreSynonyms = listOf(
        Regex("""\bfunny\b""") to "comedy", Regex("""\bscary\b""") to "horror", Regex("""\bcartoons?\b""") to "animation",
        Regex("""\banimated\b""") to "animation", Regex("""\bkids?\b""") to "family", Regex("""\bchildren'?s?\b""") to "family",
        Regex("""\bsci[- ]?fi\b""") to "scifi", Regex("""\bscience[- ]fiction\b""") to "scifi", Regex("""\bdocs?\b""") to "documentary",
        Regex("""\bthrillers?\b""") to "thriller", Regex("""\bromantic\b""") to "romance", Regex("""\brom[- ]?coms?\b""") to "romance",
        Regex("""\bwesterns?\b""") to "western", Regex("""\bwar\b""") to "war", Regex("""\bmafia|gangsters?\b""") to "crime",
    )

    /**
     * [roleOf]: whether a name is known as an actor or a director (from movie details already
     * looked up), for "<Name> movies"; null when it isn't known yet.
     */
    fun parse(text: String, currentYear: Int, roleOf: (String) -> MovieDetailsStore.Role? = { null }): Result {
        var rest = " " + text.replace(Regex("[‘’]"), "'").replace(Regex("\\s+"), " ").trim() + " "
        val understood = ArrayList<String>()
        val notes = ArrayList<String>()
        var minRating: Double? = null
        val decades = ArrayList<Int>()
        var minYear: Int? = null
        var maxYear: Int? = null
        val genres = ArrayList<String>()
        val actors = ArrayList<String>()
        val directors = ArrayList<String>()
        var allActors = false

        fun take(r: Regex, each: (MatchResult) -> Unit) {
            r.findAll(rest).toList().forEach(each)
            rest = r.replace(rest, " ")
        }

        // Ratings: "rated 7 or higher", "rating above 6.5", "7+ rating", "highly rated".
        take(Regex("""(?i)\b(?:rated|rating|score)\s*(?:of\s+|at\s+least\s+|above\s+|over\s+|>=?\s*)?(\d{1,2}(?:[.,]\d)?)\s*(?:\+|/\s*10|or\s+(?:higher|more|better|above)|and\s+(?:up|above|higher)|plus)?""")) { m ->
            m.groupValues[1].replace(',', '.').toDoubleOrNull()?.takeIf { it in 1.0..10.0 }?.let { minRating = it; understood += "rated %.1f or higher".format(Locale.US, it) }
        }
        take(Regex("""(?i)\b(\d{1,2}(?:[.,]\d)?)\s*(?:\+|or\s+(?:higher|more|better|above))\s*(?:rated|rating|stars?)?""")) { m ->
            if (minRating == null) m.groupValues[1].replace(',', '.').toDoubleOrNull()?.takeIf { it in 1.0..10.0 }?.let { minRating = it; understood += "rated %.1f or higher".format(Locale.US, it) }
        }
        take(Regex("""(?i)\b(?:highly|top|best|well)[- ]rated\b""")) {
            if (minRating == null) { minRating = 7.0; understood += "rated 7.0 or higher (“highly rated”)" }
        }

        // Years: "1980 to 1999", "1980-1999", "between 1980 and 1999", "before 1990", "since 2015".
        take(Regex("""(?i)\b(?:from\s+|between\s+)?((?:19|20)\d\d)\s*(?:-|–|to|through|and|until)\s*((?:19|20)\d\d)\b""")) { m ->
            val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt()
            minYear = minOf(a, b); maxYear = maxOf(a, b); understood += "released $minYear–$maxYear"
        }
        take(Regex("""(?i)\b(before|until|up\s+to|after|since|from)\s+((?:19|20)\d\d)\b""")) { m ->
            val y = m.groupValues[2].toInt()
            when (m.groupValues[1].lowercase(Locale.US).replace(Regex("\\s+"), " ")) {
                "before" -> { maxYear = y - 1; understood += "released before $y" }
                "until", "up to" -> { maxYear = y; understood += "released $y or earlier" }
                "after" -> { minYear = y + 1; understood += "released after $y" }
                else -> { minYear = y; understood += "released $y or later" }
            }
        }
        // Decades: "80s", "1980s", "'90s", "2010s", "eighties".
        take(Regex("""(?i)(?<![\w])'?((?:19|20)?\d0)'?s\b""")) { m ->
            val n = m.groupValues[1]
            val d = when (n.length) {
                4 -> n.toInt()
                else -> n.toInt().let { if (it >= 30) 1900 + it else if (it == 0 || it == 10) 2000 + it else -1 }
            }
            if (d in 1900..currentYear) { decades += d; understood += "the ${if (d < 2000) "${d % 100}s" else "${d}s"}" }
            else notes += "“${m.value.trim()}” could be two decades: choose the years yourself."
        }
        take(Regex("""(?i)\b(fifties|sixties|seventies|eighties|nineties)\b""")) { m ->
            decadeWords[m.groupValues[1].lowercase(Locale.US)]?.let { decades += it; understood += "the ${it % 100}s" }
        }
        take(Regex("""(?i)\b(?:recent|new|latest|newest)\b""")) {
            if (minYear == null) { minYear = currentYear - 2; understood += "released $minYear or later (“recent”)" }
        }

        // People: "directed by X", "starring X or Y", "with X", "featuring X".
        take(Regex("""(?i)\b(?:directed\s+by|director)\s+(.+?)(?=\s+(?:starring|featuring|with|rated|from|in|before|after|since|between)\b|[,.;]|\s*$)""")) { m ->
            names(m.groupValues[1]).first.forEach { directors += it }
        }
        take(Regex("""(?i)\b(?:starring|featuring|with\s+actors?|with)\s+(.+?)(?=\s+(?:directed|rated|from|in|before|after|since|between)\b|[,.;]|\s*$)""")) { m ->
            val (list, both) = names(m.groupValues[1])
            actors += list
            if (both && list.size > 1) allActors = true
        }
        // "<Name> movies" / "<Name> films": a person whose movies they are.
        take(Regex("""(?i)\b((?:[\p{L}][\p{L}.'\-]*\s+){0,2}[\p{L}][\p{L}.'\-]*)\s+(?:movies|films)\b""")) { m ->
            val words = m.groupValues[1].split(' ').filter { it.isNotBlank() }
            // Only the words that aren't genres, decades or plain words are a name; the rest stay to be read.
            val name = words.filterNot { isPlainWord(it) }.joinToString(" ")
            rest = " $rest ${words.filter { isPlainWord(it) }.joinToString(" ")} "
            if (name.isEmpty()) return@take
            // Only a name: written with capitals ("Tom Hanks movies") or known from movies already
            // looked up. "cozy rainy day films" isn't a person.
            val role = roleOf(SmartNames.key(name))
            if (role == null && name.none { it.isUpperCase() }) { rest = " $rest $name "; return@take }
            val shown = titleCase(name)
            when (role) {
                MovieDetailsStore.Role.DIRECTOR -> { directors += shown; notes += "Read $shown as a director (the movies checked so far list them as one)." }
                MovieDetailsStore.Role.ACTOR -> actors += shown
                null -> { actors += shown; notes += "Read $shown as an actor. If they're a director, move them to Directors." }
            }
        }

        // Genres: anything the genre words name, in what's left.
        val lower = rest.lowercase(Locale.US)
        for ((r, id) in genreSynonyms) if (r.containsMatchIn(lower)) genres += id
        for (g in MovieGenres.ALL) if (g.id != MovieGenres.CHRISTMAS && g.id != "classics" && g.category.containsMatchIn(lower)) genres += g.id
        val genreIds = genres.distinct()
        genreIds.forEach { understood += SmartRules.genreName(it) }
        for ((r, _) in genreSynonyms) rest = rest.replace(Regex("(?i)" + r.pattern), " ")
        for (g in MovieGenres.ALL) rest = rest.replace(Regex("(?i)" + g.category.pattern), " ")

        if (actors.isNotEmpty()) understood += "starring " + SmartRules.joinWords(actors, if (allActors) "and" else "or")
        if (directors.isNotEmpty()) understood += "directed by " + SmartRules.joinWords(directors, "or")
        if (Regex("""(?i)\bclassics?\b""").containsMatchIn(text)) notes += "“Classic” isn't a rule on its own: pick the years you mean."

        val leftover = rest.split(Regex("[^\\p{L}\\p{N}'+]+")).filter { it.isNotBlank() && it.lowercase(Locale.US) !in stop && !Regex("""(?i)^classics?$""").matches(it) }
        val rules = SmartRules(
            actors = actors, allActors = allActors, directors = directors, genres = genreIds, decades = decades.distinct(),
            minYear = minYear, maxYear = maxYear, minRating = minRating,
        ).cleaned()
        return Result(rules, understood.distinct(), leftover.distinct(), notes.distinct())
    }

    /**
     * The genre ids [text] names ("funny", "sci-fi", "comedies", "westerns"), in [MovieGenres] order,
     * without Christmas or Classics (neither is a genre rule). Used by the Concierge for "no horror".
     */
    fun genresIn(text: String): List<String> {
        val lower = text.lowercase(Locale.US)
        val out = ArrayList<String>()
        for ((r, id) in genreSynonyms) if (r.containsMatchIn(lower)) out += id
        for (g in MovieGenres.ALL) if (g.id != MovieGenres.CHRISTMAS && g.id != "classics" && g.category.containsMatchIn(lower)) out += g.id
        return out.distinct()
    }

    /** Names in "A or B", "A and B", "A, B": the list, and whether they were joined by "and" only. */
    private fun names(raw: String): Pair<List<String>, Boolean> {
        val parts = raw.split(Regex("""(?i)\s*(?:,|\bor\b|\band\b|&)\s*""")).map { it.trim() }.filter { it.isNotEmpty() }
        val both = Regex("""(?i)\band\b|&""").containsMatchIn(raw) && !Regex("""(?i)\bor\b""").containsMatchIn(raw)
        val list = parts.map { p -> p.split(' ').filter { w -> w.lowercase(Locale.US) !in stop }.joinToString(" ") }
            .filter { it.isNotEmpty() && it.length <= 60 }.map { titleCase(it) }
        return list to both
    }

    private fun isPlainWord(w: String): Boolean {
        val l = w.lowercase(Locale.US).trim('\'', '.')
        if (l in stop) return true
        if (Regex("""^'?(?:19|20)?\d0'?s$""").matches(l) || l in decadeWords) return true
        if (genreSynonyms.any { it.first.matches(l) }) return true
        return MovieGenres.ALL.any { it.category.matches(l) } || Regex("""^(classics?|christmas|holiday|family)$""").matches(l)
    }

    /** "tom hanks" → "Tom Hanks"; a name typed with capitals is kept as typed. */
    private fun titleCase(s: String): String =
        if (s.any { it.isUpperCase() }) s.trim() else s.trim().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.titlecase(Locale.US) } }
}
