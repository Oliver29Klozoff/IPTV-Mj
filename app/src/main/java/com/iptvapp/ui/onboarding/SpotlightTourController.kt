package com.iptvapp.ui.onboarding

import android.app.Activity
import android.graphics.Rect
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.iptvapp.R

/**
 * Drives a sequence of [SpotlightStep]s over the real running Activity UI — dims everything
 * except a punched-out hole around each step's target view, with a caption card positioned
 * above or below the hole (whichever side has more room) and Next/Skip/Back controls.
 *
 * Unlike the old FeatureTourDialog (a static AlertDialog carousel with no connection to the
 * actual screen), this overlays the *real* activity so each step visibly points at the exact
 * button/tab/tile it's describing. A target that isn't there yet is waited for a moment; one that
 * still isn't is skipped when the step says so ([SpotlightStep.skipWhenMissing]), otherwise the
 * card is shown in the middle of the dimmed screen, so the tour never quietly ends early.
 */
data class SpotlightStep(
    val icon: String,
    val title: String,
    val desc: String,
    /** Returns the current on-screen target view, or null if not applicable/visible right now
     * (e.g. a view that's temporarily gone/0-sized). Null (always, for a step about something
     * not on Home) shows the card without a spotlight, unless [skipWhenMissing]. */
    val resolveTarget: (Activity) -> View? = { null },
    /** Runs once, only when this step is about to display, e.g. switching to the tab/section
     * that contains the target view so it's actually laid out and visible on screen. */
    val onBeforeShow: ((Activity) -> Unit)? = null,
    /** A step only about its target (a control some screens don't have): left out without it. */
    val skipWhenMissing: Boolean = false,
)

object SpotlightTourController {

    private const val TAG_TOUR = "mktv_spotlight_tour"
    /** How long a step waits for its target to be laid out (a tab just switched, a slow first frame). */
    private const val TARGET_TRIES = 6
    private const val TARGET_RETRY_MS = 120L

    /** Whether a tour is on screen. Screens that handle D-pad keys themselves let them through
     * to the tour's buttons while it is. */
    fun isShowing(activity: Activity): Boolean =
        activity.window?.decorView?.findViewWithTag<View>(TAG_TOUR) != null

    /** Closes the tour as Skip does (it counts as seen). For Back, which reaches the screen rather
     * than the tour's buttons in touch mode, where those buttons can't hold focus. */
    fun dismiss(activity: Activity): Boolean {
        val tour = activity.window?.decorView?.findViewWithTag<View>(TAG_TOUR) ?: return false
        return tour.findViewById<View>(R.id.btnTourSkip)?.performClick() ?: false
    }

    /** Starts [steps]; false (nothing started) when a tour is already up or there are no steps. */
    fun start(activity: Activity, steps: List<SpotlightStep>, onDone: (() -> Unit)? = null): Boolean {
        if (steps.isEmpty() || isShowing(activity) || activity.isFinishing) return false
        val root = activity.window.decorView as? ViewGroup ?: return false
        val contentRoot = root.findViewById<ViewGroup>(android.R.id.content) ?: root

        val overlay = SpotlightOverlayView(activity)
        val captionView = LayoutInflater.from(activity).inflate(R.layout.view_tour_caption, contentRoot, false)
        val container = FrameLayout(activity).apply {
            tag = TAG_TOUR
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            // Touches stop here: the screen underneath isn't used while the tour is up.
            isClickable = true
            addView(overlay, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(captionView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        contentRoot.addView(container)

        val tvIcon  = captionView.findViewById<TextView>(R.id.tvTourIcon)
        val tvTitle = captionView.findViewById<TextView>(R.id.tvTourTitle)
        val tvDesc  = captionView.findViewById<TextView>(R.id.tvTourDesc)
        val tvStep  = captionView.findViewById<TextView>(R.id.tvTourStep)
        val btnSkip = captionView.findViewById<android.widget.Button>(R.id.btnTourSkip)
        val btnBack = captionView.findViewById<android.widget.Button>(R.id.btnTourBack)
        val btnNext = captionView.findViewById<android.widget.Button>(R.id.btnTourNext)

        val density = activity.resources.displayMetrics.density
        val holePadding = 10 * density
        val holeRadius = 14 * density
        val captionMargin = 16 * density
        val edge = (16 * density).toInt()

        var index = -1
        var closed = false
        // Each request to show a step gets a number; a late callback for an older one does nothing.
        var request = 0
        val shown = ArrayList<Int>()

        fun finish() {
            if (closed) return
            closed = true
            request++
            container.handler?.removeCallbacksAndMessages(null)
            contentRoot.removeView(container)
            onDone?.invoke()
        }

        fun place(rect: Rect?) {
            captionView.post {
                if (closed) return@post
                val lp = captionView.layoutParams as FrameLayout.LayoutParams
                lp.gravity = Gravity.TOP or Gravity.START
                if (rect == null) {
                    lp.leftMargin = ((contentRoot.width - captionView.width) / 2).coerceAtLeast(edge)
                    lp.topMargin = ((contentRoot.height - captionView.height) / 2).coerceAtLeast(edge)
                } else {
                    val spaceBelow = contentRoot.height - (rect.bottom + holePadding)
                    val spaceAbove = rect.top - holePadding
                    lp.topMargin = if (spaceBelow >= captionView.height + captionMargin || spaceBelow >= spaceAbove) {
                        (rect.bottom + holePadding + captionMargin).toInt()
                    } else {
                        (rect.top - holePadding - captionMargin - captionView.height).toInt()
                    }
                    val maxLeft = contentRoot.width - captionView.width - edge
                    lp.leftMargin = ((rect.left + rect.right) / 2 - captionView.width / 2).coerceIn(edge, maxLeft.coerceAtLeast(edge))
                    lp.topMargin = lp.topMargin.coerceIn(edge, (contentRoot.height - captionView.height - edge).coerceAtLeast(edge))
                }
                captionView.layoutParams = lp
                btnNext.requestFocus() // no-op in touch mode
            }
        }

        fun display(i: Int, target: View?) {
            index = i
            if (shown.lastOrNull() != i) shown += i
            if (target != null) {
                val rect = Rect()
                target.getGlobalVisibleRect(rect)
                val contentOffset = IntArray(2).also { contentRoot.getLocationOnScreen(it) }
                rect.offset(-contentOffset[0], -contentOffset[1])
                overlay.moveHoleTo(rect, holePadding, holeRadius)
                place(rect)
            } else {
                overlay.clearHole()
                place(null)
            }
            val step = steps[i]
            tvIcon.text = step.icon
            tvTitle.text = step.title
            tvDesc.text = step.desc
            tvStep.text = if (steps.size > 1) "${i + 1} of ${steps.size}" else ""
            btnNext.text = if (i == steps.lastIndex) "Done" else "Next"
            btnBack.visibility = if (shown.size > 1) View.VISIBLE else View.GONE
        }

        fun showStep(i: Int, forward: Boolean = true) {
            if (closed) return
            if (i < 0) return
            if (i >= steps.size) { finish(); return }
            val step = steps[i]
            val mine = ++request
            step.onBeforeShow?.invoke(activity)
            fun attempt(n: Int) {
                if (closed || mine != request) return
                val target = step.resolveTarget(activity)?.takeIf { it.isShown && it.width > 0 && it.height > 0 }
                when {
                    target != null -> display(i, target)
                    n + 1 < TARGET_TRIES -> container.postDelayed({ attempt(n + 1) }, TARGET_RETRY_MS)
                    step.skipWhenMissing && (forward || i > 0) -> showStep(if (forward) i + 1 else i - 1, forward)
                    // Nothing left to point at: the card on its own, never a tour that just vanishes.
                    else -> display(i, null)
                }
            }
            // Target views resolved after onBeforeShow's section switch may not be laid out
            // until the next frame — post() to give layout a pass before measuring bounds.
            container.post { attempt(0) }
        }

        btnNext.setOnClickListener { showStep(index + 1) }
        btnBack.setOnClickListener {
            if (shown.size > 1) {
                shown.removeAt(shown.lastIndex)
                showStep(shown.removeAt(shown.lastIndex), forward = false)
            }
        }
        btnSkip.setOnClickListener { finish() }
        container.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            // The screen went away (closed, recreated): nothing of the tour is left waiting.
            override fun onViewDetachedFromWindow(v: View) {
                closed = true
                request++
                v.handler?.removeCallbacksAndMessages(null)
            }
        })

        // A remote has no touch: focus stayed on the screen underneath, so on a TV the tour's
        // buttons couldn't be reached and D-pad presses moved around behind it. Keep the D-pad
        // inside the caption while it is up (Skip, Back and Next, nothing else).
        listOf(btnSkip, btnBack, btnNext).forEach { b -> b.nextFocusUpId = b.id; b.nextFocusDownId = b.id }
        btnSkip.nextFocusLeftId = btnSkip.id
        btnSkip.nextFocusRightId = btnBack.id
        btnBack.nextFocusLeftId = btnSkip.id
        btnBack.nextFocusRightId = btnNext.id
        btnNext.nextFocusLeftId = btnBack.id
        btnNext.nextFocusRightId = btnNext.id
        // Back closes the tour, as Skip does, rather than acting on the screen underneath.
        listOf(btnSkip, btnBack, btnNext).forEach { b ->
            b.setOnKeyListener { _, keyCode, event ->
                if (keyCode != KeyEvent.KEYCODE_BACK) return@setOnKeyListener false
                if (event.action == KeyEvent.ACTION_UP) finish()
                true
            }
        }

        showStep(0)
        return true
    }
}
