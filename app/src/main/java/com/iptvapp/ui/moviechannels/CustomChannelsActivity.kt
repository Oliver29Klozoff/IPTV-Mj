package com.iptvapp.ui.moviechannels

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.data.moviechannels.CustomChannel
import com.iptvapp.data.moviechannels.CustomChannelEdits
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.databinding.ActivityCustomChannelsBinding
import com.iptvapp.databinding.ItemCustomChannelBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * My Channels: the channels the user made. Create one at the top; each row has Edit, Up, Down,
 * Turn on / off, Send to TV (when a TV is paired) and Delete (asked first) as plain buttons, so a
 * remote or a touchscreen can do it all. After editing, focus goes back to the channel that was edited.
 */
@AndroidEntryPoint
class CustomChannelsActivity : com.iptvapp.ui.MktvActivity() {

    @Inject lateinit var movieChannels: MovieChannels

    private lateinit var binding: ActivityCustomChannelsBinding
    private val adapter = Adapter()
    private var loadJob: Job? = null
    private var busy = false
    /** After a reload, focus this channel's button ([focusButton]: 0 Edit … 4 Delete, 5 Send). */
    private var focusId: String? = null
    private var focusButton = 0
    private var loadedGeneration = -1

    private val editor = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val id = result.data?.getStringExtra(CustomChannelEditorActivity.EXTRA_ID)
        focusId = id ?: focusId
        focusButton = 0
        if (id != null) setResult(RESULT_OK, Intent().putExtra(CustomChannelEditorActivity.EXTRA_ID, id))
        load()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCustomChannelsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (!MovieChannelTips.seen(this, MovieChannelTips.SMART_CHANNELS)) {
            binding.groupCcSmartTip.visibility = View.VISIBLE
            binding.btnCcTipHow.setOnClickListener { MovieChannelTips.explainSmart(this) }
            binding.btnCcTipOk.setOnClickListener {
                MovieChannelTips.markSmartSeen(this)
                binding.groupCcSmartTip.visibility = View.GONE
                binding.btnCcCreate.requestFocus()
            }
        }
        // Smart Channels catch up (new movies, more details checked) while the list is open.
        movieChannels.refreshSmartSoon()
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        if (resources.configuration.screenWidthDp < 480) {
            binding.tvCcSubtitle.visibility = View.GONE
            binding.btnCcCreate.text = "＋ CREATE"
        }
        binding.btnCcBack.setOnClickListener { finish() }
        binding.btnCcCreate.setOnClickListener { create() }
        binding.rvCustomChannels.layoutManager = LinearLayoutManager(this)
        binding.rvCustomChannels.adapter = adapter
        binding.rvCustomChannels.itemAnimator = null
        focusId = savedInstanceState?.getString(STATE_FOCUS) ?: intent.getStringExtra(CustomChannelEditorActivity.EXTRA_ID)
        load(firstFocus = true)
        // My Channels can use other providers' movies and series: get them if they never downloaded.
        movieChannels.refreshExtrasIfNeeded()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        (currentFocus?.tag as? String)?.let { outState.putString(STATE_FOCUS, it) }
    }

    override fun onStart() {
        super.onStart()
        // Changed somewhere else meanwhile (another profile, a refresh): list again.
        if (loadedGeneration != -1 && loadedGeneration != movieChannels.generation.value) load()
    }

    private fun create() {
        if (adapter.itemCount >= CustomChannel.MAX_CHANNELS) {
            Toast.makeText(this, "You can have up to ${CustomChannel.MAX_CHANNELS} channels. Delete one to make another.", Toast.LENGTH_LONG).show()
            return
        }
        MovieChannelTips.chooseKind(this,
            smart = { editor.launch(SmartChannelEditorActivity.createIntent(this)) },
            picked = { editor.launch(CustomChannelEditorActivity.createIntent(this)) })
    }

    private fun load(firstFocus: Boolean = false) {
        loadedGeneration = movieChannels.generation.value
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val list = try { movieChannels.customDefinitions() }
                catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            adapter.submit(list)
            binding.tvCcEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            binding.tvCcEmpty.text = "You haven't made any channels yet.\n\nSelect ＋ CREATE CHANNEL to make one from your favorite movies, a series, a franchise or whole categories. It plays around the clock, like a TV channel."
            val at = list.indexOfFirst { it.id == focusId }
            if (at >= 0) {
                binding.rvCustomChannels.scrollToPosition(at)
                binding.rvCustomChannels.post {
                    (binding.rvCustomChannels.findViewHolderForAdapterPosition(at) as? Adapter.Holder)?.button(focusButton)?.requestFocus()
                }
            } else if (firstFocus || currentFocus == null || !binding.root.hasFocus()) {
                binding.btnCcCreate.requestFocus()
            }
        }
    }

    /** One change at a time; the list is read again afterwards, focus staying on [id]'s button [button]. */
    private fun change(id: String, button: Int, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        focusId = id
        focusButton = button
        lifecycleScope.launch {
            try { action() } catch (e: CancellationException) { throw e } catch (_: Exception) {
                Toast.makeText(this@CustomChannelsActivity, "Couldn't change that. Try again.", Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
            setResult(RESULT_OK)
            load()
        }
    }

    /** Paired TVs this device can send to (none on a TV paired only with phones). */
    private fun pairedTvs(): List<com.iptvapp.handoff.Peer> = MyChannelTvSend.pairedTvs(this)

    /** Send to TV: straight to the only paired TV, or the TV picked from a list. */
    private fun sendToTv(c: CustomChannel) {
        MyChannelTvSend.chooseTv(this, c.name) { tv, host, port -> sendTo(c, tv, host, port) }
    }

    private fun sendTo(c: CustomChannel, tv: com.iptvapp.handoff.Peer, host: String, port: Int) {
        if (busy) return
        busy = true
        focusId = c.id
        focusButton = 5
        Toast.makeText(this, "Sending \"${c.name}\" to ${tv.label}…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            // The saved copy, not the row's: an edit elsewhere may have changed it.
            val latest = try { movieChannels.customDefinitions().firstOrNull { it.id == c.id } } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: c
            val res = MyChannelTvSend.send(this@CustomChannelsActivity, tv, host, port, latest)
            busy = false
            if (MyChannelTvSend.offerRepair(this@CustomChannelsActivity, tv, res)) return@launch
            Toast.makeText(this@CustomChannelsActivity, if (res.success && !res.queued) "Sent to ${tv.label}. It shows a message when it's in." else res.message, Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete(c: CustomChannel) {
        AlertDialog.Builder(this)
            .setTitle("Delete ${c.name}?")
            .setMessage("The channel goes from Movie Channels and the guide. Your movies and series aren't touched. This can't be undone.")
            .setPositiveButton("Delete") { _, _ ->
                val list = adapter.items
                val i = list.indexOfFirst { it.id == c.id }
                // Focus moves to the next channel (or the one before, or Create).
                focusId = list.getOrNull(i + 1)?.id ?: list.getOrNull(i - 1)?.id
                focusButton = 4
                if (busy) return@setPositiveButton
                busy = true
                lifecycleScope.launch {
                    try { movieChannels.deleteCustom(c.id) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
                    busy = false
                    Toast.makeText(this@CustomChannelsActivity, "Deleted ${c.name}.", Toast.LENGTH_SHORT).show()
                    setResult(RESULT_OK)
                    load()
                }
            }
            .setNegativeButton("Keep it", null)
            .show()
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
        var items: List<CustomChannel> = emptyList()
            private set
        /** A TV is paired (read with each list, so pairing meanwhile shows the button). */
        var canSend = false
            private set
        private val narrow get() = resources.configuration.screenWidthDp < 480

        fun submit(list: List<CustomChannel>) {
            items = list
            canSend = pairedTvs().isNotEmpty()
            notifyDataSetChanged()
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemCustomChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position], position)

        inner class Holder(val b: ItemCustomChannelBinding) : RecyclerView.ViewHolder(b.root) {
            fun button(i: Int): View = when (i) {
                0 -> b.btnCcEdit
                1 -> if (b.btnCcUp.isEnabled) b.btnCcUp else b.btnCcEdit
                2 -> if (b.btnCcDown.isEnabled) b.btnCcDown else b.btnCcEdit
                3 -> b.btnCcToggle
                5 -> if (b.btnCcSend.visibility == View.VISIBLE) b.btnCcSend else b.btnCcToggle
                6 -> b.btnCcCopy
                else -> b.btnCcDelete
            }

            fun bind(c: CustomChannel, position: Int) {
                b.tvCcIcon.text = c.icon
                b.tvCcIcon.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(c.color)
                }
                b.tvCcName.text = c.name
                b.tvCcName.alpha = if (c.enabled) 1f else 0.6f
                b.tvCcSummary.text = CustomChannelEdits.manageSummary(c)
                listOf(b.btnCcEdit, b.btnCcUp, b.btnCcDown, b.btnCcToggle, b.btnCcSend, b.btnCcCopy, b.btnCcDelete).forEach { it.tag = c.id }
                b.btnCcCopy.contentDescription = "Make a copy of ${c.name}"
                b.btnCcCopy.setOnClickListener {
                    if (items.size >= CustomChannel.MAX_CHANNELS) {
                        Toast.makeText(this@CustomChannelsActivity, "You can have up to ${CustomChannel.MAX_CHANNELS} channels.", Toast.LENGTH_LONG).show()
                    } else change(c.id, 6) {
                        movieChannels.duplicateCustom(c.id)?.let { copy ->
                            focusId = copy.id
                            Toast.makeText(this@CustomChannelsActivity, "Made \"${copy.name}\". Edit it to make it your own.", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                b.btnCcSend.visibility = if (canSend) View.VISIBLE else View.GONE
                b.btnCcSend.text = if (narrow) "SEND" else "SEND TO TV"
                b.btnCcSend.contentDescription = "Send ${c.name} to your TV"
                b.btnCcSend.setOnClickListener { sendToTv(c) }
                b.btnCcEdit.contentDescription = "Edit ${c.name}"
                b.btnCcUp.contentDescription = "Move ${c.name} up"
                b.btnCcDown.contentDescription = "Move ${c.name} down"
                b.btnCcDelete.contentDescription = "Delete ${c.name}"
                b.btnCcToggle.text = if (c.enabled) "TURN OFF" else "TURN ON"
                b.btnCcToggle.contentDescription = if (c.enabled) "Turn ${c.name} off: it stays here but leaves Movie Channels" else "Turn ${c.name} on"
                val first = position == 0
                val last = position == items.size - 1
                b.btnCcUp.isEnabled = !first
                b.btnCcUp.alpha = if (first) 0.35f else 1f
                b.btnCcDown.isEnabled = !last
                b.btnCcDown.alpha = if (last) 0.35f else 1f
                b.btnCcEdit.setOnClickListener {
                    focusId = c.id
                    editor.launch(if (c.isSmart) SmartChannelEditorActivity.editIntent(this@CustomChannelsActivity, c.id)
                        else CustomChannelEditorActivity.editIntent(this@CustomChannelsActivity, c.id))
                }
                b.btnCcUp.setOnClickListener { change(c.id, if (position - 1 == 0) 2 else 1) { movieChannels.moveCustom(c.id, -1) } }
                b.btnCcDown.setOnClickListener { change(c.id, if (position + 1 == items.size - 1) 1 else 2) { movieChannels.moveCustom(c.id, 1) } }
                b.btnCcToggle.setOnClickListener { change(c.id, 3) { movieChannels.setCustomEnabled(c.id, !c.enabled) } }
                b.btnCcDelete.setOnClickListener { confirmDelete(c) }
            }
        }
    }

    companion object {
        private const val STATE_FOCUS = "focus"

        fun intent(context: Context): Intent = Intent(context, CustomChannelsActivity::class.java)
    }
}
