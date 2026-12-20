package com.iptvapp.ui.support

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.iptvapp.screensaver.ScreensaverGate
import com.iptvapp.support.DeviceHealth
import com.iptvapp.support.DeviceHealth.Level
import com.iptvapp.support.DeviceHealth.VersionStatus
import com.iptvapp.support.FamilySupport
import com.iptvapp.support.SupportSession
import com.iptvapp.support.TrustedDevices
import com.iptvapp.support.TrustedHelp
import com.iptvapp.support.TrustedHelpers
import com.iptvapp.util.isLargeScreenDevice
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Device Center (v8.48): the devices this phone helps, at a glance. Health comes only from
 * summaries each device chose to share; every report shows its age, and anything old is grey,
 * never shown as live. Requests, tips and update suggestions are just messages: the person
 * still says yes on their own screen, and help itself is the ordinary Family Support session.
 */
class DeviceCenterActivity : com.iptvapp.ui.MktvActivity(), com.iptvapp.screensaver.ScreensaverGate.Never {
    private lateinit var scroll: ScrollView
    private lateinit var column: LinearLayout
    private val isTv by lazy { isLargeScreenDevice() }

    private var page = "list"
    private var device: String? = null
    private var query = ""
    private var sort = DeviceHealth.Sort.HEALTH
    private var show = DeviceHealth.Show.ALL
    private var group: String? = null
    private var compact = false
    private var refreshing = false
    private var requestNote: String? = null
    private var answerJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scroll = ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true }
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
        compact = getSharedPreferences("device_center_ui", MODE_PRIVATE).getBoolean("compact", false)
        intent.getStringExtra(TrustedDevices.EXTRA_DEVICE)?.let { open(it) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when (page) {
                    "list" -> finish()
                    "tip" -> { page = "details"; render() }
                    else -> { page = "list"; device = null; render() }
                }
            }
        })
        render()
        refresh(TrustedDevices.OPEN_REFRESH_MS)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(TrustedDevices.EXTRA_DEVICE)?.let { open(it); render() }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun open(inbox: String) {
        if (TrustedHelpers.helped(this).any { it.inbox == inbox }) { device = inbox; page = "details" }
    }

    private fun refresh(minGapMs: Long) {
        if (refreshing) return
        refreshing = true
        lifecycleScope.launch {
            TrustedDevices.latestVersion(this@DeviceCenterActivity)
            TrustedDevices.refresh(this@DeviceCenterActivity, minGapMs)
            refreshing = false
            render()
        }
    }

    // ── pages ────────────────────────────────────────────────────────────────

    private fun render() {
        val keepFocus = currentFocus?.tag
        column.removeAllViews()
        if (ScreensaverGate.isCar(this)) {
            title("Device Center")
            body("Device Center isn't available on a car device. Open it on your phone, tablet or TV.")
            button("Back") { finish() }
            return
        }
        val pair = device?.let { d -> TrustedHelpers.helped(this).firstOrNull { it.inbox == d } }
        when {
            page == "details" && pair != null -> details(pair)
            page == "tip" && pair != null -> tipPage(pair)
            page == "history" -> historyPage(pair)
            page == "alerts" -> alertsPage()
            else -> { page = "list"; listPage() }
        }
        // A remote always has somewhere to start (touch screens ignore this).
        val kept = keepFocus?.let { column.findViewWithTag<View>(it) }
        if (kept != null) kept.requestFocus() else focusFirst()
    }

    private fun listPage() {
        title("Device Center")
        val all = TrustedDevices.rows(this)
        if (all.isEmpty()) {
            body("No trusted devices yet. When you help someone, choose Save as trusted device during the session and their device appears here.")
            button("Back to Family Support") { finish() }
            return
        }
        val c = DeviceHealth.counts(all)
        tiles(listOf(
            Triple("Total devices", c.total.toString(), MUTED),
            Triple("Healthy", c.healthy.toString(), GOOD),
            Triple("Needs attention", c.attention.toString(), if (c.attention > 0) WARN else MUTED),
            Triple("Updates available", c.updates.toString(), if (c.updates > 0) WARN else MUTED),
            Triple("Help requests", c.pendingHelp.toString(), if (c.pendingHelp > 0) BAD else MUTED),
        ))
        val last = TrustedDevices.lastRefresh(this)
        small(when {
            refreshing -> "Checking for new reports…"
            last <= 0L -> "Not checked yet."
            else -> "Checked ${DeviceHealth.ago(last, System.currentTimeMillis())}. Each device's own report age is shown on its card."
        })
        TrustedDevices.refreshProblem(this)?.let { small(it).setTextColor(WARN) }

        val search = EditText(this).apply {
            setText(query); hint = "Search devices"; setSingleLine(); textSize = 18f
            setTextColor(Color.WHITE); setHintTextColor(MUTED); tag = "search"
            background = shape(CARD, null)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { v, _, _ -> query = v.text.toString(); render(); true }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) {
                    if (!isTv) { query = e?.toString().orEmpty(); column.post { renderListOnly() } }
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            })
        }
        column.addView(search, matchWrap().apply { topMargin = dp(12) })

        val groups = all.map { it.pair.group }.filter { it.isNotBlank() }.distinct().sorted()
        chips(listOf(
            chip("Sort: ${sort.label}", "sort") { sort = DeviceHealth.Sort.entries[(sort.ordinal + 1) % DeviceHealth.Sort.entries.size]; render() },
            chip(show.label, "show") { show = DeviceHealth.Show.entries[(show.ordinal + 1) % DeviceHealth.Show.entries.size]; render() },
            chip("Group: ${group ?: "All"}", "group") {
                val opts = listOf<String?>(null) + groups
                group = opts[(opts.indexOf(group) + 1) % opts.size]; render()
            },
            chip(if (compact) "Layout: List" else "Layout: Cards", "layout") {
                compact = !compact
                getSharedPreferences("device_center_ui", MODE_PRIVATE).edit().putBoolean("compact", compact).apply()
                render()
            },
            chip(if (refreshing) "Refreshing…" else "Refresh", "refresh") { refresh(30_000L); render() },
        ))
        listHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(listHolder, matchWrap())
        renderListOnly()

        heading("More")
        button("Notifications", tag = "alerts") { page = "alerts"; render() }
        button("Support history", tag = "history") { device = null; page = "history"; render() }
        button("Back to Family Support", tag = "back") { finish() }
    }

    private var listHolder: LinearLayout? = null

    private fun renderListOnly() {
        val holder = listHolder ?: return
        holder.removeAllViews()
        val rows = DeviceHealth.arrange(TrustedDevices.rows(this), query, show, group, sort)
        if (rows.isEmpty()) {
            holder.addView(text("No devices match.", 17f, MUTED), matchWrap().apply { topMargin = dp(14) })
            return
        }
        val now = System.currentTimeMillis()
        rows.forEach { r -> holder.addView(if (compact) compactRow(r, now) else card(r, now), matchWrap().apply { topMargin = dp(10) }) }
    }

    private fun levelColor(l: Level) = when (l) { Level.GREEN -> GOOD; Level.AMBER -> WARN; Level.RED -> BAD; Level.GRAY -> GREY }

    private fun statusLine(r: DeviceHealth.Row, now: Long): String = when {
        r.a.reportAtMs <= 0L -> r.a.headline
        r.a.sharing == false -> "Sharing turned off ${DeviceHealth.ago(r.a.reportAtMs, now)}"
        else -> "Report ${DeviceHealth.ago(r.a.reportAtMs, now)}"
    }

    private fun card(r: DeviceHealth.Row, now: Long): View = focusBox("dev:${r.pair.inbox}") { open(r.pair.inbox); requestNote = null; render() }.apply {
        val top = LinearLayout(this@DeviceCenterActivity).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(text((if (r.pair.favorite) "★ " else "") + r.pair.label, 21f, Color.WHITE, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(pill(r.a.level))
        addView(top, matchWrap())
        val meta = listOf(r.pair.deviceType, r.pair.model, r.pair.group).filter { it.isNotBlank() }.joinToString(" · ")
        if (meta.isNotEmpty()) addView(text(meta, 15f, MUTED), matchWrap())
        val v = r.a.version
        val versionText = (if (r.pair.versionCode > 0) "MKTV ${versionName(r)}" else "MKTV version unknown") +
            if (v != VersionStatus.UNKNOWN) " · ${v.label}" else ""
        addView(text(versionText, 16f, if (v == VersionStatus.UPDATE_AVAILABLE || v == VersionStatus.UNSUPPORTED) WARN else Color.WHITE), matchWrap())
        val stale = r.a.sharing == true && r.a.level == Level.GRAY
        if (r.a.sharing == true) addView(text(r.a.headline, 16f, levelColor(r.a.level)), matchWrap())
        // A stale card's headline already gives the report's age.
        if (!stale) addView(text(statusLine(r, now), 15f, MUTED), matchWrap())
        if (r.pendingHelpAtMs > 0L) addView(text("Asked for help ${DeviceHealth.ago(r.pendingHelpAtMs, now)}", 16f, BAD, bold = true), matchWrap())
        if (r.inSession) addView(text("In a support session now", 16f, GOOD, bold = true), matchWrap())
    }

    private fun compactRow(r: DeviceHealth.Row, now: Long): View = focusBox("dev:${r.pair.inbox}") { open(r.pair.inbox); requestNote = null; render() }.apply {
        setPadding(dp(16), dp(10), dp(16), dp(10))
        val line = LinearLayout(this@DeviceCenterActivity).apply { gravity = Gravity.CENTER_VERTICAL }
        line.addView(text("●", 18f, levelColor(r.a.level)), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) })
        line.addView(text((if (r.pair.favorite) "★ " else "") + r.pair.label, 18f, Color.WHITE, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val right = when {
            r.pendingHelpAtMs > 0L -> "Asked for help"
            r.inSession -> "In session"
            else -> r.a.level.label
        }
        line.addView(text(right, 15f, if (r.pendingHelpAtMs > 0L) BAD else levelColor(r.a.level)))
        addView(line, matchWrap())
        addView(text(statusLine(r, now), 14f, MUTED), matchWrap())
    }

    private fun versionName(r: DeviceHealth.Row): String {
        val s = TrustedDevices.cached(this, r.pair.inbox)
        return s?.versionName?.takeIf { it.isNotBlank() && s.versionCode == r.pair.versionCode } ?: "build ${r.pair.versionCode}"
    }

    private fun details(p: TrustedHelp.Pair) {
        val now = System.currentTimeMillis()
        val s = TrustedDevices.cached(this, p.inbox)
        val r = TrustedDevices.rows(this).firstOrNull { it.pair.inbox == p.inbox } ?: return
        title((if (p.favorite) "★ " else "") + p.label)
        column.addView(LinearLayout(this).apply { addView(pill(r.a.level)) }, matchWrap())
        body(when {
            s == null -> "No health report. Health sharing is off on this device, it runs MKTV 8.47 or older, or it hasn't reported yet. " +
                "They can turn it on in Family Support under Your trusted helpers."
            !s.sharing -> "They turned health sharing off ${DeviceHealth.ago(s.sentAtMs, now)}. Nothing newer is shared."
            r.a.level == Level.GRAY -> "Last report ${DeviceHealth.ago(s.sentAtMs, now)} (${fmt(s.sentAtMs)}). The device may be off or asleep; " +
                "this is how it was then, not now."
            else -> "Report from ${DeviceHealth.ago(s.sentAtMs, now)} (${fmt(s.sentAtMs)}). This is what the device saw then."
        })
        if (r.pendingHelpAtMs > 0L) body("They asked for help ${DeviceHealth.ago(r.pendingHelpAtMs, now)}.").setTextColor(BAD)
        if (r.inSession) body("You're helping this device now.").setTextColor(GOOD)

        if (r.a.problems.isNotEmpty()) {
            heading(if (r.a.level == Level.GRAY) "Problems at the last report" else "Problems")
            r.a.problems.sortedByDescending { it.red }.forEach { pr ->
                small("${if (pr.red) "●" else "○"} ${pr.text}").setTextColor(if (pr.red) BAD else WARN)
            }
        }

        heading("Device")
        val latest = TrustedDevices.cachedLatest(this)
        row("Type", p.deviceType.ifBlank { "unknown" })
        row("Model", p.model.ifBlank { "unknown" })
        row("MKTV", if (p.versionCode > 0) "${versionName(r)} · ${r.a.version.label}" else "unknown",
            warn = r.a.version == VersionStatus.UPDATE_AVAILABLE || r.a.version == VersionStatus.UNSUPPORTED)
        if (latest > 0) row("Latest MKTV", TrustedDevices.cachedLatestName(this).ifBlank { "build $latest" })
        s?.report?.let { rep ->
            heading("At the last report")
            rep.lines(s.sentAtMs) { fmt(it) }.filter { it.label != "MKTV" && it.label != "Device" }.forEach { row(it.label, it.value, it.warn) }
        }

        heading("Help")
        requestNote?.let { body(it).setTextColor(ACCENT) }
        val waiting = TrustedDevices.outstandingRequest(this, p.inbox) > 0L
        button(if (waiting) "Request sent: waiting for them" else "Request Support Session", primary = true, tag = "request") {
            if (FamilySupport.busy) { toast("Finish the help you're giving now first."); return@button }
            // One request at a time: a second would make their answer to the first one go unseen.
            if (TrustedDevices.outstandingRequest(this, p.inbox) > 0L && TrustedDevices.requestAnswer(this, p.inbox) == null) {
                toast("Your request is still waiting for them (up to 15 minutes)."); return@button
            }
            lifecycleScope.launch {
                requestNote = if (TrustedDevices.requestSupport(this@DeviceCenterActivity, p)) {
                    watchAnswer(p)
                    "Request sent. Their MKTV asks them \u201cYour MKTV rep would like to help you\u201d the next time it's open. " +
                        "When they allow it, you're connected here."
                } else "That didn't send. Check your connection and try again."
                render()
            }
        }
        button("Send Troubleshooting Suggestion", tag = "tip") { page = "tip"; render() }
        button("Send Update Suggestion", tag = "update") {
            lifecycleScope.launch {
                val ok = TrustedDevices.suggestUpdate(this@DeviceCenterActivity, p)
                toast(if (ok) "Sent. They'll see it the next time MKTV is open." else "That didn't send. Try again.")
            }
        }
        button("View Support History", tag = "hist") { page = "history"; render() }

        heading("Organize")
        button("Rename", tag = "rename") { renameDialog(p) }
        button("Group: ${p.group.ifBlank { "None" }}", tag = "grp") { groupDialog(p) }
        button(if (p.favorite) "Remove from favorites" else "Add to favorites", tag = "fav") {
            TrustedHelpers.update(this, p.secret) { it.copy(favorite = !it.favorite) }; render()
        }
        button("Remove device", danger = true, tag = "remove") {
            AlertDialog.Builder(this)
                .setTitle("Remove ${p.label}?")
                .setMessage("You won't hear when it asks for help, and you won't see its health. To help it again, connect with a code and save it again.")
                .setPositiveButton("Remove") { _, _ -> TrustedHelpers.remove(this, p.secret); device = null; page = "list"; render() }
                .setNegativeButton("Cancel", null)
                .show()
        }
        button("Back to all devices", tag = "back") { page = "list"; device = null; render() }
    }

    /** While a request waits, checks for the answer every 20 seconds (at most 15 minutes). */
    private fun watchAnswer(p: TrustedHelp.Pair) {
        answerJob?.cancel()
        answerJob = lifecycleScope.launch {
            while (TrustedDevices.outstandingRequest(this@DeviceCenterActivity, p.inbox) > 0L) {
                delay(20_000L)
                TrustedDevices.checkAnswer(this@DeviceCenterActivity, p)
                when (TrustedDevices.requestAnswer(this@DeviceCenterActivity, p.inbox)) {
                    "declined" -> { requestNote = "They couldn't take it now: they chose Not Now, or they're already being helped."; render(); return@launch }
                    "accepted" -> { requestNote = "They allowed help. Connecting as soon as their MKTV calls you…"; render() }
                }
            }
        }
    }

    private fun tipPage(p: TrustedHelp.Pair) {
        title("Suggestion for ${p.label}")
        body("They see it as a message on their MKTV the next time it's open. Nothing changes on their device.")
        DeviceHealth.TIPS.forEachIndexed { i, t -> button(t, tag = "tip$i") { sendTip(p, t) } }
        val field = EditText(this).apply {
            hint = "Or write your own (up to ${DeviceHealth.MAX_TIP} characters)"; textSize = 18f
            setTextColor(Color.WHITE); setHintTextColor(MUTED); background = shape(CARD, null)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            filters = arrayOf(android.text.InputFilter.LengthFilter(DeviceHealth.MAX_TIP))
        }
        column.addView(field, matchWrap().apply { topMargin = dp(14) })
        button("Send my message", primary = true, tag = "send") { sendTip(p, field.text.toString()) }
        button("Back", tag = "back") { page = "details"; render() }
    }

    private fun sendTip(p: TrustedHelp.Pair, text: String) {
        if (text.isBlank()) { toast("Write a message first."); return }
        lifecycleScope.launch {
            val ok = TrustedDevices.sendTip(this@DeviceCenterActivity, p, text)
            toast(if (ok) "Sent. They'll see it the next time MKTV is open." else "That didn't send. Try again.")
            if (ok) { page = "details"; render() }
        }
    }

    private fun historyPage(p: TrustedHelp.Pair?) {
        title(if (p != null) "Support history: ${p.label}" else "Support history")
        small("Kept only on this phone: the device, date, kind of problem, fixes they approved, how it ended and your notes. " +
            "No screen pictures, logs, logins or what they watch.")
        val list = TrustedDevices.history(this).filter { p == null || (if (it.inbox.isNotEmpty()) it.inbox == p.inbox else it.device == p.label) }
        if (list.isEmpty()) body("No sessions yet.")
        list.forEach { h ->
            val box = section()
            val name = TrustedHelpers.helped(this).firstOrNull { it.inbox == h.inbox && h.inbox.isNotEmpty() }?.label ?: h.device
            box.addView(text("$name · ${fmt(h.atMs)}", 18f, Color.WHITE, bold = true), matchWrap())
            box.addView(text(h.category, 16f, ACCENT), matchWrap())
            if (h.actions.isNotEmpty()) box.addView(text("Fixes: " + h.actions.joinToString("; "), 15f, MUTED), matchWrap())
            box.addView(text("Outcome: ${h.outcome}", 15f, MUTED), matchWrap())
            if (h.note.isNotBlank()) box.addView(text("Note: ${h.note}", 15f, Color.WHITE), matchWrap())
            box.addView(makeButton(if (h.note.isBlank()) "Add note" else "Edit note", tag = "note:${h.id}") { noteDialog(h) }, buttonParams())
            box.addView(makeButton("Delete", danger = true, tag = "del:${h.id}") { TrustedDevices.deleteHistory(this, h.id); render() }, buttonParams())
        }
        if (list.isNotEmpty() && p == null) {
            button("Delete all history", danger = true, tag = "delall") {
                AlertDialog.Builder(this).setTitle("Delete all support history?")
                    .setPositiveButton("Delete all") { _, _ -> TrustedDevices.clearHistory(this); render() }
                    .setNegativeButton("Cancel", null).show()
            }
        }
        button("Back", tag = "back") { page = if (p != null) "details" else "list"; render() }
    }

    private fun alertsPage() {
        title("Notifications")
        val prefs = TrustedDevices.alertPrefs(this)
        val help = TrustedDevices.helpAlerts(this)
        button(if (help) "A trusted device needs help: On" else "A trusted device needs help: Off", tag = "a:help") {
            TrustedDevices.setHelpAlerts(this, !help); render()
        }
        listOf(
            DeviceHealth.Kind.PLAYBACK to "Repeated playback problems",
            DeviceHealth.Kind.PROVIDER to "TV provider failing",
            DeviceHealth.Kind.GUIDE to "Persistent guide problems",
            DeviceHealth.Kind.STORAGE to "Critically low storage",
            DeviceHealth.Kind.VERSION to "Running an older MKTV version",
        ).forEach { (k, label) ->
            val on = k in prefs.kinds
            button("$label: ${if (on) "On" else "Off"}", tag = "a:${k.name}") {
                TrustedDevices.setAlertPrefs(this, prefs.copy(kinds = if (on) prefs.kinds - k else prefs.kinds + k)); render()
            }
        }
        button(if (prefs.problemsOnly) "Tell me about: problems only" else "Tell me about: problems and warnings", tag = "a:sev") {
            TrustedDevices.setAlertPrefs(this, prefs.copy(problemsOnly = !prefs.problemsOnly)); render()
        }
        val quiet = listOf(-1 to 7, 22 to 7, 23 to 7, 21 to 8, 0 to 6)
        val qi = quiet.indexOfFirst { it.first == prefs.quietStart && (it.first < 0 || it.second == prefs.quietEnd) }.coerceAtLeast(0)
        val (qs, qe) = quiet[qi]
        button(if (qs < 0) "Quiet hours: Off" else "Quiet hours: %02d:00 to %02d:00".format(qs, qe), tag = "a:quiet") {
            val (ns, ne) = quiet[(qi + 1) % quiet.size]
            TrustedDevices.setAlertPrefs(this, prefs.copy(quietStart = ns, quietEnd = ne)); render()
        }
        small("Each problem is told once, and again only if it clears and comes back or gets worse. A device that's off or asleep " +
            "is never reported as a fault. Quiet hours hold health alerts back; help requests still come through. Health is checked " +
            "about every two hours, from the reports devices chose to share.")
        button("Back", tag = "back") { page = "list"; render() }
    }

    private fun renameDialog(p: TrustedHelp.Pair) {
        val f = EditText(this).apply { setText(p.label); setSingleLine(); filters = arrayOf(android.text.InputFilter.LengthFilter(40)) }
        AlertDialog.Builder(this).setTitle("Rename").setView(f)
            .setPositiveButton("Save") { _, _ -> TrustedHelpers.rename(this, p.secret, f.text.toString()); render() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun groupDialog(p: TrustedHelp.Pair) {
        val existing = TrustedHelpers.helped(this).map { it.group }.filter { it.isNotBlank() }
        val names = (listOf("My House", "Dad's House", "Family", "Friends") + existing).distinct()
        val options = listOf("No group") + names + "New group…"
        AlertDialog.Builder(this).setTitle("Group for ${p.label}")
            .setItems(options.toTypedArray()) { _, i ->
                when (i) {
                    0 -> { TrustedHelpers.update(this, p.secret) { it.copy(group = "") }; render() }
                    options.size - 1 -> {
                        val f = EditText(this).apply { setSingleLine(); filters = arrayOf(android.text.InputFilter.LengthFilter(30)) }
                        AlertDialog.Builder(this).setTitle("New group").setView(f)
                            .setPositiveButton("Save") { _, _ ->
                                val g = com.iptvapp.support.SupportText.clean(f.text.toString(), 30)
                                TrustedHelpers.update(this, p.secret) { it.copy(group = g) }; render()
                            }
                            .setNegativeButton("Cancel", null).show()
                    }
                    else -> { TrustedHelpers.update(this, p.secret) { it.copy(group = options[i]) }; render() }
                }
            }.show()
    }

    private fun noteDialog(h: DeviceHealth.HistoryEntry) {
        val f = EditText(this).apply { setText(h.note); filters = arrayOf(android.text.InputFilter.LengthFilter(300)) }
        AlertDialog.Builder(this).setTitle("Note").setView(f)
            .setPositiveButton("Save") { _, _ -> TrustedDevices.setNote(this, h.id, f.text.toString()); render() }
            .setNegativeButton("Cancel", null).show()
    }

    // ── views ────────────────────────────────────────────────────────────────

    private fun fmt(t: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(t))
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    private fun buttonParams() = matchWrap().apply { topMargin = dp(10) }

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

    private fun row(label: String, value: String, warn: Boolean = false) {
        val l = LinearLayout(this).apply { setPadding(0, dp(3), 0, dp(3)) }
        l.addView(text(label, 16f, MUTED), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        l.addView(text(value, 16f, if (warn) WARN else Color.WHITE).apply { gravity = Gravity.END },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f))
        column.addView(l, matchWrap())
    }

    private fun section() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = shape(CARD, null)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        column.addView(this, matchWrap().apply { topMargin = dp(12) })
    }

    /** A status word with its colour dot: the colour is never the only signal. */
    private fun pill(l: Level) = TextView(this).apply {
        text = "●  ${l.label}"
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(levelColor(l))
        background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(PILL) }
        setPadding(dp(12), dp(5), dp(12), dp(5))
    }

    private fun tiles(items: List<Triple<String, String, Int>>) {
        val perRow = if (resources.displayMetrics.widthPixels / resources.displayMetrics.density >= 700) items.size else 3
        items.chunked(perRow).forEach { chunk ->
            val line = LinearLayout(this)
            chunk.forEachIndexed { i, (label, value, color) ->
                val t = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = shape(CARD, null)
                    minimumHeight = dp(96)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    addView(text(value, 28f, color, bold = true).apply { fontFeatureSettings = "tnum" })
                    addView(text(label, 13f, MUTED))
                }
                line.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(8) })
            }
            repeat(perRow - chunk.size) { line.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f).apply { marginStart = dp(8) }) }
            column.addView(line, matchWrap().apply { topMargin = dp(10) })
        }
    }

    private fun chip(label: String, tag: String, onClick: () -> Unit) = makeButton(label, tag = "chip:$tag", onClick = onClick).apply {
        textSize = 16f; minHeight = dp(48); setPadding(dp(16), 0, dp(16), 0)
    }

    private fun chips(list: List<Button>) {
        val row = LinearLayout(this)
        list.forEachIndexed { i, b -> row.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (i > 0) marginStart = dp(8) }) }
        column.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, matchWrap().apply { topMargin = dp(12) })
    }

    private fun focusBox(tag: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        isFocusable = true; isClickable = true
        this.tag = tag
        background = focusable(CARD)
        setPadding(dp(18), dp(14), dp(18), dp(14))
        setOnClickListener { onClick() }
    }

    private fun button(label: String, primary: Boolean = false, danger: Boolean = false, tag: String? = null, onClick: () -> Unit): Button =
        makeButton(label, primary, danger, tag, onClick).also { column.addView(it, buttonParams()) }

    private fun makeButton(label: String, primary: Boolean = false, danger: Boolean = false, tag: String? = null, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 18f
        minHeight = dp(56)
        isFocusable = true
        this.tag = tag ?: "b:$label"
        background = focusable(when { danger -> DANGER; primary -> ACCENT_DARK; else -> CARD })
        setTextColor(Color.WHITE)
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun focusFirst() {
        fun first(v: View): View? {
            if (v.isFocusable && v.visibility == View.VISIBLE && v.isEnabled && v !is EditText) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) first(v.getChildAt(i))?.let { return it }
            return null
        }
        if (first(column)?.requestFocus() != true) column.post { first(column)?.requestFocus() }
    }

    companion object {
        private val BG = Color.parseColor("#0F1317")
        private val CARD = Color.parseColor("#1C232B")
        private val PILL = Color.parseColor("#11171D")
        private val ACCENT = Color.parseColor("#8FC1FF")
        private val ACCENT_DARK = Color.parseColor("#2B5A8C")
        private val DANGER = Color.parseColor("#8C2B2B")
        private val MUTED = Color.parseColor("#B4BEC8")
        private val GREY = Color.parseColor("#8A949E")
        private val WARN = Color.parseColor("#FFB547")
        private val GOOD = Color.parseColor("#6FD99A")
        private val BAD = Color.parseColor("#FF6B6B")
    }
}
