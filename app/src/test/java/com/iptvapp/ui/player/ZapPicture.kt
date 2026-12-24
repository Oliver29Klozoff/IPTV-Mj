package com.iptvapp.ui.player

import android.content.Intent
import android.view.KeyEvent
import androidx.media3.exoplayer.ExoPlayer
import com.iptvapp.ui.cinematic.RealScreens
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * From a press to the new channel's picture, with the real player and the real rewind buffer, against
 * a made-up provider on this computer (see FakeTv). Real speed. The decoders do nothing and the line
 * has no hiccups, so it says what MKTV and its buffering add, not how fast a TV is. Uses nothing that
 * a version may lack, so two versions can be compared. Run with ZAP_PICTURE=1 (ZAP_N: how many presses).
 */
abstract class ZapPicture : OnFakeTv() {
    @Before fun only() = assumeTrue(System.getenv("ZAP_PICTURE") == "1")

    protected fun line(what: String, ms: List<Long>): String {
        val s = ms.sorted()
        return if (s.isEmpty()) "$what none" else "$what n=${s.size} median=${s[s.size / 2]} p95=${s[((s.size * 95 + 99) / 100 - 1).coerceIn(0, s.size - 1)]} min=${s.first()} max=${s.last()}"
    }

    protected fun measure(name: String, minutes: Int, format: String, tv: (RealScreens) -> FakeTv) {
        val s = start(name, minutes, format, tv)
        val r = s.r; val show = s.show; val a = s.a; var watch = s.watch
        val picture = ArrayList<Long>(); val playing = ArrayList<Long>(); val sound = ArrayList<Long>(); val asked = ArrayList<Long>()
        var stalls = 0; var failures = 0; var wrong = 0; var streams = 0
        val n = System.getenv("ZAP_N")?.toInt() ?: 30
        val list = list(a)
        for (i in 0 until n) {
            run(3_000)
            if (watch.player !== f(a, "player")) watch = Watch(f(a, "player") as ExoPlayer)
            val up = i % 6 < 3
            val here = f(a, "currentIndex") as Int
            val next = list[(here + (if (up) 1 else -1) + list.size) % list.size]
            // Spread evenly over the provider's pieces, the same in every version.
            show.align(next.streamId, (i * 7 % n) * 6_000L / n)
            val old = watch.player.currentMediaItem
            val had = r.provider.live.size
            watch.seen.clear()
            val from = at()
            press(a, if (up) KeyEvent.KEYCODE_CHANNEL_UP else KeyEvent.KEYCODE_CHANNEL_DOWN)
            fun first(what: String) = watch.seen.firstOrNull { it.item != null && it.item !== old && it.what == what }?.atMs
            while ((first("playing") == null || first("picture") == null) && at() - from < 40_000) tick()
            run(5_000)
            if (first("playing") == null || first("picture") == null) failures++ else { picture += first("picture")!! - from; playing += first("playing")!! - from; first("sound")?.let { sound += it - from } }
            r.provider.live.drop(had).firstOrNull()?.let { asked += it.atMs - from }
            streams += r.provider.live.drop(had).size
            stalls += watch.seen.filter { it.item != null && it.item !== old }.map { it.what }.let { w -> w.drop(w.indexOf("playing") + 1).count { it == "waiting" } }
            if (f(a, "streamId") != next.streamId || r.provider.live.last().id != next.streamId) wrong++
            if (i < 4) println("ZAPPICTURE|$name|press $i: asked ${r.provider.live.drop(had).map { "${it.id}@${it.atMs - from}" }.take(6)} seen ${watch.seen.filter { it.item !== old }.map { "${it.what}@${it.atMs - from}" }}")
        }
        println("ZAPPICTURE|$name|${line("asked", asked)}|${line("picture", picture)}|${line("playing", playing)}|${line("sound", sound)}|stalls=$stalls failures=$failures wrong=$wrong requests=$streams clock off by ${skewMs()} ms most open at once=${show.mostOpen}")
    }

    /** Five presses, [gap] ms apart: how long after the last one its channel shows, and what else was opened. */
    protected fun surf(name: String, gap: Long, minutes: Int, format: String, tv: (RealScreens) -> FakeTv) {
        val s = start(name, minutes, format, tv)
        val r = s.r; val a = s.a; var watch = s.watch
        val picture = ArrayList<Long>(); val playing = ArrayList<Long>(); val between = ArrayList<Int>()
        var failures = 0; var wrong = 0
        for (i in 0 until (System.getenv("ZAP_N")?.toInt() ?: 30) / 2) {
            run(3_000)
            if (watch.player !== f(a, "player")) watch = Watch(f(a, "player") as ExoPlayer)
            val list = list(a)
            val last = list[((f(a, "currentIndex") as Int) + 5) % list.size]
            s.show.align(last.streamId, (i * 7 % 15) * 400L)
            val had = r.provider.live.size
            watch.seen.clear()
            repeat(4) { press(a, KeyEvent.KEYCODE_CHANNEL_UP); run(gap) }
            val old = watch.player.currentMediaItem
            val from = at()
            press(a, KeyEvent.KEYCODE_CHANNEL_UP)
            // The last request for another channel: what is asked for after it belongs to the last one.
            fun first(what: String): Long? {
                val asked = r.provider.live.drop(had).lastOrNull { it.id != last.streamId }?.atMs ?: from
                return watch.seen.firstOrNull { it.item != null && it.item !== old && it.atMs >= maxOf(from, asked) && it.what == what }?.atMs
            }
            while ((first("playing") == null || first("picture") == null) && at() - from < 40_000) tick()
            run(3_000)
            if (first("playing") == null || first("picture") == null) failures++ else { picture += first("picture")!! - from; playing += first("playing")!! - from }
            between += r.provider.live.drop(had).map { it.id }.distinct().size
            if (f(a, "streamId") != last.streamId || r.provider.live.last().id != last.streamId) wrong++
        }
        println("ZAPPICTURE|$name|${line("picture", picture)}|${line("playing", playing)}|channels opened per five presses=${between.average()} failures=$failures wrong=$wrong most open at once=${s.show.mostOpen}")
    }

    /** Six channels, 45 seconds each, on a line that stops now and then: how often and how long playing stops. */
    protected fun steady(name: String, minutes: Int, format: String, tv: (RealScreens) -> FakeTv) {
        val s = start(name, minutes, format, tv)
        val a = s.a; var watch = s.watch
        var stalls = 0; var stalledMs = 0L; var watchedMs = 0L; val playing = ArrayList<Long>()
        for (i in 0 until 6) {
            if (watch.player !== f(a, "player")) watch = Watch(f(a, "player") as ExoPlayer)
            val list = list(a)
            s.show.align(list[((f(a, "currentIndex") as Int) + 1) % list.size].streamId, i * 1_000L)
            // Each starts at another moment between two hiccups, the same in every version.
            while (System.nanoTime() / 1_000_000 % 20_000 !in (i * 3_300L)..(i * 3_300L + 100)) tick()
            val old = watch.player.currentMediaItem
            watch.seen.clear()
            val from = at()
            press(a, KeyEvent.KEYCODE_CHANNEL_UP)
            fun mine() = watch.seen.filter { it.item != null && it.item !== old && (it.what == "playing" || it.what == "waiting") }
            while (mine().none { it.what == "playing" } && at() - from < 40_000) tick()
            val began = mine().firstOrNull { it.what == "playing" }?.atMs ?: continue
            playing += began - from
            run(45_000)
            watchedMs += at() - began
            val after = mine().dropWhile { it.what != "playing" }.drop(1)
            after.forEachIndexed { n, e -> if (e.what == "waiting") { stalls++; stalledMs += (after.getOrNull(n + 1)?.atMs ?: at()) - e.atMs } }
        }
        println("ZAPPICTURE|$name|${line("playing", playing)}|stalls=$stalls stalled for ${stalledMs} ms of ${watchedMs / 1000} s watched")
    }
}

/** One endless stream per channel. */
class ZapStreams : ZapPicture() {
    @Test fun endlessStreamWithRewind() = measure("one stream, rewind on", 30, "ts") { FakeTv(it.provider) }
    @Test fun endlessStreamNoHeadStartWithRewind() = measure("one stream without a head start, rewind on", 30, "ts") { FakeTv(it.provider, burstMs = 0) }
    @Test fun endlessStream() = measure("one stream, rewind off", 0, "ts") { FakeTv(it.provider) }
}

/** A list of short pieces per channel, and going through several channels at once. */
class ZapPieces : ZapPicture() {
    @Test fun tappingThroughStreams() = surf("one stream, rewind on, five presses 200 ms apart", 200, 30, "ts") { FakeTv(it.provider) }
    @Test fun holdingThroughStreams() = surf("one stream, rewind on, five presses 50 ms apart", 50, 30, "ts") { FakeTv(it.provider) }
    @Test fun tappingThroughPieces() = surf("pieces of 6 s, rewind on, five presses 200 ms apart", 200, 30, "m3u8") { FakeTv(it.provider, pieceMs = 6_000) }
    @Test fun piecesWithRewind() = measure("pieces of 6 s, rewind on", 30, "m3u8") { FakeTv(it.provider, pieceMs = 6_000) }
    /** A list long enough to rewind in: the rewind buffer looks at it and leaves the channel to the player. */
    @Test fun longList() = measure("6 pieces of 10 s, rewind on", 30, "m3u8") { FakeTv(it.provider, pieceMs = 10_000, pieces = 6) }
    @Test fun pieces() = measure("pieces of 6 s, rewind off", 0, "m3u8") { FakeTv(it.provider, pieceMs = 6_000) }
}

/** The other ways to a channel. */
class ZapOtherWays : ZapPicture() {
    private fun tries() = (System.getenv("ZAP_N")?.toInt() ?: 30)

    /** The picked channel isn't in the list the player walks, in a catalogue of 12,000. */
    @Test fun recentPick() {
        val s = start("recent", 30, "ts") { FakeTv(it.provider) }
        val db = s.r.app.db
        kotlinx.coroutines.runBlocking { db.channelDao().upsertChannels((0 until 12_000).map { com.iptvapp.data.local.entities.ChannelEntity(20_000 + it, "US| Channel $it HD", null, "1", null, 0, 0, 1_000 + it) }) }
        try {
            val asked = (1..tries()).map { i ->
                run(1_500)
                val pick = kotlinx.coroutines.runBlocking { db.channelDao().getChannelById(20_000 + i * 7) }!!
                s.a.javaClass.getDeclaredField("channels").apply { isAccessible = true }.set(s.a, emptyList<Any>())
                val had = s.r.provider.live.size
                val from = at()
                pickRecent(s.a, pick)
                while (s.r.provider.live.size == had && at() - from < 20_000) tick()
                s.r.provider.live.last().atMs - from
            }
            println("ZAPPICTURE|recent channel from another list, 12,000 channels|${line("asked", asked)}|clock off by ${skewMs()} ms")
        } finally { db.openHelper.writableDatabase.execSQL("DELETE FROM channels WHERE streamId >= 20000") }
    }

    @Test fun previousChannel() {
        val s = start("previous", 30, "ts") { FakeTv(it.provider) }
        val asked = (1..tries()).map { i ->
            run(1_500)
            if (i == 1) { press(s.a, KeyEvent.KEYCODE_CHANNEL_UP); run(1_500) }
            val had = s.r.provider.live.size
            val from = at()
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(s.a, "recallLastChannel")
            while (s.r.provider.live.size == had && at() - from < 20_000) tick()
            s.r.provider.live.last().atMs - from
        }
        println("ZAPPICTURE|previous channel|${line("asked", asked)}|clock off by ${skewMs()} ms")
    }

    @Test fun homeToFullScreen() = homeToFull("small player on", true)
    @Test fun homeToFullScreenNothingPlaying() = homeToFull("nothing playing", false)

    private fun homeToFull(name: String, playing: Boolean) {
        val r = real(com.iptvapp.data.theme.InterfaceMode.CLASSIC, 30, "ts")
        val show = FakeTv(r.provider)
        val asked = ArrayList<Long>(); val picture = ArrayList<Long>(); val shown = ArrayList<Long>(); val both = ArrayList<Int>()
        for (i in 1..tries()) {
            val a = screens.track(org.robolectric.Robolectric.buildActivity(com.iptvapp.ui.home.TvHomeActivity::class.java)).setup().visible().get()
            carryOn(); mark(); run(2_000)
            val mini = f(a, "miniPlayer") as ExoPlayer
            if (!playing) { mini.stop(); mini.clearMediaItems(); run(1_500) }
            opened(a)
            val had = r.provider.live.size
            show.align(103, (i * 7 % 30) * 60L)
            show.mostOpen = 0
            val from = at()
            openPlayer(a, r.provider.address + "/live/someone/nothing/103.ts", 103)
            var intent: Intent? = null
            while (intent == null) { intent = opened(a).firstOrNull(); if (intent == null) tick() }
            val p = screens.track(org.robolectric.Robolectric.buildActivity(PlayerActivity::class.java, intent)).setup().visible().get()
            // Opening the screen takes this computer's time, not a TV's: it isn't counted.
            carryOn()
            shown += at() - from
            val watch = Watch(f(p, "player") as ExoPlayer)
            while (watch.seen.none { it.what == "picture" } && at() - from < 30_000) tick()
            r.provider.live.drop(had).firstOrNull()?.let { asked += it.atMs - from }
            watch.seen.firstOrNull { it.what == "picture" }?.let { picture += it.atMs - from }
            both += show.mostOpen
            screens.closeAll(); run(1_500)
        }
        println("ZAPPICTURE|Home to full screen, $name|${line("screen opened", shown)}|${line("asked", asked)}|${line("picture", picture)}|most open at once=${both.max()}")
    }
}

/** A line that stops now and then. */
class ZapShaky : ZapPicture() {
    private fun shaky(it: RealScreens, ms: Long, pieceMs: Long = 0L, burstMs: Long = 5_000L) = FakeTv(it.provider, pieceMs = pieceMs, burstMs = burstMs, hiccupEveryMs = 20_000, hiccupMs = ms)
    @Test fun shakyStream4() = steady("one stream, stops 4 s every 20 s", 30, "ts") { shaky(it, 4_000) }
    @Test fun shakyStream6() = steady("one stream, stops 6 s every 20 s", 30, "ts") { shaky(it, 6_000) }
    @Test fun shakyStream8() = steady("one stream, stops 8 s every 20 s", 30, "ts") { shaky(it, 8_000) }
    @Test fun shakyStreamNoHeadStart6() = steady("one stream without a head start, stops 6 s every 20 s", 30, "ts") { shaky(it, 6_000, burstMs = 0) }
    @Test fun shakyPieces6() = steady("pieces of 6 s, stops 6 s every 20 s", 30, "m3u8") { shaky(it, 6_000, 6_000) }
    @Test fun shakyPieces8() = steady("pieces of 6 s, stops 8 s every 20 s", 30, "m3u8") { shaky(it, 8_000, 6_000) }
}
