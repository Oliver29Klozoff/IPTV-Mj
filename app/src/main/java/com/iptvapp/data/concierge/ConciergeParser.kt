package com.iptvapp.data.concierge

import com.iptvapp.data.concierge.ConciergeQuery.ContentType
import com.iptvapp.data.concierge.ConciergeQuery.Goal
import com.iptvapp.data.concierge.ConciergeQuery.TimeWindow
import com.iptvapp.data.moviechannels.MovieDetailsStore
import com.iptvapp.data.moviechannels.SmartRuleParser
import com.iptvapp.data.moviechannels.SmartRules
import java.util.Locale

/**
 * Reads an everyday request ("Tom Hanks movies under two hours", "only from the 90s", "don't show
 * things I've watched") into a [ConciergeQuery]. Fixed rules on the device, no AI and no network:
 * the same words always give the same filters, and every filter is shown to the viewer.
 *
 * A request that starts like a change ("only…", "make it…", "no…", "…instead") changes the
 * current filters and keeps the rest; anything else starts a new search. Movie words (genres,
 * decades, years, ratings, actors and directors) are read by [SmartRuleParser], the same reader
 * Smart Channels use, so a channel made from a request plays what the request found.
 */
object ConciergeParser {

    data class Reading(
        val query: ConciergeQuery,
        /** True when this changed the previous request rather than starting a new one. */
        val followUp: Boolean,
        /** What this request set or changed, in plain words. */
        val changed: List<String>,
        /** Words that became a title filter because nothing else understood them. */
        val asTitleWords: String?,
        /** Choices made that the viewer may want to change. */
        val notes: List<String>,
        /** Asked when the request can't be read one way only; the viewer picks an answer. */
        val question: Question?,
        /** "Start over": everything cleared. */
        val reset: Boolean = false,
    )

    data class Question(val text: String, val options: List<Pair<String, ConciergeQuery>>)

    private val RESET = Regex("""(?i)^\s*(?:let'?s\s+)?(?:start\s+(?:over|again)|reset|clear(?:\s+(?:all|everything|it|filters))?|new\s+search|forget\s+(?:it|that)|never\s?mind)\s*[.!]*\s*$""")

    private val FOLLOW_UP = Regex(
        """(?i)^\s*(?:only|just|make\s+it|make\s+them|now|and|also|but|plus|without|no|not|don'?t|do\s+not|except|exclude|hide|remove|skip|""" +
            """instead|what\s+about|how\s+about|shorter|longer|newer|older|with|from|rated|under|over|less|more|in\s+the|same\s+but|""" +
            """show\s+(?:me\s+)?(?:only|just)|nothing)\b""",
    )
    private val INSTEAD = Regex("""(?i)\binstead\b|\brather\b""")
    private val ALSO = Regex("""(?i)^\s*(?:and\s+)?(?:also|plus|add|as\s+well)\b|\bas\s+well\b|\btoo\s*[.!?]*\s*$""")

    private val REMIND = Regex("""(?i)\b(?:remind|alert|notify|tell|ping|let)\s+me\b(?:\s+know)?(?:\s+(?:when|about|for|if|whenever|before|of))?""")
    private val REMIND_TAIL = Regex(
        """(?i)\s*(?:(?:is|are)\s+(?:on|playing|live)|plays?|playing|comes?\s+on|airs?|starts?|is\s+next\s+on|play\s+next|next|games?|game\s+starts|on\s+tv|tonight|today|tomorrow|this\s+week|again)\s*[.!?]*\s*$""",
    )
    private val TEAM_WORDS = Regex("""(?i)\b(?:plays?|play\s+next|games?|match(?:es)?)\b(?!\s+show)""")
    private val CREATE = Regex("""(?i)\b(?:create|make|build|start|set\s+up|give\s+me|add)\s+(?:me\s+)?(?:a\s+|an\s+|my\s+(?:own\s+)?)?(?:new\s+)?(?:smart\s+|movie\s+|my\s+)?channel\b(?:\s+(?:with|of|for|from|that\s+plays|playing|full\s+of))?""")
    private val FAVORITE_ACTORS = Regex("""(?i)\b(?:my|our)\s+favou?rite\s+(?:actors?|actresses|stars|cast)\b""")

    // Watched: "unwatched", "haven't seen", "don't show things I've watched", "skip what I already saw".
    private val UNWATCHED = Regex(
        """(?i)(?:(?:don'?t|do\s+not|no|not|without|skip|hide|exclude|except|leave\s+out)\s+(?:show\s+(?:me\s+)?|include\s+)?)""" +
            """(?:(?:things|stuff|anything|ones|the\s+ones|movies|films|shows|series|what|everything|something)\s+)?(?:that\s+)?""" +
            """(?:i'?ve|i\s+have|i\s+already|we'?ve|we\s+have|i|we)\s+(?:already\s+)?(?:seen|watched|saw|started)(?:\s+(?:before|already|yet))?""" +
            """|\b(?:unwatched|unseen|not\s+(?:yet\s+)?(?:seen|watched)|never\s+(?:seen|watched)|haven'?t\s+(?:seen|watched)|new\s+to\s+me|i\s+haven'?t\s+seen)\b""",
    )
    private val WATCHED_TOO = Regex("""(?i)\b(?:include|show|with|and)\s+(?:the\s+)?(?:ones|things|movies|shows)?\s*(?:i'?ve\s+)?(?:already\s+)?(?:watched|seen)(?:\s+(?:ones|too|as\s+well))?\b""")

    private val FAVORITES = Regex("""(?i)\b(?:(?:my|our)\s+)?favou?rites?(?:\s+(channels?|movies|films|shows|series))?\b(?:\s+only)?|\bfrom\s+(?:my|our)\s+favou?rites\b""")

    private val NOW = Regex("""(?i)\b(?:right\s+now|on\s+now|currently|at\s+the\s+moment|now\s+playing|playing\s+now|just\s+now|on\s+tv\s+now)\b|\bnow\s*[.!?]*\s*$""")
    private val TONIGHT = Regex("""(?i)\b(?:tonight|this\s+evening|later\s+tonight)\b""")
    private val TODAY = Regex("""(?i)\b(?:today|this\s+afternoon|later\s+today|rest\s+of\s+(?:the\s+)?day)\b""")
    private val TOMORROW = Regex("""(?i)\btomorrow(?:\s+(?:night|evening|morning))?\b""")

    private val SPORTS = Regex("""(?i)\b(?:sports?|games?|matches|match|playoffs?)\b""")
    private val LIVE = Regex("""(?i)\b(?:what'?s\s+on|on\s+tv|live\s+tv|live|channels?|the\s+guide|airing|broadcasts?)\b""")
    private val MOVIES = Regex("""(?i)\b(?:movies?|films?|flicks?)\b""")
    private val SERIES = Regex("""(?i)\b(?:series|tv\s+shows?|shows?|episodes?|sitcoms?|seasons?)\b""")
    private val SHOW_VERB = Regex("""(?i)^\s*show\s+(?:me\s+|us\s+)?(?:only\s+|just\s+)?|\bshow\s+(?:me|us)\b""")

    // Negations: "no horror", "nothing scary", "without westerns", "not comedies", "don't want horror".
    private val NEGATION = Regex(
        """(?i)\b(?:no|not|nothing|without|except|excluding|exclude|minus|skip|hide|leave\s+out|but\s+not|other\s+than|don'?t\s+(?:want|show(?:\s+me)?|like|include)|do\s+not\s+(?:want|show(?:\s+me)?|include))\s+""",
    )
    private val TOKEN = Regex("""\G\s*(?:(,)|([\p{L}][\p{L}'\-]*))""")
    private val CONNECTORS = setOf("or", "and", "nor", ",", "any", "more", "too", "much")

    // Running time: "under two hours", "less than 90 minutes", "2 hours or less", "over 2h", "something short".
    private const val NUM = """(?:\d{1,3}(?:[.,]\d+)?|an?|one|two|three|four|five|half\s+an?)"""
    private const val DURATION =
        """(?:(?:an?\s+|one\s+)?hour\s+and\s+a\s+half|$NUM\s+and\s+a\s+half\s+hours?|$NUM\s*(?:hours?|hrs?|h)\b(?:\s*(?:and\s+)?\d{1,2}\s*(?:minutes?|mins?|m)\b)?|$NUM\s*(?:minutes?|mins?|m)\b)"""
    private val MAX_TIME = Regex("""(?i)\b(?:under|less\s+than|shorter\s+than|no\s+(?:more|longer)\s+than|at\s+most|max(?:imum)?|up\s+to|within|below|not\s+over|not\s+more\s+than)\s+($DURATION)""")
    private val MIN_TIME = Regex("""(?i)\b(?:over|more\s+than|longer\s+than|at\s+least|above|minimum)\s+($DURATION)""")
    private val TIME_OR_LESS = Regex("""(?i)\b($DURATION)\s+(?:or\s+(?:less|under|shorter)|max)\b""")
    private val TIME_OR_MORE = Regex("""(?i)\b($DURATION)\s*(?:or\s+(?:more|longer|over)|plus|\+)""")
    private val SHORTER = Regex("""(?i)\b(?:make\s+(?:it|them)\s+)?shorter\b|\bless\s+long\b""")
    private val LONGER = Regex("""(?i)\b(?:make\s+(?:it|them)\s+)?longer\b""")
    private val SHORT = Regex("""(?i)\b(?:something\s+short|short\s+(?:movies?|films?|ones?)|quick\s+(?:movies?|films?|watch|ones?)|not\s+too\s+long)\b""")

    private val QUOTED = Regex("""["“”]([^"“”]{2,60})["“”]""")
    private val CALLED = Regex("""(?i)\b(?:called|named|titled)\s+(.{2,60}?)\s*[.!?]*\s*$""")

    /** Words that only make a request polite or conversational: never a title filter. */
    private val FILLER = setOf(
        "find", "me", "something", "anything", "to", "watch", "what", "whats", "what's", "is", "are", "worth", "watching", "good",
        "i", "want", "wanna", "would", "like", "please", "can", "could", "you", "give", "suggest", "recommend", "looking", "look",
        "for", "some", "a", "an", "the", "on", "in", "of", "and", "or", "with", "that", "show", "shows", "only", "just", "make",
        "it", "them", "now", "also", "but", "plus", "instead", "rather", "how", "about", "get", "let's", "lets", "see", "should",
        "we", "us", "my", "our", "play", "put", "there", "any", "great", "best", "nice", "fun", "tv", "channel", "channels", "live",
        "movie", "movies", "film", "films", "series", "episode", "episodes", "this", "these", "those", "same", "do", "does", "have",
        "has", "hey", "ok", "okay", "mktv", "concierge", "maybe", "really", "very", "kind", "sort", "type", "one", "ones", "from",
        "all", "more", "less", "which", "where", "when", "who", "tell", "list", "else", "other", "time", "out", "up", "at", "by",
        "new", "next", "favorite", "favourite", "favorites", "favourites", "guide", "airing", "here", "things", "stuff", "flick",
        "flicks", "tonight", "today", "tomorrow", "game", "games", "sports", "sport", "watched", "seen", "unwatched", "not", "no",
        "don't", "dont", "night", "evening", "else", "go", "going", "need", "feel", "mood", "rated", "rating",
    )

    /**
     * Reads [text]. [previous] is the request on screen, for changes like "only from the 90s".
     * [roleOf] says whether a name is known as an actor or a director (see SmartRuleParser).
     */
    fun parse(
        text: String,
        previous: ConciergeQuery?,
        currentYear: Int,
        roleOf: (String) -> MovieDetailsStore.Role? = { null },
    ): Reading {
        val raw = text.replace(Regex("[‘’]"), "'").replace(Regex("\\s+"), " ").trim()
        if (raw.isEmpty() || RESET.matches(raw)) {
            return Reading(ConciergeQuery(), followUp = false, changed = listOf("Started over"), asTitleWords = null, notes = emptyList(), question = null, reset = true)
        }
        val prev = previous?.takeUnless { it.isEmpty }
        val followUp = prev != null && prev.goal == Goal.FIND && (FOLLOW_UP.containsMatchIn(raw) || INSTEAD.containsMatchIn(raw)) &&
            !REMIND.containsMatchIn(raw) && !CREATE.containsMatchIn(raw)
        val instead = INSTEAD.containsMatchIn(raw)
        val also = ALSO.containsMatchIn(raw)
        var rest = " $raw "
        val notes = ArrayList<String>()
        val changed = ArrayList<String>()

        fun take(r: Regex, each: (MatchResult) -> Unit = {}) {
            r.findAll(rest).toList().forEach(each)
            rest = r.replace(rest, " ")
        }

        // ── Reminders: everything after "remind me when" is the team or show ──
        REMIND.find(rest)?.let { m ->
            var target = rest.substring(m.range.last + 1)
            // "…tonight" / "…tomorrow" is kept as the time to look in, not part of the name.
            val time = when {
                TOMORROW.containsMatchIn(target) -> TimeWindow.TOMORROW
                TONIGHT.containsMatchIn(target) -> TimeWindow.TONIGHT
                TODAY.containsMatchIn(target) -> TimeWindow.TODAY
                NOW.containsMatchIn(target) -> TimeWindow.NOW
                else -> TimeWindow.ANY
            }
            listOf(TOMORROW, TONIGHT, TODAY, NOW).forEach { target = it.replace(target, " ") }
            // "…play", "…game", "…match": a team, even with no game in the guide yet.
            val team = TEAM_WORDS.containsMatchIn(target)
            // "the Yankees play" → "Yankees"; "Jeopardy is on tonight" → "Jeopardy".
            repeat(3) { target = REMIND_TAIL.replace(target, "") }
            target = target.trim().trim('.', '!', '?', ',').replace(Regex("""(?i)^(?:the|a|an|my)\s+"""), "")
                .replace(Regex("""(?i)^(?:next\s+)?(?:game|match|episode|show)\s+(?:of|for)\s+(?:the\s+)?"""), "").trim()
            if (target.isEmpty() || target.length > 60) {
                return Reading(ConciergeQuery(goal = Goal.REMIND), false, listOf("A reminder"), null, notes,
                    Question("What should I remind you about? Say a team or a show, like “remind me when the Yankees play”.", emptyList()))
            }
            val q = ConciergeQuery(goal = Goal.REMIND, remindAbout = target, types = setOf(ContentType.LIVE), time = time, remindTeam = team)
            val whenText = if (time == TimeWindow.ANY) "" else " (${time.label.lowercase()})"
            return Reading(q, false, listOf("A reminder for “$target”$whenText"), null, notes, null)
        }

        // ── A Smart Channel ──
        var goal = if (followUp) prev!!.goal else Goal.FIND
        CREATE.find(rest)?.let { goal = Goal.CREATE_CHANNEL; rest = rest.replaceRange(it.range, " ") }
        var favoriteActors: Boolean? = null
        take(FAVORITE_ACTORS) { favoriteActors = true }

        // ── Watched ──
        var unwatched: Boolean? = null
        // "Don't show things I've watched" first: it would otherwise read as "show things I've watched".
        take(UNWATCHED) { unwatched = true }
        take(WATCHED_TOO) { unwatched = false }

        // ── Time and running time ──
        var time: TimeWindow? = null
        take(TOMORROW) { time = TimeWindow.TOMORROW }
        take(TONIGHT) { if (time == null) time = TimeWindow.TONIGHT }
        take(TODAY) { if (time == null) time = TimeWindow.TODAY }
        take(NOW) { if (time == null) time = TimeWindow.NOW }

        var maxMinutes: Int? = null
        var minMinutes: Int? = null
        take(MAX_TIME) { m -> minutes(m.groupValues[1])?.let { maxMinutes = it } }
        take(TIME_OR_LESS) { m -> minutes(m.groupValues[1])?.let { maxMinutes = it } }
        take(MIN_TIME) { m -> minutes(m.groupValues[1])?.let { minMinutes = it } }
        take(TIME_OR_MORE) { m -> minutes(m.groupValues[1])?.let { minMinutes = it } }
        take(SHORT) { if (maxMinutes == null) { maxMinutes = SHORT_MINUTES; notes += "Read “short” as up to ${ConciergeQuery.minutesText(SHORT_MINUTES)}." } }
        if (followUp) {
            take(SHORTER) {
                val now = prev!!.maxMinutes
                maxMinutes = if (now != null) (now - STEP_MINUTES).coerceAtLeast(MIN_SENSIBLE_MINUTES) else SHORT_MINUTES
            }
            take(LONGER) {
                if (prev!!.maxMinutes != null) maxMinutes = prev.maxMinutes + STEP_MINUTES
                else minMinutes = (prev.minMinutes ?: 100) + STEP_MINUTES
            }
        }

        // ── Left out: genres ("no horror or westerns") and quoted titles ("not \"star wars\"") ──
        val excludeGenres = ArrayList<String>()
        val excludeWords = ArrayList<String>()
        var from = 0
        while (true) {
            val neg = NEGATION.find(rest, from) ?: break
            val after = rest.substring(neg.range.last + 1)
            val quoted = Regex("""^\s*["“”]([^"“”]{2,60})["“”]""").find(after)
            if (quoted != null) {
                excludeWords += quoted.groupValues[1].trim()
                rest = rest.substring(0, neg.range.first) + " " + after.substring(quoted.range.last + 1)
                from = neg.range.first
                continue
            }
            // Only the genre words straight after it go (and the "or"s between them): "no horror movies" keeps "movies".
            var end = 0
            var pos = 0
            val found = ArrayList<String>()
            while (true) {
                val t = TOKEN.find(after, pos) ?: break
                if (t.range.first != pos) break
                val word = t.groupValues[1].ifEmpty { t.groupValues[2] }.lowercase(Locale.US)
                val two = TOKEN.find(after, t.range.last + 1)?.takeIf { it.range.first == t.range.last + 1 }?.groupValues?.get(2)
                val ids = SmartRuleParser.genresIn(word).ifEmpty { if (two != null) SmartRuleParser.genresIn("$word $two") else emptyList() }
                when {
                    ids.isNotEmpty() -> {
                        found += ids
                        pos = if (SmartRuleParser.genresIn(word).isEmpty() && two != null) TOKEN.find(after, t.range.last + 1)!!.range.last + 1 else t.range.last + 1
                        end = pos
                    }
                    word in CONNECTORS && found.isNotEmpty() || word in CONNECTORS && word != "and" -> pos = t.range.last + 1
                    else -> break
                }
            }
            if (found.isEmpty()) {
                // Not a genre: "not tonight", "no thanks". Left for the rest to read; nothing is left out.
                from = neg.range.last + 1
                continue
            }
            excludeGenres += found
            rest = rest.substring(0, neg.range.first) + " " + after.substring(end)
            from = neg.range.first
        }

        // ── Title words named on purpose ──
        var words: String? = null
        take(QUOTED) { words = it.groupValues[1].trim() }
        take(CALLED) { if (words == null) words = it.groupValues[1].trim() }

        // ── What kind ──
        val types = LinkedHashSet<ContentType>()
        var favoritesOnly: Boolean? = null
        take(FAVORITES) { m ->
            favoritesOnly = true
            when (m.groupValues[1].lowercase(Locale.US)) {
                "channel", "channels" -> types += ContentType.LIVE
                "movies", "films" -> types += ContentType.MOVIES
                "shows", "series" -> types += ContentType.SERIES
            }
        }
        rest = SHOW_VERB.replace(rest, " ")
        var sports: Boolean? = null
        if (SPORTS.containsMatchIn(rest) && goal != Goal.CREATE_CHANNEL) { sports = true; types += ContentType.LIVE; rest = SPORTS.replace(rest, " ") }
        if (goal != Goal.CREATE_CHANNEL && LIVE.containsMatchIn(rest)) { types += ContentType.LIVE; rest = LIVE.replace(rest, " ") }
        if (MOVIES.containsMatchIn(rest)) types += ContentType.MOVIES
        if (SERIES.containsMatchIn(rest)) {
            // With a time named, "shows" are what's on TV, not the series catalog.
            if (time != null && ContentType.MOVIES !in types) types += ContentType.LIVE else types += ContentType.SERIES
            if (Regex("""(?i)\bsitcoms?\b""").containsMatchIn(rest)) rest = "$rest comedy "
            rest = SERIES.replace(rest, " ")
        }

        // ── Movie words: genres, decades, years, ratings, people (as Smart Channels read them) ──
        val movie = SmartRuleParser.parse(rest, currentYear, roleOf)
        val r = movie.rules
        notes += movie.notes
        val genres = r.genres.filter { it !in excludeGenres }

        // Words nothing understood: a title filter the viewer can see and remove, never dropped.
        val leftover = movie.notUnderstood.filter { it.lowercase(Locale.US).trim('\'', '.', ',') !in FILLER && it.length > 1 && !it.all(Char::isDigit) }
        var asTitle: String? = null
        if (words == null && leftover.isNotEmpty()) {
            words = leftover.joinToString(" ")
            asTitle = words
        }

        // One request saying two things: "comedies but no comedy".
        val both = r.genres.filter { it in excludeGenres }

        val fresh = ConciergeQuery(
            goal = goal,
            types = types,
            genres = genres,
            excludeGenres = excludeGenres.distinct(),
            excludeWords = excludeWords.distinct(),
            decades = r.decades, minYear = r.minYear, maxYear = r.maxYear,
            minRating = r.minRating,
            maxMinutes = maxMinutes, minMinutes = minMinutes,
            actors = r.actors, allActors = r.allActors, directors = r.directors,
            favoriteActors = favoriteActors ?: false,
            unwatched = unwatched ?: false,
            favoritesOnly = favoritesOnly ?: false,
            sports = sports ?: false,
            time = time ?: TimeWindow.ANY,
            words = words,
        )

        val query = if (!followUp) fresh else {
            val p = prev!!
            var q = p
            if (types.isNotEmpty()) q = q.copy(types = types)
            if (genres.isNotEmpty()) {
                val g = if (also && !instead) (p.genres + genres).distinct() else genres
                q = q.copy(genres = g, excludeGenres = q.excludeGenres - genres.toSet())
            }
            if (excludeWords.isNotEmpty()) q = q.copy(excludeWords = (q.excludeWords + excludeWords).distinct())
            if (excludeGenres.isNotEmpty()) q = q.copy(excludeGenres = (q.excludeGenres + excludeGenres).distinct(), genres = q.genres - excludeGenres.toSet())
            if (r.hasYears) q = q.copy(decades = r.decades, minYear = r.minYear, maxYear = r.maxYear)
            if (r.minRating != null) q = q.copy(minRating = r.minRating)
            if (maxMinutes != null || minMinutes != null) q = q.copy(
                maxMinutes = maxMinutes ?: if (minMinutes != null && (p.maxMinutes ?: Int.MAX_VALUE) < minMinutes!!) null else p.maxMinutes,
                minMinutes = minMinutes ?: if (maxMinutes != null && (p.minMinutes ?: 0) > maxMinutes!!) null else p.minMinutes,
            )
            if (r.actors.isNotEmpty()) q = q.copy(actors = r.actors, allActors = r.allActors)
            if (r.directors.isNotEmpty()) q = q.copy(directors = r.directors)
            favoriteActors?.let { q = q.copy(favoriteActors = it) }
            unwatched?.let { q = q.copy(unwatched = it) }
            favoritesOnly?.let { q = q.copy(favoritesOnly = it) }
            sports?.let { q = q.copy(sports = it) }
            time?.let { q = q.copy(time = it) }
            if (words != null) q = q.copy(words = words)
            q
        }

        // What changed, in the chips' own words.
        val before = if (followUp) prev!!.chips().toSet() else emptySet()
        query.chips().filter { it !in before }.forEach { changed += it.label }
        if (followUp) prev!!.chips().filter { c -> query.chips().none { it.field == c.field } }.forEach { changed += "Removed: ${it.label}" }
        if (asTitle != null) notes += "I don't know “$asTitle” as a filter, so I looked for it in titles. Remove it to see everything else."
        if (query.minMinutes != null && query.maxMinutes != null && query.minMinutes > query.maxMinutes) {
            val a = query.copy(minMinutes = null)
            val b = query.copy(maxMinutes = null)
            return Reading(query, followUp, changed, asTitle, notes, Question(
                "Shorter than ${ConciergeQuery.minutesText(query.maxMinutes)}, or longer than ${ConciergeQuery.minutesText(query.minMinutes)}?",
                listOf("Up to ${ConciergeQuery.minutesText(query.maxMinutes)}" to a, "At least ${ConciergeQuery.minutesText(query.minMinutes)}" to b)))
        }
        if (both.isNotEmpty()) {
            val g = both[0]
            val want = query.copy(genres = (query.genres + g).distinct(), excludeGenres = query.excludeGenres - g)
            val skip = query.copy(genres = query.genres - g, excludeGenres = (query.excludeGenres + g).distinct())
            val name = SmartRules.genreName(g)
            return Reading(query, followUp, changed, asTitle, notes, Question("Did you want $name, or no $name?", listOf(name to want, "No $name" to skip)))
        }
        return Reading(query, followUp, changed.distinct(), asTitle, notes.distinct(), null)
    }

    /** "two hours" → 120, "an hour and a half" → 90, "90 minutes" → 90, "1h 45m" → 105; null when unreadable. */
    fun minutes(raw: String): Int? {
        val s = raw.lowercase(Locale.US).trim()
        if (Regex("""hour\s+and\s+a\s+half""").containsMatchIn(s) && !Regex("""\d|two|three|four|five""").containsMatchIn(s.substringBefore("hour"))) return 90
        Regex("""^(.+?)\s+and\s+a\s+half\s+hours?$""").find(s)?.let { m -> return number(m.groupValues[1])?.let { (it * 60 + 30).toInt() } }
        Regex("""^(.+?)\s*(?:hours?|hrs?|h)\b(?:\s*(?:and\s+)?(\d{1,2})\s*(?:minutes?|mins?|m)\b)?$""").find(s)?.let { m ->
            val h = number(m.groupValues[1]) ?: return null
            val extra = m.groupValues[2].toIntOrNull() ?: 0
            return (h * 60).toInt() + extra
        }
        Regex("""^(.+?)\s*(?:minutes?|mins?|m)$""").find(s)?.let { m -> return number(m.groupValues[1])?.toInt() }
        return null
    }

    private fun number(raw: String): Double? = when (val w = raw.trim().replace(Regex("\\s+"), " ")) {
        "a", "an", "one" -> 1.0
        "two" -> 2.0
        "three" -> 3.0
        "four" -> 4.0
        "five" -> 5.0
        "half a", "half an" -> 0.5
        else -> w.replace(',', '.').toDoubleOrNull()
    }?.takeIf { it > 0 }

    /** "Short": up to this many minutes. */
    const val SHORT_MINUTES = 100
    /** "Make it shorter" / "longer" moves the limit this far. */
    const val STEP_MINUTES = 20
    /** "Shorter" never goes below this (shorter than an hour isn't a feature film). */
    const val MIN_SENSIBLE_MINUTES = 60
}
