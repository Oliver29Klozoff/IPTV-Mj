package com.iptvapp.episode

/** Frames [from] until [to] of one print are the same sound as frames [from] + [shift] until [to] + [shift] of the other. */
data class Stretch(val from: Int, val to: Int, val shift: Int, val score: Float, val error: Float) {
    val frames get() = to - from
}

/** Finds the sound two prints share. Pure arithmetic, meant for a background thread. */
object ThemeFinder {
    /** Bits out of 32 that differ: unrelated sound is about 16, the same recording well under 9. */
    const val SAME_BITS = 10.5f

    /** A share of the bits this large means it is something else. */
    const val DIFFERENT = 0.42f
    const val SAME = 0.30f

    private const val COARSE = 4
    /** How much disagreement (about 2 s) ends a stretch. */
    private const val DROP = 170f
    private const val GAP_COST = 1.5f

    /** Every stretch of at least [minFrames] that [a] and [b] share, best first. */
    fun shared(a: SoundPrint, b: SoundPrint, minFrames: Int): List<Stretch> {
        val found = ArrayList<Stretch>()
        val enough = minFrames * 2.5f
        for (shift in minFrames - a.size..b.size - minFrames) {
            // One frame in four first: nearly every shift is ruled out by that.
            val rough = best(a, b, shift, COARSE) ?: continue
            if (rough.score * COARSE < enough * 0.6f) continue
            val fine = best(a, b, shift, 1) ?: continue
            if (fine.frames >= minFrames && fine.score >= enough && fine.error <= SAME) found += fine
        }
        found.sortByDescending { it.score }
        // The neighboring shifts of a match look like it too.
        val kept = ArrayList<Stretch>()
        for (s in found) if (kept.none { kotlin.math.abs(it.shift - s.shift) <= 8 && it.from < s.to && s.from < it.to }) kept += s
        return kept
    }

    /** The best stretch with [a] moved by [shift]: grows while it agrees, ends after about 2 s that doesn't. */
    private fun best(a: SoundPrint, b: SoundPrint, shift: Int, every: Int): Stretch? {
        var top: Stretch? = null
        var start = -1
        var begun = 0
        var score = 0f
        var high = 0f
        var highEnd = 0
        var differing = 0
        var compared = 0
        var differingAtHigh = 0
        var comparedAtHigh = 0
        val drop = DROP / every
        fun close() {
            if (start >= 0 && high > (top?.score ?: 0f) && comparedAtHigh > 0) {
                top = Stretch(start, highEnd, shift, high, differingAtHigh / (32f * comparedAtHigh))
            }
            start = -1
        }
        var i = maxOf(0, -shift)
        val end = minOf(a.size, b.size - shift)
        while (i < end) {
            if (a.heard(i) && b.heard(i + shift)) {
                val d = Integer.bitCount(a.bits[i] xor b.bits[i + shift])
                val gain = SAME_BITS - d
                if (start < 0) {
                    if (gain > 0) { start = i; begun = i; highEnd = i; score = 0f; high = 0f; differing = 0; compared = 0 }
                }
                if (start >= 0) {
                    score += gain
                    differing += d
                    compared++
                    if (score > high) { high = score; highEnd = i + every; differingAtHigh = differing; comparedAtHigh = compared }
                }
            } else if (start >= 0) score -= GAP_COST
            if (start >= 0 && (score < 0f || score < high - drop)) {
                // What follows the high point may hold another one.
                val again = highEnd
                close()
                i = minOf(i, maxOf(again, begun + every)) - every
            }
            i += every
        }
        close()
        return top?.let { if (it.to > end) it.copy(to = end) else it }
    }

    /** The share of differing bits of frames [from] until [to], and how many could be compared. */
    fun error(a: SoundPrint, b: SoundPrint, from: Int, to: Int, shift: Int): Pair<Float, Int> {
        var d = 0
        var n = 0
        for (i in from until to) if (a.heard(i) && b.heard(i + shift)) { d += Integer.bitCount(a.bits[i] xor b.bits[i + shift]); n++ }
        return (if (n == 0) 0f else d / (32f * n)) to n
    }
}
