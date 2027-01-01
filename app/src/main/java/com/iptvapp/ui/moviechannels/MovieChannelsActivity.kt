package com.iptvapp.ui.moviechannels

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.databinding.ActivityMovieChannelsBinding
import com.iptvapp.databinding.ItemMovieChannelBinding
import com.iptvapp.ui.player.PlayerActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Movie Channels: every movie and series category of the main provider as a channel that's always
 * playing something (see [MovieChannels]). A row shows what's on now and next; picking it joins
 * the title part-way through in the full-screen player, where Up/Down and CH+/- change channel.
 */
@AndroidEntryPoint
class MovieChannelsActivity : com.iptvapp.ui.MktvActivity() {

    @Inject lateinit var movieChannels: MovieChannels
    @Inject lateinit var prefs: PreferencesManager

    private lateinit var binding: ActivityMovieChannelsBinding
    private val adapter = Adapter()
    private var tuneJob: Job? = null
    /** How many of My Channels there are (on or off): the My Channels button shows when there are any. */
    private var customCount = 0

    /** Back from creating, editing or managing My Channels: show My Channels, on the channel touched. */
    private val myChannels = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val id = result.data?.getStringExtra(CustomChannelEditorActivity.EXTRA_ID)
        if (id != null) {
            tab = MovieChannels.MY_CHANNELS
            saveTab(this, MovieChannels.MY_CHANNELS)
            rememberChannel(this, id)
        }
        load(focusRow = id != null)
    }

    /** Back from Movie Channel Preferences: list again (a decade channel may have come or gone). */
    private val smartPrefs = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) {
        load(focusRow = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMovieChannelsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        binding.btnMovieChannelsBack.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        binding.rvMovieChannels.layoutManager = LinearLayoutManager(this)
        binding.rvMovieChannels.adapter = adapter
        binding.rvMovieChannels.itemAnimator = null

        // A narrow phone: the header's buttons need the room, so the one-line title stays and the
        // description goes (as on the guide), keeping the list on screen.
        if (resources.configuration.screenWidthDp < 480) binding.tvMovieChannelsSubtitle.visibility = View.GONE
        binding.btnMovieChannelsGuide.setOnClickListener {
            saveLayout(this, com.iptvapp.data.moviechannels.MovieChannelGuide.Layout.GRID)
            startActivity(Intent(this, MovieChannelGuideActivity::class.java))
            finish()
        }
        showUsOnly()
        binding.btnMovieChannelsUsOnly.setOnClickListener {
            movieChannels.usOnly = !movieChannels.usOnly
            showUsOnly()
            // Roost's other groups load once they are wanted.
            movieChannels.refreshExtrasIfNeeded()
            // Focus stays on the switch, so it can be flipped back straight away.
            load(focusRow = false)
        }
        binding.btnMovieChannelsRefresh.setOnClickListener {
            if (movieChannels.refreshing.value) return@setOnClickListener
            Toast.makeText(this, "Refreshing movies and series…", Toast.LENGTH_SHORT).show()
            movieChannels.refresh()
        }
        // Other providers' movies and series, if they never downloaded or are a day old.
        movieChannels.refreshExtrasIfNeeded()
        // Smart Channels catch up (new movies, more details checked) in the background.
        movieChannels.refreshSmartSoon()
        // The refresh carries on without this screen (turning the phone mid-way keeps it going).
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                launch {
                    movieChannels.refreshing.collect { busy ->
                        binding.btnMovieChannelsRefresh.alpha = if (busy) 0.4f else 1f
                        binding.btnMovieChannelsRefresh.contentDescription =
                            if (busy) "Refreshing movies and series" else "Refresh movies and series"
                    }
                }
                launch {
                    movieChannels.refreshed.collect { message ->
                        Toast.makeText(this@MovieChannelsActivity, message, Toast.LENGTH_LONG).show()
                    }
                }
                launch {
                    movieChannels.roostProgress.collect { at ->
                        binding.tvMovieChannelsRoost.visibility = if (at == null) View.GONE else View.VISIBLE
                        if (at != null) binding.tvMovieChannelsRoost.text = "Loading your Roost library: group ${minOf(at.first + 1, at.second)} of ${at.second}"
                    }
                }
                // A refresh finished (here or while the player was up): list the channels again.
                movieChannels.generation.collect { gen ->
                    if (loadedGeneration != -1 && gen != loadedGeneration) load(focusRow = false)
                }
            }
        }
        lifecycleScope.launch {
            val accent = com.iptvapp.util.RackAccent.load(prefs)
            binding.tvMovieChannelsTitle.setTextColor(accent.start)
            adapter.accent = accent.start
            load(focusRow = true)
        }
        // What's on moves with the clock: refresh the rows every minute while the screen shows.
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                while (true) {
                    delay(60_000L)
                    adapter.refreshAll()
                }
            }
        }
    }

    private fun showUsOnly() {
        val on = movieChannels.usOnly
        binding.btnMovieChannelsUsOnly.text = if (com.iptvapp.ui.cinematic.CinePhone.on(this)) getString(if (on) com.iptvapp.R.string.cp_us_on else com.iptvapp.R.string.cp_us_off) else
            if (resources.configuration.screenWidthDp < 480) (if (on) "US · ON" else "US · OFF") else if (on) "US ONLY · ON" else "US ONLY · OFF"
        binding.btnMovieChannelsUsOnly.contentDescription =
            if (on) "US only is on: just categories tagged US or English. Select to show every category."
            else "US only is off: every category. Select to show just categories tagged US or English."
    }

    private var loadJob: Job? = null
    /** Which refresh the rows were listed after ([MovieChannels.generation]); -1 before the first listing. */
    private var loadedGeneration = -1
    private var allChannels: List<MovieChannels.Channel> = emptyList()
    /** The genre tab showing (a genre id), or null for All. */
    private var tab: String? = null

    /** Lists the channels; [focusRow] puts focus on the channel last watched. */
    private fun load(focusRow: Boolean) {
        loadedGeneration = movieChannels.generation.value
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val channels = try { movieChannels.channels() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { emptyList() }
            customCount = try { movieChannels.customDefinitions().size }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { 0 }
            allChannels = channels
            // A genre channel plays different films once US only changes: look everything up again.
            adapter.forgetAirings()
            val tabs = MovieChannels.tabs(channels)
            // The tab picked last time, unless that genre is gone (Christmas after the season).
            tab = savedTab(this@MovieChannelsActivity)?.takeIf { id -> tabs.any { it.id == id } }
            buildTabs(tabs)
            if (channels.isEmpty()) {
                adapter.submit(emptyList())
                binding.tvMovieChannelsEmpty.visibility = View.VISIBLE
                binding.tvMovieChannelsEmpty.text =
                    if (movieChannels.usOnly) "No categories tagged US or English. Select US ONLY at the top to show every category, or select Refresh to download your movies and series again."
                    else "No movie or series categories yet. Movie Channels are made from your provider's Movies and Series: select Refresh at the top to download them."
                return@launch
            }
            binding.tvMovieChannelsEmpty.visibility = View.GONE
            showTab(focusRow)
        }
    }

    /** The rows for the tab showing; [focusRow] focuses the channel last watched (or the first). */
    private fun showTab(focusRow: Boolean) {
        val channels = MovieChannels.channelsInTab(allChannels, tab)
        adapter.submit(channels)
        // Back from the player: focus the channel last watched, so the remote is where you left it.
        val last = lastChannel(this)
        val at = channels.indexOfFirst { it.key == last }.coerceAtLeast(0)
        binding.rvMovieChannels.scrollToPosition(if (focusRow) at else 0)
        if (focusRow) binding.rvMovieChannels.post {
            binding.rvMovieChannels.findViewHolderForAdapterPosition(at)?.itemView?.requestFocus()
        }
    }

    /**
     * My Channels and Preferences first, then ＋ Create channel beside All, then one tab per genre channel (My Channels'
     * own tab first among them). The tabs are left out when there are no genre or custom channels.
     */
    private fun buildTabs(genres: List<com.iptvapp.data.moviechannels.MovieGenres.Genre>) {
        val row = binding.rowMovieChannelTabs
        val focusedTag = currentFocus?.takeIf { it.parent === row }?.tag
        row.removeAllViews()
        binding.scrollMovieChannelTabs.visibility = View.VISIBLE
        val dp = resources.displayMetrics.density
        if (customCount > 0) row.addView(actionChip("✎ MY CHANNELS", ACTION_MANAGE, "Manage my channels: edit, reorder, turn off or delete", primary = false) {
            myChannels.launch(CustomChannelsActivity.intent(this))
        })
        row.addView(actionChip("⚙ PREFERENCES", ACTION_PREFS, "Movie Channel Preferences: release years, decades, quality, decade channels and Not Interested", primary = false) {
            smartPrefs.launch(MovieChannelPrefsActivity.intent(this))
        })
        // Create sits right before All, so it's next to the channels it adds to.
        row.addView(actionChip("＋ CREATE CHANNEL", ACTION_CREATE, "Create your own channel", primary = true) {
            if (customCount >= com.iptvapp.data.moviechannels.CustomChannel.MAX_CHANNELS) {
                Toast.makeText(this, "You can have up to ${com.iptvapp.data.moviechannels.CustomChannel.MAX_CHANNELS} channels. Delete one in My Channels to make another.", Toast.LENGTH_LONG).show()
            } else MovieChannelTips.chooseKind(this,
                smart = { myChannels.launch(SmartChannelEditorActivity.createIntent(this)) },
                picked = { myChannels.launch(CustomChannelEditorActivity.createIntent(this)) })
        })
        if (genres.isNotEmpty()) (listOf<Pair<String?, String>>(null to "All") + genres.map { it.id to it.name }).forEach { (id, name) ->
            val chip = android.widget.TextView(this).apply {
                text = name.uppercase()
                tag = id
                isFocusable = true
                isClickable = true
                gravity = android.view.Gravity.CENTER
                minHeight = (44 * dp).toInt()
                setPadding((16 * dp).toInt(), 0, (16 * dp).toInt(), 0)
                setBackgroundResource(com.iptvapp.R.drawable.rack_row_bg)
                typeface = androidx.core.content.res.ResourcesCompat.getFont(context, com.iptvapp.R.font.barlow_condensed_semibold)
                letterSpacing = 0.06f
                textSize = 15f
                contentDescription = "$name tab"
                setOnClickListener {
                    if (tab == id) return@setOnClickListener
                    tab = id
                    saveTab(this@MovieChannelsActivity, id)
                    styleTabs()
                    showTab(focusRow = false)
                }
            }
            row.addView(chip, android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (8 * dp).toInt() })
        }
        styleTabs()
        if (focusedTag != null) for (i in 0 until row.childCount) {
            if (row.getChildAt(i).tag == focusedTag) { row.getChildAt(i).requestFocus(); break }
        }
    }

    /** A button in the tab row (Create, My Channels): not a tab, so never shown as selected. */
    private fun actionChip(label: String, tag: String, desc: String, primary: Boolean, onClick: () -> Unit) = android.widget.TextView(this).apply {
        val dp = resources.displayMetrics.density
        text = label
        this.tag = tag
        isFocusable = true
        isClickable = true
        gravity = android.view.Gravity.CENTER
        minHeight = (44 * dp).toInt()
        setPadding((16 * dp).toInt(), 0, (16 * dp).toInt(), 0)
        if (primary) {
            setBackgroundResource(com.iptvapp.R.drawable.cc_primary_bg)
            setTextColor(getColor(com.iptvapp.R.color.rack_bg))
            typeface = androidx.core.content.res.ResourcesCompat.getFont(context, com.iptvapp.R.font.barlow_condensed_bold)
        } else {
            setBackgroundResource(com.iptvapp.R.drawable.rack_row_bg)
            setTextColor(getColor(com.iptvapp.R.color.rack_text))
            typeface = androidx.core.content.res.ResourcesCompat.getFont(context, com.iptvapp.R.font.barlow_condensed_semibold)
        }
        letterSpacing = 0.06f
        textSize = 15f
        contentDescription = desc
        setOnClickListener { onClick() }
        layoutParams = android.widget.LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = (8 * dp).toInt() }
    }

    /** The tab showing is in the accent colour and marked selected; the rest are muted. */
    private fun styleTabs() {
        val row = binding.rowMovieChannelTabs
        val on = if (adapter.accent != 0) adapter.accent else getColor(com.iptvapp.R.color.oled_cyan_primary)
        val off = getColor(com.iptvapp.R.color.rack_text_secondary)
        for (i in 0 until row.childCount) {
            val chip = row.getChildAt(i) as android.widget.TextView
            if (chip.tag == ACTION_CREATE || chip.tag == ACTION_MANAGE || chip.tag == ACTION_PREFS) continue
            val selected = chip.tag == tab
            chip.isSelected = selected
            chip.setTextColor(if (selected) on else off)
            androidx.core.view.ViewCompat.setStateDescription(chip, if (selected) "Selected" else null)
            val phone = com.iptvapp.ui.cinematic.CinePhone.on(this)
            if (selected) binding.scrollMovieChannelTabs.postDelayed({
                // On a phone in Cinematic the row starts with a whole chip, the one before the chosen
                // one (a moment later: the skin sets their words first, which makes them narrower).
                val before = if (phone) row.getChildAt(row.indexOfChild(chip) - 1)?.left else null
                binding.scrollMovieChannelTabs.smoothScrollTo(before ?: (chip.left - chip.width).coerceAtLeast(0), 0)
            }, if (phone) 120L else 0L)
        }
    }

    private fun play(channel: MovieChannels.Channel) {
        if (tuneJob?.isActive == true) return
        tuneJob = lifecycleScope.launch {
            val tune = try { movieChannels.tune(channel) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { null }
            // Left this screen while the channel loaded: don't open the player behind your back.
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return@launch
            if (tune == null) {
                Toast.makeText(this@MovieChannelsActivity, "Nothing is playing on ${channel.name} right now. Try another channel.", Toast.LENGTH_LONG).show()
                return@launch
            }
            rememberChannel(this@MovieChannelsActivity, channel.key)
            startActivity(playerIntent(this@MovieChannelsActivity, tune, tab = tab))
        }
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
        var accent = 0
        private var channels: List<MovieChannels.Channel> = emptyList()
        // By channel, not key: an edited channel of My Channels is a different one (its revision).
        private val airings = HashMap<MovieChannels.Channel, MovieChannels.Airing?>()

        fun forgetAirings() = airings.clear()

        fun submit(list: List<MovieChannels.Channel>) {
            channels = list
            notifyDataSetChanged()
        }

        fun refreshAll() {
            notifyItemRangeChanged(0, channels.size, REFRESH)
        }

        override fun getItemCount() = channels.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemMovieChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(channels[position])

        override fun onViewRecycled(holder: Holder) {
            holder.job?.cancel()
        }

        inner class Holder(val b: ItemMovieChannelBinding) : RecyclerView.ViewHolder(b.root) {
            var job: Job? = null
            /** The number's own colour, taken before any channel is shown (rows are reused). */
            private val numberColor: Int = b.tvMcNumber.currentTextColor

            fun bind(channel: MovieChannels.Channel) {
                b.tvMcNumber.text = channel.number.toString()
                val label = when {
                    channel.categoryId == com.iptvapp.data.moviechannels.MovieGenres.CHRISTMAS && channel.kind == MovieChannels.Kind.GENRE -> "HOLIDAY · "
                    channel.kind == MovieChannels.Kind.GENRE -> "GENRE · "
                    channel.kind == MovieChannels.Kind.SERIES -> "SERIES · "
                    channel.kind == MovieChannels.Kind.CUSTOM -> "MY CHANNEL · "
                    channel.kind == MovieChannels.Kind.DECADE -> "DECADE · "
                    else -> "MOVIES · "
                }
                val custom = channel.custom
                b.tvMcChannel.text = if (com.iptvapp.ui.cinematic.CinePhone.on(b.root.context))
                    label.lowercase().replaceFirstChar(Char::uppercase) + (custom?.let { it.icon + " " } ?: "") + channel.name
                else label + (custom?.let { it.icon + " " } ?: "") + channel.name.uppercase()
                // My Channels show their colour on the number; the others keep the theme's.
                if (custom != null) b.tvMcNumber.setTextColor(custom.color)
                else b.tvMcNumber.setTextColor(numberColor)
                // Hold (long-press, or hold OK on a remote) to edit one of My Channels.
                if (custom != null) b.root.setOnLongClickListener {
                    myChannels.launch(if (custom.isSmart) SmartChannelEditorActivity.editIntent(this@MovieChannelsActivity, custom.id)
                        else CustomChannelEditorActivity.editIntent(this@MovieChannelsActivity, custom.id))
                    true
                } else if (MovieChannels.usesPreferences(channel)) b.root.setOnLongClickListener {
                    // Hold a regular movie channel: its own Movie Channel Preferences.
                    smartPrefs.launch(MovieChannelPrefsActivity.channelIntent(this@MovieChannelsActivity, channel))
                    true
                } else {
                    b.root.setOnLongClickListener(null)
                    b.root.isLongClickable = false
                }
                if (accent != 0) b.pbMcNow.progressTintList = android.content.res.ColorStateList.valueOf(accent)
                b.root.setOnClickListener { play(channel) }
                b.root.contentDescription = null
                val now = System.currentTimeMillis()
                val held = airings[channel]
                // A held airing that has ended is looked up again; a current one shows straight away.
                if (held != null && held.now.contains(now)) show(channel, held) else {
                    if (held == null) showLoading()
                    job?.cancel()
                    job = lifecycleScope.launch {
                        // Closed meanwhile: there is no row to fill in any more (loading its picture would crash).
                        val airing = try { movieChannels.airing(channel) } catch (e: Exception) { com.iptvapp.util.rethrowIfCancelled(e); null }
                        airings[channel] = airing
                        if (bindingAdapterPosition != RecyclerView.NO_POSITION && channels.getOrNull(bindingAdapterPosition) == channel) {
                            if (airing == null) showNothing(channel) else show(channel, airing)
                        }
                    }
                }
            }

            private fun showLoading() {
                b.tvMcNow.text = "Loading what's on…"
                b.tvMcNext.text = ""
                b.pbMcNow.progress = 0
                Glide.with(b.ivMcPoster).clear(b.ivMcPoster)
            }

            private fun showNothing(channel: MovieChannels.Channel) {
                // The preferences left nothing: say so, and how to fix it (never quietly ignore them).
                val filtered = movieChannels.emptiedByPreferences(channel)
                b.tvMcNow.text = if (filtered) "No movies match your Movie Channel Preferences" else "Nothing to show on this channel"
                b.tvMcNext.text = if (filtered) "Hold to change this channel's preferences, or open ⚙ Preferences." else ""
                b.root.contentDescription = "Channel ${channel.number}, ${channel.name}. " +
                    if (filtered) "No movies match your Movie Channel Preferences. Hold to change them." else "Nothing to show."
                b.pbMcNow.progress = 0
                Glide.with(b.ivMcPoster).clear(b.ivMcPoster)
            }

            private fun show(channel: MovieChannels.Channel, airing: MovieChannels.Airing) {
                val now = System.currentTimeMillis()
                val slot = airing.now
                val title = slot.item.seriesName?.let { "$it · ${slot.item.name}" } ?: slot.item.name
                b.tvMcNow.text = title
                val total = (slot.endMs - slot.startMs).coerceAtLeast(1L)
                b.pbMcNow.progress = (slot.progressMs(now) * 1000 / total).toInt()
                val leftMin = ((slot.endMs - now) / 60_000L).coerceAtLeast(1L)
                val next = airing.next
                val fmt = android.text.format.DateFormat.getTimeFormat(b.root.context)
                b.tvMcNext.text = buildString {
                    append("$leftMin min left")
                    if (next != null) {
                        append("  ·  Next ")
                        append(fmt.format(java.util.Date(next.startMs)))
                        append(": ")
                        append(next.item.seriesName?.let { "$it · ${next.item.name}" } ?: next.item.name)
                    }
                }
                b.root.contentDescription = "Channel ${channel.number}, ${channel.name}. Now: $title, $leftMin minutes left." +
                    if (channel.custom != null) " Hold to edit." else if (MovieChannels.usesPreferences(channel)) " Hold for this channel's preferences." else ""
                val poster = slot.item.poster
                if (poster.isNullOrBlank()) Glide.with(b.ivMcPoster).clear(b.ivMcPoster)
                else Glide.with(b.ivMcPoster).load(poster).into(b.ivMcPoster)
            }
        }
    }

    companion object {
        private const val REFRESH = "refresh"
        private const val ACTION_CREATE = "action:create"
        private const val ACTION_MANAGE = "action:manage"
        private const val ACTION_PREFS = "action:prefs"
        private const val PREFS = "movie_channels"
        private const val KEY_LAST = "last_channel"
        private const val KEY_TAB = "tab"
        private const val KEY_LAYOUT = "layout"

        /** How Movie Channels opens: the channel list (the default) or the programme guide. */
        fun savedLayout(context: Context): com.iptvapp.data.moviechannels.MovieChannelGuide.Layout =
            com.iptvapp.data.moviechannels.MovieChannelGuide.layoutOf(
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAYOUT, null)
            )

        fun saveLayout(context: Context, layout: com.iptvapp.data.moviechannels.MovieChannelGuide.Layout) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LAYOUT, layout.name).apply()
        }

        /** Opens Movie Channels the way it was last shown: the list or the guide. */
        fun openIntent(context: Context): Intent = Intent(
            context,
            if (savedLayout(context) == com.iptvapp.data.moviechannels.MovieChannelGuide.Layout.GRID) MovieChannelGuideActivity::class.java
            else MovieChannelsActivity::class.java,
        )

        /** The genre tab picked last (a genre id), or null for All. */
        fun savedTab(context: Context): String? =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TAB, null)

        fun saveTab(context: Context, tab: String?) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_TAB, tab).apply()
        }

        fun lastChannel(context: Context): String? =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST, null)

        fun rememberChannel(context: Context, key: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LAST, key).apply()
        }

        /** The full-screen player joining [tune]'s title part-way through. */
        fun playerIntent(context: Context, tune: MovieChannels.Tune, zap: Boolean = false, tab: String? = null): Intent =
            Intent(context, PlayerActivity::class.java).apply {
                putExtra("stream_url", tune.url)
                putExtra("stream_title", tune.title.seriesName?.let { "$it · ${tune.title.name}" } ?: tune.title.name)
                // No movie id: a channel's title isn't one you started, so it never lands in
                // Continue Watching or your progress.
                putExtra("stream_id", -1)
                putExtra("is_vod", true)
                putExtra("resume_ms", tune.offsetMs)
                putExtra(MovieChannels.EXTRA_CHANNEL, tune.channel.key)
                putExtra(MovieChannels.EXTRA_SLOT_START, tune.slotStartMs)
                putExtra(MovieChannels.EXTRA_SLOT_END, tune.slotEndMs)
                putExtra(MovieChannels.EXTRA_TITLE, MovieChannels.titleBundle(tune.title))
                // Start from beginning / Play now: saved by the player once the title plays.
                tune.shift?.let {
                    putExtra(MovieChannels.EXTRA_SHIFT_DELAY, it.delayMs)
                    putExtra(MovieChannels.EXTRA_SHIFT_SEQ, it.seq)
                    putExtra(MovieChannels.EXTRA_SHIFT_SCOPE, it.scope)
                }
                putExtra(MovieChannels.EXTRA_ZAP, zap)
                // Up/Down in the player stays inside this genre tab.
                if (tab != null) putExtra(MovieChannels.EXTRA_TAB, tab)
            }
    }
}
