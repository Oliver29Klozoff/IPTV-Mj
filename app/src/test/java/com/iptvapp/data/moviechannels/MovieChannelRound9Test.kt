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
}
