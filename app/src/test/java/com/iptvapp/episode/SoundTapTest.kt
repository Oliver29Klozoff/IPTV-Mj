package com.iptvapp.episode

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

/** From the player's sound output to an offer, with nothing changed on the way to the speakers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SoundTapTest {
    @get:Rule val folder = TemporaryFolder()

    /** An output that takes every buffer in two goes, and remembers what it was given. */
    private class Out { val calls = ArrayList<Pair<Long, Int>>(); var takes = true
        val sink = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, m, a ->
            when (m.name) {
                "handleBuffer" -> { val b = a[0] as ByteBuffer; calls += (a[1] as Long) to b.remaining(); takes = !takes; if (takes) b.position(b.limit()); takes }
                else -> when (m.returnType) { Boolean::class.java -> false; Int::class.java -> 0; Long::class.java -> 0L; else -> null }
            }
        } as AudioSink
    }

    private fun config(mime: String, encoding: Int = Format.NO_VALUE) = AudioSink.AudioSinkConfig.Builder(
        Format.Builder().setSampleMimeType(mime).setPcmEncoding(encoding).setChannelCount(2).setSampleRate(48_000).build()).build()

    @Test fun `each piece is heard once at its own time, and reaches the speakers untouched`() {
        val out = Out(); val tap = SoundTap(); val heard = ArrayList<Pair<Long, Int>>()
        tap.listener = SoundTap.Listener { b, rate, ch, float, at -> assertEquals(48_000, rate); assertEquals(2, ch); assertFalse(float); heard += at to b.remaining() }
        val s = SoundTapSink(out.sink, tap)
        s.configure(config(MimeTypes.AUDIO_RAW, C.ENCODING_PCM_16BIT))
        s.setOutputStreamOffsetUs(1_000_000_000_000L)
        for (n in 0 until 3) {
            val b = ByteBuffer.allocateDirect(4096)
            var goes = 0
            while (!s.handleBuffer(b, 1_000_000_000_000L + n * 21_333L, 1)) goes++
            assertEquals(1, goes)
        }
        assertEquals(listOf(0L to 4096, 21_333L to 4096, 42_666L to 4096), heard)
        assertEquals(6, out.calls.size)
        assertTrue(tap.decoded!!)
        // A seek in the middle of one: the next is a new piece.
        assertFalse(s.handleBuffer(ByteBuffer.allocateDirect(64), 1_000_000_100_000L, 1))
        s.flush(); out.takes = true
        s.handleBuffer(ByteBuffer.allocateDirect(64), 1_000_000_200_000L, 1)
        assertEquals(200_000L, heard.last().first)
    }

    @Test fun `sound a receiver decodes is left alone`() {
        val tap = SoundTap().apply { listener = SoundTap.Listener { _, _, _, _, _ -> error("nothing to hear") } }
        val s = SoundTapSink(Out().sink, tap)
        s.configure(config(MimeTypes.AUDIO_E_AC3))
        s.handleBuffer(ByteBuffer.allocateDirect(64), 0L, 1)
        assertEquals(false, tap.decoded)
    }

    /** Three episodes one after the other, each in its own session, as the player runs them. */
    @Test fun `the third episode of a season is recognized from what the first two left on the device`() {
        val rate = 12_000
        val thread = Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(thread.asCoroutineDispatcher())
        fun settle() = runBlocking { scope.launch { }.join() }
        val store = SeasonSoundStore(folder.newFolder())
        val key = SeasonSoundStore.key("http://a.test\nann", 7, 1)
        val opening = MadeUpSound.tune(5, 30.0, rate); val ending = MadeUpSound.tune(6, 30.0, rate)
        val said = ArrayList<String>()
        for (n in 1..3) {
            val cold = 10.0 + 17 * n
            val body = 420.0 - n * 20
            // Only what is listened to is made: the middle is skipped, as a seek would.
            val start = MadeUpSound.reencoded(MadeUpSound.join(MadeUpSound.scene(n * 50L, cold, rate), opening, MadeUpSound.scene(n * 50L + 1, 20.0, rate)), n.toLong())
            val end = MadeUpSound.reencoded(MadeUpSound.join(MadeUpSound.scene(n * 50L + 2, 15.0, rate), ending, MadeUpSound.scene(n * 50L + 3, 5.0, rate)), n + 9L)
            val length = ((cold + 30 + body + 35) * 1000).toLong()
            val s = EpisodeSoundSession(store, key, SeasonSoundStore.episode("S1 E$n"),
                { a, b -> said += "$n opening ${a / 1000} ${(b + 500) / 1000}" }, { said += "$n lost" }, { a, _ -> said += "$n ending ${(length - a + 500) / 1000}" }, scope)
            s.setDuration(length)
            fun give(x: FloatArray, fromMs: Long) {
                var at = 0
                while (at < x.size) {
                    val c = minOf(1024, x.size - at)
                    val b = ByteBuffer.allocateDirect(c * 4).order(ByteOrder.nativeOrder())
                    for (i in 0 until c) { val v = (x[at + i] * 32767).toInt().toShort(); b.putShort(v); b.putShort(v) }
                    b.flip()
                    s.onPcm(b, rate, 2, false, fromMs * 1000 + at * 1_000_000L / rate)
                    assertEquals("left as it was", c * 4, b.remaining())
                    if (at % (1024 * 32) == 0) settle()
                    at += c
                }
            }
            give(start, 0L)
            give(end, length - end.size * 1000L / rate)
            s.save(); s.close(); settle()
        }
        assertEquals(listOf("3 opening 60 91", "3 ending 35"), said.map { it.replace("opening 61", "opening 60").replace("ending 36", "ending 35") })
        // The file says nothing about whose or what it is.
        assertTrue(key.matches(Regex("[0-9a-f]{32}")))
        thread.shutdown()
    }

    @Test fun `the store keeps to its size and forgets the oldest`() {
        val dir = folder.newFolder()
        val store = SeasonSoundStore(dir, maxFiles = 3)
        for (i in 1..5) { store.save("k$i", SeasonSound()); java.io.File(dir, "k$i").setLastModified(1_000_000L * i) }
        store.save("k6", SeasonSound())
        assertEquals(listOf("k4", "k5", "k6"), dir.list()!!.sorted())
        java.io.File(dir, "k6").writeText("junk")
        assertTrue(store.load("k6").openings.themes.isEmpty())
        assertFalse(java.io.File(dir, "k6").exists())
    }

    @Test fun `two providers, series or seasons never share a file`() {
        val keys = listOf("a" to 1, "b" to 1, "a" to 2).map { SeasonSoundStore.key(it.first, it.second, 1) } + SeasonSoundStore.key("a", 1, 2) + SeasonSoundStore.key("a", 11, 2)
        assertEquals(keys.size, keys.toSet().size)
    }
}
