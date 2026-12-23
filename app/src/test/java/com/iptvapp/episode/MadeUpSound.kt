package com.iptvapp.episode

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import java.util.Random

/** Made-up shows: tunes, scenes (talk, noise, a room) and episodes cut together from them. */
object MadeUpSound {
    /** A tune of its own: chords and a melody that never quite repeat, with drums. */
    fun tune(seed: Long, seconds: Double, rate: Int): FloatArray {
        val r = Random(seed)
        val out = FloatArray((seconds * rate).toInt())
        val scale = intArrayOf(0, 2, 3, 5, 7, 8, 10)
        val root = 45 + r.nextInt(8)
        var t = 0.0
        while (t < seconds) {
            val len = doubleArrayOf(0.18, 0.25, 0.36, 0.5)[r.nextInt(4)]
            repeat(3) { voice ->
                val note = root + 12 * voice + scale[r.nextInt(7)]
                tone(out, rate, t, len * 1.6, 440.0 * 2.0.pow((note - 69) / 12.0), 0.09f)
            }
            if (r.nextInt(3) == 0) drum(out, rate, t, Random(r.nextLong()))
            t += len
        }
        return out
    }

    private fun tone(out: FloatArray, rate: Int, at: Double, len: Double, f: Double, level: Float) {
        val from = (at * rate).toInt()
        val n = (len * rate).toInt()
        for (h in 1..5) {
            val step = 2 * PI * f * h / rate
            if (f * h > rate / 2.2) break
            for (i in 0 until n) if (from + i < out.size) out[from + i] += (level / h * sin(step * i) * exp(-3.0 * i / n)).toFloat()
        }
    }

    private fun drum(out: FloatArray, rate: Int, at: Double, r: Random) {
        val from = (at * rate).toInt()
        for (i in 0 until rate / 12) if (from + i < out.size) out[from + i] += ((r.nextFloat() - 0.5f) * 0.25f * exp(-40.0 * i / rate)).toFloat()
    }

    /** Talk and a room: syllables of a moving pitch, pauses, a little noise. */
    fun scene(seed: Long, seconds: Double, rate: Int): FloatArray {
        val r = Random(seed)
        val out = FloatArray((seconds * rate).toInt())
        var t = 0.0
        while (t < seconds) {
            val len = 0.08 + r.nextDouble() * 0.22
            if (r.nextInt(6) != 0) {
                val f = 110 + r.nextDouble() * 160
                val formant = 1 + r.nextInt(8)
                val from = (t * rate).toInt()
                val n = (len * rate).toInt()
                for (h in 1..10) {
                    val level = 0.12f / (1 + kotlin.math.abs(h - formant))
                    val step = 2 * PI * f * h / rate
                    for (i in 0 until n) if (from + i < out.size) out[from + i] += (level * sin(step * i * (1 + 0.05 * i / n)) * sin(PI * i / n)).toFloat()
                }
            }
            t += len
        }
        for (i in out.indices) out[i] += (r.nextFloat() - 0.5f) * 0.01f
        return out
    }

    fun silence(seconds: Double, rate: Int) = FloatArray((seconds * rate).toInt())
    fun join(vararg parts: FloatArray): FloatArray {
        val out = FloatArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) { p.copyInto(out, at); at += p.size }
        return out
    }

    /** As another encoder would leave it: quieter or louder, a duller top, some noise. */
    fun reencoded(x: FloatArray, seed: Long, gain: Float = 0.7f, noise: Float = 0.012f): FloatArray {
        val r = Random(seed)
        var low = 0f
        return FloatArray(x.size) { i -> low += 0.75f * (x[i] - low); (low * gain + (r.nextFloat() - 0.5f) * 2 * noise * 0.7f).coerceIn(-1f, 1f) }
    }

    /** What the printer makes of [x], given as the player would: about 23 ms at a time. */
    fun print(x: FloatArray, rate: Int, fromMs: Long = 0L, untilMs: Long = Long.MAX_VALUE): SoundPrint {
        val total = x.size * 1000L / rate
        val b = SoundPrintBuilder(0, SoundPrint.framesIn(total) + 1)
        val p = SoundPrinter { n, bits, quiet -> b.put(n, bits, quiet) }
        feed(p, x, rate, fromMs, minOf(untilMs, total))
        return b.build()
    }

    fun feed(p: SoundPrinter, x: FloatArray, rate: Int, fromMs: Long, untilMs: Long) {
        var at = (fromMs * rate / 1000).toInt()
        val end = (minOf(untilMs, x.size * 1000L / rate) * rate / 1000).toInt()
        while (at < end) {
            val n = minOf(1024, end - at)
            p.feed(x.copyOfRange(at, at + n), n, rate, at * 1_000_000L / rate)
            at += n
        }
    }
}
