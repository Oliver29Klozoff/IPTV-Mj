package com.iptvapp.ui.screensaver

import android.content.ActivityNotFoundException
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.iptvapp.data.moviechannels.MovieGenres
import com.iptvapp.handoff.Handoff
import com.iptvapp.screensaver.AnimationSpeed
import com.iptvapp.screensaver.NightMode
import com.iptvapp.screensaver.PhotoSource
import com.iptvapp.screensaver.ScreensaverGate
import com.iptvapp.screensaver.ScreensaverLauncher
import com.iptvapp.screensaver.ScreensaverMode
import com.iptvapp.screensaver.ScreensaverPhotos
import com.iptvapp.screensaver.ScreensaverSettings
import com.iptvapp.screensaver.ScreensaverWeather
import com.iptvapp.screensaver.ScreensaverWidget
import com.iptvapp.util.isLargeScreenDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → Interactive Screensaver. Every choice is one row; picking a row opens a short list
 * (works the same with a remote or a finger). Saved straight away in MKTV's settings.
 */
class ScreensaverSettingsActivity : com.iptvapp.ui.MktvActivity() {

    private lateinit var column: LinearLayout
    private var settings = ScreensaverSettings()
    private val prefs by lazy { Handoff.deps(this).preferences() }
    private val isTv by lazy { isLargeScreenDevice() }
    private var focusKey: String? = null

    private val pickPhotos = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(ScreensaverPhotos.MAX_PHOTOS)) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        Toast.makeText(this, "Adding ${uris.size} photo(s)…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val added = withContext(Dispatchers.IO) { ScreensaverPhotos.import(this@ScreensaverSettingsActivity, uris) }
            Toast.makeText(this@ScreensaverSettingsActivity, "$added photo(s) kept on this device", Toast.LENGTH_SHORT).show()
            save(settings.copy(photoSource = PhotoSource.PERSONAL))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true }
        val frame = FrameLayout(this)
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(28), dp(24), dp(40))
        }
        frame.addView(column, FrameLayout.LayoutParams(minOf(resources.displayMetrics.widthPixels, dp(820)),
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        scroll.addView(frame)
        setContentView(scroll)
        lifecycleScope.launch {
            settings = prefs.screensaverSettings.first()
            render()
            column.findViewWithTag<View>("preview")?.requestFocus()
        }
    }

    private fun save(next: ScreensaverSettings) {
        settings = next
        lifecycleScope.launch {
            prefs.setScreensaverSettings(next)
            ScreensaverGate.settingsChanged()
        }
        render()
    }

    // ── page ────────────────────────────────────────────────────────────────

    private fun render() {
        focusKey = (currentFocus?.tag as? String) ?: focusKey
        column.removeAllViews()
        title("Interactive Screensaver")
        body("A cinematic screen for when MKTV sits idle: the time, weather, what's on your favorites and things to watch. " +
            "Press any arrow (or tap) to browse it, BACK to return to where you were.")
        actions()

        section("Starting")
        row("start", "Start by itself", if (settings.enabled) "On, after ${settings.idleMinutes} min with nothing playing" else "Off (you start it yourself)") {
            save(settings.copy(enabled = !settings.enabled))
        }
        row("idle", "Wait before starting", "${settings.idleMinutes} minutes") {
            choose("Wait before starting", ScreensaverSettings.IDLE_CHOICES.map { "$it minutes" }, ScreensaverSettings.IDLE_CHOICES.indexOf(settings.idleMinutes)) {
                save(settings.copy(idleMinutes = ScreensaverSettings.IDLE_CHOICES[it]))
            }
        }
        note("It never starts during playback (including the TV Home mini player), while someone helps you through Family Support, " +
            "or while a menu is open. On a car unit, use it only while parked.")

        section("Look")
        val modeLabels = ScreensaverMode.entries.map { it.label } + "Take turns"
        row("mode", "Screensaver", settings.mode?.label ?: "Take turns: " + settings.modes.joinToString(", ") { it.label.substringBefore(' ') }) {
            choose("Screensaver", modeLabels, settings.mode?.let { ScreensaverMode.entries.indexOf(it) } ?: ScreensaverMode.entries.size) { i ->
                save(settings.copy(mode = ScreensaverMode.entries.getOrNull(i)))
            }
        }
        if (settings.mode == null) {
            row("rotation", "Take turns between", settings.modes.joinToString(", ") { it.label }) {
                pickMany("Take turns between", ScreensaverMode.entries.map { it.label }, ScreensaverMode.entries.map { it in settings.rotation }) { picked ->
                    val set = ScreensaverMode.entries.filterIndexed { i, _ -> picked[i] }.toSet()
                    save(settings.copy(rotation = set.ifEmpty { setOf(ScreensaverMode.DASHBOARD) }))
                }
            }
            row("rotateMin", "Change every", "${settings.rotateMinutes} minutes") {
                choose("Change every", ScreensaverSettings.ROTATE_CHOICES.map { "$it minutes" }, ScreensaverSettings.ROTATE_CHOICES.indexOf(settings.rotateMinutes)) {
                    save(settings.copy(rotateMinutes = ScreensaverSettings.ROTATE_CHOICES[it]))
                }
            }
        }
        row("brightness", "Brightness", "${settings.brightness}%") {
            choose("Brightness", ScreensaverSettings.BRIGHTNESS_CHOICES.map { "$it%" }, ScreensaverSettings.BRIGHTNESS_CHOICES.indexOf(settings.brightness)) {
                save(settings.copy(brightness = ScreensaverSettings.BRIGHTNESS_CHOICES[it]))
            }
        }
        row("night", "Night mode (dimmer)", settings.night.label) {
            choose("Night mode", NightMode.entries.map { it.label }, NightMode.entries.indexOf(settings.night)) {
                save(settings.copy(night = NightMode.entries[it]))
            }
        }
        row("animation", "Animation", settings.animation.label) {
            choose("Animation", AnimationSpeed.entries.map { it.label }, AnimationSpeed.entries.indexOf(settings.animation)) {
                save(settings.copy(animation = AnimationSpeed.entries[it]))
            }
        }
        row("clock", "Clock", when (settings.clock24) { null -> "Like this device"; true -> "24-hour"; false -> "12-hour" }) {
            val opts = listOf<Boolean?>(null, false, true)
            choose("Clock", listOf("Like this device", "12-hour", "24-hour"), opts.indexOf(settings.clock24)) { save(settings.copy(clock24 = opts[it])) }
        }
        note("To protect the screen, everything slowly moves, dims after 20 minutes, and after an hour your TV may sleep as usual.")

        section("Dashboard")
        row("weather", "Weather town", settings.weatherPlace?.name ?: "Not set") { weatherDialog() }
        if (settings.weatherPlace != null) {
            row("units", "Temperature", if (settings.celsius) "°C" else "°F") { save(settings.copy(celsius = !settings.celsius)) }
        }
        row("widgets", "Show on the dashboard", "${settings.widgets.size} of ${ScreensaverWidget.entries.size}") {
            pickMany("Show on the dashboard", ScreensaverWidget.entries.map { it.label }, ScreensaverWidget.entries.map { it in settings.widgets }) { picked ->
                save(settings.copy(widgets = ScreensaverWidget.entries.filterIndexed { i, _ -> picked[i] }.toSet()))
            }
        }
        row("channels", "Favorite channels to show", if (settings.channels.isEmpty()) "Your first ${ScreensaverSettings.MAX_CHANNELS} favorites" else "${settings.channels.size} chosen") { channelsDialog() }
        row("personal", "Hide what I watch", if (settings.hidePersonal) "On: no Continue Watching or favorites' shows on the dashboard" else "Off") {
            save(settings.copy(hidePersonal = !settings.hidePersonal))
        }

        section("Movies & series")
        row("decades", "Decades", if (settings.decades.size == ScreensaverSettings.DECADE_CHOICES.size) "1980s to today" else settings.decades.sorted().joinToString(", ") { "${it}s" }) {
            val choices = ScreensaverSettings.DECADE_CHOICES
            pickMany("Decades", choices.map { "${it}s" }, choices.map { it in settings.decades }) { picked ->
                save(settings.copy(decades = choices.filterIndexed { i, _ -> picked[i] }.toSet().ifEmpty { ScreensaverSettings.DEFAULT_DECADES }))
            }
        }
        val genres = MovieGenres.ALL.filter { it.id != MovieGenres.CHRISTMAS }
        row("genres", "Genres", if (settings.genres.isEmpty()) "All genres" else genres.filter { it.id in settings.genres }.joinToString(", ") { it.name }) {
            pickMany("Genres (none = all)", genres.map { it.name }, genres.map { it.id in settings.genres }) { picked ->
                save(settings.copy(genres = genres.filterIndexed { i, _ -> picked[i] }.map { it.id }.toSet()))
            }
        }

        section("Photo slideshow")
        row("photos", "Show", settings.photoSource.label) {
            choose("Photo slideshow shows", PhotoSource.entries.map { it.label }, PhotoSource.entries.indexOf(settings.photoSource)) {
                save(settings.copy(photoSource = PhotoSource.entries[it]))
            }
        }
        val count = ScreensaverPhotos.list(this).size
        row("pick", "Choose my photos…", if (count == 0) "None yet" else "$count on this device") {
            try { pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            catch (_: ActivityNotFoundException) { Toast.makeText(this, "This device has no photo picker.", Toast.LENGTH_LONG).show() }
        }
        if (count > 0) row("clearPhotos", "Remove my photos", "Deletes MKTV's copies") {
            ScreensaverPhotos.clear(this)
            save(if (settings.photoSource == PhotoSource.PERSONAL) settings.copy(photoSource = PhotoSource.ARTWORK) else settings)
        }
        note("Your photos stay on this device. MKTV keeps a screen-sized copy, never uploads or shares them, and leaves them out of backups.")

        focusKey?.let { k -> column.findViewWithTag<View>(k)?.requestFocus() }
    }

    private fun actions() {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(pill("Preview Now", primary = true, tag = "preview") { previewDialog() }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(10) })
        row.addView(pill("Start screensaver", tag = "startNow") { ScreensaverLauncher.start(this) }, LinearLayout.LayoutParams(0, dp(52), 1f))
        column.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
    }

    private fun previewDialog() {
        choose("Preview", ScreensaverMode.entries.map { it.label }, -1) { ScreensaverLauncher.start(this, previewMode = ScreensaverMode.entries[it]) }
    }

    private fun weatherDialog() {
        val field = EditText(this).apply {
            hint = "Town or city"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setSingleLine()
            setText(settings.weatherPlace?.name?.substringBefore(','))
        }
        val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(field) }
        val d = AlertDialog.Builder(this)
            .setTitle("Weather town")
            .setMessage("Only this town's name is sent to Open-Meteo (free weather, no account). MKTV never reads your location.")
            .setView(box)
            .setPositiveButton("Search", null)
            .setNegativeButton("Cancel", null)
            .apply { if (settings.weatherPlace != null) setNeutralButton("Remove") { _, _ -> save(settings.copy(weatherPlace = null)) } }
            .create()
        fun search() {
            val q = field.text.toString()
            d.dismiss()
            lifecycleScope.launch {
                val places = withContext(Dispatchers.IO) { ScreensaverWeather.search(q) }
                if (places.isEmpty()) { Toast.makeText(this@ScreensaverSettingsActivity, "No town found (or no internet). Try another name.", Toast.LENGTH_LONG).show(); return@launch }
                choose("Which one?", places.map { it.name }, -1) { save(settings.copy(weatherPlace = places[it])) }
            }
        }
        d.setOnShowListener { d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { search() } }
        field.setOnEditorActionListener { _, _, _ -> search(); true }
        d.show()
    }

    private fun channelsDialog() {
        lifecycleScope.launch {
            val favs = try { Handoff.deps(this@ScreensaverSettingsActivity).repository().getFavoriteChannels().first().filter { !it.isHidden } } catch (e: Exception) { com.iptvapp.util.rethrowIfCancelled(e); emptyList() }
            if (favs.isEmpty()) { Toast.makeText(this@ScreensaverSettingsActivity, "You have no favorite channels yet.", Toast.LENGTH_LONG).show(); return@launch }
            val current = settings.channels.toSet()
            pickMany("Up to ${ScreensaverSettings.MAX_CHANNELS} channels (none = first favorites)", favs.map { it.name }, favs.map { it.streamId in current }) { picked ->
                val ids = favs.filterIndexed { i, _ -> picked[i] }.map { it.streamId }
                if (ids.size > ScreensaverSettings.MAX_CHANNELS) Toast.makeText(this@ScreensaverSettingsActivity, "Only the first ${ScreensaverSettings.MAX_CHANNELS} are shown.", Toast.LENGTH_SHORT).show()
                save(settings.copy(channels = ids.take(ScreensaverSettings.MAX_CHANNELS)))
            }
        }
    }

    // ── pieces ──────────────────────────────────────────────────────────────

    private fun choose(title: String, items: List<String>, checked: Int, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(items.toTypedArray(), checked) { d, i -> d.dismiss(); onPick(i) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickMany(title: String, items: List<String>, checked: List<Boolean>, onDone: (BooleanArray) -> Unit) {
        val state = checked.toBooleanArray()
        AlertDialog.Builder(this).setTitle(title)
            .setMultiChoiceItems(items.toTypedArray(), state) { _, i, on -> state[i] = on }
            .setPositiveButton("Done") { _, _ -> onDone(state) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun title(t: String) = column.addView(TextView(this).apply {
        text = t; textSize = if (isTv) 30f else 26f; typeface = Typeface.create("serif", Typeface.BOLD); setTextColor(INK)
    })

    private fun body(t: String) = column.addView(TextView(this).apply {
        text = t; textSize = 16f; setTextColor(MUTED); setLineSpacing(0f, 1.15f)
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

    private fun note(t: String) = column.addView(TextView(this).apply {
        text = t; textSize = 13f; setTextColor(DIM); setLineSpacing(0f, 1.1f)
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

    private fun section(t: String) = column.addView(TextView(this).apply {
        text = t.uppercase(); textSize = 13f; letterSpacing = 0.16f; setTextColor(GOLD); typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(26) })

    private fun row(key: String, label: String, value: String, onClick: () -> Unit) {
        val r = LinearLayout(this).apply {
            tag = key
            orientation = LinearLayout.VERTICAL
            isFocusable = true; isClickable = true
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = states(CARD, CARD_FOCUS)
            addView(TextView(context).apply { text = label; textSize = 17f; setTextColor(INK); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
            addView(TextView(context).apply { text = value; textSize = 14f; setTextColor(ACCENT) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
            setOnClickListener { focusKey = key; onClick() }
        }
        column.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
    }

    private fun pill(label: String, primary: Boolean = false, tag: String, onClick: () -> Unit) = TextView(this).apply {
        this.tag = tag
        text = label; textSize = 17f; gravity = Gravity.CENTER
        setTextColor(if (primary) BG else INK)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        isFocusable = true; isClickable = true
        background = states(if (primary) INK else CARD, ACCENT, radius = 30f)
        setOnFocusChangeListener { v, has -> (v as TextView).setTextColor(if (has || primary) BG else INK) }
        setOnClickListener { onClick() }
    }

    private fun states(normal: Int, focused: Int, radius: Float = 14f) = StateListDrawable().apply {
        fun shape(c: Int, stroke: Boolean) = GradientDrawable().apply {
            setColor(c); cornerRadius = dp(radius.toInt()).toFloat()
            if (stroke) setStroke(dp(2), ACCENT)
        }
        addState(intArrayOf(android.R.attr.state_focused), shape(focused, true))
        addState(intArrayOf(android.R.attr.state_pressed), shape(focused, true))
        addState(intArrayOf(), shape(normal, false))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        private val BG = Color.parseColor("#0B0D10")
        private val CARD = Color.parseColor("#171C22")
        private val CARD_FOCUS = Color.parseColor("#22303D")
        private val INK = Color.parseColor("#F4F1EC")
        private val MUTED = Color.parseColor("#BDB8B0")
        private val DIM = Color.parseColor("#8E8A84")
        private val ACCENT = Color.parseColor("#8FC1FF")
        private val GOLD = Color.parseColor("#E8C27A")
    }
}
