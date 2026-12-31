package com.iptvapp.data.roost

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoostReportsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val home = FakeRoost()
    private val away = FakeRoost(front = null, full = false)

    @Before fun open() {
        RoostReports.resetForTest()
        RoostReports.plays = { listOf("h264", "hevc") to listOf("aac") }
        home.offers = OFFERS
    }

    @After fun close() {
        ServerRoutes.all().forEach { ServerRoutes.save(context, it.home, null, false) }
        ServerRoutes.resetForTest(); RoostReports.resetForTest()
        home.stop(); away.stop()
    }

    private fun FakeRoost.url(id: Int = 1, end: String = ".ts") = "$address/live/me/s%20cret/$id$end"
    private fun FakeRoost.said(what: String) = asked.filter { "action=roost_$what" in it }
    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000L
        while (!done() && System.nanoTime() < end) Thread.sleep(5)
        assertTrue("$what: ${home.asked}", done())
    }

    @Test fun roostHearsWhatThisDevicePlaysAndThatAPictureFroze() = runBlocking {
        assertFalse(RoostReports.listens(home.url()))
        RoostReports.opened(home.url())
        until("the formats") { home.said("device").size == 1 }
        assertTrue(RoostReports.listens(home.url(2)))
        assertTrue(home.said("device").single().let { "username=me&password=s%20cret" in it && "video=h264" in it && it.endsWith("audio=aac") || "%2C" in it })
        assertTrue("another place", RoostReports.frozen(home.url(7)))
        assertTrue(home.said("report").single().endsWith("stream_id=7&event=frozen"))
        home.switched = false
        assertFalse(RoostReports.frozen(home.url(7)))

        RoostReports.picture(home.url(7), 1_234)
        until("the time") { home.said("report").any { it.endsWith("event=picture&ms=1234") } }
        assertEquals("one sign-in did for all of it", 1, home.asked.count { "action=" !in it && it.startsWith("/player_api") })
    }

    @Test fun anotherProviderIsAskedNothing() {
        home.front = "Welcome"
        RoostReports.opened(home.url())
        until("its front page") { "/" in home.asked }
        Thread.sleep(300)
        assertEquals("never the login", listOf("/"), home.asked.toList())
        assertFalse(RoostReports.listens(home.url()))
    }

    @Test fun anOlderRoostIsLeftAlone() {
        home.offers = """{"api":1}"""
        RoostReports.opened(home.url())
        RoostReports.picture(home.url(), 900)
        until("the sign-in") { home.asked.any { it.startsWith("/player_api") } }
        Thread.sleep(300)
        assertFalse(RoostReports.listens(home.url()))
        assertEquals(0, home.said("device").size + home.said("report").size)
    }

    @Test fun awayFromHomeItGoesWhereTheStreamGoes() {
        ServerRoutes.save(context, home.address, away.address, full = false)
        home.front = "Printer setup"
        RoostReports.opened(home.url())
        until("the away address") { away.asked.any { it.startsWith("/player_api") } }
        Thread.sleep(300)
        assertFalse("it offers nothing there", RoostReports.listens(home.url()))
        assertFalse("the login never went to the stranger", home.asked.any { "password" in it })
    }

    @Test fun aRoostThatIsGoneIsNoTrouble() = runBlocking {
        RoostReports.opened(home.url())
        until("the formats") { home.said("device").size == 1 }
        home.stop()
        assertFalse(RoostReports.frozen(home.url()))
    }

    @Test fun onlyLiveChannels() {
        val p = RoostReports.placeOf("http://10.0.0.5:8180/live/me/pw/12.m3u8")!!
        assertEquals(listOf("http://10.0.0.5:8180", "me", "pw", 12, true), listOf(p.base, p.username, p.password, p.id, p.list))
        assertEquals("http://h/sub", RoostReports.placeOf("http://h/sub/live/me/pw/12.ts")!!.base)
        assertEquals(12, RoostReports.placeOf("http://h/me/pw/12")!!.id)
        for (other in listOf("http://h/movie/me/pw/12.ts", "http://h/series/me/pw/12.ts", "http://h/live/me/pw/12.mp4", "http://h/12.ts", "file:///data/index.m3u8", ""))
            assertNull(other, RoostReports.placeOf(other))
    }

    private companion object { const val OFFERS = """{"api":1,"report":["frozen","picture"],"device":true}""" }
}
