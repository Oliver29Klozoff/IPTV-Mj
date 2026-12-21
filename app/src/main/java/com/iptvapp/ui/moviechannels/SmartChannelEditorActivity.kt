package com.iptvapp.ui.moviechannels

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.iptvapp.R
import com.iptvapp.data.moviechannels.CustomChannel
import com.iptvapp.data.moviechannels.MovieChannelSchedule
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.data.moviechannels.MovieDetailsStore
import com.iptvapp.data.moviechannels.MovieGenres
import com.iptvapp.data.moviechannels.SmartNames
import com.iptvapp.data.moviechannels.SmartPresets
import com.iptvapp.data.moviechannels.SmartRuleParser
import com.iptvapp.data.moviechannels.SmartRules
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.databinding.ActivitySmartChannelEditorBinding
import com.iptvapp.databinding.ItemSmartMovieBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject

/**
 * Smart Channel Builder: makes or edits a Smart Channel (one of My Channels that plays whatever
 * matches its rules) in four steps: Start (describe it in words, or a preset), Rules, Preview,
 * Save. Works by touch and by remote; nothing is saved until Save.
 */
@AndroidEntryPoint
class SmartChannelEditorActivity : com.iptvapp.ui.MktvActivity() {

    @Inject lateinit var movieChannels: MovieChannels
    @Inject lateinit var repository: XtreamRepository

    private lateinit var binding: ActivitySmartChannelEditorBinding

    private enum class Step(val title: String) { START("1 OF 4 · START"), RULES("2 OF 4 · RULES"), PREVIEW("3 OF 4 · PREVIEW"), SAVE("4 OF 4 · NAME AND SAVE") }
    private enum class Sort(val label: String) { RATING("RATING"), TITLE("TITLE"), YEAR("YEAR"), NEWEST("RECENTLY ADDED"), PROVIDER("PROVIDER") }

    private var draft = CustomChannel(id = CustomChannel.newId(), name = "", rules = SmartRules(preset = "custom"))
    private val rules: SmartRules get() = draft.rules ?: SmartRules()
    private var isNew = true
    private var step = Step.START
    private var sort = Sort.RATING
    private var advanced = false
    private var servers: List<XtreamRepository.MovieChannelServer> = emptyList()
    /** The last scan, and the rules it was for (only saved with the channel when they still agree). */
    private var scan: MovieChannels.SmartScan? = null
    private var scanFor: String? = null
    private var countJob: Job? = null
    private var checkJob: Job? = null
    private var reading: SmartRuleParser.Result? = null
    /** The name suggested last: replaced as the rules change, unless the user typed their own. */
    private var suggested = ""
    private var saving = false
    private val adapter = MovieAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySmartChannelEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        binding.rvSbMovies.layoutManager = LinearLayoutManager(this)
        binding.rvSbMovies.adapter = adapter
        binding.rvSbMovies.itemAnimator = null
        binding.btnSbClose.setOnClickListener { finish() }
        binding.btnSbBack.setOnClickListener { back() }
        binding.btnSbNext.setOnClickListener { next() }
        binding.btnSbSaveSend.setOnClickListener { save(sendToTv = true) }
        binding.btnSbSelectAll.setOnClickListener { tickAll(true) }
        binding.btnSbDeselectAll.setOnClickListener { tickAll(false) }
        binding.btnSbRead.setOnClickListener { readDescription() }
        binding.btnSbUseReading.setOnClickListener { reading?.let { r -> setRules(r.rules.copy(preset = "custom")); go(Step.RULES) } }
        binding.etSbDescribe.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_GO) { readDescription(); true } else false }
        binding.etSbName.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { binding.tvSbNameError.visibility = View.GONE }
        })
        binding.cbSbPrefs.setOnCheckedChangeListener { _, on -> draft = draft.copy(usePrefs = on) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = back()
        })
        buildPresets()
        buildSortRow()
        buildLookRows()
        // Other providers' movies can only match once they've downloaded.
        movieChannels.refreshExtrasIfNeeded()
        lifecycleScope.launch {
            servers = repository.movieChannelExtraServers()
            val editId = intent.getStringExtra(EXTRA_ID)
            if (editId != null) {
                val held = movieChannels.customDefinitions().firstOrNull { it.id == editId }
                if (held?.rules == null) { finish(); return@launch }
                draft = held
                isNew = false
                suggested = SmartRules.suggestName(held.rules)
                binding.tvSbTitle.text = "EDIT SMART CHANNEL"
                go(Step.RULES)
            } else {
                draft = draft.copy(createdDay = todayNumber())
                // From the Concierge: its rules to start from, still a new channel that only CREATE saves.
                val start = intent.getStringExtra(EXTRA_RULES)?.let { raw ->
                    try { SmartRules.fromJson(org.json.JSONObject(raw)) } catch (_: Exception) { null }
                }?.takeUnless { it.isEmpty || it.unsupported }
                if (start != null) { setRules(start.copy(preset = "custom")); go(Step.RULES) } else go(Step.START)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Looking movies up only while someone's looking at the preview.
        checkJob?.cancel()
    }

    override fun onStart() {
        super.onStart()
        if (step == Step.PREVIEW && checkJob?.isActive != true) startChecking()
    }

    private fun todayNumber(): Long {
        val zone = ZoneId.systemDefault()
        return MovieChannelSchedule.dayNumber(MovieChannelSchedule.dayStartMs(System.currentTimeMillis(), zone), zone)
    }

    private fun currentYear() = java.time.LocalDate.now().year

    // ---- Steps ----

    private fun go(to: Step) {
        step = to
        binding.tvSbStep.text = to.title
        binding.panelSbStart.visibility = if (to == Step.START) View.VISIBLE else View.GONE
        binding.panelSbRules.visibility = if (to == Step.RULES) View.VISIBLE else View.GONE
        binding.panelSbPreview.visibility = if (to == Step.PREVIEW) View.VISIBLE else View.GONE
        binding.panelSbSave.visibility = if (to == Step.SAVE) View.VISIBLE else View.GONE
        binding.btnSbBack.text = if (to == Step.START || (to == Step.RULES && !isNew)) "CANCEL" else "BACK"
        binding.btnSbNext.text = when (to) { Step.SAVE -> if (isNew) "CREATE" else "SAVE"; else -> "NEXT" }
        binding.btnSbNext.visibility = if (to == Step.START) View.GONE else View.VISIBLE
        binding.btnSbSaveSend.visibility = if (to == Step.SAVE && MyChannelTvSend.pairedTvs(this).isNotEmpty()) View.VISIBLE else View.GONE
        if (to != Step.PREVIEW) checkJob?.cancel()
        when (to) {
            Step.START -> binding.etSbDescribe.requestFocus()
            Step.RULES -> { buildRules(); countSoon(); binding.boxSbRules.getChildAt(0)?.let { focusFirstButton(it) } }
            Step.PREVIEW -> { startChecking(); binding.rowSbSort.getChildAt(0)?.requestFocus() }
            Step.SAVE -> showSave()
        }
    }

    private fun back() {
        when (step) {
            Step.START -> finish()
            Step.RULES -> if (isNew) go(Step.START) else finish()
            Step.PREVIEW -> go(Step.RULES)
            Step.SAVE -> go(Step.PREVIEW)
        }
    }

    private fun next() {
        when (step) {
            Step.START -> go(Step.RULES)
            Step.RULES -> if (rules.isEmpty) toast("Choose at least one rule: an actor, director, genre, years, rating or title words.") else go(Step.PREVIEW)
            Step.PREVIEW -> if (nothingTicked()) toast(NOTHING_TICKED) else go(Step.SAVE)
            Step.SAVE -> save(sendToTv = false)
        }
    }

    private fun setRules(r: SmartRules) {
        val cleaned = r.cleaned()
        val name = binding.etSbName.text.toString().trim()
        val nextSuggestion = SmartRules.suggestName(cleaned)
        // A name the user didn't type follows the rules.
        if (name.isEmpty() || name == suggested) {
            binding.etSbName.setText(nextSuggestion)
            draft = draft.copy(name = nextSuggestion)
        }
        suggested = nextSuggestion
        draft = draft.copy(rules = cleaned)
        if (step == Step.RULES) { buildRules(); countSoon() }
    }

    // ---- Step 1: describe it, or a preset ----

    private fun buildPresets() {
        val box = binding.boxSbPresets
        for (p in SmartPresets.ALL) {
            box.addView(twoLineRow(p.name, p.blurb) { applyPreset(p) })
        }
        box.addView(twoLineRow("How Smart Channels work", "Rules, actors and directors, updates and sending to a TV") { MovieChannelTips.explainSmart(this) })
    }

    private fun applyPreset(p: SmartPresets.Preset) {
        val start = p.rules(currentYear())
        when (p.ask) {
            SmartPresets.Ask.ACTOR -> pickPeople(actors = true, chosen = emptyList()) { setRules(start.copy(actors = it)); go(Step.RULES) }
            SmartPresets.Ask.DIRECTOR -> pickPeople(actors = false, chosen = emptyList()) { setRules(start.copy(directors = it)); go(Step.RULES) }
            SmartPresets.Ask.DECADE -> pickDecades(emptyList()) { setRules(start.copy(decades = it)); go(Step.RULES) }
            SmartPresets.Ask.NOTHING -> { setRules(start); go(Step.RULES) }
        }
    }

    private fun readDescription() {
        val text = binding.etSbDescribe.text.toString().trim()
        if (text.isEmpty()) { toast("Type what the channel should play first."); return }
        hideKeyboard()
        lifecycleScope.launch {
            val year = currentYear()
            val r = withContext(Dispatchers.IO) {
                SmartRuleParser.parse(text, year) { key -> runBlocking { movieChannels.personRole(key) } }
            }
            reading = r
            val lines = ArrayList<String>()
            if (r.isEmpty) lines += "Couldn't find a rule in that. Try naming an actor, a director, a genre, years or a rating, or pick a preset below."
            else lines += "Read as: " + r.rules.describe(::providerName)
            if (r.notUnderstood.isNotEmpty()) lines += "Not used: " + r.notUnderstood.joinToString(", ")
            r.notes.forEach { lines += it }
            binding.tvSbReading.text = lines.joinToString("\n\n")
            binding.tvSbReading.visibility = View.VISIBLE
            binding.btnSbUseReading.visibility = if (r.isEmpty) View.GONE else View.VISIBLE
            if (!r.isEmpty) binding.btnSbUseReading.requestFocus()
        }
    }

    // ---- Step 2: rules ----

    private fun providerName(key: String): String =
        if (key == SmartRules.MAIN) "your main provider" else servers.firstOrNull { it.key == key }?.nickname ?: "a removed provider"

    private fun buildRules() {
        val r = rules
        binding.tvSbSummary.text = r.describe(::providerName) +
            "\n\nAny one choice inside a group is enough. Every group you fill in must match."
        val box = binding.boxSbRules
        val focused = currentFocus?.tag as? String
        box.removeAllViews()
        fun names(l: List<String>) = if (l.isEmpty()) "Any" else l.joinToString(", ")
        box.addView(ruleRow("ACTORS", names(r.actors), "rule:actors", r.actors.isNotEmpty(), { setRules(r.copy(actors = emptyList())) }) {
            pickPeople(true, r.actors) { setRules(rules.copy(actors = it)) }
        })
        if (r.actors.size > 1) {
            box.addView(ruleRow("MATCH", if (r.allActors) "Movies with all of these actors together" else "Movies with any of these actors",
                "rule:allActors", false, null, if (r.allActors) "ANY OF THEM" else "ALL OF THEM") { setRules(rules.copy(allActors = !rules.allActors)) })
        }
        box.addView(ruleRow("DIRECTORS", names(r.directors), "rule:directors", r.directors.isNotEmpty(), { setRules(r.copy(directors = emptyList())) }) {
            pickPeople(false, r.directors) { setRules(rules.copy(directors = it)) }
        })
        box.addView(ruleRow("GENRES", if (r.genres.isEmpty()) "Any" else r.genres.joinToString(", ") { SmartRules.genreName(it) }, "rule:genres",
            r.genres.isNotEmpty(), { setRules(r.copy(genres = emptyList())) }) {
            pickGenres("Genres", r.genres) { setRules(rules.copy(genres = it)) }
        })
        box.addView(ruleRow("DECADES", if (r.decades.isEmpty()) "Any" else r.decades.joinToString(", ") { decadeLabel(it) }, "rule:decades",
            r.decades.isNotEmpty(), { setRules(r.copy(decades = emptyList())) }) {
            pickDecades(r.decades) { setRules(rules.copy(decades = it)) }
        })
        val years = when {
            r.minYear != null && r.maxYear != null -> "${r.minYear}–${r.maxYear}"
            r.minYear != null -> "${r.minYear} or later"
            r.maxYear != null -> "${r.maxYear} or earlier"
            else -> "Any"
        }
        box.addView(ruleRow("RELEASE YEARS", years, "rule:years", r.minYear != null || r.maxYear != null, { setRules(r.copy(minYear = null, maxYear = null)) }) {
            pickYears(r.minYear, r.maxYear) { lo, hi -> setRules(rules.copy(minYear = lo, maxYear = hi)) }
        })
        box.addView(ruleRow("MINIMUM RATING", r.minRating?.let { "%.1f or higher".format(Locale.US, it) } ?: "Any", "rule:rating",
            r.minRating != null, { setRules(r.copy(minRating = null)) }) {
            pickRating(r.minRating) { setRules(rules.copy(minRating = it)) }
        })
        box.addView(ruleRow("TITLE WORDS", if (r.keywords.isEmpty()) "Any title" else r.keywords.joinToString(", ") { "“$it”" }, "rule:words",
            r.keywords.isNotEmpty(), { setRules(r.copy(keywords = emptyList())) }) {
            pickWords("Title words", "Movies whose title has any of these, e.g. Rocky, Star Wars", r.keywords) { setRules(rules.copy(keywords = it)) }
        })
        box.addView(ruleRow("ADVANCED FILTERS", if (advanced) "Leave things out, choose providers" else "Leave out actors, genres or words; choose providers",
            "rule:advanced", false, null, if (advanced) "HIDE" else "SHOW") { advanced = !advanced; buildRules() })
        if (advanced) {
            box.addView(ruleRow("LEAVE OUT ACTORS", names(r.excludeActors).replace("Any", "None"), "rule:xActors", r.excludeActors.isNotEmpty(),
                { setRules(r.copy(excludeActors = emptyList())) }) { pickPeople(true, r.excludeActors) { setRules(rules.copy(excludeActors = it)) } })
            box.addView(ruleRow("LEAVE OUT GENRES", if (r.excludeGenres.isEmpty()) "None" else r.excludeGenres.joinToString(", ") { SmartRules.genreName(it) },
                "rule:xGenres", r.excludeGenres.isNotEmpty(), { setRules(r.copy(excludeGenres = emptyList())) }) {
                pickGenres("Leave out genres", r.excludeGenres) { setRules(rules.copy(excludeGenres = it)) }
            })
            box.addView(ruleRow("LEAVE OUT TITLE WORDS", if (r.excludeKeywords.isEmpty()) "None" else r.excludeKeywords.joinToString(", ") { "“$it”" },
                "rule:xWords", r.excludeKeywords.isNotEmpty(), { setRules(r.copy(excludeKeywords = emptyList())) }) {
                pickWords("Leave out title words", "Movies whose title has any of these are left out", r.excludeKeywords) { setRules(rules.copy(excludeKeywords = it)) }
            })
            box.addView(ruleRow("PROVIDERS", if (r.providers.isEmpty()) "All your providers" else r.providers.joinToString(", ") { providerName(it) },
                "rule:providers", r.providers.isNotEmpty(), { setRules(r.copy(providers = emptyList())) }) {
                pickProviders(r.providers) { setRules(rules.copy(providers = it)) }
            })
        }
        // Focus stays on the control that was used (the rows were rebuilt under it).
        focused?.let { tag -> box.findViewWithTag<View>(tag)?.requestFocus() }
    }

    /** Counts what matches now (no lookups), a moment after the last change. */
    private fun countSoon() {
        countJob?.cancel()
        val r = rules
        if (r.isEmpty) { binding.tvSbLive.text = "Choose at least one rule."; return }
        binding.tvSbLive.text = "Counting…"
        countJob = lifecycleScope.launch {
            delay(350)
            val s = try { movieChannels.scanSmart(r) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return@launch
            keepScan(r, s)
            binding.tvSbLive.text = countLine(s)
        }
    }

    private fun countLine(s: MovieChannels.SmartScan): String {
        val n = s.matches.size
        val base = if (n == 1) "1 movie matches now" else "%,d movies match now".format(n)
        return if (s.pending > 0) "$base · %,d more not checked yet (the preview checks them)".format(s.pending) else base
    }

    private fun keepScan(r: SmartRules, s: MovieChannels.SmartScan) {
        scan = s
        scanFor = r.matchSignature + "|" + r.handKey
    }

    // ---- Step 3: preview ----

    /**
     * Shows what matches, then looks movies up in small steps while the preview is open (for actor
     * and director channels, or when only a few are unknown), until nothing's left, today's
     * allowance runs out, or the user moves on.
     */
    private fun startChecking() {
        checkJob?.cancel()
        val r = rules
        binding.tvSbCount.text = "Finding movies…"
        binding.tvSbStatus.text = ""
        binding.tvSbWarn.visibility = View.GONE
        checkJob = lifecycleScope.launch {
            var looked = 0
            var round = 0
            while (true) {
                // The ticks as they are now (they can change while this runs; the rules themselves can't here).
                val cur = rules
                val s = try { movieChannels.scanSmart(cur) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                if (s == null) { binding.tvSbCount.text = "Couldn't read the movie list. Try again."; return@launch }
                // Ticked or unticked something meanwhile: this scan is out of date, so scan again.
                if (cur.handKey != rules.handKey) continue
                keepScan(cur, s)
                showPreview(s, looked, checking = false)
                val worth = s.pending > 0
                val left = movieChannels.smartLookupsLeft()
                if (!worth || left <= 0 || round >= MAX_ROUNDS) { showPreview(s, looked, checking = false, outOfLookups = worth && left <= 0); break }
                showPreview(s, looked, checking = true)
                val n = try { movieChannels.learnSmart(s, LOOKUPS_PER_ROUND) } catch (e: CancellationException) { throw e } catch (_: Exception) { 0 }
                if (n == 0) break
                looked += n
                round++
            }
            val s = scan ?: return@launch
            if (s.matches.isEmpty() && s.excluded.isEmpty() && !r.isEmpty) explainNothing(r)
        }
    }

    private fun showPreview(s: MovieChannels.SmartScan, looked: Int, checking: Boolean, outOfLookups: Boolean = false) {
        val n = s.matches.size
        binding.tvSbCount.text = countTitle(s)
        val lines = ArrayList<String>()
        if (checking) lines += "Checking movie details… %,d looked up so far.".format(looked)
        if (s.pending > 0) lines += "%,d more might match once their details are checked. MKTV keeps checking in the background and adds new matches from the next day's schedule.".format(s.pending)
        if (outOfLookups) lines += "Today's limit for checking movie details is used up; checking carries on tomorrow."
        if (s.missing > 0) lines += "%,d can't be checked: the provider doesn't say enough about them.".format(s.missing)
        if (s.excluded.size >= SmartRules.MAX_UNTICKED_SHOWN) lines += "Showing the first %,d unticked movies. Narrow the rules to see the rest.".format(SmartRules.MAX_UNTICKED_SHOWN)
        if (n > 0 || s.excluded.isNotEmpty()) lines += tickLine(s)
        binding.tvSbStatus.text = lines.joinToString("\n")
        val warn = when {
            n == 0 -> null
            n < FEW_MOVIES -> "Only $n movies: they'll repeat often. You could add years, lower the rating, or add actors or genres."
            else -> null
        }
        binding.tvSbWarn.text = warn.orEmpty()
        binding.tvSbWarn.visibility = if (warn == null) View.GONE else View.VISIBLE
        adapter.submit(sorted(s.matches), s.excluded)
    }

    private fun countTitle(s: MovieChannels.SmartScan): String {
        val n = s.matches.size
        if (s.excluded.isNotEmpty()) return "%,d of %,d movies ticked".format(n, n + s.excluded.size)
        return when (n) { 0 -> "No movies match yet"; 1 -> "1 movie matches"; else -> "%,d movies match".format(n) }
    }

    /** The count and the ticked/unticked line, without rebuilding the list (a tick changes only its own row). */
    private fun showTicks(s: MovieChannels.SmartScan) {
        binding.tvSbCount.text = countTitle(s)
        val lines = binding.tvSbStatus.text.toString().lines().filterNot { it.startsWith(TICK_MARK) }
        binding.tvSbStatus.text = (lines.filter { it.isNotBlank() } + tickLine(s)).joinToString("\n")
    }

    /** The line about ticks (it starts with [TICK_MARK], so it can be swapped without the rest). */
    private fun tickLine(s: MovieChannels.SmartScan): String = TICK_MARK + when {
        rules.picked != null && s.matches.isEmpty() -> "Nothing is ticked. Select the movies you want on this channel."
        rules.picked != null -> "Only ticked movies play. New matches wait for you to tick them."
        s.excluded.isEmpty() -> "Every movie is ticked. Select one to untick it, or DESELECT ALL and tick just the ones you want."
        else -> "${s.excluded.size} unticked: they won't play on this channel. Select one again to tick it."
    }

    /** SELECT ALL / DESELECT ALL: every movie in the list ticked, or none (then pick by hand). */
    private fun tickAll(on: Boolean) {
        draft = draft.copy(rules = if (on) rules.selectAll() else rules.deselectAll())
        val s = scan ?: return
        val all = s.matches + s.excluded
        val next = if (on) s.copy(matches = all.map { it.copy(verdict = SmartRules.Verdict.MATCH) }, excluded = emptyList())
            else s.copy(matches = emptyList(), excluded = all.map { it.copy(verdict = SmartRules.Verdict.EXCLUDED) })
        keepScan(rules, next)
        adapter.submit(sorted(next.matches), next.excluded)
        showTicks(next)
        binding.tvSbWarn.visibility = View.GONE
    }

    /** Nothing matched: says which rule is narrowing it most (by counting without each), never loosening anything itself. */
    private suspend fun explainNothing(r: SmartRules) {
        val tries = listOfNotNull(
            r.minRating?.let { "the rating" to r.copy(minRating = null) },
            if (r.hasYears) "the years" to r.copy(decades = emptyList(), minYear = null, maxYear = null) else null,
            if (r.genres.isNotEmpty()) "the genres" to r.copy(genres = emptyList()) else null,
            if (r.keywords.isNotEmpty()) "the title words" to r.copy(keywords = emptyList()) else null,
            if (r.directors.isNotEmpty() && r.actors.isNotEmpty()) "the directors" to r.copy(directors = emptyList()) else null,
            if (r.allActors) "“all of these actors”" to r.copy(allActors = false) else null,
        ).filter { !it.second.isEmpty }
        val hints = ArrayList<String>()
        for ((what, wider) in tries) {
            val n = try { movieChannels.scanSmart(wider).matches.size } catch (e: CancellationException) { throw e } catch (_: Exception) { continue }
            if (n > 0) hints += "Without $what, %,d would match.".format(n)
        }
        val people = r.needsPeople && (scan?.pending ?: 0) > 0
        binding.tvSbWarn.text = listOfNotNull(
            if (people) "The actors and directors you chose haven't been found in the movies checked so far." else "Nothing on your providers matches every rule.",
            hints.joinToString(" ").takeIf { it.isNotEmpty() },
            "You can still save it: it plays once movies match.",
        ).joinToString(" ")
        binding.tvSbWarn.visibility = View.VISIBLE
    }

    private fun buildSortRow() {
        for (s in Sort.entries) {
            binding.rowSbSort.addView(button(s.label, "sort:${s.name}") {
                sort = s
                styleSort()
                scan?.let { adapter.submit(sorted(it.matches), it.excluded) }
            })
        }
        styleSort()
    }

    private fun styleSort() {
        for (i in 0 until binding.rowSbSort.childCount) {
            val v = binding.rowSbSort.getChildAt(i) as TextView
            val on = v.tag == "sort:${sort.name}"
            v.alpha = if (on) 1f else 0.6f
            v.isSelected = on
            ViewCompat.setStateDescription(v, if (on) "Sorted by this" else null)
        }
    }

    private fun sorted(list: List<MovieChannels.SmartMovie>): List<MovieChannels.SmartMovie> = when (sort) {
        Sort.RATING -> list.sortedWith(compareByDescending<MovieChannels.SmartMovie> { it.rating ?: -1.0 }.thenByDescending { it.year ?: 0 }.thenBy { it.name.lowercase(Locale.US) })
        Sort.TITLE -> list.sortedBy { it.name.lowercase(Locale.US) }
        Sort.YEAR -> list.sortedWith(compareByDescending<MovieChannels.SmartMovie> { it.year ?: 0 }.thenBy { it.name.lowercase(Locale.US) })
        Sort.NEWEST -> list.sortedByDescending { it.added }
        Sort.PROVIDER -> list.sortedWith(compareBy<MovieChannels.SmartMovie> { it.serverIndex }.thenBy { it.name.lowercase(Locale.US) })
    }

    /** Unticks [m] (left out of this channel) or ticks it again; the row stays where it is. */
    private fun toggleExcluded(m: MovieChannels.SmartMovie, out: Boolean) {
        val picks = rules.picked
        if (!out && picks != null && picks.size >= SmartRules.MAX_PICKED) {
            toast("You can tick up to %,d movies. Untick one first, or SELECT ALL.".format(SmartRules.MAX_PICKED))
            return
        }
        draft = draft.copy(rules = rules.withExcluded(m.key, out))
        val s = scan ?: return
        val moved = m.copy(verdict = if (out) SmartRules.Verdict.EXCLUDED else SmartRules.Verdict.MATCH)
        val next = if (out) s.copy(matches = s.matches.filterNot { it.key == m.key }, excluded = (s.excluded + moved).sortedBy { it.name.lowercase(Locale.US) })
            else s.copy(matches = (s.matches + moved).sortedWith(compareByDescending<MovieChannels.SmartMovie> { it.rating ?: -1.0 }.thenByDescending { it.year ?: 0 }.thenBy { it.name.lowercase(Locale.US) }),
                excluded = s.excluded.filterNot { it.key == m.key })
        keepScan(rules, next)
        adapter.replace(moved)
        showTicks(next)
    }

    private inner class MovieAdapter : RecyclerView.Adapter<MovieAdapter.Holder>() {
        private var rows: List<MovieChannels.SmartMovie> = emptyList()

        fun submit(matches: List<MovieChannels.SmartMovie>, excluded: List<MovieChannels.SmartMovie>) {
            // Ticked and unticked together, in the chosen order, so ticking never moves a row.
            // Every unticked one stays reachable (to tick again); only ticked ones are trimmed in huge channels.
            rows = sorted(matches.take(MAX_SHOWN) + excluded)
            @Suppress("NotifyDataSetChanged") notifyDataSetChanged()
        }

        /** Redraws [m]'s row in place (ticked or not), keeping focus and scroll where they are. */
        fun replace(m: MovieChannels.SmartMovie) {
            val i = rows.indexOfFirst { it.key == m.key }
            if (i < 0) return
            rows = rows.toMutableList().also { it[i] = m }
            notifyItemChanged(i)
        }

        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(ItemSmartMovieBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(rows[position])

        inner class Holder(private val b: ItemSmartMovieBinding) : RecyclerView.ViewHolder(b.root) {
            fun bind(m: MovieChannels.SmartMovie) {
                val out = m.verdict == SmartRules.Verdict.EXCLUDED
                b.tvSmTitle.text = m.name
                b.tvSmSub.text = listOfNotNull(
                    m.year?.toString(),
                    m.rating?.let { "★ %.1f".format(Locale.US, it) },
                    if (m.serverIndex < 0) null else m.providerName.ifBlank { "Other provider" },
                ).joinToString(" · ")
                b.tvSmTitle.alpha = if (out) 0.5f else 1f
                b.tvSmSub.alpha = if (out) 0.5f else 1f
                b.ivSmPoster.alpha = if (out) 0.4f else 1f
                b.tvSmCheck.text = if (out) "" else "✓"
                b.tvSmCheck.background = GradientDrawable().apply {
                    cornerRadius = dp(6f).toFloat()
                    if (out) setStroke(dp(2f), getColor(R.color.rack_text_secondary)) else setColor(getColor(R.color.oled_cyan_primary))
                }
                b.root.contentDescription = m.name + ", " + b.tvSmSub.text
                ViewCompat.setStateDescription(b.root, if (out) "Not ticked: left out of this channel" else "Ticked: plays on this channel")
                b.root.setOnClickListener { toggleExcluded(m, !out) }
                Glide.with(b.ivSmPoster).load(m.icon).centerCrop().into(b.ivSmPoster)
            }
        }
    }

    // ---- Step 4: name and save ----

    private fun buildLookRows() {
        CustomChannel.ICONS.forEach { glyph ->
            binding.rowSbIcons.addView(squareChip(glyph, "Icon $glyph") { draft = draft.copy(icon = glyph); styleLook() }.apply { tag = glyph; textSize = 24f })
        }
        CustomChannel.COLORS.forEachIndexed { i, color ->
            binding.rowSbColors.addView(squareChip("", "Colour ${i + 1} of ${CustomChannel.COLORS.size}") { draft = draft.copy(color = color); styleLook() }.apply { tag = color })
        }
        binding.rowSbOrder.addView(button("SHUFFLE DAILY", "order:SHUFFLE") { draft = draft.copy(order = CustomChannel.Order.SHUFFLE); styleLook() })
        binding.rowSbOrder.addView(button("BEST RATED FIRST", "order:IN_ORDER") { draft = draft.copy(order = CustomChannel.Order.IN_ORDER); styleLook() })
    }

    private fun styleLook() {
        for (i in 0 until binding.rowSbIcons.childCount) {
            val v = binding.rowSbIcons.getChildAt(i) as TextView
            val on = v.tag == draft.icon
            v.alpha = if (on) 1f else 0.55f
            ViewCompat.setStateDescription(v, if (on) "Selected" else null)
        }
        for (i in 0 until binding.rowSbColors.childCount) {
            val v = binding.rowSbColors.getChildAt(i) as TextView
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
        for (i in 0 until binding.rowSbOrder.childCount) {
            val v = binding.rowSbOrder.getChildAt(i) as TextView
            val on = v.tag == "order:${draft.order.name}"
            v.alpha = if (on) 1f else 0.6f
            ViewCompat.setStateDescription(v, if (on) "Selected" else null)
        }
    }

    private fun showSave() {
        if (binding.etSbName.text.isNullOrBlank()) binding.etSbName.setText(draft.name.ifBlank { SmartRules.suggestName(rules) })
        binding.cbSbPrefs.isChecked = draft.usePrefs
        styleLook()
        val n = currentScan()?.matches?.size
        binding.tvSbSaveNote.text = when {
            n == null -> "Movies are matched again when it's saved."
            n == 0 && isNew -> "Nothing matches yet, so it's saved switched off. When movies match, MKTV tells you, and you can switch it on in My Channels."
            n == 0 -> "Nothing matches right now: it plays nothing until movies match."
            else -> "It plays %,d movies now. New movies that match join from the next day's schedule; ones your providers remove drop off.".format(n)
        }
        binding.etSbName.requestFocus()
    }

    /** Picking by hand with nothing ticked: there'd be nothing to play. */
    private fun nothingTicked(): Boolean = rules.picked?.isEmpty() == true

    /** The last scan, if it was for exactly these rules (and exclusions). */
    private fun currentScan(): MovieChannels.SmartScan? =
        scan?.takeIf { scanFor == rules.matchSignature + "|" + rules.handKey }

    private fun save(sendToTv: Boolean) {
        if (saving) return
        val name = CustomChannel.cleanName(binding.etSbName.text.toString())
        if (name.isEmpty()) {
            binding.tvSbNameError.text = "Give the channel a name."
            binding.tvSbNameError.visibility = View.VISIBLE
            binding.etSbName.requestFocus()
            return
        }
        if (rules.isEmpty) { toast("Choose at least one rule first."); go(Step.RULES); return }
        if (nothingTicked()) { toast(NOTHING_TICKED); go(Step.PREVIEW); return }
        saving = true
        binding.btnSbNext.isEnabled = false
        binding.btnSbSaveSend.isEnabled = false
        lifecycleScope.launch {
            val s = currentScan()
            // Off only when nothing matches the rules at all (unticked matches still count as matches).
            val off = isNew && s != null && s.matches.isEmpty() && s.excluded.isEmpty()
            val def = draft.copy(name = name, rules = rules.cleaned(), enabled = if (off) false else draft.enabled,
                // Today: the store keeps the old start day when the content is unchanged (a rename), else starts afresh.
                createdDay = todayNumber())
            val saved = try { movieChannels.saveSmart(def, s) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (saved == null) {
                saving = false
                binding.btnSbNext.isEnabled = true
                binding.btnSbSaveSend.isEnabled = true
                toast(if (isNew) "Couldn't create the channel. You can have up to ${CustomChannel.MAX_CHANNELS}, and a provider must be signed in." else "Couldn't save the channel.")
                return@launch
            }
            MovieChannelTips.markSmartSeen(this@SmartChannelEditorActivity)
            if (sendToTv) { sendSaved(saved); return@launch }
            toast(when {
                off -> "Saved ${saved.name}, switched off until movies match."
                isNew -> "${saved.name} is on My Channels."
                else -> "Saved ${saved.name}."
            })
            closeSaved(saved)
        }
    }

    private fun closeSaved(saved: CustomChannel) {
        saving = false
        setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_ID, saved.id).putExtra(EXTRA_CREATED, isNew))
        finish()
    }

    /** Save & Send: the rules go to the TV (never the movie list); the TV matches its own movies. */
    private fun sendSaved(saved: CustomChannel) {
        MyChannelTvSend.chooseTv(this, saved.name, onCancel = {
            toast("Saved ${saved.name}. It wasn't sent.")
            closeSaved(saved)
        }) { tv, host, port ->
            toast("Saved. Sending \"${saved.name}\" to ${tv.label}…")
            lifecycleScope.launch {
                val res = MyChannelTvSend.send(this@SmartChannelEditorActivity, tv, host, port, saved)
                if (MyChannelTvSend.offerRepair(this@SmartChannelEditorActivity, tv, res) { closeSaved(saved) }) return@launch
                Toast.makeText(this@SmartChannelEditorActivity,
                    if (res.success && res.queued) "Saved. ${res.message}"
                    else if (res.success) "Saved & sent \"${saved.name}\" to ${tv.label}. It finds its own matching movies there."
                    else "Saved ${saved.name}, but it wasn't sent: ${res.message}", Toast.LENGTH_LONG).show()
                closeSaved(saved)
            }
        }
    }

    // ---- Pickers (dialogs: D-pad, touch and screen readers all work with them) ----

    /**
     * Actors or directors: a search over the people in movies looked up so far, and the typed name
     * itself (for someone not seen yet). Several can be ticked.
     */
    private fun pickPeople(actors: Boolean, chosen: List<String>, done: (List<String>) -> Unit) {
        val picked = LinkedHashMap<String, String>().apply { chosen.forEach { put(SmartNames.key(it), it) } }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16f), dp(8f), dp(16f), 0) }
        val search = EditText(this).apply {
            hint = if (actors) "Search actors, or type a full name" else "Search directors, or type a full name"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            isSingleLine = true
        }
        val note = TextView(this).apply { textSize = 13f; setPadding(0, dp(4f), 0, dp(4f)) }
        val list = ListView(this).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300f)) }
        box.addView(search); box.addView(note); box.addView(list)
        var rows: List<String> = emptyList()
        fun show(found: List<MovieDetailsStore.NameCount>) {
            val typed = SmartNames.display(search.text.toString())
            val names = (picked.values.toList() + found.map { it.name } +
                listOfNotNull(typed.takeIf { it.length >= 2 })).distinctBy { SmartNames.key(it) }
            val counts = found.associate { SmartNames.key(it.name) to (if (actors) it.actorMovies else it.directorMovies) }
            rows = names
            list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice, names.map { n ->
                counts[SmartNames.key(n)]?.let { "$n  ·  $it checked so far" } ?: n
            })
            names.forEachIndexed { i, n -> list.setItemChecked(i, SmartNames.key(n) in picked) }
        }
        list.setOnItemClickListener { _, _, i, _ ->
            val n = rows.getOrNull(i) ?: return@setOnItemClickListener
            val k = SmartNames.key(n)
            if (list.isItemChecked(i)) picked[k] = n else picked.remove(k)
        }
        var job: Job? = null
        fun searchNow() {
            job?.cancel()
            job = lifecycleScope.launch {
                delay(250)
                val found = movieChannels.searchPeople(search.text.toString(), actors)
                val known = movieChannels.detailsKnown()
                note.text = if (known == 0) "No movie details checked yet: type the full name. People appear here as movies are checked."
                    else "From the %,d movies checked so far. Not here? Type the full name and tick it.".format(known)
                show(found)
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = searchNow()
        })
        searchNow()
        AlertDialog.Builder(this)
            .setTitle(if (actors) "Actors" else "Directors")
            .setView(box)
            .setPositiveButton("DONE") { _, _ -> job?.cancel(); done(picked.values.toList()) }
            .setNegativeButton("CANCEL") { _, _ -> job?.cancel() }
            .show()
    }

    private fun pickGenres(title: String, chosen: List<String>, done: (List<String>) -> Unit) {
        val genres = MovieGenres.ALL.filter { it.id != MovieGenres.CHRISTMAS && it.id != "classics" }
        val checked = BooleanArray(genres.size) { genres[it].id in chosen }
        AlertDialog.Builder(this).setTitle(title)
            .setMultiChoiceItems(genres.map { it.name }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton("DONE") { _, _ -> done(genres.filterIndexed { i, _ -> checked[i] }.map { it.id }) }
            .setNegativeButton("CANCEL", null).show()
    }

    private fun pickDecades(chosen: List<Int>, done: (List<Int>) -> Unit) {
        val decades = (1930..currentYear() step 10).map { it / 10 * 10 }.distinct().reversed()
        val checked = BooleanArray(decades.size) { decades[it] in chosen }
        AlertDialog.Builder(this).setTitle("Decades")
            .setMultiChoiceItems(decades.map { decadeLabel(it) }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton("DONE") { _, _ -> done(decades.filterIndexed { i, _ -> checked[i] }) }
            .setNegativeButton("CANCEL", null).show()
    }

    private fun decadeLabel(d: Int) = if (d < 2000) "${d % 100}s (${d}s)" else "${d}s"

    private fun pickYears(lo: Int?, hi: Int?, done: (Int?, Int?) -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16f), dp(8f), dp(16f), 0) }
        fun field(hintText: String, value: Int?) = EditText(this).apply {
            hint = hintText
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(value?.toString().orEmpty())
            isSingleLine = true
        }
        val from = field("From (e.g. 1980), blank for any", lo)
        val to = field("To (e.g. 1999), blank for any", hi)
        box.addView(from); box.addView(to)
        AlertDialog.Builder(this).setTitle("Release years").setView(box)
            .setPositiveButton("DONE") { _, _ ->
                val a = from.text.toString().toIntOrNull()?.takeIf { it in 1900..currentYear() + 1 }
                val b = to.text.toString().toIntOrNull()?.takeIf { it in 1900..currentYear() + 1 }
                if ((from.text.isNotBlank() && a == null) || (to.text.isNotBlank() && b == null)) toast("Years run from 1900 to ${currentYear() + 1}.")
                done(a, b)
            }
            .setNegativeButton("CANCEL", null).show()
    }

    private fun pickRating(now: Double?, done: (Double?) -> Unit) {
        val options = listOf(null, 5.0, 6.0, 6.5, 7.0, 7.5, 8.0, 8.5)
        val labels = options.map { it?.let { r -> "%.1f or higher".format(Locale.US, r) } ?: "Any rating" }
        AlertDialog.Builder(this).setTitle("Minimum rating")
            .setSingleChoiceItems(labels.toTypedArray(), options.indexOf(now).coerceAtLeast(0)) { d, i -> done(options[i]); d.dismiss() }
            .setNegativeButton("CANCEL", null).show()
    }

    private fun pickWords(title: String, hintText: String, now: List<String>, done: (List<String>) -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16f), dp(8f), dp(16f), 0) }
        val field = EditText(this).apply {
            hint = hintText
            setText(now.joinToString(", "))
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        box.addView(field)
        box.addView(TextView(this).apply { text = "Separate them with commas."; textSize = 13f })
        AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("DONE") { _, _ -> done(field.text.toString().split(',').map { it.trim() }.filter { it.isNotEmpty() }) }
            .setNegativeButton("CANCEL", null).show()
    }

    private fun pickProviders(chosen: List<String>, done: (List<String>) -> Unit) {
        val keys = listOf(SmartRules.MAIN) + servers.map { it.key }
        val labels = listOf("Main provider") + servers.map { it.nickname.ifBlank { "Provider ${it.index + 1}" } }
        if (keys.size == 1) { toast("You have one provider. Add more in Settings → Providers."); return }
        val checked = BooleanArray(keys.size) { chosen.isEmpty() || keys[it] in chosen }
        AlertDialog.Builder(this).setTitle("Play from")
            .setMultiChoiceItems(labels.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton("DONE") { _, _ ->
                val picked = keys.filterIndexed { i, _ -> checked[i] }
                // All of them (or none ticked) means every provider, including ones added later.
                done(if (picked.size == keys.size || picked.isEmpty()) emptyList() else picked)
            }
            .setNegativeButton("CANCEL", null).show()
    }

    // ---- Small views ----

    /** A rule: its name and value, a CHANGE button and (when set) CLEAR. The buttons are what focus lands on. */
    private fun ruleRow(label: String, value: String, tag: String, clearable: Boolean, clear: (() -> Unit)?, action: String = "CHANGE", onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.rack_row_bg)
            minimumHeight = dp(60f)
            setPadding(dp(12f), dp(6f), dp(8f), dp(6f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6f) }
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(TextView(this).apply {
            text = label
            setTextColor(getColor(R.color.rack_text_secondary))
            textSize = 12f
            letterSpacing = 0.08f
            typeface = androidx.core.content.res.ResourcesCompat.getFont(this@SmartChannelEditorActivity, R.font.barlow_condensed_bold)
        })
        texts.addView(TextView(this).apply {
            text = value
            setTextColor(getColor(R.color.rack_text))
            textSize = 16f
            maxLines = 3
            typeface = androidx.core.content.res.ResourcesCompat.getFont(this@SmartChannelEditorActivity, R.font.barlow)
        })
        row.addView(texts)
        if (clearable && clear != null) row.addView(button("CLEAR", "$tag:clear") { clear() }.apply { contentDescription = "Clear ${label.lowercase(Locale.US)}" })
        row.addView(button(action, tag) { onClick() }.apply { contentDescription = "$action ${label.lowercase(Locale.US)}" })
        return row
    }

    private fun focusFirstButton(row: View) {
        if (row is ViewGroup) (0 until row.childCount).map { row.getChildAt(it) }.lastOrNull { it.isFocusable }?.requestFocus()
    }

    private fun twoLineRow(title: String, sub: String, onClick: () -> Unit) = TextView(this).apply {
        text = "$title\n$sub"
        isFocusable = true
        isClickable = true
        setBackgroundResource(R.drawable.rack_row_bg)
        setTextColor(getColor(R.color.rack_text))
        textSize = 16f
        minHeight = dp(60f)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6f) }
    }

    private fun button(text: String, tag: String, onClick: () -> Unit) = TextView(this, null, 0, R.style.CcButton).apply {
        this.text = text
        this.tag = tag
        isFocusable = true
        isClickable = true
        gravity = Gravity.CENTER
        minHeight = dp(48f)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6f) }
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

    private fun hideKeyboard() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(binding.root.windowToken, 0)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_ID = CustomChannelEditorActivity.EXTRA_ID
        const val EXTRA_CREATED = CustomChannelEditorActivity.EXTRA_CREATED
        /** Optional rules (SmartRules JSON) a new channel starts from; nothing is saved until CREATE. */
        const val EXTRA_RULES = "smart_rules"
        /** Lookups per round while the preview is open, and rounds at most (the daily allowance still caps it). */
        private const val LOOKUPS_PER_ROUND = 40
        private const val MAX_ROUNDS = 15
        /** Fewer movies than this: a warning that they'll repeat often (about two days' worth). */
        private const val FEW_MOVIES = 20
        private const val MAX_SHOWN = 1500
        private const val TICK_MARK = "\u2713 "
        private const val NOTHING_TICKED = "Tick at least one movie, or SELECT ALL."

        fun createIntent(context: Context): Intent = Intent(context, SmartChannelEditorActivity::class.java)
        fun editIntent(context: Context, id: String): Intent = Intent(context, SmartChannelEditorActivity::class.java).putExtra(EXTRA_ID, id)
    }
}
