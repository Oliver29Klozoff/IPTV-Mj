package com.iptvapp.support

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.iptvapp.util.isLargeScreenDevice
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

/**
 * Family Support for the whole app: the one session this device is in (either side), the
 * questions the person being helped answers on whatever MKTV screen is in front, and the bar
 * at the top of every screen while help is on. Nothing here runs until a session starts, and
 * nothing survives the app closing: there is no way back in without a new code.
 */
object FamilySupport {
    /** Screens that show the session themselves (no bar, no pop-up questions). */
    interface ShowsSupport

    private val scope = MainScope()
    private val _session = MutableStateFlow<SupportSession?>(null)
    val session: StateFlow<SupportSession?> = _session.asStateFlow()

    private var installed = false
    @Volatile private var front: WeakReference<Activity>? = null
    private var dialog: AlertDialog? = null
    private var dialogKey: String? = null
    private var watchJob: Job? = null

    /** Tests: the screen Remote Control reads and presses. */
    @androidx.annotation.VisibleForTesting
    internal fun useFrontForTest(activity: Activity?) { front = activity?.let { WeakReference(it) } }

    @androidx.annotation.VisibleForTesting
    internal fun useSessionForTest(session: SupportSession?) { _session.value = session; heldBack = null }

    fun frontActivity(): Activity? = front?.get()?.takeUnless { it.isFinishing || it.isDestroyed }

    private var pairJob: kotlinx.coroutines.Job? = null
    private var appContext: android.content.Context? = null

    private fun install(app: Application) {
        appContext = app
        if (installed) return
        installed = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                front = WeakReference(activity)
                render()
            }
            override fun onActivityPaused(activity: Activity) {
                if (front?.get() === activity) {
                    front = null
                    dismissDialog()
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /** True while a session is starting or running, so a second one can't begin. */
    val busy: Boolean get() = _session.value?.isOver == false

    /** Get Help. The new session (possibly already Ended(FAILED)). */
    enum class CallResult { NONE, CALLED, FAILED }

    /** Whether the last Get Help called the trusted helpers, for the code page. */
    @Volatile var callResult = CallResult.NONE
        private set

    suspend fun getHelp(activity: Activity, callHelpers: Boolean = false, onlyInbox: String? = null): SupportSession {
        callResult = CallResult.NONE
        install(activity.application)
        front = WeakReference(activity)
        _session.value?.takeUnless { it.isOver }?.let { return it }
        val s = SupportSession.getHelp(FirestoreSupportStore(), scope, System::currentTimeMillis, AndroidSupportExecutor(activity))
        adopt(s)
        if (callHelpers) {
            val code = (s.state.value as? SupportState.ShowingCode)?.code
            callResult = if (code != null && TrustedHelpers.call(activity, code, onlyInbox)) CallResult.CALLED else CallResult.FAILED
        }
        return s
    }

    /** Help Someone. */
    /** Helper: the trusted device this session is with (Device Center), when known. */
    @Volatile var sessionInbox: String? = null
        private set

    suspend fun helpSomeone(activity: Activity, code: String, name: String, inbox: String? = null): SupportSession.Join {
        install(activity.application)
        front = WeakReference(activity)
        if (busy) return SupportSession.Join.USED
        val (s, join) = SupportSession.helpSomeone(FirestoreSupportStore(), scope, System::currentTimeMillis, code, name)
        if (s != null) { sessionInbox = inbox; adopt(s) }
        return join
    }

    /** Ends the session now, from anywhere (the bar's End button, the support screen). */
    fun endNow() {
        _session.value?.end()
    }

    /** The support screen saw the ending: forget the session. */
    fun clearEnded() {
        if (_session.value?.isOver == true) _session.value = null
        render()
    }

    private fun adopt(s: SupportSession) {
        // Only a helper session joined for a saved device is tied to it.
        if (s.role == SupportRole.RECIPIENT) sessionInbox = null
        _session.value = s
        pairJob?.cancel()
        pairJob = scope.launch {
            val secret = s.paired.first { it != null } ?: return@launch
            val app = appContext ?: return@launch
            val helper = s.role != SupportRole.RECIPIENT
            val label = if (helper) s.report.value?.device?.takeIf { it.isNotBlank() } ?: "Their MKTV" else SupportSession.HELPER_NAME
            TrustedHelpers.save(app, TrustedHelp.Pair(secret, label, helper, System.currentTimeMillis()))
        }
        watchJob?.cancel()
        watchJob = scope.launch {
            var reached = false
            var recorded = false
            kotlinx.coroutines.flow.combine(s.state, s.pendingAsk, s.notes, s.offline, s.peerQuiet, s.control, s.pendingPress) { it[0] as SupportState }.collect { st ->
                render()
                if (st is SupportState.Live || st is SupportState.Waiting) reached = true
                if (st is SupportState.Ended && reached && !recorded && s.role != SupportRole.RECIPIENT) {
                    recorded = true
                    appContext?.let { TrustedDevices.recordSession(it, s, st.reason, sessionInbox) }
                }
                if (st is SupportState.Ended) {
                    val a = frontActivity()
                    if (a != null && a !is ShowsSupport) Toast.makeText(a, st.reason.message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // ── on screen ────────────────────────────────────────────────────────────

    private fun render() {
        val activity = frontActivity()
        val s = _session.value
        if (activity == null) return
        renderBar(activity, s)
        if (activity is ShowsSupport || s == null || s.role != SupportRole.RECIPIENT || s.isOver) {
            dismissDialog()
            return
        }
        val st = s.state.value
        val ask = s.pendingAsk.value
        val note = s.notes.value.firstOrNull()
        when {
            st is SupportState.Asked -> showDialog(activity, "asked") {
                setTitle("${st.helperName} would like to help you fix MKTV.")
                setMessage(SupportCopy.allowQuestion(st.helperName, st.checkNumber))
                setPositiveButton("Allow Help") { _, _ -> s.allow() }
                setNeutralButton("Allow Help and Remote Control") { _, _ -> s.allow(withControl = true) }
                setNegativeButton("Decline") { _, _ -> s.decline() }
            }
            st is SupportState.Live && s.pendingPress.value != null -> {
                val press = s.pendingPress.value!!
                showDialog(activity, "press:${press.id}") {
                    setTitle("${st.peerName} wants to select \u201c${press.label}\u201d.")
                    setMessage("This could change or remove something, so only you can say yes.")
                    setPositiveButton("Yes, select it") { _, _ -> s.answerPress(press, true) }
                    setNegativeButton("No") { _, _ -> s.answerPress(press, false) }
                }
            }
            st is SupportState.Live && ask != null -> showDialog(activity, "ask:${ask.id}") {
                setTitle("${st.peerName} would like to:")
                setMessage("${ask.action.question}.\n\n${ask.action.detail}")
                setPositiveButton("Yes, do it") { _, _ -> s.answer(ask, true) }
                setNegativeButton("No thanks") { _, _ -> s.answer(ask, false) }
            }
            st is SupportState.Live && note != null -> showDialog(activity, "note:${s.notes.value.size}:$note") {
                setTitle("${st.peerName} says:")
                setMessage(note)
                setPositiveButton("OK") { _, _ -> s.dismissNote() }
            }
            else -> dismissDialog()
        }
    }

    private fun showDialog(activity: Activity, key: String, build: AlertDialog.Builder.() -> Unit) {
        if (dialogKey == key && dialog?.isShowing == true) return
        dismissDialog()
        dialogKey = key
        dialog = try {
            AlertDialog.Builder(activity).apply(build).setCancelable(false).show()
        } catch (_: Exception) {
            // Not an AppCompat screen, or it's going away: the next screen asks instead.
            dialogKey = null
            null
        }
    }

    private fun dismissDialog() {
        val d = dialog
        dialog = null
        dialogKey = null
        try { d?.setOnDismissListener(null); d?.dismiss() } catch (_: Exception) {}
    }

    private const val BAR_TAG = "family_support_bar"

    /** The bar at the top of the screen while help is on: who, and how to stop it. */
    private fun renderBar(activity: Activity, s: SupportSession?) {
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val old = content.findViewWithTag<View>(BAR_TAG)
        val st = s?.state?.value
        if (activity is ShowsSupport || st !is SupportState.Live || s.isOver) {
            if (old != null) content.removeView(old)
            return
        }
        val tv = activity.isLargeScreenDevice()
        val trouble = s.offline.value || s.peerQuiet.value
        val who = when {
            s.role == SupportRole.RECIPIENT && s.control.value -> "${st.peerName} can see and control MKTV"
            s.role == SupportRole.RECIPIENT -> "${st.peerName} is helping you"
            s.control.value -> "You're controlling their MKTV"
            else -> "You're helping someone"
        }
        val label = buildString {
            append("● ").append(who)
            if (trouble) append(" · connection lost, trying again")
            if (tv && s.role == SupportRole.RECIPIENT) append(" · hold BACK to end")
        }
        val bar = (old as? LinearLayout) ?: LinearLayout(activity).apply {
            tag = BAR_TAG
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val d = activity.resources.displayMetrics.density
            setPadding((14 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
            background = GradientDrawable().apply { cornerRadius = 22 * d; setColor(0xE6211A0B.toInt()); setStroke((1.5f * d).toInt(), 0xFFFFB547.toInt()) }
            elevation = 24 * d
            // Never takes the TV remote's focus: the screen under it works as normal.
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            addView(TextView(activity).apply { setTextColor(Color.WHITE); textSize = 14f })
            if (!tv) addView(android.widget.Button(activity).apply {
                text = "End Support"
                isAllCaps = false
                textSize = 14f
                setTextColor(Color.BLACK)
                background = GradientDrawable().apply { cornerRadius = 18 * d; setColor(0xFFFFB547.toInt()) }
                minHeight = 0; minWidth = 0
                setPadding((14 * d).toInt(), (6 * d).toInt(), (14 * d).toInt(), (6 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { marginStart = (10 * d).toInt() }
                setOnClickListener { endNow() }
            })
            if (!tv) setOnClickListener { activity.startActivity(Intent(activity, com.iptvapp.ui.support.FamilySupportActivity::class.java)) }
            content.addView(this, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = (10 * d).toInt() })
        }
        (bar.getChildAt(0) as TextView).text = label
        bar.contentDescription = label
        bar.bringToFront()
    }

    /**
     * The person's own remote: holding BACK ends help at once (a helper's keys are never held, so
     * they can't do this). True when the key was used.
     */
    private var heldBack: android.view.KeyEvent? = null
    private var holdFired = false
    /** When the held BACK arrived, by our own clock: car head units send keys stamped with time 0. */
    private var heldAtMs = 0L
    /** The clock BACK is timed with (tests move it by hand). */
    @Volatile internal var keyClock: () -> Long = { android.os.SystemClock.uptimeMillis() }

    private fun beingHelped(): Boolean {
        val s = _session.value ?: return false
        return s.role == SupportRole.RECIPIENT && s.state.value is SupportState.Live
    }

    /**
     * Every MKTV window's keys pass through here first (MktvActivity). While someone is helping,
     * BACK is held back until it's let go: holding it ends help, a short press then goes to the
     * screen as usual (down and up together), so no screen can act on it before a hold counts.
     */
    fun filterKey(event: android.view.KeyEvent, deliver: (android.view.KeyEvent) -> Boolean): Boolean {
        if (event.keyCode != android.view.KeyEvent.KEYCODE_BACK) return deliver(event)
        when (event.action) {
            android.view.KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    if (!beingHelped()) { heldBack = null; return deliver(event) }
                    heldBack = event
                    heldAtMs = keyClock()
                    holdFired = false
                    return true
                }
                if (heldBack == null) return deliver(event)
                if (!holdFired && (event.repeatCount >= HOLD_REPEATS || keyClock() - heldAtMs >= HOLD_MS)) {
                    holdFired = true
                    _session.value?.end()
                }
                return true
            }
            android.view.KeyEvent.ACTION_UP -> {
                val down = heldBack ?: return deliver(event)
                heldBack = null
                if (holdFired || event.isCanceled) return true
                // Some remotes send few or no repeats while held: the time it was held counts too,
                // measured here (the event's own times can't be trusted on every device).
                if (keyClock() - heldAtMs >= HOLD_MS) {
                    _session.value?.end()
                    return true
                }
                deliver(down)
                return deliver(event)
            }
        }
        return deliver(event)
    }

    private const val HOLD_REPEATS = 12
    private const val HOLD_MS = 1_500L

    /** Opens the Family Support screen. */
    fun open(context: Context) {
        context.startActivity(Intent(context, com.iptvapp.ui.support.FamilySupportActivity::class.java))
    }
}

/** Words shared by the pop-up and the support screen. */
object SupportCopy {
    fun allowQuestion(name: String, check: String) =
        "Only allow this if you know $name and you are talking to them right now.\n\n" +
            "Allow Help: $name sees how MKTV is working and can ask to fix things. Nothing changes unless you say yes. " +
            "They don't see your passwords, your TV service address or what you watch.\n\n" +
            "Allow Help and Remote Control: they can also move around MKTV for you and run fixes without asking you. " +
            "They see a picture of MKTV's screen, menus and channels included, with logins and passwords covered. " +
            "You can turn it off at any time.\n\n" +
            "Check number: $check. $name sees the same number."
}
