package com.iptvapp.ui.moviechannels

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import com.iptvapp.R
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.data.moviechannels.SmartPrefs
import com.iptvapp.databinding.ActivityMovieChannelPrefsBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import org.json.JSONObject
import javax.inject.Inject

/**
 * Movie Channel Preferences. Opened plainly: the preferences every regular movie channel follows,
 * plus decade channels and the Not Interested list. Opened for one channel ([EXTRA_CHANNEL]): Use
 * global preferences, or that channel's own.
 *
 * Changes start with tomorrow's schedule (5 a.m.), so what's on and the guide already shown don't
 * shift; Save & apply now changes the rest of today too. What's playing keeps playing either way.
 */
@AndroidEntryPoint
class MovieChannelPrefsActivity : com.iptvapp.ui.MktvActivity() {

    @Inject lateinit var movieChannels: MovieChannels

    private lateinit var binding: ActivityMovieChannelPrefsBinding
    private val channelKey: String? get() = intent.getStringExtra(EXTRA_CHANNEL)
    private var draft = SmartPrefs()
    /** Opened for one channel: whether it has its own preferences (else it follows the global ones). */
    private var ownPrefs = false
    private var saved: Pair<SmartPrefs, Boolean>? = null
    private var global = SmartPrefs()
    private var loaded = false
    private var customRange = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMovieChannelPrefsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        val name = intent.getStringExtra(EXTRA_CHANNEL_NAME)
        if (channelKey != null) {
            binding.tvMcsTitle.text = (name ?: "Channel").uppercase()
            binding.tvMcsSubtitle.text = "Movie Channel Preferences for this channel only."
            binding.groupMcsMode.visibility = View.VISIBLE
            binding.groupMcsGlobal.visibility = View.GONE
        }
        if (resources.configuration.screenWidthDp < 480) binding.tvMcsSubtitle.visibility = View.GONE
        binding.btnMcsBack.setOnClickListener { leave() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = leave()
        })
        binding.btnMcsSave.setOnClickListener { save(now = false) }
        binding.btnMcsApplyNow.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Apply now?")
                .setMessage("The rest of today's programming on your movie channels may change. What's playing keeps playing.")
                .setPositiveButton("Apply now") { _, _ -> save(now = true) }
                .setNegativeButton("Cancel", null)
                .show()
        }
        binding.btnMcsDefaults.setOnClickListener {
            if (channelKey != null) ownPrefs = false
            draft = if (channelKey != null) global else SmartPrefs()
            customRange = false
            render()
        }
        binding.btnMcsClearExcluded.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear Not Interested?")
                .setMessage("Every movie on this list may play on your movie channels again, from tomorrow's schedule.")
                .setPositiveButton("Clear all") { _, _ ->
                    lifecycleScope.launch { movieChannels.clearExcluded(); showExcluded(); binding.btnMcsSave.requestFocus() }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        val restored = savedInstanceState?.getString(STATE_DRAFT)
        lifecycleScope.launch {
            global = movieChannels.smartPrefs()
            val key = channelKey
            val own = key?.let { movieChannels.channelPrefs(it) }
            saved = (if (key == null) global else own ?: global) to (own != null)
            if (restored != null) {
                draft = SmartPrefs.fromJson(JSONObject(restored))
                ownPrefs = savedInstanceState.getBoolean(STATE_OWN)
                customRange = savedInstanceState.getBoolean(STATE_RANGE)
            } else {
                draft = saved!!.first
                ownPrefs = saved!!.second
                customRange = draft.minYear !in SmartPrefs.YEAR_STEPS || draft.maxYear > 0
            }
            loaded = true
            render()
            if (key == null) { showDecadeChannels(); showExcluded() }
            (if (key != null) binding.rowMcsMode.getChildAt(if (ownPrefs) 1 else 0) else binding.rowMcsYears.getChildAt(0))?.requestFocus()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!loaded) return
        outState.putString(STATE_DRAFT, draft.toJson().toString())
        outState.putBoolean(STATE_OWN, ownPrefs)
        outState.putBoolean(STATE_RANGE, customRange)
    }

    private val changed: Boolean get() = loaded && saved != (draft to ownPrefs)

    private fun leave() {
        if (!changed) { finish(); return }
        AlertDialog.Builder(this)
            .setTitle("Save your changes?")
            .setPositiveButton("Save") { _, _ -> save(now = false) }
            .setNegativeButton("Discard") { _, _ -> finish() }
            .setNeutralButton("Keep editing", null)
            .show()
    }

    private fun save(now: Boolean) {
        if (!loaded) return
        lifecycleScope.launch {
            val key = channelKey
            if (key == null) movieChannels.setSmartPrefs(draft, now)
            else movieChannels.setChannelPrefs(key, if (ownPrefs) draft else null, now)
            // Only the global screen applies everything waiting; a channel's own Apply now is that channel only.
            if (now && key == null) movieChannels.applySmartNow()
            Toast.makeText(
                this@MovieChannelPrefsActivity,
                if (now) "Saved. Your movie channels follow it from now." else "Saved. Starts with tomorrow's schedule (5 AM).",
                Toast.LENGTH_LONG,
            ).show()
            setResult(RESULT_OK)
            finish()
        }
    }

    // ---- Drawing ----

    private fun chip(parent: LinearLayout, text: String, on: Boolean, description: String = text, click: () -> Unit): Button {
        val b = layoutInflater.inflate(R.layout.item_mcs_chip, parent, false) as Button
        b.text = if (on) "✓ $text" else text
        b.isSelected = on
        b.setTextColor(getColor(if (on) R.color.oled_cyan_primary else R.color.rack_text))
        b.contentDescription = description
        ViewCompat.setStateDescription(b, if (on) "Selected" else "Not selected")
        b.setOnClickListener { click() }
        parent.addView(b)
        return b
    }

    private fun toggle(parent: LinearLayout, text: String, note: String, on: Boolean, click: () -> Unit) {
        val b = layoutInflater.inflate(R.layout.item_mcs_toggle, parent, false) as Button
        b.text = "${if (on) "ON " else "OFF"}  ·  $text\n$note"
        b.setTextColor(getColor(if (on) R.color.oled_cyan_primary else R.color.rack_text))
        b.contentDescription = "$text. $note"
        ViewCompat.setStateDescription(b, if (on) "On" else "Off")
        b.setOnClickListener { click() }
        parent.addView(b)
    }

    /** Redraws every choice, keeping focus on the same spot. */
    private fun render() {
        if (!loaded) return
        val focused = currentFocus
        val focusParent = focused?.parent as? ViewGroup
        val focusIndex = focusParent?.indexOfChild(focused) ?: -1
        val p = draft
        // This channel: use global / customize.
        if (channelKey != null) {
            binding.rowMcsMode.removeAllViews()
            chip(binding.rowMcsMode, "Use global preferences", !ownPrefs) {
                ownPrefs = false; draft = global; render()
            }
            chip(binding.rowMcsMode, "Customize", ownPrefs) {
                ownPrefs = true
                render()
            }
            binding.tvMcsModeNote.text = if (ownPrefs) "This channel has its own choices below."
                else "This channel follows your global Movie Channel Preferences (${global.yearLabel})."
            setEnabledDeep(binding.groupMcsSettings, ownPrefs)
        }
        // Release years.
        binding.rowMcsYears.removeAllViews()
        for (y in SmartPrefs.YEAR_STEPS) {
            val label = if (y == 0) "All years" else "$y and newer"
            chip(binding.rowMcsYears, label + if (y == SmartPrefs.DEFAULT_MIN_YEAR) " (default)" else "", !customRange && p.minYear == y && p.maxYear == 0, label) {
                customRange = false; draft = draft.copy(minYear = y, maxYear = 0); render()
            }
        }
        chip(binding.rowMcsYears, "Custom range", customRange) {
            customRange = true
            if (draft.minYear <= 0) draft = draft.copy(minYear = SmartPrefs.DEFAULT_MIN_YEAR)
            render()
        }
        binding.scrollMcsRange.visibility = if (customRange) View.VISIBLE else View.GONE
        binding.rowMcsRange.removeAllViews()
        if (customRange) {
            val thisYear = java.time.LocalDate.now().year
            fun from(d: Int) { draft = draft.copy(minYear = (draft.minYear.coerceAtLeast(1900) + d).coerceIn(1900, thisYear)); fixRange(); render() }
            fun to(d: Int) {
                val base = if (draft.maxYear <= 0) thisYear else draft.maxYear
                val v = base + d
                draft = draft.copy(maxYear = if (v >= thisYear) 0 else v.coerceAtLeast(1900)); fixRange(); render()
            }
            label(binding.rowMcsRange, "From")
            chip(binding.rowMcsRange, "−10", false, "From ten years earlier") { from(-10) }
            chip(binding.rowMcsRange, "−1", false, "From one year earlier") { from(-1) }
            label(binding.rowMcsRange, "${draft.minYear}")
            chip(binding.rowMcsRange, "+1", false, "From one year later") { from(1) }
            chip(binding.rowMcsRange, "+10", false, "From ten years later") { from(10) }
            label(binding.rowMcsRange, "   To")
            chip(binding.rowMcsRange, "−10", false, "To ten years earlier") { to(-10) }
            chip(binding.rowMcsRange, "−1", false, "To one year earlier") { to(-1) }
            label(binding.rowMcsRange, if (draft.maxYear <= 0) "Now" else "${draft.maxYear}")
            chip(binding.rowMcsRange, "+1", false, "To one year later") { to(1) }
            chip(binding.rowMcsRange, "+10", false, "To ten years later") { to(10) }
        }
        // Favourite decades.
        binding.rowMcsDecades.removeAllViews()
        for (d in SmartPrefs.DECADES) {
            val on = d in p.decades
            chip(binding.rowMcsDecades, SmartPrefs.decadeLabel(d), on, "Favour the ${SmartPrefs.decadeLabel(d)}") {
                draft = draft.copy(decades = if (on) draft.decades - d else draft.decades + d); render()
            }
        }
        // Quality.
        binding.colMcsQuality.removeAllViews()
        toggle(binding.colMcsQuality, "Prefer popular movies", "From your provider's Popular, Trending or Top lists, when it has them.", p.preferPopular) {
            draft = draft.copy(preferPopular = !draft.preferPopular); render()
        }
        toggle(binding.colMcsQuality, "Prefer higher-rated movies", "Movies rated above 6 out of 10 come up more often.", p.preferRated) {
            draft = draft.copy(preferRated = !draft.preferRated); render()
        }
        toggle(binding.colMcsQuality, "Prefer newer releases", "More recent movies come up more often.", p.preferNewer) {
            draft = draft.copy(preferNewer = !draft.preferNewer); render()
        }
        toggle(binding.colMcsQuality, "Include movies with no rating", "Many movies have none. Off: only rated movies play.", p.includeUnknownRating) {
            draft = draft.copy(includeUnknownRating = !draft.includeUnknownRating); render()
        }
        toggle(binding.colMcsQuality, "Include movies with no known year", "Off: only movies whose year is known play.", p.includeUnknownYear) {
            draft = draft.copy(includeUnknownYear = !draft.includeUnknownYear); render()
        }
        toggle(binding.colMcsQuality, "Reduce repeated movies", "A movie doesn't come back for up to a week when the channel has enough others.", p.reduceRepeats) {
            draft = draft.copy(reduceRepeats = !draft.reduceRepeats); render()
        }
        // Minimum rating.
        binding.rowMcsRating.removeAllViews()
        for (r in SmartPrefs.RATING_STEPS) {
            val label = if (r == 0.0) "Any" else "$r+"
            chip(binding.rowMcsRating, label, p.minRating == r, if (r == 0.0) "Any rating" else "Rated $r or more") {
                draft = draft.copy(minRating = r); render()
            }
        }
        if (channelKey != null) setEnabledDeep(binding.groupMcsSettings, ownPrefs)
        binding.tvMcsWhen.text = "Changes start with tomorrow's schedule (5 AM), so what's on now and today's guide stay the same. " +
            "Save & apply now changes the rest of today too. Holiday and Classics channels and movies you picked for My Channels are never filtered."
        // Focus back where it was (the row was rebuilt).
        // Android may already have moved focus elsewhere when the focused button was removed, so
        // this doesn't wait for focus to be lost.
        if (focusParent != null && focusIndex >= 0 && focusParent.childCount > 0) focusParent.getChildAt(focusIndex.coerceAtMost(focusParent.childCount - 1))?.requestFocus()
    }

    private fun fixRange() {
        if (draft.maxYear in 1..draft.minYear) draft = draft.copy(maxYear = draft.minYear)
    }

    private fun label(parent: LinearLayout, text: String) {
        val t = TextView(this)
        t.text = text
        t.setTextColor(getColor(R.color.rack_text))
        t.textSize = 16f
        t.setPadding(dp(4), 0, dp(10), 0)
        parent.addView(t)
    }

    private fun setEnabledDeep(v: View, enabled: Boolean) {
        v.alpha = if (enabled) 1f else 0.45f
        fun walk(x: View) {
            if (x is Button) { x.isEnabled = enabled; x.isFocusable = enabled }
            if (x is ViewGroup) for (i in 0 until x.childCount) walk(x.getChildAt(i))
        }
        walk(v)
    }

    private fun showDecadeChannels() {
        lifecycleScope.launch {
            val on = movieChannels.decadeChannelsOn()
            binding.rowMcsDecadeChannels.removeAllViews()
            for (d in MovieChannels.DECADES) {
                val name = MovieChannels.decadeName(d)
                chip(binding.rowMcsDecadeChannels, name, d in on, "$name channel") {
                    lifecycleScope.launch {
                        movieChannels.setDecadeChannel(d, d !in on)
                        Toast.makeText(this@MovieChannelPrefsActivity, if (d in on) "$name channel off." else "$name channel on (when there are enough of them).", Toast.LENGTH_SHORT).show()
                        val index = MovieChannels.DECADES.indexOf(d)
                        showDecadeChannels()
                        binding.rowMcsDecadeChannels.post { binding.rowMcsDecadeChannels.getChildAt(index)?.requestFocus() }
                    }
                }
            }
        }
    }

    private fun showExcluded() {
        lifecycleScope.launch {
            val list = movieChannels.excludedMovies().asReversed()
            binding.colMcsExcluded.removeAllViews()
            binding.tvMcsExcludedNote.text = if (list.isEmpty())
                "Movies you mark Not Interested (in the guide, Quick Peek or the player) stop playing on your movie channels. None yet."
            else "These stop playing on your movie channels (from the next day's schedule). They stay in Movies and search."
            for (e in list.take(MAX_SHOWN)) {
                val row = layoutInflater.inflate(R.layout.item_mcs_toggle, binding.colMcsExcluded, false) as Button
                row.text = "${e.name}\nRestore"
                row.contentDescription = "${e.name}. Restore to movie channels"
                row.setOnClickListener {
                    lifecycleScope.launch {
                        val index = binding.colMcsExcluded.indexOfChild(row)
                        movieChannels.restoreExcluded(e.streamId)
                        Toast.makeText(this@MovieChannelPrefsActivity, "${e.name} may play again.", Toast.LENGTH_SHORT).show()
                        showExcluded()
                        binding.colMcsExcluded.post {
                            (binding.colMcsExcluded.getChildAt(index.coerceAtMost(binding.colMcsExcluded.childCount - 1)) ?: binding.btnMcsSave).requestFocus()
                        }
                    }
                }
                binding.colMcsExcluded.addView(row)
            }
            if (list.size > MAX_SHOWN) {
                val more = TextView(this@MovieChannelPrefsActivity)
                more.text = "…and ${list.size - MAX_SHOWN} more."
                more.setTextColor(getColor(R.color.rack_text_secondary))
                binding.colMcsExcluded.addView(more)
            }
            binding.btnMcsClearExcluded.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_CHANNEL = "mcs_channel"
        const val EXTRA_CHANNEL_NAME = "mcs_channel_name"
        private const val STATE_DRAFT = "mcs_draft"
        private const val STATE_OWN = "mcs_own"
        private const val STATE_RANGE = "mcs_range"
        private const val MAX_SHOWN = 100

        fun intent(context: Context): Intent = Intent(context, MovieChannelPrefsActivity::class.java)

        fun channelIntent(context: Context, channel: MovieChannels.Channel): Intent = intent(context)
            .putExtra(EXTRA_CHANNEL, channel.key).putExtra(EXTRA_CHANNEL_NAME, channel.name)
    }
}
