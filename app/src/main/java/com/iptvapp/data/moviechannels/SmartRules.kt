package com.iptvapp.data.moviechannels

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

/**
 * A Smart Channel's rules (My Channels, v8.36): which movies it plays, worked out from what each
 * device's own catalog says. Rules travel between devices; catalogs and matches never do.
 *
 * Within a group any one is enough (Stallone OR Schwarzenegger; Action OR Thriller; the 80s OR the
 * 90s), and every group that has something in it must hold (actors AND genres AND years AND rating).
 * The "all of these actors" switch turns the actor group into AND. Excludes knock a movie out.
 */
data class SmartRules(
    /** Actor names as the user chose them ("Sylvester Stallone", or a surname alone: "Stallone"). */
    val actors: List<String> = emptyList(),
    /** True: every listed actor must be in it. False: any one of them. */
    val allActors: Boolean = false,
    val directors: List<String> = emptyList(),
    /** [MovieGenres] ids ("action", "comedy"). */
    val genres: List<String> = emptyList(),
    /** Decades by first year (1980 = the 80s). */
    val decades: List<Int> = emptyList(),
    /** A custom range of release years; either end may be open. */
    val minYear: Int? = null,
    val maxYear: Int? = null,
    /** Lowest rating on a 0–10 scale; null for any. */
    val minRating: Double? = null,
    /** Title words: a movie whose title has every word of any one phrase ("star wars", "rocky"). */
    val keywords: List<String> = emptyList(),
    val excludeActors: List<String> = emptyList(),
    val excludeGenres: List<String> = emptyList(),
    val excludeKeywords: List<String> = emptyList(),
    /**
     * Providers it plays from: [MAIN] and extra providers by their login hash
     * ([XtreamRepository.MovieChannelServer.key], never the login). Empty: every provider.
     */
    val providers: List<String> = emptyList(),
    /** Movies left out of this channel only ([SmartRules.movieKey]), apart from the global Not Interested. */
    val excluded: List<String> = emptyList(),
    /**
     * Null: every match plays (less [excluded]). A list: only these matches play, as ticked by hand
     * after DESELECT ALL; new matches wait to be ticked. Sent as rules version 2, so an older MKTV
     * plays nothing rather than every match.
     */
    val picked: List<String>? = null,
    /** The preset it started from ("actor", "decade", ...); a label only. */
    val preset: String = "",
    /** Sent by a newer MKTV with rules this one can't read: plays nothing, and is passed on unchanged. */
    val unsupported: Boolean = false,
    private val raw: String? = null,
) {
    /** Whether anything is chosen at all (a channel with no rules can't be saved: it would play everything). */
    val isEmpty: Boolean
        get() = !unsupported && actors.isEmpty() && directors.isEmpty() && genres.isEmpty() && decades.isEmpty() &&
            minYear == null && maxYear == null && minRating == null && keywords.isEmpty()

    /** Whether movie details (cast, director) are needed to decide: only those come one movie at a time. */
    val needsPeople: Boolean get() = actors.isNotEmpty() || directors.isNotEmpty() || excludeActors.isNotEmpty()

    val hasYears: Boolean get() = decades.isNotEmpty() || minYear != null || maxYear != null

    /** What the channel plays (not its exclusions or label): part of the channel's content key. */
    val matchSignature: String
        get() = if (unsupported) "unsupported:" + raw.hashCode() else toJson(withExcluded = false).toString()

    /** The hand choices (left out, or ticked): what a preview was worked out for, besides [matchSignature]. */
    val handKey: String get() = excluded.joinToString(",") + "|" + (picked?.joinToString(",") ?: "all")

    fun toJson(withExcluded: Boolean = true): JSONObject {
        if (unsupported && raw != null) return try { JSONObject(raw) } catch (_: Exception) { JSONObject().put("v", VERSION + 1) }
        // Version 1 unless movies are picked by hand: MKTV 8.36 and 8.37 read version 1.
        return JSONObject().put("v", if (picked != null && withExcluded) VERSION else 1)
            .putList("actors", actors).put("allActors", allActors)
            .putList("directors", directors).putList("genres", genres)
            .put("decades", JSONArray(decades))
            .apply { minYear?.let { put("minYear", it) }; maxYear?.let { put("maxYear", it) }; minRating?.let { put("minRating", it) } }
            .putList("keywords", keywords)
            .putList("xActors", excludeActors).putList("xGenres", excludeGenres).putList("xKeywords", excludeKeywords)
            .putList("providers", providers)
            .apply { if (withExcluded) putList("excluded", excluded) }
            // Always written when picking by hand, even empty (empty = nothing ticked, not "all").
            .apply { if (withExcluded && picked != null) put("picked", JSONArray(picked)) }
            .apply { if (preset.isNotEmpty()) put("preset", preset) }
    }

    /**
     * Whether [m] belongs on the channel. Not the same as "no": a movie whose details haven't been
     * looked up yet is [Verdict.PENDING], and one whose provider doesn't say is [Verdict.MISSING].
     * Neither plays, but the preview counts them apart from real non-matches.
     */
    fun verdict(m: Facts): Verdict {
        val v = ruleVerdict(m)
        // Left out by hand, or (picking by hand) not ticked: a real match that shows unticked, to tick again.
        val untick = m.key in excludedSet || (pickedSet != null && m.key !in pickedSet!!)
        if (v == Verdict.MATCH && untick) return Verdict.EXCLUDED
        // Left out by hand once (so it matched then): it stays listed unticked while its details are unknown again.
        if ((v == Verdict.PENDING || v == Verdict.MISSING) && m.key in excludedSet) return Verdict.EXCLUDED
        return v
    }

    private fun ruleVerdict(m: Facts): Verdict {
        if (unsupported) return Verdict.NO
        if (providers.isNotEmpty() && m.providerKey !in providers) return Verdict.NO
        var unknown: Verdict? = null
        fun unknown(v: Verdict) { if (unknown != Verdict.PENDING) unknown = v }
        val title = SmartNames.key(m.title)
        if (keywordPhrases.isNotEmpty() && keywordPhrases.none { phrase -> phrase.all { word -> SmartNames.hasWord(title, word) } }) return Verdict.NO
        if (excludePhrases.any { phrase -> phrase.all { word -> SmartNames.hasWord(title, word) } }) return Verdict.NO
        val genresKnown = m.categoryGenres + m.detailGenres.orEmpty()
        if (excludeGenres.any { it in genresKnown }) return Verdict.NO
        // Left-out genres: a movie waits for its details (never assumed fine from its category alone).
        if (excludeGenres.isNotEmpty() && m.detailGenres == null && !m.detailsChecked) unknown(Verdict.PENDING)
        if (genres.isNotEmpty() && genres.none { it in genresKnown }) {
            if (m.detailGenres == null) unknown(if (m.detailsChecked) Verdict.MISSING else Verdict.PENDING) else return Verdict.NO
        }
        if (hasYears) {
            val y = m.year
            if (y == null) unknown(if (m.detailsChecked) Verdict.MISSING else Verdict.PENDING)
            else if (!yearAllowed(y)) return Verdict.NO
        }
        minRating?.let { min ->
            val r = m.rating
            if (r == null) unknown(if (m.detailsChecked) Verdict.MISSING else Verdict.PENDING)
            else if (r + 1e-9 < min) return Verdict.NO
        }
        if (needsPeople) {
            val cast = m.actors
            val crew = m.directors
            if (cast == null && (actors.isNotEmpty() || excludeActors.isNotEmpty())) unknown(if (m.detailsChecked) Verdict.MISSING else Verdict.PENDING)
            else if (cast != null) {
                if (excludeActorKeys.any { a -> SmartNames.anyIs(cast, a) }) return Verdict.NO
                if (actorKeys.isNotEmpty()) {
                    val ok = if (allActors) actorKeys.all { a -> SmartNames.anyIs(cast, a) } else actorKeys.any { a -> SmartNames.anyIs(cast, a) }
                    if (!ok) return Verdict.NO
                }
            }
            if (directorKeys.isNotEmpty()) {
                if (crew == null) unknown(if (m.detailsChecked) Verdict.MISSING else Verdict.PENDING)
                else if (directorKeys.none { d -> SmartNames.anyIs(crew, d) }) return Verdict.NO
            }
        }
        return unknown ?: Verdict.MATCH
    }

    fun yearAllowed(year: Int): Boolean {
        if (!hasYears) return true
        if (decades.any { MovieFacts.decadeOf(year) == it }) return true
        if (minYear == null && maxYear == null) return false
        return (minYear == null || year >= minYear) && (maxYear == null || year <= maxYear)
    }

    private val excludedSet: Set<String> by lazy { excluded.toHashSet() }
    private val pickedSet: Set<String>? by lazy { picked?.toHashSet() }
    private val keywordPhrases: List<List<String>> by lazy { keywords.map { SmartNames.words(it) }.filter { it.isNotEmpty() } }
    private val excludePhrases: List<List<String>> by lazy { excludeKeywords.map { SmartNames.words(it) }.filter { it.isNotEmpty() } }
    private val actorKeys: List<String> by lazy { actors.map { SmartNames.key(it) }.filter { it.isNotEmpty() }.distinct() }
    private val excludeActorKeys: List<String> by lazy { excludeActors.map { SmartNames.key(it) }.filter { it.isNotEmpty() }.distinct() }
    private val directorKeys: List<String> by lazy { directors.map { SmartNames.key(it) }.filter { it.isNotEmpty() }.distinct() }

    /** The rules in plain words, as the editor and the channel list show them. */
    fun describe(providerName: (String) -> String = { it }): String {
        if (unsupported) return "Made with a newer MKTV: update MKTV on this device to play it."
        val parts = ArrayList<String>()
        if (actors.isNotEmpty()) parts += "starring " + joinWords(actors, if (allActors) "and" else "or")
        if (directors.isNotEmpty()) parts += "directed by " + joinWords(directors, "or")
        if (genres.isNotEmpty()) parts += "in " + joinWords(genres.map { genreName(it) }, "or")
        if (hasYears) parts += yearsText()
        minRating?.let { parts += "rated %.1f or higher".format(Locale.US, it) }
        if (keywords.isNotEmpty()) parts += "with " + joinWords(keywords.map { "“$it”" }, "or") + " in the title"
        val leaveOut = ArrayList<String>()
        if (excludeActors.isNotEmpty()) leaveOut.add("starring " + joinWords(excludeActors, "or"))
        if (excludeGenres.isNotEmpty()) leaveOut.add(joinWords(excludeGenres.map { genreName(it) }, "or"))
        if (excludeKeywords.isNotEmpty()) leaveOut.add(joinWords(excludeKeywords.map { "“$it”" }, "or") + " in the title")
        val base = if (parts.isEmpty()) "Movies" else "Movies " + parts.joinToString(", ")
        val from = if (providers.isEmpty()) "" else " From " + joinWords(providers.map(providerName), "and") + " only."
        val skip = if (leaveOut.isEmpty()) "" else " Leaves out movies " + leaveOut.joinToString("; ") + "."
        val ex = when {
            picked != null -> " Only the ${picked.size} movie${if (picked.size == 1) "" else "s"} you ticked; new matches wait for you to tick them."
            excluded.isEmpty() -> ""
            else -> " ${excluded.size} movie${if (excluded.size == 1) "" else "s"} left out by hand."
        }
        return "$base.$skip$from$ex"
    }

    private fun yearsText(): String {
        val d = decades.sorted().map { if (it < 2000) "the ${it % 100}s" else "the ${it}s" }
        val range = when {
            minYear != null && maxYear != null -> if (minYear == maxYear) "$minYear" else "$minYear–$maxYear"
            minYear != null -> "$minYear or later"
            maxYear != null -> "$maxYear or earlier"
            else -> null
        }
        return "from " + joinWords(d + listOfNotNull(range), "or")
    }

    /** One more channel-only exclusion (or one taken back). */
    fun withExcluded(key: String, out: Boolean): SmartRules {
        val ex = if (out) (excluded + key).distinct().take(MAX_EXCLUDED) else excluded - key
        // Picking by hand: unticking takes it off the picks; ticking adds it (and clears any old leave-out).
        if (picked != null) return copy(excluded = excluded - key, picked = if (out) picked - key else (picked + key).distinct().take(MAX_PICKED))
        return copy(excluded = ex)
    }

    /** SELECT ALL: every match plays again (nothing left out by hand). */
    fun selectAll(): SmartRules = copy(excluded = emptyList(), picked = null)

    /** DESELECT ALL: nothing plays until movies are ticked by hand. */
    fun deselectAll(): SmartRules = copy(excluded = emptyList(), picked = emptyList())

    /** Lists trimmed, de-duplicated and capped; nonsense values dropped. What's saved and sent. */
    fun cleaned(): SmartRules {
        if (unsupported) return this
        fun names(l: List<String>) = l.map { SmartNames.display(it) }.filter { it.isNotEmpty() }.distinctBy { SmartNames.key(it) }.take(MAX_NAMES)
        fun ids(l: List<String>) = l.filter { MovieGenres.byId(it) != null }.distinct().take(MAX_NAMES)
        val lo = minYear?.takeIf { it in MovieFacts.FIRST_YEAR..MAX_YEAR }
        val hi = maxYear?.takeIf { it in MovieFacts.FIRST_YEAR..MAX_YEAR }
        return copy(
            actors = names(actors), directors = names(directors), genres = ids(genres),
            decades = decades.filter { it in MovieFacts.FIRST_YEAR..MAX_YEAR && it % 10 == 0 }.distinct().sorted().take(MAX_NAMES),
            minYear = if (lo != null && hi != null && lo > hi) hi else lo,
            maxYear = if (lo != null && hi != null && lo > hi) lo else hi,
            minRating = minRating?.takeIf { it > 0.0 && it <= 10.0 },
            keywords = names(keywords).map { it.take(MAX_WORDS_LEN) }, excludeActors = names(excludeActors),
            excludeGenres = ids(excludeGenres), excludeKeywords = names(excludeKeywords).map { it.take(MAX_WORDS_LEN) },
            providers = providers.filter { it.isNotBlank() }.distinct().take(MAX_NAMES),
            excluded = excluded.filter { MOVIE_KEY.matches(it) }.distinct().take(MAX_EXCLUDED),
            picked = picked?.filter { MOVIE_KEY.matches(it) }?.distinct()?.take(MAX_PICKED),
            preset = preset.take(20),
        )
    }

    /** What a movie is known to be, for [verdict]. Null fields aren't known. */
    data class Facts(
        val key: String,
        val title: String,
        val providerKey: String,
        val year: Int?,
        val rating: Double?,
        /** Genres its provider category names. */
        val categoryGenres: Set<String>,
        /** Genres its details name; null when they haven't been looked up (or say none). */
        val detailGenres: Set<String>?,
        /** Normalized cast names ([SmartNames.key]); null when not known. */
        val actors: List<String>?,
        val directors: List<String>?,
        /** Whether its details were looked up (so a missing field is the provider's, not ours). */
        val detailsChecked: Boolean,
    )

    enum class Verdict { MATCH, NO, EXCLUDED, PENDING, MISSING }

    companion object {
        /** The newest rules this MKTV reads. 2 adds [picked]; without picks, 1 is written. */
        const val VERSION = 2
        const val MAIN = "main"
        const val MAX_NAMES = 20
        const val MAX_EXCLUDED = 500
        const val MAX_PICKED = 3000
        /** Unticked matches a preview lists (after DESELECT ALL that can be every match). */
        const val MAX_UNTICKED_SHOWN = 20000
        const val MAX_WORDS_LEN = 40
        private const val MAX_YEAR = 2100
        private val MOVIE_KEY = Regex("""^(v\d+|x[0-9a-f]{6,64}:\d+)$""")

        /**
         * A movie's key in rules and match lists: "v<id>" on the main provider, "x<login hash>:<id>"
         * on an extra one (the hash, not an index: indexes move when providers are reordered).
         */
        fun movieKey(serverKey: String, streamId: Int): String = if (serverKey.isEmpty()) "v$streamId" else "x$serverKey:$streamId"

        fun fromJson(o: JSONObject?): SmartRules? {
            if (o == null) return null
            val v = o.optInt("v", 0)
            if (v > VERSION) return SmartRules(unsupported = true, raw = o.toString())
            if (v < 1) return null
            fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } } }.orEmpty()
            fun intOrNull(k: String) = if (o.has(k) && !o.isNull(k)) o.optInt(k, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE } else null
            return SmartRules(
                actors = list("actors"), allActors = o.optBoolean("allActors", false),
                directors = list("directors"), genres = list("genres"),
                decades = o.optJSONArray("decades")?.let { a -> (0 until a.length()).map { a.optInt(it) } }.orEmpty(),
                minYear = intOrNull("minYear"), maxYear = intOrNull("maxYear"),
                minRating = if (o.has("minRating")) o.optDouble("minRating").takeIf { !it.isNaN() } else null,
                keywords = list("keywords"), excludeActors = list("xActors"), excludeGenres = list("xGenres"),
                excludeKeywords = list("xKeywords"), providers = list("providers"), excluded = list("excluded"),
                picked = if (o.has("picked")) list("picked") else null,
                preset = o.optString("preset"),
            ).cleaned()
        }

        fun genreName(id: String): String = MovieGenres.byId(id)?.name ?: id

        fun joinWords(items: List<String>, and: String): String = when (items.size) {
            0 -> ""
            1 -> items[0]
            2 -> "${items[0]} $and ${items[1]}"
            else -> items.dropLast(1).joinToString(", ") + ", $and " + items.last()
        }

        /** A name to suggest for [r] (the user can change it). */
        fun suggestName(r: SmartRules): String {
            val people = r.actors.ifEmpty { r.directors }
            val genre = r.genres.firstOrNull()?.let { genreName(it) }?.replace("Family & Kids", "Family")
            val era = r.decades.sorted().let { d ->
                when {
                    d.size == 1 -> if (d[0] < 2000) "${d[0] % 100}s" else "${d[0]}s"
                    d.size > 1 -> d.joinToString("/") { (it % 100).toString().padStart(2, '0') } + "s"
                    r.minYear != null && r.maxYear != null -> "${r.minYear}–${r.maxYear}"
                    else -> null
                }
            }
            val name = when {
                people.size == 1 -> "${SmartNames.surname(people[0])} ${if (r.actors.isEmpty()) "Films" else "Movies"}"
                people.size == 2 -> "${SmartNames.surname(people[0])} & ${SmartNames.surname(people[1])}"
                people.size > 2 -> "${SmartNames.surname(people[0])} & Friends"
                genre != null && era != null -> "$era $genre"
                genre != null && r.minRating != null -> "Top Rated $genre"
                genre != null -> "$genre Favorites"
                era != null -> "$era Movies"
                r.minRating != null -> "Highly Rated Movies"
                r.keywords.isNotEmpty() -> SmartNames.display(r.keywords[0]).split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.titlecase(Locale.US) } }
                else -> "Smart Channel"
            }
            return CustomChannel.cleanName(name)
        }

        private fun JSONObject.putList(k: String, l: List<String>): JSONObject = if (l.isEmpty()) this else put(k, JSONArray(l))
    }
}

/** Names compared the same way everywhere: "Sylvester Stallone", "SYLVESTER  STALLONE." and "Sylvéster Stallone" agree. */
object SmartNames {
    private val marks = Regex("\\p{Mn}+")
    private val notWord = Regex("[^\\p{L}\\p{N}]+")

    /** A comparable form: no accents, lower case, punctuation as spaces, one space between words. */
    fun key(raw: String): String {
        val plain = marks.replace(Normalizer.normalize(raw, Normalizer.Form.NFKD), "")
            .lowercase(Locale.US).replace("'", "").replace("’", "")
        return ALIASES[notWord.replace(plain, " ").trim()] ?: notWord.replace(plain, " ").trim()
    }

    fun words(raw: String): List<String> = key(raw).split(' ').filter { it.isNotEmpty() }

    /** A name as shown: one line, no doubled spaces, kept as typed otherwise. */
    fun display(raw: String): String = raw.replace(Regex("\\s+"), " ").trim().take(60)

    fun surname(raw: String): String = display(raw).split(' ').lastOrNull { it.isNotEmpty() } ?: display(raw)

    /** Whether [titleKey] (a [key]) has [word] as a whole word. */
    fun hasWord(titleKey: String, word: String): Boolean = (" $titleKey ").contains(" $word ")

    /**
     * Whether a cast or crew list ([keys], each a [key]) has [wanted]: the same name, or, for a
     * surname on its own ("stallone"), anyone whose last name it is.
     */
    fun anyIs(keys: List<String>, wanted: String): Boolean {
        if (' ' in wanted) return wanted in keys
        return keys.any { it == wanted || it.substringAfterLast(' ') == wanted }
    }

    /**
     * People in a provider's cast or director text: "A, B; C / D" → names. Placeholder text
     * ("N/A", "Unknown") gives none.
     */
    fun split(raw: String?): List<String> {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return emptyList()
        return s.split(Regex("\\s*(?:,|;|\\||/|\\s&\\s|\\n)\\s*"))
            .map { display(it) }
            .filter { it.length in 2..60 && key(it) !in PLACEHOLDERS && key(it).isNotEmpty() }
            .distinctBy { key(it) }
    }

    private val PLACEHOLDERS = setOf("n a", "na", "none", "unknown", "null", "various", "tba", "tbd")

    /** Spellings providers use for the same person, mapped to one. Small on purpose: no guessing. */
    private val ALIASES = mapOf(
        "sly stallone" to "sylvester stallone",
        "arnold schwarzennegger" to "arnold schwarzenegger",
        "arnold schwartzenegger" to "arnold schwarzenegger",
    )
}
