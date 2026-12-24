package com.iptvapp.util

/**
 * Whether stalling is this source's own, or everything's at once.
 *
 * On a slow evening every channel stalls. Held against each of them, that would spoil the record of
 * good sources, and moving to another copy would only stall there. So a stall doesn't count when
 * another provider's channel kept stalling in the last few minutes too (the line), or two other
 * channels of the same provider did (the provider). Only one source plays at a time, so one after
 * the other is all there is to go by: a single stall elsewhere may be chance and says nothing, and
 * a source that goes on stalling is counted again once those minutes are over. Kept in memory only.
 */
class LineTrouble(private val windowMs: Long = 3 * 60_000L) {
    private class Stall(val server: Int, val stream: Int, val atMs: Long)
    private val stalls = ArrayDeque<Stall>()

    enum class Where { SOURCE, PROVIDER, LINE }

    /** The source ([server], [stream]) stalled. Says where the trouble is, going by the others. */
    fun stalled(server: Int, stream: Int, nowMs: Long): Where {
        stalls.addLast(Stall(server, stream, nowMs))
        while (stalls.isNotEmpty() && (nowMs - stalls.first().atMs > windowMs || stalls.size > MOST)) stalls.removeFirst()
        return where(server, stream)
    }

    private fun where(server: Int, stream: Int): Where = when {
        stalls.count { it.server != server } >= 2 -> Where.LINE
        stalls.filter { it.stream != stream }.distinctBy { it.stream }.size >= 2 -> Where.PROVIDER
        else -> Where.SOURCE
    }

    /** Something has been playing without a stall for a while: whatever was wrong is over. */
    fun playsWell() = stalls.clear()

    companion object {
        private const val MOST = 50
        /** This long without a stall is playing well. */
        const val WELL_MS = 90_000L
        /** One for all of MKTV: the line is the same for every screen. */
        val shared = LineTrouble()
    }
}
