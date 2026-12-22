package com.iptvapp.ui.screensaver

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.iptvapp.handoff.Handoff
import com.iptvapp.screensaver.DisplayCare
import com.iptvapp.screensaver.PhotoSource
import com.iptvapp.screensaver.ScreensaverGate
import com.iptvapp.screensaver.ScreensaverLauncher
import com.iptvapp.screensaver.ScreensaverLoader
import com.iptvapp.screensaver.ScreensaverMode
import com.iptvapp.screensaver.ScreensaverPhotos
import com.iptvapp.screensaver.ScreensaverSettings
import com.iptvapp.screensaver.ScreensaverSnapshot
import com.iptvapp.screensaver.ScreensaverWidget
import com.iptvapp.screensaver.SsChannel
import com.iptvapp.screensaver.SsFeature
import com.iptvapp.screensaver.SsKind
import com.iptvapp.screensaver.SsProgram
import com.iptvapp.screensaver.SsResume
import com.iptvapp.screensaver.SsSports
import com.iptvapp.screensaver.WeatherState
import com.iptvapp.util.isLargeScreenDevice
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The Interactive Screensaver: a calm, slowly changing screen over whatever MKTV screen was up
 * (closing it brings that screen back). It looks after the display (content wanders, dims over
 * time, lets Android sleep after an hour) and never opens a stream unless the person picks
 * something to watch. Arrows, OK or a tap make it interactive; it goes quiet again by itself.
 */
class ScreensaverActivity : com.iptvapp.ui.MktvActivity(), ScreensaverGate.Never {

    private lateinit var kit: SsKit
    private lateinit var root: FrameLayout
    private lateinit var backdrop: Backdrop
    private lateinit var scenic: ScenicView
    private lateinit var scrim: View
    private lateinit var stage: FrameLayout
    private lateinit var controls: LinearLayout
    private lateinit var hint: TextView
    private lateinit var dim: View

    private var settings = ScreensaverSettings()
    private var snapshot = ScreensaverSnapshot()
    private var loader: ScreensaverLoader? = null
    private var mode = ScreensaverMode.DASHBOARD
    private var modeIndex = 0
    private var interactive = false
    private val startedAt = SystemClock.elapsedRealtime()
    private var lastTouchAt = SystemClock.elapsedRealtime()
    private var modeStartedAt = SystemClock.elapsedRealtime()
    private var slide = 0
    private var bgSlide = 0
    private var lowMemory = false
    private var awake = true
    private var car = false

    private val clocks = mutableListOf<Pair<TextView, TextView?>>()
    private val dates = mutableListOf<TextView>()
    private val progressViews = mutableListOf<Pair<View, SsProgram>>()
    private val interactiveOnly = mutableListOf<View>()
    private var slideUpdate: (() -> Unit)? = null
    private var jobs = mutableListOf<Job>()
    private var gestures: GestureDetector? = null

    private val isTv by lazy { isLargeScreenDevice() }
    private val landscape get() = resources.displayMetrics.widthPixels > resources.displayMetrics.heightPixels
    private val screenW get() = resources.displayMetrics.widthPixels
    private val screenH get() = resources.displayMetrics.heightPixels

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lowMemory = (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).let { it.isLowRamDevice || it.memoryClass < 160 } ||
            !com.iptvapp.perf.AdaptivePerformance.allowsAnimation()
        car = ScreensaverGate.isCar(this)
        kit = SsKit(this, if (isTv) 1f else if (landscape) 0.72f else 0.8f)
        loader = ScreensaverLoader(this)
        buildChrome()
        settings = try { Handoff.deps(this).preferences().screensaverSettingsNow() } catch (_: Exception) { ScreensaverSettings() }
        val preview = ScreensaverMode.of(intent.getStringExtra(ScreensaverLauncher.EXTRA_PREVIEW_MODE))
        mode = preview ?: settings.modes.first()
        modeIndex = settings.modes.indexOf(mode).coerceAtLeast(0)
        applyLook()
        showMode(mode)
        flashHint()
        gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (Math.abs(vx) < Math.abs(vy) * 1.3f) return false
                step(if (vx < 0) 1 else -1)
                return true
            }
        })
        lifecycleScope.launch {
            settings = try { Handoff.deps(this@ScreensaverActivity).preferences().screensaverSettings.first() } catch (_: Exception) { settings }
            applyLook()
            reload()
        }
    }

    override fun onStart() {
        super.onStart()
        startLoops()
    }

    override fun onStop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            lowMemory = true
            backdrop.animated = false
            com.bumptech.glide.Glide.get(this).clearMemory()
        }
    }

    // ── structure ───────────────────────────────────────────────────────────

    private fun buildChrome() {
        root = FrameLayout(this).apply { setBackgroundColor(SsStyle.BG); keepScreenOn = true }
        scenic = ScenicView(this).apply { visibility = View.GONE }
        backdrop = Backdrop(this, kit)
        scrim = View(this)
        stage = FrameLayout(this).apply { clipChildren = false; clipToPadding = false }
        hint = kit.text(15f, SsStyle.SOFT).apply {
            text = if (isTv) "Press any arrow to browse  ·  BACK to return" else "Tap to browse  ·  swipe for more"
            alpha = 0f
        }
        controls = kit.row().apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(kit.dp(16), kit.dp(10), kit.dp(16), kit.dp(10))
            background = kit.rounded(Color.argb(200, 10, 12, 15), 40f)
        }
        dim = View(this).apply { setBackgroundColor(Color.BLACK); alpha = 0f; isClickable = false; isFocusable = false }
        val match = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        root.addView(scenic, match)
        root.addView(backdrop, FrameLayout.LayoutParams(match))
        root.addView(scrim, FrameLayout.LayoutParams(match))
        root.addView(stage, FrameLayout.LayoutParams(match))
        root.addView(hint, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = kit.dp(22) })
        root.addView(controls, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = kit.dp(18) })
        root.addView(dim, FrameLayout.LayoutParams(match))
        setContentView(root)
        buildControls()
    }

    private fun buildControls() {
        controls.removeAllViews()
        val modes = ScreensaverMode.entries
        val short = mapOf(
            ScreensaverMode.DASHBOARD to "Dashboard", ScreensaverMode.CINEMATIC to "Movies",
            ScreensaverMode.LIVE_TV to "Live TV", ScreensaverMode.PHOTOS to "Photos", ScreensaverMode.CLOCK to "Clock",
        )
        for (m in modes) {
            controls.addView(kit.button(short.getValue(m), primary = false) { switchTo(m) }.apply { tag = m },
                kit.lp(end = 8))
        }
        controls.addView(kit.button("Settings") {
            startActivity(Intent(this, ScreensaverSettingsActivity::class.java)); finish()
        }, kit.lp(end = 8))
        controls.addView(kit.button("Close", primary = true) { finish() })
    }

    private fun applyLook() {
        backdrop.animated = !lowMemory && settings.animation.factor > 0f
        backdrop.zoomMs = (40_000L * maxOf(1f, settings.animation.factor)).toLong()
        scenic.animated = !lowMemory && settings.animation.factor > 0f
        updateCare()
    }

    // ── loops ───────────────────────────────────────────────────────────────

    private fun startLoops() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        jobs += lifecycleScope.launch {
            while (isActive) { tickClock(); delay(1_000L) }
        }
        jobs += lifecycleScope.launch {
            while (isActive) {
                delay(30_000L)
                updateCare()
                val now = System.currentTimeMillis()
                progressViews.forEach { (v, p) -> setProgress(v, p.progress(now)) }
            }
        }
        jobs += lifecycleScope.launch {
            while (isActive) {
                delay(slideMs())
                if (!interactive) { slide++; slideUpdate?.invoke() }
            }
        }
        jobs += lifecycleScope.launch {
            while (isActive) {
                delay(60_000L)
                // Interactive controls go quiet again by themselves.
                if (interactive && SystemClock.elapsedRealtime() - lastTouchAt > HIDE_CONTROLS_MS) leaveInteractive()
                val modes = settings.modes
                if (!interactive && modes.size > 1 && SystemClock.elapsedRealtime() - modeStartedAt >= settings.rotateMinutes * 60_000L) {
                    modeIndex = (modeIndex + 1) % modes.size
                    showMode(modes[modeIndex])
                }
            }
        }
        jobs += lifecycleScope.launch {
            while (isActive) {
                delay(REFRESH_MS)
                reload()
            }
        }
        jobs += lifecycleScope.launch {
            while (isActive) {
                delay(2_000L)
                if (interactive && SystemClock.elapsedRealtime() - lastTouchAt > HIDE_CONTROLS_MS) leaveInteractive()
            }
        }
    }

    private fun slideMs(): Long {
        val f = maxOf(1f, settings.animation.factor)
        return when (mode) {
            ScreensaverMode.CINEMATIC -> (ScreensaverLoader.DETAILS_GAP_MS * f).toLong()
            ScreensaverMode.LIVE_TV -> (12_000L * f).toLong()
            ScreensaverMode.PHOTOS -> (20_000L * f).toLong()
            ScreensaverMode.DASHBOARD -> (60_000L * f).toLong()
            ScreensaverMode.CLOCK -> 120_000L
        }
    }

    private suspend fun reload() {
        if (frozen) return
        val l = loader ?: return
        val fresh = l.load(settings)
        if (frozen || isFinishing) return
        snapshot = fresh
        showMode(mode, keepSlide = true)
    }

    private fun tickClock() {
        val now = Date()
        val is24 = settings.clock24 ?: android.text.format.DateFormat.is24HourFormat(this)
        val time = SimpleDateFormat(if (is24) "HH:mm" else "h:mm", Locale.getDefault()).format(now)
        val ampm = if (is24) "" else SimpleDateFormat("a", Locale.getDefault()).format(now)
        clocks.forEach { (t, a) -> if (t.text != time) t.text = time; a?.let { if (it.text != ampm) it.text = ampm } }
        val date = SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(now)
        dates.forEach { if (it.text != date) it.text = date }
    }

    /** Burn-in care: the content wanders, dims with time and at night, and the screen may sleep after an hour. */
    private fun updateCare() {
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val level = DisplayCare.level(settings, elapsed, hour)
        dim.animate().alpha(1f - level).setDuration(2_000L).start()
        val reach = if (mode == ScreensaverMode.CLOCK) 4f else 1f
        val (dx, dy) = DisplayCare.drift(elapsed, maxOf(1f, settings.animation.factor))
        stage.animate().translationX(kit.dp(dx * reach).toFloat()).translationY(kit.dp(dy * reach).toFloat()).setDuration(3_000L).start()
        val keep = DisplayCare.keepAwake(elapsed)
        if (keep != awake) {
            awake = keep
            root.keepScreenOn = keep
            if (keep) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // ── interaction ─────────────────────────────────────────────────────────

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        lastTouchAt = SystemClock.elapsedRealtime()
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) finish()
            return true
        }
        if (!interactive) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) enterInteractive()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        lastTouchAt = SystemClock.elapsedRealtime()
        if (gestures?.onTouchEvent(ev) == true) return true
        if (!interactive) {
            if (ev.actionMasked == MotionEvent.ACTION_UP) enterInteractive()
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun enterInteractive() {
        interactive = true
        controls.visibility = View.VISIBLE
        controls.alpha = 0f
        controls.animate().alpha(1f).setDuration(250).start()
        interactiveOnly.forEach { it.visibility = View.VISIBLE }
        // Make room above the mode bar so it never covers Watch Now and the rest.
        controls.post { if (interactive) stage.setPadding(0, 0, 0, controls.height + kit.dp(20)) }
        hint.animate().alpha(0f).setDuration(200).start()
        dim.animate().alpha(0f).setDuration(300).start()
        highlightMode()
        (interactiveOnly.firstOrNull { it.isFocusable } ?: firstFocusable(stage) ?: controls.getChildAt(0))?.requestFocus()
    }

    private fun leaveInteractive() {
        interactive = false
        currentFocus?.clearFocus()
        controls.animate().alpha(0f).setDuration(400).withEndAction { if (!interactive) controls.visibility = View.GONE }.start()
        interactiveOnly.forEach { it.visibility = View.INVISIBLE }
        stage.setPadding(0, 0, 0, 0)
        updateCare()
    }

    private fun firstFocusable(v: View): View? {
        if (v.isFocusable && v.visibility == View.VISIBLE) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) firstFocusable(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun highlightMode() {
        for (i in 0 until controls.childCount) {
            val c = controls.getChildAt(i) as? TextView ?: continue
            if (c.tag is ScreensaverMode) c.alpha = if (c.tag == mode) 1f else 0.7f
        }
    }

    private fun flashHint() {
        hint.animate().alpha(0.9f).setDuration(600).withEndAction {
            hint.postDelayed({ if (!interactive) hint.animate().alpha(0f).setDuration(800).start() }, 4_000L)
        }.start()
    }

    private fun step(by: Int) {
        slide += by
        if (slide < 0) slide = 0
        slideUpdate?.invoke()
    }

    private fun switchTo(m: ScreensaverMode) {
        showMode(m)
        highlightMode()
        controls.findViewWithTag<View>(m)?.requestFocus()
    }

    // ── modes ───────────────────────────────────────────────────────────────

    private fun showMode(m: ScreensaverMode, keepSlide: Boolean = false) {
        val changed = m != mode
        mode = m
        if (changed || !keepSlide) { slide = 0; modeStartedAt = SystemClock.elapsedRealtime() }
        clocks.clear(); dates.clear(); progressViews.clear(); interactiveOnly.clear()
        slideUpdate = null
        stage.removeAllViews()
        scenic.visibility = View.GONE
        backdrop.visibility = View.VISIBLE
        when (m) {
            ScreensaverMode.DASHBOARD -> dashboard()
            ScreensaverMode.CINEMATIC -> cinematic()
            ScreensaverMode.LIVE_TV -> liveTv()
            ScreensaverMode.PHOTOS -> photos()
            ScreensaverMode.CLOCK -> clockOnly()
        }
        if (!interactive) interactiveOnly.forEach { it.visibility = View.INVISIBLE }
        tickClock()
        updateCare()
        if (interactive) highlightMode()
    }

    private fun scrimFor(strength: Float, leftHeavy: Boolean) {
        val a = (255 * strength).toInt().coerceIn(0, 255)
        scrim.background = GradientDrawable(
            if (leftHeavy) GradientDrawable.Orientation.LEFT_RIGHT else GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(Color.argb(a, 4, 5, 7), Color.argb((a * 0.65f).toInt(), 4, 5, 7), Color.argb((a * 0.25f).toInt(), 4, 5, 7)),
        )
    }

    private fun clockViews(size: Float, color: Int = SsStyle.INK): LinearLayout {
        val row = kit.row().apply { gravity = Gravity.BOTTOM }
        val t = kit.text(size, color, SsStyle.thin)
        val a = kit.text(size * 0.28f, SsStyle.SOFT, SsStyle.medium)
        row.addView(t)
        row.addView(a, kit.lp().apply { marginStart = kit.dp(8); bottomMargin = kit.dp(size * 0.12f * kit.scale) })
        clocks += t to a
        return row
    }

    private fun dateView(size: Float): TextView = kit.text(size, SsStyle.SOFT, SsStyle.regular).also { dates += it }

    private fun weatherView(size: Float): View? {
        if (!settings.shows(ScreensaverWidget.WEATHER)) return null
        return when (snapshot.weatherState) {
            WeatherState.NOT_SET -> null
            WeatherState.UNAVAILABLE -> kit.text(size * 0.8f, SsStyle.DIM).apply { text = "Weather unavailable right now" }
            WeatherState.OK -> {
                val w = snapshot.weather!!
                kit.column().apply {
                    addView(kit.text(size, SsStyle.INK, SsStyle.regular).apply { text = "${w.temp(settings.celsius)}  ${w.summary}" })
                    val hiLo = listOfNotNull(w.highC?.let { "H ${w.temp(settings.celsius, it)}" }, w.lowC?.let { "L ${w.temp(settings.celsius, it)}" }).joinToString("  ")
                    addView(kit.text(size * 0.62f, SsStyle.DIM).apply {
                        text = listOf(hiLo, w.place.substringBefore(',')).filter { it.isNotBlank() }.joinToString("  ·  ")
                    }, kit.lp(top = 4))
                }
            }
        }
    }

    // Smart Dashboard: the time and weather on the left, what's on and what to watch on the right.
    private fun dashboard() {
        val art = snapshot.features.filter { !it.art.isNullOrBlank() }
        fun bg() {
            val f = art.getOrNull(slide % maxOf(1, art.size))
            if (f != null) backdrop.show(f.backdrop ?: f.art, screenW / 2, screenH / 2) else backdrop.clear()
        }
        backdrop.alpha = 0.35f
        bg()
        slideUpdate = { bg() }
        scrimFor(0.92f, leftHeavy = true)

        val wide = landscape
        val pad = kit.dp(if (isTv) 40 else 20)
        val body = if (wide) kit.row() else kit.column()
        body.setPadding(pad, pad, pad, pad)

        val left = kit.column()
        if (settings.shows(ScreensaverWidget.CLOCK)) left.addView(clockViews(if (wide) 96f else 72f))
        if (settings.shows(ScreensaverWidget.DATE)) left.addView(dateView(24f), kit.lp(top = 6))
        weatherView(26f)?.let { left.addView(it, kit.lp(top = 22)) }
        if (settings.shows(ScreensaverWidget.SPORTS)) sportsList(snapshot.sports.take(if (wide) 4 else 3))?.let { left.addView(it, kit.lp(top = 30)) }
        if (settings.shows(ScreensaverWidget.SCORES) && snapshot.scores.isNotEmpty()) left.addView(scoresView(), kit.lp(top = 22))

        val right = kit.column()
        if (settings.shows(ScreensaverWidget.ON_NOW) && snapshot.channels.isNotEmpty()) {
            right.addView(kit.eyebrow("On now · your favorites"))
            right.addView(hRow(snapshot.channels.take(6).map { channelCard(it, small = true) }), kit.lp(ViewGroup.LayoutParams.MATCH_PARENT, top = 10))
        }
        if (settings.shows(ScreensaverWidget.RECOMMENDED) && snapshot.features.isNotEmpty()) {
            right.addView(kit.eyebrow("Recommended for you"), kit.lp(top = 14))
            right.addView(hRow(snapshot.features.take(10).map { posterCard(it) }), kit.lp(ViewGroup.LayoutParams.MATCH_PARENT, top = 10))
        }
        if (settings.shows(ScreensaverWidget.CONTINUE) && snapshot.resume.isNotEmpty()) {
            right.addView(kit.eyebrow("Continue watching"), kit.lp(top = 14))
            right.addView(hRow(snapshot.resume.map { resumeCard(it) }), kit.lp(ViewGroup.LayoutParams.MATCH_PARENT, top = 10))
        }
        if (right.childCount == 0 && snapshot.loadedAtMs > 0) {
            right.addView(kit.text(18f, SsStyle.DIM, lines = 3).apply {
                text = "Add favorite channels, or let your movie list finish loading, to see them here."
            })
        }

        if (wide) {
            body.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.36f))
            body.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.64f).apply { marginStart = kit.dp(32) })
            // Nobody scrolls a screensaver: if everything is taller than the screen, it shrinks evenly to fit.
            stage.addView(FitBox(this).apply { addView(body) },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            body.addView(left)
            body.addView(right, kit.lp(ViewGroup.LayoutParams.MATCH_PARENT, top = 28))
            stage.addView(ScrollView(this).apply { isFillViewport = true; addView(body) },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    private fun hRow(cards: List<View>): View = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        clipChildren = false; clipToPadding = false
        setPadding(kit.dp(6), kit.dp(8), kit.dp(6), kit.dp(10))
        addView(kit.row().apply {
            clipChildren = false
            cards.forEach { addView(it, kit.lp(end = 14)) }
        })
    }

    private fun sportsList(games: List<SsSports>): View? {
        if (games.isEmpty()) return null
        val now = System.currentTimeMillis()
        return kit.column().apply {
            addView(kit.eyebrow("Sports on your channels"))
            for (g in games) {
                val live = g.startMs <= now && now < g.stopMs
                val c = kit.card(10f).apply {
                    setPadding(kit.dp(12), kit.dp(8), kit.dp(12), kit.dp(8))
                    addView(kit.column().apply {
                        addView(kit.text(16f, SsStyle.INK, SsStyle.medium).apply { text = g.title })
                        addView(kit.text(13f, if (live) SsStyle.LIVE else SsStyle.DIM).apply {
                            text = (if (live) "LIVE  ·  " else "${timeOf(g.startMs)}  ·  ") + "${g.league}  ·  ${g.channelName}"
                        }, kit.lp(top = 3))
                    })
                    setOnClickListener { tune(g.streamId, g.channelName, g.serverIndex) }
                }
                addView(c, kit.lp(ViewGroup.LayoutParams.MATCH_PARENT, top = 8))
            }
        }
    }

    private fun scoresView(): View = kit.column().apply {
        addView(kit.eyebrow("Scores"))
        val flow = kit.row()
        snapshot.scores.take(4).forEach { s ->
            flow.addView(kit.column().apply {
                setPadding(kit.dp(10), kit.dp(6), kit.dp(10), kit.dp(6))
                background = kit.rounded(SsStyle.CARD, 10f)
                addView(kit.text(14f, SsStyle.INK, SsStyle.medium).apply { text = s.line })
                addView(kit.text(11f, if (s.live) SsStyle.LIVE else SsStyle.DIM).apply { text = "${s.league}  ${s.detail}" }, kit.lp(top = 2))
            }, kit.lp(end = 8))
        }
        addView(HorizontalScrollView(this@ScreensaverActivity).apply { isHorizontalScrollBarEnabled = false; addView(flow) }, kit.lp(top = 8))
    }

    private fun posterCard(f: SsFeature): View {
        val w = kit.dp(if (isTv) 104 else 96); val h = w * 3 / 2
        return kit.card(10f).apply {
            val img = ImageView(this@ScreensaverActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; background = kit.rounded(Color.DKGRAY, 10f) }
            addView(img, FrameLayout.LayoutParams(w, h))
            kit.image(img, f.art, w, h)
            contentDescription = f.title
            setOnClickListener { featureDialog(f) }
        }
    }

    private fun resumeCard(r: SsResume): View {
        val w = kit.dp(if (isTv) 184 else 170); val h = w * 9 / 16
        return kit.card(10f).apply {
            val col = kit.column()
            val img = ImageView(this@ScreensaverActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; background = kit.rounded(Color.DKGRAY, 10f) }
            col.addView(img, LinearLayout.LayoutParams(w, h))
            kit.image(img, r.art, w, h)
            col.addView(kit.progress(r.progress), LinearLayout.LayoutParams(w, kit.dp(3)))
            col.addView(kit.text(14f, SsStyle.INK, SsStyle.medium).apply {
                text = if (r.kind == SsKind.SERIES && r.season > 0) "${r.title}  ·  S${r.season} E${r.episode}" else r.title
                setPadding(kit.dp(8), kit.dp(6), kit.dp(8), kit.dp(8))
            }, LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(col)
            setOnClickListener { resume(r) }
        }
    }

    private fun channelCard(c: SsChannel, small: Boolean): View {
        val w = kit.dp(if (small) (if (isTv) 230 else 190) else 260)
        return kit.card(12f).apply {
            setPadding(kit.dp(12), kit.dp(10), kit.dp(12), kit.dp(12))
            val col = kit.column()
            val top = kit.row().apply { gravity = Gravity.CENTER_VERTICAL }
            val logo = ImageView(this@ScreensaverActivity).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            top.addView(logo, LinearLayout.LayoutParams(kit.dp(44), kit.dp(30)))
            if (c.logo.isNullOrBlank()) logo.setImageDrawable(kit.initials(c.name)) else kit.image(logo, c.logo, kit.dp(88), kit.dp(60)) { ok -> if (!ok) logo.setImageDrawable(kit.initials(c.name)) }
            top.addView(kit.text(13f, SsStyle.SOFT, SsStyle.medium).apply { text = c.name }, kit.lp().apply { marginStart = kit.dp(10) })
            col.addView(top)
            col.addView(kit.text(16f, SsStyle.INK, SsStyle.medium).apply { text = c.now?.title ?: "No guide info right now" }, kit.lp(top = 8))
            c.now?.let { p ->
                val bar = kit.progress(p.progress(System.currentTimeMillis()))
                col.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, kit.dp(3)).apply { topMargin = kit.dp(8) })
                progressViews += bar to p
            }
            c.next?.let { n -> col.addView(kit.text(12f, SsStyle.DIM).apply { text = "Next ${timeOf(n.startMs)}  ${n.title}" }, kit.lp(top = 6)) }
            addView(col, FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT))
            setOnClickListener { channelDialog(c) }
        }
    }

    private fun setProgress(v: View, f: Float) {
        (v as? SsProgressBar)?.value = f
    }

    // Cinematic Movie Showcase: one title at a time, full screen.
    private fun cinematic() {
        val list = snapshot.features
        backdrop.alpha = 1f
        scrimFor(0.95f, leftHeavy = true)
        if (list.isEmpty()) {
            backdrop.clear()
            stage.addView(centerMessage(if (snapshot.loadedAtMs == 0L) "Loading your library…" else
                "No movies or series with artwork match your decades and genres yet."))
            return
        }
        val pad = kit.dp(if (isTv) 64 else 22)
        val box = kit.column().apply { setPadding(pad, pad, pad, pad) }
        val eyebrow = kit.eyebrow("")
        val title = kit.text(if (landscape) 52f else 34f, SsStyle.INK, SsStyle.display, lines = 2)
        val meta = kit.text(18f, SsStyle.GOLD, SsStyle.medium)
        val about = kit.text(17f, SsStyle.SOFT, SsStyle.regular, lines = 3).apply { setLineSpacing(0f, 1.15f) }
        val actions = kit.row()
        val clock = clockViews(30f, SsStyle.SOFT)
        box.addView(eyebrow)
        box.addView(title, kit.lp(top = 10))
        box.addView(meta, kit.lp(top = 12))
        box.addView(about, kit.lp(if (landscape) (screenW * 0.48f).toInt() else ViewGroup.LayoutParams.MATCH_PARENT, top = 16))
        box.addView(actions, kit.lp(top = 24))
        interactiveOnly += actions
        stage.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        stage.addView(clock, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = kit.dp(28); marginEnd = kit.dp(36)
        })

        fun fill(f: SsFeature) {
            eyebrow.text = (if (f.kind == SsKind.MOVIE) "Movie" else "Series").uppercase() + "  ·  FROM YOUR LIBRARY"
            title.text = f.title
            meta.text = listOfNotNull(f.year?.toString(), f.genres.takeIf { it.isNotEmpty() }?.joinToString(" · "),
                f.rating?.let { "★ %.1f".format(Locale.US, it) }).joinToString("   ")
            about.text = f.description.orEmpty()
            about.visibility = if (f.description.isNullOrBlank()) View.GONE else View.VISIBLE
            actions.removeAllViews()
            actions.addView(kit.button("▶  Watch Now", primary = true) { watch(f) }, kit.lp(end = 12))
            actions.addView(kit.button(if (f.favorite) "✓  In Watchlist" else "+  Add to Watchlist") { addToWatchlist(f) }, kit.lp(end = 12))
            actions.addView(kit.button("More Info") { moreInfo(f) })
        }
        fun show() {
            val f = list[slide.mod(list.size)]
            fill(f)
            backdrop.show(f.backdrop ?: f.art, screenW, screenH)
            box.alpha = 0f
            box.animate().alpha(1f).setDuration(if (backdrop.animated) 900 else 0).start()
            lifecycleScope.launch {
                val rich = loader?.details(f) ?: return@launch
                if (rich != f && list.getOrNull(slide.mod(list.size))?.id == f.id && mode == ScreensaverMode.CINEMATIC) {
                    fill(rich)
                    if (rich.backdrop != null && rich.backdrop != f.backdrop) backdrop.show(rich.backdrop, screenW, screenH)
                    if (interactive) actions.getChildAt(0)?.requestFocus()
                }
            }
        }
        slideUpdate = { show() }
        show()
    }

    // Live TV Showcase: one favourite channel featured at a time, all of them along the bottom.
    private fun liveTv() {
        val list = snapshot.channels
        backdrop.alpha = 1f
        backdrop.clear()
        scenic.visibility = View.VISIBLE
        scenic.palette = 0
        scrimFor(0.75f, leftHeavy = false)
        if (list.isEmpty()) {
            stage.addView(centerMessage(if (snapshot.loadedAtMs == 0L) "Loading your channels…" else
                "Add favorite channels to see what's on them here."))
            return
        }
        val pad = kit.dp(if (isTv) 56 else 20)
        val col = kit.column().apply { setPadding(pad, pad, pad, pad) }
        val head = kit.row().apply { gravity = Gravity.CENTER_VERTICAL }
        val logo = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val chName = kit.text(22f, SsStyle.SOFT, SsStyle.medium)
        head.addView(logo, LinearLayout.LayoutParams(kit.dp(96), kit.dp(60)))
        head.addView(chName, kit.lp().apply { marginStart = kit.dp(16) })
        head.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(clockViews(30f, SsStyle.SOFT))
        val onNow = kit.eyebrow("On now", SsStyle.LIVE)
        val title = kit.text(if (landscape) 44f else 30f, SsStyle.INK, SsStyle.display, lines = 2)
        val times = kit.text(16f, SsStyle.SOFT)
        val bar = kit.progress(0f)
        val about = kit.text(16f, SsStyle.SOFT, lines = 2)
        val next = kit.text(17f, SsStyle.GOLD, SsStyle.medium)
        val actions = kit.row()
        interactiveOnly += actions
        col.addView(head)
        col.addView(onNow, kit.lp(top = 28))
        col.addView(title, kit.lp(top = 8))
        col.addView(times, kit.lp(top = 10))
        col.addView(bar, LinearLayout.LayoutParams(if (landscape) (screenW * 0.42f).toInt() else ViewGroup.LayoutParams.MATCH_PARENT, kit.dp(5)).apply { topMargin = kit.dp(10) })
        col.addView(about, kit.lp(if (landscape) (screenW * 0.55f).toInt() else ViewGroup.LayoutParams.MATCH_PARENT, top = 14))
        col.addView(next, kit.lp(top = 14))
        col.addView(actions, kit.lp(top = 20))
        col.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        val strip = kit.row().apply { clipChildren = false }
        list.forEachIndexed { i, c ->
            strip.addView(channelCard(c, small = true).apply {
                setOnClickListener { slide = i; fillChannel(list, logo, chName, title, times, bar, about, next, actions) }
            }, kit.lp(end = 14))
        }
        col.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; clipChildren = false; clipToPadding = false
            setPadding(kit.dp(6), kit.dp(8), kit.dp(6), kit.dp(10))
            addView(strip)
        }, kit.lp(ViewGroup.LayoutParams.MATCH_PARENT, top = 16))
        stage.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        slideUpdate = { fillChannel(list, logo, chName, title, times, bar, about, next, actions) }
        fillChannel(list, logo, chName, title, times, bar, about, next, actions)
    }

    private fun fillChannel(list: List<SsChannel>, logo: ImageView, chName: TextView, title: TextView, times: TextView, bar: View,
                            about: TextView, next: TextView, actions: LinearLayout) {
        val c = list[slide.mod(list.size)]
        val now = System.currentTimeMillis()
        if (c.logo.isNullOrBlank()) logo.setImageDrawable(kit.initials(c.name)) else kit.image(logo, c.logo, kit.dp(192), kit.dp(120)) { ok -> if (!ok) logo.setImageDrawable(kit.initials(c.name)) }
        chName.text = c.name
        scenic.palette = slide
        val p = c.now
        title.text = p?.title ?: "No guide information right now"
        times.text = p?.let { "${timeOf(it.startMs)} – ${timeOf(it.stopMs)}  ·  ${((it.stopMs - now) / 60_000L).coerceAtLeast(0)} min left" }.orEmpty()
        times.visibility = if (p == null) View.GONE else View.VISIBLE
        bar.visibility = if (p == null) View.GONE else View.VISIBLE
        progressViews.removeAll { it.first === bar }
        p?.let { setProgress(bar, it.progress(now)); progressViews += bar to it }
        about.text = p?.description.orEmpty()
        about.visibility = if (p?.description.isNullOrBlank()) View.GONE else View.VISIBLE
        next.text = c.next?.let { "Next  ${timeOf(it.startMs)}  ${it.title}" }.orEmpty()
        next.visibility = if (c.next == null) View.GONE else View.VISIBLE
        val hadFocus = actions.hasFocus()
        actions.removeAllViews()
        actions.addView(kit.button("▶  Watch Now", primary = true) { tune(c.streamId, c.name) }, kit.lp(end = 12))
        c.next?.let { n ->
            val set = com.iptvapp.ui.guide.ChannelTimerScheduler.isScheduled(this, c.streamId, n.startMs)
            actions.addView(kit.button(if (set) "✓  Reminder set" else "Remind me at ${timeOf(n.startMs)}") { remind(c, n) }, kit.lp(end = 12))
            actions.addView(kit.button("●  Record next") { record(c, n) }, kit.lp(end = 12))
        }
        (p ?: c.next)?.let { info -> actions.addView(kit.button("Info") { programDialog(c, info) }) }
        if (hadFocus || (interactive && currentFocus == null)) actions.getChildAt(0)?.requestFocus()
    }

    // Ambient Photo Slideshow.
    private fun photos() {
        backdrop.alpha = 1f
        scrimFor(0.35f, leftHeavy = false)
        val clock = kit.column().apply {
            addView(clockViews(40f))
            addView(dateView(16f), kit.lp(top = 4))
        }
        stage.addView(clock, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            bottomMargin = kit.dp(40); marginEnd = kit.dp(48)
        })
        when (settings.photoSource) {
            PhotoSource.SCENIC -> {
                backdrop.clear(); backdrop.visibility = View.GONE
                scenic.visibility = View.VISIBLE
                slideUpdate = { scenic.palette = slide }
            }
            PhotoSource.PERSONAL -> {
                val files = ScreensaverPhotos.list(this)
                if (files.isEmpty()) {
                    backdrop.visibility = View.GONE
                    scenic.visibility = View.VISIBLE
                    stage.addView(centerMessage("No photos chosen yet. Pick some in Settings → Interactive Screensaver."))
                    return
                }
                fun show() { backdrop.showFile(files[slide.mod(files.size)], screenW, screenH) }
                slideUpdate = { show() }
                show()
            }
            PhotoSource.ARTWORK -> {
                val art = snapshot.features.mapNotNull { it.backdrop ?: it.art }
                if (art.isEmpty()) {
                    backdrop.visibility = View.GONE
                    scenic.visibility = View.VISIBLE
                    slideUpdate = { scenic.palette = slide }
                    return
                }
                fun show() { backdrop.show(art[slide.mod(art.size)], screenW, screenH) }
                slideUpdate = { show() }
                show()
            }
        }
    }

    // Minimal Clock: big, dark, and wandering further than the rest to spare the screen.
    private fun clockOnly() {
        backdrop.clear()
        backdrop.visibility = View.GONE
        scrim.background = null
        val col = kit.column().apply { gravity = Gravity.CENTER_HORIZONTAL }
        col.addView(clockViews(if (landscape) 150f else 96f, Color.parseColor("#D9D4CC")))
        col.addView(dateView(26f).apply { gravity = Gravity.CENTER }, kit.lp(top = 8))
        weatherView(22f)?.let { col.addView(it, kit.lp(top = 18)) }
        stage.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    private fun centerMessage(text: String): View = kit.text(20f, SsStyle.SOFT, lines = 4).apply {
        this.text = text
        gravity = Gravity.CENTER
        setPadding(kit.dp(40), 0, kit.dp(40), 0)
    }.let { v -> FrameLayout(this).apply { addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)) } }

    private fun timeOf(ms: Long): String {
        val is24 = settings.clock24 ?: android.text.format.DateFormat.is24HourFormat(this)
        return SimpleDateFormat(if (is24) "HH:mm" else "h:mm a", Locale.getDefault()).format(Date(ms))
    }

    // ── actions ─────────────────────────────────────────────────────────────

    /** In a car, picking something to watch asks first: only while parked. */
    private fun safely(action: () -> Unit) {
        if (!car) { action(); return }
        AlertDialog.Builder(this)
            .setTitle("Only while parked")
            .setMessage("Watch only when the car is safely stopped.")
            .setPositiveButton("I'm parked") { _, _ -> action() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun tune(streamId: Int, name: String, serverIndex: Int = -1) = safely {
        lifecycleScope.launch {
            try {
                val repo = Handoff.deps(this@ScreensaverActivity).repository()
                val intent = Intent(this@ScreensaverActivity, com.iptvapp.ui.player.PlayerActivity::class.java)
                if (serverIndex == -1) {
                    intent.putExtra("stream_url", repo.getLiveStreamUrl(streamId))
                        .putExtra("stream_id", streamId)
                        .putExtra("stream_ids", snapshot.channels.map { it.streamId }.ifEmpty { listOf(streamId) }.toIntArray())
                } else {
                    intent.putExtra("stream_url", repo.getMergedLiveStreamUrl(serverIndex, streamId))
                        .putExtra("stream_id", streamId)
                        .putExtra("server_index", serverIndex)
                        .putExtra("merged_stream_id", streamId)
                }
                intent.putExtra("stream_title", name)
                startActivity(intent)
                finish()
            } catch (_: Exception) {
                Toast.makeText(this@ScreensaverActivity, "Couldn't open that channel", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun watch(f: SsFeature) = safely {
        if (f.kind == SsKind.SERIES) { moreInfo(f); return@safely }
        lifecycleScope.launch {
            try {
                val repo = Handoff.deps(this@ScreensaverActivity).repository()
                val db = Handoff.deps(this@ScreensaverActivity).database()
                val resumeMs = db.vodDao().getWatchedMs(f.id) ?: 0L
                startActivity(Intent(this@ScreensaverActivity, com.iptvapp.ui.player.PlayerActivity::class.java)
                    .putExtra("stream_url", repo.getVodStreamUrl(f.id, f.containerExtension))
                    .putExtra("stream_title", f.title)
                    .putExtra("stream_id", f.id)
                    .putExtra("is_vod", true)
                    .putExtra("resume_ms", resumeMs))
                finish()
            } catch (_: Exception) {
                Toast.makeText(this@ScreensaverActivity, "Couldn't load this title", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun resume(r: SsResume) {
        if (r.kind == SsKind.SERIES) {
            startActivity(Intent(this, com.iptvapp.ui.series.SeriesDetailActivity::class.java)
                .putExtra("series_id", r.id).putExtra("series_name", r.title).putExtra("series_cover", r.art))
            finish(); return
        }
        safely {
            lifecycleScope.launch {
                try {
                    val repo = Handoff.deps(this@ScreensaverActivity).repository()
                    startActivity(Intent(this@ScreensaverActivity, com.iptvapp.ui.player.PlayerActivity::class.java)
                        .putExtra("stream_url", repo.getVodStreamUrl(r.id, r.containerExtension))
                        .putExtra("stream_title", r.title)
                        .putExtra("stream_id", r.id)
                        .putExtra("is_vod", true)
                        .putExtra("resume_ms", r.resumeMs))
                    finish()
                } catch (_: Exception) {
                    Toast.makeText(this@ScreensaverActivity, "Couldn't load this title", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** "Watchlist" is MKTV's Favorites for movies and series. */
    private fun addToWatchlist(f: SsFeature) {
        lifecycleScope.launch {
            val repo = Handoff.deps(this@ScreensaverActivity).repository()
            val on = !f.favorite
            try {
                if (f.kind == SsKind.MOVIE) repo.setVodFavorite(f.id, on) else repo.setSeriesFavorite(f.id, on)
                snapshot = snapshot.copy(features = snapshot.features.map { if (it.id == f.id && it.kind == f.kind) it.copy(favorite = on) else it })
                Toast.makeText(this@ScreensaverActivity, if (on) "Added to your watchlist (Favorites)" else "Removed from your watchlist", Toast.LENGTH_SHORT).show()
                if (mode == ScreensaverMode.CINEMATIC) slideUpdate?.invoke()
            } catch (_: Exception) {
                Toast.makeText(this@ScreensaverActivity, "Couldn't change your watchlist", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun moreInfo(f: SsFeature) {
        val i = if (f.kind == SsKind.MOVIE) Intent(this, com.iptvapp.ui.vod.VodDetailActivity::class.java)
            .putExtra("vod_stream_id", f.id).putExtra("vod_name", f.title)
            .putExtra("vod_container_extension", f.containerExtension).putExtra("vod_cover", f.art).putExtra("vod_rating", f.rawRating)
        else Intent(this, com.iptvapp.ui.series.SeriesDetailActivity::class.java)
            .putExtra("series_id", f.id).putExtra("series_name", f.title).putExtra("series_cover", f.art)
            .putExtra("series_rating", f.rawRating).putExtra("series_plot", f.description)
        startActivity(i)
        finish()
    }

    private fun remind(c: SsChannel, p: SsProgram) {
        val sched = com.iptvapp.ui.guide.ChannelTimerScheduler
        if (sched.isScheduled(this, c.streamId, p.startMs)) {
            sched.cancel(this, c.streamId)
            Toast.makeText(this, "Reminder removed", Toast.LENGTH_SHORT).show()
        } else {
            sched.schedule(this, c.streamId, c.name, p.title, p.startMs)
            Toast.makeText(this, "We'll remind you at ${timeOf(p.startMs)}", Toast.LENGTH_SHORT).show()
        }
        slideUpdate?.invoke()
    }

    private fun record(c: SsChannel, p: SsProgram) {
        startActivity(Intent(this, com.iptvapp.ui.recordings.RecordingSchedulerActivity::class.java)
            .putExtra(com.iptvapp.ui.recordings.RecordingSchedulerActivity.EXTRA_PREFILL_STREAM_ID, c.streamId)
            .putExtra(com.iptvapp.ui.recordings.RecordingSchedulerActivity.EXTRA_PREFILL_START_MS, p.startMs)
            .putExtra(com.iptvapp.ui.recordings.RecordingSchedulerActivity.EXTRA_PREFILL_DURATION_MS, (p.stopMs - p.startMs).coerceAtLeast(60_000L)))
        finish()
    }

    private fun featureDialog(f: SsFeature) {
        val meta = listOfNotNull(f.year?.toString(), f.genres.takeIf { it.isNotEmpty() }?.joinToString(", "),
            f.rating?.let { "★ %.1f".format(Locale.US, it) }).joinToString("  ·  ")
        AlertDialog.Builder(this)
            .setTitle(f.title)
            .setMessage(listOf(meta, f.description.orEmpty()).filter { it.isNotBlank() }.joinToString("\n\n").ifEmpty { null })
            .setPositiveButton(if (f.kind == SsKind.MOVIE) "Watch Now" else "Open") { _, _ -> watch(f) }
            .setNeutralButton(if (f.favorite) "Remove from Watchlist" else "Add to Watchlist") { _, _ -> addToWatchlist(f) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun channelDialog(c: SsChannel) {
        val lines = buildList {
            c.now?.let { add("Now: ${it.title} (${timeOf(it.startMs)} – ${timeOf(it.stopMs)})"); if (it.description.isNotBlank()) add(it.description) }
            c.next?.let { add("Next: ${it.title} at ${timeOf(it.startMs)}") }
            if (isEmpty()) add("No guide information for this channel right now.")
        }
        val b = AlertDialog.Builder(this)
            .setTitle(c.name)
            .setMessage(lines.joinToString("\n\n"))
            .setPositiveButton("Watch Now") { _, _ -> tune(c.streamId, c.name) }
            .setNegativeButton("Close", null)
        c.next?.let { n ->
            val set = com.iptvapp.ui.guide.ChannelTimerScheduler.isScheduled(this, c.streamId, n.startMs)
            b.setNeutralButton(if (set) "Cancel reminder" else "Remind me") { _, _ -> remind(c, n) }
        }
        b.show()
    }

    private fun programDialog(c: SsChannel, p: SsProgram) {
        AlertDialog.Builder(this)
            .setTitle(p.title)
            .setMessage(listOf("${c.name}  ·  ${timeOf(p.startMs)} – ${timeOf(p.stopMs)}", p.description).filter { it.isNotBlank() }.joinToString("\n\n"))
            .setPositiveButton("Close", null)
            .show()
    }

    // ── tests ───────────────────────────────────────────────────────────────

    private var frozen = false

    /** Shows [snap] in [m] with [s], and stops loading real data (tests and screenshots). */
    @androidx.annotation.VisibleForTesting
    internal fun showForTest(snap: ScreensaverSnapshot, s: ScreensaverSettings, m: ScreensaverMode) {
        frozen = true
        settings = s
        snapshot = snap
        applyLook()
        showMode(m)
    }

    @get:androidx.annotation.VisibleForTesting
    internal val isInteractive: Boolean get() = interactive

    @get:androidx.annotation.VisibleForTesting
    internal val shownMode: ScreensaverMode get() = mode

    @get:androidx.annotation.VisibleForTesting
    internal val runningLoops: Int get() = jobs.count { it.isActive }

    companion object {
        private const val HIDE_CONTROLS_MS = 12_000L
        private const val REFRESH_MS = 10 * 60_000L
    }
}
