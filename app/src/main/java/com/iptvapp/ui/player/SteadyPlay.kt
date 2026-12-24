package com.iptvapp.ui.player

/**
 * Whether trouble with a stream is new, or the same trouble going on.
 *
 * Attempts used to start over the moment a stream opened. One that opens and breaks straight away
 * (a damaged spot in a movie, a channel the provider keeps cutting off) then never ran out of
 * them, and MKTV reconnected to it for ever. Now they start over once it has really played for
 * [steadyMs] since it last broke. Time spent loading doesn't count. Call on the main thread, with
 * a clock that only goes forward.
 */
class SteadyPlay(private val steadyMs: Long = STEADY_MS) {
    private var playedMs = 0L
    private var sinceMs = -1L

    /** The stream is open and has something to play. */
    fun onReady(nowMs: Long) {
        if (sinceMs < 0) sinceMs = nowMs
    }

    /** It is loading, ended or stopped. */
    fun onNotReady(nowMs: Long) {
        if (sinceMs >= 0) playedMs += nowMs - sinceMs
        sinceMs = -1L
    }

    /** It has played steadily since it last broke: told while it isn't playing just now. */
    fun wasSteady(): Boolean = playedMs >= steadyMs

    /** It broke. True when it had been playing steadily: new trouble, so its attempts start over. */
    fun onTrouble(nowMs: Long): Boolean {
        onNotReady(nowMs)
        return (playedMs >= steadyMs).also { playedMs = 0L }
    }

    /** Another stream, or the person asked again. */
    fun reset() {
        playedMs = 0L
        sinceMs = -1L
    }

    companion object {
        const val STEADY_MS = 10_000L
    }
}
