package com.iptvapp.ui.player

/**
 * Spots a picture that has stopped while the player still says it's playing.
 *
 * A provider's stream can jump in time (its clock goes back), and the picture then waits for the
 * sound to catch up. The player stays READY and playing, so neither an error nor the buffering
 * watchdog fires, and stream stats still look healthy. Seen on the Shield 2026-12-04: a 25 s jump
 * back in the audio froze the picture for 17 s.
 *
 * Fed once a second with the video renderer's frame count. Says so once the count has stood still
 * for [frozenMs] after moving at a normal frame rate ([minFramesPerSec] or more): a radio channel
 * with one still picture never moved that fast, so it is left alone.
 */
class FrozenPictureDetector(
    private val frozenMs: Long = FROZEN_MS,
    private val minFramesPerSec: Int = MIN_FRAMES_PER_SEC,
) {
    private var lastFrames = -1
    private var lastAtMs = 0L
    private var stillSinceMs = 0L
    /** When the count last moved at a normal frame rate; -1 when it hasn't since the last reset. */
    private var lastFastAtMs = -1L

    /** Forget everything: paused, no picture, a reconnect under way or a seek. */
    fun reset() {
        lastFrames = -1
        lastFastAtMs = -1L
    }

    /** How long the count has stood still. */
    fun standing(nowMs: Long): Long = if (lastFrames < 0) 0L else nowMs - stillSinceMs

    /** [frames] rendered so far at [nowMs]. True when the picture is frozen (then starts over). */
    fun onSample(frames: Int, nowMs: Long): Boolean {
        if (lastFrames < 0 || frames < lastFrames) {
            // First look, or a new decoder counting from zero again.
            lastFrames = frames
            lastAtMs = nowMs
            stillSinceMs = nowMs
            lastFastAtMs = -1L
            return false
        }
        if (frames != lastFrames) {
            val secs = ((nowMs - lastAtMs).coerceAtLeast(1L)) / 1000.0
            if ((frames - lastFrames) / secs >= minFramesPerSec) lastFastAtMs = nowMs
            lastFrames = frames
            lastAtMs = nowMs
            stillSinceMs = nowMs
            return false
        }
        // Moving at a normal rate up to a moment before it stopped: the last sample may hold only
        // the few frames shown before the freeze, so one slow sample doesn't count against it.
        val wasMoving = lastFastAtMs >= 0 && stillSinceMs - lastFastAtMs <= FAST_GRACE_MS
        if (wasMoving && nowMs - stillSinceMs >= frozenMs) {
            reset()
            return true
        }
        return false
    }

    companion object {
        const val FROZEN_MS = 5_000L
        const val MIN_FRAMES_PER_SEC = 10
        /** A moving picture may show a slow sample this long before it stops. */
        private const val FAST_GRACE_MS = 2_500L
    }
}
