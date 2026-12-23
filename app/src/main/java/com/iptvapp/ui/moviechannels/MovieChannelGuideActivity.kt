package com.iptvapp.ui.moviechannels

import android.app.Dialog
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.iptvapp.R
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.moviechannels.MovieChannelGuide
import com.iptvapp.data.moviechannels.MovieChannelLineupLoader
import com.iptvapp.data.moviechannels.MovieChannelLineupLoader.Cell
import com.iptvapp.data.moviechannels.MovieChannelPeek
import com.iptvapp.data.moviechannels.MovieChannelSchedule
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.databinding.ActivityMovieChannelGuideBinding
import com.iptvapp.databinding.DialogMovieChannelProgramBinding
import com.iptvapp.ui.guide.GuideFocus
import com.iptvapp.util.RackAccent
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.util.Date
import javax.inject.Inject

private typealias Slot = MovieChannelSchedule.Slot<MovieChannels.Title>

/**
 * The Movie Channels guide: every Movie Channel against the clock, a schedule day (5 a.m. to
 * 5 a.m.) at a time, today and tomorrow. The other way to open Movie Channels besides the channel
 * list ([MovieChannelsActivity]); which one opens is remembered.
 *
 * What's on comes only from [MovieChannels.lineup], loaded for the rows on screen a few at a time
 * ([MovieChannelLineupLoader]); browsing never opens a stream or refreshes the catalog. A programme
 * on now can be watched (through [MovieChannels.tune], joining it where the channel is); a later
 * one only says when it starts, and a past one has no catch-up.
 *
 * Remote: Up/Down change channel keeping the time (as the live guide, [GuideFocus]); Left/Right
 * step through programmes and, at a day's edge, into the next or previous day; OK opens the
 * programme. Touch: rows scroll both ways together, and a tap opens the programme.
 */
@AndroidEntryPoint
class MovieChannelGuideActivity : com.iptvapp.ui.MktvActivity() {

    @Inject lateinit var movieChannels: MovieChannels
    @Inject lateinit var prefs: PreferencesManager

    private lateinit var binding: ActivityMovieChannelGuideBinding
    private lateinit var loader: MovieChannelLineupLoader
    private lateinit var layoutManager: LinearLayoutManager
    private val adapter = RowAdapter()
    private val handler = Handler(Looper.getMainLooper())
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val nowMs: Long get() = System.currentTimeMillis()

    private var accent = RackAccent.Accent(0xFF06B6D4.toInt(), null)
    private var pxPerMin = 0f
    private var days: List<MovieChannelGuide.Day> = emptyList()
    private var dayIndex = 0
    private val day: MovieChannelGuide.Day get() = days[dayIndex]

    private var allChannels: List<MovieChannels.Channel> = emptyList()
    private var tabs: List<MovieChannelPeek.Tab> = emptyList()
    /** The genre showing (a genre id), or null for All; shared with the channel list. */
    private var tab: String? = null
    /** Whose schedules the rows are ([MovieChannels.scheduleOwner]). */
    private var owner: String? = null
    private var loadedGeneration = -1
    private var loadJob: Job? = null
    private var tuneJob: Job? = null
    /** One Watch Now at a time: a second press while the first is tuning does nothing. */
    private val selection = MovieChannelPeek.Selection(null)
    private var dialog: Dialog? = null

    // ---- Focus (remote) ----
    /** The viewer's time: Up/Down land on the programme at this time ([GuideFocus]). */
    private var anchorMs: Long? = null
    /** Set while focus moves without the viewer moving in time (Up/Down, a row redrawn). */
    private var holdAnchor = false
    /** The channel to focus once its row is on screen (a day change, Up/Down past the screen). */
    private var pendingFocus: String? = null
    /** The channel search asked to show: its tab is left for All when the saved tab doesn't hold it. */
    private var searchFocus: String? = null
    /** The channel whose row last had focus. */
    private var focusedKey: String? = null

    // ---- Horizontal scroll, shared by the ruler and every row ----
    private var sharedScrollX = 0
    private var syncing = false
    private val rowHolders = LinkedHashSet<Holder>()

    private val usesRemote by lazy { resources.configuration.touchscreen == Configuration.TOUCHSCREEN_NOTOUCH }
    private val narrow by lazy { resources.configuration.screenWidthDp < 480 }

    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()
    private val channelColPx by lazy { resources.getDimensionPixelSize(R.dimen.guide_channel_col) + dp(1f) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMovieChannelGuideBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        // A wide screen gets more room per minute; a phone in portrait still shows a couple of hours.
        pxPerMin = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, if (resources.configuration.screenWidthDp >= 600) 4f else 3f, resources.displayMetrics,
        )
        days = MovieChannelGuide.days(nowMs, zone)
        savedInstanceState?.let { s ->
            val savedDay = s.getLong(STATE_DAY, -1L)
            dayIndex = days.indexOfFirst { it.startMs == savedDay }.coerceAtLeast(0)
            anchorMs = s.getLong(STATE_ANCHOR, -1L).takeIf { it >= 0 }
            pendingFocus = s.getString(STATE_FOCUS)
        }
        // View in Guide from search: that channel's row, at that title's time and day.
        if (savedInstanceState == null) intent.getStringExtra(EXTRA_FOCUS_CHANNEL)?.let { key ->
            pendingFocus = key
            searchFocus = key
            val at = intent.getLongExtra(EXTRA_FOCUS_TIME, -1L)
            if (at > 0L) {
                dayIndex = days.indexOfFirst { at >= it.startMs && at < it.endMs }.coerceAtLeast(0)
                anchorMs = at
            }
        }
        loader = MovieChannelLineupLoader(
            lifecycleScope,
            fetch = { cell -> movieChannels.lineup(cell.channel, cell.dayStartMs) },
            kept = { cell -> movieChannels.lineupKept(cell.channel, cell.dayStartMs) },
        )

        layoutManager = LinearLayoutManager(this)
        binding.rvMcg.layoutManager = layoutManager
        binding.rvMcg.adapter = adapter
        binding.rvMcg.itemAnimator = null
        binding.rvMcg.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy == 0) return
                handler.removeCallbacks(loadAfterScroll)
                handler.postDelayed(loadAfterScroll, SCROLL_SETTLE_MS)
            }
        })
        binding.mcgRulerScroll.setOnScrollChangeListener { _, x, _, _, _ -> setSharedScroll(x, binding.mcgRulerScroll) }

        binding.btnMcgBack.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        binding.btnMcgNow.setOnClickListener { goToNow() }
        binding.btnMcgList.setOnClickListener {
            MovieChannelsActivity.saveLayout(this, MovieChannelGuide.Layout.LIST)
            startActivity(android.content.Intent(this, MovieChannelsActivity::class.java))
            finish()
        }
        binding.btnMcgUsOnly.setOnClickListener {
            movieChannels.usOnly = !movieChannels.usOnly
            showUsOnly()
            load()
        }
        if (narrow) {
            binding.tvMcgTitle.text = "GUIDE"
            binding.tvMcgSubtitle.visibility = View.GONE
        }
        showUsOnly()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // A refresh finished (on the list or while the player was up): every schedule may have changed.
                movieChannels.generation.collect { gen ->
                    if (loadedGeneration != -1 && gen != loadedGeneration) {
                        loader.forget()
                        load()
                    }
                }
            }
        }
        lifecycleScope.launch {
            accent = RackAccent.load(prefs)
            binding.tvMcgTitle.setTextColor(accent.start)
            load()
        }
        startClock()
    }

    override fun onStart() {
        super.onStart()
        // Back (from the player, Settings, another app): another login or profile since, start over.
        if (loadedGeneration != -1) lifecycleScope.launch {
            val now = try { movieChannels.scheduleOwner() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (now != owner) {
                loader.forget()
                load()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (days.isNotEmpty()) outState.putLong(STATE_DAY, day.startMs)
        anchorMs?.let { outState.putLong(STATE_ANCHOR, it) }
        focusedKey?.let { outState.putString(STATE_FOCUS, it) }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        dialog?.dismiss()
        super.onDestroy()
    }

    private fun showUsOnly() {
        val on = movieChannels.usOnly
        binding.btnMcgUsOnly.text = if (narrow) (if (on) "US · ON" else "US · OFF") else if (on) "US ONLY · ON" else "US ONLY · OFF"
        binding.btnMcgUsOnly.contentDescription =
            if (on) "US only is on: just categories tagged US or English. Select to show every category."
            else "US only is off: every category. Select to show just categories tagged US or English."
    }

    // ---- Channels ----

    /** Lists the channels (again); focus and the viewer's time stay where they were. */
    private fun load() {
        loadedGeneration = movieChannels.generation.value
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val who = try { movieChannels.scheduleOwner() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            val channels = try { movieChannels.channels() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            owner = who
            allChannels = channels
            tabs = MovieChannelPeek.tabs(channels)
            tab = MovieChannelsActivity.savedTab(this@MovieChannelGuideActivity)?.takeIf { id -> tabs.any { it.id == id } }
            searchFocus?.let { key ->
                val wanted = channels.firstOrNull { it.key == key }
                if (wanted != null && !MovieChannels.inTab(wanted, tab)) tab = null
                searchFocus = null
            }
            buildChips()
            buildRuler()
            showSubtitle()
            if (channels.isEmpty()) {
                adapter.submit(emptyList())
                binding.tvMcgEmpty.visibility = View.VISIBLE
                binding.tvMcgEmpty.text =
                    if (movieChannels.usOnly) "No categories tagged US or English. Select US ONLY at the top to show every category, or Refresh on the Movie Channels list."
                    else "No movie or series categories yet. Movie Channels are made from your provider's Movies and Series: Refresh them on the Movie Channels list."
                binding.viewMcgNeedle.visibility = View.GONE
                binding.tvMcgNowPill.visibility = View.GONE
                return@launch
            }
            binding.tvMcgEmpty.visibility = View.GONE
            val first = adapter.itemCount == 0
            showRows(
                focusKey = focusedKey ?: pendingFocus ?: MovieChannelsActivity.lastChannel(this@MovieChannelGuideActivity),
                scrollRow = first,
                // On opening, a remote starts in the grid; later (US only, a refresh) focus stays where it is.
                focus = (first && usesRemote) || binding.rvMcg.hasFocus(),
            )
            if (first) binding.rvMcg.post { scrollToTime(anchorMs ?: nowMs) }
        }
    }

    /** The rows for the genre showing; [focusKey]'s row is brought in (and focused on a remote). */
    private fun showRows(focusKey: String?, scrollRow: Boolean, focus: Boolean) {
        val rows = MovieChannels.channelsInTab(allChannels, tab)
        adapter.submit(rows)
        val at = rows.indexOfFirst { it.key == focusKey }
        if (scrollRow) layoutManager.scrollToPositionWithOffset(at.coerceAtLeast(0), dp(24f))
        if (focus) focusRow(if (at >= 0) at else 0)
        binding.rvMcg.post { loadVisible() }
    }

    // ---- Loading what's on, a few rows at a time ----

    private val loadAfterScroll = Runnable { loadVisible() }

    private fun loadVisible() {
        if (days.isEmpty() || adapter.itemCount == 0) return
        val first = layoutManager.findFirstVisibleItemPosition()
        if (first == RecyclerView.NO_POSITION) {
            binding.rvMcg.post { if (layoutManager.findFirstVisibleItemPosition() != RecyclerView.NO_POSITION) loadVisible() }
            return
        }
        val range = MovieChannelPeek.window(adapter.itemCount, first, layoutManager.findLastVisibleItemPosition(), READ_AHEAD)
        val dayStart = day.startMs
        val rows = adapter.items
        loader.request(owner, range.map { Cell(rows[it], dayStart) }) { cell ->
            if (days.isNotEmpty() && cell.dayStartMs == day.startMs) adapter.rowChanged(cell.channel)
        }
    }

    // ---- Chips: days, then genres ----

    private fun buildChips() {
        val row = binding.rowMcgChips
        val focusedTag = (currentFocus?.takeIf { it.parent === row })?.tag
        row.removeAllViews()
        val fmt = java.text.SimpleDateFormat("EEE d", java.util.Locale.getDefault())
        days.forEachIndexed { i, d ->
            val date = fmt.format(Date(d.startMs + 12 * 3_600_000L)).uppercase()
            val label = when (i) { 0 -> "TODAY · $date"; 1 -> "TOMORROW · $date"; else -> date }
            row.addView(chip(label, "day:$i", selected = i == dayIndex, desc = label.lowercase()) {
                if (i != dayIndex) switchDay(i, sameTimeOn(days[i]), focusKey = null)
            })
        }
        if (tabs.size > 1) {
            row.addView(View(this).apply {
                setBackgroundColor(getColor(R.color.rack_border))
                layoutParams = LinearLayout.LayoutParams(dp(1f), dp(24f)).apply { marginEnd = dp(8f); marginStart = dp(2f) }
            })
            tabs.forEach { t ->
                row.addView(chip(t.label.uppercase(), "tab:${t.id}", selected = t.id == tab, desc = "${t.label} genre") {
                    if (t.id == tab) return@chip
                    tab = t.id
                    MovieChannelsActivity.saveTab(this, t.id)
                    buildChips()
                    showRows(focusKey = focusedKey, scrollRow = true, focus = false)
                })
            }
        }
        // My Channels: make and manage your own channels (they come back as their own tab).
        row.addView(chip("＋ MY CHANNELS", "act:mine", selected = false, desc = "Create and manage your own channels") {
            startActivity(CustomChannelsActivity.intent(this))
        })
        if (focusedTag != null) for (i in 0 until row.childCount) {
            if (row.getChildAt(i).tag == focusedTag) { row.getChildAt(i).requestFocus(); break }
        }
    }

    private fun chip(label: String, tag: String, selected: Boolean, desc: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        this.tag = tag
        isFocusable = true
        isClickable = true
        gravity = Gravity.CENTER
        minHeight = dp(44f)
        setPadding(dp(14f), 0, dp(14f), 0)
        setBackgroundResource(R.drawable.rack_row_bg)
        typeface = ResourcesCompat.getFont(context, R.font.barlow_condensed_semibold)
        letterSpacing = 0.06f
        textSize = 14f
        isSelected = selected
        setTextColor(if (selected) accent.start else getColor(R.color.rack_text_secondary))
        contentDescription = desc
        ViewCompat.setStateDescription(this, if (selected) "Selected" else null)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(8f)
        }
    }

    private fun showSubtitle() {
        if (narrow || days.isEmpty()) return
        val date = java.text.SimpleDateFormat("EEEE d MMMM", java.util.Locale.getDefault()).format(Date(day.startMs + 12 * 3_600_000L))
        binding.tvMcgSubtitle.text = getString(R.string.movie_guide_subtitle, date)
    }

    // ---- Days ----

    /** The viewer's time moved to [target], keeping the time of day (the same evening, tomorrow). */
    private fun sameTimeOn(target: MovieChannelGuide.Day): Long {
        val browsed = MovieChannelGuide.browsedTime(anchorMs, day, pxPerMin, sharedScrollX, visibleTimeWidth(), dp(SCROLL_LEAD_DP))
        return MovieChannelGuide.sameClockTime(browsed, day, target, zone)
    }

    private fun switchDay(index: Int, anchor: Long, focusKey: String?) {
        dayIndex = index
        anchorMs = anchor
        buildChips()
        buildRuler()
        showSubtitle()
        if (focusKey != null) pendingFocus = focusKey
        adapter.redrawAll()
        binding.rvMcg.post {
            scrollToTime(anchor)
            pendingFocus?.let { key -> adapter.items.indexOfFirst { it.key == key }.takeIf { it >= 0 }?.let { focusRow(it) } }
            loadVisible()
        }
    }

    /** NOW: today's page at the current time, focus on the programme on now. */
    private fun goToNow() {
        val key = focusedKey ?: MovieChannelsActivity.lastChannel(this)
        if (dayIndex != 0) {
            switchDay(0, nowMs, focusKey = if (usesRemote) key else null)
        } else {
            anchorMs = nowMs
            scrollToTime(nowMs)
            if (usesRemote) {
                val at = adapter.items.indexOfFirst { it.key == key }
                focusRow(if (at >= 0) at else layoutManager.findFirstVisibleItemPosition().coerceAtLeast(0))
            }
        }
    }

    // ---- The ruler, the now-line, and scrolling them with the rows ----

    private fun buildRuler() {
        val ruler = binding.mcgRuler
        ruler.removeAllViews()
        if (days.isEmpty()) return
        val d = day
        val fmt = android.text.format.DateFormat.getTimeFormat(this)
        val marks = MovieChannelGuide.rulerMarks(d)
        marks.forEachIndexed { i, t ->
            val left = MovieChannelGuide.x(t, d.startMs, pxPerMin)
            val right = MovieChannelGuide.x(marks.getOrNull(i + 1) ?: d.endMs, d.startMs, pxPerMin)
            ruler.addView(TextView(this).apply {
                text = fmt.format(Date(t))
                setTextColor(getColor(R.color.rack_text_muted))
                textSize = 12f
                typeface = ResourcesCompat.getFont(context, R.font.barlow_condensed_semibold)
                letterSpacing = 0.06f
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                setPadding(dp(6f), 0, 0, 0)
                layoutParams = FrameLayout.LayoutParams(right - left, ViewGroup.LayoutParams.MATCH_PARENT).apply { leftMargin = left }
            })
            ruler.addView(View(this).apply {
                setBackgroundColor(getColor(R.color.rack_border))
                layoutParams = FrameLayout.LayoutParams(dp(1f), ViewGroup.LayoutParams.MATCH_PARENT).apply { leftMargin = left }
            })
        }
        ruler.minimumWidth = MovieChannelGuide.width(d, pxPerMin)
    }

    private fun setSharedScroll(x: Int, source: View?) {
        if (syncing) return
        syncing = true
        sharedScrollX = x
        if (source !== binding.mcgRulerScroll) binding.mcgRulerScroll.scrollTo(x, 0)
        rowHolders.forEach {
            if (it.scroll !== source) it.scroll.scrollTo(x, 0)
            it.stickLabels()
        }
        syncing = false
        updateNowLine()
    }

    private fun visibleTimeWidth(): Int = (binding.mcgGridArea.width - channelColPx).coerceAtLeast(0)

    private fun scrollToTime(ms: Long) {
        if (days.isEmpty()) return
        val x = MovieChannelGuide.scrollTo(ms, day, pxPerMin, dp(SCROLL_LEAD_DP), visibleTimeWidth())
        setSharedScroll(x, null)
    }

    private fun updateNowLine() {
        val needle = binding.viewMcgNeedle
        val pill = binding.tvMcgNowPill
        val at = if (days.isEmpty() || adapter.itemCount == 0) null
            else MovieChannelGuide.nowLineX(nowMs, day, pxPerMin, sharedScrollX, visibleTimeWidth())
        needle.visibility = if (at != null) View.VISIBLE else View.GONE
        pill.visibility = needle.visibility
        if (at == null) return
        // On a phone in Cinematic the line ends with the last channel.
        if (com.iptvapp.ui.cinematic.CinePhone.on(this)) binding.rvMcg.let { rv ->
            val end = (0 until rv.childCount).maxOfOrNull { rv.getChildAt(it).bottom } ?: 0
            val height = if (end in 1 until rv.height) end else ViewGroup.LayoutParams.MATCH_PARENT
            if (needle.layoutParams.height != height) needle.layoutParams = needle.layoutParams.apply { this.height = height }
        }
        val x = channelColPx + at
        needle.translationX = x - dp(1f).toFloat()
        pill.text = "NOW " + android.text.format.DateFormat.getTimeFormat(this).format(Date(nowMs)).replace(Regex("\\s?[AaPp]\\.?[Mm]\\.?$"), "")
        pill.post {
            val max = (binding.mcgHeader.width - pill.width).toFloat()
            pill.translationX = (x - pill.width / 2f).coerceIn(channelColPx.toFloat(), max.coerceAtLeast(channelColPx.toFloat()))
        }
    }

    /**
     * Every 30 s the now-line moves; each minute the rows on screen are drawn again (what's on now,
     * minutes left). At 5 a.m. the pages move on a day: today's page becomes the new day's.
     */
    private fun startClock() {
        lifecycleScope.launch {
            var lastMinute = -1L
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    if (days.isNotEmpty() && nowMs >= days[0].endMs) {
                        val showing = day.startMs
                        days = MovieChannelGuide.days(nowMs, zone)
                        val kept = days.indexOfFirst { it.startMs == showing }
                        dayIndex = kept.coerceAtLeast(0)
                        if (anchorMs?.let { it < days[0].startMs } == true) anchorMs = nowMs
                        buildChips()
                        buildRuler()
                        showSubtitle()
                        adapter.redrawAll()
                        // The page shown has gone (it was today): over to the new day at the current
                        // time. Tomorrow's page, now today's, keeps its scroll: it's the same times.
                        binding.rvMcg.post {
                            if (kept < 0) scrollToTime(nowMs)
                            loadVisible()
                        }
                    }
                    updateNowLine()
                    val minute = nowMs / 60_000L
                    if (lastMinute != -1L && minute != lastMinute) {
                        adapter.redrawVisible()
                        loadVisible()
                    }
                    lastMinute = minute
                    delay(30_000L)
                }
            }
        }
    }

    // ---- Remote ----

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && dialog == null) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN -> if (moveRow(1) || downIntoGrid()) return true
                KeyEvent.KEYCODE_DPAD_UP -> if (moveRow(-1)) return true
                KeyEvent.KEYCODE_DPAD_LEFT -> if (stepProgramme(-1)) return true
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (stepProgramme(1)) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun focusedHolder(): Holder? {
        val focused = currentFocus ?: return null
        val rowView = binding.rvMcg.findContainingItemView(focused) ?: return null
        return binding.rvMcg.getChildViewHolder(rowView) as? Holder
    }

    /**
     * Up/Down in the grid: one channel, landing on the programme at the viewer's time. False when
     * focus isn't in the grid, or Up from the first channel (on to the chips above).
     */
    private fun moveRow(delta: Int): Boolean {
        val holder = focusedHolder() ?: return false
        val current = holder.bindingAdapterPosition
        if (current == RecyclerView.NO_POSITION) return true
        val target = GuideFocus.targetRow(current, delta, adapter.itemCount) ?: return false
        if (target != current) focusRow(target)
        return true
    }

    /** Down from the chips or the top bar: into the grid at the viewer's time, never a random block. */
    private fun downIntoGrid(): Boolean {
        val focused = currentFocus ?: return false
        if (binding.rvMcg.findContainingItemView(focused) != null || adapter.itemCount == 0) return false
        if (focused.parent !== binding.rowMcgChips) return false
        val key = focusedKey
        val at = adapter.items.indexOfFirst { it.key == key }
        val first = layoutManager.findFirstCompletelyVisibleItemPosition().takeIf { it >= 0 } ?: layoutManager.findFirstVisibleItemPosition()
        val last = layoutManager.findLastVisibleItemPosition()
        focusRow(if (at in first..last) at else first.coerceAtLeast(0))
        return true
    }

    /** Focuses row [position] at the viewer's time, bringing it on screen first when it isn't. */
    private fun focusRow(position: Int) {
        if (position !in 0 until adapter.itemCount) return
        val key = adapter.items[position].key
        val holder = binding.rvMcg.findViewHolderForAdapterPosition(position) as? Holder
        if (holder != null && holder.focusAtAnchor()) {
            pendingFocus = null
            return
        }
        pendingFocus = key
        binding.rvMcg.scrollToPosition(position)
        binding.rvMcg.post {
            if (pendingFocus != key) return@post
            (binding.rvMcg.findViewHolderForAdapterPosition(position) as? Holder)?.let { if (it.focusAtAnchor()) pendingFocus = null }
        }
    }

    /**
     * Left/Right in the grid: the programme before or after, through the whole day. At the day's
     * first or last programme, on into the day before or after when the guide has it; otherwise
     * stay (never off to the chips or Back).
     */
    private fun stepProgramme(direction: Int): Boolean {
        val holder = focusedHolder() ?: return false
        val focused = currentFocus ?: return false
        // Focus parked on the row while it's redrawn: stay put.
        if (!holder.isBlock(focused)) return true
        if (holder.step(focused, direction)) return true
        val next = MovieChannelGuide.dayAcross(dayIndex, direction, days.size) ?: return true
        val key = holder.channel?.key
        switchDay(next, MovieChannelGuide.anchorAcross(days[next], direction), focusKey = key)
        return true
    }

    // ---- A programme picked ----

    private fun openProgramme(channel: MovieChannels.Channel, slots: List<Slot>, index: Int) {
        val slot = slots[index]
        val next = slots.getOrNull(index + 1)
        val b = DialogMovieChannelProgramBinding.inflate(layoutInflater)
        val d = Dialog(this).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(b.root)
        }
        b.root.background = GradientDrawable().apply {
            cornerRadius = dp(8f).toFloat()
            setColor(getColor(R.color.rack_surface))
            setStroke(dp(1f), getColor(R.color.rack_border))
        }
        val now = nowMs
        val fmt = android.text.format.DateFormat.getTimeFormat(this)
        val title = MovieChannelPeek.titleOf(slot.item)
        b.tvMcpEyebrow.text = "CH ${channel.number} · ${channel.name.uppercase()}"
        b.tvMcpTitle.text = title
        val dayName = java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault()).format(Date(slot.startMs))
        b.tvMcpTimes.text = "$dayName · ${fmt.format(Date(slot.startMs))} – ${fmt.format(Date(slot.endMs))} · " +
            MovieChannelGuide.durationLabel(slot.endMs - slot.startMs)
        val poster = slot.item.poster
        if (narrow || poster.isNullOrBlank()) b.ivMcpPoster.visibility = View.GONE
        else Glide.with(b.ivMcpPoster).load(poster).into(b.ivMcpPoster)
        when (val action = MovieChannelGuide.action(slot.startMs, slot.endMs, now)) {
            MovieChannelGuide.Action.Watch -> {
                val left = MovieChannelGuide.durationLabel(slot.endMs - now).uppercase()
                b.tvMcpStatus.text = getString(R.string.movie_guide_on_now, left)
                b.tvMcpStatus.setTextColor(accent.start)
                val into = now - slot.startMs
                b.tvMcpNote.text = if (into < 60_000L) getString(R.string.movie_guide_note_now_start)
                    else getString(R.string.movie_guide_note_now_actions, MovieChannelGuide.durationLabel(into))
                b.btnMcpWatch.text = getString(R.string.movie_guide_watch_live)
                RackAccent.paintFillButton(b.btnMcpWatch, accent)
                b.btnMcpWatch.setOnClickListener {
                    d.dismiss()
                    watch(channel, slot, next)
                }
                // Already at its start: nothing to start over.
                if (into >= 60_000L) {
                    b.btnMcpStartOver.visibility = View.VISIBLE
                    b.btnMcpStartOver.contentDescription = "Start ${title} from the beginning: the rest of the channel moves to follow"
                    b.btnMcpStartOver.setOnClickListener {
                        d.dismiss()
                        playFromStart(channel, slot)
                    }
                }
            }
            is MovieChannelGuide.Action.Later -> {
                b.tvMcpStatus.text = getString(R.string.movie_guide_starts, fmt.format(Date(slot.startMs)).uppercase(),
                    MovieChannelGuide.durationLabel(action.startsInMs).uppercase())
                b.tvMcpStatus.setTextColor(getColor(R.color.rack_text))
                b.tvMcpNote.text = getString(R.string.movie_guide_note_play_now)
                b.btnMcpWatch.text = getString(R.string.movie_guide_play_now)
                b.btnMcpWatch.contentDescription = "Play ${title} now: the rest of the channel's schedule moves to follow"
                RackAccent.paintFillButton(b.btnMcpWatch, accent)
                b.btnMcpWatch.setOnClickListener {
                    d.dismiss()
                    playFromStart(channel, slot)
                }
                if (!MovieChannelTips.seen(this, MovieChannelTips.PLAY_NOW)) {
                    b.groupMcpTip.visibility = View.VISIBLE
                    b.btnMcpTipOk.setOnClickListener {
                        MovieChannelTips.markSeen(this, MovieChannelTips.PLAY_NOW)
                        b.groupMcpTip.visibility = View.GONE
                        b.btnMcpWatch.requestFocus()
                    }
                }
            }
            MovieChannelGuide.Action.Ended -> {
                b.tvMcpStatus.text = getString(R.string.movie_guide_ended, fmt.format(Date(slot.endMs)).uppercase())
                b.tvMcpStatus.setTextColor(getColor(R.color.rack_text_muted))
                b.tvMcpNote.text = getString(R.string.movie_guide_note_ended)
                b.btnMcpWatch.visibility = View.GONE
            }
        }
        if (NotInterestedUi.offered(channel, slot.item)) {
            b.btnMcpNotInterested.visibility = View.VISIBLE
            b.btnMcpNotInterested.contentDescription = "Not interested in ${title}: keep it off your movie channels from tomorrow"
            b.btnMcpNotInterested.setOnClickListener {
                d.dismiss()
                NotInterestedUi.mark(this, movieChannels, slot.item)
            }
        }
        showDialog(d, b)
    }

    /** A row with nothing scheduled, picked. */
    private fun openNothing(channel: MovieChannels.Channel) {
        val b = DialogMovieChannelProgramBinding.inflate(layoutInflater)
        val d = Dialog(this).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(b.root)
        }
        b.root.background = GradientDrawable().apply {
            cornerRadius = dp(8f).toFloat()
            setColor(getColor(R.color.rack_surface))
            setStroke(dp(1f), getColor(R.color.rack_border))
        }
        b.ivMcpPoster.visibility = View.GONE
        b.tvMcpEyebrow.text = "CH ${channel.number} · ${channel.name.uppercase()}"
        b.tvMcpTitle.text = getString(R.string.movie_guide_nothing_row)
        b.tvMcpTimes.visibility = View.GONE
        b.tvMcpStatus.visibility = View.GONE
        b.tvMcpNote.text = getString(R.string.movie_guide_note_nothing)
        b.btnMcpWatch.visibility = View.GONE
        showDialog(d, b)
    }

    private fun showDialog(d: Dialog, b: DialogMovieChannelProgramBinding) {
        b.btnMcpClose.setOnClickListener { d.dismiss() }
        d.setOnDismissListener { if (dialog === d) dialog = null }
        dialog?.dismiss()
        dialog = d
        d.show()
        d.window?.let { w ->
            w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            val width = minOf(dp(620f), (resources.displayMetrics.widthPixels * 0.92f).toInt())
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        (if (b.btnMcpWatch.visibility == View.VISIBLE) b.btnMcpWatch else b.btnMcpClose).requestFocus()
    }

    /**
     * Start from beginning (on now) or Play now (coming up): [slot] plays from its start, and the
     * channel's schedule moves to follow once it's playing ([MovieChannels.planShift]). If the
     * schedule changed meanwhile, the guide is read again instead.
     */
    private fun playFromStart(channel: MovieChannels.Channel, slot: Slot) {
        if (selection.select(channel.key) !is MovieChannelPeek.Selection.Decision.Tune) return
        tuneJob = lifecycleScope.launch {
            try {
                val tune = try { movieChannels.planShift(channel, slot.startMs, expectId = slot.item.id) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
                if (tune == null) {
                    Toast.makeText(this@MovieChannelGuideActivity, getString(R.string.movie_guide_shift_failed, channel.name), Toast.LENGTH_LONG).show()
                    loader.forget()
                    adapter.redrawAll()
                    binding.rvMcg.post { loadVisible() }
                    return@launch
                }
                MovieChannelTips.markSeen(this@MovieChannelGuideActivity, MovieChannelTips.PLAY_NOW)
                MovieChannelsActivity.rememberChannel(this@MovieChannelGuideActivity, channel.key)
                startActivity(MovieChannelsActivity.playerIntent(this@MovieChannelGuideActivity, tune, tab = tab))
            } finally {
                selection.clearPending()
            }
        }
    }

    /**
     * Watch Now: tunes [channel] the way the list does ([MovieChannels.tune], joining where the
     * channel is), after checking it's still the programme picked ([MovieChannelGuide.checkTune]).
     * [slot] null (the channel's name tapped): whatever is on.
     */
    private fun watch(channel: MovieChannels.Channel, slot: Slot?, next: Slot?) {
        if (selection.select(channel.key) !is MovieChannelPeek.Selection.Decision.Tune) return
        tuneJob = lifecycleScope.launch {
            try {
                val tune = try { movieChannels.tune(channel) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
                if (tune == null) {
                    Toast.makeText(this@MovieChannelGuideActivity, "Nothing is playing on ${channel.name} right now. Try another channel.", Toast.LENGTH_LONG).show()
                    return@launch
                }
                if (slot != null && MovieChannelGuide.checkTune(slot.item.id, slot.startMs, slot.endMs, next?.item?.id, tune.title.id, tune.slotStartMs)
                    == MovieChannelGuide.TuneCheck.CHANGED
                ) {
                    Toast.makeText(this@MovieChannelGuideActivity, R.string.movie_guide_schedule_changed, Toast.LENGTH_LONG).show()
                    loader.forget()
                    adapter.redrawAll()
                    binding.rvMcg.post { loadVisible() }
                    return@launch
                }
                MovieChannelsActivity.rememberChannel(this@MovieChannelGuideActivity, channel.key)
                startActivity(MovieChannelsActivity.playerIntent(this@MovieChannelGuideActivity, tune, tab = tab))
            } finally {
                selection.clearPending()
            }
        }
    }

    // ---- Rows ----

    private inner class RowAdapter : RecyclerView.Adapter<Holder>() {
        var items: List<MovieChannels.Channel> = emptyList()
            private set

        init { setHasStableIds(true) }
        private val ids = MovieChannelPeek.StableIds()

        fun submit(list: List<MovieChannels.Channel>) {
            items = list
            notifyDataSetChanged()
        }

        fun rowChanged(channel: MovieChannels.Channel) {
            val i = items.indexOf(channel)
            if (i >= 0) notifyItemChanged(i, REDRAW)
        }

        fun redrawAll() = notifyItemRangeChanged(0, items.size, REDRAW)

        fun redrawVisible() {
            val first = layoutManager.findFirstVisibleItemPosition()
            val last = layoutManager.findLastVisibleItemPosition()
            if (first >= 0 && last >= first) notifyItemRangeChanged(first, last - first + 1, REDRAW)
        }

        override fun getItemId(position: Int) = ids.of(items[position].key)
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_movie_channel_guide_row, parent, false)
            // Bigger text (Settings → Accessibility): taller rows, so titles never clip.
            val boost = parent.resources.configuration.fontScale /
                android.content.res.Resources.getSystem().configuration.fontScale.coerceAtLeast(0.1f)
            if (boost > 1.01f) v.layoutParams?.let { it.height = (it.height * boost).toInt() }
            return Holder(v)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])

        override fun onViewRecycled(holder: Holder) {
            rowHolders.remove(holder)
        }
    }

    private inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        private val cell: View = view.findViewById(R.id.mcgChannelCell)
        private val kind: TextView = view.findViewById(R.id.tvMcgChannelKind)
        private val name: TextView = view.findViewById(R.id.tvMcgChannelName)
        val scroll: HorizontalScrollView = view.findViewById(R.id.mcgRowScroll)
        private val strip: LinearLayout = view.findViewById(R.id.mcgRowBlocks)
        var channel: MovieChannels.Channel? = null
            private set
        /** The blocks drawn, and their views (same order). */
        private var blocks: List<MovieChannelGuide.Block> = emptyList()
        private val views = ArrayList<View>()
        /** Set while the blocks are rebuilt: focus moving then isn't the viewer's doing. */
        private var rebuilding = false

        init {
            scroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (scroll.scrollX != sharedScrollX) scroll.scrollTo(sharedScrollX, 0)
            }
        }

        fun bind(c: MovieChannels.Channel) {
            channel = c
            kind.text = "${c.number} · " + when {
                c.kind == MovieChannels.Kind.GENRE && c.categoryId == com.iptvapp.data.moviechannels.MovieGenres.CHRISTMAS -> "HOLIDAY"
                c.kind == MovieChannels.Kind.GENRE -> "GENRE"
                c.kind == MovieChannels.Kind.SERIES -> "SERIES"
                c.kind == MovieChannels.Kind.CUSTOM -> "MY CHANNEL"
                c.kind == MovieChannels.Kind.DECADE -> "DECADE"
                else -> "MOVIES"
            }
            name.text = c.name
            cell.contentDescription = "Channel ${c.number}, ${c.name}. Watch what's on."
            cell.setOnClickListener { watch(c, null, null) }

            // Redrawing the row holding focus: park focus on the row itself meanwhile, so it doesn't
            // wander to another row (and scroll the grid), then put it back at the viewer's time.
            val hadFocus = itemView.hasFocus()
            rebuilding = true
            if (hadFocus) {
                itemView.isFocusable = true
                itemView.requestFocus()
            }
            scroll.setOnScrollChangeListener(null)
            strip.removeAllViews()
            views.clear()
            if (days.isNotEmpty()) {
                val d = day
                when (val row = loader.row(Cell(c, d.startMs))) {
                    is MovieChannelLineupLoader.Row.Loaded -> drawSlots(c, row.slots, d)
                    is MovieChannelLineupLoader.Row.Empty -> drawPlaceholder(c, d, getString(R.string.movie_guide_nothing_row), loading = false)
                    null -> drawPlaceholder(c, d, getString(R.string.movie_guide_loading_row), loading = true)
                }
                strip.minimumWidth = MovieChannelGuide.width(d, pxPerMin)
            }
            rebuilding = false
            rowHolders += this
            stickLabels()
            scroll.scrollTo(sharedScrollX, 0)
            scroll.setOnScrollChangeListener { _, x, _, _, _ -> setSharedScroll(x, scroll) }

            if (hadFocus) {
                focusAtAnchor()
                if (pendingFocus == c.key) pendingFocus = null
            } else if (pendingFocus == c.key) {
                // Just bound: not on screen yet. Focus it once it is.
                itemView.post {
                    if (pendingFocus == c.key && channel?.key == c.key && focusAtAnchor()) pendingFocus = null
                }
            }
            itemView.isFocusable = false
        }

        /** Focuses the block at the viewer's time (or the nearest); false when there's none. */
        fun focusAtAnchor(): Boolean {
            val i = MovieChannelGuide.focusIndex(blocks, anchorMs ?: nowMs)
            if (i < 0) return false
            val keep = sharedScrollX
            holdAnchor = true
            val ok = try { views[i].requestFocus() } finally { holdAnchor = false }
            // A row's scroll view brings a long film's start into view on focus; when the block was
            // already on screen, Up/Down shouldn't jerk the whole grid sideways.
            val b = blocks[i]
            if (ok && sharedScrollX != keep && b.left < keep + visibleTimeWidth() && b.left + b.width > keep) setSharedScroll(keep, null)
            return ok
        }

        fun isBlock(v: View): Boolean = v in views

        /**
         * Keeps each block's title in its visible part: a film that began off to the left shows
         * its name at the screen's edge, not out of sight at its start.
         */
        fun stickLabels() {
            val base = dp(8f)
            val keep = dp(LABEL_MIN_DP)
            for (i in views.indices) {
                val b = blocks.getOrNull(i) ?: break
                val v = views[i]
                val left = base + MovieChannelGuide.labelInset(b.left, b.width, sharedScrollX, keep + 2 * base)
                if (v.paddingLeft != left) v.setPadding(left, v.paddingTop, v.paddingRight, v.paddingBottom)
            }
        }

        /** Moves focus to the next focusable block [direction]-wards; false at the row's end. */
        fun step(focused: View, direction: Int): Boolean {
            var i = views.indexOf(focused)
            if (i < 0) return false
            i += direction
            while (i in views.indices) {
                if (blocks[i].focusable) return views[i].requestFocus()
                i += direction
            }
            return false
        }

        private fun drawSlots(c: MovieChannels.Channel, slots: List<Slot>, d: MovieChannelGuide.Day) {
            blocks = MovieChannelGuide.blocks(slots.map { it.startMs to it.endMs }, d, pxPerMin)
            val now = nowMs
            blocks.forEach { block ->
                val slot = slots[block.index]
                val v = programmeView(c, block, slot, now) { openProgramme(c, slots, block.index) }
                strip.addView(v)
                views += v
            }
        }

        /**
         * A row still loading, or with nothing scheduled: hour-long blocks, so the remote has
         * somewhere to stand at the viewer's time (one day-wide block would pull the grid to 5 a.m.).
         */
        private fun drawPlaceholder(c: MovieChannels.Channel, d: MovieChannelGuide.Day, text: String, loading: Boolean) {
            val marks = MovieChannelGuide.rulerMarks(d, 60)
            blocks = MovieChannelGuide.blocks(marks.mapIndexed { i, t -> t to (marks.getOrNull(i + 1) ?: d.endMs) }, d, pxPerMin)
            blocks.forEach { block ->
                val v = blockFrame(block, state = BlockState.FUTURE, describe = "${c.name}. $text") {
                    if (!loading) openNothing(c)
                }
                v.addView(TextView(this@MovieChannelGuideActivity).apply {
                    this.text = text
                    textSize = 12f
                    setTextColor(getColor(R.color.rack_text_muted))
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                strip.addView(v)
                views += v
            }
        }

        private fun programmeView(c: MovieChannels.Channel, block: MovieChannelGuide.Block, slot: Slot, now: Long, onPick: () -> Unit): View {
            val onNow = slot.contains(now)
            val past = slot.endMs <= now
            val fmt = android.text.format.DateFormat.getTimeFormat(this@MovieChannelGuideActivity)
            val title = MovieChannelPeek.titleOf(slot.item)
            val whenText = when {
                onNow -> "on now, ${MovieChannelGuide.durationLabel(slot.endMs - now)} left"
                past -> "ended"
                else -> "starts ${fmt.format(Date(slot.startMs))}"
            }
            val v = blockFrame(
                block, if (onNow) BlockState.NOW else if (past) BlockState.PAST else BlockState.FUTURE,
                describe = "${c.name}. $title. ${fmt.format(Date(slot.startMs))} to ${fmt.format(Date(slot.endMs))}, $whenText.",
                onPick = onPick,
            )
            val wide = block.width >= dp(90f)
            if (block.width >= dp(36f)) {
                if (wide) v.addView(TextView(this@MovieChannelGuideActivity).apply {
                    textSize = 11f
                    typeface = ResourcesCompat.getFont(context, R.font.barlow_condensed_semibold)
                    letterSpacing = 0.08f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    if (onNow) {
                        text = "● ON NOW · ${((slot.endMs - now + 59_999) / 60_000)} MIN LEFT"
                        com.iptvapp.util.AccentText.apply(this, accent.start, accent.end)
                    } else {
                        text = "${fmt.format(Date(slot.startMs))} – ${fmt.format(Date(slot.endMs))}"
                        setTextColor(getColor(R.color.rack_text_muted))
                    }
                })
                v.addView(TextView(this@MovieChannelGuideActivity).apply {
                    text = title
                    textSize = 13f
                    typeface = ResourcesCompat.getFont(context, R.font.barlow_semibold)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(getColor(if (past) R.color.rack_text_secondary else R.color.rack_text))
                    setPadding(0, dp(2f), 0, dp(2f))
                })
                if (onNow) v.addView(ProgressBar(this@MovieChannelGuideActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 1000
                    progress = (slot.progressMs(now) * 1000 / (slot.endMs - slot.startMs).coerceAtLeast(1L)).toInt()
                    RackAccent.paintProgress(this, accent)
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3f))
                })
            }
            return v
        }

        /** An empty block of [block]'s width, focusable and tappable, drawn for its [state]. */
        private fun blockFrame(block: MovieChannelGuide.Block, state: BlockState, describe: String, onPick: () -> Unit): LinearLayout =
            LinearLayout(this@MovieChannelGuideActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8f), dp(5f), dp(8f), dp(5f))
                background = blockBackground(state)
                isClickable = true
                isFocusable = block.focusable
                contentDescription = describe
                layoutParams = LinearLayout.LayoutParams(block.width.coerceAtLeast(1), ViewGroup.LayoutParams.MATCH_PARENT)
                setOnClickListener { onPick() }
                setOnFocusChangeListener { _, has ->
                    if (!has || rebuilding) return@setOnFocusChangeListener
                    focusedKey = channel?.key
                    if (!holdAnchor) anchorMs = GuideFocus.anchorAfterFocus(anchorMs, block.startMs, block.endMs, nowMs)
                }
            }
    }

    private enum class BlockState { PAST, NOW, FUTURE }

    /** A block's look: on now in the accent, past dimmed, later plain; focus a light outline. Inset so blocks don't touch. */
    private fun blockBackground(state: BlockState): android.graphics.drawable.Drawable {
        val r = dp(3f).toFloat()
        fun wash(c: Int, alpha: Int) = android.graphics.Color.argb(alpha, android.graphics.Color.red(c), android.graphics.Color.green(c), android.graphics.Color.blue(c))
        fun shape(fill: IntArray, edge: Int, strokeDp: Float = 1f) = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, fill).apply {
            cornerRadius = r
            setStroke(dp(strokeDp).coerceAtLeast(1), edge)
        }
        val rest = when (state) {
            BlockState.NOW -> shape(accent.stops.map { wash(it, 70) }.toIntArray(), accent.start)
            BlockState.PAST -> shape(intArrayOf(getColor(R.color.rack_bg), getColor(R.color.rack_bg)), getColor(R.color.rack_border))
            BlockState.FUTURE -> shape(intArrayOf(getColor(R.color.rack_surface), getColor(R.color.rack_surface)), getColor(R.color.rack_border))
        }
        val ring = shape(intArrayOf(getColor(R.color.rack_focus_fill), getColor(R.color.rack_focus_fill)), getColor(R.color.rack_focus_ring), 2f)
        val pressed = GradientDrawable().apply { cornerRadius = r; setColor(getColor(R.color.rack_pressed)) }
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), ring)
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), rest)
        }
        return InsetDrawable(states, dp(1f), dp(4f), dp(1f), dp(4f))
    }

    companion object {
        /** Optional: a channel key to bring into view and focus (View in Guide from search). */
        const val EXTRA_FOCUS_CHANNEL = "mcg_focus_channel"
        /** Optional, with [EXTRA_FOCUS_CHANNEL]: the time (ms) to show, on its schedule day. */
        const val EXTRA_FOCUS_TIME = "mcg_focus_time"
        private const val REDRAW = "redraw"
        private const val READ_AHEAD = 2
        /** How far in from the left a time scrolled to sits. */
        private const val SCROLL_LEAD_DP = 90f
        /** The narrowest a pinned title gets before it stops following the screen edge. */
        private const val LABEL_MIN_DP = 72f
        private const val SCROLL_SETTLE_MS = 150L
        private const val STATE_DAY = "mcg_day"
        private const val STATE_ANCHOR = "mcg_anchor"
        private const val STATE_FOCUS = "mcg_focus"
    }
}
