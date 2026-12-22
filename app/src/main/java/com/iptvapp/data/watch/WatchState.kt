package com.iptvapp.data.watch

/**
 * Where you are in one movie or episode, in a form any two devices can combine and agree on.
 *
 * Three parts, each combined on its own, so the order devices sync in never matters:
 *
 * 1. **The latest viewing or choice** ([positionMs] … [device]), ordered by [stamp]. A stamp is the
 *    time of the viewing, but always above every stamp this device had already seen for the title,
 *    so a choice made after seeing another device's progress beats it even when this device's clock
 *    is slow. Newer wins, never "further along": that is what makes a restart stick.
 * 2. **Removed from Continue Watching** ([hiddenStamp]): hidden while newer than the last viewing.
 *    The place is kept, and watching again brings the title back.
 * 3. **Progress with no stamp** (`old…`): saved before v8.61, or sent by a device still on an older
 *    version. The furthest wins, as it always did, but only until the title has been taken back
 *    ([back]: restarted, rewound or cleared). After that it can't be told from stale and is ignored.
 *
 * Ties (the same stamp on two devices): further along wins, then the device id.
 */
data class WatchState(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    /** Set when an episode was marked watched (Trakt), as in episode_watched. */
    val watchedAt: Long = 0L,
    /** 0: no viewing or choice has been recorded yet. */
    val stamp: Long = 0L,
    val device: String = "",
    /** This title was once taken back to an earlier place, or cleared. Stays set. */
    val back: Boolean = false,
    val hiddenStamp: Long = 0L,
    val oldPositionMs: Long = 0L,
    val oldDurationMs: Long = 0L,
    val oldWatchedAt: Long = 0L,
) {
    private val useOld get() = stamp == 0L || (!back && oldPositionMs > positionMs)

    /** Where to resume. */
    val place: Long get() = if (useOld) oldPositionMs else positionMs
    val length: Long get() = if (useOld) oldDurationMs else durationMs
    val markedWatchedAt: Long get() = if (stamp > 0L && back) watchedAt else maxOf(watchedAt, oldWatchedAt)
    val hidden: Boolean get() = hiddenStamp > stamp

    /** Nothing started, nothing watched. */
    val blank: Boolean get() = place == 0L && markedWatchedAt == 0L

    companion object {
        /** A row from before stamps, or from a device that sends none. */
        fun unstamped(positionMs: Long, durationMs: Long, watchedAt: Long = 0L, hidden: Boolean = false) = WatchState(
            oldPositionMs = positionMs.coerceAtLeast(0L), oldDurationMs = durationMs.coerceAtLeast(0L),
            oldWatchedAt = watchedAt.coerceAtLeast(0L), hiddenStamp = if (hidden) HIDDEN_BEFORE_STAMPS else 0L,
        )

        /** Older than any real stamp, newer than none. */
        const val HIDDEN_BEFORE_STAMPS = 1L
    }
}

/** The one rule for combining watch progress (see [WatchState]). Pure. */
object WatchMerge {
    /** Going back less than this is where the player happened to stop, not a choice. */
    const val BACK_SLACK_MS = 5_000L

    /**
     * Combines two devices' knowledge of one title. Order, repeats and grouping don't matter:
     * merge(a, b) = merge(b, a), merge(a, a) = a, and merging in any order ends the same.
     */
    fun merge(a: WatchState, b: WatchState): WatchState {
        val v = if (VIEWING.compare(a, b) >= 0) a else b
        val o = if (OLD.compare(a, b) >= 0) a else b
        return WatchState(
            positionMs = v.positionMs, durationMs = v.durationMs, watchedAt = v.watchedAt, stamp = v.stamp, device = v.device,
            // Once known to have been taken back anywhere, old progress stays out of it everywhere.
            back = a.back || b.back,
            hiddenStamp = maxOf(a.hiddenStamp, b.hiddenStamp),
            oldPositionMs = o.oldPositionMs, oldDurationMs = o.oldDurationMs,
            oldWatchedAt = maxOf(a.oldWatchedAt, b.oldWatchedAt),
        )
    }

    // Every field of the part takes part, so two different ones never compare as equal.
    private val VIEWING = compareBy<WatchState>({ it.stamp }, { it.positionMs }, { it.device }, { it.durationMs }, { it.watchedAt })
    private val OLD = compareBy<WatchState>({ it.oldPositionMs }, { it.oldDurationMs })

    private fun next(base: WatchState, atMs: Long) = maxOf(atMs, base.stamp + 1, base.hiddenStamp + 1)

    /**
     * Watched up to [positionMs]. [base] is what this device knew when the viewing began, and
     * [atMs] when the viewing really happened: a save that lands late keeps its own time, so a
     * choice made since still wins.
     */
    fun viewed(base: WatchState, positionMs: Long, durationMs: Long, atMs: Long, device: String): WatchState = base.copy(
        positionMs = positionMs.coerceAtLeast(0L), durationMs = durationMs.coerceAtLeast(0L), watchedAt = base.markedWatchedAt,
        stamp = next(base, atMs), device = device,
        back = base.back || positionMs + BACK_SLACK_MS < base.place,
    )

    /**
     * Whether what played for [lengthMs] can be the title [known] is about. Some providers answer a
     * movie with a short "not available" clip; watching that is not finishing the movie.
     */
    fun couldBe(known: WatchState, lengthMs: Long): Boolean = known.length <= 0L || lengthMs * 2 >= known.length

    /** Progress cleared or marked unwatched: back to not started, everywhere. */
    fun cleared(base: WatchState, atMs: Long, device: String): WatchState =
        base.copy(positionMs = 0L, durationMs = 0L, watchedAt = 0L, stamp = next(base, atMs), device = device, back = true)

    /** Removed from Continue Watching. The place is kept. */
    fun removed(base: WatchState, atMs: Long): WatchState = base.copy(hiddenStamp = next(base, atMs))
}

/** What a [WatchState] is about: a title on one provider account, never a title by name. */
data class WatchKey(val provider: String, val kind: WatchKind, val id: Int, val season: Int = 0, val episode: Int = 0)

enum class WatchKind(val code: String) {
    MOVIE("m"), EPISODE("e"),

    /** A series as a row in Continue Watching: only [WatchState.hiddenStamp] is used. */
    SERIES("s");

    companion object { fun of(code: String?) = entries.firstOrNull { it.code == code } }
}

/**
 * A [WatchState] as one short text, carried inside progress entries that older versions already
 * read (they ignore it). Anything malformed or out of range decodes to null, and the entry then
 * counts as unstamped.
 */
object WatchCodec {
    private const val VERSION = "1"
    private const val MAX_TIME = 4_102_444_800_000L // 2100, as in the cloud rules
    private const val MAX_LENGTH = 48L * 3_600_000L
    private val DEVICE = Regex("[0-9a-z]{0,16}")

    /** Null when there is nothing an older version doesn't already say. */
    fun encode(s: WatchState): String? {
        val hidden = if (s.hiddenStamp > WatchState.HIDDEN_BEFORE_STAMPS) s.hiddenStamp else 0L
        if (s.stamp == 0L && hidden == 0L) return null
        fun n(v: Long) = v.toString(36)
        return listOf(VERSION, n(s.stamp), s.device, if (s.back) "b" else "", n(s.positionMs), n(s.durationMs), n(s.watchedAt),
            n(hidden), n(s.oldPositionMs), n(s.oldDurationMs), n(s.oldWatchedAt)).joinToString(";")
    }

    fun decode(text: String?): WatchState? {
        val p = text?.takeIf { it.length <= 160 }?.split(';') ?: return null
        if (p.size != 11 || p[0] != VERSION || !DEVICE.matches(p[2]) || (p[3] != "" && p[3] != "b")) return null
        fun n(i: Int, max: Long) = p[i].toLongOrNull(36)?.takeIf { it in 0..max }
        return WatchState(
            stamp = n(1, MAX_TIME) ?: return null, device = p[2], back = p[3] == "b",
            positionMs = n(4, MAX_LENGTH) ?: return null, durationMs = n(5, MAX_LENGTH) ?: return null, watchedAt = n(6, MAX_TIME) ?: return null,
            hiddenStamp = n(7, MAX_TIME) ?: return null,
            oldPositionMs = n(8, MAX_LENGTH) ?: return null, oldDurationMs = n(9, MAX_LENGTH) ?: return null, oldWatchedAt = n(10, MAX_TIME) ?: return null,
        )
    }

    /** An entry from another device: its state when it sent one, otherwise plain progress. */
    fun incoming(text: String?, positionMs: Long, durationMs: Long, watchedAt: Long = 0L): WatchState =
        decode(text) ?: WatchState.unstamped(positionMs, durationMs, watchedAt)
}
