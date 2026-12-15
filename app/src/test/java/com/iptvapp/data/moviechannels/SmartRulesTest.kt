package com.iptvapp.data.moviechannels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Smart Movie Channels' rules: release years, ratings, what may play and the weighted draw. */
class SmartRulesTest {
    private val year = 2026

    @Test
    fun releaseYearsReadFromTitles() {
        assertEquals(1988, MovieFacts.yearFromTitle("Die Hard (1988)", year))
        assertEquals(1999, MovieFacts.yearFromTitle("The Matrix (1999)", year))
        assertEquals(2000, MovieFacts.yearFromTitle("Gladiator - 2000", year))
        assertEquals(2022, MovieFacts.yearFromTitle("Top Gun: Maverick (2022)", year))
        assertEquals(2015, MovieFacts.yearFromTitle("US | Action Movie (2015) 4K", year))
        assertEquals(1995, MovieFacts.yearFromTitle("|EN| Heat [1995]", year))
        assertEquals(2000, MovieFacts.yearFromTitle("Gladiator – 2000 4K", year))
        assertEquals(2019, MovieFacts.yearFromTitle("1917 (2019)", year))
    }

    @Test
    fun numbersThatAreTitlesAreNotYears() {
        for (t in listOf("1917", "2012", "2001: A Space Odyssey", "300", "Blade Runner 2049", "Death Race 2000",
            "Movie (2023-05-12)", "Aliens (Remastered 2015)", "Jaws Remastered (2012)", "Movie 1080p", "Film 2160p", "- 2012")) {
            assertNull(t, MovieFacts.yearFromTitle(t, year))
        }
        // A year beyond next year is a title number, not a release.
        assertNull(MovieFacts.yearFromTitle("Future (2049)", year))
        // The first bracketed year is the release; a later remaster year is ignored.
        assertEquals(1979, MovieFacts.yearFromTitle("Alien (1979) (Remastered 2003)", year))
    }

    @Test
    fun providerReleaseDates() {
        assertEquals(1988, MovieFacts.yearFromReleaseDate("1988-07-15", year))
        assertEquals(1988, MovieFacts.yearFromReleaseDate("15/07/1988", year))
        assertNull(MovieFacts.yearFromReleaseDate("", year))
        assertNull(MovieFacts.yearFromReleaseDate("unknown", year))
    }

    @Test
    fun ratingsOnOneScaleAndMissingIsUnknownNotBad() {
        assertEquals(7.5, MovieFacts.rating10("7.5")!!, 1e-9)
        assertEquals(7.5, MovieFacts.rating10("7,5")!!, 1e-9)
        assertEquals(8.2, MovieFacts.rating10("82")!!, 1e-9)
        assertNull(MovieFacts.rating10("0"))
        assertNull(MovieFacts.rating10(""))
        assertNull(MovieFacts.rating10(null))
        assertNull(MovieFacts.rating10("N/A"))
        assertNull(MovieFacts.rating10("1000"))
    }

    @Test
    fun popularOnlyFromTheProvidersOwnCategories() {
        assertTrue(MovieFacts.isPopularCategory("EN | Trending Now"))
        assertTrue(MovieFacts.isPopularCategory("Top 100"))
        assertTrue(MovieFacts.isPopularCategory("Box Office"))
        assertFalse(MovieFacts.isPopularCategory("Action"))
        assertFalse(MovieFacts.isPopularCategory("Desktop Movies"))
        assertFalse(MovieFacts.isPopularCategory(null))
    }

    @Test
    fun defaultsAre1980AndNewerWithUnknownsAllowed() {
        val p = SmartPrefs()
        assertEquals(1980, p.minYear)
        assertTrue(p.allows(1980, null))
        assertTrue(p.allows(2024, 3.0))
        assertFalse(p.allows(1979, 9.0))
        assertTrue(p.allows(null, null))
        // Strict: unknown years are left out.
        assertFalse(p.copy(includeUnknownYear = false).allows(null, 8.0))
        // All years.
        assertTrue(p.copy(minYear = 0).allows(1950, null))
    }

    @Test
    fun customRangesAndMinimumRatings() {
        val p = SmartPrefs(minYear = 1990, maxYear = 1999)
        assertTrue(p.allows(1990, null))
        assertTrue(p.allows(1999, null))
        assertFalse(p.allows(2000, null))
        assertFalse(p.allows(1989, null))
        val rated = SmartPrefs(minYear = 0, minRating = 5.5)
        assertTrue(rated.allows(2000, 5.5))
        assertFalse(rated.allows(2000, 5.4))
        // An unknown rating plays unless that's switched off.
        assertTrue(rated.allows(2000, null))
        assertFalse(rated.copy(includeUnknownRating = false).allows(2000, null))
    }

    @Test
    fun favouredDecadesOnlyFavourTheyDontFilter() {
        val p = SmartPrefs(minYear = 0, decades = setOf(1980, SmartPrefs.EARLIER))
        assertTrue(p.favoursDecade(1985))
        assertTrue(p.favoursDecade(1962))
        assertFalse(p.favoursDecade(1995))
        assertFalse(p.favoursDecade(null))
        assertTrue(p.allows(1995, null))
        assertTrue(SmartSelection.weight(SmartSelection.Facts(1985, null, false), p) > SmartSelection.weight(SmartSelection.Facts(1995, null, false), p))
    }

    @Test
    fun weightsUseOnlyWhatIsKnown() {
        val p = SmartPrefs()
        val plain = SmartSelection.weight(SmartSelection.Facts(null, null, false), p)
        assertEquals(1.0, plain, 1e-9)
        assertTrue(SmartSelection.weight(SmartSelection.Facts(null, 9.0, false), p) > plain)
        assertTrue(SmartSelection.weight(SmartSelection.Facts(null, null, true), p) > plain)
        // Popular and rated are separate: a well-rated film isn't counted as popular.
        assertEquals(plain, SmartSelection.weight(SmartSelection.Facts(null, 9.0, false), p.copy(preferRated = false)), 1e-9)
        assertEquals(plain, SmartSelection.weight(SmartSelection.Facts(null, null, true), p.copy(preferPopular = false)), 1e-9)
    }

    @Test
    fun theWeightedDrawIsTheSameEveryTimeAndFavoursWithoutLockingOut() {
        val items = (1..200).map { "v$it" }
        val heavy = items.take(20).toSet()
        val weight: (String) -> Double = { if (it in heavy) 6.0 else 1.0 }
        val a = SmartSelection.weightedOrder(items, { it }, weight, 42L)
        assertEquals(a, SmartSelection.weightedOrder(items.reversed(), { it }, weight, 42L))
        assertEquals(items.toSet(), a.toSet())
        // The favoured come up early more often than chance (20 of 200 would be 2 in the first 20)...
        assertTrue(a.take(20).count { it in heavy } >= 6)
        // ...but ordinary films still get a share of the top.
        assertTrue(a.take(20).any { it !in heavy })
        assertTrue(a != SmartSelection.weightedOrder(items, { it }, weight, 43L))
    }

    @Test
    fun aStretchOfDaysNeverRepeatsAFilmWhenThereAreEnough() {
        val items = (1..7 * SmartSelection.PER_DAY).map { "v$it" }
        val days = SmartSelection.stretchDays(items.size, true)
        assertEquals(7, days)
        val start = 20_000L / days * days
        val firstOfEachDay = (start until start + days).map { d ->
            SmartSelection.dayOrder(items, { it }, { 1.0 }, "g:action", d, true).take(SmartSelection.PER_DAY)
        }
        val all = firstOfEachDay.flatten()
        assertEquals(all.size, all.toSet().size)
        // Without "reduce repeats" each day is its own draw.
        assertEquals(1, SmartSelection.stretchDays(items.size, false))
        // A tiny pool can't avoid repeats: one day at a time.
        assertEquals(1, SmartSelection.stretchDays(5, true))
    }

    @Test
    fun specialChannelsKeepTheirOwnRotations() {
        fun ch(kind: MovieChannels.Kind, cat: String, name: String = "X", group: Int = -1, rotations: Int = 1) =
            MovieChannels.Channel("k", 1, name, kind, cat, classicGroup = group, rotations = rotations)
        assertFalse(MovieChannels.usesPreferences(ch(MovieChannels.Kind.GENRE, MovieGenres.CHRISTMAS)))
        assertFalse(MovieChannels.usesPreferences(ch(MovieChannels.Kind.GENRE, MovieGenres.CHRISTMAS, group = 2, rotations = 4)))
        assertFalse(MovieChannels.usesPreferences(ch(MovieChannels.Kind.MOVIES, "9", name = "EN | Christmas Movies")))
        assertFalse(MovieChannels.usesPreferences(ch(MovieChannels.Kind.SERIES, "9")))
        assertFalse(MovieChannels.usesPreferences(ch(MovieChannels.Kind.CUSTOM, "")))
        assertTrue(MovieChannels.usesPreferences(ch(MovieChannels.Kind.GENRE, "action")))
        assertTrue(MovieChannels.usesPreferences(ch(MovieChannels.Kind.MOVIES, "9", name = "EN | Action")))
        assertTrue(MovieChannels.usesPreferences(ch(MovieChannels.Kind.DECADE, "decade-1990")))
    }

    @Test
    fun aChangeCountsFromTomorrowUnlessAppliedNow() {
        val old = Dated.of(SmartPrefs())
        val next = Dated.change(old, SmartPrefs(), SmartPrefs(minYear = 2000), today = 100, now = false)
        assertEquals(1980, next.on(100).minYear)
        assertEquals(2000, next.on(101).minYear)
        val now = Dated.change(old, SmartPrefs(), SmartPrefs(minYear = 2000), today = 100, now = true)
        assertEquals(2000, now.on(100).minYear)
        // Two changes on one day: today keeps what it had.
        val twice = Dated.change(next, SmartPrefs(), SmartPrefs(minYear = 2010), today = 100, now = false)
        assertEquals(1980, twice.on(100).minYear)
        assertEquals(2010, twice.on(101).minYear)
    }

    @Test
    fun restoringKeepsTodayAsShownAndUndoIsImmediate() {
        val active = Excluded(1, "a", "A", fromDay = 90)
        val markedToday = Excluded(2, "b", "B", fromDay = 101)
        val restored = Excluded.restored(listOf(active, markedToday), null, today = 100)
        // Marked today (counting from tomorrow): simply gone.
        assertEquals(listOf(1), restored.map { it.streamId })
        // Already counting today: still out today, back tomorrow, and off the list.
        assertTrue(restored.single().on(100))
        assertFalse(restored.single().on(101))
        assertFalse(restored.single().listed)
        // Restoring one leaves the rest alone.
        assertEquals(listOf(active, markedToday).map { it.streamId }.toSet(),
            Excluded.restored(listOf(active, markedToday), setOf(99), 100).map { it.streamId }.toSet())
    }

    @Test
    fun earlierDaysKeepTheirValueEvenAfterApplyNow() {
        // Changed on day 100 for day 101, then on 101 applied at once: day 100 (a started-over
        // channel may still be on it) keeps 1980, 101 keeps 2000 until its own change.
        val a = Dated.change(Dated.of(SmartPrefs()), SmartPrefs(), SmartPrefs(minYear = 2000), today = 100, now = false)
        val b = Dated.change(a, SmartPrefs(), SmartPrefs(minYear = 2010), today = 101, now = true)
        assertEquals(1980, b.on(100).minYear)
        assertEquals(2010, b.on(101).minYear)
        assertEquals(2010, b.current.minYear)
        // A pending change applied now leaves earlier days alone too.
        val c = Dated.change(b, SmartPrefs(), SmartPrefs(minYear = 1990), today = 101, now = false).applyNow(101)
        assertEquals(1980, c.on(100).minYear)
        assertEquals(1990, c.on(101).minYear)
        assertFalse(c.pendingAfter(101))
        // Days long gone are forgotten; what they had becomes the oldest value.
        val d = Dated.change(c, SmartPrefs(), SmartPrefs(minYear = 2020), today = 101 + Dated.KEEP_DAYS + 1, now = false)
        assertTrue(d.entries.size <= 3)
        assertEquals(1990, d.on(0).minYear)
    }
}
