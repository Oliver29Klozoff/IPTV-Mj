package com.iptvapp.ui.player

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Pure policy: Automatic never opens a speculative provider connection. */
object TurboTune {
    /** A resolver may swallow cancellation; never commit its late result to the player. */
    suspend fun <T> resolveLatest(resolve: suspend () -> T): T {
        val result = resolve()
        currentCoroutineContext().ensureActive()
        return result
    }
    const val OFF = "off"
    const val AUTOMATIC = "automatic"
    const val PERFORMANCE = "performance"

    fun debounceMs(mode: String, configured: Int): Long =
        if (mode == OFF) configured.coerceAtLeast(0).toLong()
        else maxOf(configured, 100).toLong()

    /** Presses closer together than this are going through channels, not each a choice. A held button repeats sooner. */
    const val QUIET_MS = 600L

    fun allowMediaPreload(mode: String, lowMemory: Boolean, pressure: Boolean): Boolean =
        mode == PERFORMANCE && !lowMemory && !pressure

    fun startupBufferMs(mode: String, original: Int, protectedProfile: Boolean): Int =
        if (mode == OFF || protectedProfile) original else minOf(original, 500)
}

/**
 * Tells one press from going through channels. A press on its own starts its channel at once.
 * Pressed again and again, each press waits for the next one ([TurboTune.debounceMs]) and only the
 * one that settles is opened. Off keeps the wait before every one, as Channel Change Speed says.
 */
class Surfing(private val clock: () -> Long) {
    private var pressedAtMs: Long? = null
    private var gapMs = Long.MAX_VALUE
    /** Channels chosen since the one that is on was opened. */
    var chosen = 0
        private set
    /** How long the channel that is on was left alone before another was chosen. */
    private var stayedMs = Long.MAX_VALUE

    fun press() {
        val now = clock()
        gapMs = pressedAtMs?.let { now - it } ?: Long.MAX_VALUE
        if (chosen == 0) stayedMs = gapMs
        pressedAtMs = now
        chosen++
    }

    fun waitMs(mode: String, configured: Int): Long =
        if (mode != TurboTune.OFF && gapMs >= TurboTune.QUIET_MS) 0L else TurboTune.debounceMs(mode, configured)

    /** The channel that was on was only passed: LAST goes back to the one before it, as when it was never opened. */
    fun onlyPassed(mode: String, configured: Int): Boolean = mode != TurboTune.OFF && stayedMs < TurboTune.debounceMs(mode, configured)

    /** The chosen channel is being opened. */
    fun open() { chosen = 0; stayedMs = Long.MAX_VALUE }
}
