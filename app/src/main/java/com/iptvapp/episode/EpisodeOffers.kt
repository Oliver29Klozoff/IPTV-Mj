package com.iptvapp.episode

/**
 * What to offer during an episode, from where it is and what is known about it. Plain rules with
 * no player and no screen in them; EpisodeSkip shows the result.
 *
 * - Skip intro shows inside the opening only. One press moves once, and Undo goes back exactly.
 * - Once the credits begin: Next episode and Keep watching. The countdown runs early only when the
 *   file itself says that the credits are the last thing in it; otherwise it waits for the end.
 * - Keep watching ends every automatic step for this episode.
 * - Without markers it is as before: a button in the last minute, and the countdown at the end.
 */
class EpisodeOffers {

    data class Moment(
        val positionMs: Long,
        /** 0 or less: not known. */
        val durationMs: Long,
        val playing: Boolean,
        val seekable: Boolean,
        /** Watched alone from the provider or a download: not a party, a cast, a recording. */
        val ownEpisode: Boolean,
        /** Choosing a place to jump to, picture-in-picture, a panel open, playing on another device now. */
        val hold: Boolean,
        val autoplay: Boolean,
        /** There is a next episode, checked, not assumed. */
        val hasNext: Boolean,
    )

    enum class Card { NONE, OFFER, COUNTDOWN }

    data class Show(
        val skipIntro: Boolean = false,
        val undo: Boolean = false,
        val card: Card = Card.NONE,
        /** 0..1 left of the countdown. */
        val left: Float = 1f,
        val lastMinute: Boolean = false,
        /** The countdown ran out: go to the next episode now. Said once. */
        val advance: Boolean = false,
    )

    var markers = EpisodeMarkers()
        set(value) {
            // Another opening than the one put away or skipped is a new offer.
            if (value.opening?.startMs != field.opening?.startMs) introDone = false
            field = value
        }

    private var introDone = false
    private var undoTo = -1L
    private var undoFrom = -1L
    private var undoUntil = 0L
    private var keep = false
    private var ended = false
    private var countedMs = 0L
    private var lastTickMs = 0L
    private var advanced = false
    private var card = Card.NONE
    /** Some of the episode before the credits was played in this sitting. */
    private var sawBefore = false

    fun tick(m: Moment, nowMs: Long): Show {
        val elapsed = (nowMs - lastTickMs).coerceIn(0L, 1_000L)
        lastTickMs = nowMs
        if (advanced) return Show()

        val opening = markers.opening?.takeIf { m.ownEpisode && m.seekable && EpisodeMarkers.validOpening(it, m.durationMs) }
        // Back before it: watching it again is a new pass.
        if (opening != null && m.positionMs < opening.startMs - 1_000L) introDone = false
        val inIntro = opening != null && m.positionMs >= opening.startMs && m.positionMs < opening.endMs - MIN_LEFT_MS
        val undo = undoTo >= 0L && nowMs < undoUntil && !ended
        if (!undo) undoTo = -1L

        val credits = markers.credits?.takeIf { m.ownEpisode && EpisodeMarkers.validCredits(it, m.durationMs) }
        val inCredits = credits != null && m.positionMs >= credits.startMs && m.positionMs < credits.endMs
        if (credits != null && m.playing && m.positionMs < credits.startMs) sawBefore = true
        val before = card
        card = when {
            keep || !m.hasNext -> Card.NONE
            ended -> if (m.autoplay || card == Card.COUNTDOWN) Card.COUNTDOWN else if (inCredits || card == Card.OFFER) Card.OFFER else Card.NONE
            // Opened right at the credits (resumed there): asked, not moved on.
            inCredits -> if (m.autoplay && credits!!.toTheEnd && sawBefore) Card.COUNTDOWN else Card.OFFER
            else -> Card.NONE
        }
        if (card != Card.COUNTDOWN || before != Card.COUNTDOWN) countedMs = 0L
        // Paused, buffering or busy with something else: the countdown waits too.
        else if (!m.hold && (ended || m.playing)) countedMs += elapsed
        val out = card == Card.COUNTDOWN && countedMs >= COUNTDOWN_MS && takeAdvance()

        val left = m.durationMs - m.positionMs
        return Show(
            skipIntro = inIntro && !introDone && !m.hold && !undo && !ended,
            undo = undo && !m.hold && card == Card.NONE,
            card = if (m.hold || out) Card.NONE else card,
            left = 1f - countedMs.toFloat() / COUNTDOWN_MS,
            lastMinute = m.hasNext && m.durationMs > 0L && left in 0..LAST_MINUTE_MS && card == Card.NONE && !undo,
            advance = out,
        )
    }

    /** Where to go for Skip intro, or null: pressed twice, or it isn't on. */
    fun skipIntro(positionMs: Long, nowMs: Long): Long? {
        val o = markers.opening ?: return null
        if (introDone || positionMs < o.startMs || positionMs >= o.endMs) return null
        introDone = true
        undoTo = positionMs
        undoUntil = nowMs + UNDO_MS
        // What was recognized by ear may end a moment earlier than it seems.
        val target = if (o.source == Marker.Source.SOUND) maxOf(o.endMs - LAND_BEFORE_MS, positionMs) else o.endMs
        undoFrom = target
        return target
    }

    /** Back to exactly where Skip intro was pressed, once. */
    fun undo(nowMs: Long): Long? {
        val to = undoTo.takeIf { it >= 0L && nowMs < undoUntil }
        undoTo = -1L
        return to
    }

    fun dismissIntro() { introDone = true }

    /** The viewer moved somewhere themselves: Undo no longer means anything. */
    fun seeked(toMs: Long) {
        if (undoTo >= 0L && toMs != undoFrom && toMs != undoTo) undoTo = -1L
        ended = false
    }

    /** The recognized opening turned out to be another cut. */
    fun openingLost() { markers = markers.copy(opening = null) }

    fun keepWatching() { keep = true; card = Card.NONE }

    /** The file ran out. */
    fun end() { ended = true }

    /** The end credits are on and moving on has been offered. */
    val atCredits: Boolean get() = card != Card.NONE && !ended

    /** True once: whoever asks first moves on, and nobody else can. */
    fun takeAdvance(): Boolean = if (advanced) false else { advanced = true; true }

    /** There was nothing to move on to after all. */
    fun advanceFailed() { advanced = false; keep = true; card = Card.NONE }

    companion object {
        const val COUNTDOWN_MS = 10_000L
        const val LAST_MINUTE_MS = 60_000L
        const val UNDO_MS = 8_000L
        const val LAND_BEFORE_MS = 1_500L
        /** So little left that there is nothing to skip. */
        const val MIN_LEFT_MS = 4_000L
    }
}
