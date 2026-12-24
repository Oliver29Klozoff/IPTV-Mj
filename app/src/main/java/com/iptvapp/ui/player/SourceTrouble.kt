package com.iptvapp.ui.player

/**
 * How often the source playing now has failed in a row, however that was noticed, and when that is
 * enough to leave it for another copy of the channel.
 *
 * The rewind buffer tried a dead source five times, then the player five times more, before anything
 * else was thought of: more than a minute without a picture. They are the same source, so they are
 * counted together. A copy with a good record of its own is worth leaving for after three. One that
 * nobody knows gets the six tries there always were.
 */
class SourceTrouble {
    private var reading = 0
    private var gaveUp = 0
    private var ended = 0
    private var errors = 0
    private var stuck = 0

    val tries: Int get() = reading + gaveUp + ended + errors * ERROR_COUNTS + stuck * STUCK_COUNTS

    /** Another source. */
    fun reset() { reading = 0; playedWell() }

    /** It has played for a while since: what was wrong is over. Except that the rewind buffer may be failing just now, with the player living on what it holds. */
    fun playedWell() { gaveUp = 0; ended = 0; errors = 0; stuck = 0 }

    /** The rewind buffer has failed [inARow] times to read it; 0 when it can again. */
    fun reading(inARow: Int) { reading = inARow }

    /** The rewind buffer is given up, and the player reads the source itself. Its tries still count. */
    fun bufferGone() { gaveUp += reading; reading = 0 }

    /** The provider closed it. */
    fun ended() { ended++ }

    /** The player couldn't open it, or it broke. It says so only after asking several times itself. */
    fun error() { errors++ }

    /** Connected, but nothing has come for a long while. */
    fun stuck() { stuck++ }

    fun enoughFor(proven: Boolean): Boolean = tries >= if (proven) TRIES_PROVEN else TRIES_UNKNOWN

    companion object {
        const val TRIES_PROVEN = 3
        const val TRIES_UNKNOWN = 6
        const val ERROR_COUNTS = 2
        const val STUCK_COUNTS = 3
    }
}

/**
 * The copies of a channel that were left because they failed or kept stalling, and until when.
 * They aren't gone back to by themselves meanwhile, so two dead copies can't take turns for ever.
 */
class LeftSources(private val clock: () -> Long = android.os.SystemClock::elapsedRealtime) {
    private val leftAt = HashMap<Pair<Int, Int>, Long>()

    fun left(server: Int, stream: Int) { leftAt[server to stream] = clock() }
    fun lately(): Set<Pair<Int, Int>> {
        leftAt.entries.removeAll { clock() - it.value >= AGAIN_MS }
        return leftAt.keys.toSet()
    }
    /** The viewer goes back by hand to what MKTV had just left: that is their choice, and it stays. */
    fun wasLeft(server: Int, stream: Int): Boolean = (server to stream) in lately()
    fun forget() = leftAt.clear()

    companion object {
        const val AGAIN_MS = 10 * 60_000L
        /** For the full screen player, across its screens. */
        val shared = LeftSources()
    }
}

/** A source picked by name from All Sources, so the player knows it was chosen and doesn't second-guess it. */
object ChosenSource {
    private var key: Pair<Int, Int>? = null
    private var atMs = 0L
    fun chosen(server: Int, stream: Int) { key = server to stream; atMs = android.os.SystemClock.elapsedRealtime() }
    fun take(server: Int, stream: Int): Boolean =
        (key == server to stream && android.os.SystemClock.elapsedRealtime() - atMs < 15_000L).also { key = null }
}
