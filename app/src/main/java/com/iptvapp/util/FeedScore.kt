package com.iptvapp.util

import com.iptvapp.data.local.entities.FeedStatsEntity

/**
 * How good one provider's copy of a channel has been, from 0 to 100. A copy with no history
 * scores [UNKNOWN], so a fresh copy is tried ahead of a known-bad one but behind a proven one.
 *
 * Starts that played (half the score), stalls per hour of watching (30%), and time to first
 * picture (20%) all lean toward a neutral prior until there is history, so one lucky start
 * cannot outrank a channel with a long clean record. A failure in the last hour costs extra,
 * because a provider that just failed is likely to fail again.
 *
 * What was seen fades: half of it is gone after three days without news ([faded]). A source that
 * failed all of last week is an unknown one again after a while, and gets another chance.
 */
object FeedScore {
    const val UNKNOWN = 50
    const val MAX_OUTCOMES = 10

    /** Watching time behind the stall rate is capped, so a bad week fades instead of sticking. */
    const val MAX_WATCHED_MINUTES = 600f

    const val HALF_LIFE_MS = 3 * 24 * 60 * 60_000L

    /** Older than this a row says nothing any more, and more rows than this aren't kept for a profile. */
    const val KEEP_MS = 30 * 24 * 60 * 60_000L
    const val KEEP_ROWS = 1_000

    /** How long a failure keeps a source from being [proven]. */
    const val COOLDOWN_MS = 30 * 60_000L

    /** How long a channel that mostly fails is swapped for another copy before it is tried again. */
    const val SWAP_MS = 6 * 60 * 60_000L

    private const val PRIOR_STARTS = 2.0
    private const val PRIOR_SUCCESS = 0.8
    private const val PRIOR_MINUTES = 10.0
    private const val PRIOR_STALLS_PER_HOUR = 2.0
    private const val FAST_TUNE_MS = 1_500.0
    private const val SLOW_TUNE_MS = 10_000.0

    /** [stats] as it still counts at [nowMs]. The last failure keeps its time: that says how long ago it was. */
    fun faded(stats: FeedStatsEntity, nowMs: Long): FeedStatsEntity {
        val age = nowMs - stats.updatedAt
        if (age < 60 * 60_000L) return stats
        val left = Math.pow(0.5, age.toDouble() / HALF_LIFE_MS)
        return stats.copy(
            outcomes = stats.outcomes.takeLast(Math.round(stats.outcomes.length * left).toInt()),
            watchedMinutes = (stats.watchedMinutes * left).toFloat(),
        )
    }

    private fun played(outcomes: String) = outcomes.count { it == '1' }

    /**
     * A source that can be trusted to take over: watched for ten minutes or more lately, it starts,
     * it seldom stalls, and it hasn't failed in the last half hour. No history is not a good one.
     */
    fun proven(stats: FeedStatsEntity?, nowMs: Long): Boolean {
        val s = faded(stats ?: return false, nowMs)
        return s.watchedMinutes >= 10f && s.outcomes.isNotEmpty() && played(s.outcomes) * 5 >= s.outcomes.length * 4 &&
            s.stallsPerHour <= 6f && nowMs - s.lastFailureAt >= COOLDOWN_MS
    }

    /** Most of its last starts failed, the very last one too, and not long ago. One that works again, or was left alone for a while, is tried again. */
    fun keepsFailing(stats: FeedStatsEntity?, nowMs: Long): Boolean {
        val s = faded(stats ?: return false, nowMs)
        return s.outcomes.length >= 3 && s.outcomes.endsWith('0') && played(s.outcomes) * 2 < s.outcomes.length &&
            nowMs - s.lastFailureAt < SWAP_MS
    }

    /** Starts nearly every time, going by three starts or more. */
    fun startsWell(stats: FeedStatsEntity?, nowMs: Long): Boolean {
        val s = faded(stats ?: return false, nowMs)
        return s.outcomes.length >= 3 && played(s.outcomes) * 5 >= s.outcomes.length * 4
    }

    /**
     * The dot on a favorite, from what happened when it was watched: true (green) it starts and plays
     * well, false (red) its last starts failed, null (no dot) too little is known, or it is mixed.
     * A start that failed first but was watched after all is no reason for red.
     */
    fun light(stats: FeedStatsEntity?, nowMs: Long): Boolean? {
        val s = faded(stats ?: return null, nowMs)
        val watchedSince = s.updatedAt > s.lastFailureAt && s.lastFailureAt > 0L && s.watchedMinutes > 0f
        return when {
            s.outcomes.endsWith("00") && !watchedSince -> false
            s.outcomes.endsWith('1') && played(s.outcomes) * 5 >= s.outcomes.length * 4 &&
                s.stallsPerHour <= 6f && nowMs - s.lastFailureAt >= COOLDOWN_MS -> true
            else -> null
        }
    }

    fun score(recorded: FeedStatsEntity?, nowMs: Long): Int {
        val stats = recorded?.let { faded(it, nowMs) }
        if (stats == null || (stats.outcomes.isEmpty() && stats.watchedMinutes <= 0f)) return UNKNOWN
        val starts = stats.outcomes.length
        val played = stats.outcomes.count { it == '1' }
        val success = (played + PRIOR_SUCCESS * PRIOR_STARTS) / (starts + PRIOR_STARTS)

        val minutes = stats.watchedMinutes.toDouble()
        val stallRate = (stats.stallsPerHour * minutes + PRIOR_STALLS_PER_HOUR * PRIOR_MINUTES) /
            (minutes + PRIOR_MINUTES)
        // Six stalls an hour, one every ten minutes, halves this part.
        val smooth = 1.0 / (1.0 + stallRate / 6.0)

        val tune = if (stats.tuneMs <= 0L) 0.5
        else (1.0 - (stats.tuneMs - FAST_TUNE_MS) / (SLOW_TUNE_MS - FAST_TUNE_MS)).coerceIn(0.0, 1.0)

        val sinceFailure = nowMs - stats.lastFailureAt
        val recent = when {
            stats.lastFailureAt <= 0L -> 1.0
            sinceFailure < 10 * 60_000L -> 0.5
            sinceFailure < 60 * 60_000L -> 0.8
            else -> 1.0
        }
        val score = (100.0 * (0.5 * success + 0.3 * smooth + 0.2 * tune) * recent).toInt().coerceIn(0, 100)
        // Known only for failing: never ahead of one nobody has tried, and the further behind the more it failed.
        return if (starts > 0 && played == 0) minOf(score, UNKNOWN - 2 * starts) else score
    }

    /** A channel start: [tuneMs] is open-to-first-picture, ignored for a failure. */
    fun afterStart(recorded: FeedStatsEntity, played: Boolean, tuneMs: Long, nowMs: Long): FeedStatsEntity {
        val stats = faded(recorded, nowMs)
        val outcomes = (stats.outcomes + if (played) '1' else '0').takeLast(MAX_OUTCOMES)
        val tune = when {
            !played || tuneMs <= 0L -> stats.tuneMs
            stats.tuneMs <= 0L -> tuneMs
            else -> (stats.tuneMs * 0.7 + tuneMs * 0.3).toLong()
        }
        return stats.copy(
            outcomes = outcomes,
            tuneMs = tune,
            lastFailureAt = if (played) stats.lastFailureAt else nowMs,
            updatedAt = nowMs,
        )
    }

    /**
     * A copy that played and then failed for good (recovery gave up and playback moved to a
     * backup). Counted as a recent failure; its start history is left as it was.
     */
    fun afterLost(stats: FeedStatsEntity, nowMs: Long): FeedStatsEntity =
        faded(stats, nowMs).copy(lastFailureAt = nowMs, updatedAt = nowMs)

    /** [minutes] of watching that had [stalls] rebuffers in it. */
    fun afterWatching(recorded: FeedStatsEntity, minutes: Float, stalls: Int, nowMs: Long): FeedStatsEntity {
        if (minutes <= 0f) return recorded
        val stats = faded(recorded, nowMs)
        val before = stats.watchedMinutes
        val rate = (stats.stallsPerHour * before + stalls * 60f) / (before + minutes)
        return stats.copy(
            stallsPerHour = rate,
            watchedMinutes = (before + minutes).coerceAtMost(MAX_WATCHED_MINUTES),
            updatedAt = nowMs,
        )
    }
}

/**
 * Decides when a live channel has stalled often enough to move to a backup copy. A single
 * stall is normal; three inside two minutes is a feed going bad. The first seconds after a
 * start are ignored, because a fresh stream often rebuffers once while it settles, and after a
 * switch the new copy gets a few minutes before it can be judged.
 */
class StallMonitor(
    private val windowMs: Long = 120_000L,
    private val stallsToSwitch: Int = 3,
    private val settleMs: Long = 15_000L,
    private val cooldownMs: Long = 180_000L,
    private val maxSwitches: Int = 2,
) {
    private val stalls = ArrayDeque<Long>()
    private var startedAt = 0L
    private var lastSwitchAt = 0L
    private var switches = 0

    /** Total rebuffers since the last [drainStalls], for feed scoring. */
    var unreportedStalls: Int = 0
        private set

    /** A new channel the user picked. Resets everything, including the switch budget. */
    fun newChannel(nowMs: Long) {
        stalls.clear()
        startedAt = nowMs
        lastSwitchAt = 0L
        switches = 0
        unreportedStalls = 0
    }

    /**
     * A rebuffer after the channel was already playing. True when it is time to switch. One in
     * the settle window is the fresh stream settling: neither scored nor counted. Not [scored]:
     * it counts toward switching, but it isn't this copy's own fault.
     */
    fun onStall(nowMs: Long, scored: Boolean = true): Boolean {
        if (settling(nowMs)) return false
        if (scored) unreportedStalls++
        stalls.addLast(nowMs)
        while (stalls.isNotEmpty() && nowMs - stalls.first() > windowMs) stalls.removeFirst()
        if (switches >= maxSwitches) return false
        if (lastSwitchAt > 0L && nowMs - lastSwitchAt < cooldownMs) return false
        return stalls.size >= stallsToSwitch
    }

    /** The first seconds, when a fresh stream often stops once. */
    fun settling(nowMs: Long): Boolean = nowMs - startedAt < settleMs

    /** The same copy reopens after a local outage: it settles again, with the same switch budget. */
    fun reopened(nowMs: Long) {
        stalls.clear()
        startedAt = nowMs
    }

    /** The player moved to a backup copy. Its own stalls start from zero. */
    fun switched(nowMs: Long) {
        stalls.clear()
        lastSwitchAt = nowMs
        startedAt = nowMs
        switches++
    }

    fun drainStalls(): Int = unreportedStalls.also { unreportedStalls = 0 }
}
