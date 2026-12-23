package com.iptvapp.ui.home

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.iptvapp.databinding.ItemChannelBinding

// Combined Live-tab channel list adapter — ported from CombinedFavoriteAdapter almost verbatim
// (same reasoning: no drag-reorder/bulk-select/EPG-progress-bar for merged rows), but for
// LiveChannelRow instead of CombinedFavorite, since Live now merges the primary provider with
// every configured secondary provider the same way Favorites already does.
class LiveChannelAdapter(
    private val onChannelClick: (LiveChannelRow) -> Unit,
    private val onChannelDoubleClick: (LiveChannelRow) -> Unit = {},
    private val onFavoriteClick: (LiveChannelRow) -> Unit,
    private val onChannelLongClick: ((LiveChannelRow) -> Unit)? = null,
    // Live preview-on-press (see LiveChannelPreviewPlayer / ChannelAdapter's identical wiring) —
    // null unless the caller has already confirmed the opt-in setting is on.
    private val livePreviewUrlProvider: (suspend (LiveChannelRow) -> String?)? = null
) : ListAdapter<LiveChannelRow, LiveChannelAdapter.ViewHolder>(DiffCallback()) {

    var isTvMode: Boolean = false
    var onChannelFocused: ((LiveChannelRow) -> Unit)? = null

    /** How far a channel's program is, by row id: shown on a phone in Cinematic. */
    var airProgressFor: ((String) -> Int?)? = null

    /** Settings → Channel Numbers: which number each row shows. */
    var lcnMode: com.iptvapp.data.channel.LcnMode = com.iptvapp.data.channel.LcnMode.CUSTOM_FIRST
        set(value) {
            if (field == value) return
            field = value
            refreshNumbers()
        }

    fun refreshNumbers() = notifyItemRangeChanged(0, itemCount, com.iptvapp.ui.channel.ChannelNumberBadge.PAYLOAD)

    override fun onCurrentListChanged(previousList: MutableList<LiveChannelRow>, currentList: MutableList<LiveChannelRow>) {
        if (lcnMode == com.iptvapp.data.channel.LcnMode.SEQUENTIAL) refreshNumbers()
    }

    private fun numberOf(row: LiveChannelRow, position: Int): Int? {
        val channel = row.channel
        return if (channel != null) com.iptvapp.ui.channel.ChannelNumberBadge.numberFor(lcnMode, channel, position)
        else com.iptvapp.ui.channel.ChannelNumberBadge.numberForOtherProvider(lcnMode, position)
    }

    private var epgTextById: Map<String, String> = emptyMap()
    private var epgNextTextById: Map<String, String> = emptyMap()
    private var currentlyPlayingId: String? = null
    private var healthById: Map<String, Boolean?> = emptyMap()
    private var pressedId: String? = null

    private inline fun notifyChangedRows(changed: (id: String) -> Boolean) {
        currentList.forEachIndexed { index, item ->
            if (item.id != pressedId && changed(item.id)) notifyItemChanged(index)
        }
    }

    fun setCurrentlyPlayingId(id: String?) {
        val old = currentlyPlayingId
        currentlyPlayingId = id
        notifyChangedRows { it == old || it == id }
    }

    // "+N" on a row that stands for N more copies of the channel (HomeViewModel.duplicateCopies).
    private var extraCopiesById: Map<String, Int> = emptyMap()

    /** The screen's lookup: the "+N" counts that belong to exactly the list being shown, or none. */
    var duplicateCountsFor: ((List<*>) -> Map<String, Int>)? = null

    override fun submitList(list: List<LiveChannelRow>?) {
        submitDuplicateCopies(list?.let { duplicateCountsFor?.invoke(it) }.orEmpty())
        super.submitList(list)
    }

    override fun submitList(list: List<LiveChannelRow>?, commitCallback: Runnable?) {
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
        notifyChangedRows { old[it] != map[it] }
    }

    fun submitEpgText(epgMap: Map<String, String>) {
        val old = epgTextById
        epgTextById = epgMap
        notifyChangedRows { old[it] != epgMap[it] }
    }

    fun submitEpgNextText(nextMap: Map<String, String>) {
        val old = epgNextTextById
        epgNextTextById = nextMap
        notifyChangedRows { old[it] != nextMap[it] }
    }

    fun submitHealth(healthMap: Map<String, Boolean?>) {
        val old = healthById
        healthById = healthMap
        notifyChangedRows { old[it] != healthMap[it] }
    }

    // Bulk-select — a real checkbox on every row while active, keyed by LiveChannelRow.id
    // ("primary:$streamId" or "$serverIndex:$streamId"), covering primary AND merged channels
    // in this one combined list.
    private var bulkSelectedIds: Set<String> = emptySet()
    private var bulkSelectMode: Boolean = false

    fun submitBulkSelection(ids: Set<String>) {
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

        private var lastClickTime = 0L
        private var isPreviewTouch = false
        // See ChannelAdapter's identical field kdoc — guards against a mid-gesture rebind
        // (background EPG/health refresh) causing release to act on the wrong channel.
        private var heldPreviewKey: String? = null

        fun bind(item: LiveChannelRow) {
            binding.tvChannelName.text = com.iptvapp.util.DuplicateChannels.label(item.name, extraCopiesById[item.id])
            val quality = com.iptvapp.util.ChannelQualityTag.labelFor(item.name)
            binding.tvQualityBadge?.apply {
                visibility = if (quality != null) View.VISIBLE else View.GONE
                text = quality ?: ""
            }
            binding.tvEpgNow.text = epgTextById[item.id] ?: "Guide loading..."

            val nextText = epgNextTextById[item.id]
            if (isTvMode && nextText != null) {
                binding.tvEpgNext?.text = "Next: $nextText"
            } else {
                binding.tvEpgNext?.visibility = View.GONE
            }

            val nickname = item.mergedChannel?.serverNickname
            if (nickname != null) {
                binding.tvServerNickname?.text = ProviderTag.format(nickname, item.categoryName)
                binding.tvServerNickname?.visibility = View.VISIBLE
            } else {
                binding.tvServerNickname?.visibility = View.GONE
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
                binding.root.isFocusable = true
                binding.ivFavorite.isFocusable = true
                binding.root.nextFocusRightId = binding.ivFavorite.id
                binding.ivFavorite.nextFocusLeftId = binding.root.id
            } else {
                binding.root.onFocusChangeListener = null
                binding.ivFavorite.isFocusable = false
            }

            binding.epgProgressBar?.visibility = View.INVISIBLE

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
                if (item.isFavorite) FavoriteStarColors.colorFor(binding.root.context, item.serverIndex)
                else android.graphics.Color.parseColor("#444444")
            )

            binding.root.isSelected = item.id == currentlyPlayingId
            if (bulkSelectMode) {
                binding.cbBulkSelect?.visibility = View.VISIBLE
                binding.cbBulkSelect?.isChecked = bulkSelectedIds.contains(item.id)
                binding.root.setBackgroundColor(
                    if (bulkSelectedIds.contains(item.id)) 0x3306B6D4 else 0x00000000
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
                        pressedId = item.id
                        // See ChannelAdapter's identical touch listener kdoc — preview is scoped
                        // to the logo thumbnail specifically so it doesn't race the row's
                        // existing long-press-for-menu gesture.
                        val logoOverlay = binding.channelLogoOverlay
                        isPreviewTouch = !isTvMode && livePreviewUrlProvider != null &&
                            logoOverlay != null && isWithinView(logoOverlay, binding.root, event.x, event.y)
                        if (isPreviewTouch) {
                            heldPreviewKey = item.id
                            onLivePreviewFocusChange(item, focused = true)
                            return@setOnTouchListener true
                        }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (isPreviewTouch) return@setOnTouchListener true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (pressedId == item.id) pressedId = null
                        if (isPreviewTouch) {
                            val key = heldPreviewKey
                            val rebound = key != null && key != item.id
                            val wasShowing = key != null && LiveChannelPreviewPlayer.isActive(key)
                            if (key != null) {
                                if (isTvMode) LiveChannelPreviewPlayer.onChannelUnfocused(key)
                                else LiveChannelPreviewPlayer.onChannelUnfocusedBubble(key)
                            }
                            isPreviewTouch = false
                            heldPreviewKey = null
                            if (event.actionMasked == MotionEvent.ACTION_UP && !wasShowing && !rebound) {
                                v.performClick()
                            }
                            return@setOnTouchListener true
                        }
                    }
                }
                v.onTouchEvent(event)
            }

            if (isTvMode) {
                binding.root.setOnKeyListener { _, keyCode, event ->
                    if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER || keyCode == android.view.KeyEvent.KEYCODE_ENTER) {
                        when (event.action) {
                            android.view.KeyEvent.ACTION_DOWN -> pressedId = item.id
                            android.view.KeyEvent.ACTION_UP ->
                                if (pressedId == item.id) pressedId = null
                        }
                    }
                    false
                }
            }

            binding.ivFavorite.setOnClickListener {
                onFavoriteClick(item)
            }

            val health = healthById[item.id]
            if (health != null || healthById.containsKey(item.id)) {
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

            binding.ivDragHandle?.visibility = View.GONE
            com.iptvapp.ui.cinematic.CineChannelRow.show(binding, item.name, item.streamIcon, epgTextById[item.id], airProgressFor?.invoke(item.id), item.isFavorite, other = item.mergedChannel != null)
        }

        // See ChannelAdapter's identical kdoc — TV embeds into the row, phone floats a bubble.
        fun onLivePreviewFocusChange(item: LiveChannelRow, focused: Boolean) {
            val provider = livePreviewUrlProvider ?: return
            if (focused) {
                if (isTvMode) {
                    val previewView = binding.playerChannelPreview ?: return
                    LiveChannelPreviewPlayer.onChannelFocused(binding.root.context, item.id, previewView) {
                        provider(item)
                    }
                } else {
                    val anchor = binding.channelLogoOverlay ?: binding.root
                    LiveChannelPreviewPlayer.onChannelFocusedBubble(binding.root.context, item.id, anchor) {
                        provider(item)
                    }
                }
            } else {
                if (isTvMode) LiveChannelPreviewPlayer.onChannelUnfocused(item.id)
                else LiveChannelPreviewPlayer.onChannelUnfocusedBubble(item.id)
            }
        }
    }

    /** See ChannelAdapter's identical helper kdoc. */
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
        com.iptvapp.ui.channel.ChannelNumberBadge.bind(holder.binding.tvChannelNumber, numberOf(item, position))
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (com.iptvapp.ui.channel.ChannelNumberBadge.onlyNumbers(payloads)) {
            com.iptvapp.ui.channel.ChannelNumberBadge.bind(holder.binding.tvChannelNumber, numberOf(getItem(position), position))
        } else onBindViewHolder(holder, position)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        // See ChannelAdapter's identical kdoc — the bubble deliberately survives its row
        // recycling, to outlast the post-release linger window.
        holder.binding.playerChannelPreview?.let { LiveChannelPreviewPlayer.releaseIfHolding(it) }
    }

    class DiffCallback : DiffUtil.ItemCallback<LiveChannelRow>() {
        override fun areItemsTheSame(a: LiveChannelRow, b: LiveChannelRow): Boolean = a.id == b.id
        override fun areContentsTheSame(a: LiveChannelRow, b: LiveChannelRow): Boolean = a == b
    }
}
