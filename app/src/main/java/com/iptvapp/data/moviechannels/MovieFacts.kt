package com.iptvapp.data.moviechannels

/**
 * What Smart Movie Channels can honestly tell about a movie from what the provider already sent:
 * its release year, its rating on a 0–10 scale, and whether the provider lists it as popular.
 * Each answer is null ("unknown") rather than a guess.
 */
object MovieFacts {

    /** Earliest year taken as a film's release year (anything older is someone's typo). */
    const val FIRST_YEAR = 1900

    // A year in brackets: "Die Hard (1988)", "Heat [1995]". Not "(2023-05-12)" (an upload date).
    private val bracketYear = Regex("""[(\[]\s*((?:19|20)\d\d)\s*[)\]]""")
    // A year after a dash at the end of the name: "Gladiator - 2000", "Gladiator – 2000 4K".
    private val dashYear = Regex("""\s[-–—]\s*((?:19|20)\d\d)(?=\s*(?:$|[\[(]|4k\b|uhd\b|hd\b|fhd\b|sd\b|\d{3,4}p\b|hdr\b|multi\b))""", RegexOption.IGNORE_CASE)
    // Words that make a bracketed year something else: "(Remastered 2015)", "(2015 Remaster)".
    private val notRelease = Regex("""\b(remaster(ed)?|restored|re-?release|director'?s cut|anniversary|edition|upload(ed)?|added)\b""", RegexOption.IGNORE_CASE)

    /**
     * The release year a provider's title states, or null. Only a year in brackets or after a dash
     * counts, and only the first one: "1917", "2012", "2001: A Space Odyssey", "300" and
     * "Blade Runner 2049" are titles, not years, so they give null. A bracket that says it's a
     * remaster's or upload's year doesn't count.
     */
    fun yearFromTitle(name: String, currentYear: Int): Int? {
        val text = name.trim()
        for (m in bracketYear.findAll(text)) {
            val year = m.groupValues[1].toInt()
            // "(Remastered 2015)" has the word inside the bracket: the bracket regex only matches a
            // bare year, so look just before it too ("Remastered (2015)").
            val before = text.substring(0, m.range.first).takeLast(24)
            if (notRelease.containsMatchIn(before)) continue
            return year.takeIf { it in FIRST_YEAR..currentYear + 1 }
        }
        dashYear.find(text)?.let { m ->
            val year = m.groupValues[1].toInt()
            // A dash with nothing before it is a name that is only a year ("- 2012").
            val before = text.substring(0, m.range.first).trim()
            if (before.isNotEmpty() && year in FIRST_YEAR..currentYear + 1) return year
        }
        return null
    }

    /** A provider's release date ("1988-07-15", "15/07/1988", "1988") as a year, or null. */
    fun yearFromReleaseDate(raw: String?, currentYear: Int): Int? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        val m = Regex("""(?<!\d)((?:19|20)\d\d)(?!\d)""").find(s) ?: return null
        return m.groupValues[1].toInt().takeIf { it in FIRST_YEAR..currentYear + 1 }
    }

    /**
     * A provider rating on 0–10, or null when there isn't one. "0", blank and nonsense are unknown,
     * not bad. A 0–100 score is scaled down.
     */
    fun rating10(raw: String?): Double? {
        val v = raw?.trim()?.replace(',', '.')?.toDoubleOrNull() ?: return null
        return when {
            v <= 0.0 || v.isNaN() -> null
            v <= 10.0 -> v
            v <= 100.0 -> v / 10.0
            else -> null
        }
    }

    /**
     * A category the provider uses for its popular titles ("Trending", "Top 100", "Box Office",
     * "Most Watched"). A movie in one counts as popular; nothing else does.
     */
    private val popularCategory = Regex(
        """\b(popular|trending|top\s*\d*|box\s*office|blockbusters?|most\s+(watched|viewed|popular)|hits?)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun isPopularCategory(name: String?): Boolean = name != null && popularCategory.containsMatchIn(name)

    /** The decade a year is in: 1988 → 1980. */
    fun decadeOf(year: Int): Int = year / 10 * 10
}
