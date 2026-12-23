package com.iptvapp.ui.guide

import android.app.AlertDialog
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.data.local.entities.EpgEntity
import com.iptvapp.databinding.ItemGuideRowBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class GuideAdapter(
    private val onChannelClick: (GuideRow) -> Unit,
    private val onReplayClick: (GuideRow, EpgEntity) -> Unit = { _, _ -> }
) : ListAdapter<GuideRow, GuideAdapter.ViewHolder>(DiffCallback()) {

    // The user's accent for the "on now" line (v6.85), set by HomeActivity.applyAccent.
    private var accent: com.iptvapp.util.RackAccent.Accent? = null

    fun setAccent(value: com.iptvapp.util.RackAccent.Accent) {
        if (value.start == accent?.start && value.end == accent?.end) return
        accent = value
        notifyItemRangeChanged(0, itemCount)
    }

    inner class ViewHolder(private val binding: ItemGuideRowBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: GuideRow) {
            binding.tvChannelName.text = row.name
            binding.viewProviderStripe?.setBackgroundColor(providerColorFor(row.serverIndex) ?: 0x00000000)
            binding.programContainer.removeAllViews()

            val nowMs = System.currentTimeMillis()

            fun toMs(ts: Long) = if (ts < 100_000_000_000L) ts * 1000L else ts

            // Drop programs that have already ended; keep current + upcoming (max 8)
            val visible = row.programs
                .filter { toMs(it.stopTimestamp) > nowMs }
                .take(8)

            if (com.iptvapp.ui.cinematic.CineListRows.onNow(binding, row, row.programs.filter { toMs(it.stopTimestamp) > nowMs }.take(8), nowMs, ::formatTime) { p, label ->
                    makeProgramText(label, 0, onClick = { showTimerDialog(row, p) }, onLongClick = { showTimerDialog(row, p) }) }
            ) {
                // A phone in Cinematic: what is on leads the row, what follows is under it.
            } else if (visible.isEmpty()) {
                binding.programContainer.addView(makeProgramText("No upcoming guide data", binding.root.context.getColor(com.iptvapp.R.color.rack_text_muted), null))
            } else {
                // "NOW" must mean the single program whose window actually contains the current
                // time (start <= now < stop), not just "already started" — that condition alone
                // matched every program still in `visible` once the current one ran long or the
                // provider's EPG had back-to-back/overlapping entries, showing two "▶ NOW" rows
                // for the same channel. Only the first such match (by list order) gets it.
                var nowAlreadyShown = false
                visible.forEach { program ->
                    val startMs = toMs(program.startTimestamp)
                    val stopMs = toMs(program.stopTimestamp)
                    val isNow = !nowAlreadyShown && startMs <= nowMs && nowMs < stopMs
                    if (isNow) nowAlreadyShown = true
                    val start = if (isNow) "▶ NOW" else formatTime(program.startTimestamp)
                    val stop = formatTime(program.stopTimestamp)
                    val isReplay = !isNow && row.canReplay(program, nowMs)
                    val label = when {
                        isNow    -> "$start  ${program.title}  (until $stop)"
                        isReplay -> "$start - $stop  ${program.title}  ▶ Replay"
                        else     -> "$start - $stop  ${program.title}"
                    }
                    // Studio Rack (v6.85): the show on now in the user's accent (a gradient across
                    // the text for a gradient accent), everything else in the Rack greys.
                    val ctx = binding.root.context
                    val color = when {
                        isNow    -> accent?.start ?: ctx.getColor(com.iptvapp.R.color.oled_cyan_primary)
                        isReplay -> ctx.getColor(com.iptvapp.R.color.rack_text)
                        else     -> ctx.getColor(com.iptvapp.R.color.rack_text_secondary)
                    }

                    val programView = makeProgramText(label, color,
                        onClick = { if (isReplay) onReplayClick(row, program) },
                        onLongClick = { showTimerDialog(row, program) }
                    )
                    if (isNow) accent?.let { com.iptvapp.util.AccentText.apply(programView, it.start, it.end) }
                    binding.programContainer.addView(programView)
                }
            }

            binding.root.setOnClickListener {
                onChannelClick(row)
            }
        }

        private fun makeProgramText(text: String, color: Int, onClick: (() -> Unit)?, onLongClick: (() -> Unit)? = null): TextView {
            return TextView(binding.root.context).apply {
                this.text = text
                setTextColor(color)
                textSize = 14f
                setPadding(18, 12, 18, 12)
                minWidth = 300
                isClickable = true
                isFocusable = true
                setBackgroundResource(com.iptvapp.R.drawable.home_tab_bg)
                if (onClick != null) setOnClickListener { onClick() }
                setOnLongClickListener {
                    onLongClick?.invoke()
                    true
                }
            }
        }

        // Reminders/recording scheduling only exist for primary-provider channels today
        // (ChannelTimerScheduler/RecordingSchedulerActivity have no serverIndex concept) — a
        // merged/secondary-provider row just gets the Remind Me option, not Record This.
        private fun showTimerDialog(row: GuideRow, program: EpgEntity) {
            val nowMs = System.currentTimeMillis()
            val startMs = if (program.startTimestamp < 100_000_000_000L) program.startTimestamp * 1000L else program.startTimestamp
            if (startMs <= nowMs) return
            val stopMs = if (program.stopTimestamp < 100_000_000_000L) program.stopTimestamp * 1000L else program.stopTimestamp
            val durationMs = (stopMs - startMs).takeIf { it > 0 } ?: 60 * 60_000L
            val timeStr = SimpleDateFormat("h:mm a", Locale.US).format(Date(startMs))
            val context = binding.root.context
            val isPrimary = row.channel != null
            val options = if (isPrimary) arrayOf("Remind Me", "Record This") else arrayOf("Remind Me")
            AlertDialog.Builder(context)
                .setTitle(program.title)
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> {
                            ChannelTimerScheduler.schedule(context, row.streamId, row.name, program.title, startMs, row.serverIndex)
                            Toast.makeText(context, "Reminder set for $timeStr", Toast.LENGTH_SHORT).show()
                        }
                        1 -> context.startActivity(
                            android.content.Intent(context, com.iptvapp.ui.recordings.RecordingSchedulerActivity::class.java).apply {
                                putExtra(com.iptvapp.ui.recordings.RecordingSchedulerActivity.EXTRA_PREFILL_STREAM_ID, row.streamId)
                                putExtra(com.iptvapp.ui.recordings.RecordingSchedulerActivity.EXTRA_PREFILL_START_MS, startMs)
                                putExtra(com.iptvapp.ui.recordings.RecordingSchedulerActivity.EXTRA_PREFILL_DURATION_MS, durationMs)
                            }
                        )
                    }
                }
                .show()
        }

        private fun formatTime(timestamp: Long): String {
            val millis = if (timestamp < 100000000000L) timestamp * 1000 else timestamp
            return SimpleDateFormat("h:mm a", Locale.US).format(Date(millis))
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemGuideRowBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class DiffCallback : DiffUtil.ItemCallback<GuideRow>() {
        override fun areItemsTheSame(a: GuideRow, b: GuideRow): Boolean =
            a.serverIndex == b.serverIndex && a.streamId == b.streamId

        override fun areContentsTheSame(a: GuideRow, b: GuideRow): Boolean =
            a == b
    }
}