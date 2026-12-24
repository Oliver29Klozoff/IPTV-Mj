package com.iptvapp.ui.guide

import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.R
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.local.entities.EpgEntity
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.SplashActivity
import com.iptvapp.ui.cinematic.RealScreens
import com.iptvapp.ui.home.HomeViewModel
import com.iptvapp.ui.home.TvHomeActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** v8.69: MKTV opens without waiting, and the guide opens on what it shows instead of on all that is stored. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch-dpad")
class FastGuideTest {
    @get:Rule val screens = ScreenRule()
    private val opened = ArrayList<RealScreens>()
    private fun screens() = RealScreens(screens, InterfaceMode.CLASSIC).also { opened += it }
    @After fun clean() = opened.forEach { it.close() }

    private val hour = 3_600_000L
    private val now = System.currentTimeMillis()
    private fun show(id: String, channel: Int, title: String, startMs: Long, length: Long = hour) =
        EpgEntity(-1, id, channel, title, "About $title", startMs / 1000, (startMs + length) / 1000, 0, 0)

    private fun RealScreens.add(vararg shows: EpgEntity) = runBlocking { app.db.epgDao().upsertEpg(shows.toList()) }
    private fun RealScreens.sql(text: String) = app.db.openHelper.writableDatabase.execSQL(text)
    private fun RealScreens.guide() = open(EpgTimelineActivity::class.java).also { settle(40) }
    private val EpgTimelineActivity.model get() = ViewModelProvider(this)[HomeViewModel::class.java]
    private val EpgTimelineActivity.list get() = findViewById<RecyclerView>(R.id.rvTimeline)

    @Test
    fun `the guide opens on about a day, and a search or another day brings in the rest`() = screens().run {
        add(show("later", 100, "Faraway Final", now + 50 * hour))
        // This one's guide ran out two days ago: it can still be watched from the guide.
        sql("DELETE FROM epg_entries WHERE streamId = 101")
        add(show("old", 101, "Long Gone", now - 50 * hour))
        val a = guide()
        val rows = a.model.guideRows.value
        assertEquals(listOf(100, 101, 102, 103, 104), rows.map { it.streamId })
        assertEquals(emptyList<EpgEntity>(), rows[1].programs)
        assertTrue(rows[0].programs.isNotEmpty())
        assertTrue(rows.flatMap { it.programs }.none { it.title == "Faraway Final" })

        a.findViewById<EditText>(R.id.etTimelineSearch).setText("faraway")
        settle(20)
        assertEquals("found by a title two days away", 1, a.list.adapter!!.itemCount)
        assertTrue(a.model.guideRows.value[1].programs.any { it.title == "Long Gone" })
        assertEquals(View.GONE, a.findViewById<View>(R.id.timelineProgress).visibility)
    }

    @Test
    fun `another day shows its own listings`() = screens().run {
        add(show("later", 100, "Faraway Final", now + 48 * hour))
        val a = guide()
        EpgTimelineActivity::class.java.getDeclaredMethod("changeDay", Int::class.java).apply { isAccessible = true }.invoke(a, 2)
        settle(20)
        assertTrue(a.model.guideRows.value.first { it.streamId == 100 }.programs.any { it.title == "Faraway Final" })
        assertTrue("drawn", a.list.findViewWithTag<View>("-1:100:${(now + 48 * hour) / 1000}") != null)
    }

    @Test
    fun `newer listings leave the remote and the viewer's place alone`() = screens().run {
        val a = guide()
        press(a, KeyEvent.KEYCODE_DPAD_DOWN, 2)
        press(a, KeyEvent.KEYCODE_DPAD_RIGHT, 2)
        val on = a.currentFocus?.tag as String
        val at = a.findViewById<View>(R.id.timeHeaderScroll).scrollX
        assertTrue("moved along", at > 0)
        sql("UPDATE epg_entries SET title = title || ' (new)'")
        a.model.loadGuide()
        settle(20)
        assertTrue(a.model.guideRows.value[0].programs.all { it.title.endsWith("(new)") })
        assertEquals(on, a.currentFocus?.tag)
        assertEquals(at, a.findViewById<View>(R.id.timeHeaderScroll).scrollX)
    }

    @Test
    fun `the first guide ever fills in while it is still loading`() = screens().run {
        sql("DELETE FROM epg_entries")
        val held = java.util.concurrent.CountDownLatch(1)
        provider.tv = { path, socket ->
            if ("get_short_epg" !in path && "get_simple_data_table" !in path) false else {
                val id = Regex("stream_id=(\\d+)").find(path)!!.groupValues[1].toInt()
                // The last channels keep it waiting.
                if (id > 101) held.await(20, java.util.concurrent.TimeUnit.SECONDS)
                val b64 = java.util.Base64.getEncoder()
                val body = """{"epg_listings":[{"id":"$id","epg_id":"1","title":"${b64.encodeToString("Show $id".toByteArray())}","description":"","start":"","end":"","channel_id":"epg","start_timestamp":"${now / 1000 - 600}","stop_timestamp":"${now / 1000 + 6 * 3600}","now_playing":1,"has_archive":0}]}""".toByteArray()
                socket.getOutputStream().run {
                    write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    write(body); flush()
                }
                true
            }
        }
        try {
            val a = guide()
            settle(20)
            assertEquals(listOf(100, 101), a.model.guideRows.value.map { it.streamId })
            assertEquals(2, a.list.adapter!!.itemCount)
        } finally { held.countDown() }
    }

    @Test
    fun `TV Home doesn't read the guide to open`() = screens().run {
        val a = open(TvHomeActivity::class.java)
        settle(40)
        assertEquals(emptyList<GuideRow>(), ViewModelProvider(a)[HomeViewModel::class.java].guideRows.value)
    }

    @Test
    fun `the logo doesn't hold MKTV up`() = screens().run {
        val a = this@FastGuideTest.screens.track(Robolectric.buildActivity(SplashActivity::class.java)).setup().get()
        // The device's clock stands still here: anything that waits for time to pass never gets on.
        val until = System.nanoTime() + 10_000_000_000L
        while (!a.isFinishing && System.nanoTime() < until) { ShadowLooper.shadowMainLooper().idle(); Thread.sleep(5) }
        assertTrue(a.isFinishing)
    }

    /** GUIDE_TIMES=1: 300 channels with a week of listings, all of it against what the guide opens on. */
    @Test
    fun times() = screens().run {
        assumeTrue(System.getenv("GUIDE_TIMES") == "1")
        val dao = app.db.epgDao()
        runBlocking {
            app.db.channelDao().upsertChannels((1000 until 1300).map { ChannelEntity(it, "Channel $it", null, "1", "e$it", 0, 0, it, isFavorite = true, favOrder = it) })
            val start = now - 24 * hour
            for (c in (1000 until 1300).chunked(20)) dao.upsertEpg(c.flatMap { id ->
                (0 until 8 * 36).map { p -> show("$id-$p", id, "Programme $p", start + p * 40 * 60_000L, 40 * 60_000L).copy(description = "What happens next surprises everyone in town. ".repeat(5)) }
            })
            val repository = app.launcherRepository
            val pairs = (1000 until 1300).map { -1 to it }
            repeat(3) {
                val t0 = System.nanoTime()
                val all = repository.guideBetween(pairs, 0L, Long.MAX_VALUE).size
                val t1 = System.nanoTime()
                val day = repository.guideBetween(pairs, now - com.iptvapp.ui.home.GUIDE_BACK_MS, now + com.iptvapp.ui.home.GUIDE_AHEAD_MS).size
                val t2 = System.nanoTime()
                val list = repository.guideBetween(pairs, now, now + 12 * hour).size
                val t3 = System.nanoTime()
                println("GUIDE_TIMES all $all in ${(t1 - t0) / 1_000_000} ms | a day $day in ${(t2 - t1) / 1_000_000} ms | lists $list in ${(t3 - t2) / 1_000_000} ms")
            }
        }
    }
}
