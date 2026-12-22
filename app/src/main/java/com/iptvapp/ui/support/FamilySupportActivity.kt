package com.iptvapp.ui.support

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.iptvapp.support.EndReason
import com.iptvapp.support.FamilySupport
import com.iptvapp.support.SupportAction
import com.iptvapp.support.SupportCopy
import com.iptvapp.support.SupportCrypto
import com.iptvapp.support.SupportKey
import com.iptvapp.support.SupportRole
import com.iptvapp.support.SupportSession
import com.iptvapp.support.SupportState
import com.iptvapp.support.TrustedDevices
import com.iptvapp.support.TrustedHelp
import com.iptvapp.support.TrustedHelpers
import com.iptvapp.util.isLargeScreenDevice
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Family Support: Get Help (make a code, allow a helper, see what they ask) and Help Someone
 * (enter a code, see the other MKTV's health, ask for fixes). Large buttons and plain words, all
 * reachable with a TV remote. The session itself lives in [FamilySupport], so leaving this
 * screen doesn't end it; the bar on every other screen shows it's on.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FamilySupportActivity : com.iptvapp.ui.MktvActivity(), FamilySupport.ShowsSupport, com.iptvapp.screensaver.ScreensaverGate.Never {

    private lateinit var column: LinearLayout
    private lateinit var scroll: ScrollView
    private var page = ""
    private var tickJob: Job? = null
    private var connecting = false
    private val isTv by lazy { isLargeScreenDevice() }

    // Live views updated in place, so the remote's focus and typed text survive updates.
    private var countdown: TextView? = null
    private var statusLine: TextView? = null
    private var reportBox: LinearLayout? = null
    private var logBox: LinearLayout? = null
    private var askBox: LinearLayout? = null
    private var actionButtons = listOf<Button>()
    /** "Ask them to" / "Fixes" and the line under it: Remote Control on means fixes run at once. */
    private var askHeading: TextView? = null
    private var askHint: TextView? = null
    private var controlBox: LinearLayout? = null
    private var controlKey: String? = null
    private var screenBox: LinearLayout? = null
    private var screenKey: String? = null
    private var formError: TextView? = null
    private var codeField: EditText? = null
    private var askKey: String? = null
    private var lastCode = ""

    private val scanLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val raw = result.data?.getStringExtra(com.iptvapp.ui.player.CastQrScanActivity.EXTRA_CODE) ?: return@registerForActivityResult
        val code = SupportCrypto.normalizeCode(raw)
        if (code == null) formError?.text = "That QR code isn't an MKTV support code."
        else codeField?.setText(SupportCrypto.formatCode(code))
    }
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scanLauncher.launch(Intent(this, com.iptvapp.ui.player.CastQrScanActivity::class.java))
        else formError?.text = "MKTV needs the camera to scan. You can type the numbers instead."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scroll = ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
        }
        val frame = FrameLayout(this)
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(28), dp(24), dp(32))
        }
        frame.addView(column, FrameLayout.LayoutParams(
            minOf(resources.displayMetrics.widthPixels, dp(760)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        scroll.addView(frame)
        setContentView(scroll)
        // Android 15 draws under the status and navigation bars: keep the page clear of them.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        lifecycleScope.launch {
            FamilySupport.session.flatMapLatest { s ->
                if (s == null) flowOf(Unit)
                else combine(s.state, s.pendingAsk, s.notes, s.report, s.log, s.awaiting, s.offline, s.peerQuiet,
                    s.control, s.screen, s.pendingPress, s.picture, s.paired) { Unit }
            }.collectLatest { render() }
        }
        tickJob = lifecycleScope.launch {
            while (true) { updateClock(); delay(1000) }
        }
        joinFromCall(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        joinFromCall(intent)
    }

    /** The helper tapped a "needs help" notification: connect with the code it carried. */
    private fun joinFromCall(intent: Intent?) {
        intent?.getStringExtra(EXTRA_CALL_HELPER)?.let { only ->
            intent.removeExtra(EXTRA_CALL_HELPER)
            if (!FamilySupport.busy) startGetHelp(call = true, onlyInbox = only)
            return
        }
        val code = intent?.getStringExtra(TrustedHelpers.EXTRA_JOIN_CODE) ?: return
        val device = intent.getStringExtra(TrustedHelpers.EXTRA_JOIN_DEVICE) ?: "Their MKTV"
        val inbox = intent.getStringExtra(TrustedHelpers.EXTRA_JOIN_INBOX)
        intent.removeExtra(TrustedHelpers.EXTRA_JOIN_CODE)
        if (FamilySupport.busy || connecting) {
            Toast.makeText(this, "Finish the help you're giving now, then try again.", Toast.LENGTH_LONG).show()
            return
        }
        connecting = true
        render()
        lifecycleScope.launch {
            val join = FamilySupport.helpSomeone(this@FamilySupportActivity, code, SupportSession.HELPER_NAME, inbox)
            connecting = false
            if (join != SupportSession.Join.OK) showForm("Couldn't connect to $device: ${join.message}")
            else { inbox?.let { TrustedDevices.clearPending(this@FamilySupportActivity, it) }; render() }
        }
    }

    // ── pages ────────────────────────────────────────────────────────────────

    private fun render() {
        val s = FamilySupport.session.value
        val st = s?.state?.value
        val wanted = when {
            connecting -> "connecting"
            s == null -> if (page.startsWith("form")) page else "home"
            st is SupportState.Ended -> "ended"
            else -> "${s.role}:${st!!::class.simpleName}"
        }
        if (wanted != page) {
            page = wanted
            column.removeAllViews()
            clearRefs()
            when {
                wanted == "home" -> homePage()
                wanted == "form" -> helperForm()
                wanted == "connecting" -> message("Connecting…", "Checking the code.")
                wanted == "ended" -> endedPage((st as SupportState.Ended).reason)
                st is SupportState.Starting -> message("Making your code…", "This takes a few seconds.")
                st is SupportState.ShowingCode -> codePage(st)
                st is SupportState.Asked -> askedPage(s, st)
                st is SupportState.Waiting -> waitingPage(st)
                st is SupportState.Live && s.role == SupportRole.RECIPIENT -> recipientLive(s, st)
                st is SupportState.Live -> helperLive(s, st)
            }
            focusFirst()
        }
        if (s != null && !s.isOver) refreshLive(s)
    }

    /** The picture of their screen. A tap on it selects what's under the finger, like the list does. */
    private fun picture(box: LinearLayout, s: SupportSession, pic: com.iptvapp.support.SupportPicture, sc: com.iptvapp.support.SupportScreen) {
        val bmp = android.graphics.BitmapFactory.decodeByteArray(pic.jpeg, 0, pic.jpeg.size) ?: return
        val img = android.widget.ImageView(this).apply {
            setImageBitmap(bmp)
            adjustViewBounds = true
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            contentDescription = "Picture of their MKTV screen. Tap something on it to select it."
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.BLACK); setStroke(dp(1), MUTED) }
            setPadding(dp(1), dp(1), dp(1), dp(1))
            setOnTouchListener { v, e ->
                if (e.action == android.view.MotionEvent.ACTION_UP) {
                    // Where the finger is on the picture itself, whatever its size on this screen.
                    val inverse = android.graphics.Matrix()
                    (v as android.widget.ImageView).imageMatrix.invert(inverse)
                    val pt = floatArrayOf(e.x - v.paddingLeft, e.y - v.paddingTop)
                    inverse.mapPoints(pt)
                    val fx = pt[0] / bmp.width
                    val fy = pt[1] / bmp.height
                    val why = if (fx in 0f..1f && fy in 0f..1f) s.tapAt(fx, fy) else null
                    if (why != null) android.widget.Toast.makeText(this@FamilySupportActivity, why, android.widget.Toast.LENGTH_SHORT).show()
                    v.performClick()
                }
                true
            }
        }
        box.addView(img, matchWrap().apply { topMargin = dp(8) })
        boxText(box, if (pic.screenId == sc.id) "Tap the picture to select something, or use the keys above. Video is never shown."
            else "Their screen is changing…", 14f, false)
    }

    private fun clearRefs() {
        countdown = null; statusLine = null; reportBox = null; logBox = null; askBox = null
        actionButtons = emptyList(); askHeading = null; askHint = null; formError = null; codeField = null; askKey = null
        controlBox = null; controlKey = null; screenBox = null; screenKey = null
    }

    private fun homePage() {
        title("Family Support")
        body("Get help with MKTV from someone you trust, or help someone else. It works over the internet, so you don't need to be in the same house.")
        bigButton("Fix My MKTV", "Check what's wrong and fix it yourself, in a minute.") {
            startActivity(Intent(this, FixMyMktvActivity::class.java))
        }
        if (TrustedHelpers.helped(this).isNotEmpty()) {
            bigButton("Device Center", "See how the devices you help are doing, and offer help.") {
                startActivity(Intent(this, DeviceCenterActivity::class.java))
            }
        }
        val helpers = TrustedHelpers.helpers(this)
        if (helpers.isNotEmpty()) {
            bigButton("Get help from ${SupportSession.HELPER_NAME}", "Sends them a request. No code to read out.") { startGetHelp(call = true) }
        }
        bigButton("Get Help", "Get a code to read to the person helping you.") { startGetHelp() }
        bigButton("Help Someone", "Type in the code they read to you.") {
            showForm(null)
        }
        small("Your helper can see how MKTV is working and ask to fix things. Nothing happens unless you say yes, and you can end it at any time. " +
            "They never see your passwords, your TV service address or what you watch. Help ends by itself after an hour.")
        trustedLists()
    }

    /** Saved trusted helpers, and the devices this one helps, each with Remove. */
    private fun trustedLists() {
        val helpers = TrustedHelpers.helpers(this)
        val helped = TrustedHelpers.helped(this)
        val queued = TrustedDevices.queued(this)
        if (queued.isNotEmpty()) {
            heading("Messages from ${SupportSession.HELPER_NAME}")
            queued.forEach { small(it) }
            button("Clear messages") { TrustedDevices.clearQueued(this); page = ""; render() }
        }
        if (helpers.isNotEmpty()) {
            heading("Your trusted helpers")
            helpers.forEach { p ->
                button(if (p.shareHealth) "Share device health with ${p.label}: On" else "Share device health with ${p.label}: Off") {
                    TrustedDevices.setSharing(this, p.secret, !p.shareHealth)
                    page = ""; render()
                }
                button("Remove ${p.label}") { confirmRemove(p, "${p.label} won't be called when you press Get help, and gets no more health reports. You can still read them a code.") }
            }
            small("Device health sharing sends ${SupportSession.HELPER_NAME} a short, locked summary now and then: MKTV version, whether the guide, channels and " +
                "playback are working, and free storage. Never your channels, what you watch, your provider address, logins or passwords. Off until you turn it on.")
        }
        if (helped.isNotEmpty()) {
            heading("Devices you help")
            small("When one of these asks for help, this device shows a notification. Tap it to connect; they still choose Allow Help.")
            helped.forEach { p ->
                button("Remove ${p.label}") { confirmRemove(p, "You won't hear when ${p.label} asks for help.") }
            }
            val on = TrustedHelpers.listening(this)
            button(if (on) "Instant alerts when MKTV is closed: On" else "Instant alerts when MKTV is closed: Off") {
                TrustedHelpers.setListening(this, !on)
                page = ""; render()
            }
            small(if (on) "Requests show within seconds even when MKTV is closed. While this is on, Android requires a " +
                "\u201cListening for help requests\u201d notification. Turn it off to remove it."
                else "Off (quiet, no notification while nobody needs help): requests show within seconds while MKTV is open on this device. " +
                    "When it's closed, this device checks about every 15 minutes, and Android can wait longer, so a request may arrive " +
                    "as missed. Tap a missed request to ask them to connect again.")
        }
    }

    private fun confirmRemove(p: TrustedHelp.Pair, text: String) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Remove ${p.label}?")
            .setMessage(text)
            .setPositiveButton("Remove") { _, _ -> TrustedHelpers.remove(this, p.secret); page = ""; render() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startGetHelp(call: Boolean = false, onlyInbox: String? = null) {
        if (FamilySupport.busy) return
        lifecycleScope.launch {
            val s = FamilySupport.getHelp(this@FamilySupportActivity, callHelpers = call, onlyInbox = onlyInbox)
            if (s.isOver) render() else if (call) { page = ""; render() }
        }
        if (call) message("Calling ${SupportSession.HELPER_NAME}…", "This takes a few seconds.")
        else message("Making your code…", "This takes a few seconds.")
    }

    private fun codePage(st: SupportState.ShowingCode) {
        title("Get Help")
        when (FamilySupport.callResult) {
            FamilySupport.CallResult.CALLED -> body("Your request was sent to ${SupportSession.HELPER_NAME}. If MKTV is open on their device they see it " +
                "within seconds; otherwise it can take 15 minutes or more. When they connect, MKTV asks you whether to let them help. " +
                "If they don't answer, phone them and read them this number:").setTextColor(GOOD)
            FamilySupport.CallResult.FAILED -> body("Couldn't reach ${SupportSession.HELPER_NAME}. Read this number to them instead:").setTextColor(WARN)
            FamilySupport.CallResult.NONE -> body("Read this number to the person helping you:")
        }
        column.addView(TextView(this).apply {
            text = SupportCrypto.formatCode(st.code)
            textSize = if (isTv) 56f else 44f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.WHITE)
            letterSpacing = 0.06f
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
            contentDescription = st.code.toCharArray().joinToString(" ")
        }, matchWrap())
        val qrPx = dp(if (isTv) 200 else 180)
        column.addView(ImageView(this).apply {
            setImageBitmap(com.iptvapp.ui.QrCodeDialog.bitmap(SupportCrypto.qrText(st.code), qrPx))
            contentDescription = "QR code with your support code"
        }, LinearLayout.LayoutParams(qrPx, qrPx).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(4) })
        small("Or, if they are with you, they can scan this with MKTV's Help Someone.").gravity = Gravity.CENTER
        countdown = small("").apply { gravity = Gravity.CENTER }
        statusLine = small("")
        body("When they type it in, MKTV asks you whether to let them help.")
        button("Cancel", danger = false) { FamilySupport.endNow() }
    }

    private fun askedPage(s: SupportSession, st: SupportState.Asked) {
        title("${st.helperName} would like to help you fix MKTV.")
        body(SupportCopy.allowQuestion(st.helperName, st.checkNumber))
        button("Allow Help", primary = true) { s.allow() }
        button("Allow Help and Remote Control", primary = true) { s.allow(withControl = true) }
        small("With Remote Control they see only MKTV, never your other apps or the video itself. Logging out, deleting and " +
            "MKTV's pop-up questions still ask you first.")
        button("Decline", danger = true) { s.decline() }
        countdown = small("")
    }

    private fun recipientLive(s: SupportSession, st: SupportState.Live) {
        title("${st.peerName} is helping you.")
        countdown = body("")
        statusLine = small("")
        askBox = section()
        controlBox = section()
        small("You can keep using MKTV. A bar at the top of the screen shows while help is on.")
        if (isTv) small("To stop at any time, hold BACK on your remote, or come back here: Settings → Devices & Family → Family Support.")
        // Car boxes and some phones have no Back key on screen: this leaves the page, help stays on.
        button("Back to MKTV (help stays on)", primary = true) { backToMktv() }
        button("End Support", danger = true) { s.end() }
    }

    /** Leaves this screen without ending help; opens MKTV's home when this was the only screen. */
    private fun backToMktv() {
        if (isTaskRoot) packageManager.getLaunchIntentForPackage(packageName)?.let {
            startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }

    private fun waitingPage(st: SupportState.Waiting) {
        title("Waiting for them to allow help…")
        body("MKTV is asking them on their screen now.")
        column.addView(TextView(this).apply {
            text = "Check number: ${st.checkNumber}"
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ACCENT)
            setPadding(0, dp(12), 0, dp(4))
        })
        small("Ask them to check they see the same number. If they don't, end this and ask for a new code.")
        statusLine = small("")
        button("Cancel", danger = false) { FamilySupport.endNow() }
    }

    private fun helperLive(s: SupportSession, st: SupportState.Live) {
        title("You're helping them")
        countdown = small("")
        statusLine = small("")
        heading("Their MKTV")
        reportBox = section()
        button("Refresh info") { s.requestReport() }
        heading("Remote control")
        controlBox = section()
        screenBox = section()
        askHeading = heading("Ask them to")
        askHint = small("They see each request on their screen and choose yes or no.")
        actionButtons = SupportAction.entries.map { action -> button(action.button) { s.ask(action) } }
        heading("Send them a message")
        val note = EditText(this).apply {
            hint = "For example: press the Home button, then Settings"
            setTextColor(Color.WHITE)
            setHintTextColor(MUTED)
            textSize = 18f
            filters = arrayOf(InputFilter.LengthFilter(com.iptvapp.support.SupportMessage.MAX_NOTE))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        column.addView(note, matchWrap())
        val sendNote = {
            if (s.note(note.text.toString())) note.setText("")
        }
        note.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { sendNote(); true } else false }
        button("Send message") { sendNote() }
        heading("What happened")
        logBox = section()
        button("End Support", danger = true) { s.end() }
    }

    private fun showForm(error: String?) {
        page = "form"
        column.removeAllViews(); clearRefs()
        helperForm()
        if (error != null) formError?.text = error
        focusFirst()
    }

    private fun helperForm() {
        title("Help Someone")
        body("Ask the person you're helping to open MKTV, go to Settings → Devices & Family → Family Support and choose Get Help. They will read you a 9-number code.")
        val code = field("Their code", lastCode, InputType.TYPE_CLASS_NUMBER, 11)
        codeField = code
        formError = small("").apply { setTextColor(WARN) }
        button("Connect", primary = true) {
            if (SupportCrypto.normalizeCode(code.text.toString()) == null) {
                formError?.text = SupportSession.Join.BAD_CODE.message; return@button
            }
            lastCode = code.text.toString()
            connecting = true
            render()
            lifecycleScope.launch {
                val join = FamilySupport.helpSomeone(this@FamilySupportActivity, code.text.toString(), SupportSession.HELPER_NAME)
                connecting = false
                if (join != SupportSession.Join.OK) showForm(join.message) else { lastCode = ""; render() }
            }
        }
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) && !isTv) {
            button("Scan their QR code") {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                    scanLauncher.launch(Intent(this, com.iptvapp.ui.player.CastQrScanActivity::class.java))
                else cameraPermission.launch(Manifest.permission.CAMERA)
            }
        }
        button("Back") { page = ""; render() }
    }

    private fun endedPage(reason: EndReason) {
        title(if (reason == EndReason.YOU_ENDED || reason == EndReason.OTHER_ENDED) "Support has ended" else "Not connected")
        body(reason.message)
        button("Done", primary = true) { FamilySupport.clearEnded(); page = ""; render() }
    }

    private fun message(head: String, text: String) {
        column.removeAllViews(); clearRefs()
        title(head)
        body(text)
    }

    // ── live updates ─────────────────────────────────────────────────────────

    private var askedNotifications = false

    private fun refreshLive(s: SupportSession) {
        if (s.role != SupportRole.RECIPIENT && s.paired.value != null && !askedNotifications) {
            askedNotifications = true
            TrustedHelpers.askForNotifications(this)
        }
        statusLine?.text = when {
            s.offline.value -> "Connection lost. Trying again…"
            s.peerQuiet.value -> "Their device hasn't answered for a while. It may be off or offline."
            else -> ""
        }
        statusLine?.setTextColor(WARN)
        askBox?.let { box ->
            val st = s.state.value as? SupportState.Live
            val ask = s.pendingAsk.value
            val note = s.notes.value.firstOrNull()
            val press = s.pendingPress.value
            val key = "${ask?.id}|${s.notes.value.size}|$note|${st?.peerName}|${press?.id}"
            if (key == askKey) return@let
            askKey = key
            box.removeAllViews()
            if (st != null && press != null) {
                boxText(box, "${st.peerName} wants to select \u201c${press.label}\u201d.", 20f, true)
                boxText(box, "This could change or remove something, so only you can say yes.", 16f, false)
                box.addView(makeButton("Yes, select it", primary = true) { s.answerPress(press, true) }, buttonParams())
                box.addView(makeButton("No") { s.answerPress(press, false) }, buttonParams())
                box.getChildAt(2).requestFocus()
            } else if (st != null && ask != null) {
                boxText(box, "${st.peerName} would like to: ${ask.action.question}.", 20f, true)
                boxText(box, ask.action.detail, 16f, false)
                box.addView(makeButton("Yes, do it", primary = true) { s.answer(ask, true) }, buttonParams())
                box.addView(makeButton("No thanks") { s.answer(ask, false) }, buttonParams())
                box.getChildAt(2).requestFocus()
            } else if (st != null && note != null) {
                boxText(box, "${st.peerName} says:", 16f, false)
                boxText(box, note, 20f, true)
                box.addView(makeButton("OK", primary = true) { s.dismissNote() }, buttonParams())
                box.getChildAt(2).requestFocus()
            } else {
                boxText(box, "Nothing to answer right now. When ${st?.peerName ?: "they"} asks to fix something, it shows here.", 16f, false)
            }
        }
        reportBox?.let { box ->
            box.removeAllViews()
            val r = s.report.value
            if (r == null) boxText(box, "Waiting for their MKTV to send its details…", 16f, false)
            else {
                val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                r.lines(System.currentTimeMillis()) { fmt.format(Date(it)) }.forEach { line ->
                    box.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, dp(4), 0, dp(4))
                        addView(TextView(context).apply { text = line.label; textSize = 16f; setTextColor(MUTED) },
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        addView(TextView(context).apply {
                            text = (if (line.warn) "⚠ " else "") + line.value
                            textSize = 16f
                            setTextColor(if (line.warn) WARN else Color.WHITE)
                            gravity = Gravity.END
                        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f))
                    })
                }
            }
        }
        controlBox?.let { box ->
            val on = s.control.value
            val key = "${s.role}|$on"
            if (key == controlKey) return@let
            controlKey = key
            box.removeAllViews()
            val peer = (s.state.value as? SupportState.Live)?.peerName ?: "They"
            if (s.role == SupportRole.RECIPIENT) {
                if (on) {
                    boxText(box, "Remote control is on: $peer can see MKTV's screen and move around it for you.", 18f, true)
                    boxText(box, "Their fixes happen without asking you. Only MKTV is shown, never your other apps. Text boxes, logins " +
                        "and passwords stay covered, and logging out, deleting and MKTV's pop-up questions ask you first.", 16f, false)
                    box.addView(makeButton("Turn off remote control", danger = true) { s.setControl(false) }, buttonParams())
                } else {
                    boxText(box, "Remote control is off. $peer can only ask you to do things.", 16f, false)
                    box.addView(makeButton("Let $peer control MKTV") { s.setControl(true) }, buttonParams())
                }
            } else if (on) {
                boxText(box, "Their MKTV follows these keys, and every fix under \u201cFixes\u201d runs straight away. " +
                    "Typing, logins, logging out, deleting and pop-up questions stay with them.", 16f, false)
                fun row(vararg keys: com.iptvapp.support.SupportKey?) = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    keys.forEach { k ->
                        val v: View = if (k == null) View(context) else makeButton(k.label) { s.key(k) }.apply { minHeight = dp(52) }
                        addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = dp(4); marginEnd = dp(4); topMargin = dp(6)
                        })
                    }
                    box.addView(this, matchWrap())
                }
                row(SupportKey.BACK, SupportKey.UP, SupportKey.MENU)
                row(SupportKey.LEFT, SupportKey.OK, SupportKey.RIGHT)
                row(SupportKey.CH_DOWN, SupportKey.DOWN, SupportKey.CH_UP)
                row(SupportKey.PLAY_PAUSE)
                row(SupportKey.D1, SupportKey.D2, SupportKey.D3, SupportKey.D4, SupportKey.D5)
                row(SupportKey.D6, SupportKey.D7, SupportKey.D8, SupportKey.D9, SupportKey.D0)
                box.addView(makeButton("Stop remote control") { s.stopControl() }, buttonParams())
            } else {
                boxText(box, "Remote control is off. Ask for it below, or ask them to choose \u201cLet you control MKTV\u201d.", 16f, false)
            }
        }
        screenBox?.let { box ->
            val sc = if (s.control.value) s.screen.value else null
            val pic = if (sc != null && sc.lock == null) s.picture.value else null
            val key = "${sc?.id ?: -1}|${pic?.seq ?: 0}"
            if (key == screenKey) return@let
            screenKey = key
            box.removeAllViews()
            box.visibility = if (s.control.value) View.VISIBLE else View.GONE
            if (sc == null) { boxText(box, "Waiting for their screen…", 16f, false); return@let }
            boxText(box, "Their screen: ${sc.name}", 18f, true)
            if (sc.lock != null) { boxText(box, sc.lock, 16f, false).setTextColor(WARN); return@let }
            pic?.let { picture(box, s, it, sc) }
            if (sc.items.isEmpty()) boxText(box, "Nothing to select on this screen. Try the arrow keys or Back.", 16f, false)
            else if (pic != null) boxText(box, "Or pick from the list:", 14f, false)
            sc.items.forEachIndexed { i, item ->
                box.addView(makeButton((if (item.focused) "▶ " else "    ") + item.label) { s.tap(i) }.apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    textSize = 16f
                    minHeight = dp(44)
                    if (item.focused) setTextColor(ACCENT)
                }, matchWrap().apply { topMargin = dp(4) })
            }
        }
        val waiting = s.awaiting.value.isNotEmpty()
        askHeading?.text = if (s.control.value) "Fixes" else "Ask them to"
        askHint?.text = if (s.control.value) "Remote control is on, so these run on their MKTV straight away."
            else "They see each request on their screen and choose yes or no."
        actionButtons.forEachIndexed { i, b ->
            val off = waiting || (SupportAction.entries[i] == SupportAction.REMOTE_CONTROL && s.control.value) ||
                (SupportAction.entries[i] == SupportAction.REMEMBER_HELPER && s.paired.value != null)
            b.isEnabled = !off; b.alpha = if (off) 0.45f else 1f
        }
        logBox?.let { box ->
            box.removeAllViews()
            val entries = s.log.value
            if (entries.isEmpty()) boxText(box, "Nothing yet.", 16f, false)
            val fmt = DateFormat.getTimeInstance(DateFormat.SHORT)
            entries.asReversed().take(20).forEach { e ->
                boxText(box, "${fmt.format(Date(e.atMs))}  ${e.text}", 16f, false).setTextColor(
                    when (e.ok) { true -> GOOD; false -> WARN; null -> Color.WHITE })
            }
        }
    }

    private fun updateClock() {
        val st = FamilySupport.session.value?.state?.value ?: return
        val now = System.currentTimeMillis()
        countdown?.text = when (st) {
            is SupportState.ShowingCode -> "This code works for ${minutesLeft(st.expiresAtMs, now)}."
            is SupportState.Asked -> "Please answer within ${minutesLeft(st.expiresAtMs, now)}."
            is SupportState.Live -> "Help ends by itself at ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(st.endsAtMs))}" +
                " (${minutesLeft(st.endsAtMs, now)} left). Check number ${st.checkNumber}."
            else -> ""
        }
    }

    private fun minutesLeft(at: Long, now: Long): String {
        val m = ((at - now + 59_999) / 60_000).coerceAtLeast(0)
        return if (m <= 1) "less than a minute" else "$m minutes"
    }

    // ── building blocks ──────────────────────────────────────────────────────

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    private fun buttonParams() = matchWrap().apply { topMargin = dp(10) }

    private fun title(t: String) = TextView(this).apply {
        text = t; textSize = if (isTv) 32f else 28f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
        setPadding(0, 0, 0, dp(10))
        column.addView(this, matchWrap())
    }

    private fun heading(t: String) = TextView(this).apply {
        text = t; textSize = 20f; typeface = Typeface.DEFAULT_BOLD; setTextColor(ACCENT)
        setPadding(0, dp(22), 0, dp(6))
        column.addView(this, matchWrap())
    }

    private fun body(t: String) = TextView(this).apply {
        text = t; textSize = 20f; setTextColor(Color.WHITE); setLineSpacing(0f, 1.2f)
        setPadding(0, dp(6), 0, dp(6))
        column.addView(this, matchWrap())
    }

    private fun small(t: String) = TextView(this).apply {
        text = t; textSize = 16f; setTextColor(MUTED); setLineSpacing(0f, 1.2f)
        setPadding(0, dp(6), 0, dp(6))
        column.addView(this, matchWrap())
    }

    private fun section() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(CARD) }
        column.addView(this, matchWrap().apply { topMargin = dp(8); bottomMargin = dp(4) })
    }

    private fun boxText(box: LinearLayout, t: String, size: Float, bold: Boolean) = TextView(this).apply {
        text = t; textSize = size; setTextColor(Color.WHITE); setLineSpacing(0f, 1.15f)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(3), 0, dp(3))
        box.addView(this, matchWrap())
    }

    private fun field(label: String, value: String, type: Int, max: Int): EditText {
        small(label).setTextColor(Color.WHITE)
        return EditText(this).apply {
            setText(value)
            inputType = type
            textSize = 22f
            setTextColor(Color.WHITE)
            filters = arrayOf(InputFilter.LengthFilter(max))
            backgroundTintList = ColorStateList.valueOf(ACCENT)
            column.addView(this, matchWrap())
        }
    }

    private fun bigButton(label: String, sub: String, onClick: () -> Unit) {
        val b = makeButton("$label\n$sub", primary = true, onClick = onClick).apply {
            textSize = if (isTv) 24f else 22f
            minHeight = dp(96)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(16), dp(22), dp(16))
            val span = android.text.SpannableString("$label\n$sub")
            span.setSpan(android.text.style.RelativeSizeSpan(0.68f), label.length + 1, span.length, 0)
            span.setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, label.length, 0)
            text = span
        }
        column.addView(b, matchWrap().apply { topMargin = dp(16) })
    }

    private fun button(label: String, primary: Boolean = false, danger: Boolean = false, onClick: () -> Unit): Button =
        makeButton(label, primary, danger, onClick).also { column.addView(it, buttonParams()) }

    private fun makeButton(label: String, primary: Boolean = false, danger: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 19f
        minHeight = dp(60)
        isFocusable = true
        val fill = when { danger -> DANGER; primary -> ACCENT_DARK; else -> CARD }
        fun shape(stroke: Int?) = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat(); setColor(fill)
            if (stroke != null) setStroke(dp(3), stroke)
        }
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(Color.WHITE))
            addState(intArrayOf(android.R.attr.state_pressed), shape(ACCENT))
            addState(intArrayOf(), shape(null))
        }
        setTextColor(Color.WHITE)
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun focusFirst() {
        scroll.scrollTo(0, 0)
        if (!isTv) return
        column.post {
            fun first(v: View): View? {
                if (v.isFocusable && v.visibility == View.VISIBLE && v.isEnabled) return v
                if (v is ViewGroup) for (i in 0 until v.childCount) first(v.getChildAt(i))?.let { return it }
                return null
            }
            first(column)?.requestFocus()
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    companion object {
        /** The person allowed a Device Center request: call that helper (its call inbox) straight away. */
        const val EXTRA_CALL_HELPER = "support_call_helper"
        private val BG = Color.parseColor("#0F1317")
        private val CARD = Color.parseColor("#1C232B")
        private val ACCENT = Color.parseColor("#8FC1FF")
        private val ACCENT_DARK = Color.parseColor("#2B5A8C")
        private val DANGER = Color.parseColor("#8C2B2B")
        private val MUTED = Color.parseColor("#B4BEC8")
        private val WARN = Color.parseColor("#FFB547")
        private val GOOD = Color.parseColor("#6FD99A")
    }
}
