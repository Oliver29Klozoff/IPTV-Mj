package com.iptvapp.ui.player

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.Chapter
import com.iptvapp.R
import com.iptvapp.databinding.ActivityPlayerBinding
import com.iptvapp.episode.EpisodeMarkers
import com.iptvapp.episode.EpisodeOffers
import com.iptvapp.episode.EpisodeSoundSession
import com.iptvapp.episode.Marker
import com.iptvapp.episode.SeasonSoundStore
import com.iptvapp.episode.SoundTap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Skip intro, Undo, Next episode and the countdown on the player's screen: one place for all of
 * them, so two are never up at once and an episode is only ever left once. The rules are in
 * [EpisodeOffers]; where the opening and credits are comes from the file's chapters, or else from
 * [EpisodeSoundSession].
 */
@androidx.annotation.OptIn(UnstableApi::class)
class EpisodeSkip(
    private val b: ActivityPlayerBinding,
    private val scope: CoroutineScope,
    private val tap: SoundTap,
    private val store: SeasonSoundStore,
    private val host: Host,
) {
    class Next(val title: String, val go: () -> Unit)

    interface Host {
        val player: Player?
        val controlsShown: Boolean

        /** Nothing may be offered or counted down now (see [EpisodeOffers.Moment.hold]). */
        val hold: Boolean

        /** An episode this viewer watches here on their own. */
        val ownEpisode: Boolean
        suspend fun autoplay(): Boolean
        suspend fun next(): Next?

        /** The season's file name in the store and which episode this is; null when they aren't known. */
        suspend fun soundKey(): Pair<String, Long>?
        fun seekTo(positionMs: Long)

        /** Left at the end credits: the episode has been watched. */
        fun watchedToCredits()
        fun focusPicture()
    }

    private var offers = EpisodeOffers()
    private var next: Next? = null
    private var nextMissing = false
    private var autoplay = false
    private var nextJob: Job? = null
    private var chapters: EpisodeMarkers? = null
    private var chaptersFrom: Tracks? = null
    private var chaptersFor = 0L
    private var heard = EpisodeMarkers()
    private var sound: EpisodeSoundSession? = null
    private var soundJob: Job? = null
    /** Counts files, so an answer about the last one is not taken for this one. */
    private var file = 0
    private var running = false

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            val show = tick()
            if (running) handler.postDelayed(this, if (show.card == EpisodeOffers.Card.COUNTDOWN) 100L else 400L)
        }
    }

    init {
        b.btnSkipIntro.setOnClickListener { skipIntro() }
        b.btnSkipIntroHide.setOnClickListener { offers.dismissIntro(); tick() }
        b.btnUndoIntro.setOnClickListener { offers.undo(SystemClock.elapsedRealtime())?.let(host::seekTo); tick() }
        b.btnUpNextPlay.setOnClickListener { goToNext() }
        b.btnUpNextCancel.setOnClickListener { offers.keepWatching(); tick() }
        b.btnSkipToNextEpisode.setOnClickListener { goToNext() }
    }

    /** The episode is playing (again). */
    fun start() {
        if (running) return
        running = true
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    /** Out of sight. */
    fun stop() {
        running = false
        handler.removeCallbacks(ticker)
        sound?.save()
    }

    fun release() {
        stop()
        closeSound()
        nextJob?.cancel()
    }

    /** Another file in the same player: nothing known about the last one applies. */
    fun anotherFile() {
        file++
        sound?.save()
        closeSound()
        nextJob?.cancel()
        offers = EpisodeOffers()
        next = null
        nextMissing = false
        chapters = null
        chaptersFrom = null
        heard = EpisodeMarkers()
        render(EpisodeOffers.Show())
    }

    fun onSeek(toMs: Long) = offers.seeked(toMs)

    /** The file ran out. */
    fun onEnded() {
        offers.end()
        nextMissing = false
        findNext()
        if (!running) start() else tick()
    }

    /** Back puts away what is offered before it leaves the player. */
    fun onBack(): Boolean {
        if (host.controlsShown) return false
        if (b.skipIntroRow.visibility == View.VISIBLE) { offers.dismissIntro(); tick(); return true }
        if (b.upNextCard.visibility == View.VISIBLE && offers.atCredits) { offers.keepWatching(); tick(); return true }
        return false
    }

    /** Left and Right on the card go between its two answers; anywhere else they are the player's. */
    fun onArrow(right: Boolean): Boolean {
        if (host.controlsShown || b.upNextCard.visibility != View.VISIBLE || !b.upNextCard.hasFocus()) return false
        (if (right) b.btnUpNextCancel else b.btnUpNextPlay).requestFocus()
        return true
    }

    fun hide() = render(EpisodeOffers.Show())

    private fun skipIntro() {
        val p = host.player ?: return
        offers.skipIntro(p.currentPosition, SystemClock.elapsedRealtime())?.let(host::seekTo)
        tick()
    }

    private fun goToNext() {
        val atCredits = offers.atCredits
        if (!offers.takeAdvance()) return
        leave(atCredits)
    }

    private fun leave(atCredits: Boolean) {
        hide()
        val known = next
        if (known != null) { go(known, atCredits); return }
        scope.launch {
            val found = host.next()
            if (found != null) go(found, atCredits) else { offers.advanceFailed(); nextMissing = true }
        }
    }

    private fun go(to: Next, atCredits: Boolean) {
        if (atCredits) host.watchedToCredits()
        // Before the next episode opens and wants to know the season.
        sound?.save()
        to.go()
    }

    private fun tick(): EpisodeOffers.Show {
        val p = host.player ?: return EpisodeOffers.Show().also(::render)
        val duration = p.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        val position = p.currentPosition
        val own = host.ownEpisode
        if (own) {
            readChapters(p, duration)
            listen(duration)
        } else closeSound()
        offers.markers = EpisodeMarkers(chapters?.opening ?: heard.opening, chapters?.credits ?: heard.credits)
        val credits = offers.markers.credits
        if (duration > 0L && (duration - position <= LOOK_AHEAD_MS || (credits != null && position >= credits.startMs - 5_000L))) findNext()
        val atCredits = offers.atCredits
        val show = offers.tick(
            EpisodeOffers.Moment(position, duration, p.isPlaying, p.isCurrentMediaItemSeekable, own, host.hold, autoplay, next != null),
            SystemClock.elapsedRealtime(),
        )
        if (show.advance) leave(atCredits) else render(show)
        return show
    }

    private fun findNext() {
        if (next != null || nextMissing || nextJob?.isActive == true) return
        val asked = file
        nextJob = scope.launch {
            autoplay = host.autoplay()
            val found = host.next()
            if (asked != file) return@launch
            next = found
            nextMissing = found == null
        }
    }

    // ── Where the opening and the credits are ──

    private fun readChapters(p: Player, duration: Long) {
        val tracks = p.currentTracks
        if (duration <= 0L || (tracks === chaptersFrom && duration == chaptersFor)) return
        chaptersFrom = tracks
        chaptersFor = duration
        chapters = EpisodeMarkers.fromChapters(chaptersIn(tracks), duration)
    }

    private fun listen(duration: Long) {
        // Both named in the file: nothing to listen for.
        if (chapters?.opening != null && chapters?.credits != null) { closeSound(); return }
        sound?.let { if (duration > 0L) it.setDuration(duration); return }
        if (soundJob != null) return
        val asked = file
        soundJob = scope.launch {
            val (key, episode) = host.soundKey() ?: return@launch
            if (asked != file) return@launch
            fun here(what: () -> Unit) { handler.post { if (asked == file) what() } }
            val session = EpisodeSoundSession(store, key, episode,
                onOpening = { s, e -> here { heard = heard.copy(opening = Marker(s, e, Marker.Source.SOUND)) } },
                onOpeningLost = { here { heard = heard.copy(opening = null) } },
                onEnding = { s, e -> here { heard = heard.copy(credits = Marker(s, minOf(e, chaptersFor.takeIf { it > 0L } ?: e), Marker.Source.SOUND)) } },
            )
            sound = session
            tap.listener = SoundTap.Listener(session::onPcm)
        }
    }

    private fun closeSound() {
        soundJob?.cancel()
        soundJob = null
        if (sound == null) return
        tap.listener = null
        sound?.save()
        sound?.close()
        sound = null
    }

    // ── On screen ──

    private fun render(show: EpisodeOffers.Show) {
        val intro = b.skipIntroRow
        toggle(intro, show.skipIntro, b.btnSkipIntro)
        toggle(b.btnUndoIntro, show.undo, b.btnUndoIntro)
        val card = b.upNextCard
        if (show.card != EpisodeOffers.Card.NONE) {
            b.tvUpNextTitle.text = next?.title.orEmpty()
            val counting = show.card == EpisodeOffers.Card.COUNTDOWN
            b.upNextProgress.visibility = if (counting) View.VISIBLE else View.GONE
            b.upNextProgress.progress = (show.left.coerceIn(0f, 1f) * 100).toInt()
            b.btnUpNextPlay.setText(if (offers.atCredits) R.string.episode_next else R.string.episode_play_now)
            b.btnUpNextCancel.setText(if (offers.atCredits) R.string.episode_keep_watching else R.string.episode_cancel)
        }
        toggle(card, show.card != EpisodeOffers.Card.NONE, b.btnUpNextPlay)
        // Never given the remote: it can be on for a minute of the story.
        toggle(b.btnSkipToNextEpisode, show.lastMinute, null)
        for (v in listOf(intro, b.btnUndoIntro, card, b.btnSkipToNextEpisode)) if (v.visibility == View.VISIBLE) clearOfControls(v)
    }

    /**
     * [remote] gets the remote only while nothing else on the screen could want it: no controls or
     * panel open. It goes back to the picture afterwards.
     */
    private fun toggle(v: View, on: Boolean, remote: View?) {
        if (!on) {
            if (v.visibility != View.VISIBLE) return
            val had = v.hasFocus()
            v.visibility = View.GONE
            if (had && !host.controlsShown) host.focusPicture()
            return
        }
        v.visibility = View.VISIBLE
        if (remote != null && !host.controlsShown && !v.hasFocus() && !v.isInTouchMode) remote.requestFocus()
    }

    /** Above the player's own buttons and seek bar while those are up. */
    private fun clearOfControls(v: View) {
        val controls = b.bottomControls
        v.translationY = if (!host.controlsShown || controls.visibility != View.VISIBLE || controls.height == 0) 0f
            else minOf(0f, controls.top - 8 * v.resources.displayMetrics.density - v.bottom)
    }

    companion object {
        /** A little before the last-minute button, so it is known by then whether there is a next episode. */
        private const val LOOK_AHEAD_MS = 75_000L

        /** The chapters a file lists (Matroska and MP4 files can). */
        fun chaptersIn(tracks: Tracks): List<EpisodeMarkers.Chapter> {
            for (group in tracks.groups) for (i in 0 until group.length) {
                val metadata = group.getTrackFormat(i).metadata ?: continue
                val found = (0 until metadata.length()).mapNotNull { metadata.get(it) as? Chapter }
                if (found.isNotEmpty()) return found.filter { !it.isHidden && it.startTimeMs != C.TIME_UNSET }
                    .map { EpisodeMarkers.Chapter(it.startTimeMs, if (it.endTimeMs == C.TIME_UNSET) -1L else it.endTimeMs, it.title?.value.orEmpty()) }
            }
            return emptyList()
        }
    }
}
