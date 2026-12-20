package com.iptvapp.ui.support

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
import androidx.lifecycle.lifecycleScope
import com.iptvapp.support.FamilySupport
import com.iptvapp.support.FixMyMktv
import com.iptvapp.support.FixMyMktv.Outcome
import com.iptvapp.support.FixMyMktv.Repair
import com.iptvapp.support.FixMyMktv.Status
import com.iptvapp.support.FixMyMktvRunner
import com.iptvapp.support.SupportSession
import com.iptvapp.util.isLargeScreenDevice
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Fix My MKTV: one button checks everything, each problem says what it means in plain words, and
 * each safe repair is checked afterwards to say whether it actually worked. Touch and D-pad.
 */
class FixMyMktvActivity : com.iptvapp.ui.MktvActivity() {
    private lateinit var column: LinearLayout
    private val isTv by lazy { isLargeScreenDevice() }

    private var checking = false
    private var facts: FixMyMktv.Facts? = null
    private var working: Repair? = null
    private var queued: List<Repair> = emptyList()
    private val results = mutableListOf<FixMyMktvRunner.Result>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true }
        val frame = FrameLayout(this)
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(24), dp(22), dp(32))
        }
        frame.addView(column, FrameLayout.LayoutParams(
            minOf(resources.displayMetrics.widthPixels, dp(900)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        scroll.addView(frame)
        setContentView(scroll)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        render()
    }

    /** Shows a check that was already made (tests, and screenshots with sample data). */
    internal fun show(f: FixMyMktv.Facts) { facts = f; render() }

    private fun check() {
        if (checking || working != null) return
        checking = true
        render()
        lifecycleScope.launch {
            facts = try {
                FixMyMktvRunner.facts(this@FixMyMktvActivity, probe = true, guideMatches = true)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                null
            }
            checking = false
            render()
        }
    }

    private fun fix(list: List<Repair>) {
        if (working != null || checking || list.isEmpty()) return
        lifecycleScope.launch {
            queued = list
            for (r in list) {
                working = r
                queued = queued - r
                render()
                // A repair that started finishes even if this screen closes; the ones still waiting don't start.
                val res = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    FixMyMktvRunner.fix(applicationContext, r)
                } ?: FixMyMktvRunner.Result(r, Outcome.UNKNOWN, "Another repair is already running. Try again in a minute.", null)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                results.removeAll { it.repair == r }
                results += res
                res.after?.let { after ->
                    // Keep what this run didn't look at (guide matches) from the last full check.
                    facts = if (after.safeGuideMatches < 0) after.copy(safeGuideMatches = if (r == Repair.APPLY_GUIDE_MATCHES) 0 else facts?.safeGuideMatches ?: -1) else after
                }
            }
            working = null
            queued = emptyList()
            render()
        }
    }

    // ── page ─────────────────────────────────────────────────────────────────

    private fun render() {
        val keepFocus = currentFocus?.tag
        column.removeAllViews()
        title("Fix My MKTV")
        val f = facts
        when {
            checking -> {
                body("Checking your internet, TV service, channels, guide, playback and storage…")
                small("This can take up to a minute.")
            }
            f == null -> {
                body("Something not working? MKTV checks itself, tells you what it found in plain words, and fixes what it safely can.")
                small("Nothing is deleted, no settings are changed and you stay logged in. A channel that's playing fine is left alone.")
                button("Check now", primary = true, tag = "check") { check() }
            }
            else -> results(f)
        }
        autoSection()
        button("Back", tag = "back") { finish() }
        val again = keepFocus?.let { column.findViewWithTag<View>(it) }
        if (again == null || !again.requestFocus()) focusFirst()
    }

    private fun results(f: FixMyMktv.Facts) {
        val findings = FixMyMktv.sorted(FixMyMktv.diagnose(f))
        val bad = findings.filter { it.status == Status.PROBLEM || it.status == Status.WARN }
        val repairs = FixMyMktv.repairs(findings)
        if (bad.isEmpty()) body("Everything looks fine.").setTextColor(GOOD)
        else body(if (bad.size == 1) "Found 1 thing to look at." else "Found ${bad.size} things to look at.")
            .setTextColor(if (bad.any { it.status == Status.PROBLEM }) BAD else WARN)
        small("Checked ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(f.nowMs))}.")

        val busy = working
        if (busy != null) {
            val box = section()
            box.addView(text(busy.doing, 18f, Color.WHITE, bold = true))
            queued.forEach { box.addView(text("${it.label}: ${Outcome.QUEUED.label}", 15f, MUTED)) }
            box.addView(text("If you leave this screen, the fix under way still finishes, but fixes still waiting won't start.", 15f, MUTED))
        } else if (repairs.size > 1) {
            button("Fix everything safe (${repairs.size})", primary = true, tag = "fixall") { fix(repairs) }
        }

        if (results.isNotEmpty()) {
            heading("What was done")
            results.forEach { r ->
                val box = section()
                box.addView(text("${r.outcome.label}: ${r.repair.label}", 17f, outcomeColor(r.outcome), bold = true))
                box.addView(text(r.message + when (r.outcome) {
                    Outcome.RUNNING -> " Check again in a few minutes to see the result."
                    Outcome.UNKNOWN -> " Check again to see whether it helped."
                    else -> ""
                }, 15f, MUTED))
            }
        }

        heading("What MKTV found")
        findings.forEach { fd ->
            val box = section()
            box.addView(text("●  ${fd.status.label} · ${fd.area.label}", 14f, statusColor(fd.status), bold = true))
            box.addView(text(fd.title, 18f, Color.WHITE, bold = true))
            box.addView(text(fd.detail, 15f, MUTED))
            val r = fd.repair
            if (r != null) {
                box.addView(makeButton(r.label, primary = fd.status == Status.PROBLEM, tag = "fix:${r.wire}") { fix(listOf(r)) }.apply {
                    isEnabled = busy == null
                    alpha = if (busy == null) 1f else 0.5f
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
            }
        }
        button("Check again", tag = "check") { check() }

        val failed = results.any { it.outcome == Outcome.FAILED || it.outcome == Outcome.UNKNOWN }
        if (bad.isNotEmpty() || failed) {
            heading("Still not working?")
            FixMyMktv.nextSteps(findings).forEach { small("•  $it") }
            button("Get help from ${SupportSession.HELPER_NAME}", tag = "help") { FamilySupport.open(this) }
        }
    }

    private fun autoSection() {
        heading("Automatic fixes")
        val on = FixMyMktvRunner.auto(this)
        button(if (on) "Fix problems automatically: On" else "Fix problems automatically: Off", tag = "auto") {
            FixMyMktvRunner.setAuto(this, !on)
            render()
        }
        small("When MKTV opens, it checks quietly, without asking your TV service anything just to look. At most once an hour, " +
            "if the TV guide or channel list is clearly broken, it downloads it again. It never touches what's playing or recording, " +
            "never deletes anything or changes your settings, and waits longer each time a fix didn't help.")
        val log = FixMyMktvRunner.autoLog(this)
        if (log.isNotEmpty()) {
            small("Recent automatic fixes:")
            log.take(5).forEach {
                small("•  ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it.atMs))}: ${it.repair.label} (${it.outcome.label})")
            }
        }
    }

    private fun statusColor(s: Status) = when (s) {
        Status.PROBLEM -> BAD
        Status.WARN -> WARN
        Status.UNKNOWN -> GREY
        Status.OK -> GOOD
    }

    private fun outcomeColor(o: Outcome) = when (o) {
        Outcome.SUCCEEDED -> GOOD
        Outcome.FAILED -> BAD
        Outcome.RUNNING, Outcome.QUEUED -> ACCENT
        Outcome.UNKNOWN -> WARN
    }

    // ── views (as Device Center) ─────────────────────────────────────────────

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
    private fun heading(t: String) = text(t, 19f, ACCENT, bold = true).apply { setPadding(0, dp(22), 0, dp(4)) }.also { column.addView(it, matchWrap()) }
    private fun body(t: String) = text(t, 18f, Color.WHITE).apply { setPadding(0, dp(6), 0, dp(6)) }.also { column.addView(it, matchWrap()) }
    private fun small(t: String) = text(t, 15f, MUTED).apply { setPadding(0, dp(4), 0, dp(4)) }.also { column.addView(it, matchWrap()) }

    private fun section() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = shape(CARD, null)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        column.addView(this, matchWrap().apply { topMargin = dp(12) })
    }

    private fun button(label: String, primary: Boolean = false, tag: String? = null, onClick: () -> Unit): Button =
        makeButton(label, primary, tag, onClick).also { column.addView(it, matchWrap().apply { topMargin = dp(10) }) }

    private fun makeButton(label: String, primary: Boolean = false, tag: String? = null, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 18f
        minHeight = dp(56)
        isFocusable = true
        this.tag = tag ?: "b:$label"
        background = focusable(if (primary) ACCENT_DARK else BUTTON)
        setTextColor(Color.WHITE)
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun focusFirst() {
        fun first(v: View): View? {
            if (v.isFocusable && v.visibility == View.VISIBLE && v.isEnabled) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) first(v.getChildAt(i))?.let { return it }
            return null
        }
        if (first(column)?.requestFocus() != true) column.post { first(column)?.requestFocus() }
    }

    companion object {
        private val BG = Color.parseColor("#0F1317")
        private val CARD = Color.parseColor("#1C232B")
        private val BUTTON = Color.parseColor("#2A333D")
        private val ACCENT = Color.parseColor("#8FC1FF")
        private val ACCENT_DARK = Color.parseColor("#2B5A8C")
        private val MUTED = Color.parseColor("#B4BEC8")
        private val GREY = Color.parseColor("#8A949E")
        private val WARN = Color.parseColor("#FFB547")
        private val GOOD = Color.parseColor("#6FD99A")
        private val BAD = Color.parseColor("#FF6B6B")
    }
}
