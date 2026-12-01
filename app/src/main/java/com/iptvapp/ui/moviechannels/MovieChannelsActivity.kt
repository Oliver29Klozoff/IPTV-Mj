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

        lifecycleScope.launch {
            val accent = com.iptvapp.util.RackAccent.load(prefs)
            binding.tvMovieChannelsTitle.setTextColor(accent.start)
            adapter.accent = accent.start
            val channels = try { movieChannels.channels() } catch (_: Exception) { emptyList() }
            if (channels.isEmpty()) {
                binding.tvMovieChannelsEmpty.text =
                    "No movie or series categories yet. Movie Channels are made from your provider's Movies and Series: refresh the catalog in Settings, then come back."
                return@launch
            }
            binding.tvMovieChannelsEmpty.visibility = View.GONE
            adapter.submit(channels)
            // Back from the player: focus the channel last watched, so the remote is where you left it.
            val last = lastChannel(this@MovieChannelsActivity)
            val at = channels.indexOfFirst { it.key == last }.coerceAtLeast(0)
            binding.rvMovieChannels.scrollToPosition(at)
            binding.rvMovieChannels.post {
                binding.rvMovieChannels.findViewHolderForAdapterPosition(at)?.itemView?.requestFocus()
            }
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
            startActivity(playerIntent(this@MovieChannelsActivity, tune))
        }
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
        var accent = 0
        private var channels: List<MovieChannels.Channel> = emptyList()
        private val airings = HashMap<String, MovieChannels.Airing?>()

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

            fun bind(channel: MovieChannels.Channel) {
                b.tvMcNumber.text = channel.number.toString()
                b.tvMcChannel.text = (if (channel.kind == MovieChannels.Kind.SERIES) "SERIES · " else "MOVIES · ") + channel.name.uppercase()
                if (accent != 0) b.pbMcNow.progressTintList = android.content.res.ColorStateList.valueOf(accent)
                b.root.setOnClickListener { play(channel) }
                b.root.contentDescription = null
                val now = System.currentTimeMillis()
                val held = airings[channel.key]
                // A held airing that has ended is looked up again; a current one shows straight away.
                if (held != null && held.now.contains(now)) show(channel, held) else {
                    if (held == null) showLoading()
                    job?.cancel()
                    job = lifecycleScope.launch {
                        val airing = try { movieChannels.airing(channel) } catch (_: Exception) { null }
                        airings[channel.key] = airing
                        if (bindingAdapterPosition != RecyclerView.NO_POSITION && channels.getOrNull(bindingAdapterPosition) == channel) {
                            if (airing == null) showNothing() else show(channel, airing)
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

            private fun showNothing() {
                b.tvMcNow.text = "Nothing to show on this channel"
                b.tvMcNext.text = ""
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
                b.root.contentDescription = "Channel ${channel.number}, ${channel.name}. Now: $title, $leftMin minutes left."
                val poster = slot.item.poster
                if (poster.isNullOrBlank()) Glide.with(b.ivMcPoster).clear(b.ivMcPoster)
                else Glide.with(b.ivMcPoster).load(poster).into(b.ivMcPoster)
            }
        }
    }

    companion object {
        private const val REFRESH = "refresh"
        private const val PREFS = "movie_channels"
        private const val KEY_LAST = "last_channel"

        fun lastChannel(context: Context): String? =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST, null)

        fun rememberChannel(context: Context, key: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LAST, key).apply()
        }

        /** The full-screen player joining [tune]'s title part-way through. */
        fun playerIntent(context: Context, tune: MovieChannels.Tune, zap: Boolean = false): Intent =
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
                putExtra(MovieChannels.EXTRA_ZAP, zap)
            }
    }
}
