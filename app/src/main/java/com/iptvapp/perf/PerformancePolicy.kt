package com.iptvapp.perf

import java.util.ArrayDeque

/** How much optional work MKTV may do right now. Playback, recordings and user actions are never optional. */
enum class PerfLevel { NORMAL, REDUCED, CONSTRAINED }

/**
 * The Smart Performance Engine's decision, as plain state and a clock so it can be tested without a
 * device. Signals come in from [AdaptivePerformance]: memory warnings, thermal status, genuine
 * rebuffers and the tune/seek events that must not count as rebuffers.
 *
 * - **Entry** is immediate: the strongest signal sets the level at once.
 * - **Recovery** uses looser thresholds than entry, needs [RECOVERY_HOLD_MS] of calm and
 *   [COOLDOWN_MS] since the last change, and goes down one level at a time, so repeated or
 *   flickering signals cannot switch the level back and forth and recovery never comes in a burst.
 * - A memory warning has no all-clear from Android, so it holds for [MEMORY_HOLD_MS].
 *
 * Nothing here polls. [nextCheckInMs] says when a pending recovery could next happen, so the
 * caller can schedule one re-evaluation.
 */
class PerformancePolicy(
    private val clock: () -> Long,
    lowRamDevice: Boolean = false,
) {
    companion object {
        const val STALL_WINDOW_MS = 120_000L
        /** Rebuffers this soon after a tune or seek are the tune itself, not a struggling device. */
        const val STALL_SETTLE_MS = 10_000L
        const val MEMORY_HOLD_MS = 120_000L
        const val RECOVERY_HOLD_MS = 60_000L
        const val COOLDOWN_MS = 30_000L

        // android.content.ComponentCallbacks2 levels (kept as numbers so this stays plain Kotlin).
        const val TRIM_RUNNING_LOW = 10
        const val TRIM_RUNNING_CRITICAL = 15
        const val TRIM_COMPLETE = 80

        // android.os.PowerManager thermal statuses.
        const val THERMAL_LIGHT = 1
        const val THERMAL_MODERATE = 2
        const val THERMAL_SEVERE = 3
    }

    // A low-RAM device (Fire TV Stick, many car boxes) reacts to fewer rebuffers.
    private val stallsReduced = if (lowRamDevice) 2 else 3
    private val stallsConstrained = if (lowRamDevice) 4 else 6
    private val stallsHoldReduced = if (lowRamDevice) 1 else 2
    private val stallsHoldConstrained = if (lowRamDevice) 3 else 4

    var level: PerfLevel = PerfLevel.NORMAL
        private set
    var transitions = 0
        private set

    private var memory = PerfLevel.NORMAL
    private var memoryAt: Long? = null
    private var thermal = 0
    private val stalls = ArrayDeque<Long>()
    private var settledAfter = Long.MIN_VALUE
    private var calmSince: Long? = null
    private var changedAt = 0L

    /**
     * A memory warning while MKTV is in the foreground. Background levels (UI hidden and above,
     * except COMPLETE) mean nothing is on screen, so they are ignored. Returns true when it counted.
     */
    fun onMemoryTrim(trimLevel: Int): Boolean {
        val signal = when {
            trimLevel == TRIM_COMPLETE || trimLevel == TRIM_RUNNING_CRITICAL -> PerfLevel.CONSTRAINED
            trimLevel == TRIM_RUNNING_LOW -> PerfLevel.REDUCED
            else -> return false
        }
        val now = clock()
        // A weaker warning inside the hold does not soften a stronger one.
        memory = if (memoryHeld(now)) maxOf(memory, signal) else signal
        memoryAt = now
        return true
    }

    fun onThermal(status: Int) { thermal = status }

    /** A channel change, new title or reconnect began: the next rebuffers are the tune itself. */
    fun onTune() { settledAfter = clock() + STALL_SETTLE_MS }

    /** A seek or skip: the rebuffer that follows is expected. */
    fun onSeek() = onTune()

    /** A rebuffer after playback had started. Returns true when it counted as a genuine stall. */
    fun onStall(): Boolean {
        val now = clock()
        if (now < settledAfter) return false
        stalls.addLast(now)
        prune(now)
        return true
    }

    /** Applies the signals. Returns the level, which is also [level]. */
    fun evaluate(): PerfLevel {
        val now = clock()
        prune(now)
        val entry = maxOf(memoryLevel(now), thermalEntry(), stallLevel(stallsReduced, stallsConstrained))
        val hold = maxOf(memoryLevel(now), thermalHold(), stallLevel(stallsHoldReduced, stallsHoldConstrained))
        when {
            entry > level -> change(entry, now)
            hold < level -> {
                val since = calmSince ?: now.also { calmSince = it }
                if (now - since >= RECOVERY_HOLD_MS && now - changedAt >= COOLDOWN_MS) {
                    change(PerfLevel.entries[level.ordinal - 1], now)
                    // The next step down needs its own calm stretch.
                    if (hold < level) calmSince = now
                }
            }
            else -> calmSince = null
        }
        return level
    }

    /** Milliseconds until [evaluate] could change something without a new signal, or null for never. */
    fun nextCheckInMs(): Long? {
        if (level == PerfLevel.NORMAL) return null
        val now = clock()
        val candidates = mutableListOf<Long>()
        calmSince?.let { candidates += maxOf(it + RECOVERY_HOLD_MS, changedAt + COOLDOWN_MS) - now }
        memoryAt?.let { if (memory != PerfLevel.NORMAL && memoryHeld(now)) candidates += it + MEMORY_HOLD_MS - now }
        stalls.peekFirst()?.let { candidates += it + STALL_WINDOW_MS - now }
        // Held only by thermal status: its listener calls back when that changes, so no timer.
        return candidates.minOrNull()?.coerceAtLeast(1_000L)
    }

    private fun change(to: PerfLevel, now: Long) {
        level = to
        changedAt = now
        calmSince = null
        transitions++
    }

    private fun memoryHeld(now: Long) = memoryAt?.let { now - it < MEMORY_HOLD_MS } == true

    private fun memoryLevel(now: Long) = if (memoryHeld(now)) memory else PerfLevel.NORMAL

    private fun thermalEntry() = when {
        thermal >= THERMAL_SEVERE -> PerfLevel.CONSTRAINED
        thermal >= THERMAL_MODERATE -> PerfLevel.REDUCED
        else -> PerfLevel.NORMAL
    }

    // Leaving needs the device one step cooler than entering did.
    private fun thermalHold() = when {
        thermal >= THERMAL_MODERATE -> PerfLevel.CONSTRAINED
        thermal >= THERMAL_LIGHT -> PerfLevel.REDUCED
        else -> PerfLevel.NORMAL
    }.let { minOf(it, level) }

    private fun stallLevel(reduced: Int, constrained: Int) = when {
        stalls.size >= constrained -> PerfLevel.CONSTRAINED
        stalls.size >= reduced -> PerfLevel.REDUCED
        else -> PerfLevel.NORMAL
    }

    private fun prune(now: Long) {
        while (stalls.isNotEmpty() && now - stalls.peekFirst() > STALL_WINDOW_MS) stalls.removeFirst()
    }
}
