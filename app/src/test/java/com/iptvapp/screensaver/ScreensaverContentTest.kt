package com.iptvapp.screensaver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/** What the showcase picks from the library, the weather parsing, and programme progress. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ScreensaverContentTest {

    private fun movie(id: Int, title: String, category: String = "|EN| ACTION", art: String? = "http://x/$id.jpg", rating: String? = "7.5") =
        SsCandidate(SsKind.MOVIE, id, title, category, null, rating, art, null)

    private val settings = ScreensaverSettings()

    @Test
    fun onlyTitlesWithArtworkAndNeverAdultOnes() {
        val picked = MoviePicker.pick(listOf(
            movie(1, "Heat (1995)"),
            movie(2, "Speed (1994)", art = null),
            movie(3, "Night Moves (1999)", category = "XXX ADULTS"),
            movie(4, "Something 18+ (2001)", category = "|EN| DRAMA"),
        ), settings, 2026, random = Random(1))
        assertEquals(listOf(1), picked.map { it.id })
    }

    @Test
    fun keepsToTheChosenDecadesAndGenres() {
        val all = listOf(movie(1, "Old (1975)"), movie(2, "Die Hard (1988)"), movie(3, "Scream (1996)", category = "|EN| HORROR"),
            movie(4, "Heat (1995)"))
        assertEquals(setOf(2, 3, 4), MoviePicker.pick(all, settings, 2026, random = Random(2)).map { it.id }.toSet())
        assertEquals(setOf(3, 4), MoviePicker.pick(all, settings.copy(decades = setOf(1990)), 2026, random = Random(3)).map { it.id }.toSet())
        assertEquals(setOf(3), MoviePicker.pick(all, settings.copy(genres = setOf("horror")), 2026, random = Random(4)).map { it.id }.toSet())
    }

    @Test
    fun titlesWithoutAYearOnlyFillUp() {
        val dated = (1..5).map { movie(it, "Film $it (199$it)") }
        val undated = (10..15).map { movie(it, "Mystery $it") }
        val picked = MoviePicker.pick(undated + dated, settings, 2026, count = 7, random = Random(5))
        assertEquals(7, picked.size)
        assertTrue(picked.take(5).all { it.year != null })
        assertTrue(picked.drop(5).all { it.year == null })
    }

    @Test
    fun factsComeFromTheCatalogAndAreNeverMadeUp() {
        val f = MoviePicker.pick(listOf(movie(1, "|EN| Heat (1995) 4K", rating = "0")), settings, 2026).single()
        assertEquals("Heat", f.title)
        assertEquals(1995, f.year)
        assertEquals(listOf("Action"), f.genres)
        assertNull(f.rating) // "0" means unknown, not zero stars
        assertNull(f.description)
        val s = MoviePicker.pick(listOf(SsCandidate(SsKind.SERIES, 9, "The Wire (2002)", "|EN| DRAMA", "Crime, Drama", "9.3",
            "http://x/9.jpg", "  Baltimore.  ")), settings, 2026).single()
        assertEquals("Baltimore.", s.description)
        assertEquals(9.3, s.rating!!, 0.001)
        assertTrue(s.genres.containsAll(listOf("Drama", "Crime")))
    }

    @Test
    fun theSameFilmTwiceIsShownOnce() {
        val picked = MoviePicker.pick(listOf(movie(1, "Heat (1995)"), movie(2, "|EN| Heat (1995) 4K")), settings, 2026)
        assertEquals(1, picked.size)
    }

    @Test
    fun longDescriptionsAreClippedAtAWord() {
        val clipped = MoviePicker.clip("word ".repeat(100), 50)
        assertTrue(clipped.length <= 51)
        assertTrue(clipped.endsWith("…"))
        assertFalse(clipped.contains("wor…"))
    }

    @Test
    fun programmeProgress() {
        val p = SsProgram("News", "", 1_000L, 3_000L)
        assertEquals(0f, p.progress(500L), 0.001f)
        assertEquals(0.5f, p.progress(2_000L), 0.001f)
        assertEquals(1f, p.progress(9_000L), 0.001f)
        assertTrue(p.isOn(1_000L))
        assertFalse(p.isOn(3_000L))
    }

    @Test
    fun weatherIsReadOrLeftOut() {
        val places = ScreensaverWeather.parsePlaces("""{"results":[{"name":"Springfield","latitude":39.8,"longitude":-89.6,"admin1":"Illinois","country":"United States"},
            {"name":"","latitude":1,"longitude":2}]}""")
        assertEquals(1, places.size)
        assertEquals("Springfield, Illinois, United States", places[0].name)
        assertTrue(ScreensaverWeather.parsePlaces("""{"generationtime_ms":0.1}""").isEmpty())
        assertTrue(ScreensaverWeather.parsePlaces("<html>").isEmpty())

        val now = ScreensaverWeather.parseForecast("""{"current":{"temperature_2m":5.0,"weather_code":61},
            "daily":{"temperature_2m_max":[8.0],"temperature_2m_min":[-1.0]}}""", "Springfield", 1L)
        assertNotNull(now)
        assertEquals("Rain", now!!.summary)
        assertEquals("41°F", now.temp(false))
        assertEquals("5°C", now.temp(true))
        assertEquals(8.0, now.highC!!, 0.0)
        assertNull(ScreensaverWeather.parseForecast("""{"error":true}""", "X", 1L))
    }

    @Test
    fun personalPhotosAreShrunkToScreenSize() {
        assertEquals(1, ScreensaverPhotos.sampleSize(1920, 1080))
        assertEquals(2, ScreensaverPhotos.sampleSize(4032, 3024))
        assertEquals(4, ScreensaverPhotos.sampleSize(8000, 6000))
    }
}
