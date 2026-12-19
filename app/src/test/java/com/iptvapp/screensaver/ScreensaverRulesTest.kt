package com.iptvapp.screensaver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings saving, when it may start by itself, and the screen-care maths. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ScreensaverRulesTest {

    private val on = ScreensaverSettings(enabled = true, idleMinutes = 5)
    private fun facts(idleMin: Double = 6.0, inFront: Boolean = true, allows: Boolean = true, playing: Boolean = false,
                      support: Boolean = false, focused: Boolean = true, car: Boolean = false) =
        IdleFacts(nowMs = 10_000_000L, lastInputMs = 10_000_000L - (idleMin * 60_000).toLong(), inFront = inFront,
            screenAllows = allows, playing = playing, support = support, windowFocused = focused, car = car)

    // ── preferences ─────────────────────────────────────────────────────────

    @Test
    fun startingByItselfIsOffUntilTurnedOn() {
        val d = ScreensaverSettings()
        assertFalse(d.enabled)
        assertFalse(ScreensaverSettings.fromJson(null).enabled)
        assertFalse(IdleRules.shouldStart(d, facts(idleMin = 600.0)))
        assertEquals(listOf(IdleBlock.TURNED_OFF), IdleRules.blocks(d, facts()))
    }

    @Test
    fun everySettingSurvivesSavingAndLoading() {
        val s = ScreensaverSettings(
            enabled = true, idleMinutes = 15, mode = null,
            rotation = setOf(ScreensaverMode.CINEMATIC, ScreensaverMode.CLOCK), rotateMinutes = 10,
            brightness = 40, animation = AnimationSpeed.SLOW, clock24 = true,
            weatherPlace = WeatherPlace("Boston, Massachusetts, United States", 42.36, -71.06), celsius = true,
            channels = listOf(5, 9, 2), decades = setOf(1990, 2000), genres = setOf("action", "horror"),
            widgets = setOf(ScreensaverWidget.CLOCK, ScreensaverWidget.WEATHER), night = NightMode.ON,
            hidePersonal = true, photoSource = PhotoSource.PERSONAL,
        )
        assertEquals(s, ScreensaverSettings.fromJson(s.toJson().toString()))
    }

    @Test
    fun damagedOrOddValuesFallBackSafely() {
        assertEquals(ScreensaverSettings(), ScreensaverSettings.fromJson("{not json"))
        val odd = ScreensaverSettings.fromJson("""{"enabled":true,"idle":7,"mode":"warp","brightness":5,"decades":[1950,1990],
            "place":{"name":"X","lat":500,"lon":1},"channels":[1,2,3,4,5,6,7,8,9,10],"rotation":[]}""")
        assertTrue(odd.enabled)
        assertEquals(5, odd.idleMinutes) // 7 isn't a choice
        assertEquals(ScreensaverMode.DASHBOARD, odd.mode)
        assertEquals(20, odd.brightness)
        assertEquals(setOf(1990), odd.decades)
        assertNull(odd.weatherPlace)
        assertEquals(ScreensaverSettings.MAX_CHANNELS, odd.channels.size)
        assertEquals(ScreensaverSettings().rotation, odd.rotation)
    }

    @Test
    fun takingTurnsNeverLeavesNothingToShow() {
        assertEquals(listOf(ScreensaverMode.CLOCK), ScreensaverSettings(mode = ScreensaverMode.CLOCK).modes)
        assertEquals(listOf(ScreensaverMode.DASHBOARD), ScreensaverSettings(mode = null, rotation = emptySet()).modes)
        assertEquals(listOf(ScreensaverMode.CINEMATIC, ScreensaverMode.PHOTOS),
            ScreensaverSettings(mode = null, rotation = setOf(ScreensaverMode.PHOTOS, ScreensaverMode.CINEMATIC)).modes)
    }

    @Test
    fun hidingPersonalThingsHidesContinueWatchingAndFavoritesShows() {
        val s = ScreensaverSettings(hidePersonal = true)
        assertFalse(s.shows(ScreensaverWidget.CONTINUE))
        assertFalse(s.shows(ScreensaverWidget.ON_NOW))
        assertTrue(s.shows(ScreensaverWidget.CLOCK))
        assertTrue(s.shows(ScreensaverWidget.RECOMMENDED))
    }

    // ── idle detection and playback protection ──────────────────────────────

    @Test
    fun startsOnlyAfterTheChosenWait() {
        assertFalse(IdleRules.shouldStart(on, facts(idleMin = 4.9)))
        assertTrue(IdleRules.shouldStart(on, facts(idleMin = 5.0)))
        assertTrue(IdleRules.shouldStart(on.copy(idleMinutes = 1), facts(idleMin = 1.0)))
        assertFalse(IdleRules.shouldStart(on.copy(idleMinutes = 30), facts(idleMin = 29.0)))
    }

    @Test
    fun aKeyOrTouchStartsTheWaitAgain() {
        val f = facts(idleMin = 6.0)
        assertTrue(IdleRules.shouldStart(on, f))
        assertFalse(IdleRules.shouldStart(on, f.copy(lastInputMs = f.nowMs - 1_000L)))
    }

    @Test
    fun neverOverPlaybackSupportDialogsOrInACar() {
        assertEquals(listOf(IdleBlock.PLAYING), IdleRules.blocks(on, facts(playing = true)))
        assertEquals(listOf(IdleBlock.SUPPORT), IdleRules.blocks(on, facts(support = true)))
        assertEquals(listOf(IdleBlock.DIALOG), IdleRules.blocks(on, facts(focused = false)))
        assertEquals(listOf(IdleBlock.SCREEN_SAYS_NO), IdleRules.blocks(on, facts(allows = false)))
        assertEquals(listOf(IdleBlock.CAR), IdleRules.blocks(on, facts(car = true)))
        assertTrue(IdleRules.blocks(on, facts(inFront = false)).contains(IdleBlock.NOT_IN_FRONT))
        for (f in listOf(facts(playing = true), facts(support = true), facts(focused = false), facts(allows = false), facts(car = true), facts(inFront = false)))
            assertFalse(IdleRules.shouldStart(on, f.copy(lastInputMs = 0)))
    }

    @Test
    fun checksAreSpacedSensibly() {
        assertEquals(60_000L, IdleRules.nextCheckMs(on.copy(idleMinutes = 30), facts(idleMin = 0.0)))
        assertEquals(1_000L, IdleRules.nextCheckMs(on, facts(idleMin = 10.0)))
        assertEquals(30_000L, IdleRules.nextCheckMs(on, facts(idleMin = 4.5)))
    }

    // ── display protection ──────────────────────────────────────────────────

    @Test
    fun contentKeepsMovingWithinASmallArea() {
        val seen = (0 until 100).map { DisplayCare.drift(it * 7_000L) }
        assertTrue(seen.all { (x, y) -> Math.abs(x) <= DisplayCare.DRIFT_DP + 0.01 && Math.abs(y) <= DisplayCare.DRIFT_DP + 0.01 })
        assertTrue(seen.map { it.first.toInt() to it.second.toInt() }.toSet().size > 20)
        // Even with animation off it still moves (slower), so nothing sits on the same pixels.
        assertTrue(DisplayCare.drift(0L, 0f) != DisplayCare.drift(10 * 60_000L, 0f))
    }

    @Test
    fun itDimsOverTimeAndAtNight() {
        val s = ScreensaverSettings(brightness = 100, night = NightMode.AUTO)
        assertEquals(1f, DisplayCare.level(s, 0L, 14), 0.001f)
        val later = DisplayCare.level(s, 40 * 60_000L, 14)
        val latest = DisplayCare.level(s, 3 * 60 * 60_000L, 14)
        assertTrue(later < 1f && latest < later)
        assertEquals(DisplayCare.DIM_FLOOR, latest, 0.001f)
        assertEquals(DisplayCare.NIGHT_LEVEL, DisplayCare.level(s, 0L, 23), 0.001f)
        assertEquals(DisplayCare.NIGHT_LEVEL, DisplayCare.level(s, 0L, 3), 0.001f)
        assertEquals(1f, DisplayCare.level(s.copy(night = NightMode.OFF), 0L, 23), 0.001f)
        assertEquals(DisplayCare.NIGHT_LEVEL, DisplayCare.level(s.copy(night = NightMode.ON), 0L, 12), 0.001f)
        assertEquals(0.4f, DisplayCare.level(s.copy(brightness = 40, night = NightMode.OFF), 0L, 12), 0.001f)
    }

    @Test
    fun theScreenMaySleepAfterAnHour() {
        assertTrue(DisplayCare.keepAwake(59 * 60_000L))
        assertFalse(DisplayCare.keepAwake(60 * 60_000L))
    }
}
