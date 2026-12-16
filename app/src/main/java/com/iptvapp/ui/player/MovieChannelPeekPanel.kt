package com.iptvapp.ui.player

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.R
import com.iptvapp.data.moviechannels.MovieChannelAiringLoader
import com.iptvapp.data.moviechannels.MovieChannelPeek
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.databinding.ActivityPlayerBinding
import com.iptvapp.util.QuickPeek
import com.iptvapp.util.RackAccent
import com.iptvapp.util.isLargeScreenDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Quick Peek on a Movie Channel: the mini guide (activity_player's guideContainer, the same panel
 * live TV's [QuickPeekPanel] uses) listing Movie Channels by genre tab, with what's on now and
 * next from [MovieChannels.airing]. A player screen plays either live TV or one Movie Channel for
 * its whole life (changing Movie Channel opens a new player), so only one of the two panels is
 * ever wired to those views on a screen.
 *
 * Opening and browsing never touch the player. Only a pick tunes, through [Host.tune], which uses
 * the player's own Movie Channel change. What's on is asked for just the rows around the screen,
 * a couple at a time ([MovieChannelAiringLoader]); closing or changing tab cancels what's loading.
 */
class MovieChannelPeekPanel(
    private val activity: AppCompatActivity,
    private val b: ActivityPlayerBinding,
    private val movieChannels: MovieChannels,
    private val host: Host,
) {
    interface Host {
        /** The Movie Channel playing on this screen. */
        fun playingKey(): String?
        /** The genre tab the player's CH +/- walks (null: every channel). */
        fun playerTab(): String?
        /**
         * Tunes [channel], so that CH +/- afterwards walks [tab]. False when another channel change
         * is already under way (nothing was started).
         */
        fun tune(channel: MovieChannels.Channel, tab: String?): Boolean
        /**
         * Start from beginning / Play now: the title [titleId] starting at [slotStartMs] on
         * [channel] plays from its start, the channel's schedule moving to follow. False when a
         * channel change is already under way.
         */
        fun playFromStart(channel: MovieChannels.Channel, slotStartMs: Long, titleId: String, tab: String?): Boolean
        /** The full Movie Channels list. */
        fun openMovieChannels()
        /** The panel is about to show: the player's own controls step aside. */
        fun onOpening()
    }

    private val handler = Handler(Looper.getMainLooper())
    private val selection = MovieChannelPeek.Selection(host.playingKey())
    private val loader = MovieChannelAiringLoader(activity.lifecycleScope, { movieChannels.airing(it) })
    private val adapter = MovieChannelPeekAdapter(loader::entry, onPick = ::pick, onHighlight = ::onHighlight, onHold = ::hold)
    private val layoutManager = LinearLayoutManager(activity)

    var isOpen = false
        private set

    private var channels: List<MovieChannels.Channel> = emptyList()
    private var tabs: List<MovieChannelPeek.Tab> = emptyList()
    private var tabIndex = 0
    /** The tab browsed last; reopening goes back to it. */
    private var rememberedTab: MovieChannelPeek.Tab? = null
    private var highlightIndex = -1
    /** The catalog refresh the channels were listed after ([MovieChannels.generation]). */
    private var catalogGen = -1
    private var listJob: Job? = null

    private val tick = object : Runnable {
        override fun run() {
            if (!isOpen) return
            // A refresh finished while open: list the channels again from the new catalog.
            if (movieChannels.generation.value != catalogGen && listJob?.isActive != true) loadChannels(keepHighlight = true)
            else refreshVisible()
            handler.postDelayed(this, TICK_MS)
        }
    }
    private val showsAfterScroll = Runnable { loadVisible() }
    private val idleClose = Runnable { if (isOpen) close() }

    init {
        // The live panel set these views up first; on a Movie Channel they are this panel's.
        b.rvQuickPeek.layoutManager = layoutManager
        b.rvQuickPeek.adapter = adapter
        b.rvQuickPeek.itemAnimator = null
        b.rvQuickPeek.setHasFixedSize(true)
        b.rvQuickPeek.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (!isOpen || dy == 0) return
                handler.removeCallbacks(showsAfterScroll)
                handler.postDelayed(showsAfterScroll, SCROLL_SETTLE_MS)
                keepAlive()
            }
        })
        b.btnPeekPrevList.setOnClickListener { keepAlive(); changeTab(-1) }
        b.btnPeekNextList.setOnClickListener { keepAlive(); changeTab(1) }
        b.btnPeekPrevList.contentDescription = activity.getString(R.string.movie_peek_previous_tab)
        b.btnPeekNextList.contentDescription = activity.getString(R.string.movie_peek_next_tab)
        b.tvPeekList.setOnClickListener { keepAlive(); pickTab() }
        b.btnPeekFullGuide.text = activity.getString(R.string.movie_peek_channels)
        b.btnPeekFullGuide.contentDescription = activity.getString(R.string.movie_peek_channels_description)
        b.btnPeekFullGuide.setOnClickListener { close(); host.openMovieChannels() }
        b.btnCloseGuide.setOnClickListener { close() }
        b.tvPeekHint.text = activity.getString(R.string.movie_peek_hint)
    }

    fun setAccent(accent: RackAccent.Accent) = adapter.setAccent(accent)

    fun toggle() = if (isOpen) close() else open()

    fun open() {
        if (isOpen || selection.playing == null) return
        host.onOpening()
        isOpen = true
        b.tvPeekHint.visibility = if (activity.isLargeScreenDevice()) View.VISIBLE else View.GONE
        b.peekDetail.visibility = View.GONE
        b.guideContainer.visibility = View.VISIBLE
        b.guideContainer.alpha = 0f
        b.guideContainer.translationX = 24 * activity.resources.displayMetrics.density
        b.guideContainer.animate().alpha(1f).translationX(0f).setDuration(ANIM_MS).start()
        handler.postDelayed(tick, TICK_MS)
        keepAlive()
        loadChannels(keepHighlight = false)
    }

    /** Hides the panel. Nothing is tuned; the picture never stopped. */
    fun close(animate: Boolean = true) {
        if (!isOpen) return
        isOpen = false
        listJob?.cancel()
        // Asked again next time it opens (MovieChannels keeps the line-ups, so that's quick).
        loader.forget()
        handler.removeCallbacks(tick)
        handler.removeCallbacks(showsAfterScroll)
        handler.removeCallbacks(idleClose)
        val panel = b.guideContainer
        panel.animate().cancel()
        if (animate) {
            panel.animate().alpha(0f).setDuration(ANIM_MS).withEndAction {
                if (!isOpen) panel.visibility = View.GONE
            }.start()
        } else {
            panel.visibility = View.GONE
        }
        // Focus on a row about to vanish would otherwise stay with it for one more key press.
        if (panel.hasFocus()) panel.findFocus()?.clearFocus()
    }

    /** onStop, Lock, PiP, a cast starting: closes without waiting on an animation. */
    fun stop() = close(animate = false)

    /** The pick didn't open a new player (nothing on, or it was cancelled): picks work again. */
    fun tuneFinished() = selection.clearPending()

    /** Keys while the panel is open. False leaves the key to the player (CH +/-, volume, media). */
    fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (!isOpen) return false
        keepAlive()
        val repeat = event?.repeatCount ?: 0
        val inHeader = headerHasFocus()
        return when (keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> { close(); true }
            // As on live TV, GUIDE in the mini guide goes to the full list.
            KeyEvent.KEYCODE_GUIDE -> { close(); host.openMovieChannels(); true }
            // MENU opened it, so MENU closes it.
            KeyEvent.KEYCODE_MENU -> { close(); true }
            KeyEvent.KEYCODE_DPAD_UP -> {
                when {
                    inHeader -> Unit
                    highlightIndex <= 0 -> b.tvPeekList.requestFocus()
                    else -> move(if (repeat >= FAST_REPEAT) -FAST_STEP else -1)
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (inHeader) focusRow(highlightIndex.coerceAtLeast(0), center = false)
                else move(if (repeat >= FAST_REPEAT) FAST_STEP else 1)
                true
            }
            KeyEvent.KEYCODE_PAGE_UP -> { move(-pageSize()); true }
            KeyEvent.KEYCODE_PAGE_DOWN -> { move(pageSize()); true }
            // In the header Left / Right walk its buttons; on the list they change the genre.
            KeyEvent.KEYCODE_DPAD_LEFT -> if (inHeader) false else { if (repeat == 0) changeTab(-1); true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (inHeader) false else { if (repeat == 0) changeTab(1); true }
            // A focused row takes OK itself (its click); this is OK with nothing focused.
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (inHeader) return false
                adapter.items.getOrNull(highlightIndex)?.let { pick(it) }
                true
            }
            else -> false
        }
    }

    /** A touch outside the panel closes it, as Back does. */
    fun touchOutside(rawX: Float, rawY: Float): Boolean {
        if (!isOpen) return false
        val r = android.graphics.Rect()
        if (!b.guideContainer.getGlobalVisibleRect(r)) return false
        if (r.contains(rawX.toInt(), rawY.toInt())) {
            keepAlive()
            return false
        }
        close()
        return true
    }

    // ── Lists ──────────────────────────────────────────────────────────

    /** The channels from the catalog as it is now (US only, the season, a refresh), then the tab's rows. */
    private fun loadChannels(keepHighlight: Boolean) {
        listJob?.cancel()
        loader.forget()
        if (!keepHighlight) showLoading()
        val gen = movieChannels.generation.value
        listJob = activity.lifecycleScope.launch {
            val list = try { movieChannels.channels() } catch (e: Exception) {
                if (e is CancellationException) throw e
                emptyList()
            }
            if (!isOpen) return@launch
            channels = list
            catalogGen = gen
            tabs = MovieChannelPeek.tabs(list)
            tabIndex = MovieChannelPeek.startTab(tabs, list, rememberedTab, host.playerTab(), selection.playing)
            // Opening: the playing channel first. A refresh while open: stay on the row highlighted.
            if (keepHighlight) showTab(selection.highlighted, selection.playing)
            else showTab(selection.playing, selection.highlighted)
        }
    }

    private fun showLoading() {
        b.tvPeekList.text = activity.getString(R.string.quick_peek_loading)
        b.tvPeekEmpty.visibility = View.GONE
        b.peekDetail.visibility = View.GONE
        adapter.submit(emptyList(), selection.playing)
    }

    /** Lists the tab showing; focus goes to the first of [prefer] in it, else the top. */
    private fun showTab(vararg prefer: String?) {
        val tab = tabs.getOrNull(tabIndex) ?: return
        // What the old list was loading isn't needed any more.
        loader.cancel()
        rememberedTab = tab
        val rows = MovieChannelPeek.rows(channels, tab)
        adapter.submit(rows, selection.playing)
        b.tvPeekList.text = activity.getString(R.string.quick_peek_list, tab.label, rows.size)
        b.tvPeekList.contentDescription = activity.getString(R.string.movie_peek_list_description, tab.label, rows.size)
        if (rows.isEmpty()) {
            highlightIndex = -1
            b.tvPeekEmpty.text = activity.getString(R.string.movie_peek_empty)
            b.tvPeekEmpty.visibility = View.VISIBLE
            b.peekDetail.visibility = View.GONE
            b.tvPeekList.requestFocus()
            return
        }
        b.tvPeekEmpty.visibility = View.GONE
        focusRow(MovieChannelPeek.focusIndex(rows, *prefer), center = true)
        b.rvQuickPeek.post { loadVisible() }
    }

    private fun changeTab(delta: Int) {
        if (tabs.isEmpty()) return
        tabIndex = QuickPeek.cycle(tabIndex, delta, tabs.size)
        showTab(selection.highlighted, selection.playing)
    }

    /** Every genre at once, for a touch screen or a long way round on the remote. */
    private fun pickTab() {
        if (tabs.isEmpty()) return
        AlertDialog.Builder(activity)
            .setTitle(R.string.movie_peek_pick_tab)
            .setSingleChoiceItems(tabs.map { it.label }.toTypedArray(), tabIndex) { d, which ->
                d.dismiss()
                if (!isOpen) return@setSingleChoiceItems
                tabIndex = which
                showTab(selection.highlighted, selection.playing)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ── Focus and picking ──────────────────────────────────────────────

    private fun headerHasFocus(): Boolean {
        val f = activity.currentFocus ?: return false
        return f === b.tvPeekList || f === b.btnPeekPrevList || f === b.btnPeekNextList ||
            f === b.btnPeekFullGuide || f === b.btnCloseGuide
    }

    private fun pageSize(): Int {
        val first = layoutManager.findFirstVisibleItemPosition()
        val last = layoutManager.findLastVisibleItemPosition()
        return if (first >= 0 && last >= first) (last - first).coerceAtLeast(1) else 5
    }

    private fun move(delta: Int) {
        val size = adapter.itemCount
        if (size == 0) return
        val from = if (highlightIndex in 0 until size) highlightIndex else 0
        focusRow(QuickPeek.step(from, delta, size), center = false)
    }

    private fun focusRow(index: Int, center: Boolean) {
        if (index < 0 || index >= adapter.itemCount) return
        highlightIndex = index
        adapter.items.getOrNull(index)?.let { selection.highlight(it.key); showDetail(it) }
        val rv = b.rvQuickPeek
        val holder = rv.findViewHolderForAdapterPosition(index)
        if (holder != null && !center) {
            holder.itemView.requestFocus()
            return
        }
        layoutManager.scrollToPositionWithOffset(index, if (center) rv.height / 3 else 0)
        rv.post { if (isOpen) rv.findViewHolderForAdapterPosition(index)?.itemView?.requestFocus() }
    }

    private fun onHighlight(channel: MovieChannels.Channel, position: Int) {
        highlightIndex = position
        selection.highlight(channel.key)
        showDetail(channel)
        keepAlive()
    }

    private fun pick(channel: MovieChannels.Channel) {
        if (!isOpen) return
        when (selection.select(channel.key)) {
            MovieChannelPeek.Selection.Decision.Close -> close()
            MovieChannelPeek.Selection.Decision.Ignore -> Unit
            is MovieChannelPeek.Selection.Decision.Tune -> {
                // CH +/- afterwards walks the genre it was picked from.
                val tab = tabs.getOrNull(tabIndex)?.id
                close()
                if (!host.tune(channel, tab)) selection.clearPending()
            }
        }
    }

    // ── What's on (only the rows around the screen) ───────────────────

    private fun visibleRange(pad: Int): IntRange = MovieChannelPeek.window(
        adapter.itemCount, layoutManager.findFirstVisibleItemPosition(), layoutManager.findLastVisibleItemPosition(), pad,
    )

    private fun loadVisible() {
        if (!isOpen) return
        val rows = adapter.items
        val range = visibleRange(READ_AHEAD)
        if (range.isEmpty()) return
        val want = range.map { rows[it] }
        loader.dropStale(want)
        loader.request(want) { channel ->
            if (!isOpen) return@request
            adapter.showsChanged(channel)
            if (adapter.items.getOrNull(highlightIndex) == channel) showDetail(channel)
        }
    }

    /**
     * The clock: progress and time left move on. A title that ended, or a row with nothing loaded
     * (cancelled, trimmed), is asked for again; rows already current cost nothing.
     */
    private fun refreshVisible() {
        val range = visibleRange(0)
        if (range.isEmpty()) return
        val rows = adapter.items
        loadVisible()
        adapter.tick(range)
        rows.getOrNull(highlightIndex)?.let { showDetail(it) }
    }

    /**
     * Held row: what's on there from its beginning, the next title now (the channel's schedule
     * moving to follow either way), or Not Interested in the movie on now.
     */
    private fun hold(channel: MovieChannels.Channel) {
        keepAlive()
        activity.lifecycleScope.launch {
            val airing = try { movieChannels.airing(channel) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
            if (!isOpen) return@launch
            if (airing == null) {
                android.widget.Toast.makeText(activity, "Nothing is playing on ${channel.name} right now.", android.widget.Toast.LENGTH_SHORT).show()
                return@launch
            }
            val labels = ArrayList<String>()
            val actions = ArrayList<() -> Unit>()
            val tab = tabs.getOrNull(tabIndex)?.id
            fun play(slot: com.iptvapp.data.moviechannels.MovieChannelSchedule.Slot<MovieChannels.Title>) {
                if (selection.select(channel.key) !is MovieChannelPeek.Selection.Decision.Tune && channel.key != host.playingKey()) return
                close()
                if (!host.playFromStart(channel, slot.startMs, slot.item.id, tab)) selection.clearPending()
            }
            labels += "Start “${MovieChannelPeek.titleOf(airing.now.item)}” from the beginning"; actions += { play(airing.now) }
            airing.next?.let { next -> labels += "Play now: “${MovieChannelPeek.titleOf(next.item)}”"; actions += { play(next) } }
            val title = airing.now.item
            if (com.iptvapp.ui.moviechannels.NotInterestedUi.offered(channel, title)) {
                labels += "Not interested in “${MovieChannelPeek.titleOf(title)}”"
                actions += { com.iptvapp.ui.moviechannels.NotInterestedUi.mark(activity, movieChannels, title) { keepAlive() } }
            }
            androidx.appcompat.app.AlertDialog.Builder(activity)
                .setTitle("CH ${channel.number} · ${channel.name}")
                .setItems(labels.toTypedArray()) { _, i -> actions[i]() }
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener { keepAlive() }
                .show()
        }
    }

    private fun showDetail(channel: MovieChannels.Channel) {
        val entry = loader.entry(channel) as? MovieChannelPeek.Entry.On
        if (entry == null) {
            b.peekDetail.visibility = View.GONE
            return
        }
        val show = entry.shows.now
        val now = System.currentTimeMillis()
        b.tvPeekDetailTitle.text = show.title
        b.tvPeekDetailTime.text = "${adapter.clock(show.startMs)} – ${adapter.clock(show.endMs)}  ·  " +
            QuickPeek.remainingLabel(QuickPeek.minutesLeft(show.endMs, now))
        // What holding the row offers.
        b.tvPeekDetailDesc.text = "Hold OK (or press and hold) to start from the beginning or play the next one now."
        b.tvPeekDetailDesc.visibility = View.VISIBLE
        val next = entry.shows.next
        if (next != null) {
            b.tvPeekDetailNext.text = activity.getString(R.string.quick_peek_next, adapter.clock(next.startMs), next.title)
            b.tvPeekDetailNext.visibility = View.VISIBLE
        } else {
            b.tvPeekDetailNext.visibility = View.GONE
        }
        b.peekDetail.visibility = View.VISIBLE
    }

    private fun keepAlive() {
        handler.removeCallbacks(idleClose)
        if (isOpen) handler.postDelayed(idleClose, IDLE_CLOSE_MS)
    }

    companion object {
        private const val TICK_MS = 30_000L
        private const val IDLE_CLOSE_MS = 45_000L
        private const val SCROLL_SETTLE_MS = 150L
        private const val ANIM_MS = 150L
        /** Rows past the screen's edge whose schedule is read ahead. */
        private const val READ_AHEAD = 2
        private const val FAST_REPEAT = 8
        private const val FAST_STEP = 3
    }
}
