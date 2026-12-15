package com.iptvapp.data.moviechannels

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Saved My Channels progress across logins, and the title a Movie Channel player carries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MovieChannelRound9Test {
    private fun store() = CustomChannelStore(
        ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("round9-test", Context.MODE_PRIVATE))

    @Test
    fun aPreferenceChangeForgetsLaterDaysOnEveryLoginOfTheProfileOnly() {
        val s = store()
        val def = CustomChannel(CustomChannel.newId(), "Mine", categoryIds = listOf("1"))
        for (provider in listOf("a", "b")) for (day in 10L..13L) s.saveProgress(provider, "p1", def, day, CustomProgress(day.toInt(), emptyMap()))
        for (day in 10L..13L) s.saveProgress("a", "p2", def, day, CustomProgress(day.toInt(), emptyMap()))

        s.forgetProgressAfterEverywhere("p1", 11L)

        assertEquals(setOf(10L, 11L), s.progress("a", "p1", def).keys)
        assertEquals(setOf(10L, 11L), s.progress("b", "p1", def).keys)
        assertEquals(CustomProgress(11, emptyMap()), s.progress("b", "p1", def)[11L])
        assertEquals(setOf(10L, 11L, 12L, 13L), s.progress("a", "p2", def).keys)
    }

    @Test
    fun theTunedTitleTravelsWithoutItsPoster() {
        val t = MovieChannels.Title("v7", "Heat", "http://poster", "mkv", 6000, 7, null, null)
        assertEquals(t.copy(poster = null), MovieChannels.titleOf(MovieChannels.titleBundle(t)))
        val e = MovieChannels.Title("e9", "Pilot", null, "mp4", null, -1, "9", "Show")
        assertEquals(e, MovieChannels.titleOf(MovieChannels.titleBundle(e)))
        assertNull(MovieChannels.titleOf(null))
    }

    @Test
    fun aChannelsOwnApplyNowLeavesSmartChannelsStartDayAlone() {
        val s = SmartPrefsStore(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("round11-test", Context.MODE_PRIVATE))
        val today = 20_000L
        val own = SmartPrefs(minYear = 1980)
        s.setOverride("prov", "p1", "g:1", own, today, now = true)
        assertEquals(today + 1, s.smartFromDay(today))
        assertEquals(own, s.overrideOn("prov", "p1", "g:1", today))
        assertNull(s.overrideOn("prov", "p1", "g:2", today))
    }

    @Test
    fun applyNowStartsSmartChannelsForThatProfileOnly() {
        val s = SmartPrefsStore(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("round14-test", Context.MODE_PRIVATE))
        val today = 20_000L
        assertEquals(today + 1, s.smartFromDay(today))
        s.applyNow("prov", "p1", today)
        assertEquals(today, s.smartFromDay(today, "p1"))
        assertEquals(today + 1, s.smartFromDay(today, "p2"))
        assertEquals(today + 1, s.smartFromDay(today))
    }
}
