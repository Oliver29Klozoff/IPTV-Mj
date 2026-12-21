package com.iptvapp.ui.player

/**
 * When the player reconnects on its own because the device moved to another network (Wi-Fi to
 * mobile, Wi-Fi back after sleep). Only a real change, and only while the player is on screen with
 * a player open: out of sight it has been released, and the next onStart opens a fresh one.
 */
object NetworkReconnect {
    fun shouldReconnect(previous: Any?, current: Any, playerOpen: Boolean, inSight: Boolean): Boolean =
        previous != null && previous != current && playerOpen && inSight
}
