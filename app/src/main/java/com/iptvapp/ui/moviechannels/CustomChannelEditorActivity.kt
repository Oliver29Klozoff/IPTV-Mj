package com.iptvapp.ui.moviechannels

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.R
import com.iptvapp.data.moviechannels.CustomChannel
import com.iptvapp.data.moviechannels.CategoryKey
import com.iptvapp.data.moviechannels.CustomChannelEdits
import com.iptvapp.data.moviechannels.MovieChannelSchedule
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.data.moviechannels.MovieGenres
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.databinding.ActivityCustomChannelEditorBinding
import com.iptvapp.databinding.ItemCustomPickBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.ZoneId
import javax.inject.Inject

/**
 * Makes or edits one of My Channels in four steps: 1 Name (and icon, colour), 2 Content (movies,
 * series, categories, favorites, title words), 3 Order, 4 Preview and Create. Everything works by
 * touch or remote: lists are ticked a row at a time, picks are put in order with Up / Down buttons,
 * and the movie and series lists show something to pick from before anything is typed.
 *
 * Nothing is saved until Create (or Save) on the last step; a channel with nothing to play can't be.
 */
@AndroidEntryPoint
class CustomChannelEditorActivity : com.iptvapp.ui.MktvActivity() {

    @Inject lateinit var movieChannels: MovieChannels
    @Inject lateinit var repository: XtreamRepository

    private lateinit var binding: ActivityCustomChannelEditorBinding

    private enum class Step(val title: String) { NAME("NAME"), CONTENT("CHOOSE WHAT PLAYS"), ORDER("ORDER"), PREVIEW("PREVIEW") }

    private enum class Source(val label: String) {
        MOVIES("MOVIES"), SERIES("SERIES"), CATEGORIES("CATEGORIES"), FAVORITES("FAVORITES"), MATCH("TITLE WORDS")
    }

    private var draft = CustomChannel(id = CustomChannel.newId(), name = "")
    /** What it played before this edit: new content starts from the top today. */
    private var originalContent: String? = null
    private var isNew = true
    private var loaded = false
    /** Names to show for picks ("v12" → "Heat") and categories ("c:10" → "Action"). */
    private val labels = HashMap<String, String>()
    private var step = Step.NAME
    private var source = Source.MOVIES
    private var listJob: Job? = null
    private var previewJob: Job? = null
    private var preview: MovieChannels.Preview? = null
    private var saving = false
    /** Movie categories to tick: (key, name, provider name for an extra provider's). */
    private var categories: List<Triple<String, String, String?>>? = null
    private val pickAdapter = PickAdapter(ordering = false)
    private val orderAdapter = PickAdapter(ordering = true)
    private var suppressSearch = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCustomChannelEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout() or
                    androidx.core.view.WindowInsetsCompat.Type.ime()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        binding.rvCcePicks.layoutManager = LinearLayoutManager(this)
        binding.rvCcePicks.adapter = pickAdapter
        binding.rvCcePicks.itemAnimator = null
        binding.rvCceOrder.layoutManager = LinearLayoutManager(this)
        binding.rvCceOrder.adapter = orderAdapter
        binding.rvCceOrder.itemAnimator = null
        // Other providers' titles can't be picked until their movies and series download.
        movieChannels.refreshExtrasIfNeeded()
        lifecycleScope.launch {
            var was = false
            movieChannels.extrasDownloading.collect { busy ->
                if (busy && !was) {
                    Toast.makeText(this@CustomChannelEditorActivity,
                        "Downloading movies and series from your other providers. This can take a minute.", Toast.LENGTH_LONG).show()
                } else if (!busy && was) {
                    Toast.makeText(this@CustomChannelEditorActivity,
                        "Other providers' movies and series are ready to pick", Toast.LENGTH_SHORT).show()
                }
                was = busy
            }
        }

        binding.btnCceClose.setOnClickListener { finish() }
        binding.btnCceBack.setOnClickListener { goBack() }
        binding.btnCceNext.setOnClickListener { goNext() }
        binding.btnCceSaveSend.setOnClickListener { if (step == Step.PREVIEW && loaded && !saving) save(sendToTv = true) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        binding.etCceName.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_NEXT || action == EditorInfo.IME_ACTION_DONE) { goNext(); true } else false
        }
        binding.etCceName.addTextChangedListener(watcher { binding.tvCceNameError.visibility = View.GONE })
        binding.etCceSearch.addTextChangedListener(watcher { if (!suppressSearch) onSearchChanged() })
        binding.etCceSearch.setOnEditorActionListener { v, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE) { hideKeyboard(v); true } else false
        }
        binding.btnCceFavorites.setOnClickListener {
            draft = draft.copy(favorites = !draft.favorites)
            showFavoritesToggle()
            showChosen()
        }
        binding.btnCceShuffle.setOnClickListener { setOrder(CustomChannel.Order.SHUFFLE) }
        binding.btnCceInOrder.setOnClickListener { setOrder(CustomChannel.Order.IN_ORDER) }
        binding.btnCceUsePrefs.setOnClickListener {
            draft = draft.copy(usePrefs = !draft.usePrefs)
            showOrder()
        }
        buildIconAndColorRows()
        buildSourceChips()

        val restored = savedInstanceState?.getString(STATE_DRAFT)?.let { draftFromJson(it) }
        if (restored != null) {
            draft = restored
            isNew = savedInstanceState.getBoolean(STATE_NEW, true)
            originalContent = savedInstanceState.getString(STATE_ORIGINAL)
            savedInstanceState.getString(STATE_LABELS)?.let { readLabels(it) }
            step = Step.entries.getOrElse(savedInstanceState.getInt(STATE_STEP)) { Step.NAME }
            source = Source.entries.getOrElse(savedInstanceState.getInt(STATE_SOURCE)) { Source.MOVIES }
            loaded = true
            showAll(focus = false)
        } else {
            val editId = intent.getStringExtra(EXTRA_ID)
            if (editId == null) {
                val today = MovieChannelSchedule.dayNumber(MovieChannelSchedule.dayStartMs(System.currentTimeMillis(), ZoneId.systemDefault()), ZoneId.systemDefault())
                draft = draft.copy(createdDay = today)
                loaded = true
                showAll(focus = true)
            } else {
                isNew = false
                lifecycleScope.launch {
                    val def = try { movieChannels.customDefinitions().firstOrNull { it.id == editId } }
                        catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                    if (def == null) {
                        Toast.makeText(this@CustomChannelEditorActivity, "That channel isn't there any more.", Toast.LENGTH_LONG).show()
                        finish()
                        return@launch
                    }
                    // In today's provider numbering, as the lists below show them.
                    val current = try { movieChannels.withCurrentServers(def) } catch (e: CancellationException) { throw e } catch (_: Exception) { def }
                    draft = current
                    originalContent = current.contentKey
                    loadPickLabels()
                    loaded = true
                    showAll(focus = true)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!loaded) return
        outState.putString(STATE_DRAFT, draftToJson(draft.copy(name = binding.etCceName.text.toString())))
        outState.putBoolean(STATE_NEW, isNew)
        originalContent?.let { outState.putString(STATE_ORIGINAL, it) }
        outState.putString(STATE_LABELS, JSONObject(labels as Map<*, *>).toString())
        outState.putInt(STATE_STEP, step.ordinal)
        outState.putInt(STATE_SOURCE, source.ordinal)
    }

    private fun showAll(focus: Boolean) {
        binding.tvCceTitle.text = if (isNew) "CREATE A CHANNEL" else "EDIT CHANNEL"
        if (binding.etCceName.text.toString() != draft.name) binding.etCceName.setText(draft.name)
        styleIconAndColorRows()
        showStep(focus)
    }

    // ---- Steps ----

    private fun showStep(focus: Boolean) {
        binding.tvCceStep.text = "STEP ${step.ordinal + 1} OF ${Step.entries.size} · ${step.title}"
        binding.panelCceName.visibility = if (step == Step.NAME) View.VISIBLE else View.GONE
        binding.panelCceContent.visibility = if (step == Step.CONTENT) View.VISIBLE else View.GONE
        binding.panelCceOrder.visibility = if (step == Step.ORDER) View.VISIBLE else View.GONE
        binding.panelCcePreview.visibility = if (step == Step.PREVIEW) View.VISIBLE else View.GONE
        binding.btnCceBack.text = if (step == Step.NAME) "CANCEL" else "BACK"
        binding.btnCceBack.contentDescription = if (step == Step.NAME) "Cancel without saving" else "Back to the previous step"
        binding.btnCceNext.text = when {
            step != Step.PREVIEW -> "NEXT"
            isNew -> "CREATE CHANNEL"
            else -> "SAVE CHANGES"
        }
        binding.btnCceNext.isEnabled = true
        // Save & send: on the last step, when this phone has a TV to send to.
        val canSend = step == Step.PREVIEW && MyChannelTvSend.pairedTvs(this).isNotEmpty()
        binding.btnCceSaveSend.visibility = if (canSend) View.VISIBLE else View.GONE
        binding.btnCceSaveSend.text = if (resources.configuration.screenWidthDp < 480) "SAVE & SEND" else "SAVE & SEND TO TV"
        binding.btnCceSaveSend.isEnabled = true
        when (step) {
            Step.NAME -> if (focus) binding.etCceName.requestFocus()
            Step.CONTENT -> {
                showChosen()
                showSource(resetSearch = false)
                if (focus) chipFor(source)?.requestFocus()
            }
            Step.ORDER -> {
                showOrder()
                if (focus) (if (draft.order == CustomChannel.Order.SHUFFLE) binding.btnCceShuffle else binding.btnCceInOrder).requestFocus()
            }
            Step.PREVIEW -> {
                showPreview()
                if (focus) binding.btnCceNext.requestFocus()
            }
        }
    }

    private fun goNext() {
        if (!loaded || saving) return
        when (step) {
            Step.NAME -> {
                val problem = CustomChannelEdits.nameProblem(binding.etCceName.text.toString())
                if (problem != null) {
                    binding.tvCceNameError.text = problem
                    binding.tvCceNameError.visibility = View.VISIBLE
                    binding.etCceName.requestFocus()
                    return
                }
                draft = draft.copy(name = CustomChannelEdits.nameOrNull(binding.etCceName.text.toString())!!)
                hideKeyboard(binding.etCceName)
                step = Step.CONTENT
            }
            Step.CONTENT -> {
                if (draft.hasNoSources) {
                    binding.tvCceChosen.text = "Choose at least one movie, series, category, your favorites or some title words."
                    return
                }
                hideKeyboard(binding.etCceSearch)
                step = Step.ORDER
            }
            Step.ORDER -> step = Step.PREVIEW
            Step.PREVIEW -> { save(); return }
        }
        showStep(focus = true)
    }

    private fun goBack() {
        if (saving) return
        if (step == Step.NAME || !loaded) { finish(); return }
        step = Step.entries[step.ordinal - 1]
        showStep(focus = true)
    }

    /** Saves the channel; with [sendToTv], then sends the saved copy to a paired TV before closing. */
    private fun save(sendToTv: Boolean = false) {
        val p = preview
        if (p == null || p.isEmpty || draft.hasNoSources) return
        saving = true
        binding.btnCceNext.isEnabled = false
        binding.btnCceSaveSend.isEnabled = false
        if (originalContent != null && originalContent != draft.contentKey) {
            draft = draft.copy(createdDay = MovieChannelSchedule.dayNumber(MovieChannelSchedule.dayStartMs(System.currentTimeMillis(), ZoneId.systemDefault()), ZoneId.systemDefault()))
        }
        lifecycleScope.launch {
            val saved = try {
                if (isNew && movieChannels.customDefinitions().size >= CustomChannel.MAX_CHANNELS) null
                else movieChannels.saveCustom(draft)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (saved == null) {
                saving = false
                binding.btnCceNext.isEnabled = true
                binding.btnCceSaveSend.isEnabled = true
                Toast.makeText(this@CustomChannelEditorActivity,
                    if (isNew) "Couldn't create the channel. You can have up to ${CustomChannel.MAX_CHANNELS}, and a provider must be signed in."
                    else "Couldn't save the channel.", Toast.LENGTH_LONG).show()
                return@launch
            }
            if (sendToTv) { sendSaved(saved); return@launch }
            saving = false
            Toast.makeText(this@CustomChannelEditorActivity, if (isNew) "${saved.name} is on My Channels." else "Saved ${saved.name}.", Toast.LENGTH_SHORT).show()
            closeSaved(saved)
        }
    }

    private fun closeSaved(saved: CustomChannel) {
        saving = false
        setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_ID, saved.id).putExtra(EXTRA_CREATED, isNew))
        finish()
    }

    /**
     * Save & send: [saved] (already kept here) goes to the only paired TV, or the one picked. The
     * editor closes once that's done, whatever the TV said; the channel stays saved either way.
     */
    private fun sendSaved(saved: CustomChannel) {
        MyChannelTvSend.chooseTv(this, saved.name, onCancel = {
            Toast.makeText(this, "Saved ${saved.name}. It wasn't sent.", Toast.LENGTH_SHORT).show()
            closeSaved(saved)
        }) { tv, host, port ->
            Toast.makeText(this, "Saved. Sending \"${saved.name}\" to ${tv.label}…", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val res = MyChannelTvSend.send(this@CustomChannelEditorActivity, tv, host, port, saved)
                if (MyChannelTvSend.offerRepair(this@CustomChannelEditorActivity, tv, res) { closeSaved(saved) }) return@launch
                Toast.makeText(this@CustomChannelEditorActivity,
                    if (res.success && res.queued) "Saved. ${res.message}"
                    else if (res.success) "Saved & sent \"${saved.name}\" to ${tv.label}."
                    else "Saved ${saved.name}, but it wasn't sent: ${res.message}", Toast.LENGTH_LONG).show()
                closeSaved(saved)
            }
        }
    }

    // ---- Step 1: name, icon, colour ----

    private fun buildIconAndColorRows() {
        val icons = binding.rowCceIcons
        CustomChannel.ICONS.forEach { glyph ->
            icons.addView(squareChip(glyph, "Icon $glyph") {
                draft = draft.copy(icon = glyph)
                styleIconAndColorRows()
            }.apply { tag = glyph; textSize = 24f })
        }
        val colors = binding.rowCceColors
        CustomChannel.COLORS.forEachIndexed { i, color ->
            colors.addView(squareChip("", "Colour ${i + 1} of ${CustomChannel.COLORS.size}") {
                draft = draft.copy(color = color)
                styleIconAndColorRows()
            }.apply { tag = color })
        }
    }

    private fun styleIconAndColorRows() {
        for (i in 0 until binding.rowCceIcons.childCount) {
            val v = binding.rowCceIcons.getChildAt(i) as TextView
            val on = v.tag == draft.icon
            v.isSelected = on
            v.alpha = if (on) 1f else 0.55f
            ViewCompat.setStateDescription(v, if (on) "Selected" else null)
        }
        for (i in 0 until binding.rowCceColors.childCount) {
            val v = binding.rowCceColors.getChildAt(i) as TextView
            val color = v.tag as Int
            val on = color == draft.color
            v.text = if (on) "✓" else ""
            v.setTextColor(0xFF000000.toInt())
            v.background = android.graphics.drawable.LayerDrawable(arrayOf(
                GradientDrawable().apply { setColor(color); cornerRadius = dp(8f).toFloat() },
                getDrawable(R.drawable.rack_row_bg),
            ))
            ViewCompat.setStateDescription(v, if (on) "Selected" else null)
        }
    }

    private fun squareChip(text: String, desc: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        isFocusable = true
        isClickable = true
        gravity = Gravity.CENTER
        setBackgroundResource(R.drawable.rack_row_bg)
        setTextColor(getColor(R.color.rack_text))
        textSize = 18f
        contentDescription = desc
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(56f), dp(56f)).apply { marginEnd = dp(8f) }
    }

    // ---- Step 2: content ----

    private fun buildSourceChips() {
        val row = binding.rowCceSources
        Source.entries.forEach { s ->
            row.addView(TextView(this).apply {
                tag = s
                isFocusable = true
                isClickable = true
                gravity = Gravity.CENTER
                minHeight = dp(48f)
                setPadding(dp(14f), 0, dp(14f), 0)
                setBackgroundResource(R.drawable.rack_row_bg)
                typeface = ResourcesCompat.getFont(context, R.font.barlow_condensed_semibold)
                letterSpacing = 0.06f
                textSize = 15f
                setOnClickListener {
                    if (source == s) return@setOnClickListener
                    source = s
                    showSource(resetSearch = true)
                }
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8f) }
            })
        }
    }

    private fun chipFor(s: Source): View? = (0 until binding.rowCceSources.childCount)
        .map { binding.rowCceSources.getChildAt(it) }.firstOrNull { it.tag == s }

    private fun styleSourceChips() {
        val accent = getColor(R.color.oled_cyan_primary)
        for (i in 0 until binding.rowCceSources.childCount) {
            val chip = binding.rowCceSources.getChildAt(i) as TextView
            val s = chip.tag as Source
            val count = when (s) {
                Source.MOVIES -> draft.movieCount
                Source.SERIES -> draft.seriesCount
                Source.CATEGORIES -> draft.categoryIds.size
                Source.FAVORITES -> if (draft.favorites) 1 else 0
                Source.MATCH -> if (draft.titleMatch.isNotBlank()) 1 else 0
            }
            chip.text = when {
                count == 0 -> s.label
                s == Source.FAVORITES || s == Source.MATCH -> "${s.label} ✓"
                else -> "${s.label} · $count"
            }
            val on = s == source
            chip.isSelected = on
            chip.setTextColor(if (on) accent else getColor(R.color.rack_text_secondary))
            chip.contentDescription = "${s.label.lowercase()}, ${if (count == 0) "none chosen" else "$count chosen"}"
            ViewCompat.setStateDescription(chip, if (on) "Showing" else null)
        }
    }

    private fun showChosen() {
        binding.tvCceChosen.text = CustomChannelEdits.chosenSummary(draft)
        styleSourceChips()
    }

    /** Shows [source]'s list. [resetSearch]: a different source, so the search box starts empty (or with the title words). */
    private fun showSource(resetSearch: Boolean) {
        styleSourceChips()
        val search = binding.etCceSearch
        binding.btnCceFavorites.visibility = if (source == Source.FAVORITES) View.VISIBLE else View.GONE
        search.visibility = if (source == Source.FAVORITES) View.GONE else View.VISIBLE
        val (hint, note) = when (source) {
            Source.MOVIES -> "Search movies" to "Tick movies to add them. Nothing typed: the newest movies."
            Source.SERIES -> "Search series" to "Tick series to add them. Each plays its episodes in order. Nothing typed: your favorites, then A to Z."
            Source.CATEGORIES -> "Filter categories" to "Tick whole movie categories. HD and 4K copies of the same film play once."
            Source.FAVORITES -> "" to "Your favorite movies (this profile's), as they are each day."
            Source.MATCH -> "Words in the title, like Star Wars" to "Every movie whose title has all these words: good for a franchise."
        }
        search.hint = hint
        search.contentDescription = hint
        binding.tvCceSourceNote.text = note
        if (resetSearch) {
            suppressSearch = true
            search.setText(if (source == Source.MATCH) draft.titleMatch else "")
            suppressSearch = false
        }
        if (source == Source.FAVORITES) showFavoritesToggle()
        loadList()
    }

    private fun showFavoritesToggle() {
        val on = draft.favorites
        binding.btnCceFavorites.text = (if (on) "☑  " else "☐  ") + "Play my favorite movies"
        ViewCompat.setStateDescription(binding.btnCceFavorites, if (on) "On" else "Off")
        styleSourceChips()
    }

    private fun onSearchChanged() {
        if (source == Source.MATCH) {
            draft = draft.copy(titleMatch = binding.etCceSearch.text.toString().trim().take(CustomChannel.MAX_MATCH))
            showChosen()
        }
        loadList(debounce = true)
    }

    /** The list under the source: searched off the main thread; a newer search cancels an older one. */
    private fun loadList(debounce: Boolean = false) {
        listJob?.cancel()
        val query = binding.etCceSearch.text.toString().trim()
        val forSource = source
        listJob = lifecycleScope.launch {
            if (debounce) delay(SEARCH_DELAY_MS)
            val rows: List<PickRow> = try {
                withContext(Dispatchers.IO) { rowsFor(forSource, query) }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            if (forSource != source || step != Step.CONTENT) return@launch
            pickAdapter.submit(rows)
            binding.tvCceListEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            binding.tvCceListEmpty.text = when (forSource) {
                Source.MATCH -> if (query.isEmpty()) "Type some words from the titles you want." else "No movie titles have all of those words."
                Source.FAVORITES -> "No favorite movies yet. Star movies in Movies to add them."
                Source.CATEGORIES -> if (query.isEmpty()) "No movie categories yet." else "No categories match."
                else -> if (query.isEmpty()) "Nothing here yet." else "Nothing matches. Try fewer letters."
            }
            if (forSource == Source.MATCH && query.isNotEmpty()) binding.tvCceSourceNote.text =
                if (rows.size >= LIST_LIMIT) "$LIST_LIMIT+ movies have those words. Add more words to narrow it." else "${rows.size} movies have those words."
        }
    }

    /** The extra providers' names by index (none: only the main provider is listed). */
    private var serverNames: Map<Int, String>? = null

    private suspend fun extraNames(): Map<Int, String> =
        serverNames ?: repository.movieChannelExtraServers().associate { it.index to it.nickname }.also { serverNames = it }

    /**
     * [s]'s rows: the main provider's first, then each extra provider's, labelled with its name. An
     * extra provider's movie is "v0:12" (series "s0:7", category "m0:30").
     */
    private suspend fun rowsFor(s: Source, query: String): List<PickRow> {
        val names = extraNames()
        val us = movieChannels.usOnly
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return when (s) {
            Source.MOVIES -> repository.movieChannelPickMovies(query, LIST_LIMIT, us).map { m -> PickRow("v${m.streamId}", m.name.trim(), null, checkable = true) } +
                (if (names.isEmpty()) emptyList() else repository.movieChannelMergedPickMovies(query, LIST_LIMIT, us).map { m ->
                    PickRow(CustomChannel.Companion.Entry.Movie(m.streamId, m.serverIndex).sortKey, m.name.trim(), names[m.serverIndex], checkable = true)
                })
            Source.SERIES -> repository.movieChannelPickSeries(query, LIST_LIMIT, us).map { m ->
                PickRow("s${m.seriesId}", m.name.trim(), m.genre?.takeIf { it.isNotBlank() }, checkable = true)
            } + (if (names.isEmpty()) emptyList() else repository.movieChannelMergedPickSeries(query, LIST_LIMIT, us).map { m ->
                PickRow(CustomChannel.Companion.Entry.Show(m.seriesId, m.serverIndex).sortKey, m.name.trim(),
                    listOfNotNull(names[m.serverIndex], m.genre?.takeIf { it.isNotBlank() }).joinToString(" · "), checkable = true)
            })
            Source.CATEGORIES -> {
                val all = categories ?: run {
                    val filled = repository.movieChannelFilledCategories().first
                    // US ONLY (Movie Channels' switch, on unless turned off): just US / EN categories.
                    val allowed = repository.movieChannelEnglishCategories("vod", us)
                    val main = repository.getVodCategories().first().filter { it.categoryId in filled && (allowed == null || it.categoryId in allowed) }
                        .map { Triple(it.categoryId, it.categoryName.trim(), null as String?) }
                    val extra = if (names.isEmpty()) emptyList() else repository.movieChannelMergedCategories()
                        .filter { (_, _, name) -> !us || com.iptvapp.util.CategoryLanguage.isEnglish(name) }
                        .map { (i, id, name) -> Triple(CategoryKey(i, id).key, name, names[i]) }
                    (main + extra).also { categories = it }
                }
                all.filter { (_, name, _) -> words.all { it in name.lowercase() } }.map { (id, name, from) ->
                    PickRow("c:$id", name, listOfNotNull(from, if (MovieGenres.is4k(name)) "4K" else null).joinToString(" · ").ifEmpty { null }, checkable = true)
                }
            }
            Source.FAVORITES -> repository.movieChannelFavoriteMovies(us).take(LIST_LIMIT).map { m ->
                PickRow("f${m.streamId}", m.name.trim(), null, checkable = false)
            } + (if (names.isEmpty()) emptyList() else repository.movieChannelMergedFavoriteMovies(us).take(LIST_LIMIT).map { m ->
                PickRow("f${m.serverIndex}:${m.streamId}", m.name.trim(), names[m.serverIndex], checkable = false)
            })
            Source.MATCH -> if (query.isBlank()) emptyList() else {
                fun has(n: String) = n.lowercase().let { l -> words.all { it in l } }
                repository.movieChannelMoviesMatching(query, LIST_LIMIT, us).filter { has(it.name) }
                    .map { m -> PickRow("m${m.streamId}", m.name.trim(), null, checkable = false) } +
                    (if (names.isEmpty()) emptyList() else repository.movieChannelMergedMoviesMatching(query, LIST_LIMIT, us).filter { has(it.name) }
                        .map { m -> PickRow("m${m.serverIndex}:${m.streamId}", m.name.trim(), names[m.serverIndex], checkable = false) })
            }
        }
    }

    private fun isTicked(key: String): Boolean = when {
        key.startsWith("c:") -> key.removePrefix("c:") in draft.categoryIds
        else -> key in draft.picks
    }

    private fun toggle(key: String) {
        val result = if (key.startsWith("c:")) CustomChannelEdits.toggleCategory(draft, key.removePrefix("c:"))
            else CustomChannelEdits.togglePick(draft, key)
        when (result) {
            is CustomChannelEdits.Result.Ok -> { draft = result.channel; showChosen() }
            is CustomChannelEdits.Result.Refused -> Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
        }
    }

    // ---- Step 3: order ----

    private fun setOrder(order: CustomChannel.Order) {
        draft = draft.copy(order = order)
        showOrder()
    }

    private fun showOrder() {
        val shuffle = draft.order == CustomChannel.Order.SHUFFLE
        binding.btnCceShuffle.text = (if (shuffle) "◉  " else "○  ") + "Shuffle every day"
        binding.btnCceInOrder.text = (if (!shuffle) "◉  " else "○  ") + "Play in the order I chose"
        ViewCompat.setStateDescription(binding.btnCceShuffle, if (shuffle) "Selected" else "Not selected")
        ViewCompat.setStateDescription(binding.btnCceInOrder, if (!shuffle) "Selected" else "Not selected")
        // Smart Movie Channels: only for what categories, favorites and title words bring in.
        val hasRules = draft.categoryIds.isNotEmpty() || draft.favorites || draft.titleMatch.isNotBlank()
        binding.btnCceUsePrefs.visibility = if (hasRules) View.VISIBLE else View.GONE
        binding.btnCceUsePrefs.text = (if (draft.usePrefs) "☑  " else "☐  ") +
            "Use my Movie Channel Preferences (release years, rating) for categories, favorites and title words. Your own picks always play."
        ViewCompat.setStateDescription(binding.btnCceUsePrefs, if (draft.usePrefs) "On" else "Off")
        val picks = draft.picks
        binding.tvCceOrderNote.text = buildString {
            append("Either way it plays around the clock and starts again when it gets to the end. Series always play their episodes in order.")
            if (picks.size > 1 && !shuffle) append(" Put your picks in order below.")
            if (draft.categoryIds.isNotEmpty() || draft.favorites || draft.titleMatch.isNotBlank()) append(" Categories, favorites and title words play after your picks.")
        }
        val rows = if (shuffle) emptyList() else picks.map { key ->
            PickRow(key, labels[key] ?: "No longer in your catalog", if (key.startsWith("s")) "Series" else "Movie", checkable = false)
        }
        orderAdapter.submit(rows)
        binding.rvCceOrder.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun movePick(key: String, delta: Int, keepFocusOn: Int) {
        val before = draft.picks.indexOf(key)
        draft = CustomChannelEdits.movePick(draft, key, delta)
        val after = draft.picks.indexOf(key)
        showOrder()
        if (after != before) binding.rvCceOrder.post {
            binding.rvCceOrder.scrollToPosition(after)
            binding.rvCceOrder.post {
                val h = binding.rvCceOrder.findViewHolderForAdapterPosition(after) as? PickAdapter.Holder
                h?.button(keepFocusOn)?.let { if (it.visibility == View.VISIBLE) it.requestFocus() }
            }
        }
    }

    private fun removePick(key: String, position: Int) {
        draft = draft.copy(picks = draft.picks - key)
        showOrder()
        binding.rvCceOrder.post {
            val at = position.coerceAtMost(orderAdapter.itemCount - 1)
            val h = binding.rvCceOrder.findViewHolderForAdapterPosition(at) as? PickAdapter.Holder
            (h?.button(2) ?: binding.btnCceInOrder).requestFocus()
        }
    }

    // ---- Step 4: preview ----

    private fun showPreview() {
        binding.tvCcePreviewName.text = draft.icon + "  " + draft.name
        binding.tvCcePreviewName.setTextColor(draft.color)
        binding.tvCcePreviewSummary.text = "Looking at what's in your catalog…"
        binding.tvCcePreviewList.text = ""
        binding.btnCceNext.isEnabled = false
        preview = null
        previewJob?.cancel()
        val asked = draft
        previewJob = lifecycleScope.launch {
            val p = try { movieChannels.previewCustom(asked) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { MovieChannels.Preview(0, 0, emptyList()) }
            // Changed since (went back and edited): this answer is for an older channel.
            if (asked != draft || step != Step.PREVIEW) return@launch
            preview = p
            binding.tvCcePreviewSummary.text = CustomChannelEdits.previewSummary(p, draft.order)
            binding.tvCcePreviewList.text = p.sample.mapIndexed { i, t -> "${i + 1}.  $t" }.joinToString("\n")
            binding.btnCceNext.isEnabled = !p.isEmpty
            if (p.isEmpty) binding.btnCceBack.requestFocus()
        }
    }

    // ---- Picks' names when editing ----

    private suspend fun loadPickLabels() {
        val movies = draft.movieIds
        val series = draft.seriesIds
        val extra = draft.pickedEntries.filter { it.serverIndex >= 0 }.groupBy { it.serverIndex }
        // Looked up off the main thread, kept on it (the map is the screen's).
        val found = try {
            withContext(Dispatchers.IO) {
                repository.movieChannelMoviesByIds(movies).map { "v${it.streamId}" to it.name.trim() } +
                    repository.movieChannelSeriesByIds(series).map { "s${it.seriesId}" to it.name.trim() } +
                    extra.flatMap { (i, list) ->
                        repository.movieChannelMergedMoviesByIds(i, list.filterIsInstance<CustomChannel.Companion.Entry.Movie>().map { it.streamId })
                            .map { CustomChannel.Companion.Entry.Movie(it.streamId, i).sortKey to it.name.trim() } +
                            repository.movieChannelMergedSeriesByIds(i, list.filterIsInstance<CustomChannel.Companion.Entry.Show>().map { it.seriesId })
                                .map { CustomChannel.Companion.Entry.Show(it.seriesId, i).sortKey to it.name.trim() }
                    }
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        found.forEach { (k, v) -> labels[k] = v }
    }

    private fun readLabels(json: String) {
        try {
            val o = JSONObject(json)
            for (k in o.keys()) labels[k] = o.optString(k)
        } catch (_: Exception) {}
    }

    // ---- Helpers ----

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    private fun hideKeyboard(v: View) {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
    }

    private fun watcher(onChange: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) = onChange()
    }

    /** One row: [checkable] is a tick row; otherwise shown only (favorites, title matches) or put in order. */
    private class PickRow(val key: String, val title: String, val sub: String?, val checkable: Boolean)

    /** The editor's rows: tick rows (content) or order rows (Up / Down / Remove). */
    private inner class PickAdapter(private val ordering: Boolean) : RecyclerView.Adapter<PickAdapter.Holder>() {

        private var rows: List<PickRow> = emptyList()

        fun submit(list: List<PickRow>) {
            rows = list
            notifyDataSetChanged()
        }

        override fun getItemCount() = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemCustomPickBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(rows[position], position)

        inner class Holder(val b: ItemCustomPickBinding) : RecyclerView.ViewHolder(b.root) {
            fun button(i: Int): View = when (i) { 0 -> b.btnCpUp; 1 -> b.btnCpDown; else -> b.btnCpRemove }

            fun bind(row: PickRow, position: Int) {
                b.tvCpTitle.text = row.title
                b.tvCpSub.text = row.sub
                b.tvCpSub.visibility = if (row.sub.isNullOrBlank()) View.GONE else View.VISIBLE
                listOf(b.btnCpUp, b.btnCpDown, b.btnCpRemove).forEach { it.visibility = if (ordering) View.VISIBLE else View.GONE }
                if (ordering) {
                    b.tvCpMark.text = "${position + 1}"
                    b.cpRow.isFocusable = false
                    b.cpRow.isClickable = false
                    b.cpRow.setOnClickListener(null)
                    b.cpRow.contentDescription = null
                    b.btnCpUp.contentDescription = "Move ${row.title} earlier"
                    b.btnCpDown.contentDescription = "Move ${row.title} later"
                    b.btnCpRemove.contentDescription = "Remove ${row.title}"
                    b.btnCpUp.isEnabled = position > 0
                    b.btnCpUp.alpha = if (position > 0) 1f else 0.35f
                    b.btnCpDown.isEnabled = position < rows.size - 1
                    b.btnCpDown.alpha = if (position < rows.size - 1) 1f else 0.35f
                    b.btnCpUp.setOnClickListener { movePick(row.key, -1, 0) }
                    b.btnCpDown.setOnClickListener { movePick(row.key, 1, 1) }
                    b.btnCpRemove.setOnClickListener { removePick(row.key, bindingAdapterPosition) }
                    return
                }
                b.cpRow.isFocusable = true
                if (!row.checkable) {
                    b.tvCpMark.text = "•"
                    b.cpRow.isClickable = false
                    b.cpRow.setOnClickListener(null)
                    b.cpRow.contentDescription = row.title
                    ViewCompat.setStateDescription(b.cpRow, null)
                    return
                }
                fun show() {
                    val on = isTicked(row.key)
                    b.tvCpMark.text = if (on) "☑" else "☐"
                    b.tvCpMark.setTextColor(if (on) getColor(R.color.oled_cyan_primary) else getColor(R.color.rack_text_secondary))
                    b.cpRow.contentDescription = row.title + (row.sub?.let { ", $it" } ?: "")
                    ViewCompat.setStateDescription(b.cpRow, if (on) "Ticked" else "Not ticked")
                }
                show()
                b.cpRow.isClickable = true
                b.cpRow.setOnClickListener {
                    labels[row.key] = row.title
                    toggle(row.key)
                    show()
                }
            }
        }
    }

    companion object {
        const val EXTRA_ID = "custom_channel_id"
        /** In the result: the channel was new (not an edit). */
        const val EXTRA_CREATED = "custom_channel_created"
        private const val STATE_DRAFT = "draft"
        private const val STATE_NEW = "is_new"
        private const val STATE_ORIGINAL = "original_content"
        private const val STATE_LABELS = "labels"
        private const val STATE_STEP = "step"
        private const val STATE_SOURCE = "source"
        private const val LIST_LIMIT = 100
        private const val SEARCH_DELAY_MS = 250L

        /** The draft for a screen rotation: [CustomChannel.toJson], which also keeps a name still blank. */
        fun draftToJson(c: CustomChannel): String = c.toJson().put("draftName", c.name).toString()

        fun draftFromJson(json: String): CustomChannel? = try {
            val o = JSONObject(json)
            val name = o.optString("draftName")
            CustomChannel.fromJson(o.put("name", "draft"))?.copy(name = name)
        } catch (_: Exception) {
            null
        }

        fun createIntent(context: Context): Intent = Intent(context, CustomChannelEditorActivity::class.java)
        fun editIntent(context: Context, id: String): Intent = Intent(context, CustomChannelEditorActivity::class.java).putExtra(EXTRA_ID, id)
    }
}
