package com.iptvapp.ui.player

import android.view.KeyEvent
import android.view.View
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.iptvapp.R
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.local.entities.RecordingEntity
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.ui.home.TvHomeActivity
import com.iptvapp.util.ConnectionGate
import com.iptvapp.util.Connectivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers

/** v8.67: changing channel is quick, and always ends on the channel that was chosen last. */
class ChannelSwitchTest : OnFakeTv() {
    private val up = KeyEvent.KEYCODE_CHANNEL_UP
    private val down = KeyEvent.KEYCODE_CHANNEL_DOWN

    private fun Started.player() = f(a, "player") as ExoPlayer
    private fun Started.on() = f(a, "streamId") as Int
    private fun Started.asked(from: Int = 0) = r.provider.live.drop(from).map { it.id }
    private fun Started.title() = a.findViewById<android.widget.TextView>(R.id.tvChannelTitle).text.toString()
    /** The channel [steps] further on in the list. */
    private fun Started.next(steps: Int): ChannelEntity = list(a).let { it[Math.floorMod((f(a, "currentIndex") as Int) + steps, it.size)] }
    private fun Started.untilPlaying(id: Int, withinMs: Long = 30_000) {
        val until = at() + withinMs
        while (!(on() == id && player().isPlaying) && at() < until) tick()
        assertTrue("channel $id plays (on ${on()}, state ${player().playbackState}, asked ${asked()})", on() == id && player().isPlaying)
    }
    private fun Started.steady(ms: Long, id: Int) { val until = at() + ms; while (at() < until) { tick(); assertEquals(id, on()) } }
    private fun streams(minutes: Int = 30, tv: (com.iptvapp.ui.cinematic.RealScreens) -> FakeTv = { FakeTv(it.provider, burstMs = 9_000, answerMs = 60) }) = start("", minutes, "ts", tv)

    /** No clock passes here at all: whatever waits, waits for ever. */
    @Test fun `one press asks for the channel without waiting`() = streams().run {
        run(1_000)
        val had = asked().size
        val next = next(1)
        press(a, up)
        repeat(3_000) { if (asked().size == had) { Thread.sleep(1); ShadowLooper.idleMainLooper() } }
        assertEquals(listOf(next.streamId), asked(had))
        assertEquals("and says so at once", next.name, title())
        carryOn()
        untilPlaying(next.streamId)
    }

    @Test fun `A to B to C ends on C, with one stream`() = streams().run {
        run(1_000)
        val had = asked().size
        val b = next(1); val c = next(2)
        press(a, up); run(40); press(a, up)
        untilPlaying(c.streamId)
        assertEquals(listOf(b.streamId, c.streamId), asked(had))
        assertEquals(c.name, title())
        assertEquals(1, show.open.get())
        assertEquals("never two at once", 1, show.mostOpen)
        steady(1_500, c.streamId)
    }

    @Test fun `A to B to A plays A again`() = streams().run {
        run(1_000)
        val b = next(1)
        press(a, up); run(40); press(a, down)
        assertTrue(b.streamId != 100)
        untilPlaying(100)
        steady(1_000, 100)
        assertEquals(1, show.open.get())
        assertEquals("City News 24", title())
    }

    /** B was opened by the first press; coming back to it doesn't open it a second time. */
    @Test fun `going past a channel and back to it leaves it as it is`() = streams().run {
        run(1_000)
        val had = asked().size
        val b = next(1)
        press(a, up); run(80); press(a, up); run(30); press(a, down)
        untilPlaying(b.streamId)
        assertEquals(listOf(b.streamId), asked(had))
        assertEquals(b.name, title())
        val spinner = a.findViewById<View>(R.id.progressBuffering)
        run(500)
        assertEquals("it isn't left loading", View.GONE, spinner.visibility)
        press(a, up)
        val c = next(0)
        untilPlaying(c.streamId)
    }

    @Test fun `a held button opens the first and the last, and LAST goes back to where it began`() = streams().run {
        run(1_000)
        val had = asked().size
        val last = next(6)
        repeat(6) { press(a, up); run(40) }
        untilPlaying(last.streamId)
        assertEquals(2, asked(had).size)
        assertEquals(last.streamId, asked().last())
        ReflectionHelpers.callInstanceMethod<Unit>(a, "recallLastChannel")
        untilPlaying(100)
        assertEquals(1, show.mostOpen)
    }

    /** B's refusal arrives when C has been chosen: C isn't touched by it. */
    @Test fun `a late failure of the channel that was left changes nothing`() = streams().run {
        run(1_000)
        val b = next(1); val c = next(2)
        show.refuses[b.streamId] = 503; show.slow[b.streamId] = 900L
        press(a, up); run(700); press(a, up)
        run(400)
        assertEquals(c.name, title())
        untilPlaying(c.streamId)
        val had = asked().size
        steady(2_500, c.streamId)
        assertEquals("nothing is asked for again", had, asked().size)
        assertEquals(View.GONE, a.findViewById<View>(R.id.tvRetryStatus).visibility)
    }

    @Test fun `a channel that refuses at first plays when it can`() = streams().run {
        run(1_000)
        val b = next(1)
        show.refuses[b.streamId] = 503; show.refusals[b.streamId] = java.util.concurrent.atomic.AtomicInteger(2)
        press(a, up)
        untilPlaying(b.streamId)
        assertEquals(3, asked().count { it == b.streamId })
        steady(1_000, b.streamId)
    }

    /** What the stalled one has waited isn't held against the next: with the rewind buffer off the player told nobody. */
    @Test fun `the next channel gets its own time to start`() = streams(minutes = 0).run {
        run(1_000)
        val b = next(1); val c = next(2)
        show.slow[b.streamId] = 60_000L; show.slow[c.streamId] = 60_000L
        press(a, up); run(500)
        assertEquals(Player.STATE_BUFFERING, player().playbackState)
        // The device's clock only: this takes no 23 seconds.
        ShadowLooper.idleMainLooper(15, java.util.concurrent.TimeUnit.SECONDS); carryOn()
        press(a, up); run(500)
        val had = asked().size
        ShadowLooper.idleMainLooper(8, java.util.concurrent.TimeUnit.SECONDS); carryOn(); run(500)
        assertEquals("not reconnected after 8 s", had, asked().size)
        assertEquals(c.streamId, asked().last())
        assertEquals(View.GONE, a.findViewById<View>(R.id.tvRetryStatus).visibility)
    }

    @Test fun `offline in the middle of a change, it is the new channel that comes back`() = streams().run {
        run(1_000)
        val b = next(1)
        show.refuses[b.streamId] = 503
        ConnectionGate.override = Connectivity.OFFLINE
        press(a, up); run(2_500)
        assertEquals(b.streamId, on())
        show.refuses.clear()
        ConnectionGate.override = Connectivity.ONLINE
        untilPlaying(b.streamId)
        steady(1_000, b.streamId)
    }

    @Test fun `leaving in the middle of a change leaves nothing open`() = streams().run {
        run(1_000)
        press(a, up); run(150)
        a.finish()
        run(300)
        assertEquals("its stream closed when it was left, not when it was out of sight", 0, show.open.get())
        assertFalse(player().isPlaying)
        val had = asked().size
        screens.closeAll()
        run(2_000)
        assertEquals(had, asked().size)
        assertEquals(0, show.open.get())
    }

    @Test fun `a recording goes on while channels change`() = streams().run {
        val now = System.currentTimeMillis()
        val id = runBlocking { r.app.db.recordingDao().insert(RecordingEntity(streamId = 105, channelName = "Kids Club", scheduledStartMs = now - 60_000, durationMs = 3_600_000, outputPath = "", status = "RECORDING")) }
        try {
            run(1_000)
            val b = next(1)
            press(a, up)
            untilPlaying(b.streamId)
            assertEquals("RECORDING", runBlocking { r.app.db.recordingDao().getById(id.toInt()) }?.status)
            assertNull(generateSequence { shadowOf(r.app).nextStartedService }.firstOrNull { it.component?.className?.contains("Recording") == true })
        } finally { runBlocking { r.app.db.recordingDao().getById(id.toInt())?.let { r.app.db.recordingDao().delete(it) } } }
    }

    /** The list the player walks doesn't hold it: it plays at once, and the list follows. */
    @Test fun `a recent channel from another list`() = streams().run {
        run(1_000)
        val pick = list(a).first { it.streamId == 107 }
        a.javaClass.getDeclaredField("channels").apply { isAccessible = true }.set(a, list(a).take(3))
        pickRecent(a, pick)
        untilPlaying(107)
        assertEquals(107, list(a)[f(a, "currentIndex") as Int].streamId)
        val after = next(1)
        press(a, up)
        untilPlaying(after.streamId)
    }

    /** A kids profile: a channel from another list brings the kids' list with it, not everything there is. */
    @Test fun `a kids profile stays inside its own channels`() = streams().run {
        runBlocking { r.app.db.categoryDao().upsertCategories(listOf(com.iptvapp.data.local.entities.CategoryEntity("4", "XXX Adults", 0, "live"))); r.app.prefs.setActiveProfileKids(true) }
        run(1_000)
        val allowed = runBlocking { r.app.launcherRepository.getAllChannels().first() }.map { it.streamId }
        assertTrue("$allowed", allowed.isNotEmpty() && allowed.size < 12)
        val pick = list(a).first { it.streamId == allowed.last() }
        a.javaClass.getDeclaredField("channels").apply { isAccessible = true }.set(a, list(a).filter { it.streamId !in allowed })
        val had = asked().size
        pickRecent(a, pick)
        untilPlaying(pick.streamId)
        assertEquals(allowed, list(a).map { it.streamId })
        repeat(3) { press(a, up); run(700) }
        assertTrue("${asked(had)}", asked(had).all { it in allowed })
    }

    @Test fun `in Cinematic too`() = start("", 30, "ts", InterfaceMode.CINEMATIC) { FakeTv(it.provider, burstMs = 9_000, answerMs = 60) }.run {
        run(1_000)
        val c = next(2)
        press(a, up); run(40); press(a, up)
        untilPlaying(c.streamId)
        assertEquals(c.name, title())
        assertEquals(1, show.mostOpen)
    }

    /**
     * A provider's list has four pieces of 6 s. One was taken and the next ones were waited for, and
     * what had come was looked at only every 8 s: 6 to 10 s before it played.
     */
    @Test fun `a channel in pieces starts with the pieces that are there`() = start("", 30, "m3u8") { FakeTv(it.provider, pieceMs = 6_000) }.run {
        run(1_000)
        val b = next(1)
        show.align(b.streamId, 5_000)
        val from = at()
        press(a, up)
        untilPlaying(b.streamId)
        assertTrue("after ${at() - from} ms", at() - from < 5_200)
        // It may start on the first piece while the next one is still arriving; that one must follow at once.
        val began = at(); val first = player().totalBufferedDuration
        while (player().totalBufferedDuration < 7_000 && at() - began < 1_000) tick()
        // Failed in full runs with 5 s in hand, because the tests before had filled the memory (see OnFakeTv).
        val list = java.io.File(player().currentMediaItem?.localConfiguration?.uri?.path.orEmpty())
        println("DIAG memory=${PlaybackMemory().state()} cushion=${f(a, "localLiveCushionMs")} sports=${f(a, "sportsLoadControlOn")}/${r.app.prefs.sportsModeNow()} extra=${r.app.prefs.extraBufferingModeNow()}/${r.app.prefs.extraBufferingEnabledNow()} turbo=${r.app.prefs.turboTuneNow()} perf=${com.iptvapp.perf.AdaptivePerformance.level.value} pos=${player().currentPosition} offset=${player().currentLiveOffset} asked=${asked()} pieces=" + (if (list.isFile) list.readLines().filter { "EXTINF" in it || "SEQ" in it || "DISC" in it } else listOf(list.name)))
        println("started with $first ms, ${player().totalBufferedDuration} ms after ${at() - began} ms")
        assertTrue("and has that much in hand: $first ms, then ${player().totalBufferedDuration} ms", player().totalBufferedDuration >= 7_000)
    }

    private fun Started.behindMs(): Long = com.iptvapp.ui.player.timeshift.TimeshiftNavigator.behindMs(ReflectionHelpers.callInstanceMethod(a, "timeshiftReading"))

    /** It begins two or three pieces back, so there is something in hand. That is live, not behind it. */
    @Test fun `it is live from the start, and Go Live goes back there`() = start("", 30, "m3u8") { FakeTv(it.provider, pieceMs = 8_000, pieces = 3) }.run {
        val until = at() + 14_000
        while (at() < until) { tick(); assertTrue("behind ${behindMs()}", behindMs() < 5_000) }
        ReflectionHelpers.callInstanceMethod<Unit>(a, "seekTimeshiftBy", org.robolectric.util.ReflectionHelpers.ClassParameter.from(Long::class.javaPrimitiveType, -10_000L))
        run(1_500)
        assertTrue("behind ${behindMs()}", behindMs() in 8_000..13_000)
        ReflectionHelpers.callInstanceMethod<Unit>(a, "goToLiveEdge")
        run(1_500)
        assertTrue("behind ${behindMs()}", behindMs() < 5_000)
        assertTrue("and it plays there", player().isPlaying)
    }

    /** The rewind buffer reads the list, sees it can be rewound as it is, and hands it over. (The other request is Media3's own second look.) */
    @Test fun `a list that can be rewound as it is, isn't asked for again`() = start("", 30, "m3u8") { FakeTv(it.provider, pieceMs = 6_000, pieces = 8) }.run {
        run(1_000)
        val b = next(1)
        val had = asked().size
        val from = at()
        press(a, up)
        untilPlaying(b.streamId)
        val first = r.provider.live.drop(had).filter { it.atMs - from < 1_500 }
        assertEquals(listOf(b.streamId, b.streamId), first.map { it.id })
        run(5_000)
        assertTrue("and then again as it goes on", asked(had).size >= 3)
        assertEquals(setOf(b.streamId), asked(had).toSet())
    }

    // ── Home to full screen ──

    private class Home(val r: com.iptvapp.ui.cinematic.RealScreens, val show: FakeTv, val a: TvHomeActivity)
    private fun home(): Home {
        val r = real(InterfaceMode.CLASSIC, 30, "ts")
        val show = FakeTv(r.provider, burstMs = 9_000, answerMs = 60)
        StreamSlot.forgetForTest()
        val a = screens.track(Robolectric.buildActivity(TvHomeActivity::class.java)).setup().visible().get()
        carryOn(); run(2_500)
        return Home(r, show, a)
    }
    private fun Home.open(id: Int) = openPlayer(a, "${r.provider.address}/live/someone/nothing/$id.ts", id)
    private fun Home.launched() = opened(a)

    @Test fun `full screen opens at once and waits there for the small player's stream`() = home().run {
        assertEquals("the small player has a stream", 1, show.open.get())
        launched()
        val from = at()
        open(103)
        open(103)
        val opened = launched()
        assertEquals("once, however often it was pressed", 1, opened.size)
        val had = r.provider.live.size
        val p = screens.track(Robolectric.buildActivity(PlayerActivity::class.java, opened.single())).setup().visible().get()
        run(1_000)
        assertEquals("not while the provider may still count the last one", had, r.provider.live.size)
        assertEquals(View.VISIBLE, p.findViewById<View>(R.id.progressBuffering).visibility)
        assertEquals(View.VISIBLE, p.findViewById<View>(R.id.channelOsd).visibility)
        assertEquals("Kitchen TV", p.findViewById<android.widget.TextView>(R.id.tvOsdChannelName).text.toString())
        run(600)
        assertEquals(listOf(103), r.provider.live.drop(had).map { it.id })
        assertTrue(r.provider.live.last().atMs - from >= StreamSlot.SETTLE_MS)
        assertEquals(1, show.mostOpen)
        val until = at() + 10_000
        while (p.findViewById<View>(R.id.osdTopBar).visibility != View.VISIBLE && at() < until) tick()
        assertEquals("the controls take over from the banner", View.GONE, p.findViewById<View>(R.id.channelOsd).visibility)
        assertTrue((f(p, "player") as ExoPlayer).isPlaying)
    }

    @Test fun `with nothing playing there is nothing to wait for`() = home().run {
        (f(a, "miniPlayer") as ExoPlayer).apply { stop(); clearMediaItems() }
        run(1_400)
        launched()
        val from = at()
        open(103)
        val had = r.provider.live.size
        screens.track(Robolectric.buildActivity(PlayerActivity::class.java, launched().single())).setup().visible()
        carryOn()
        val until = at() + 5_000
        while (r.provider.live.size == had && at() < until) tick()
        assertEquals(listOf(103), r.provider.live.drop(had).map { it.id })
        assertTrue("after ${r.provider.live.last().atMs - from} ms", r.provider.live.last().atMs - from < 900)
    }

    /** Chosen on Home while the first player was still opening: made already, or not yet. */
    @Test fun `another channel chosen on Home before the player is there`() = home().run {
        for (made in listOf(true, false)) {
            launched()
            val had = r.provider.live.size
            open(103)
            val first = launched().single()
            val a1 = if (made) screens.track(Robolectric.buildActivity(PlayerActivity::class.java, first)).setup().get() else null
            run(50)
            open(101)
            val second = launched().single()
            val one = a1 ?: screens.track(Robolectric.buildActivity(PlayerActivity::class.java, first)).create().get()
            assertTrue("the first makes way", one.isFinishing)
            assertEquals("and hands nothing back", android.app.Activity.RESULT_CANCELED, shadowOf(one).resultCode)
            val p = screens.track(Robolectric.buildActivity(PlayerActivity::class.java, second)).setup().visible().get()
            carryOn(); run(1_800)
            assertFalse(p.isFinishing)
            assertEquals(listOf(101), r.provider.live.drop(had).map { it.id })
            p.finish(); run(3_100)
        }
    }

    /** Changed channel before the first one was even asked for: that one never is. */
    @Test fun `another channel chosen while it waits`() = home().run {
        launched(); open(103)
        val had = r.provider.live.size
        val p = screens.track(Robolectric.buildActivity(PlayerActivity::class.java, launched().single())).setup().visible().get()
        // The button needs the channel list, which a busy computer is slow to read. No clock passes meanwhile.
        repeat(5_000) { if (list(p).size < 2) { Thread.sleep(1); ShadowLooper.idleMainLooper() } }
        assertTrue("the list is there", list(p).size > 1)
        carryOn(); run(100)
        assertEquals("nothing asked for yet", had, r.provider.live.size)
        press(p, up); run(100)
        val id = f(p, "streamId") as Int
        assertTrue("$id", id != 103)
        run(1_500)
        assertEquals(listOf(id), r.provider.live.drop(had).map { it.id })
    }
}
