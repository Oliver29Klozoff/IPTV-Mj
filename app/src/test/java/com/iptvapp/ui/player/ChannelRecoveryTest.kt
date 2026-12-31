package com.iptvapp.ui.player

import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.iptvapp.R
import com.iptvapp.data.local.entities.FeedStatsEntity
import com.iptvapp.data.local.entities.RecordingEntity
import com.iptvapp.data.profile.Profile
import com.iptvapp.ui.cinematic.PhoneTour
import com.iptvapp.ui.cinematic.RealScreens
import com.iptvapp.util.ConnectionGate
import com.iptvapp.util.Connectivity
import com.iptvapp.util.LineTrouble
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.TimeUnit

/**
 * v8.68: a channel that really fails is left for a copy that works, soon, quietly and once. City News
 * 24 is on two providers here: 100 on the main one, 900 on the other.
 */
class ChannelRecoveryTest : OnFakeTv() {
    private val other = 900
    private var record: (suspend RealScreens.() -> Unit)? = null

    override fun prepare(r: RealScreens) {
        LeftSources.shared.forget(); LineTrouble.shared.playsWell(); ShadowToast.reset()
        with(PhoneTour) { r.others() }
        runBlocking {
            r.app.db.openHelper.writableDatabase.execSQL("DELETE FROM feed_stats")
            r.app.db.openHelper.writableDatabase.execSQL("DELETE FROM channel_reliability")
            // The sample recording would keep the main provider's one stream to itself.
            r.app.db.openHelper.writableDatabase.execSQL("DELETE FROM recordings")
            (record ?: { good(0, other) })(r)
        }
    }

    @After fun forget() { com.iptvapp.data.roost.RoostReports.resetForTest(); LeftSources.shared.forget(); LineTrouble.shared.playsWell() }

    private suspend fun RealScreens.good(server: Int, id: Int) {
        repeat(5) { app.launcherRepository.recordFeedStart(server, id, true, 2_000) }
        app.launcherRepository.recordFeedWatching(server, id, 60f, 0)
    }
    private fun RealScreens.known(server: Int, id: Int, profile: String = Profile.PRIMARY_ID): FeedStatsEntity? = runBlocking { app.db.feedStatsDao().get(profile, server, id) }

    private fun streams(minutes: Int = 0) = start("", minutes, "ts") { FakeTv(it.provider, burstMs = 9_000, answerMs = 60) }
    private fun Started.player() = f(a, "player") as ExoPlayer
    private fun Started.on() = (f(a, "streamId") as Int).takeIf { it != -1 } ?: f(a, "mergedStreamId") as Int
    private fun Started.asked(id: Int) = r.provider.live.count { it.id == id }
    private fun Started.status() = a.findViewById<TextView>(R.id.tvRetryStatus)
    private fun Started.says(text: String) = status().visibility == View.VISIBLE && text in status().text
    private fun Started.until(withinMs: Long, what: String, done: () -> Boolean) {
        val end = at() + withinMs
        while (!done() && at() < end) tick()
        assertTrue("$what (on ${on()}, state ${player().playbackState}, 100 asked ${asked(100)} times, $other ${asked(other)}, says ${status().text})", done())
    }

    /** The device's clock runs ahead of the provider's, so that minutes of trying take seconds. For sources that send nothing. */
    private fun Started.fast(ms: Long, done: () -> Boolean = { false }) {
        var left = ms
        while (left > 0 && !done()) { ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS); Thread.sleep(6); left -= 200 }
        carryOn()
    }

    // ── a real failure ──

    @Test fun `a channel that goes off the air is left for the copy that works`() = streams(minutes = 30).run {
        run(1_500)
        val from = at()
        show.off(100)
        until(30_000, "the other copy plays") { on() == other && player().isPlaying }
        assertTrue("after ${at() - from} ms", at() - from < 24_000)
        assertTrue("the dead one was asked ${asked(100)} times", asked(100) <= 6)
        assertEquals("never two at once", 1, show.mostOpen)
        assertEquals("quietly", null, ShadowToast.getTextOfLatestToast())
        assertEquals("Switched to Second because the previous source stopped playing.", a.findViewById<TextView>(R.id.tvSwitchReason).text.toString())
        until(10_000, "it is remembered") { r.known(-1, 100)?.lastFailureAt ?: 0L > 0L }
        assertEquals("the one that works keeps its record", 0L, r.known(0, other)!!.lastFailureAt)
        assertTrue("with a rewind buffer of its own", ReflectionHelpers.getField<Any?>(a, "timeshiftSession") != null)
        // Up and down go on from here, on its own provider's list.
        press(a, KeyEvent.KEYCODE_CHANNEL_UP)
        until(8_000, "the next channel") { on() == 901 }
    }

    @Test fun `with the rewind buffer off as well`() = streams().run {
        run(1_500)
        show.off(100)
        until(30_000, "the other copy plays") { on() == other && player().isPlaying }
        assertTrue("asked ${asked(100)} times", asked(100) in 3..9)
        assertEquals(1, show.mostOpen)
    }

    /** Six tries, as there always were, for a copy nobody has watched. */
    @Test fun `a copy nobody knows is only taken when this one has had all its tries`() {
        record = {}
        streams().run {
            run(1_500)
            show.off(100)
            fast(120_000) { on() == other }
            assertEquals(other, on())
            assertTrue("asked ${asked(100)} times", asked(100) in 8..16)
        }
    }

    @Test fun `a short break is waited out`() = streams(minutes = 30).run {
        run(1_500)
        show.off(100, 5_000)
        run(16_000)
        assertEquals(100, on())
        assertTrue(player().isPlaying)
        assertEquals("the good copy was never asked", 0, asked(other))
        assertEquals(View.GONE, status().visibility)
    }

    // ── no loops ──

    @Test fun `when every copy is dead it says so and stops`() = streams().run {
        run(1_500)
        show.off(100); show.off(other)
        fast(600_000) { says("Stream unavailable") }
        assertTrue("says ${status().text}", says("Stream unavailable"))
        val asked = asked(100) + asked(other)
        assertTrue("$asked times in all", asked <= 40)
        fast(900_000)
        assertEquals("and tries no more", asked, asked(100) + asked(other))
    }

    /** The one it left may be tried again, but not until it has had time to come back. */
    @Test fun `a copy that was left is a choice again after its cooldown`() = streams().run {
        run(1_500)
        show.off(100)
        until(30_000, "the other copy plays") { on() == other && player().isPlaying }
        show.back(100)
        run(1_000)
        ShadowLooper.idleMainLooper(LeftSources.AGAIN_MS, TimeUnit.MILLISECONDS); carryOn()
        run(12_000)
        show.off(other)
        fast(400_000) { on() == 100 }
        assertEquals("says ${status().text}, asked ${asked(other)} and ${asked(100)}", 100, on())
        until(20_000, "it plays") { player().isPlaying }
    }

    // ── the viewer's own say ──

    @Test fun `with Freeze recovery off it stays, and says so when it is over`() {
        record = { good(0, other); app.prefs.setAutoBackupStreamOnFreeze(false) }
        streams().run {
            run(1_500)
            show.off(100)
            fast(300_000) { says("Stream unavailable") }
            assertTrue("says ${status().text}", says("Stream unavailable"))
            assertEquals(100, on())
            assertEquals(0, asked(other))
        }
    }

    /** Going back by hand to what was just left is a choice: it gets all its tries. */
    @Test fun `a source the viewer goes back to isn't second-guessed`() = streams().run {
        run(1_500)
        show.off(100)
        until(30_000, "the other copy plays") { on() == other && player().isPlaying }
        val before = asked(100)
        ReflectionHelpers.callInstanceMethod<Unit>(a, "playChannel", org.robolectric.util.ReflectionHelpers.ClassParameter.from(com.iptvapp.data.local.entities.ChannelEntity::class.java, runBlocking { r.app.db.channelDao().getChannelById(100) }),
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false))
        until(5_000, "back on it") { on() == 100 }
        fast(120_000) { on() == other }
        assertTrue("it got all its tries: ${asked(100) - before}", asked(100) - before >= 8)
        assertEquals("and then it is left again", other, on())
    }

    /** Opened again from Home a few minutes later is no such choice: it needn't be waited for all over again. */
    @Test fun `a channel that was left fails again when it is opened anew`() {
        streams().run { run(1_500); show.off(100); until(30_000, "the other copy plays") { on() == other && player().isPlaying } }
        screens.closeAll()
        val forgetful = record; var first = true
        record = { good(0, other); if (first) { first = false; LeftSources.shared.left(-1, 100) } }
        streams(minutes = 30).run {
            run(1_500)
            val from = at(); show.off(100)
            until(30_000, "the other copy plays") { on() == other && player().isPlaying }
            assertTrue("after ${at() - from} ms", at() - from < 24_000)
        }
        record = forgetful
    }

    /** A list of pieces: the buffer gives up before it runs dry, and its tries still count. */
    @Test fun `a channel in pieces is left as soon as it runs dry`() = start("", 30, "m3u8") { FakeTv(it.provider, pieceMs = 6_000) }.run {
        run(1_500)
        val from = at()
        show.off(100)
        until(40_000, "the other copy plays") { on() == other && player().isPlaying }
        assertTrue("after ${at() - from} ms", at() - from < 32_000)
    }

    @Test fun `the next channel chosen while this one fails is where it ends`() = streams().run {
        run(1_500)
        show.off(100); show.slow[other] = 2_000L
        until(30_000, "it moves") { on() == other }
        run(300)
        press(a, KeyEvent.KEYCODE_CHANNEL_UP)
        until(8_000, "the next channel") { on() == 901 && player().isPlaying }
        val asked = r.provider.live.size
        run(6_000)
        assertEquals(901, on())
        assertEquals(asked, r.provider.live.size)
    }

    // ── not a failure ──

    @Test fun `without a connection nothing is blamed and nothing is left`() = streams(minutes = 30).run {
        run(1_500)
        ConnectionGate.override = Connectivity.OFFLINE
        show.off(100, 12_000)
        run(14_000)
        assertEquals(0, asked(other)); assertEquals(100, on())
        ConnectionGate.override = Connectivity.ONLINE
        until(25_000, "the same channel is back") { on() == 100 && player().isPlaying }
        run(6_000)
        assertEquals("nothing in its record", 0L, r.known(-1, 100)?.lastFailureAt ?: 0L)
        assertEquals(0, asked(other))
    }

    @Test fun `paused, it isn't left`() = streams().run {
        run(1_500)
        ReflectionHelpers.callInstanceMethod<Unit>(a, "requestTimeshiftPlayback", ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false))
        show.off(100)
        fast(25_000)
        assertEquals(100, on()); assertEquals(0, asked(other))
        // Every try spent all the same: the other copy is there, and still paused.
        val off = ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false)
        // (Twice: it had played well until now, so the first trouble starts with all its tries.)
        for (spent in listOf(0, 5)) {
            a.javaClass.getDeclaredField("retryCount").apply { isAccessible = true }.set(a, spent)
            ReflectionHelpers.callInstanceMethod<Unit>(a, "scheduleRetry", off, off, off)
        }
        until(10_000, "the other copy") { on() == other }
        run(3_000)
        assertFalse(player().isPlaying); assertFalse(player().playWhenReady)
    }

    /** The other account records, and nobody knows whether it takes a second stream: the recording comes first. */
    @Test fun `a recording on the other account is not put at risk`() = streams().run {
        val id = runBlocking { r.app.db.recordingDao().insert(RecordingEntity(streamId = 902, channelName = "Old Movies", scheduledStartMs = System.currentTimeMillis() - 60_000, durationMs = 3_600_000, outputPath = "", status = "RECORDING", serverIndex = 0)) }
        try {
            run(1_500)
            show.off(100)
            fast(120_000) { says("Stream unavailable") }
            assertEquals(0, asked(other)); assertEquals(100, on())
            assertEquals("RECORDING", runBlocking { r.app.db.recordingDao().getById(id.toInt()) }?.status)
        } finally { runBlocking { r.app.db.recordingDao().getById(id.toInt())?.let { r.app.db.recordingDao().delete(it) } } }
    }

    // ── a picture that stands still ──

    /** The player as it is, except that its picture may stand still while it says it plays. */
    private class Still(val real: ExoPlayer) {
        var frames = 100
        var moving = true
        var place = androidx.media3.common.util.Size(1920, 1080)
        val counters = androidx.media3.exoplayer.DecoderCounters()
        val player: ExoPlayer = java.lang.reflect.Proxy.newProxyInstance(ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)) { _, m, args ->
            when (m.name) {
                "isPlaying" -> true
                "getVideoDecoderCounters" -> counters.also { if (moving) frames += 25; it.renderedOutputBufferCount = frames }
                "getSurfaceSize" -> place
                else -> try { m.invoke(real, *(args ?: emptyArray())) } catch (e: java.lang.reflect.InvocationTargetException) { throw e.targetException }
            }
        } as ExoPlayer
    }
    private fun Started.still(): Still = Still(player()).also { a.javaClass.getDeclaredField("player").apply { isAccessible = true }.set(a, it.player) }
    private fun Started.retrying() = (f(a, "retryJob") as kotlinx.coroutines.Job?)?.isActive == true || asked(100) > 1

    @Test fun `a frozen picture with the sound going on is reconnected`() = streams().run {
        run(1_500)
        val p = still()
        run(4_000); assertFalse(retrying())
        p.moving = false
        run(4_000); assertFalse("not at once", retrying())
        until(4_000, "reconnected") { retrying() }
    }

    /** The provider here is a Roost server: signs in, and has [switched] another place for the channel. */
    private fun Started.asRoost(switched: Boolean): List<String> {
        val said = java.util.concurrent.CopyOnWriteArrayList<String>()
        val tv = r.provider.tv
        r.provider.tv = { path, socket ->
            val body = when {
                path == "/" -> com.iptvapp.data.roost.FakeRoost.FRONT
                "action=roost_report" in path -> "{\"switched\":$switched}".also { said += path }
                path.startsWith("/player_api.php") && "action=" !in path -> "{\"user_info\":{\"auth\":1},\"roost\":{\"report\":[\"frozen\"]}}"
                else -> null
            }
            if (body == null) tv!!(path, socket)
            else { socket.getOutputStream().apply { write("HTTP/1.1 200 X\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray()); flush() }; true }
        }
        com.iptvapp.data.roost.RoostReports.resetForTest()
        val url = r.provider.address + "/live/someone/nothing/100.ts"
        com.iptvapp.data.roost.RoostReports.opened(url)
        until(5_000, "it is a Roost") { com.iptvapp.data.roost.RoostReports.listens(url) }
        return said
    }

    @Test fun `a Roost server with another place is opened again at once`() = streams().run {
        run(1_500)
        val said = asRoost(switched = true)
        val p = still()
        run(4_000)
        p.moving = false
        until(8_000, "it is told") { said.isNotEmpty() }
        val told = at()
        until(1_500, "opened again") { asked(100) > 1 }
        assertTrue("after ${at() - told} ms", at() - told < 1_500)
        assertEquals("and that is no failed try", 0, f(a, "retryCount"))
        p.moving = true
        run(3_000)
        assertEquals("told once", 1, said.size)
        assertEquals(100, on())
        assertEquals(1, show.mostOpen)
    }

    @Test fun `a Roost server without another place is tried as any provider`() = streams().run {
        run(1_500)
        val said = asRoost(switched = false)
        val p = still()
        run(4_000)
        p.moving = false
        until(8_000, "it is told") { said.isNotEmpty() }
        until(6_000, "the usual try") { f(a, "retryCount") == 1 && asked(100) > 1 }
        assertTrue(said.single().endsWith("stream_id=100&event=frozen"))
    }

    @Test fun `no surface to show it on is no frozen picture`() = streams().run {
        run(1_500)
        val p = still()
        run(4_000)
        p.place = androidx.media3.common.util.Size(0, 0); p.moving = false
        run(9_000)
        assertFalse(retrying())
    }
}
