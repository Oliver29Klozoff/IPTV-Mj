package com.iptvapp.ui.player

import androidx.media3.exoplayer.ExoPlayer
import com.iptvapp.ui.cinematic.PhoneTour
import com.iptvapp.ui.cinematic.RealScreens
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * What happens, and how long it takes, when a channel really fails: the real player on a made-up
 * provider (see [ZapPicture]). City News 24 is on two providers here, as 100 and 900. Uses nothing a
 * version may lack, so two versions can be compared. Run with ZAP_PICTURE=1 (ZAP_TRIES: how often).
 */
abstract class RecoveryTimes : ZapPicture() {
    protected val other = 900
    protected var otherIsGood = true
    protected fun tries() = System.getenv("ZAP_TRIES")?.toInt() ?: 3

    override fun prepare(r: RealScreens) {
        // Each try stands on its own. (By name: an older version has none.)
        runCatching { Class.forName("com.iptvapp.ui.player.LeftSources").let { c -> c.getMethod("forget").invoke(c.getDeclaredField("shared").apply { isAccessible = true }.get(null)) } }
        with(PhoneTour) { r.others() }
        runBlocking {
            r.app.db.openHelper.writableDatabase.execSQL("DELETE FROM feed_stats")
            r.app.db.openHelper.writableDatabase.execSQL("DELETE FROM channel_reliability")
            // The sample recording would keep the main provider's one stream to itself.
            r.app.db.openHelper.writableDatabase.execSQL("DELETE FROM recordings")
            if (otherIsGood) {
                repeat(6) { r.app.launcherRepository.recordFeedStart(0, other, true, 2_000) }
                r.app.launcherRepository.recordFeedWatching(0, other, 90f, 0)
            }
        }
    }

    protected fun on(a: PlayerActivity): Int = (f(a, "streamId") as Int).takeIf { it != -1 } ?: f(a, "mergedStreamId") as Int

    /** [fail] happens to 100 while it plays. Watched for [forMs] after that. */
    protected fun failure(name: String, minutes: Int, format: String, forMs: Long, make: (RealScreens) -> FakeTv, fail: FakeTv.() -> Unit) {
        for (i in 1..tries()) {
            val s = start("", minutes, format, make)
            run(4_000 + i * 700L)
            val had = s.r.provider.live.size
            val from = at()
            s.show.fail()
            val says = LinkedHashSet<String>()
            var dry = -1L; var gap = 0L; var again = -1L; var last = at(); val ids = ArrayList<Int>().apply { add(on(s.a)) }
            while (at() - from < forMs) {
                tick()
                val p = f(s.a, "player") as ExoPlayer
                val now = at()
                if (!p.isPlaying) { if (dry < 0) dry = now - from; gap += now - last } else if (dry >= 0 && again < 0) again = now - from
                last = now
                if (ids.last() != on(s.a)) ids += on(s.a)
                val status = s.a.findViewById<android.widget.TextView>(com.iptvapp.R.id.tvRetryStatus)
                if (status.visibility == android.view.View.VISIBLE) says += "\"${status.text}\"@${(now - from) / 1000}".substringBefore(" (").take(60)
            }
            val asked = s.r.provider.live.drop(had)
            println("ZAPPICTURE|$name|try $i: stopped after $dry, playing again after $again, no picture for $gap of $forMs ms|asked 100 ${asked.count { it.id == 100 }} times, $other ${asked.count { it.id == other }} times|channels $ids|playing at the end=${(f(s.a, "player") as ExoPlayer).isPlaying}|most open at once=${s.show.mostOpen}|said ${says.map { it.substringBefore("@") }.distinct().size}: ${says.take(6)}")
            screens.closeAll()
        }
    }

    protected fun stream(it: RealScreens) = FakeTv(it.provider)
}

class RecoveryOffTheAir : RecoveryTimes() {
    @Test fun offTheAir() = failure("goes off the air, rewind on, good backup", 30, "ts", 90_000, ::stream) { off(100) }
    @Test fun offTheAirRewindOff() = failure("goes off the air, rewind off, good backup", 0, "ts", 70_000, ::stream) { off(100) }
    @Test fun offTheAirPieces() = failure("pieces go off the air, rewind on, good backup", 30, "m3u8", 90_000, { FakeTv(it.provider, pieceMs = 6_000) }) { off(100) }
    @Test fun offTheAirUnknownBackup() { otherIsGood = false; failure("goes off the air, rewind on, backup never used", 30, "ts", 90_000, ::stream) { off(100) } }
}

class RecoveryOther : RecoveryTimes() {
    @Test fun silence() = failure("stays connected but silent, rewind on, good backup", 30, "ts", 150_000, ::stream) { silent += 100 }
    @Test fun twelveSeconds() = failure("off for 12 s, rewind on, good backup", 30, "ts", 45_000, ::stream) { off(100, 12_000) }
    @Test fun sixSeconds() = failure("off for 6 s, rewind on, good backup", 30, "ts", 30_000, ::stream) { off(100, 6_000) }
    @Test fun everythingFails() = failure("both off the air, rewind on", 30, "ts", 300_000, ::stream) { off(100); off(other) }

    /** Off the air when it is chosen. */
    @Test fun deadOnArrival() {
        for (i in 1..tries()) {
            val s = start("", 30, "ts", ::stream)
            run(3_000)
            // From the next channel back to 100, which is gone by now.
            press(s.a, android.view.KeyEvent.KEYCODE_CHANNEL_UP); run(9_000 + i * 700L)
            s.show.off(100)
            val had = s.r.provider.live.size
            val from = at()
            press(s.a, android.view.KeyEvent.KEYCODE_CHANNEL_DOWN)
            while (!(on(s.a) == other && (f(s.a, "player") as ExoPlayer).isPlaying) && at() - from < 120_000) tick()
            val asked = s.r.provider.live.drop(had)
            println("ZAPPICTURE|dead when chosen, rewind on, good backup|try $i: playing after ${at() - from}|asked 100 ${asked.count { it.id == 100 }} times, $other ${asked.count { it.id == other }} times")
            screens.closeAll()
        }
    }
}
