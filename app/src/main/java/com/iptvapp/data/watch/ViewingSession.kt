package com.iptvapp.data.watch

/**
 * Turns what the player did into the place worth saving, or nothing.
 *
 * A place counts once it has really been watched for a moment ([SETTLE_MS]). A stream that never
 * played, a quick look that ends at once, or a jump nobody watched leaves the saved place alone;
 * the last place that was watched is saved instead. Plain numbers, so it can be tested.
 */
class ViewingSession(
    /** Where playback was asked to start. Starting somewhere earlier instead isn't the viewer's doing. */
    startAtMs: Long = 0L,
) {
    private var playing = false
    private var sinceMs = 0L
    private var lastPosition = startAtMs
    private var watchedHereMs = 0L
    private var needMs = SETTLE_MS
    private var settled: Long? = null
    private var watchedInAllMs = 0L
    private var finishedAt: Long? = null

    /** The viewer asked to start over: the picture playing at all is enough. */
    fun startedOver() {
        // What was playing behind the question doesn't count for the restart.
        playing = false
        watchedHereMs = 0L
        needMs = STARTED_OVER_MS
        settled = null
        lastPosition = -1L
    }

    /** Playback started or stopped (pause, buffering, end) at [positionMs]. */
    fun onPlaying(isPlaying: Boolean, positionMs: Long, nowMs: Long) {
        if (isPlaying) {
            // Somewhere else without anyone seeking: a reload that lost its place.
            if (lastPosition >= 0L && positionMs + LOST_PLACE_MS < lastPosition && needMs != STARTED_OVER_MS) moved(LOST_PLACE_SETTLE_MS)
            if (!playing) { playing = true; sinceMs = nowMs }
        } else count(positionMs, nowMs)
        lastPosition = positionMs
    }

    /** The viewer moved from [fromMs] to [toMs]. */
    fun onSeek(fromMs: Long, toMs: Long, nowMs: Long) {
        val wasPlaying = playing
        count(fromMs, nowMs)
        moved(if (needMs == STARTED_OVER_MS && settled == null && toMs < STARTED_OVER_NEAR_MS) STARTED_OVER_MS else SETTLE_MS)
        lastPosition = toMs
        if (wasPlaying) { playing = true; sinceMs = nowMs }
    }

    /**
     * The viewer went on to the next episode from the end credits of this one ([durationMs] long):
     * it has been watched, though the credits hadn't run out. Not after a mere look at it.
     */
    fun finishedAtCredits(durationMs: Long, positionMs: Long, nowMs: Long) {
        placeToSave(positionMs, nowMs)
        if (watchedInAllMs >= SETTLE_MS) finishedAt = durationMs
    }

    private fun moved(need: Long) { watchedHereMs = 0L; needMs = need; finishedAt = null }

    private fun count(positionMs: Long, nowMs: Long) {
        if (playing) (nowMs - sinceMs).coerceAtLeast(0L).let { watchedHereMs += it; watchedInAllMs += it }
        playing = false
        if (watchedHereMs >= needMs) { settled = positionMs; needMs = 0L }
    }

    /** The place to save now, or null when nothing was watched long enough to change it. */
    fun placeToSave(positionMs: Long, nowMs: Long): Long? {
        val wasPlaying = playing
        count(positionMs, nowMs)
        if (wasPlaying) { playing = true; sinceMs = nowMs }
        return finishedAt ?: settled
    }

    /**
     * It ran out at [positionMs]. After really watching some of it, that is where you got to,
     * skipped there or not. A stream that ends right after it opened says nothing.
     */
    fun onEnded(positionMs: Long, nowMs: Long) {
        count(positionMs, nowMs)
        if (watchedInAllMs >= SETTLE_MS) { settled = positionMs; needMs = 0L }
        lastPosition = positionMs
    }

    companion object {
        const val SETTLE_MS = 10_000L
        const val STARTED_OVER_MS = 1_000L
        const val STARTED_OVER_NEAR_MS = 60_000L
        const val LOST_PLACE_MS = 60_000L
        const val LOST_PLACE_SETTLE_MS = 60_000L
    }
}
