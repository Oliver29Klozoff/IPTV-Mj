package com.iptvapp.episode

/**
 * Follows an episode as it plays and says when a known theme is on, and until when. It answers
 * only after about 5 s that clearly match one place in one theme, and takes it back if the episode
 * then goes its own way (a shorter cut).
 */
class ThemeListener(
    themes: List<Theme>,
    private val onFound: (startFrame: Int, endFrame: Int) -> Unit,
    private val onLost: () -> Unit,
) {
    private val themes = themes.filter { it.proven && it.print.size >= WINDOW }
    private val bits = IntArray(WINDOW)
    private val quiet = BooleanArray(WINDOW)
    private var last = Int.MIN_VALUE
    private var run = 0

    private var locked: SoundPrint? = null
    private var start = 0
    private var doubts = 0
    /** It turned out to be another cut here: nothing more is said about this episode. */
    private var over = false

    val listening get() = themes.isNotEmpty() && !over

    fun onFrame(frame: Int, value: Int, isQuiet: Boolean) {
        if (!listening) return
        run = if (frame == last + 1) run + 1 else 1
        last = frame
        bits[frame.mod(WINDOW)] = value
        quiet[frame.mod(WINDOW)] = isQuiet
        if (frame % EVERY != 0) return
        val theme = locked
        if (theme == null) { if (run >= WINDOW) search(frame) } else check(theme, frame)
    }

    private fun search(frame: Int) {
        var best = Float.MAX_VALUE
        var second = Float.MAX_VALUE
        var bestTheme: SoundPrint? = null
        var bestAt = 0
        for (t in themes) {
            val p = t.print
            for (at in WINDOW - 1 until p.size) {
                val e = error(p, at, frame, WINDOW, MIN_COMPARED)
                if (e < best) {
                    if (bestTheme !== p || at - bestAt > NEAR) second = best
                    best = e; bestTheme = p; bestAt = at
                } else if (e < second && (bestTheme !== p || at - bestAt > NEAR)) second = e
            }
        }
        val found = bestTheme ?: return
        if (best > SURE || second < best + CLEARLY) return
        locked = found
        start = frame - bestAt
        doubts = 0
        onFound(start, start + found.size)
    }

    private fun check(theme: SoundPrint, frame: Int) {
        val at = frame - start
        if (at !in 0 until theme.size || run < CHECK_WINDOW || at < CHECK_WINDOW) return
        val e = error(theme, at, frame, CHECK_WINDOW, CHECK_WINDOW / 2)
        if (e == Float.MAX_VALUE) return
        doubts = if (e > ThemeFinder.DIFFERENT) doubts + 1 else 0
        if (doubts >= 2) { over = true; locked = null; onLost() }
    }

    /** The share of bits that differ over the last [n] frames, with the newest at [at] in [p]. */
    private fun error(p: SoundPrint, at: Int, frame: Int, n: Int, min: Int): Float {
        var d = 0
        var compared = 0
        for (k in 0 until n) {
            val i = (frame - k).mod(WINDOW)
            if (quiet[i] || !p.heard(at - k)) continue
            d += Integer.bitCount(bits[i] xor p.bits[at - k])
            compared++
        }
        return if (compared < min) Float.MAX_VALUE else d / (32f * compared)
    }

    companion object {
        /** About 5 s. */
        const val WINDOW = 80
        private const val MIN_COMPARED = 60
        private const val EVERY = 4
        private const val NEAR = 6
        /** At most this share of bits may differ... */
        private const val SURE = 0.25f
        /** ...and every other place must be this much worse. */
        private const val CLEARLY = 0.06f
        private const val CHECK_WINDOW = 32
    }
}
