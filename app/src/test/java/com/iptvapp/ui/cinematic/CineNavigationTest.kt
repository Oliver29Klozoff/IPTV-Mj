package com.iptvapp.ui.cinematic

import android.content.Intent
import android.graphics.Rect
import android.view.KeyEvent
import android.view.View
import com.iptvapp.R
import com.iptvapp.data.home.HomeLayout
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.guide.EpgTimelineOverActivity
import com.iptvapp.ui.guide.GuidePreview
import com.iptvapp.ui.home.TvHomeActivity
import com.iptvapp.ui.player.PlayerActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The remote through Cinematic's real screens, and the guide over a channel that is playing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch-dpad")
class CineNavigationTest {
    @get:Rule val screens = ScreenRule()
    private val opened = ArrayList<RealScreens>()

    private fun screens(mode: InterfaceMode = InterfaceMode.CINEMATIC) = RealScreens(screens, mode).also { opened += it }

    // Settings and the app's database outlive each test in this process.
    @After fun clean() = opened.forEach { it.close() }

    private fun TvHomeActivity.v(id: Int): View = findViewById(id)
    private val TvHomeActivity.shown get() = listOf(R.id.cineHome, R.id.tvMoviesFullScreen, R.id.tvSeriesFullScreen, R.id.tvCatPanel, R.id.tvChanPanel, R.id.tvSidebar)
        .filter { v(it).isShown }.map { resources.getResourceEntryName(it) }

    private fun RealScreens.home() = open(TvHomeActivity::class.java).also { settle(40) }

    /** Along the bar to [label], and OK. */
    private fun RealScreens.pick(a: TvHomeActivity, label: String) {
        press(a, KeyEvent.KEYCODE_DPAD_UP, 4)
        press(a, KeyEvent.KEYCODE_DPAD_LEFT, 9)
        repeat(9) { if (!describe(a).endsWith(label)) press(a, KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertTrue("on ${describe(a)}, not $label", describe(a).endsWith(label))
        a.currentFocus!!.performClick()
        settle(40)
    }

    @Test
    fun `Home opens on Resume, with no picture playing behind it`() = screens().run {
        val a = home()
        assertEquals(listOf("cineHome"), a.shown)
        assertEquals(R.id.btnCineMain, a.currentFocus?.id)
        val player = TvHomeActivity::class.java.getDeclaredField("miniPlayer").apply { isAccessible = true }.get(a) as androidx.media3.common.Player?
        assertEquals(androidx.media3.common.Player.STATE_IDLE, player?.playbackState ?: androidx.media3.common.Player.STATE_IDLE)
        assertFalse(player?.playWhenReady == true && player.playbackState != androidx.media3.common.Player.STATE_IDLE)
    }

    @Test
    fun `Live TV from the bar, into its list, and Back to Home`() = screens().run {
        val a = home()
        pick(a, "Live TV")
        assertEquals(listOf("tvCatPanel"), a.shown)
        assertTrue("on ${describe(a)}", a.v(R.id.tvRvCategories).hasFocus())
        press(a, KeyEvent.KEYCODE_BACK)
        settle(20)
        assertEquals(listOf("cineHome"), a.shown)
        assertTrue("on ${describe(a)}", a.v(R.id.cineHome).hasFocus())
    }

    @Test
    fun `Movies and Series open on their posters, and Back is Home`() = screens().run {
        val a = home()
        for ((label, panel, grid) in listOf(Triple("Movies", "tvMoviesFullScreen", R.id.tvRvMoviesFsGrid), Triple("Series", "tvSeriesFullScreen", R.id.tvRvSeriesFsGrid))) {
            pick(a, label)
            assertEquals(listOf(panel), a.shown)
            assertTrue("$label: on ${describe(a)}", a.v(grid).hasFocus())
            press(a, KeyEvent.KEYCODE_BACK)
            settle(20)
            assertEquals(listOf("cineHome"), a.shown)
        }
        // Straight from one to the other, without going Home.
        pick(a, "Movies")
        pick(a, "Series")
        assertEquals(listOf("tvSeriesFullScreen"), a.shown)
    }

    @Test
    fun `Guide, Recordings, Search and everything under More open what they do in Classic`() = screens().run {
        val a = home()
        fun next() = shadowOf(a).nextStartedActivityForResult?.intent?.component?.className ?: shadowOf(a).nextStartedActivity?.component?.className
        while (next() != null) Unit
        pick(a, "Guide"); assertEquals("com.iptvapp.ui.guide.EpgTimelineActivity", next())
        pick(a, "Recordings"); assertEquals("com.iptvapp.ui.recordings.TvRecordingActivity", next())
        pick(a, "Search"); assertEquals("com.iptvapp.ui.search.SearchActivity", next())
        pick(a, "More")
        val more = org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        val names = (0 until more.listView.adapter.count).map { more.listView.adapter.getItem(it).toString() }
        assertEquals(listOf("Favorites", "Categories", "Sports", "Movie Channels", "Concierge", "Voice", "Settings"), names - "Providers")
        shadowOf(more.listView).performItemClick(names.indexOf("Settings"))
        settle(5)
        assertEquals("com.iptvapp.ui.settings.SettingsActivity", next())
    }

    @Test
    fun `with Home's tab hidden, Back from a section is the bar, then out`() = screens().run {
        runBlocking { app.prefs.setHomeLayoutJson(tv = true, HomeLayout.toJson(HomeLayout.setShowHomeTab(HomeLayout.default(), false))) }
        settle(5)
        val a = home()
        assertEquals("on ${describe(a)}", listOf("tvChanPanel"), a.shown)
        press(a, KeyEvent.KEYCODE_BACK)
        settle(10)
        assertFalse("cineHome" in a.shown)
        assertTrue("on ${describe(a)}", a.v(R.id.cineNav).hasFocus())
        press(a, KeyEvent.KEYCODE_BACK)
        assertFalse(a.isFinishing)
        press(a, KeyEvent.KEYCODE_BACK)
        assertTrue(a.isFinishing)
    }

    @Test
    fun `Classic has none of it`() = screens(InterfaceMode.CLASSIC).run {
        val a = home()
        assertEquals(listOf("tvSidebar"), a.shown)
        assertFalse(a.v(R.id.cineBar).isShown)
        assertEquals(R.id.btnTvHome, a.currentFocus?.id)
        assertEquals(0, a.resources.configuration.mcc)
    }

    // ── What the run on Android TV showed (2026-12-22) ──

    private fun ringed(v: View?) = v != null && com.iptvapp.util.AccessibilityEngine.FocusRing.isShowing(v)

    @Test
    fun `a category's channels get the remote, also when they are the ones already listed`() = screens().run {
        val a = home()
        pick(a, "Live TV")
        repeat(2) {
            a.currentFocus!!.performClick()
            settle(40)
            assertEquals(listOf("tvChanPanel"), a.shown)
            assertTrue("on ${describe(a)}", a.v(R.id.tvRvContent).hasFocus())
            press(a, KeyEvent.KEYCODE_BACK)
            settle(20)
            assertTrue("on ${describe(a)}", a.v(R.id.tvRvCategories).hasFocus())
        }
    }

    @Test
    fun `one ring, on what the remote is on, through settings changes and lists being put away`() = screens().run {
        val a = home()
        pick(a, "Live TV")
        val row = a.currentFocus!!
        assertTrue("on ${describe(a)}", ringed(row))
        com.iptvapp.util.AccessibilityEngine.refreshFocus(a, false)
        assertTrue("bold outline off leaves Cinematic's own", ringed(row))
        a.v(R.id.tvCatPanel).visibility = View.GONE
        settle(2)
        assertFalse(row.isFocused)
        assertFalse("still ringed when it shows again", ringed(row))
    }

    @Test
    fun `under the guide the bar is out of sight, the picture can't take the remote, and its place is kept`() = screens().run {
        val a = home()
        pick(a, "Live TV")
        press(a, KeyEvent.KEYCODE_DPAD_DOWN)
        val row = a.currentFocus!!
        assertTrue(a.v(R.id.tvRvCategories).hasFocus())
        a.placePreview(Rect(1172, 40, 1840, 416))
        settle(5)
        assertEquals(0f, a.v(R.id.cineBar).alpha, 0f)
        assertFalse(a.v(R.id.tvMiniPlayerContainer).hasFocus())
        a.placePreview(null)
        settle(5)
        assertEquals(1f, a.v(R.id.cineBar).alpha, 0f)
        assertTrue("on ${describe(a)}", row.isFocused)
        assertTrue(a.v(R.id.tvMiniPlayerContainer).isFocusable)
        assertFalse(ringed(a.v(R.id.tvMiniPlayerContainer)))
    }

    @Test
    fun `the picture says Watch live once a channel is on`() = screens().run {
        val a = home()
        pick(a, "Live TV")
        val box = a.v(R.id.tvMiniPlayerContainer) as android.view.ViewGroup
        fun label() = (0 until box.childCount).map { box.getChildAt(it) }.first { (it as? android.widget.TextView)?.text == a.getString(R.string.cine_watch_full) }
        (TvHomeActivity::class.java.getDeclaredField("cineSections").apply { isAccessible = true }.get(a) as CineSections).playing(false)
        assertEquals(View.GONE, label().visibility)
        TvHomeActivity::class.java.getDeclaredMethod("startMini", String::class.java, Long::class.javaPrimitiveType, Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, provider.address + "/live/none", 0L, true)
        assertEquals(View.VISIBLE, label().visibility)
    }

    @Test
    fun `the guide over a channel leaves the picture its corner, opens on that channel, and gives it back`() = screens().run {
        val placed = ArrayList<Rect?>()
        val host = object : GuidePreview.Host {
            override fun placePreview(bounds: Rect?) { placed += bounds?.let(::Rect) }
            override val previewChannel = -1 to 102
        }
        GuidePreview.start(host)
        val a = open(EpgTimelineOverActivity::class.java)
        settle(60)
        val at = placed.last()!!
        assertEquals("16:9, not $at", 16.0 / 9, at.width().toDouble() / at.height(), 0.02)
        assertTrue("upper right, not $at", at.left > 960 && at.top < 200 && at.right <= 1920)
        assertTrue(a.findViewById<android.widget.TextView>(R.id.tvDetailEyebrow).text.contains("Discovery North"))
        // Going through the grid moves nothing and asks for no channel.
        val before = placed.size
        press(a, KeyEvent.KEYCODE_DPAD_DOWN, 4)
        press(a, KeyEvent.KEYCODE_DPAD_RIGHT, 3)
        assertEquals(before, placed.size)
        assertFalse(provider.asked.any { it.contains("live") })
        a.finish()
        assertNull("full screen again", placed.last())
        GuidePreview.end(host)
        assertFalse(GuidePreview.playing)
    }

    @Test
    fun `the player closing under the guide (a sleep timer) closes its corner too`() = screens().run {
        val host = object : GuidePreview.Host {
            override fun placePreview(bounds: Rect?) {}
            override val previewChannel = -1 to 102
        }
        GuidePreview.start(host)
        val a = open(EpgTimelineOverActivity::class.java)
        settle(40)
        val back = a.findViewById<CineCutoutView>(R.id.cineGuideBack)
        assertNotNull(back.opening)
        GuidePreview.closed(host)
        settle(5)
        assertNull("nothing shows through to whatever is under it now", back.opening)
        a.finish()
    }

    @Test
    fun `large text in either interface opens the player (Android 11+ threw asking for its display)`() {
        for (mode in InterfaceMode.entries) screens(mode).run {
            largeText()
            val a = open(PlayerActivity::class.java, Intent(app, PlayerActivity::class.java)
                .putExtra("stream_url", provider.address + "/live/none").putExtra("stream_title", "Discovery North").putExtra("stream_id", 102))
            assertNotNull(a.display)
            assertTrue(a.resources.configuration.fontScale > 1.1f)
            a.finish()
        }
    }

    @Test
    fun `the player moves its own picture there and back, with nothing over it`() = screens().run {
        val a = open(PlayerActivity::class.java, Intent(app, PlayerActivity::class.java)
            .putExtra("stream_url", provider.address + "/live/none").putExtra("stream_title", "Discovery North").putExtra("stream_id", 102))
        settle(10)
        val picture = a.findViewById<View>(R.id.playerView)
        val full = Rect(picture.left, picture.top, picture.right, picture.bottom)
        val player = PlayerActivity::class.java.getDeclaredField("player").apply { isAccessible = true }
        val playing = player.get(a)
        assertNotNull(playing)
        assertEquals(-1 to 102, a.previewChannel)
        a.placePreview(Rect(1172, 40, 1840, 416))
        settle(10)
        assertEquals(Rect(1172, 40, 1840, 416), Rect(picture.left, picture.top, picture.right, picture.bottom))
        assertEquals(0f, a.findViewById<View>(R.id.osdTopBar).alpha, 0f)
        a.placePreview(null)
        settle(10)
        assertEquals(full, Rect(picture.left, picture.top, picture.right, picture.bottom))
        assertEquals(1f, a.findViewById<View>(R.id.osdTopBar).alpha, 0f)
        assertTrue("the same player throughout", player.get(a) === playing)
    }
}
