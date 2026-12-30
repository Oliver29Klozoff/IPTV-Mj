package com.iptvapp.ui.favorites

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.data.favorites.FavoriteMatch
import com.iptvapp.data.favorites.FavoriteMover
import com.iptvapp.data.repository.XtreamRepository.ChannelServer
import com.iptvapp.databinding.ActivityMoveFavoritesBinding
import com.iptvapp.databinding.ItemSmartChannelBinding
import com.iptvapp.ui.smart.DialogFocus
import com.iptvapp.util.rethrowIfCancelled
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The list and what has been chosen in it; kept through a turn of the screen. */
@HiltViewModel
class MoveFavoritesViewModel @Inject constructor(private val mover: FavoriteMover) : ViewModel() {
    data class Item(val row: FavoriteMover.Row, /** Null: stays where it is. */ val chosen: FavoriteMatch.Channel?, val answered: Boolean)

    data class State(
        val busy: String? = "Looking at your providers…",
        val servers: List<ChannelServer> = emptyList(),
        val target: ChannelServer? = null,
        val items: List<Item> = emptyList(),
        /** Every move since the screen opened, for Undo: the last one goes back first. */
        val done: List<FavoriteMover.Done> = emptyList(),
        val note: String? = null,
    ) {
        val ready get() = items.filter { it.chosen != null }
        val unsure get() = items.filter { it.chosen == null && !it.answered && it.row.options.isNotEmpty() }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private var job: Job? = null

    init { load(null) }

    fun load(wanted: ChannelServer?) = work("Looking for your favorites…") {
        val servers = mover.servers()
        // A server that joins several providers is what this is for, so it's suggested first.
        val target = (if (wanted != null) servers.firstOrNull { it.index == wanted.index } else servers.firstOrNull { it.providers.isNotEmpty() } ?: servers.lastOrNull())
            ?.takeIf { servers.size > 1 }
        _state.update { it.copy(servers = servers, target = target, items = emptyList(), note = null) }
        val rows = target?.let { mover.plan(it) }.orEmpty()
        _state.update { s -> s.copy(items = rows.map { Item(it, it.options.firstOrNull()?.takeIf { _ -> it.verdict == FavoriteMatch.Verdict.SURE }, false) }) }
    }

    fun choose(place: FavoriteMover.Place, channel: FavoriteMatch.Channel?) = _state.update { s ->
        s.copy(items = s.items.map { if (it.row.favorite.place == place) it.copy(chosen = channel, answered = true) else it })
    }

    fun acceptSuggestions() = _state.update { s ->
        val unsure = s.unsure.map { it.row.favorite.place }.toSet()
        s.copy(items = s.items.map { if (it.row.favorite.place in unsure) it.copy(chosen = it.row.options.first(), answered = true) else it })
    }

    fun move(keepOld: Boolean) = work("Moving…") {
        val s = _state.value
        val target = s.target ?: return@work
        val done = mover.apply(target, s.ready.map { FavoriteMover.Pick(it.row.favorite, it.chosen!!.streamId) }, keepOld)
        if (done == null) { _state.update { it.copy(note = CHANGED) }; return@work }
        val left = mover.plan(target).associateBy { it.favorite.place }
        val skipped = if (done.skipped == 0) "" else " ${done.skipped} couldn't be moved: the channel is gone or was no longer a favorite."
        _state.update { now ->
            now.copy(done = if (done.moved > 0) now.done + done else now.done, note = "${count(done.moved)} now on ${target.name}.$skipped",
                items = if (keepOld) emptyList() else now.items.filter { it.chosen == null && it.row.favorite.place in left })
        }
    }

    fun undo() = work("Putting them back…") {
        val s = _state.value
        val done = s.done.lastOrNull() ?: return@work
        if (!mover.undo(done)) { _state.update { it.copy(done = emptyList(), note = CHANGED) }; return@work }
        val rows = mover.plan(s.target ?: return@work)
        _state.update { now -> now.copy(done = now.done.dropLast(1), note = "${count(done.moved)} back as before.",
            items = rows.map { Item(it, it.options.firstOrNull()?.takeIf { _ -> it.verdict == FavoriteMatch.Verdict.SURE }, false) }) }
    }

    suspend fun search(words: String): List<FavoriteMatch.Channel> = _state.value.target?.let { mover.search(it, words) }.orEmpty()

    private fun work(busy: String, block: suspend () -> Unit) {
        if (job?.isActive == true) return
        _state.update { it.copy(busy = busy) }
        job = viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                rethrowIfCancelled(e)
                android.util.Log.e("MoveFavorites", "failed", e)
                _state.update { it.copy(note = "That didn't work. Go back and try again.") }
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    companion object {
        const val CHANGED = "Your providers have changed. Go back and open this again."
        fun count(n: Int) = if (n == 1) "1 favorite is" else "$n favorites are"
    }
}

/** Settings → Channels & Guide → Move favorites: old providers' favorite channels, found again on another one. */
@AndroidEntryPoint
class MoveFavoritesActivity : com.iptvapp.ui.MktvActivity() {
    private lateinit var binding: ActivityMoveFavoritesBinding
    private val vm: MoveFavoritesViewModel by viewModels()
    private val adapter = Rows()
    private val dialogs = ArrayList<AlertDialog>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMoveFavoritesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter
        binding.btnBack.setOnClickListener { finish() }
        binding.btnTarget.setOnClickListener { if (idle()) pickTarget() }
        binding.btnAccept.setOnClickListener { if (idle()) vm.acceptSuggestions() }
        binding.btnMove.setOnClickListener { if (idle()) confirmMove() }
        binding.btnUndo.setOnClickListener { vm.undo() }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { vm.state.collect(::show) } }
    }

    override fun onDestroy() {
        dialogs.toList().forEach { it.dismiss() }
        super.onDestroy()
    }

    // Not by disabling the buttons: a remote would lose its place each time.
    private fun idle() = vm.state.value.busy == null

    private fun show(s: MoveFavoritesViewModel.State) {
        val hadFocus = currentFocus
        binding.btnTarget.text = "To: ${s.target?.name ?: "choose"}"
        binding.btnTarget.visibility = if (s.servers.size > 1) View.VISIBLE else View.GONE
        binding.btnMove.text = "Move ${s.ready.size}"
        binding.btnMove.visibility = if (s.ready.isNotEmpty()) View.VISIBLE else View.GONE
        binding.btnAccept.text = if (s.unsure.size == 1) "Accept suggestion" else "Accept ${s.unsure.size} suggestions"
        binding.btnAccept.visibility = if (s.unsure.isNotEmpty()) View.VISIBLE else View.GONE
        binding.btnUndo.visibility = if (s.done.isNotEmpty()) View.VISIBLE else View.GONE
        binding.status.text = s.busy ?: s.note ?: when {
            s.servers.size < 2 -> "This needs two providers. Add the new one next to the old one first, under Providers & sources, and download its channels."
            s.items.isEmpty() -> "No favorite channels to move: everything in Favorites is already on ${s.target?.name}, or there are none yet."
            else -> "${s.items.size} favorite channels from your other providers. Nothing changes until you press Move. Press a channel to pick another match."
        }
        adapter.submit(rowsOf(s))
        // A remote must not be left with nothing in focus when its button goes away.
        if (hadFocus != null && !hadFocus.isShown) {
            listOf(binding.btnUndo, binding.btnMove, binding.btnTarget).firstOrNull { it.isShown }?.requestFocus() ?: binding.btnBack.requestFocus()
        }
    }

    private sealed class Line {
        data class Header(val title: String) : Line()
        data class Channel(val item: MoveFavoritesViewModel.Item, val target: String) : Line()
    }

    private fun rowsOf(s: MoveFavoritesViewModel.State): List<Line> {
        val target = s.target?.name.orEmpty()
        val unsure = s.unsure
        fun section(title: String, items: List<MoveFavoritesViewModel.Item>) =
            if (items.isEmpty()) emptyList() else listOf(Line.Header("$title (${items.size})")) + items.map { Line.Channel(it, target) }
        val staying = s.items.filter { it.chosen == null && it !in unsure }
        return section("Please check", unsure) +
            section("Not found on $target", staying.filter { !it.answered }) +
            section("Staying where they are", staying.filter { it.answered }) +
            section("Ready to move", s.ready)
    }

    private fun label(c: FavoriteMatch.Channel): String =
        c.name + listOfNotNull(c.category, c.provider).filter { it.isNotBlank() }.joinToString("") { " · $it" }

    private fun pickTarget() {
        val servers = vm.state.value.servers
        open(AlertDialog.Builder(this).setTitle("Move favorites to")
            .setItems(servers.map { it.name }.toTypedArray()) { _, i -> vm.load(servers[i]) }
            .setNegativeButton("Cancel", null), binding.btnTarget)
    }

    private fun confirmMove() {
        val s = vm.state.value
        val target = s.target ?: return
        val left = s.items.size - s.ready.size
        val text = buildString {
            append("${s.ready.size} favorite ${if (s.ready.size == 1) "channel" else "channels"} will be on ${target.name}, in the same folders and order.")
            append("\n\nMove takes the old ones out of Favorites. Keep both leaves them in. The old channels themselves stay on their provider either way.")
            if (left > 0) append("\n\n$left ${if (left == 1) "stays" else "stay"} as they are now.")
            if (s.ready.any { it.row.favorite.numbered }) append("\n\nChannel numbers you gave the old channels stay with those channels.")
        }
        open(AlertDialog.Builder(this).setTitle("Move to ${target.name}?").setMessage(text)
            .setPositiveButton("Move") { _, _ -> vm.move(keepOld = false) }
            .setNeutralButton("Keep both") { _, _ -> vm.move(keepOld = true) }
            .setNegativeButton("Cancel", null), binding.btnMove)
    }

    private fun pickMatch(anchor: View, item: MoveFavoritesViewModel.Item) {
        if (!idle()) return
        val options = item.row.options
        choose(anchor, item, item.row.favorite.channel.name, options)
    }

    private fun choose(anchor: View, item: MoveFavoritesViewModel.Item, title: String, options: List<FavoriteMatch.Channel>) {
        val place = item.row.favorite.place
        val labels = options.map { (if (it.streamId == item.chosen?.streamId) "✓ " else "") + label(it) } + "Search by name…" + "Don't move this one"
        open(AlertDialog.Builder(this).setTitle(title).setItems(labels.toTypedArray()) { _, i ->
            when (i) {
                options.size -> askWords(anchor, item)
                options.size + 1 -> vm.choose(place, null)
                else -> vm.choose(place, options[i])
            }
        }.setNegativeButton("Cancel", null), anchor)
    }

    private fun askWords(anchor: View, item: MoveFavoritesViewModel.Item) {
        val input = EditText(this).apply {
            setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT; imeOptions = EditorInfo.IME_ACTION_SEARCH
            setText(item.row.favorite.channel.name.substringAfterLast('|').trim()); selectAll()
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = FrameLayout(this).apply { setPadding(pad, 0, pad, 0); addView(input) }
        fun go() {
            val words = input.text.toString()
            lifecycleScope.launch {
                val found = vm.search(words)
                if (!isFinishing) choose(anchor, item, if (found.isEmpty()) "Nothing found for \"$words\"" else "Found for \"$words\"", found)
            }
        }
        val dialog = open(AlertDialog.Builder(this).setTitle("Search on ${vm.state.value.target?.name}").setView(box)
            .setPositiveButton("Search") { _, _ -> go() }.setNegativeButton("Cancel", null), anchor)
        input.setOnEditorActionListener { _, _, _ -> dialog.dismiss(); go(); true }
        input.requestFocus()
    }

    private fun open(builder: AlertDialog.Builder, anchor: View): AlertDialog {
        val dialog = builder.create()
        dialog.setOnDismissListener { dialogs.remove(dialog); DialogFocus.restore(anchor) }
        dialogs += dialog
        dialog.show()
        return dialog
    }

    private inner class Rows : RecyclerView.Adapter<Rows.Holder>() {
        private var lines: List<Line> = emptyList()

        fun submit(next: List<Line>) {
            if (next == lines) return
            // The row under the remote's focus keeps it when only its own match changes.
            val was = lines; lines = next
            if (was.size == next.size) was.indices.forEach { if (was[it] != next[it]) notifyItemChanged(it, Unit) } else notifyDataSetChanged()
        }

        override fun getItemCount() = lines.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(ItemSmartChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val b = holder.binding
            val line = lines[position]
            val channel = line as? Line.Channel
            b.root.isFocusable = channel != null
            b.root.isClickable = channel != null
            b.title.setTextColor(getColor(if (channel != null) com.iptvapp.R.color.rack_text else com.iptvapp.R.color.rack_text_secondary))
            b.detail.visibility = if (channel != null) View.VISIBLE else View.GONE
            when (line) {
                is Line.Header -> { b.title.text = line.title; b.root.setOnClickListener(null); b.root.isClickable = false }
                is Line.Channel -> {
                    val item = line.item
                    val f = item.row.favorite
                    b.title.text = f.channel.name
                    val to = item.chosen ?: item.row.options.firstOrNull()?.takeIf { !item.answered }
                    b.detail.text = "From ${f.providerName}" + when {
                        to == null -> ""
                        item.chosen == null -> "\nMaybe ${label(to)}"
                        else -> "\nTo ${label(to)}"
                    }
                    b.root.setOnClickListener { pickMatch(it, item) }
                }
            }
        }

        inner class Holder(val binding: ItemSmartChannelBinding) : RecyclerView.ViewHolder(binding.root)
    }

    companion object {
        fun intent(context: Context) = Intent(context, MoveFavoritesActivity::class.java)
    }
}
