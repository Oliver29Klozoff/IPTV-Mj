package com.iptvapp.ui.cinematic

import android.content.Intent
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import androidx.media3.common.Format
import androidx.media3.common.Label
import androidx.media3.common.Metadata
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.metadata.Chapter
import com.iptvapp.R
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.player.EpisodeSkip
import com.iptvapp.ui.player.PlayerActivity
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
import java.lang.reflect.Proxy

/** Skip intro, credits and next episode on the real player screen, with a made-up file in it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch-dpad")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class EpisodeSkipScreenTest {
    @get:Rule val screens = ScreenRule()
    private val opened = ArrayList<RealScreens>()
    @After fun clean() = opened.forEach { it.close() }

    private fun screens(mode: InterfaceMode = InterfaceMode.CLASSIC) = RealScreens(screens, mode).also { opened += it }

    /** A 40-minute episode at [at], with [chapters]. Remembers where it was sent. */
    private class File(var at: Long, chapters: List<Triple<Long, Long, String>>) {
        val length = 40 * 60_000L
        val seeks = ArrayList<Long>()
        private val tracks = Tracks(listOf(Tracks.Group(
            TrackGroup(Format.Builder().setSampleMimeType("video/avc").setMetadata(Metadata(chapters.map { (s, e, t) ->
                Chapter.Builder().setStartTimeMs(s).setEndTimeMs(e).setTitle(Label("en", t)).build() })).build()),
            false, intArrayOf(androidx.media3.common.C.FORMAT_HANDLED), booleanArrayOf(true))))
        val player = Proxy.newProxyInstance(ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)) { me, m, a ->
            when (m.name) {
                "getCurrentPosition", "getContentPosition" -> at
                "getDuration", "getContentDuration" -> length
                "isPlaying", "getPlayWhenReady", "isCurrentMediaItemSeekable" -> true
                "getPlaybackState" -> androidx.media3.common.Player.STATE_READY
                "getCurrentTracks" -> tracks
                "seekTo" -> { at = a.last() as Long; seeks += at; null }
                "equals" -> me === a[0]
                "hashCode" -> System.identityHashCode(me)
                "getApplicationLooper" -> android.os.Looper.getMainLooper()
                "getCurrentTimeline" -> androidx.media3.common.Timeline.EMPTY
                "getVideoSize" -> androidx.media3.common.VideoSize.UNKNOWN
                "getPlaybackParameters" -> androidx.media3.common.PlaybackParameters.DEFAULT
                else -> when (m.returnType) { Boolean::class.java -> false; Int::class.java -> 0; Long::class.java -> 0L; Float::class.java -> 1f; else -> null }
            }
        } as ExoPlayer
    }

    private val chapters = listOf(Triple(0L, 60_000L, "Prologue"), Triple(60_000L, 120_000L, "Intro"), Triple(120_000L, 2_280_000L, "Part 1"), Triple(2_280_000L, 2_400_000L, "Credits"))

    private fun RealScreens.episode(file: File, index: Int = 0, server: Int = -1, more: Intent.() -> Unit = {}): PlayerActivity {
        val a = open(PlayerActivity::class.java, Intent(app, PlayerActivity::class.java)
            .putExtra("stream_url", provider.address + "/series/none.mkv").putExtra("stream_title", "S1E${index + 1} The Ferry").putExtra("stream_id", 110).putExtra("is_vod", true)
            .putExtra("series_id", if (server == -1) 700 else -1).putExtra("handoff_series_id", 700).putExtra("series_name", "Harbor Lights").putExtra("sync_server_index", server)
            .putExtra("season_num", 1).putExtra("episode_num", index + 1).putExtra("ep_index", index).putExtra("sync_episode_id", "1${index + 1}0")
            .putStringArrayListExtra("ep_ids", arrayListOf("110", "120")).putStringArrayListExtra("ep_titles", arrayListOf("S1E1 The Ferry", "S1E2 Low Water"))
            .putStringArrayListExtra("ep_exts", arrayListOf("mkv", "mkv")).apply(more))
        settle(6)
        PlayerActivity::class.java.getDeclaredField("player").apply { isAccessible = true }.let { f -> (f.get(a) as ExoPlayer?)?.release(); f.set(a, file.player) }
        // There is no network here, and the real player had begun to wait for one.
        (PlayerActivity::class.java.getDeclaredMethod("getOfflineWaiter").apply { isAccessible = true }.invoke(a) as com.iptvapp.ui.player.OfflineWaiter).end()
        a.skip().start()
        settle(12)
        return a
    }

    private fun PlayerActivity.skip() = PlayerActivity::class.java.getDeclaredMethod("getEpisodeSkip").apply { isAccessible = true }.invoke(this) as EpisodeSkip
    private fun PlayerActivity.on(id: Int) = findViewById<View>(id).visibility == View.VISIBLE
    private fun PlayerActivity.offers() = listOf(R.id.skipIntroRow, R.id.btnUndoIntro, R.id.upNextCard, R.id.btnSkipToNextEpisode).filter { on(it) }.map { resources.getResourceEntryName(it) }
    private fun nextEpisodes(a: PlayerActivity) = generateSequence { shadowOf(a).nextStartedActivity }.toList().filter { it.component?.className == PlayerActivity::class.java.name }

    @Test
    fun `OK on the remote skips the opening once, Undo goes back exactly`() = screens().run {
        val f = File(75_123L, chapters)
        val a = episode(f)
        assertEquals(listOf("skipIntroRow"), a.offers())
        assertEquals("the remote is on it, with nothing else open", R.id.btnSkipIntro, a.currentFocus?.id)
        a.findViewById<Button>(R.id.btnSkipIntro).let { it.performClick(); it.performClick() }
        settle(4)
        assertEquals(listOf(120_000L), f.seeks)
        assertEquals(listOf("btnUndoIntro"), a.offers())
        a.currentFocus!!.performClick()
        settle(4)
        assertEquals(listOf(120_000L, 75_123L), f.seeks)
        assertEquals(emptyList<String>(), a.offers())
        assertEquals("nothing was asked of the provider for it", emptyList<String>(), provider.asked.filter { it != "get_series_info" && it.contains("series") })
    }

    @Test
    fun `Back puts the offer away before it leaves, and the controls keep the remote`() = screens(InterfaceMode.CINEMATIC).run {
        val f = File(75_000L, chapters)
        val a = episode(f)
        assertEquals(listOf("skipIntroRow"), a.offers())
        press(a, KeyEvent.KEYCODE_BACK)
        assertEquals(emptyList<String>(), a.offers())
        assertFalse(a.isFinishing)
        // Before it again, with the controls open: shown, but it doesn't take the remote.
        f.at = 10_000L; settle(6)
        press(a, KeyEvent.KEYCODE_DPAD_UP); settle(4)
        val was = a.currentFocus
        f.at = 61_000L; settle(6)
        assertEquals(listOf("skipIntroRow"), a.offers())
        assertTrue("still on ${describe(a)}", a.currentFocus === was && was?.id != R.id.btnSkipIntro)
        val row = a.findViewById<View>(R.id.skipIntroRow)
        assertTrue("clear of the controls", row.bottom + row.translationY <= a.findViewById<View>(R.id.bottomControls).top)
    }

    @Test
    fun `credits to the end count down and open the next episode exactly once`() = screens().run {
        val f = File(2_270_000L, chapters)
        val a = episode(f)
        assertEquals(emptyList<String>(), a.offers())
        f.at = 2_281_000L; settle(8)
        assertEquals(listOf("upNextCard"), a.offers())
        assertEquals("Next episode", a.findViewById<Button>(R.id.btnUpNextPlay).text.toString())
        assertEquals("Keep watching", a.findViewById<Button>(R.id.btnUpNextCancel).text.toString())
        assertTrue(a.on(R.id.upNextProgress))
        // Pressed twice as it runs.
        a.findViewById<Button>(R.id.btnUpNextPlay).let { it.performClick(); it.performClick() }
        settle(120)
        val opened = nextEpisodes(a)
        assertEquals(1, opened.size)
        assertEquals("S1E2 Low Water", opened[0].getStringExtra("stream_title"))
        assertTrue(opened[0].getStringExtra("stream_url")!!.startsWith(provider.address))
        assertTrue(a.isFinishing)
    }

    @Test
    fun `left alone it moves on by itself, and Keep watching stops that for good`() = screens().run {
        val f = File(2_270_000L, chapters)
        val a = episode(f)
        f.at = 2_281_000L; settle(100)
        assertEquals(1, nextEpisodes(a).size)
        val g = File(2_270_000L, chapters)
        val b = episode(g)
        g.at = 2_281_000L; settle(8)
        b.findViewById<Button>(R.id.btnUpNextCancel).performClick()
        settle(100)
        b.skip().onEnded()
        settle(100)
        assertEquals(0, nextEpisodes(b).size)
        assertFalse(b.isFinishing)
        assertFalse(b.on(R.id.upNextCard))
    }

    @Test
    fun `Right on the remote reaches Keep watching, without moving the video`() = screens().run {
        val f = File(2_270_000L, chapters)
        val a = episode(f)
        f.at = 2_281_000L; settle(8)
        assertEquals(R.id.btnUpNextPlay, a.currentFocus?.id)
        press(a, KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(R.id.btnUpNextCancel, a.currentFocus?.id)
        press(a, KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(R.id.btnUpNextPlay, a.currentFocus?.id)
        press(a, KeyEvent.KEYCODE_DPAD_RIGHT)
        press(a, KeyEvent.KEYCODE_DPAD_CENTER)
        settle(100)
        assertEquals(emptyList<Long>(), f.seeks)
        assertEquals(0, nextEpisodes(a).size)
        assertFalse(a.on(R.id.upNextCard))
    }

    @Test
    fun `the last episode there is offers nothing`() = screens().run {
        val f = File(2_390_000L, emptyList())
        val a = episode(f, index = 1) { putStringArrayListExtra("ep_titles", arrayListOf("Extra one", "Extra two")) }
        settle(20)
        assertEquals(emptyList<String>(), a.offers())
        a.skip().onEnded(); settle(20)
        assertEquals(emptyList<String>(), a.offers())
    }

    @Test
    fun `another provider's next episode is opened from that provider`() = screens().run {
        kotlinx.coroutines.runBlocking { app.prefs.saveExtraServersWithNick(listOf(listOf("http://other.test:8080", "zoe", "pw", "Other"))) }
        val f = File(2_390_000L, emptyList())
        val a = episode(f, server = 0)
        settle(20)
        assertEquals(listOf("btnSkipToNextEpisode"), a.offers())
        a.findViewById<Button>(R.id.btnSkipToNextEpisode).performClick()
        settle(20)
        val url = nextEpisodes(a).single().getStringExtra("stream_url")!!
        assertTrue("from the other provider", url.startsWith("http://other.test:8080/"))
    }

    @Test
    fun `a movie, a recording and live TV have none of it`() = screens().run {
        val f = File(75_000L, chapters)
        val a = open(PlayerActivity::class.java, Intent(app, PlayerActivity::class.java)
            .putExtra("stream_url", provider.address + "/movie/none").putExtra("stream_title", "The Long Tide").putExtra("stream_id", 500).putExtra("is_vod", true))
        PlayerActivity::class.java.getDeclaredField("player").apply { isAccessible = true }.set(a, f.player)
        settle(20)
        assertEquals(emptyList<String>(), a.offers())
        assertNull((PlayerActivity::class.java.getDeclaredField("soundTap").apply { isAccessible = true }.get(a) as com.iptvapp.episode.SoundTap).listener)
        assertNotNull(a)
    }

    private fun pictures(name: String, touch: Boolean) {
        org.junit.Assume.assumeTrue(System.getenv("CINE_SHOTS") == "1")
        for (mode in InterfaceMode.entries) RealScreens(screens, mode, touch).also { opened += it }.run {
            val f = File(75_000L, chapters)
            val a = episode(f)
            // The video's own surface would paint over the rest here; a plain color stands in for it.
            a.findViewById<androidx.media3.ui.PlayerView>(R.id.playerView).let { v ->
                v.videoSurfaceView?.visibility = View.GONE
                v.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = View.GONE
                v.setBackgroundColor(0xFF44586B.toInt())
            }
            shoot(a, "$name-intro")
            press(a, KeyEvent.KEYCODE_DPAD_UP); settle(4)
            shoot(a, "$name-intro-controls")
            a.findViewById<Button>(R.id.btnSkipIntro).performClick(); settle(4)
            shoot(a, "$name-undo-controls")
            f.at = 2_270_000L; settle(6); f.at = 2_285_000L; settle(8)
            shoot(a, "$name-credits-controls")
            press(a, KeyEvent.KEYCODE_BACK); settle(8)
            shoot(a, "$name-credits")
            a.finish()
        }
    }

    @Test fun `pictures - TV`() = pictures("skip-tv", false)
    @Test @Config(qualifiers = "w411dp-h891dp-port-xxhdpi") fun `pictures - phone`() = pictures("skip-phone", true)
    @Test @Config(qualifiers = "w891dp-h411dp-land-xxhdpi") fun `pictures - phone on its side`() = pictures("skip-side", true)
    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi") fun `pictures - car box`() = pictures("skip-car", true)
}
