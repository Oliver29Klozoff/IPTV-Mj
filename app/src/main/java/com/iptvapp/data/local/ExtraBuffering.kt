package com.iptvapp.data.local

/**
 * Extra buffering as three choices (v8.59): Auto, On and Off.
 *
 * Before v8.59 this was one boolean (`extra_buffering_enabled`, default on), and the player wrote
 * it back to on after three stalls in two minutes, so an explicit Off did not survive a bad
 * evening. Now:
 * - **On / Off** are the person's choice and nothing else ever writes them.
 * - **Auto** stays off until channels keep stalling, then buffers more for the rest of this
 *   session only ([sessionBoost], kept in memory). The saved choice is never rewritten.
 *
 * Upgrades keep what people had: a saved true is On, a saved false is Off, and no saved value is
 * On (the old default). New installs therefore also start on On, the same as before.
 * The boolean is still written alongside the new key so an older backup reader or an older MKTV
 * on another device reads a sensible value.
 */
object ExtraBuffering {
    const val AUTO = "auto"
    const val ON = "on"
    const val OFF = "off"

    /** Stalls within [STALL_WINDOW_MS] that make Auto buffer more for the session (the pre-v8.59 rule). */
    const val STALLS_FOR_BOOST = 3
    const val STALL_WINDOW_MS = 120_000L

    /** Auto's temporary boost for this process. Never saved. */
    @Volatile var sessionBoost: Boolean = false

    /** The saved choice from the new key, else the pre-v8.59 boolean, else the old default (On). */
    fun resolve(mode: String?, legacyEnabled: Boolean?): String = when (mode) {
        AUTO, ON, OFF -> mode
        else -> if (legacyEnabled == false) OFF else ON
    }

    /** Whether the next player builds with the bigger buffer. */
    fun effective(mode: String, boost: Boolean = sessionBoost): Boolean =
        mode == ON || (mode == AUTO && boost)

    /** What the pre-v8.59 boolean should read for this choice (Auto reads as the old default, on). */
    fun legacyFor(mode: String): Boolean = mode != OFF

    /** A backup (or setup) value: the new string when present, else the old boolean, else null for "not in the file". */
    fun fromBackup(mode: String?, legacyEnabled: Boolean?): String? = when {
        mode in setOf(AUTO, ON, OFF) -> mode
        legacyEnabled != null -> if (legacyEnabled) ON else OFF
        else -> null
    }

    fun label(mode: String) = when (mode) { AUTO -> "Auto"; OFF -> "Off"; else -> "On" }

    /**
     * Records a stall at [nowMs] in [recent] (pruned to the window). Returns true when Auto should
     * start its session boost now. On and Off never boost, and a boost happens once per session.
     */
    fun shouldBoost(mode: String, recent: MutableList<Long>, nowMs: Long): Boolean {
        if (mode != AUTO || sessionBoost) return false
        recent.add(nowMs)
        recent.removeAll { nowMs - it > STALL_WINDOW_MS }
        return recent.size >= STALLS_FOR_BOOST
    }
}
