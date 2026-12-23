package com.iptvapp.episode

import com.iptvapp.episode.MadeUpSound.join
import com.iptvapp.episode.MadeUpSound.print
import com.iptvapp.episode.MadeUpSound.reencoded
import com.iptvapp.episode.MadeUpSound.scene
import com.iptvapp.episode.MadeUpSound.silence
import com.iptvapp.episode.MadeUpSound.tune
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Recognizing a season's opening by its sound, on made-up episodes. */
class SeasonSoundTest {
    private val rate = 12_000

    /** One episode: [cold] seconds before the opening, which ends at [endMs]. */
    private class Ep(val sound: FloatArray, val rate: Int, val startMs: Long, val endMs: Long)

    private fun episode(seed: Long, theme: FloatArray, cold: Double, rate: Int = this.rate, noise: Float = 0.012f, gain: Float = 0.7f, body: Double = 100.0): Ep {
        val x = join(scene(seed * 31, cold, rate), theme, scene(seed * 31 + 1, body, rate))
        val start = (cold * 1000).toLong()
        return Ep(reencoded(x, seed, gain, noise), rate, start, start + theme.size * 1000L / rate)
    }

    private fun sound(id: Long, e: Ep) = EpisodeSound(id, 1_200_000L, print(e.sound, e.rate), SoundPrint(IntArray(0), ByteArray(0)))

    /** Plays [e] to a listener: when it said so, and what it said. */
    private class Heard { var saidAtMs = -1L; var startMs = -1L; var endMs = -1L; var lostAtMs = -1L }
    private fun play(season: SeasonSound, e: Ep, fromMs: Long = 0L): Heard {
        val h = Heard()
        var now = 0L
        val l = ThemeListener(season.openings.themes, { s, end -> h.saidAtMs = now; h.startMs = SoundPrint.msAt(s); h.endMs = SoundPrint.msAt(end) }, { h.lostAtMs = now })
        val p = SoundPrinter { n, bits, quiet -> now = SoundPrint.msAt(n); l.onFrame(n, bits, quiet) }
        MadeUpSound.feed(p, e.sound, e.rate, fromMs, Long.MAX_VALUE)
        return h
    }

    @Test
    fun `the third episode is recognized after different cold opens, volumes and noise`() {
        val theme = tune(7, 40.0, rate)
        val season = SeasonSound().learn(sound(1, episode(1, theme, 12.0))).also { assertTrue(it.openings.themes.isEmpty()) }
            .learn(sound(2, episode(2, theme, 95.3, gain = 0.4f)))
        assertEquals(1, season.openings.themes.size)
        val e = episode(3, theme, 47.77, noise = 0.02f)
        val h = play(season, e)
        assertTrue("said at ${h.saidAtMs}, opening at ${e.startMs}", h.saidAtMs in e.startMs + 4_500..e.startMs + 9_000)
        assertEquals(e.startMs.toDouble(), h.startMs.toDouble(), 700.0)
        assertEquals(e.endMs.toDouble(), h.endMs.toDouble(), 700.0)
        assertEquals(-1L, h.lostAtMs)
    }

    @Test
    fun `nothing is said about an episode without the opening, or another show's`() {
        val season = SeasonSound().learn(sound(1, episode(1, tune(7, 40.0, rate), 12.0))).learn(sound(2, episode(2, tune(7, 40.0, rate), 30.0)))
        assertEquals(-1L, play(season, Ep(scene(99, 200.0, rate), rate, 0, 0)).saidAtMs)
        assertEquals(-1L, play(season, episode(4, tune(8, 40.0, rate), 20.0)).saidAtMs)
        assertEquals(-1L, play(season, Ep(silence(60.0, rate), rate, 0, 0)).saidAtMs)
    }

    @Test
    fun `a jingle, a recap, silence and the same file twice are not openings`() {
        val jingle = tune(3, 8.0, rate)
        assertTrue(SeasonSound().learn(sound(1, episode(1, jingle, 10.0))).learn(sound(2, episode(2, jingle, 40.0))).openings.themes.isEmpty())
        val quiet = silence(60.0, rate)
        fun gap(seed: Long, cold: Double) = Ep(join(scene(seed, cold, rate), quiet, scene(seed + 5, 60.0, rate)), rate, 0, 0)
        assertTrue(SeasonSound().learn(sound(1, gap(1, 10.0))).learn(sound(2, gap(20, 25.0))).openings.themes.isEmpty())
        // The provider lists one file under two numbers.
        val same = episode(5, tune(4, 40.0, rate), 60.0, body = 120.0)
        assertTrue(SeasonSound().learn(sound(1, same)).learn(sound(2, Ep(reencoded(same.sound, 9), rate, 0, 0))).openings.themes.isEmpty())
    }

    @Test
    fun `watching one episode twice teaches nothing new, and two halves make one`() {
        val theme = tune(7, 40.0, rate)
        val one = episode(1, theme, 12.0)
        assertTrue(SeasonSound().learn(sound(1, one)).learn(sound(1, one)).openings.themes.isEmpty())
        val two = episode(2, theme, 30.0)
        val half = EpisodeSound(2, 1_200_000L, print(two.sound, rate, untilMs = 50_000), SoundPrint(IntArray(0), ByteArray(0)))
        val rest = EpisodeSound(2, 1_200_000L, print(two.sound, rate, fromMs = 50_000), SoundPrint(IntArray(0), ByteArray(0)))
        val season = SeasonSound().learn(half).learn(rest).learn(sound(1, one))
        val e = episode(3, theme, 21.0)
        assertEquals(e.endMs.toDouble(), play(season, e).endMs.toDouble(), 1_500.0)
    }

    @Test
    fun `a shorter cut takes the offer back, and is never offered past what every episode had`() {
        val theme = tune(7, 60.0, rate)
        val short = theme.copyOf(12 * rate)
        val season = SeasonSound().learn(sound(1, episode(1, theme, 12.0))).learn(sound(2, episode(2, theme, 33.0)))
        val cut = episode(3, short, 20.0)
        val h = play(season, cut)
        assertTrue("taken back at ${h.lostAtMs}, really over at ${cut.endMs}", h.lostAtMs in cut.endMs..cut.endMs + 3_500)
        // 12 s is too little to go by: no more offers this season.
        val after = season.learn(sound(3, cut))
        assertTrue(after.openings.unsure)
        assertEquals(-1L, play(after, episode(4, theme, 15.0)).saidAtMs)
        // 25 s is enough: offered, but only that far.
        val longer = season.learn(sound(3, episode(3, theme.copyOf(25 * rate), 20.0)))
        val e = episode(4, theme, 15.0)
        assertEquals(e.startMs + 25_000.0, play(longer, e).endMs.toDouble(), 1_500.0)
    }

    @Test
    fun `skipping it does not count as a shorter cut, but landing somewhere else does`() {
        val theme = tune(7, 60.0, rate)
        val season = SeasonSound().learn(sound(1, episode(1, theme, 12.0))).learn(sound(2, episode(2, theme, 33.0)))
        fun skipped(e: Ep, toMs: Long): EpisodeSound {
            val a = print(e.sound, rate, untilMs = e.startMs + 8_000)
            return EpisodeSound(3, 1_200_000L, a.filledFrom(print(e.sound, rate, fromMs = toMs)), SoundPrint(IntArray(0), ByteArray(0)))
        }
        val e = episode(3, theme, 20.0)
        val fine = season.learn(skipped(e, e.endMs - EpisodeOffers.LAND_BEFORE_MS))
        assertFalse(fine.openings.unsure)
        assertEquals(3, fine.openings.themes.single().episodes.size)
        assertEquals(season.openings.themes.single().print.size, fine.openings.themes.single().print.size)
        // The short cut was skipped as if it were long: the landing was in the story.
        val cut = episode(3, theme.copyOf(10 * rate), 20.0)
        assertTrue(season.learn(skipped(cut, cut.startMs + 60_000 - EpisodeOffers.LAND_BEFORE_MS)).openings.unsure)
    }

    @Test
    fun `a new opening mid-season is learned beside the old one`() {
        val old = tune(7, 40.0, rate); val new = tune(70, 35.0, rate)
        var s = SeasonSound()
        listOf(old, old, old, new, new).forEachIndexed { i, t -> s = s.learn(sound(i + 1L, episode(i + 1L, t, 10.0 + i * 7))) }
        assertEquals(2, s.openings.themes.size)
        val e = episode(9, new, 26.0)
        assertEquals(e.endMs.toDouble(), play(s, e).endMs.toDouble(), 700.0)
    }

    @Test
    fun `resumed in the middle of the opening it still knows where it ends`() {
        val theme = tune(7, 60.0, rate)
        val season = SeasonSound().learn(sound(1, episode(1, theme, 12.0))).learn(sound(2, episode(2, theme, 33.0)))
        val e = episode(3, theme, 20.0)
        val h = play(season, e, fromMs = e.startMs + 20_000)
        assertTrue("said at ${h.saidAtMs}", h.saidAtMs in e.startMs + 24_000..e.startMs + 29_000)
        assertEquals(e.endMs.toDouble(), h.endMs.toDouble(), 700.0)
    }

    @Test
    fun `48 kHz and 44_1 kHz copies match`() {
        fun at(r: Int, seed: Long, cold: Double) = episode(seed, tune(7, 20.0, r), cold, r, body = 15.0)
        val a = sound(1, at(48_000, 1, 6.0)); val b = sound(2, at(44_100, 2, 11.0))
        val s = SeasonSound().learn(a).learn(b)
        assertEquals(1, s.openings.themes.size)
        assertEquals(20_000.0, SoundPrint.msAt(s.openings.themes.single().print.size).toDouble(), 900.0)
    }

    @Test
    fun `what was learned survives being written down, and damage reads as nothing`() {
        val theme = tune(7, 30.0, rate)
        val s = SeasonSound().learn(sound(1, episode(1, theme, 12.0))).learn(sound(2, episode(2, theme, 33.0)))
        val bytes = SeasonSoundCodec.encode(s)
        val back = SeasonSoundCodec.decode(bytes)!!
        assertEquals(s.openings.themes.single().episodes, back.openings.themes.single().episodes)
        assertTrue(s.openings.themes.single().print.bits.contentEquals(back.openings.themes.single().print.bits))
        assertEquals(2, back.openings.recent.size)
        bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte()
        assertNull(SeasonSoundCodec.decode(bytes))
        assertNull(SeasonSoundCodec.decode(ByteArray(0)))
        assertNull(SeasonSoundCodec.decode(bytes.copyOf(40)))
    }

    /** The numbers for the report: 30 made-up shows of 5 episodes, 8% of them with a shorter cut. */
    @Test
    fun `coverage over many made-up shows, and no wrong offer`() {
        var could = 0; var said = 0; var wrong = 0; var lateMs = 0L; var cpu = 0L; var played = 0.0
        for (show in 1..30L) {
            val r = Random(show)
            val theme = tune(show * 1000, 16.0 + r.nextInt(60), rate)
            var s = SeasonSound()
            for (n in 1..5L) {
                val e = episode(show * 100 + n, theme, 5.0 + r.nextInt(120), noise = 0.004f + r.nextFloat() * 0.03f, gain = 0.3f + r.nextFloat() * 0.7f, body = 60.0)
                val t = System.nanoTime()
                val h = play(s, e)
                cpu += System.nanoTime() - t; played += e.sound.size / rate.toDouble()
                if (n >= 3) could++
                if (h.saidAtMs >= 0) {
                    if (kotlin.math.abs(h.endMs - e.endMs) <= 1_500 && kotlin.math.abs(h.startMs - e.startMs) <= 1_500) { said++; lateMs += h.saidAtMs - e.startMs } else wrong++
                }
                s = s.learn(sound(show * 100 + n, e))
            }
        }
        println("COVERAGE recognized $said of $could, wrong $wrong, after ${lateMs / maxOf(said, 1)} ms, ${"%.3f".format(cpu / 1e7 / played)}% of a core at 12 kHz")
        assertEquals(0, wrong)
        assertTrue("$said of $could", said >= could * 9 / 10)
    }
}
