package com.iptvapp.data.moviechannels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class MovieGenresTest {

    private fun ids(category: String) = MovieGenres.genresOf(category).map { it.id }

    @Test
    fun providerCategoryNamesFindTheirGenres() {
        assertEquals(listOf("action", "thriller"), ids("|EN| ACTION/THRILLER"))
        assertEquals(listOf("crime"), ids("|EN| 4K MAFIA & GANGSTER"))
        assertEquals(listOf("comedy", "documentary"), ids("|EN| 4K DOCUMENTARY/MUSIC/ STAND-UP"))
        assertEquals(listOf("family"), ids("|EN| 4K CHILDREN"))
        assertEquals(listOf("animation"), ids("|EN| ANIME"))
        assertEquals(listOf("faith"), ids("|EN| BIBLICAL/RELIGIOUS"))
        assertEquals(listOf("adventure"), ids("|EN| ADVENTURE MOVIES"))
        assertEquals(listOf("christmas"), ids("VIP | CHRISTMAS"))
        assertEquals(listOf("horror"), ids("EN - HORROR"))
        assertEquals(listOf("scifi"), ids("SCI-FI & FANTASY").take(1))
    }

    @Test
    fun wordsInsideOtherWordsDontCount() {
        assertTrue(ids("|EN| STAR WARS COLLECTION").isEmpty())
        assertTrue(ids("|EN| ACTORS & DIRECTORS").isEmpty())
        assertTrue(ids("|EN| BET/ALLBLK MOVIES").isEmpty())
        assertEquals(listOf("war"), ids("|EN| WAR MOVIES"))
    }

    @Test
    fun holidayFilmsAreFoundByWholeWords() {
        assertTrue(MovieGenres.isHolidayTitle("The Christmas Chronicles (2018)"))
        assertTrue(MovieGenres.isHolidayTitle("EN - Elf (2003)"))
        assertTrue(MovieGenres.isHolidayTitle("How the Grinch Stole Christmas"))
        assertTrue(MovieGenres.isHolidayTitle("Home Alone 2: Lost in New York"))
        assertFalse(MovieGenres.isHolidayTitle("Self Reliance"))
        assertFalse(MovieGenres.isHolidayTitle("Shelf Life"))
        assertFalse(MovieGenres.isHolidayTitle("Die Hard 2"))
    }

    @Test
    fun christmasClassicsAreTheWellKnownFilms() {
        listOf(
            "|EN| Home Alone (1990)", "EN - Home Alone 2: Lost in New York", "Home Alone 2 - Lost in New York (1992) [4K]",
            "Elf (2003)", "Elf - 2003", "The Santa Clause", "The Santa Clause 2 (2002)", "National Lampoon's Christmas Vacation",
            "Dr. Seuss' How the Grinch Stole Christmas", "Gremlins 4K", "Die Hard (1988)", "|EN| Bad Santa (2003)",
        ).forEach { assertTrue(it, MovieGenres.isChristmasClassic(it)) }
        listOf(
            "Home Alone 3", "Home Alone: The Holiday Heist", "Home Sweet Home Alone", "A Very Merry Christmas Wedding",
            "Elf Pets: A Fox Cub's Christmas Tale", "Santa Claus Conquers the Martians", "Die Hard 2",
            // Taken off Classics by the owner.
            "It's a Wonderful Life", "Miracle on 34th Street (1947)", "The Polar Express", "Klaus (2019)", "Love Actually",
            "Scrooged (1988)", "A Christmas Carol (2009)", "Disney's A Christmas Carol",
        ).forEach { assertFalse(it, MovieGenres.isChristmasClassic(it)) }
        // Classics, and the films taken off them, still play on the Christmas channel.
        listOf("Die Hard", "Bad Santa", "It's a Wonderful Life", "Klaus", "The Polar Express", "Love Actually", "Scrooged")
            .forEach { assertTrue(it, MovieGenres.isHolidayTitle(it)) }
    }

    @Test
    fun theDatabaseSearchReachesEveryClassic() {
        val words = MovieGenres.HOLIDAY_SEARCH_WORDS.map { MovieGenres.classicKey(it) }
        MovieGenres.listedFilms.forEach { key -> assertTrue(key, words.any { key.contains(it) }) }
    }

    @Test
    fun theHolidaySeasonRunsNovemberToTwelfthNight() {
        assertTrue(MovieGenres.inHolidaySeason(LocalDate.of(2026, 11, 1)))
        assertTrue(MovieGenres.inHolidaySeason(LocalDate.of(2026, 12, 25)))
        assertTrue(MovieGenres.inHolidaySeason(LocalDate.of(2027, 1, 6)))
        assertFalse(MovieGenres.inHolidaySeason(LocalDate.of(2027, 1, 7)))
        assertFalse(MovieGenres.inHolidaySeason(LocalDate.of(2026, 10, 31)))
    }

    @Test
    fun copiesMatchButRemakesDont() {
        assertEquals(MovieGenres.sameFilmKey("EN - Die Hard (1988)"), MovieGenres.sameFilmKey("Die Hard (1988) [4K]"))
        assertTrue(MovieGenres.sameFilmKey("Halloween (1978)") != MovieGenres.sameFilmKey("Halloween (2018)"))
        assertTrue(MovieGenres.sameFilmKey("Blade Runner 2049 (2017)") != MovieGenres.sameFilmKey("Blade Runner (1982)"))
        assertEquals("", MovieGenres.sameFilmKey("(2020)"))
    }

    @Test
    fun fourKCategoriesAreRecognised() {
        assertTrue(MovieGenres.is4k("|EN| 4K MOVIES"))
        assertTrue(MovieGenres.is4k("UHD ACTION"))
        assertFalse(MovieGenres.is4k("|EN| ACTION/THRILLER"))
    }
}
