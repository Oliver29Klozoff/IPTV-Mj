package com.iptvapp.ui.player

import com.iptvapp.util.StallMonitor

/**
 * Watches one live channel copy at a time and reports what feed scores need: whether a start
 * played and how long it took, and how many stalls each stretch of watching had. It also says
 * when the copy has stalled enough to try a backup (see [StallMonitor]).
 *
 * Plain state and timestamps only, so it can be tested without a player. PlayerActivity feeds
 * it player states and routes [Report]s to XtreamRepository.
 */
class FeedTracker(
    private val monitor: StallMonitor = StallMonitor(),
    private val line: com.iptvapp.util.LineTrouble = com.iptvapp.util.LineTrouble(),
) {

    /** serverIndex -1 is the primary provider. streamId is that provider's own id. */
    data class Key(val serverIndex: Int, val streamId: Int)

    sealed class Report {
        abstract val key: Key
        data class Started(override val key: Key, val played: Boolean, val tuneMs: Long) : Report()
        data class Watched(override val key: Key, val minutes: Float, val stalls: Int) : Report()
        /** This copy played, then failed for good (see FeedScore.afterLost). */
        data class Lost(override val key: Key) : Report()
    }

    var key: Key? = null
        private set
    private var openedAt = 0L
    private var started = false
    private var buffering = false
    private var playingSince = 0L
    private var playedMs = 0L
    private var lost = false
    /** Reached a picture at least once: only then can a later failure be a mid-play loss. */
    private var playedOnce = false

    /**
     * A new copy is opening. [automatic] is a backup switch, which keeps the switch budget so
     * two bad copies cannot bounce back and forth. Returns what the previous copy had pending.
     */
    fun open(next: Key?, nowMs: Long, automatic: Boolean = false): List<Report> {
        val out = flush(nowMs)
        key = next
        openedAt = nowMs
        started = false
        buffering = false
        playingSince = 0L
        playedMs = 0L
        lost = false
        playedOnce = false
        if (automatic) monitor.switched(nowMs) else monitor.newChannel(nowMs)
        return out
    }

    /** The same copy is tried again after a local outage: the outage is not part of its tune time. */
    fun reopened(nowMs: Long) {
        if (key == null) return
        if (!started) openedAt = nowMs
        monitor.reopened(nowMs)
    }

    /** The player reached READY. The first time is a successful start. */
    fun onReady(nowMs: Long): List<Report> {
        val k = key ?: return emptyList()
        buffering = false
        playedOnce = true
        if (playingSince == 0L) playingSince = nowMs
        if (started) return emptyList()
        started = true
        return listOf(Report.Started(k, played = true, tuneMs = nowMs - openedAt))
    }

    /**
     * The player is buffering. True when this copy should be swapped for a backup. A stall that
     * can't be the copy's fault ([countable] false: the device is offline) pauses the watching
     * clock but is neither scored nor counted toward a switch.
     */
    fun onBuffering(nowMs: Long, countable: Boolean = true): Boolean {
        if (key == null || !started || buffering) return false
        buffering = true
        pausePlaying(nowMs)
        if (!countable) return false
        return stalled(nowMs)
    }

    /**
     * The picture stands still while the player says it is playing: a stall like any other, for the
     * viewer and for this copy's record. The reconnect that follows isn't counted as another one.
     */
    fun onFrozen(nowMs: Long, countable: Boolean = true): Boolean {
        if (key == null || !started || buffering) return false
        buffering = true
        pausePlaying(nowMs)
        return countable && stalled(nowMs)
    }

    /** Where the last stall came from, going by the other channels (see LineTrouble). */
    var lastStall = com.iptvapp.util.LineTrouble.Where.SOURCE
        private set

    private fun stalled(nowMs: Long): Boolean {
        val k = key ?: return false
        if (monitor.settling(nowMs)) return false
        lastStall = line.stalled(k.serverIndex, k.streamId, nowMs)
        val enough = monitor.onStall(nowMs, scored = lastStall == com.iptvapp.util.LineTrouble.Where.SOURCE)
        // With the whole line stalling, another copy would only stall too.
        return enough && lastStall != com.iptvapp.util.LineTrouble.Where.LINE
    }

    /** Paused, stopped or in the background: not watching, so not counted. */
    fun onNotPlaying(nowMs: Long) = pausePlaying(nowMs)

    /** This copy failed before it ever played. */
    fun onFailed(nowMs: Long): List<Report> {
        val k = key ?: return emptyList()
        if (started) return emptyList()
        started = true
        return listOf(Report.Started(k, played = false, tuneMs = nowMs - openedAt))
    }

    /**
     * This copy played and then failed past recovery: its watching so far, then the failure.
     * Once per copy, so two failover paths racing cannot score one loss twice.
     */
    fun onLost(nowMs: Long): List<Report> {
        val k = key ?: return emptyList()
        // Never played: a failed start, reported once (onPlayerError usually already did).
        if (!playedOnce) return onFailed(nowMs)
        if (lost) return emptyList()
        lost = true
        return flush(nowMs) + Report.Lost(k)
    }

    /** Watching so far, for a periodic save or leaving the channel. */
    fun flush(nowMs: Long): List<Report> {
        val k = key ?: return emptyList()
        val running = playingSince
        pausePlaying(nowMs)
        if (running > 0L && !buffering) playingSince = nowMs
        val minutes = playedMs / 60_000f
        val stalls = monitor.drainStalls()
        if (stalls == 0 && playedMs >= com.iptvapp.util.LineTrouble.WELL_MS) line.playsWell()
        playedMs = 0L
        if (minutes <= 0f && stalls == 0) return emptyList()
        return listOf(Report.Watched(k, minutes, stalls))
    }

    private fun pausePlaying(nowMs: Long) {
        if (playingSince > 0L) playedMs += (nowMs - playingSince).coerceAtLeast(0L)
        playingSince = 0L
    }
}
