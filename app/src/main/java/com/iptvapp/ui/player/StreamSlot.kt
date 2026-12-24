package com.iptvapp.ui.player

import android.os.SystemClock
import androidx.media3.common.Player
import java.util.WeakHashMap

/**
 * Whether a stream was let go of a moment ago, by any of MKTV's players.
 *
 * A provider that allows one stream goes on counting the old one for about a second after it closes,
 * and refuses the new one meanwhile. Home waited [SETTLE_MS] before it opened the full screen
 * player, every time: also with nothing playing, and before starting work the wait had nothing to
 * do with. The player opens at once now and waits here for what is left of it. Main thread only.
 */
object StreamSlot {
    const val SETTLE_MS = 1_200L
    /** Something else that stays open (multi view in a corner) isn't waited for longer than this. */
    const val LONGEST_MS = 2_500L

    /** A full screen player takes no longer than this to appear: until then it isn't opened a second time. */
    const val OPENS_WITHIN_MS = 3_000L

    private val open = WeakHashMap<Player, Unit>()
    /** Those that have had a picture (or sound) from it: a refused one is only trying. */
    private val playing = WeakHashMap<Player, Unit>()
    private var letGoAtMs: Long? = null

    /** Called when a player starts playing, or lets go of what it played (see Takeover). */
    var onPlaying: (() -> Unit)? = null

    fun playing(): List<Player> = playing.keys.filter { it.playbackState != Player.STATE_IDLE }

    /** Every player that opens provider streams says so once, when it is made. */
    fun watch(player: Player) = player.addListener(object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            if (state != Player.STATE_IDLE) open[player] = Unit else letGo(player)
            if (state == Player.STATE_READY && playing.put(player, Unit) == null) onPlaying?.invoke()
        }
    })

    /**
     * [player] closes its stream now, if it had one. Whoever releases it says so (it doesn't tell).
     * [readForIt]: the rewind buffer read a stream for it, which the player itself knows nothing of.
     */
    fun letGo(player: Player, readForIt: Boolean = false) {
        if (open.remove(player) != null || readForIt) letGoAtMs = SystemClock.elapsedRealtime()
        if (playing.remove(player) != null) onPlaying?.invoke()
    }

    fun release(player: Player?) {
        letGo(player ?: return)
        player.release()
    }

    /** How long until a stream can be opened without meeting the last one. */
    fun waitMs(self: Player? = null): Long {
        val now = SystemClock.elapsedRealtime()
        // Released without a word: some time ago, but nobody knows when.
        open.keys.filter { it !== self && it.playbackState == Player.STATE_IDLE }.forEach { letGo(it) }
        if (open.keys.any { it !== self }) return SETTLE_MS
        return letGoAtMs?.let { (it + SETTLE_MS - now).coerceIn(0L, SETTLE_MS) } ?: 0L
    }

    fun forgetForTest() { open.clear(); playing.clear(); letGoAtMs = null }
}
