package com.iptvapp.util

/**
 * Whether an automatic backup switch may move playback onto another provider account.
 *
 * Recordings come first. On an account this device is recording on, the switch needs a spare
 * connection the panel confirms; when that can't be confirmed, playback stays where it is rather
 * than risk cutting the recording. An account at its limit (another device holds it) is skipped
 * too, since the switch could only fail. Recordings are never moved or stopped here.
 */
object BackupCapacity {
    /**
     * [target] and [from] are server indexes (-1 primary). [recordingsOnTarget] are this device's
     * recordings running on [target] now; [playerOnTarget] is the full player (or PiP) already there. [maxConnections], [activeConnections] and [accountActive]
     * come from AccountLimits, null when unknown.
     */
    fun allows(
        target: Int,
        from: Int,
        recordingsOnTarget: Int,
        maxConnections: Int?,
        activeConnections: Int?,
        accountActive: Boolean?,
        playerOnTarget: Boolean = false,
    ): Boolean {
        // Same account: the player's own connection closes before the new copy opens, and the
        // panel may still be counting it.
        val own = if (target == from) 1 else 0
        if (own == 1 && recordingsOnTarget == 0) return true
        val local = recordingsOnTarget + if (own == 0 && playerOnTarget) 1 else 0
        if (local > 0) {
            if (accountActive != true || maxConnections == null || activeConnections == null || maxConnections <= 0) return false
            return maxConnections - maxOf(activeConnections - own, local) >= 1
        }
        if (maxConnections != null && activeConnections != null && maxConnections > 0) {
            return activeConnections < maxConnections
        }
        // Not recording there and the panel did not say: the switch behaves as before.
        return true
    }
}
