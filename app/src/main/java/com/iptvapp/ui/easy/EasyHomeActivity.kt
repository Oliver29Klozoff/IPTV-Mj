package com.iptvapp.ui.easy

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.iptvapp.data.easy.EasyMode
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.remote.CarBoxPairing
import com.iptvapp.remote.RemoteControlServer
import com.iptvapp.ui.home.HomeActivity
import com.iptvapp.ui.home.TvHomeActivity
import com.iptvapp.util.isLargeScreenDevice
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Easy Mode's home (EasyMode): six large buttons that open MKTV's own screens, so profiles, Kids
 * mode, providers and hidden content all still apply. Back from any of them comes back here.
 * Nothing plays or moves on this screen by itself (it is also a car box's screen).
 *
 * It stands in for the home screen while Easy Mode is on, so it also runs what the home screen
 * runs for paired phones: the TV's remote/pairing server, and a car box's pairing listener.
 */
@AndroidEntryPoint
class EasyHomeActivity : com.iptvapp.ui.MktvActivity() {

    @Inject lateinit var prefs: PreferencesManager

    private lateinit var column: LinearLayout
    private val isTv by lazy { isLargeScreenDevice() }
    private var tvServer = false
    private var lastTile: String? = null
    private var lastBack = 0L
    /** Bigger text and buttons (High-Visibility mode) makes this screen bigger too. */
    private var scale = 1f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Easy Mode was turned off elsewhere (another screen, a restore): the usual home instead.
        if (!EasyMode.isOn(this)) {
            startActivity(EasyMode.homeIntent(this))
            finish()
            return
        }
        lastTile = savedInstanceState?.getString(KEY_LAST_TILE)
        val scroll = ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true }
        val frame = FrameLayout(this)
        column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(20), dp(22), dp(28)) }
        frame.addView(column, FrameLayout.LayoutParams(minOf(resources.displayMetrics.widthPixels, dp(1100)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        scroll.addView(frame)
        setContentView(scroll)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        // The phone remote, Play on TV and Easy Transfer reach a TV through this server; the TV home
        // runs it too (it counts its users), so it keeps running whichever of the two is open.
        if (isTv) {
            RemoteControlServer.start(this)
            tvServer = true
        }
        CarBoxPairing.homeOpened(this)
        // This is MKTV's home while Easy Mode is on, so one stray Back doesn't close MKTV: the
        // same "press back again" as Full MKTV's home screens.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val now = android.os.SystemClock.uptimeMillis()
                if (lastBack != 0L && now - lastBack < 2000L) {
                    finishAffinity()
                } else {
                    lastBack = now
                    android.widget.Toast.makeText(this@EasyHomeActivity, "Press back again to exit", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        })
        // The buttons are drawn in onResume, so they follow Settings changed meanwhile.
        // Watch Live TV from first-time setup with Easy Mode chosen.
        if (savedInstanceState == null) intent.getStringExtra(EXTRA_OPEN_TILE)?.let { EasyMode.Tile.of(it) }?.let { open(it) }
    }

    override fun onResume() {
        super.onResume()
        if (!::column.isInitialized) return
        if (!EasyMode.isOn(this)) {
            startActivity(EasyMode.homeIntent(this))
            finish()
            return
        }
        // Drawn again on every return, so Show Movies / Series / Watching and Bigger text changed
        // in All settings apply at once; the button that was used gets the focus again.
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_LAST_TILE, lastTile)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!::column.isInitialized) return
        CarBoxPairing.homeClosed(this)
        if (tvServer) {
            RemoteControlServer.stop()
            tvServer = false
        }
    }

    private fun render() {
        lifecycleScope.launch {
            scale = if (prefs.seniorModeEnabledNow()) 1.25f else 1f
            // The phone layout hides its Watching tab with "Show Watching tab"; the TV has no such tab.
            // On a TV, sections hidden in Customize Sidebar / Customize Home stay hidden here too.
            val hiddenTv = if (!isTv) emptySet() else {
                prefs.tvSidebarConfigNow().filter { !it.visible }.map { it.id }.toSet() +
                    (if (com.iptvapp.data.home.HomeLayout.parse(prefs.homeLayoutJsonNow(tv = true)).showHomeTab) emptySet()
                    else setOf(com.iptvapp.data.home.TvSidebar.Entry.HOME.id))
            }
            val tiles = EasyMode.tiles(prefs.showMovies.first(), prefs.showSeries.first(), isTv || prefs.showWatching.first(), isTv, hiddenTv)
            column.removeAllViews()
            column.addView(text("MKTV", (if (isTv) 34f else 30f) * scale, Color.WHITE, bold = true), matchWrap())
            column.addView(text("Easy Mode. Pick what you'd like to watch.", 18f * scale, MUTED).apply { setPadding(0, dp(4), 0, dp(14)) }, matchWrap())
            val columns = if (isTv || resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 3 else 2
            tiles.chunked(columns).forEach { row ->
                // As tall as the one with the most words, side by side: lined up by their first line, a
                // longer one was pushed down and cut off.
                val line = LinearLayout(this@EasyHomeActivity).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
                row.forEach { tile ->
                    line.addView(tileButton(tile), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        marginStart = dp(6); marginEnd = dp(6)
                    })
                }
                // A short last row keeps the same button width.
                repeat(columns - row.size) { line.addView(View(this@EasyHomeActivity), LinearLayout.LayoutParams(0, 0, 1f).apply { marginStart = dp(6); marginEnd = dp(6) }) }
                column.addView(line, matchWrap().apply { topMargin = dp(12) })
            }
            val bottom = LinearLayout(this@EasyHomeActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_HORIZONTAL }
            bottom.addView(smallButton("Settings", TAG_SETTINGS) { showSettings() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(12) })
            bottom.addView(smallButton("Switch to Full MKTV", TAG_FULL) { confirmFull() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            column.addView(bottom, matchWrap().apply { topMargin = dp(26) })
            val target = lastTile?.let { column.findViewWithTag<View>(it) } ?: column.findViewWithTag<View>(tiles.first().id)
            target?.requestFocus()
        }
    }

    private fun open(tile: EasyMode.Tile) {
        lastTile = tile.id
        when (val d = EasyMode.destination(tile, isTv)) {
            is EasyMode.Destination.Help -> showHelp()
            is EasyMode.Destination.PhoneTab -> startActivity(Intent(this, HomeActivity::class.java).putExtra(EasyMode.EXTRA_PHONE_TAB, d.tab))
            is EasyMode.Destination.TvSection -> startActivity(Intent(this, TvHomeActivity::class.java).putExtra(EasyMode.EXTRA_TV_SECTION, d.sectionId))
        }
    }

    /** MKTV's own help: nothing starts until the person picks it, and each keeps its own consent steps. */
    private fun showHelp() {
        AlertDialog.Builder(this)
            .setTitle("Get Help")
            .setItems(arrayOf(
                "Check and fix MKTV (Fix My MKTV)",
                "Ask someone you trust for help (Family Support)",
            )) { _, which ->
                val cls = if (which == 0) com.iptvapp.ui.support.FixMyMktvActivity::class.java
                    else com.iptvapp.ui.support.FamilySupportActivity::class.java
                startActivity(Intent(this, cls))
            }
            .setNegativeButton("Close", null)
            .show()
    }

    /** The few settings most people need; everything else is under All settings. */
    private fun showSettings() {
        lastTile = TAG_SETTINGS
        val bigger = prefs.seniorModeEnabledNow()
        AlertDialog.Builder(this)
            .setTitle("Settings")
            .setItems(arrayOf(
                if (bigger) "Bigger text and buttons: On (tap to turn off)" else "Bigger text and buttons: Off (tap to turn on)",
                "All settings",
                "Switch to Full MKTV",
            )) { _, which ->
                when (which) {
                    0 -> lifecycleScope.launch {
                        prefs.setSeniorMode(!bigger)
                        recreate()
                    }
                    1 -> startActivity(Intent(this, com.iptvapp.ui.settings.SettingsActivity::class.java))
                    2 -> confirmFull()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun confirmFull() {
        lastTile = TAG_FULL
        AlertDialog.Builder(this)
            .setTitle("Switch to Full MKTV?")
            .setMessage("You'll get every MKTV screen and option. Your channels, favorites and settings stay as they are. Easy Mode can be turned back on in Settings.")
            .setPositiveButton("Switch") { _, _ -> switchToFull(this) }
            .setNegativeButton("Stay in Easy Mode", null)
            .show()
    }

    private fun tileButton(tile: EasyMode.Tile) = Button(this).apply {
        text = if (!com.iptvapp.ui.cinematic.CinePhone.on(this@EasyHomeActivity)) "${tile.label}\n${tile.hint}" else android.text.SpannableString("${tile.label}\n${tile.hint}").apply {
            val hint = tile.label.length + 1
            setSpan(android.text.style.RelativeSizeSpan(0.78f), hint, length, 0)
            setSpan(android.text.style.ForegroundColorSpan(MUTED), hint, length, 0)
        }
        isAllCaps = false
        textSize = (if (isTv) 22f else 20f) * scale
        minHeight = dp(((if (isTv) 130 else 120) * scale).toInt())
        gravity = Gravity.CENTER
        isFocusable = true
        tag = tile.id
        contentDescription = "${tile.label}. ${tile.hint}"
        background = focusable(if (tile == EasyMode.Tile.HELP) HELP else BUTTON)
        setTextColor(Color.WHITE)
        stateListAnimator = null
        setPadding(dp(12), dp(10), dp(12), dp(10))
        setOnClickListener { open(tile) }
    }

    private fun smallButton(label: String, tag: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 17f * scale
        minHeight = dp((56 * scale).toInt())
        isFocusable = true
        this.tag = tag
        background = focusable(SMALL)
        setTextColor(Color.WHITE)
        stateListAnimator = null
        setPadding(dp(20), dp(8), dp(20), dp(8))
        setOnClickListener { onClick() }
    }

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); setLineSpacing(0f, 1.15f)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun shape(fill: Int, stroke: Int?) = GradientDrawable().apply {
        cornerRadius = dp(16).toFloat(); setColor(fill)
        if (stroke != null) setStroke(dp(4), stroke)
    }

    private fun focusable(fill: Int) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), shape(fill, Color.WHITE))
        addState(intArrayOf(android.R.attr.state_pressed), shape(fill, ACCENT))
        addState(intArrayOf(), shape(fill, null))
    }

    companion object {
        /** Opens this tile once the Easy home is up (first-time setup's Watch Live TV). */
        const val EXTRA_OPEN_TILE = "easy_open_tile"
        private const val KEY_LAST_TILE = "easy_last_tile"
        private const val TAG_SETTINGS = "easy_settings"
        private const val TAG_FULL = "easy_full"

        /** Turns Easy Mode on and opens its home in place of whatever was open. */
        fun switchToEasy(context: Context, openTile: EasyMode.Tile? = null) {
            EasyMode.setOn(context, true)
            context.startActivity(Intent(context, EasyHomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .apply { openTile?.let { putExtra(EXTRA_OPEN_TILE, it.id) } })
        }

        /** Turns Easy Mode off and opens the usual home in place of whatever was open. */
        fun switchToFull(context: Context) {
            EasyMode.setOn(context, false)
            context.startActivity(EasyMode.homeIntent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }

        private val BG = Color.parseColor("#0F1317")
        private val BUTTON = Color.parseColor("#2B5A8C")
        private val HELP = Color.parseColor("#2E6B4F")
        private val SMALL = Color.parseColor("#2A333D")
        private val ACCENT = Color.parseColor("#8FC1FF")
        private val MUTED = Color.parseColor("#B4BEC8")
    }
}
