package com.iptvapp.ui.player

import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.R
import com.iptvapp.data.moviechannels.MovieChannelPeek
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.util.QuickPeek
import com.iptvapp.util.RackAccent
import java.text.DateFormat
import java.util.Date

/**
 * Movie Channels Quick Peek's rows, in the live Quick Peek's row layout (item_quick_peek): number,
 * channel name, PLAYING, the title on now with the time left and a progress bar, and what's next.
 * No artwork: browsing downloads no posters. A tab change replaces the list; a schedule answer or
 * the clock rebinds just the changed rows with [PAYLOAD_SHOWS].
 */
class MovieChannelPeekAdapter(
    private val entryFor: (MovieChannels.Channel) -> MovieChannelPeek.Entry?,
    private val onPick: (MovieChannels.Channel) -> Unit,
    private val onHighlight: (MovieChannels.Channel, Int) -> Unit,
    /** Held (long-press, or OK held on a remote): Not Interested in what's on. */
    private val onHold: (MovieChannels.Channel) -> Unit = {},
) : RecyclerView.Adapter<MovieChannelPeekAdapter.ViewHolder>() {

    private val ids = MovieChannelPeek.StableIds()
    private var rows: List<MovieChannels.Channel> = emptyList()
    private var playing: String? = null
    private var accent = RackAccent.Accent(0xFF06B6D4.toInt(), null)
    private var nowMs: Long = System.currentTimeMillis()

    init { setHasStableIds(true) }

    val items: List<MovieChannels.Channel> get() = rows

    fun submit(list: List<MovieChannels.Channel>, playingKey: String?) {
        rows = list
        playing = playingKey
        nowMs = System.currentTimeMillis()
        notifyDataSetChanged()
    }

    /** One channel's schedule arrived. */
    fun showsChanged(channel: MovieChannels.Channel) {
        nowMs = System.currentTimeMillis()
        val i = rows.indexOf(channel)
        if (i >= 0) notifyItemChanged(i, PAYLOAD_SHOWS)
    }

    /** The clock moved on: progress and time left for rows [range]. */
    fun tick(range: IntRange) {
        nowMs = System.currentTimeMillis()
        if (range.isEmpty() || rows.isEmpty()) return
        val to = range.last.coerceAtMost(rows.lastIndex)
        if (to >= range.first) notifyItemRangeChanged(range.first, to - range.first + 1, PAYLOAD_SHOWS)
    }

    fun setAccent(value: RackAccent.Accent) {
        accent = value
        notifyDataSetChanged()
    }

    fun positionOf(key: String?): Int = if (key == null) -1 else rows.indexOfFirst { it.key == key }

    override fun getItemCount() = rows.size

    override fun getItemId(position: Int): Long = ids.of(rows[position].key)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(
        LayoutInflater.from(parent.context).inflate(R.layout.item_quick_peek, parent, false)
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(rows[position], full = true)

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        holder.bind(rows[position], full = payloads.isEmpty() || payloads.any { it != PAYLOAD_SHOWS })
    }

    inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val num: TextView = view.findViewById(R.id.tvPeekNum)
        private val name: TextView = view.findViewById(R.id.tvPeekName)
        private val playingBadge: TextView = view.findViewById(R.id.tvPeekPlaying)
        private val now: TextView = view.findViewById(R.id.tvPeekNow)
        private val left: TextView = view.findViewById(R.id.tvPeekLeft)
        private val progress: ProgressBar = view.findViewById(R.id.peekProgress)
        private val next: TextView = view.findViewById(R.id.tvPeekNext)

        init {
            // No artwork and no favorites on Movie Channels.
            view.findViewById<View>(R.id.ivPeekLogo).visibility = View.GONE
            view.findViewById<View>(R.id.tvPeekFav).visibility = View.GONE
            view.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onPick(rows[pos])
            }
            view.setOnLongClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onHold(rows[pos])
                true
            }
            view.setOnFocusChangeListener { _, hasFocus ->
                val pos = bindingAdapterPosition
                if (hasFocus && pos != RecyclerView.NO_POSITION) onHighlight(rows[pos], pos)
            }
        }

        fun bind(channel: MovieChannels.Channel, full: Boolean) {
            val ctx = itemView.context
            val isPlaying = channel.key == playing
            if (full) {
                num.text = channel.number.toString()
                name.text = channel.name
                playingBadge.visibility = if (isPlaying) View.VISIBLE else View.GONE
                playingBadge.setTextColor(accent.start)
                RackAccent.paintProgress(progress, accent)
                itemView.background = background(isPlaying)
            }
            val entry = entryFor(channel)
            val at = nowMs
            when (entry) {
                is MovieChannelPeek.Entry.On -> {
                    val show = entry.shows.now
                    now.text = show.title
                    left.text = QuickPeek.remainingLabel(QuickPeek.minutesLeft(show.endMs, at))
                    left.visibility = View.VISIBLE
                    progress.progress = QuickPeek.progress(show.startMs, show.endMs, at)
                    progress.visibility = View.VISIBLE
                    val after = entry.shows.next
                    if (after != null) {
                        next.text = ctx.getString(R.string.quick_peek_next, clock(after.startMs), after.title)
                        next.visibility = View.VISIBLE
                    } else next.visibility = View.GONE
                }
                is MovieChannelPeek.Entry.Unavailable -> {
                    now.text = ctx.getString(R.string.movie_peek_nothing_on)
                    left.visibility = View.GONE
                    progress.visibility = View.INVISIBLE
                    next.visibility = View.GONE
                }
                null -> {
                    now.text = ctx.getString(R.string.movie_peek_loading_row)
                    left.visibility = View.GONE
                    progress.visibility = View.INVISIBLE
                    next.visibility = View.GONE
                }
            }
            itemView.contentDescription = MovieChannelPeek.describe(channel, entry, isPlaying, at)
        }

        // As the live Quick Peek's rows: the remote's focus ring when highlighted, an accent outline when playing.
        private fun background(isPlaying: Boolean): StateListDrawable {
            val ctx = itemView.context
            val d = ctx.resources.displayMetrics.density
            fun card(fill: Int, stroke: Int, strokeDp: Float) = GradientDrawable().apply {
                cornerRadius = 4 * d
                setColor(fill)
                setStroke((strokeDp * d + 0.5f).toInt(), stroke)
            }
            return StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused),
                    card(ctx.getColor(R.color.rack_focus_fill), ctx.getColor(R.color.rack_focus_ring), 2f))
                addState(intArrayOf(android.R.attr.state_pressed),
                    card(ctx.getColor(R.color.rack_pressed), ctx.getColor(R.color.rack_border), 1f))
                addState(intArrayOf(),
                    if (isPlaying) card(ctx.getColor(R.color.rack_control_off), accent.start, 2f)
                    else card(0x00000000, 0x00000000, 0f))
            }
        }
    }

    private val timeFormat: DateFormat = DateFormat.getTimeInstance(DateFormat.SHORT)
    fun clock(ms: Long): String = timeFormat.format(Date(ms))

    companion object {
        const val PAYLOAD_SHOWS = "shows"
    }
}
