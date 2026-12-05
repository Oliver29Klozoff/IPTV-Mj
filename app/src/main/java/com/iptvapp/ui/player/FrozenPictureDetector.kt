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
    private var wasMoving = false

    /** Forget everything: paused, no picture, a reconnect under way or a seek. */
    fun reset() {
        lastFrames = -1
        wasMoving = false
    }

    /** [frames] rendered so far at [nowMs]. True when the picture is frozen (then starts over). */
    fun onSample(frames: Int, nowMs: Long): Boolean {
        if (lastFrames < 0 || frames < lastFrames) {
            // First look, or a new decoder counting from zero again.
            lastFrames = frames
            lastAtMs = nowMs
            stillSinceMs = nowMs
            wasMoving = false
            return false
        }
        if (frames != lastFrames) {
            val secs = ((nowMs - lastAtMs).coerceAtLeast(1L)) / 1000.0
            wasMoving = (frames - lastFrames) / secs >= minFramesPerSec
            lastFrames = frames
            lastAtMs = nowMs
            stillSinceMs = nowMs
            return false
        }
        if (wasMoving && nowMs - stillSinceMs >= frozenMs) {
            reset()
            return true
        }
        return false
    }

    companion object {
        const val FROZEN_MS = 5_000L
        const val MIN_FRAMES_PER_SEC = 10
    }
}
