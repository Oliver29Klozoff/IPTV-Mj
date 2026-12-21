package com.iptvapp.data.concierge

import com.iptvapp.data.concierge.ConciergeQuery.ContentType
import com.iptvapp.data.concierge.ConciergeQuery.Field
import com.iptvapp.data.concierge.ConciergeQuery.Goal
import com.iptvapp.data.concierge.ConciergeQuery.TimeWindow
import com.iptvapp.data.moviechannels.MovieDetailsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** The Concierge's reading of everyday requests: the issue's examples, follow-ups, edge cases. */
class ConciergeParserTest {
    private val year = 2026
    private fun read(text: String, previous: ConciergeQuery? = null, roles: Map<String, MovieDetailsStore.Role> = emptyMap()) =
        ConciergeParser.parse(text, previous, year) { roles[it] }

    // ── The issue's examples ──

    @Test fun somethingFunny() {
        val q = read("Find me something funny to watch.").query
        assertEquals(Goal.FIND, q.goal)
        assertEquals(listOf("comedy"), q.genres)
        assertNull("filler words aren't a title filter", q.words)
        assertEquals(setOf(ContentType.MOVIES, ContentType.SERIES), q.lookIn())
    }

    @Test fun actionFromTwoDecades() {
        val q = read("Action movies from the 80s and 90s.").query
        assertEquals(setOf(ContentType.MOVIES), q.types)
        assertEquals(listOf("action"), q.genres)
        assertEquals(listOf(1980, 1990), q.decades)
        assertNull(q.words)
        assertTrue(q.actors.isEmpty())
    }

    @Test fun actorUnderTwoHours() {
        val q = read("Tom Hanks movies under two hours.").query
        assertEquals(listOf("Tom Hanks"), q.actors)
        assertEquals(120, q.maxMinutes)
        assertEquals(setOf(ContentType.MOVIES), q.lookIn())
    }

    @Test fun worthWatchingTonight() {
        val q = read("What's worth watching tonight?").query
        assertEquals(TimeWindow.TONIGHT, q.time)
        assertNull(q.words)
        assertEquals(setOf(ContentType.LIVE), q.lookIn())
    }

    @Test fun channelWithFavoriteActors() {
        val q = read("Create a channel with my favorite actors.").query
        assertEquals(Goal.CREATE_CHANNEL, q.goal)
        assertTrue(q.favoriteActors)
        assertNull(q.words)
        assertFalse("no live TV from the word channel", ContentType.LIVE in q.types)
    }

    @Test fun remindWhenTeamPlays() {
        val q = read("Remind me when the Yankees play.").query
        assertEquals(Goal.REMIND, q.goal)
        assertEquals("Yankees", q.remindAbout)
    }

    @Test fun unwatchedRatedSeven() {
        val q = read("Show only unwatched movies rated 7 or higher.").query
        assertTrue(q.unwatched)
        assertEquals(7.0, q.minRating!!, 0.0)
        assertEquals(setOf(ContentType.MOVIES), q.types)
        assertNull(q.words)
    }

    @Test fun favoriteChannelsNow() {
        val q = read("What's on my favorite channels right now?").query
        assertEquals(TimeWindow.NOW, q.time)
        assertTrue(q.favoritesOnly)
        assertEquals(setOf(ContentType.LIVE), q.lookIn())
        assertNull(q.words)
    }

    // ── Follow-ups change only what they name ──

    @Test fun onlyFromTheNinetiesKeepsTheGenre() {
        val first = read("Find me something funny").query
        val r = read("Only from the 90s", first)
        assertTrue(r.followUp)
        assertEquals(listOf("comedy"), r.query.genres)
        assertEquals(listOf(1990), r.query.decades)
        assertTrue(r.changed.any { it.contains("90s") })
    }

    @Test fun makeItShorterStepsDownAndStops() {
        var q = read("Tom Hanks movies").query
        q = read("Make it shorter", q).query
        assertEquals(ConciergeParser.SHORT_MINUTES, q.maxMinutes)
        assertEquals(listOf("Tom Hanks"), q.actors)
        q = read("make it shorter", q).query
        assertEquals(ConciergeParser.SHORT_MINUTES - ConciergeParser.STEP_MINUTES, q.maxMinutes)
        repeat(5) { q = read("shorter", q).query }
        assertEquals(ConciergeParser.MIN_SENSIBLE_MINUTES, q.maxMinutes)
    }

    @Test fun comediesInsteadReplacesTheGenreOnly() {
        val first = read("Action movies from the 80s").query
        val q = read("Show comedies instead", first).query
        assertEquals(listOf("comedy"), q.genres)
        assertEquals(listOf(1980), q.decades)
        assertEquals(setOf(ContentType.MOVIES), q.types)
    }

    @Test fun dontShowWatchedKeepsEverythingElse() {
        val first = read("Action movies from the 80s rated 7 or higher").query
        val q = read("Don't show things I've watched", first).query
        assertTrue(q.unwatched)
        assertEquals(listOf("action"), q.genres)
        assertEquals(7.0, q.minRating!!, 0.0)
        assertTrue(q.excludeGenres.isEmpty())
        // And back.
        assertFalse(read("include ones I've watched", q).query.unwatched)
    }

    @Test fun alsoAddsAGenre() {
        val first = read("comedy movies").query
        assertEquals(listOf("comedy", "drama"), read("also dramas", first).query.genres)
    }

    @Test fun aNewRequestStartsFresh() {
        val first = read("Action movies from the 80s").query
        val r = read("Tom Hanks movies", first)
        assertFalse(r.followUp)
        assertTrue(r.query.genres.isEmpty())
        assertTrue(r.query.decades.isEmpty())
    }

    @Test fun startOverClearsEverything() {
        val r = read("Start over", read("funny movies").query)
        assertTrue(r.reset)
        assertTrue(r.query.isEmpty)
        assertTrue(read("never mind").reset)
    }

    @Test fun removingAChipKeepsTheRest() {
        val q = read("Comedy movies from the 90s under two hours").query
        val less = q.without(Field.YEARS)
        assertTrue(less.decades.isEmpty())
        assertEquals(listOf("comedy"), less.genres)
        assertEquals(120, less.maxMinutes)
        assertTrue(q.chips().any { it.field == Field.RUNTIME && it.label == "Up to 2 h" })
    }

    // ── Synonyms, case and punctuation ──

    @Test fun synonymsCaseAndPunctuation() {
        assertEquals(listOf("horror"), read("SCARY FILMS!!!").query.genres)
        assertEquals(listOf("scifi"), read("sci-fi movies").query.genres)
        assertEquals(listOf("animation"), read("cartoons please").query.genres)
        assertEquals(listOf("romance"), read("a rom-com").query.genres)
        assertEquals(read("Funny movies").query, read("  funny   MOVIES?? ").query)
    }

    @Test fun anyOfSeveralGenres() {
        assertEquals(listOf("action", "comedy"), read("action or comedy movies").query.genres.sorted())
    }

    @Test fun allOfSeveralActors() {
        val q = read("movies starring Stallone and Schwarzenegger").query
        assertEquals(listOf("Stallone", "Schwarzenegger"), q.actors)
        assertTrue(q.allActors)
        assertFalse(read("movies starring Stallone or Schwarzenegger").query.allActors)
    }

    // ── Negation ──

    @Test fun negatedGenresAreLeftOut() {
        val q = read("comedies but no horror").query
        assertEquals(listOf("comedy"), q.genres)
        assertEquals(listOf("horror"), q.excludeGenres)
        assertEquals(listOf("horror"), read("nothing scary").query.excludeGenres)
        assertEquals(listOf("horror", "western"), read("no horror or westerns").query.excludeGenres)
    }

    @Test fun negationTakesOnlyTheGenre() {
        val q = read("no horror movies from the 80s").query
        assertEquals(listOf("horror"), q.excludeGenres)
        assertEquals(setOf(ContentType.MOVIES), q.types)
        assertEquals(listOf(1980), q.decades)
        assertTrue(q.genres.isEmpty())
    }

    @Test fun negatedQuotedTitleIsLeftOut() {
        val q = read("space movies not \"star wars\"").query
        assertEquals(listOf("star wars"), q.excludeWords)
        assertEquals(listOf("star wars"), q.movieRules().excludeKeywords)
    }

    @Test fun conflictingGenreAsks() {
        val r = read("comedy movies but no comedy")
        val question = r.question
        assertNotNull(question)
        assertEquals(2, question!!.options.size)
        assertEquals(listOf("comedy"), question.options[0].second.genres)
        assertEquals(listOf("comedy"), question.options[1].second.excludeGenres)
        assertTrue(question.options[1].second.genres.isEmpty())
    }

    @Test fun impossibleLengthAsks() {
        val first = read("movies over 2 hours").query
        assertEquals(120, first.minMinutes)
        // A follow-up that contradicts drops the old bound instead of asking.
        val q = read("under 90 minutes", first).query
        assertEquals(90, q.maxMinutes)
        assertNull(q.minMinutes)
        // Both in one request: asked.
        val r = read("movies over 3 hours and under 90 minutes")
        assertNotNull(r.question)
        assertEquals(2, r.question!!.options.size)
    }

    // ── Running times ──

    @Test fun durations() {
        assertEquals(120, ConciergeParser.minutes("two hours"))
        assertEquals(120, ConciergeParser.minutes("2 hrs"))
        assertEquals(90, ConciergeParser.minutes("an hour and a half"))
        assertEquals(90, ConciergeParser.minutes("1.5 hours"))
        assertEquals(150, ConciergeParser.minutes("two and a half hours"))
        assertEquals(90, ConciergeParser.minutes("90 minutes"))
        assertEquals(105, ConciergeParser.minutes("1h 45m"))
        assertEquals(30, ConciergeParser.minutes("half an hour"))
        assertNull(ConciergeParser.minutes("a while"))
        assertEquals(90, read("movies 90 minutes or less").query.maxMinutes)
        assertEquals(150, read("films at least 2 and a half hours").query.minMinutes)
        assertEquals(ConciergeParser.SHORT_MINUTES, read("something short").query.maxMinutes)
    }

    @Test fun ratingIsNotARunningTime() {
        val q = read("movies rated over 7").query
        assertEquals(7.0, q.minRating!!, 0.0)
        assertNull(q.minMinutes)
    }

    // ── People and unknown words ──

    @Test fun knownDirectorIsReadAsOne() {
        val q = read("Spielberg movies", roles = mapOf("spielberg" to MovieDetailsStore.Role.DIRECTOR)).query
        assertEquals(listOf("Spielberg"), q.directors)
        assertTrue(q.actors.isEmpty())
    }

    @Test fun ambiguousNameIsNoted() {
        val r = read("Eastwood movies")
        assertEquals(listOf("Eastwood"), r.query.actors)
        assertTrue(r.notes.any { it.contains("actor") })
    }

    @Test fun unknownWordsBecomeAVisibleTitleFilter() {
        val r = read("cozy rainy day movies")
        assertEquals("cozy rainy day", r.query.words)
        assertEquals("cozy rainy day", r.asTitleWords)
        assertTrue(r.notes.any { it.contains("titles") })
        assertTrue(r.query.chips().any { it.field == Field.WORDS })
    }

    @Test fun plainTitleIsJustWords() {
        val q = read("the office").query
        assertEquals("office", q.words)
        assertFalse(q.hasFilters)
    }

    @Test fun teamTonightLooksAtTheGuide() {
        val q = read("Yankees game tonight").query
        assertEquals(TimeWindow.TONIGHT, q.time)
        assertTrue(q.sports)
        assertEquals("Yankees", q.words)
        assertEquals(setOf(ContentType.LIVE), q.lookIn())
    }

    // ── Reminders and channels ──

    @Test fun reminderTargets() {
        assertEquals("Jeopardy", read("Alert me when Jeopardy is on tonight").query.remindAbout)
        assertEquals(TimeWindow.TONIGHT, read("Alert me when Jeopardy is on tonight").query.time)
        assertEquals("Chopped", read("remind me when Chopped is on tomorrow night").query.remindAbout)
        assertEquals(TimeWindow.TOMORROW, read("remind me when Chopped is on tomorrow night").query.time)
        assertEquals(TimeWindow.ANY, read("remind me when Chopped is on").query.time)
        assertTrue(read("remind me when the Yankees play").query.remindTeam)
        assertTrue(read("alert me for the next Lakers game").query.remindTeam)
        assertFalse(read("remind me when Jeopardy is on").query.remindTeam)
        assertEquals("Lakers", read("let me know when the Lakers play next").query.remindAbout)
        val r = read("remind me")
        assertEquals(Goal.REMIND, r.query.goal)
        assertNotNull(r.question)
        assertTrue(r.question!!.options.isEmpty())
    }

    @Test fun channelOfDecadeAndGenre() {
        val q = read("make me a channel of 80s action movies").query
        assertEquals(Goal.CREATE_CHANNEL, q.goal)
        assertEquals(listOf("action"), q.genres)
        assertEquals(listOf(1980), q.decades)
        val rules = q.movieRules()
        assertEquals(listOf("action"), rules.genres)
        assertFalse(rules.isEmpty)
    }

    @Test fun favoriteActorsBecomeRules() {
        val q = read("Create a channel with my favorite actors").query
        assertEquals(listOf("Tom Hanks", "Meg Ryan"), q.movieRules(listOf("Tom Hanks", "Meg Ryan")).actors)
        assertFalse(q.movieRules(listOf("Tom Hanks")).allActors)
    }

    // ── Time windows (device time zone, daylight saving) ──

    private val ny = ZoneId.of("America/New_York")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0) = LocalDateTime.of(y, mo, d, h, mi).atZone(ny).toInstant().toEpochMilli()

    @Test fun tonightRunsFromSixToFour() {
        val now = at(2026, 7, 15, 12)
        val r = TimeWindow.TONIGHT.range(now, ny)
        assertEquals(at(2026, 7, 15, 18), r.first)
        assertEquals(at(2026, 7, 16, 4), r.last)
        // Already evening: from now.
        val late = at(2026, 7, 15, 21, 30)
        assertEquals(late, TimeWindow.TONIGHT.range(late, ny).first)
        // After midnight: the rest of that night.
        val small = at(2026, 7, 16, 1)
        assertEquals(small..at(2026, 7, 16, 4), TimeWindow.TONIGHT.range(small, ny))
    }

    @Test fun tonightAcrossSpringForwardIsAnHourShorter() {
        // 2026-03-08 02:00 EST jumps to 03:00 EDT.
        val r = TimeWindow.TONIGHT.range(at(2026, 3, 7, 12), ny)
        assertEquals(9L * 3_600_000L, r.last - r.first)
    }

    @Test fun tomorrowAcrossFallBackIsTwentyFiveHours() {
        // 2026-11-01 02:00 EDT falls back to 01:00 EST.
        val r = TimeWindow.TOMORROW.range(at(2026, 10, 31, 15), ny)
        assertEquals(25L * 3_600_000L, r.last - r.first)
        assertEquals(at(2026, 11, 1, 0), r.first)
    }

    @Test fun todayEndsAtMidnightAndNowIsAMoment() {
        val now = at(2026, 7, 15, 20)
        assertEquals(now..at(2026, 7, 16, 0), TimeWindow.TODAY.range(now, ny))
        assertEquals(now..now, TimeWindow.NOW.range(now, ny))
    }
}
