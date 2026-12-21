package com.iptvapp.ui.concierge

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.iptvapp.data.concierge.ConciergeEngine
import com.iptvapp.data.concierge.ConciergeParser
import com.iptvapp.data.concierge.ConciergeQuery
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.data.search.SearchFavorites
import com.iptvapp.data.search.SearchHit
import com.iptvapp.ui.search.MovieChannelSearchActions
import com.iptvapp.ui.search.SearchHitUi
import com.iptvapp.ui.search.VoiceSearch
import com.iptvapp.util.isLargeScreenDevice
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * MKTV Concierge: ask for something to watch in everyday words, by typing or with the mic.
 * Shows what it understood as filters (each can be removed), real matches from this device's own
 * catalogs and guide with the reasons they were picked, and the usual actions. Nothing is played,
 * saved, scheduled or sent until the viewer picks it. No AI service: see ConciergeParser.
 *
 * Like Search, a live channel or replay goes back to the home screen that opened this.
 */
@AndroidEntryPoint
class ConciergeActivity : com.iptvapp.ui.MktvActivity() {

    @Inject lateinit var engine: ConciergeEngine
    @Inject lateinit var repository: XtreamRepository
    @Inject lateinit var prefs: PreferencesManager
    @Inject lateinit var movieChannels: MovieChannels
    @Inject lateinit var db: com.iptvapp.data.local.IptvDatabase

    private lateinit var column: LinearLayout
    private lateinit var frame: FrameLayout
    private lateinit var input: EditText
    private val isTv by lazy { isLargeScreenDevice() }
    private val inCar by lazy { com.iptvapp.screensaver.ScreensaverGate.isCar(this) }

    /** The request on screen (null before the first one) and how it was read. */
    private var query: ConciergeQuery? = null
    private var reading: ConciergeParser.Reading? = null
    private var asked: String? = null
    private var answer: ConciergeEngine.Answer? = null
    private var working = false
    private var job: Job? = null
    private var showAll = false
    /** Favorites changed here, so the menus read Add or Remove right without searching again. */
    private val favoriteChanges = HashMap<String, Boolean>()

    private var voiceAvailable = false
    private val voiceLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val heard = VoiceSearch.spokenQuery(result.resultCode, result.data) ?: return@registerForActivityResult
        ask(heard)
    }

    /** The guide, opened from a result: its pick goes back to the home screen like ours does. */
    private val guideLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) { setResult(RESULT_OK, result.data); finish() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true; id = View.generateViewId() }
        frame = FrameLayout(this)
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(32))
        }
        frame.addView(column, FrameLayout.LayoutParams(
            minOf(resources.displayMetrics.widthPixels, dp(1000)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        scroll.addView(frame)
        setContentView(scroll)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout() or androidx.core.view.WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        voiceAvailable = VoiceSearch.isAvailable(this)
        input = EditText(this).apply {
            hint = "Ask for something to watch…"
            setHintTextColor(GREY)
            setTextColor(Color.WHITE)
            textSize = 19f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = focusable(CARD)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            tag = "input"
            setOnEditorActionListener { _, id, event ->
                val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (com.iptvapp.ui.search.SearchActivity.isSubmitAction(id) || enter) { askTyped(); true } else false
            }
        }
        intent.getStringExtra(EXTRA_ASK)?.takeIf { it.isNotBlank() }?.let { ask(it) } ?: render()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Turned: the column fits the new width; the request and results stay.
        column.layoutParams = FrameLayout.LayoutParams(minOf(resources.displayMetrics.widthPixels, dp(1000)),
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL)
        render()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // A remote's mic / search key listens here, as in Search. Only on a press: never on its own.
        if (keyCode == KeyEvent.KEYCODE_SEARCH && voiceAvailable && (event?.repeatCount ?: 0) == 0) { listen(); return true }
        return super.onKeyDown(keyCode, event)
    }

    // ── asking ───────────────────────────────────────────────────────────────

    private fun askTyped() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(input.windowToken, 0)
        input.setText("")
        ask(text)
    }

    private fun listen() {
        try {
            voiceLauncher.launch(VoiceSearch.intent("Ask MKTV for something to watch"))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(this, "Voice isn't available on this device. Type your request instead.", Toast.LENGTH_LONG).show()
        }
    }

    /** Reads [text] against the request on screen, then finds matches. */
    internal fun ask(text: String) {
        job?.cancel()
        asked = text
        job = lifecycleScope.launch {
            val r = withContext(Dispatchers.Default) {
                ConciergeParser.parse(text, query, java.time.LocalDate.now().year) { key -> runBlocking { movieChannels.personRole(key) } }
            }
            reading = r
            if (r.reset) { query = null; answer = null; working = false; render(); return@launch }
            if (r.question != null && r.question.options.isEmpty()) { query = r.query; answer = null; render(); return@launch }
            query = r.query
            if (r.question != null) { answer = null; render(); return@launch }
            run(r.query)
        }
    }

    /** Uses [q] as it stands (a removed filter, an answered question). */
    private fun use(q: ConciergeQuery, note: String) {
        job?.cancel()
        reading = reading?.copy(query = q, changed = listOf(note), question = null, notes = emptyList(), asTitleWords = null)
            ?: ConciergeParser.Reading(q, true, listOf(note), null, emptyList(), null)
        query = q
        if (q.isEmpty) { answer = null; render(); return }
        job = lifecycleScope.launch { run(q) }
    }

    private suspend fun run(q: ConciergeQuery) {
        working = true
        showAll = false
        answer = null
        render()
        answer = try { engine.answer(q) } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ConciergeEngine.Answer(emptyList(), emptyList(), empty = "Something went wrong looking for that. Try again, or use the ordinary search.")
        }
        working = false
        render()
    }

    private fun startOver() {
        job?.cancel()
        query = null; reading = null; answer = null; asked = null; working = false
        render()
        input.requestFocus()
    }

    // ── page ─────────────────────────────────────────────────────────────────

    private fun render() {
        val keepFocus = currentFocus?.tag
        column.removeAllViews()
        title("MKTV Concierge")
        small("Ask in your own words. I look through your own channels, guide, movies and series on this device: no AI service, nothing sent anywhere.")
        (input.parent as? ViewGroup)?.removeView(input)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (voiceAvailable) bar.addView(makeButton("🎤 Speak", tag = "mic") { listen() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(56)).apply { marginStart = dp(8) })
        bar.addView(makeButton("Ask", primary = true, tag = "ask") { askTyped() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(56)).apply { marginStart = dp(8) })
        column.addView(bar, matchWrap().apply { topMargin = dp(10) })
        if (voiceAvailable) small("The mic only listens after you press it. It uses this device's own speech service, which may send your voice to its maker (such as Google) to turn it into words; MKTV only gets the words.")
        else small("This device has no speech service, so type your request.")

        val r = reading
        val q = query
        if (q == null || r == null || r.reset) {
            starters()
        } else {
            understood(q, r)
        }
        val a = answer
        when {
            working -> body("Looking…")
            a != null -> results(a)
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (q != null) row.addView(makeButton("Start over", tag = "reset") { startOver() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        row.addView(makeButton("Ordinary search", tag = "search") { openSearch() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        row.addView(makeButton("Back", tag = "back") { finish() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(row, matchWrap().apply { topMargin = dp(18) })
        // View? throughout: a missing tag is normal here (Kotlin would otherwise check for null and crash).
        val again: View? = keepFocus?.let { column.findViewWithTag<View?>(it) }
        if (again == null || !again.requestFocus()) {
            // After an answer, the first result (or what needs a choice) takes the remote; before, the box.
            val first: View? = column.findViewWithTag<View?>("question:0") ?: column.findViewWithTag<View?>("result:0")
                ?: column.findViewWithTag<View?>("action:0")
            if (first == null || !first.requestFocus()) input.requestFocus()
        }
    }

    private fun starters() {
        heading("Try")
        val examples = listOf(
            "Find me something funny to watch", "Action movies from the 80s and 90s", "Tom Hanks movies under two hours",
            "What's worth watching tonight?", "What's on my favorite channels right now?", "Show only unwatched movies rated 7 or higher",
            "Create a channel with my favorite actors", "Remind me when the Yankees play",
        )
        chipRow(examples.mapIndexed { i, e -> Triple("“$e”", "starter:$i") { ask(e) } })
        small("Then change it: “Only from the 90s”, “Make it shorter”, “Show comedies instead”, “Don't show things I've watched”.")
    }

    private fun understood(q: ConciergeQuery, r: ConciergeParser.Reading) {
        asked?.let { body("You asked: “$it”").setTextColor(MUTED) }
        val what = when (q.goal) {
            ConciergeQuery.Goal.REMIND -> "A reminder" + (q.remindAbout?.let { " for “$it”" } ?: "")
            ConciergeQuery.Goal.CREATE_CHANNEL -> "A new Smart Channel"
            ConciergeQuery.Goal.FIND -> if (r.followUp) "Changed your request" else "Looking for"
        }
        heading(what)
        val chips = q.chips()
        if (chips.isNotEmpty()) {
            chipRow(chips.mapIndexed { i, c -> Triple("${c.label}  ✕", "chip:$i") { use(q.without(c.field), "Removed: ${c.label}") } })
            small("Select a filter to remove it, or type a change.")
        } else if (q.goal == ConciergeQuery.Goal.FIND) {
            small("No filters yet.")
        }
        r.notes.forEach { small("•  $it") }
        r.question?.let { question ->
            body(question.text).setTextColor(WARN)
            question.options.forEachIndexed { i, (label, choice) ->
                button(label, primary = i == 0, tag = "question:$i") { use(choice, label) }
            }
        }
    }

    private fun results(a: ConciergeEngine.Answer) {
        val q = query
        var actions = 0
        a.channelRules?.let { rules ->
            button("Preview and create this channel", primary = true, tag = "action:${actions++}") {
                startActivity(com.iptvapp.ui.moviechannels.SmartChannelEditorActivity.createIntent(this).putExtra(
                    com.iptvapp.ui.moviechannels.SmartChannelEditorActivity.EXTRA_RULES, rules.toJson().toString()))
            }
        }
        if (q?.goal == ConciergeQuery.Goal.CREATE_CHANNEL && a.channelRules == null) {
            button("Open the Smart Channel builder", tag = "action:${actions++}") {
                startActivity(com.iptvapp.ui.moviechannels.SmartChannelEditorActivity.createIntent(this))
            }
        }
        a.alertOffer?.let { offer -> alertButton(offer, "action:${actions++}") }
        a.lookUp?.let { l ->
            button("Check ${l.count} more movies with your provider", tag = "action:${actions++}") { checkMore(l) }
            small("Asks your TV service about those movies' cast, genres and running times. Limited each day.")
        }
        a.lines.forEach { small("•  $it") }
        a.empty?.let { body(it).setTextColor(WARN) }
        val cards = a.cards
        val shown = if (showAll || cards.size <= FIRST_SHOWN) cards else cards.take(FIRST_SHOWN)
        var lastGroup: String? = null
        shown.forEachIndexed { i, card ->
            val group = groupOf(card)
            if (group != lastGroup) { heading(group); lastGroup = group }
            resultRow(card, "result:$i")
        }
        if (shown.size < cards.size) button("Show ${cards.size - shown.size} more", tag = "more") { showAll = true; render() }
    }

    private fun groupOf(card: ConciergeEngine.Card): String = when {
        card.remind != null -> "Coming up"
        card.searchStyle -> "Search results"
        card.hit is SearchHit.Program -> "On TV"
        card.hit is SearchHit.Movie -> "Movies"
        card.hit is SearchHit.Series -> "Series"
        else -> "Results"
    }

    private fun resultRow(card: ConciergeEngine.Card, tag: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = focusable(CARD)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isFocusable = true
            isClickable = true
            this.tag = tag
            setOnClickListener { pick(card) }
            setOnLongClickListener { pick(card); true }
        }
        val art = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val wide = card.hit is SearchHit.Program || card.hit is SearchHit.Channel
        row.addView(art, LinearLayout.LayoutParams(dp(if (wide) 96 else 64), dp(if (wide) 54 else 96)).apply { marginEnd = dp(14) })
        Glide.with(art).load(SearchHitUi.imageOf(card.hit)).placeholder(android.R.drawable.ic_menu_gallery).error(android.R.drawable.ic_menu_gallery).into(art)
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(card.title, 18f, Color.WHITE, bold = true).apply { maxLines = 2 })
        val detail = if (card.searchStyle || card.hit is SearchHit.Program) {
            (listOf(SearchHitUi.detailOf(this, card.hit)).filter { it.isNotBlank() }).joinToString(" · ")
        } else card.facts.joinToString(" · ")
        if (detail.isNotEmpty()) texts.addView(text(detail, 15f, MUTED).apply { maxLines = 2 })
        if (card.reasons.isNotEmpty()) texts.addView(text(card.reasons.joinToString(" · "), 14f, ACCENT).apply { maxLines = 2 })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.contentDescription = listOf(card.title, detail, card.reasons.joinToString(", ")).filter { it.isNotBlank() }.joinToString(". ")
        column.addView(row, matchWrap().apply { topMargin = dp(8) })
    }

    // ── actions: only what the viewer picks ─────────────────────────────────

    private val hitUi by lazy {
        SearchHitUi(this, repository,
            playChannel = { channel, merged -> parked { returnChannel(channel, merged) } },
            playReplay = { replay ->
                parked {
                    setResult(RESULT_OK, Intent().apply {
                        if (replay.serverIndex == -1) putExtra("stream_id", replay.streamId)
                        else { putExtra("stream_id", -1); putExtra("server_index", replay.serverIndex); putExtra("merged_stream_id", replay.streamId) }
                        putExtra("timeshift_url", replay.url)
                        putExtra("timeshift_title", replay.title)
                        putExtra("catchup_start_sec", replay.startSec)
                        putExtra("catchup_duration_min", replay.durationMin)
                        putExtra("catchup_channel_name", replay.channelName)
                    })
                    finish()
                }
            },
            movieChannelPick = { hit -> parked { MovieChannelSearchActions(this, movieChannels).open(hit) } })
    }

    private fun pick(card: ConciergeEngine.Card) {
        val hit = card.hit
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        card.remind?.let { r ->
            if (r.startMs > System.currentTimeMillis()) { labels += "Remind me when it starts"; actions += { confirmReminder(r) } }
        }
        when {
            hit is SearchHit.Program && hit.kind == SearchHit.Kind.ON_NOW -> { labels += "Watch now"; actions += { hitUi.open(hit) } }
            hit is SearchHit.Program -> {
                if (card.remind == null) { labels += "Remind me or record…"; actions += { hitUi.open(hit) } }
                labels += "Watch ${hit.channelName} now"; actions += { parked { returnChannel(hit.channel, hit.merged) } }
            }
            hit is SearchHit.Movie -> { labels += "Open (watch, play from the beginning, trailer)"; actions += { hitUi.open(hit) } }
            hit is SearchHit.Series -> { labels += "Open (episodes, continue watching)"; actions += { hitUi.open(hit) } }
            else -> { labels += "Open"; actions += { hitUi.open(hit) } }
        }
        if (hit is SearchHit.Program || hit is SearchHit.Channel) {
            labels += "View in Guide"; actions += { guideLauncher.launch(Intent(this, com.iptvapp.ui.guide.EpgTimelineActivity::class.java)) }
        }
        if (SearchFavorites.canFavorite(hit)) {
            val key = SearchFavorites.keyOf(hit)
            val fav = SearchFavorites.isFavorite(hit, favoriteChanges)
            val what = if (hit is SearchHit.Program) "channel " else ""
            labels += if (fav) "Remove ${what}from favorites" else "Add ${what}to favorites"
            actions += { setFavorite(hit, key, !fav) }
        }
        AlertDialog.Builder(this)
            .setTitle(card.title)
            .setItems(labels.toTypedArray()) { _, which -> actions[which]() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun setFavorite(hit: SearchHit, key: String?, on: Boolean) {
        lifecycleScope.launch {
            val ok = try {
                withContext(kotlinx.coroutines.NonCancellable) { SearchFavorites.set(repository, hit, on) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                false
            }
            if (ok && key != null) favoriteChanges[key] = on
            Toast.makeText(this@ConciergeActivity,
                if (!ok) "Couldn't change favorites. Try again." else if (on) "Added ${SearchFavorites.nameOf(hit)} to favorites" else "Removed ${SearchFavorites.nameOf(hit)} from favorites",
                Toast.LENGTH_SHORT).show()
        }
    }

    /** One airing's reminder: shown first, set only on Yes (the guide's own reminder). */
    private fun confirmReminder(r: ConciergeEngine.Remind) {
        val time = SearchHitUi.formatWhen(this, r.startMs, past = false)
        AlertDialog.Builder(this)
            .setTitle("Set a reminder?")
            .setMessage("“${r.title}”\n${r.channelName} · $time\n\nMKTV reminds you when it starts.")
            .setPositiveButton("Remind me") { _, _ ->
                com.iptvapp.ui.guide.ChannelTimerScheduler.schedule(this, r.streamId, r.channelName, r.title, r.startMs, r.serverIndex)
                Toast.makeText(this, "Reminder set for $time", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** A standing alert: every game of a team (Game Alerts) or every airing of a show (Show Alerts). Asked first. */
    private fun alertButton(offer: ConciergeEngine.AlertOffer, tag: String) {
        val team = offer.kind == ConciergeEngine.AlertKind.TEAM
        if (offer.alreadyOn) {
            small(if (team) "You already get an alert when ${offer.name} play." else "You already get an alert when “${offer.name}” is on.")
            return
        }
        val label = if (team) "Alert me for every ${offer.name} game" else "Alert me whenever “${offer.name}” is on"
        button(label, tag = tag) {
            AlertDialog.Builder(this)
                .setTitle(label + "?")
                .setMessage(if (team) "Adds ${offer.name} to your favorite teams and turns on game alerts. You can change this in Sports settings."
                    else "Adds “${offer.name}” to your show alerts: MKTV tells you when the guide shows it coming up. You can change this in Settings.")
                .setPositiveButton("Turn on") { _, _ -> turnOnAlert(offer) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun turnOnAlert(offer: ConciergeEngine.AlertOffer) {
        lifecycleScope.launch {
            val app = applicationContext
            withContext(kotlinx.coroutines.NonCancellable) {
                if (offer.kind == ConciergeEngine.AlertKind.TEAM) {
                    prefs.setFavoriteTeams(com.iptvapp.util.SportsMode.addFavorite(prefs.favoriteTeams.first(), offer.name))
                    prefs.setGameAlerts(true)
                    com.iptvapp.util.GameAlerts.schedule(app, db, prefs)
                } else {
                    val now = prefs.getShowAlertKeywords()
                    if (now.none { it.equals(offer.name, ignoreCase = true) }) prefs.setShowAlertKeywords(now + offer.name)
                    com.iptvapp.util.ShowAlerts.scan(app, db, prefs)
                }
            }
            val canNotify = if (offer.kind == ConciergeEngine.AlertKind.TEAM) com.iptvapp.util.GameAlerts.canNotify(app) else com.iptvapp.util.ShowAlerts.canNotify(app)
            Toast.makeText(this@ConciergeActivity,
                if (canNotify) "Alert turned on" else "Alert turned on, but notifications are off for MKTV: turn them on in Android settings to see it.",
                Toast.LENGTH_LONG).show()
            query?.let { use(it, "Alert turned on") }
        }
    }

    private fun checkMore(l: ConciergeEngine.LookUp) {
        val q = query ?: return
        job?.cancel()
        job = lifecycleScope.launch {
            working = true
            render()
            val n = try { engine.lookUp(l) } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                0
            }
            Toast.makeText(this@ConciergeActivity, if (n > 0) "Checked $n movies" else "Couldn't check more movies right now. Try again later.", Toast.LENGTH_SHORT).show()
            run(q)
        }
    }

    /** In a car, something to watch starts only after "I'm parked" (as the screensaver asks). */
    private fun parked(action: () -> Unit) {
        if (!inCar) { action(); return }
        AlertDialog.Builder(this)
            .setTitle("Only while parked")
            .setMessage("Watch only when the car is safely stopped.")
            .setPositiveButton("I'm parked") { _, _ -> action() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun returnChannel(channel: com.iptvapp.data.local.entities.ChannelEntity?, merged: com.iptvapp.data.local.entities.MergedChannelEntity?) {
        val data = Intent()
        if (merged != null) data.putExtra("stream_id", -1).putExtra("server_index", merged.serverIndex).putExtra("merged_stream_id", merged.streamId)
        else data.putExtra("stream_id", channel?.streamId ?: return)
        setResult(RESULT_OK, data)
        finish()
    }

    private fun openSearch() {
        guideLauncher.launch(Intent(this, com.iptvapp.ui.search.SearchActivity::class.java).apply {
            query?.words?.let { putExtra(com.iptvapp.ui.search.SearchActivity.EXTRA_QUERY, it) }
        })
    }

    // ── views (as Fix My MKTV) ──────────────────────────────────────────────

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun shape(fill: Int, stroke: Int?) = GradientDrawable().apply {
        cornerRadius = dp(14).toFloat(); setColor(fill)
        if (stroke != null) setStroke(dp(3), stroke)
    }

    private fun focusable(fill: Int) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), shape(fill, Color.WHITE))
        addState(intArrayOf(android.R.attr.state_pressed), shape(fill, ACCENT))
        addState(intArrayOf(), shape(fill, null))
    }

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); setLineSpacing(0f, 1.15f)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(2), 0, dp(2))
    }

    private fun title(t: String) = text(t, if (isTv) 30f else 28f, Color.WHITE, bold = true).also { column.addView(it, matchWrap()) }
    private fun heading(t: String) = text(t, 19f, ACCENT, bold = true).apply { setPadding(0, dp(20), 0, dp(4)) }.also { column.addView(it, matchWrap()) }
    private fun body(t: String) = text(t, 18f, Color.WHITE).apply { setPadding(0, dp(6), 0, dp(6)) }.also { column.addView(it, matchWrap()) }
    private fun small(t: String) = text(t, 15f, MUTED).apply { setPadding(0, dp(4), 0, dp(4)) }.also { column.addView(it, matchWrap()) }

    private fun button(label: String, primary: Boolean = false, tag: String? = null, onClick: () -> Unit): Button =
        makeButton(label, primary, tag, onClick).also { column.addView(it, matchWrap().apply { topMargin = dp(10) }) }

    private fun makeButton(label: String, primary: Boolean = false, tag: String? = null, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 17f
        minHeight = dp(52)
        isFocusable = true
        this.tag = tag ?: "b:$label"
        background = focusable(if (primary) ACCENT_DARK else BUTTON)
        setTextColor(Color.WHITE)
        stateListAnimator = null
        setPadding(dp(16), 0, dp(16), 0)
        setOnClickListener { onClick() }
    }

    /** A row of chips that scrolls sideways (touch and D-pad). */
    private fun chipRow(items: List<Triple<String, String, () -> Unit>>) {
        val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        items.forEach { (label, tag, click) ->
            strip.addView(makeButton(label, tag = tag, onClick = click).apply { textSize = 15f; minHeight = dp(46) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(strip) }
        column.addView(scroller, matchWrap().apply { topMargin = dp(6) })
    }

    companion object {
        /** Optional: a request to ask straight away. */
        const val EXTRA_ASK = "concierge_ask"
        /** Results drawn before "Show more". */
        private const val FIRST_SHOWN = 30

        fun intent(context: Context): Intent = Intent(context, ConciergeActivity::class.java)

        private val BG = Color.parseColor("#0F1317")
        private val CARD = Color.parseColor("#1C232B")
        private val BUTTON = Color.parseColor("#2A333D")
        private val ACCENT = Color.parseColor("#8FC1FF")
        private val ACCENT_DARK = Color.parseColor("#2B5A8C")
        private val MUTED = Color.parseColor("#B4BEC8")
        private val GREY = Color.parseColor("#8A949E")
        private val WARN = Color.parseColor("#FFB547")
    }
}
