package com.iptvapp.ui.home

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.databinding.ItemChannelBinding

class ChannelAdapter(
    private val onChannelClick: (ChannelEntity) -> Unit,
    private val onChannelDoubleClick: (ChannelEntity) -> Unit = {},
    private val onFavoriteClick: (ChannelEntity) -> Unit,
    private val onChannelLongClick: ((ChannelEntity) -> Unit)? = null,
    // Live preview-on-pause (see LiveChannelPreviewPlayer) — null unless the caller has already
    // confirmed the opt-in setting is on (HomeActivity/TvHomeActivity check
    // shouldPreviewLiveChannel before ever constructing/updating this). Kept separate from
    // onChannelFocused below rather than piggybacking on it — that field only fires on focus
    // GAIN and only in TV mode (it drives the EPG "next" text reveal). This uses a genuinely
    // different trigger per platform: real D-pad focus gain/loss on TV, vs. a press-and-hold on
    // the channel logo thumbnail specifically on phone (see onLivePreviewFocusChange's call site
    // in the touch listener for why it's scoped to the thumbnail rather than the whole row) — a
    // plain touch tap never grants Android focus at all without focusableInTouchMode="true"
    // (which this row deliberately doesn't set), so an onFocusChangeListener alone would
    // silently never fire in touch mode.
    private val livePreviewUrlProvider: (suspend (ChannelEntity) -> String?)? = null
) : ListAdapter<ChannelEntity, ChannelAdapter.ViewHolder>(DiffCallback()) {

    var itemTouchHelper: ItemTouchHelper? = null
    var showDragHandles: Boolean = false
    var isTvMode: Boolean = false
    var onChannelFocused: ((ChannelEntity) -> Unit)? = null

    /** Settings → Channel Numbers: which number each row shows. */
    var lcnMode: com.iptvapp.data.channel.LcnMode = com.iptvapp.data.channel.LcnMode.CUSTOM_FIRST
        set(value) {
            if (field == value) return
            field = value
            refreshNumbers()
        }

    /** Every row's number again (rows moved, so Sequential places changed). */
    fun refreshNumbers() = notifyItemRangeChanged(0, itemCount, com.iptvapp.ui.channel.ChannelNumberBadge.PAYLOAD)

    override fun onCurrentListChanged(previousList: MutableList<ChannelEntity>, currentList: MutableList<ChannelEntity>) {
        // A changed list moves rows DiffUtil leaves unbound: their places are new numbers.
        if (lcnMode == com.iptvapp.data.channel.LcnMode.SEQUENTIAL) refreshNumbers()
    }

    // Accent for the "how far into the show" bar under each row (v6.84), set by
    // HomeActivity.applyAccent; a gradient accent draws the bar as a gradient. Null keeps the
    // layout's own tint (the TV home never sets it).
    private var accentStops: IntArray? = null

    fun setAccent(start: Int, end: Int?) {
        val stops = intArrayOf(start, end ?: start)
        if (accentStops?.contentEquals(stops) == true) return
        accentStops = stops
        notifyItemRangeChanged(0, itemCount)
    }

    private var epgTextByStreamId: Map<Int, String> = emptyMap()
    private var epgNextTextByStreamId: Map<Int, String> = emptyMap()
    private var epgProgressByStreamId: Map<Int, Int> = emptyMap()
    private var currentlyPlayingStreamId: Int = -1
    private var healthByStreamId: Map<Int, Boolean?> = emptyMap()

    // A periodic EPG refresh (every 30s on TV) recomputes progress for every visible channel,
    // and since progress % changes almost every tick, it used to rebind nearly every row on
    // every refresh — including whichever one the user happened to be mid-long-press on right
    // then. Rebinding calls setOnLongClickListener again, which can disrupt Android's pending
    // long-press callback for that gesture, making "hold to open channel actions" intermittently
    // just not fire depending on unlucky timing. Track whichever row currently has a pointer
    // down and skip rebinding it until released.
    private var pressedStreamId: Int? = null

    // Targeted per-row notifications (never notifyDataSetChanged, and not even a blanket
    // notifyItemRangeChanged across the whole list) — these EPG/health maps refresh on a
    // timer, and rebinding a row re-triggers its Glide load and resets its view state.
    // Rebinding every row on every tick — including whichever one currently has D-pad
    // focus, even when that channel's own value didn't change — was causing a visible
    // flicker on the focused row every refresh. Only notify rows whose value actually changed.
    private inline fun notifyChangedRows(changed: (streamId: Int) -> Boolean) {
        currentList.forEachIndexed { index, channel ->
            if (channel.streamId != pressedStreamId && changed(channel.streamId)) notifyItemChanged(index)
        }
    }

    fun setCurrentlyPlayingStreamId(streamId: Int) {
        val old = currentlyPlayingStreamId
        currentlyPlayingStreamId = streamId
        notifyChangedRows { it == old || it == streamId }
    }

    // "+N" on a row that stands for N more copies (HomeViewModel.duplicateCopies, "primary:$id" keys).
    private var extraCopiesById: Map<String, Int> = emptyMap()

    /** The screen's lookup: the "+N" counts that belong to exactly the list being shown, or none. */
    var duplicateCountsFor: ((List<*>) -> Map<String, Int>)? = null

    override fun submitList(list: List<ChannelEntity>?) {
        submitDuplicateCopies(list?.let { duplicateCountsFor?.invoke(it) }.orEmpty())
        super.submitList(list)
    }

    override fun submitList(list: List<ChannelEntity>?, commitCallback: Runnable?) {
        submitDuplicateCopies(list?.let { duplicateCountsFor?.invoke(it) }.orEmpty())
        super.submitList(list, commitCallback)
    }

    /** Re-read the counts for the list already showing (HomeViewModel.duplicateCountsChanged). */
    fun refreshDuplicateCopies() {
        submitDuplicateCopies(duplicateCountsFor?.invoke(currentList).orEmpty())
    }

    private fun submitDuplicateCopies(map: Map<String, Int>) {
        val old = extraCopiesById
        extraCopiesById = map
        notifyChangedRows { old["primary:$it"] != map["primary:$it"] }
    }

    fun submitEpgText(epgMap: Map<Int, String>) {
        val old = epgTextByStreamId
        epgTextByStreamId = epgMap
        notifyChangedRows { old[it] != epgMap[it] }
    }

    fun submitEpgNextText(nextMap: Map<Int, String>) {
        val old = epgNextTextByStreamId
        epgNextTextByStreamId = nextMap
        notifyChangedRows { old[it] != nextMap[it] }
    }

    fun submitEpgProgress(progressMap: Map<Int, Int>) {
        val old = epgProgressByStreamId
        epgProgressByStreamId = progressMap
        notifyChangedRows { old[it] != progressMap[it] }
    }

    fun submitHealth(healthMap: Map<Int, Boolean?>) {
        val old = healthByStreamId
        healthByStreamId = healthMap
        notifyChangedRows { old[it] != healthMap[it] }
    }

    // Bulk-select (phone only, for moving channels into a favorite folder) previously had no
    // visual indication at all of which rows were selected — cancelling the resulting dialog
    // then looked identical to selection having silently reset, even though it hadn't.
    private var bulkSelectedIds: Set<Int> = emptySet()
    private var bulkSelectMode: Boolean = false

    fun submitBulkSelection(ids: Set<Int>) {
        val old = bulkSelectedIds
        val oldMode = bulkSelectMode
        bulkSelectedIds = ids
        bulkSelectMode = ids.isNotEmpty()
        if (oldMode != bulkSelectMode) {
            notifyItemRangeChanged(0, itemCount)
        } else {
            notifyChangedRows { old.contains(it) != ids.contains(it) }
        }
    }

    inner class ViewHolder(val binding: ItemChannelBinding) :
        RecyclerView.ViewHolder(binding.root) {

        // Must survive across rebinds (a click triggers an EPG/health refresh that rebinds
        // this holder almost immediately) — a local var inside bind() reset to 0 every time,
        // which meant the second click of a double-click was never within the window.
        private var lastClickTime = 0L

        // Set for the duration of a touch gesture that started on the logo thumbnail (live
        // preview zone) rather than the row generally — see the ACTION_DOWN branch below.
        private var isPreviewTouch = false
        // Captured at ACTION_DOWN so release logic always acts on the channel that was actually
        // held, even if this ViewHolder gets rebound to different content mid-gesture (the
        // Favorites/Live lists rebind rows in the background for EPG/health updates — a hold
        // lasting several seconds has a real chance of overlapping one). Comparing this against
        // item.streamId at release time is what catches a rebind; see its ACTION_UP/CANCEL use.
        private var heldPreviewKey: String? = null

        fun bind(item: ChannelEntity) {
            binding.tvChannelName.text = com.iptvapp.util.DuplicateChannels.label(item.name, extraCopiesById["primary:${item.streamId}"])
            val quality = com.iptvapp.util.ChannelQualityTag.labelFor(item.name)
            binding.tvQualityBadge?.apply {
                visibility = if (quality != null) View.VISIBLE else View.GONE
                text = quality ?: ""
            }
            binding.tvEpgNow.text = epgTextByStreamId[item.streamId] ?: "Guide loading..."

            val nextText = epgNextTextByStreamId[item.streamId]
            if (isTvMode && nextText != null) {
                binding.tvEpgNext?.text = "Next: $nextText"
            } else {
                binding.tvEpgNext?.visibility = View.GONE
            }

            if (isTvMode) {
                binding.root.setOnFocusChangeListener { _, focused ->
                    if (focused) {
                        if (nextText != null) binding.tvEpgNext?.visibility = View.VISIBLE
                        onChannelFocused?.invoke(item)
                    } else {
                        binding.tvEpgNext?.visibility = View.GONE
                    }
                    onLivePreviewFocusChange(item, focused)
                }
                // D-pad right from the row moves focus onto the star so OK favorites directly,
                // instead of requiring a held-OK long-press to reach the actions menu. Left (or
                // Back) from the star returns focus to the row for normal up/down navigation.
                binding.root.isFocusable = true
                binding.ivFavorite.isFocusable = true
                binding.root.nextFocusRightId = binding.ivFavorite.id
                binding.ivFavorite.nextFocusLeftId = binding.root.id
            } else {
                // Phone has no focus/hover concept on a plain touch tap — a tapped View without
                // focusableInTouchMode="true" (this row doesn't set it, deliberately, to keep
                // normal scroll/tap behavior) never actually receives Android focus, so an
                // onFocusChangeListener here would simply never fire. This was wrongly assumed
                // to already work in the initial version of this feature; the real touch
                // equivalent of "pause on something" is a press-and-hold, driven directly from
                // the ACTION_DOWN/UP/CANCEL touch listener below rather than focus at all.
                binding.root.onFocusChangeListener = null
                binding.ivFavorite.isFocusable = false
            }

            val progress = epgProgressByStreamId[item.streamId] ?: 0
            binding.epgProgressBar.visibility = if (progress > 0) View.VISIBLE else View.INVISIBLE
            accentStops?.let { stops ->
                // Rebuilt only when the accent changed since this row's bar was last drawn.
                if (binding.epgProgressBar.tag !== stops) {
                    binding.epgProgressBar.progressTintList = null
                    binding.epgProgressBar.progressBackgroundTintList = null
                    binding.epgProgressBar.progressDrawable = android.graphics.drawable.LayerDrawable(arrayOf(
                        android.graphics.drawable.ColorDrawable(0xFF1C1C1C.toInt()),
                        android.graphics.drawable.ClipDrawable(
                            android.graphics.drawable.GradientDrawable(
                                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, stops
                            ),
                            android.view.Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL
                        )
                    )).apply {
                        setId(0, android.R.id.background)
                        setId(1, android.R.id.progress)
                    }
                    binding.epgProgressBar.tag = stops
                }
            }
            binding.epgProgressBar.progress = progress

            Glide.with(binding.ivChannelLogo)
                .load(item.streamIcon)
                .placeholder(com.iptvapp.R.drawable.ph_channel)
                .error(com.iptvapp.R.drawable.ph_channel)
                .into(binding.ivChannelLogo)

            binding.ivFavorite.setImageResource(
                if (item.isFavorite) android.R.drawable.btn_star_big_on
                else android.R.drawable.btn_star_big_off
            )
            binding.ivFavorite.setColorFilter(
                if (item.isFavorite) binding.root.context.getColor(com.iptvapp.R.color.brand_blue)
                else android.graphics.Color.parseColor("#444444")
            )

            binding.root.isSelected = item.streamId == currentlyPlayingStreamId
            // A real checkbox on every row while bulk mode is active — makes it obvious every
            // row is selectable, not just that the tapped one changed (a repurposed star icon
            // only showing state on already-selected rows gave no such at-a-glance affordance).
            if (bulkSelectMode) {
                binding.cbBulkSelect?.visibility = View.VISIBLE
                binding.cbBulkSelect?.isChecked = bulkSelectedIds.contains(item.streamId)
                binding.root.setBackgroundColor(
                    if (bulkSelectedIds.contains(item.streamId)) 0x3306B6D4 else 0x00000000
                )
            } else {
                binding.cbBulkSelect?.visibility = View.GONE
                binding.root.setBackgroundResource(com.iptvapp.R.drawable.channel_row_bg)
            }
            binding.root.setOnClickListener {
                val now = System.currentTimeMillis()
                if (now - lastClickTime < 400) {
                    onChannelDoubleClick(item)
                } else {
                    onChannelClick(item)
                }
                lastClickTime = now
            }

            binding.root.setOnLongClickListener {
                if (onChannelLongClick != null) {
                    onChannelLongClick.invoke(item)
                } else {
                    onFavoriteClick(item)
                }
                true
            }

            @SuppressLint("ClickableViewAccessibility")
            binding.root.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        pressedStreamId = item.streamId
                        // Live preview is scoped to the logo thumbnail specifically, not the
                        // whole row. It used to share the row's existing long-press gesture
                        // (which opens the actions menu below), but Android fires that long-
                        // click at ~500ms — well before the preview's 1800ms settle delay — and
                        // the actions dialog opening sends this row an ACTION_CANCEL, killing
                        // the pending preview before it ever got a chance to show. Hit-testing
                        // the thumbnail keeps the two gestures on separate zones so neither one
                        // interrupts the other.
                        val logoOverlay = binding.channelLogoOverlay
                        isPreviewTouch = !isTvMode && livePreviewUrlProvider != null &&
                            logoOverlay != null && isWithinView(logoOverlay, binding.root, event.x, event.y)
                        if (isPreviewTouch) {
                            heldPreviewKey = item.streamId.toString()
                            onLivePreviewFocusChange(item, focused = true)
                            return@setOnTouchListener true
                        }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (isPreviewTouch) return@setOnTouchListener true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (pressedStreamId == item.streamId) pressedStreamId = null
                        if (isPreviewTouch) {
                            val key = heldPreviewKey
                            val rebound = key != null && key != item.streamId.toString()
                            val wasShowing = key != null && LiveChannelPreviewPlayer.isActive(key)
                            // Tear down by the ORIGINAL captured key, not item's (possibly now
                            // different, if rebound) id — using item here would unfocus/query the
                            // wrong channel entirely.
                            if (key != null) {
                                if (isTvMode) LiveChannelPreviewPlayer.onChannelUnfocused(key)
                                else LiveChannelPreviewPlayer.onChannelUnfocusedBubble(key)
                            }
                            isPreviewTouch = false
                            heldPreviewKey = null
                            if (event.actionMasked == MotionEvent.ACTION_UP && !wasShowing && !rebound) {
                                // Released before the settle delay elapsed — just a quick tap on
                                // the thumbnail, not a real hold-to-peek. Fall through to the
                                // row's normal tap action instead of silently eating the touch.
                                v.performClick()
                            }
                            return@setOnTouchListener true
                        }
                    }
                }
                v.onTouchEvent(event)
            }

            // TV long-press is a held D-pad OK/Enter key, not a touch gesture — needs the
            // same pressed-row guard via key events instead of MotionEvent.
            if (isTvMode) {
                binding.root.setOnKeyListener { v, keyCode, event ->
                    if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER || keyCode == android.view.KeyEvent.KEYCODE_ENTER) {
                        when (event.action) {
                            android.view.KeyEvent.ACTION_DOWN -> pressedStreamId = item.streamId
                            android.view.KeyEvent.ACTION_UP ->
                                if (pressedStreamId == item.streamId) pressedStreamId = null
                        }
                    }
                    false
                }
            }

            binding.ivFavorite.setOnClickListener {
                onFavoriteClick(item)
            }

            val health = healthByStreamId[item.streamId]
            if (health != null || healthByStreamId.containsKey(item.streamId)) {
                binding.viewHealthDot?.visibility = View.VISIBLE
                val dotColor = when (health) {
                    true  -> android.graphics.Color.parseColor("#00CC66")
                    false -> android.graphics.Color.parseColor("#FF4444")
                    null  -> android.graphics.Color.parseColor("#888888")
                }
                (binding.viewHealthDot?.background as? android.graphics.drawable.GradientDrawable)?.setColor(dotColor)
            } else {
                binding.viewHealthDot?.visibility = View.GONE
            }

            binding.ivDragHandle?.visibility = if (showDragHandles) View.VISIBLE else View.GONE
            @SuppressLint("ClickableViewAccessibility")
            binding.ivDragHandle?.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    itemTouchHelper?.startDrag(this)
                }
                false
            }
        }

        // See LiveChannelPreviewPlayer kdoc — settle-delayed, single-connection focus preview.
        // TV embeds directly into the row's own playerChannelPreview (D-pad focus never
        // physically obstructs the screen); phone renders into a floating bubble instead (see
        // LiveChannelPreviewBubble kdoc — the touched thumbnail is exactly where the finger is,
        // so a preview embedded there would be invisible for the whole hold).
        fun onLivePreviewFocusChange(item: ChannelEntity, focused: Boolean) {
            val provider = livePreviewUrlProvider ?: return
            val key = item.streamId.toString()
            if (focused) {
                if (isTvMode) {
                    val previewView = binding.playerChannelPreview ?: return
                    LiveChannelPreviewPlayer.onChannelFocused(binding.root.context, key, previewView) {
                        provider(item)
                    }
                } else {
                    val anchor = binding.channelLogoOverlay ?: binding.root
                    LiveChannelPreviewPlayer.onChannelFocusedBubble(binding.root.context, key, anchor) {
                        provider(item)
                    }
                }
            } else {
                if (isTvMode) LiveChannelPreviewPlayer.onChannelUnfocused(key)
                else LiveChannelPreviewPlayer.onChannelUnfocusedBubble(key)
            }
        }
    }

    /** Whether the point ([x], [y]), in [root]'s own local coordinate space (i.e. as received by
     * an OnTouchListener attached directly to [root]), falls within [view] — a descendant of
     * [root] at any nesting depth. Used to scope the live-preview gesture to the logo thumbnail
     * without hand-walking intermediate parent offsets. */
    private fun isWithinView(view: View, root: View, x: Float, y: Float): Boolean {
        if (root !is ViewGroup) return false
        val rect = android.graphics.Rect(0, 0, view.width, view.height)
        root.offsetDescendantRectToMyCoords(view, rect)
        return rect.contains(x.toInt(), y.toInt())
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemChannelBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        holder.bind(item)
        bindNumber(holder, item, position)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (com.iptvapp.ui.channel.ChannelNumberBadge.onlyNumbers(payloads)) bindNumber(holder, getItem(position), position)
        else onBindViewHolder(holder, position)
    }

    private fun bindNumber(holder: ViewHolder, item: ChannelEntity, position: Int) =
        com.iptvapp.ui.channel.ChannelNumberBadge.bind(
            holder.binding.tvChannelNumber,
            com.iptvapp.ui.channel.ChannelNumberBadge.numberFor(lcnMode, item, position)
        )

    // Guarantees the shared live preview player is detached the moment a row is recycled
    // (scrolled off / reused for different data), not just on focus-loss — a row can be
    // recycled without ever receiving an onFocusChange(false) first. See VodAdapter's matching
    // onViewRecycled override for the same reasoning.
    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        // Bubble is deliberately NOT dismissed here (unlike the TV-embedded releaseIfHolding
        // below) — it's meant to survive its owning row scrolling off-screen during the post-
        // release linger window (see LiveChannelPreviewPlayer.BUBBLE_LINGER_MS).
        holder.binding.playerChannelPreview?.let { LiveChannelPreviewPlayer.releaseIfHolding(it) }
    }

    class DiffCallback : DiffUtil.ItemCallback<ChannelEntity>() {
        override fun areItemsTheSame(a: ChannelEntity, b: ChannelEntity): Boolean =
            a.streamId == b.streamId

        override fun areContentsTheSame(a: ChannelEntity, b: ChannelEntity): Boolean =
            a == b
    }
}