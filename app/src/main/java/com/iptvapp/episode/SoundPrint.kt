package com.iptvapp.episode

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * A stretch of an episode's sound as one 32-bit number per [STEP_MS] (after Haitsma and Kalker):
 * each bit says whether the difference between two neighboring pitch bands is growing. The same
 * recording gives nearly the same bits through another encoding, volume or sample rate. It says
 * nothing about who is speaking or what is said, and can't be turned back into sound.
 *
 * Frame n is centered on n * STEP_MS of the episode, so prints of the same file line up.
 */
class SoundPrint(val bits: IntArray, private val state: ByteArray) {
    val size get() = bits.size

    fun heard(i: Int) = i in bits.indices && state[i] == HEARD
    fun quiet(i: Int) = i in bits.indices && state[i] == QUIET
    fun known(i: Int) = i in bits.indices && state[i] != MISSING
    fun heardCount(): Int = state.count { it == HEARD }

    fun slice(from: Int, to: Int) = SoundPrint(bits.copyOfRange(from, to), state.copyOfRange(from, to))

    /** This and what [other] heard where this has nothing: two sittings of the same episode. */
    fun filledFrom(other: SoundPrint): SoundPrint {
        val n = maxOf(size, other.size)
        val b = bits.copyOf(n)
        val s = state.copyOf(n)
        for (i in 0 until other.size) if (s[i] == MISSING && other.state[i] != MISSING) { b[i] = other.bits[i]; s[i] = other.state[i] }
        return SoundPrint(b, s)
    }

    internal fun states() = state

    companion object {
        const val STEP_MS = 64L
        const val MISSING: Byte = 0
        const val HEARD: Byte = 1
        const val QUIET: Byte = 2

        fun frameAt(ms: Long): Int = (ms / STEP_MS).toInt()
        fun framesIn(ms: Long): Int = (ms / STEP_MS).toInt()
        fun msAt(frame: Int): Long = frame * STEP_MS
    }
}

/** Collects frames [first] until [first] + [size] as they are heard. */
class SoundPrintBuilder(val first: Int, size: Int) {
    private val bits = IntArray(size.coerceAtLeast(0))
    private val state = ByteArray(size.coerceAtLeast(0))

    fun put(frame: Int, value: Int, quiet: Boolean) {
        val i = frame - first
        if (i !in bits.indices) return
        bits[i] = value
        state[i] = if (quiet) SoundPrint.QUIET else SoundPrint.HEARD
    }

    fun build() = SoundPrint(bits.copyOf(), state.copyOf())
}

/**
 * Turns decoded sound into [SoundPrint] frames, a buffer at a time. Not thread-safe: one worker
 * feeds it. A jump in time (a seek, a dropped buffer) starts it afresh; frames that would need
 * sound from both sides of the jump are left out.
 */
class SoundPrinter(private val onFrame: (frame: Int, bits: Int, quiet: Boolean) -> Unit) {
    private var rate = 0
    private var filter: Filter? = null
    private val window = FloatArray(FFT)
    private var written = 0L
    private var startUs = 0L
    private var rawCount = 0L
    private var nextFrame = 0
    private val history = Array(BACK) { FloatArray(BANDS) }
    private var framesSinceStart = 0
    private val re = FloatArray(FFT)
    private val im = FloatArray(FFT)
    private var bandEdges = IntArray(0)

    /** [mono]: samples in -1..1, the first of them at [positionUs] of the episode. */
    fun feed(mono: FloatArray, count: Int, sampleRate: Int, positionUs: Long) {
        if (sampleRate < 8_000 || count <= 0) return
        if (sampleRate != rate) {
            rate = sampleRate
            filter = Filter(sampleRate)
            bandEdges = edges(filter!!.outRate)
            restart(positionUs)
        } else if (kotlin.math.abs(positionUs - (startUs + rawCount * 1_000_000L / rate)) > JUMP_US) restart(positionUs)
        val f = filter ?: return
        for (i in 0 until count) {
            if (f.push(mono[i])) {
                window[(written % FFT).toInt()] = f.value()
                written++
                step(f)
            }
        }
        rawCount += count
    }

    fun reset() { rate = 0 }

    private fun restart(positionUs: Long) {
        filter?.clear()
        startUs = positionUs
        rawCount = 0L
        written = 0L
        framesSinceStart = 0
        // The first frame whose whole window comes after this point.
        nextFrame = (((positionUs / 1000.0) + FFT / 2 * 1000.0 / filter!!.outRate) / SoundPrint.STEP_MS).toInt() + 1
    }

    /** When the sample just written completes the window around the next frame, prints it. */
    private fun step(f: Filter) {
        val centre = ((nextFrame * SoundPrint.STEP_MS * 1000L - startUs) * f.outRate / 1_000_000.0 + f.delay).roundToLong()
        if (written < centre + FFT / 2) return
        val bands = history[framesSinceStart % BACK]
        val quiet = spectrum(bands)
        framesSinceStart++
        // A frame is compared with the one three steps back, so the first ones after a jump only fill in.
        if (framesSinceStart >= BACK) {
            val then = history[framesSinceStart % BACK]
            var bits = 0
            for (m in 0 until 32) {
                val now = bands[m] - bands[m + 1]
                val before = then[m] - then[m + 1]
                if (now > before) bits = bits or (1 shl m)
            }
            onFrame(nextFrame, bits, quiet)
        }
        nextFrame++
    }

    /** Fills [out] with the loudness of each band around now. True when it is as good as silent. */
    private fun spectrum(out: FloatArray): Boolean {
        val from = (written % FFT).toInt()
        var power = 0f
        for (i in 0 until FFT) {
            val v = window[(from + i) % FFT]
            power += v * v
            re[BIT_REVERSED[i]] = v * HANN[i]
        }
        im.fill(0f)
        fft(re, im)
        for (b in 0 until BANDS) {
            var e = 0f
            for (k in bandEdges[b] until bandEdges[b + 1]) e += re[k] * re[k] + im[k] * im[k]
            out[b] = e / (bandEdges[b + 1] - bandEdges[b])
        }
        return power / FFT < QUIET_POWER
    }

    /** Down to about 5.5 kHz: everything the bands need, and little to compute. */
    private class Filter(rate: Int) {
        private val every = (rate / 5512.5).roundToInt().coerceAtLeast(1)
        val outRate = rate.toDouble() / every
        private val taps = FloatArray(6 * every + 1)
        private val held = FloatArray(taps.size)
        private var at = 0
        private var phase = 0
        /** Samples the filter itself lags behind. */
        val delay = (taps.size / 2) / every.toDouble()

        init {
            val cutoff = 0.42 / every
            var sum = 0.0
            val mid = taps.size / 2
            for (i in taps.indices) {
                val x = i - mid
                val ideal = if (x == 0) 2 * cutoff else sin(2 * PI * cutoff * x) / (PI * x)
                val v = ideal * (0.5 + 0.5 * cos(PI * x / (mid + 1)))
                taps[i] = v.toFloat()
                sum += v
            }
            for (i in taps.indices) taps[i] = (taps[i] / sum).toFloat()
        }

        fun clear() { held.fill(0f); at = 0; phase = 0 }

        /** True when an output sample is due. */
        fun push(v: Float): Boolean {
            held[at] = v
            at = if (at + 1 == held.size) 0 else at + 1
            phase++
            if (phase < every) return false
            phase = 0
            return true
        }

        fun value(): Float {
            var sum = 0f
            var j = at
            for (t in taps) {
                sum += t * held[j]
                j = if (j + 1 == held.size) 0 else j + 1
            }
            return sum
        }
    }

    companion object {
        private const val FFT = 2048
        private const val BANDS = 33
        /** Frames held: now, and the ones back to the one it is compared with. */
        private const val BACK = 4
        private const val JUMP_US = 40_000L
        /** About -54 dB. */
        private const val QUIET_POWER = 4e-6f

        private val HANN = FloatArray(FFT) { (0.5 - 0.5 * cos(2 * PI * it / FFT)).toFloat() }
        private val BIT_REVERSED = IntArray(FFT) { Integer.reverse(it) ushr (32 - 11) }
        private val COS = FloatArray(FFT / 2) { cos(-2 * PI * it / FFT).toFloat() }
        private val SIN = FloatArray(FFT / 2) { sin(-2 * PI * it / FFT).toFloat() }

        private fun edges(outRate: Double) = IntArray(BANDS + 1) {
            (300.0 * (2000.0 / 300.0).pow(it / BANDS.toDouble()) * FFT / outRate).roundToInt()
        }

        /** In place; [re] already in bit-reversed order. */
        private fun fft(re: FloatArray, im: FloatArray) {
            var half = 1
            while (half < FFT) {
                val jump = FFT / (half * 2)
                var start = 0
                while (start < FFT) {
                    var t = 0
                    for (i in start until start + half) {
                        val j = i + half
                        val xr = re[j] * COS[t] - im[j] * SIN[t]
                        val xi = re[j] * SIN[t] + im[j] * COS[t]
                        re[j] = re[i] - xr
                        im[j] = im[i] - xi
                        re[i] += xr
                        im[i] += xi
                        t += jump
                    }
                    start += half * 2
                }
                half *= 2
            }
        }
    }
}
