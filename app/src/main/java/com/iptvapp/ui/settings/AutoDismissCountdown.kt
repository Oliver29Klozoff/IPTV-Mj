package com.iptvapp.ui.settings

/**
 * Counts a popup down one second per [tick] and closes it at zero. It has no timer of its own: the
 * caller posts the ticks (a main-thread Handler), so the logic is testable without one.
 */
class AutoDismissCountdown(
    val seconds: Int = DEFAULT_SECONDS,
    private val onTick: (remaining: Int) -> Unit,
    private val onDone: () -> Unit,
) {
    var remaining: Int = seconds
        private set
    var active: Boolean = true
        private set

    /** One second passed. Returns true while another tick should be scheduled. */
    fun tick(): Boolean {
        if (!active) return false
        remaining--
        if (remaining <= 0) {
            active = false
            onDone()
            return false
        }
        onTick(remaining)
        return true
    }

    /** Closed by hand, or someone started reading: no more ticks, no auto-close. */
    fun cancel() {
        active = false
    }

    companion object {
        const val DEFAULT_SECONDS = 15
        fun label(base: String, remaining: Int): String = "$base ($remaining)"
    }
}
