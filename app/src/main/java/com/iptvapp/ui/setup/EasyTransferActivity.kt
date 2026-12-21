package com.iptvapp.ui.setup

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.text.format.DateUtils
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.iptvapp.data.setup.ImportMode
import com.iptvapp.data.setup.Resolution
import com.iptvapp.data.setup.RestorePoint
import com.iptvapp.data.setup.SetupApplier
import com.iptvapp.data.setup.SetupBridge
import com.iptvapp.data.setup.SetupCodec
import com.iptvapp.data.setup.SetupInbox
import com.iptvapp.data.setup.SetupKind
import com.iptvapp.data.setup.SetupLink
import com.iptvapp.data.setup.SetupPackage
import com.iptvapp.data.setup.SetupPlan
import com.iptvapp.data.setup.SetupPlanner
import com.iptvapp.data.setup.SetupPresets
import com.iptvapp.data.setup.SetupRejected
import com.iptvapp.data.setup.SetupSection
import com.iptvapp.data.setup.TargetInfo
import com.iptvapp.data.setup.narrow
import com.iptvapp.handoff.Handoff
import com.iptvapp.handoff.Peer
import com.iptvapp.util.isLargeScreenDevice
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Settings → Devices → Easy Transfer & Setup Profiles. Copy this MKTV to another device (a paired
 * one on the same Wi-Fi, or a setup file), keep reusable Setup Profiles for someone else, preview
 * and bring in a setup, and undo one. Nothing is changed until the person here says yes on the
 * preview, and every import keeps a restore point first. Provider logins never travel.
 */
@AndroidEntryPoint
class EasyTransferActivity : com.iptvapp.ui.MktvActivity() {

    @Inject lateinit var bridge: SetupBridge

    private lateinit var column: LinearLayout
    private val isTv by lazy { isLargeScreenDevice() }

    private sealed class Screen {
        object Home : Screen()
        object CopyPick : Screen()
        data class Sending(val to: String) : Screen()
        object Profiles : Screen()
        data class Profile(val id: String) : Screen()
        object Preview : Screen()
        data class Result(val outcome: SetupApplier.Outcome) : Screen()
        object Restore : Screen()
    }

    private var screen: Screen = Screen.Home
    private val history = ArrayList<Screen>()
    private var busy = false
    private var job: Job? = null
    private var focusTag: String? = null

    // Copy this device: what's chosen.
    private val chosen = LinkedHashSet(SetupSection.entries.filter { !it.personalOnly })
    private var sendLines: List<String> = emptyList()

    // The setup being previewed.
    private class Incoming(val pkg: SetupPackage, val origin: String, val inboxTx: String?, val pairSecret: String?)
    private var incoming: Incoming? = null
    private var target: TargetInfo? = null
    private var resolution: Resolution? = null
    private var current: Map<String, Any?> = emptyMap()
    private var plan: SetupPlan? = null
    private val modes = HashMap<SetupSection, ImportMode>()

    /** A setup chosen to save as a file (written when the file is picked). */
    private var toSave: SetupPackage? = null

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { readFile(it) } }
    private val createFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val p = toSave
        toSave = null
        if (uri != null && p != null) writeFile(uri, p)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true }
        val frame = FrameLayout(this)
        column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(20), dp(22), dp(32)) }
        frame.addView(column, FrameLayout.LayoutParams(columnWidth(), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        scroll.addView(frame)
        setContentView(scroll)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (busy) return
                if (history.isEmpty()) finish() else { screen = history.removeAt(history.lastIndex); render() }
            }
        })
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val tx = intent?.getStringExtra(EXTRA_INBOX)
        intent?.removeExtra(EXTRA_INBOX)
        if (tx != null) {
            val e = SetupLink.inbox(this).get(tx)
            if (e != null && e.state == SetupInbox.State.WAITING) { openInbox(e); return }
        }
        render()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        column.layoutParams = FrameLayout.LayoutParams(columnWidth(), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL)
        render()
    }

    override fun onDestroy() {
        job?.cancel()
        super.onDestroy()
    }

    private fun go(next: Screen) {
        history += screen
        screen = next
        focusTag = null
        render()
    }

    // ── Drawing ─────────────────────────────────────────────────────────────────

    private fun render() {
        val keep = focusTag ?: (currentFocus?.tag as? String)
        column.removeAllViews()
        when (val s = screen) {
            Screen.Home -> home()
            Screen.CopyPick -> copyPick()
            is Screen.Sending -> sending(s)
            Screen.Profiles -> profiles()
            is Screen.Profile -> profile(s.id)
            Screen.Preview -> preview()
            is Screen.Result -> result(s.outcome)
            Screen.Restore -> restorePoints()
        }
        // D-pad: the same control keeps focus after a redraw, else the first button.
        val again: View? = keep?.let { column.findViewWithTag<View?>(it) }
        val first: View? = again ?: (0 until column.childCount).map { column.getChildAt(it) }.firstOrNull { it is Button && it.isEnabled }
        if (isTv) first?.requestFocus()
        focusTag = null
    }

    private fun home() {
        title("Easy Transfer")
        small("Copy your MKTV to another device, or give someone a ready-made setup. Your TV provider login, passwords and keys are never copied, and every import can be undone.")
        bridge.restoreStore.interrupted()?.let { cut ->
            heading("An import was cut short")
            body("\"${cut.label}\" (${whenText(cut.createdAtMs)}) stopped before it finished. Finish it, or put back what it had changed.")
            button("Finish it", primary = true, tag = "cut:finish") { recover(cut, finish = true) }
            button("Put back what it changed", tag = "cut:back") { recover(cut, finish = false) }
        }
        val waiting = SetupLink.inbox(this).waiting()
        if (waiting.isNotEmpty()) {
            heading("Waiting for you")
            waiting.forEach { e ->
                button("Setup from ${e.peerName} · ${whenText(e.receivedAtMs)}", primary = true, tag = "inbox:${e.tx}") { openInbox(e) }
            }
        }
        heading("What would you like to do?")
        button("Copy my MKTV to another device", primary = waiting.isEmpty(), tag = "copy") { go(Screen.CopyPick) }
        small("Your own phone, TV or car box: the same favorites, look, layout and Movie Channels. This device stays as it is.")
        button("Setup Profiles for someone else", tag = "profiles") { go(Screen.Profiles) }
        small("Reusable setups such as \"Simple TV\": no logins, no viewing history.")
        button("Open a setup file", tag = "open") { pickFile() }
        button("Restore points & undo", tag = "restore") { go(Screen.Restore) }
        small("The full backup (with your login) is still in Settings → Backup & restore. Easy Transfer never copies the login.")
    }

    private fun copyPick() {
        title("Copy my MKTV")
        body("Choose what to copy. The other device shows exactly what will change before anything does.")
        SetupSection.entries.forEach { s ->
            val on = s in chosen
            toggle((if (on) "✓  " else "○  ") + s.title, s.blurb + if (s.personalOnly) " Only choose this for your own devices." else "", "sec:${s.id}") {
                if (on) chosen -= s else chosen += s
                focusTag = "sec:${s.id}"
                render()
            }
        }
        heading("Send to")
        val peers = Handoff.registry(this).all().sortedBy { it.label.lowercase() }
        if (peers.isEmpty()) {
            small(if (Handoff.isTv(this)) "No paired phones yet. Pair one from MKTV › Remote on the phone." else "No paired TVs yet. Phones pair with a TV from MKTV › Remote.")
        }
        peers.forEach { p ->
            button("Send to ${p.label} (${if (p.isTv) "TV" else "phone"})", primary = true, tag = "to:${p.deviceId.ifEmpty { p.label }}") {
                if (chosen.isEmpty()) toast("Choose at least one thing to copy.") else send(p)
            }
        }
        small("Sending needs both devices on the same Wi-Fi with MKTV open. Phone to phone, or away from home, use a setup file.")
        button("Save as a setup file", tag = "save") {
            if (chosen.isEmpty()) toast("Choose at least one thing to copy.") else work("Getting your setup ready…") {
                val p = bridge.build(SetupKind.PERSONAL, chosen.toSet(), "My MKTV setup")
                saveFile(p)
            }
        }
        button("Pair or check devices", tag = "pair") { com.iptvapp.ui.handoff.PairedDevicesUi.show(this) }
    }

    private fun sending(s: Screen.Sending) {
        title("Sending to ${s.to}")
        sendLines.forEach { body(it) }
        if (!busy) button("Done", primary = true, tag = "done") { history.clear(); screen = Screen.Home; render() }
    }

    private fun send(peer: Peer) {
        sendLines = listOf("Getting your setup ready…")
        go(Screen.Sending(peer.label))
        busy = true
        job = lifecycleScope.launch {
            try {
                val pkg = bridge.build(SetupKind.PERSONAL, chosen.toSet(), "Copy from ${Handoff.selfName(this@EasyTransferActivity)}", pairSecret = peer.secret)
                val r = SetupLink.send(this@EasyTransferActivity, peer, pkg) { done, all ->
                    runOnUiThread { sendLines = listOf("Sending… $done of $all"); if (screen is Screen.Sending) render() }
                }
                when (r) {
                    is SetupLink.SendResult.Failed -> { sendLines = listOf(r.reason); busy = false; render() }
                    is SetupLink.SendResult.Delivered -> {
                        sendLines = listOf("Delivered. On ${peer.label}, look at what it would change and accept it there.", "Waiting for an answer…")
                        busy = false
                        render()
                        follow(peer, r.tx)
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                sendLines = listOf("Couldn't send the setup. Try again, or save it as a file.")
                busy = false
                render()
            }
        }
    }

    /** Follows what the other device does with the setup (while this screen is open, up to 15 minutes). */
    private suspend fun follow(peer: Peer, tx: String) {
        repeat(300) {
            delay(3_000)
            val (state, note) = SetupLink.status(this, peer, tx) ?: return@repeat
            val line = when (state) {
                "applied" -> "Brought in on ${peer.label}." + if (note.isNotEmpty()) " $note" else ""
                "declined" -> "${peer.label} said no. Nothing changed there."
                "gone" -> "${peer.label} no longer has it (it waits a day at most)."
                else -> null
            }
            if (line != null) {
                sendLines = listOf(line)
                if (screen is Screen.Sending) render()
                return
            }
        }
    }

    private fun profiles() {
        title("Setup Profiles")
        small("Reusable setups for someone else's MKTV. They never hold a login, history, progress or photos. Favorites in a profile are found on the other device by their exact names.")
        val list = bridge.templates.all()
        if (list.isEmpty()) body("No Setup Profiles yet.")
        list.forEach { t ->
            button("${t.name}\n${t.sections.joinToString(" · ") { it.title }}", tag = "t:${t.id}") { go(Screen.Profile(t.id)) }
        }
        heading("Add")
        button("New from this device's setup", primary = true, tag = "new") { newProfile() }
        button("Add a ready-made profile", tag = "preset") {
            val presets = SetupPresets.Preset.entries
            AlertDialog.Builder(this).setTitle("Ready-made Setup Profiles")
                .setItems(presets.map { "${it.title}\n${it.blurb}" }.toTypedArray()) { _, i ->
                    val p = SetupPresets.build(presets[i], Handoff.selfName(this), com.iptvapp.BuildConfig.VERSION_CODE)
                    if (bridge.templates.save(p)) { toast("Added \"${p.name}\"."); render() } else toast("You have the most Setup Profiles MKTV keeps. Delete one first.")
                }
                .setNegativeButton("Cancel", null).show()
        }
        button("Open a setup file", tag = "open") { pickFile() }
    }

    private fun newProfile() {
        val sections = SetupSection.entries.filter { !it.personalOnly }
        val picked = BooleanArray(sections.size) { sections[it] != SetupSection.FAVORITES && sections[it] != SetupSection.NUMBERS }
        AlertDialog.Builder(this).setTitle("What should it include?")
            .setMultiChoiceItems(sections.map { it.title }.toTypedArray(), picked) { _, i, on -> picked[i] = on }
            .setPositiveButton("Next") { _, _ ->
                val chosen = sections.filterIndexed { i, _ -> picked[i] }.toSet()
                if (chosen.isEmpty()) { toast("Choose at least one thing."); return@setPositiveButton }
                askName("Name this Setup Profile", "My Preferred Setup") { name ->
                    work("Making the Setup Profile…") {
                        val t = bridge.build(SetupKind.TEMPLATE, chosen, name)
                        if (bridge.templates.save(t)) { toast("Saved \"${t.name}\"."); go(Screen.Profile(t.id)) }
                        else toast("You have the most Setup Profiles MKTV keeps. Delete one first.")
                    }
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun profile(id: String) {
        val t = bridge.templates.get(id) ?: run { screen = Screen.Profiles; render(); return }
        title(t.name)
        small("Made ${whenText(t.createdAtMs)} on ${t.sourceName}.")
        heading("It includes")
        t.sections.sortedBy { it.ordinal }.forEach { s -> body("• ${s.title}: ${countText(s, t.count(s))}") }
        heading("Use it")
        button("Apply on this device", primary = true, tag = "apply") { startPreview(t, "Setup Profile \"${t.name}\"", null, null) }
        Handoff.registry(this).all().sortedBy { it.label.lowercase() }.forEach { p ->
            button("Send to ${p.label}", tag = "send:${p.deviceId}") { sendProfile(t, p) }
        }
        button("Save as a file to share", tag = "file") { saveFile(t) }
        heading("Change it")
        button("Rename", tag = "rename") {
            askName("Rename", t.name) { n -> if (bridge.templates.rename(t.id, n) == null) toast("That name can't be used.") else render() }
        }
        button("Choose what it includes", tag = "narrow") {
            val secs = t.sections.sortedBy { it.ordinal }
            val keep = BooleanArray(secs.size) { true }
            AlertDialog.Builder(this).setTitle("Keep in \"${t.name}\"")
                .setMultiChoiceItems(secs.map { it.title }.toTypedArray(), keep) { _, i, on -> keep[i] = on }
                .setPositiveButton("Save") { _, _ ->
                    val left = secs.filterIndexed { i, _ -> keep[i] }.toSet()
                    if (left.isEmpty()) toast("Keep at least one thing, or delete the profile.") else { bridge.templates.keepSections(t.id, left); render() }
                }
                .setNegativeButton("Cancel", null).show()
        }
        button("Duplicate", tag = "dup") { bridge.templates.duplicate(t.id)?.let { toast("Made \"${it.name}\"."); render() } ?: toast("You have the most Setup Profiles MKTV keeps.") }
        button("Delete", tag = "del") {
            AlertDialog.Builder(this).setTitle("Delete \"${t.name}\"?").setMessage("Devices it was applied to keep their settings.")
                .setPositiveButton("Delete") { _, _ -> bridge.templates.delete(t.id); history.removeLastOrNull(); screen = Screen.Profiles; render() }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private fun sendProfile(t: SetupPackage, peer: Peer) {
        sendLines = listOf("Sending \"${t.name}\"…")
        go(Screen.Sending(peer.label))
        busy = true
        job = lifecycleScope.launch {
            when (val r = SetupLink.send(this@EasyTransferActivity, peer, t)) {
                is SetupLink.SendResult.Failed -> { sendLines = listOf(r.reason); busy = false; render() }
                is SetupLink.SendResult.Delivered -> {
                    sendLines = listOf("Delivered. The person on ${peer.label} sees what it would change and decides there.", "Waiting for an answer…")
                    busy = false
                    render()
                    follow(peer, r.tx)
                }
            }
        }
    }

    // ── Preview & apply ─────────────────────────────────────────────────────────

    private fun openInbox(e: SetupInbox.Entry) {
        val secret = Handoff.registry(this).byId(e.peerId)?.secret
        startPreview(e.pkg, "${e.peerName}", e.tx, secret)
    }

    private fun startPreview(pkg: SetupPackage, origin: String, inboxTx: String?, pairSecret: String?) {
        incoming = Incoming(pkg, origin, inboxTx, pairSecret)
        modes.clear()
        plan = null
        if (screen != Screen.Preview) go(Screen.Preview) else render()
        busy = true
        job = lifecycleScope.launch {
            try {
                val t = bridge.targetInfo()
                val r = bridge.resolve(pkg, pairSecret)
                current = bridge.read(SetupPlanner.cellsToRead(pkg, r))
                target = t
                resolution = r
                replan()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                toast("Couldn't look at this setup: ${e.javaClass.simpleName}")
            } finally {
                busy = false
                render()
            }
        }
    }

    private fun replan() {
        val inc = incoming ?: return
        plan = SetupPlanner.plan(inc.pkg, target ?: return, resolution ?: return, current, modes)
    }

    private fun preview() {
        val inc = incoming ?: run { screen = Screen.Home; render(); return }
        val p = inc.pkg
        title(if (p.kind == SetupKind.TEMPLATE) "Setup Profile \"${p.name}\"" else "Setup from ${p.sourceName}")
        small("From ${inc.origin} · made ${whenText(p.createdAtMs)}" + if (p.kind == SetupKind.PERSONAL) " · a copy of someone's own MKTV" else " · a reusable profile")
        val t = target
        val pl = plan
        if (t == null || pl == null) { body("Checking what this would change here…"); return }
        body("It would change MKTV on this ${if (t.isTv) "TV" else "phone"}, profile \"${t.profileName}\". Your TV provider login stays as it is.")
        bridge.restoreStore.appliedBefore(p.id)?.let { small("This setup was brought in here before (${whenText(it.createdAtMs)}). Bringing it in again changes only what's different.") }
        for (sp in pl.previews) {
            heading(sp.section.title)
            if (sp.blocked != null) { small(sp.blocked); continue }
            val counts = when (sp.section) {
                SetupSection.FAVORITES, SetupSection.NUMBERS, SetupSection.MY_CHANNELS, SetupSection.PROGRESS ->
                    "Here now: ${sp.existing} · In the setup: ${sp.incoming} · Would change: ${sp.changes}"
                else -> "${sp.incoming} setting(s) · ${if (sp.changes == 0) "already the same here" else "${sp.changes} would change"}"
            }
            body(counts)
            sp.notes.forEach { small("• $it") }
            if (sp.modes.size > 1) {
                chipRow(sp.modes.map { m ->
                    Triple((if (m == sp.mode) "● " else "") + m.label, "mode:${sp.section.id}:${m.name}") {
                        modes[sp.section] = m
                        focusTag = "mode:${sp.section.id}:${m.name}"
                        replan()
                        render()
                    }
                })
            }
        }
        heading("Ready?")
        val total = pl.totalChanges
        if (total == 0) body("Nothing here would change.") else body("$total change(s). A restore point is kept first, so you can undo this later.")
        button(if (total == 0) "Close" else "Bring it in", primary = true, tag = "go") { if (total == 0) closePreview(null) else confirmApply(pl) }
        if (inc.inboxTx != null) button("No thanks", tag = "decline") { closePreview(SetupInbox.State.DECLINED) }
        else button("Cancel", tag = "cancel") { closePreview(null) }
    }

    private fun closePreview(answer: SetupInbox.State?) {
        val tx = incoming?.inboxTx
        if (tx != null && answer != null) SetupLink.inbox(this).answer(tx, answer)
        incoming = null
        history.clear()
        screen = Screen.Home
        render()
    }

    private fun confirmApply(pl: SetupPlan) {
        // Remote Control (Family Support) must never be how a setup gets accepted here.
        if (com.iptvapp.support.FamilySupport.session.value?.control?.value == true) {
            AlertDialog.Builder(this).setTitle("Not during Remote Control")
                .setMessage("While someone is helping with Remote Control, a setup can't be brought in. End the help session, then accept it yourself.")
                .setPositiveButton("OK", null).show()
            return
        }
        val replaces = pl.replaces
        if (replaces.isEmpty()) { apply(pl); return }
        AlertDialog.Builder(this).setTitle("Replace what's here?")
            .setMessage("These will be replaced, not added to: ${replaces.joinToString { it.title }}. You can undo it from Restore points.")
            .setPositiveButton("Replace") { _, _ -> apply(pl) }
            .setNegativeButton("Go back", null).show()
    }

    private fun apply(pl: SetupPlan) {
        val inc = incoming ?: return
        work("Bringing it in…") {
            val out = bridge.applier.apply(pl, inc.pkg.name, inc.origin, inc.pkg.id)
            bridge.afterChange(out.changed.keys)
            inc.inboxTx?.let { tx ->
                SetupLink.inbox(this).answer(tx, SetupInbox.State.APPLIED,
                    if (out.failedCount > 0) "${out.changedCount} changed, ${out.failedCount} couldn't be." else "${out.changedCount} changed.")
            }
            incoming = null
            history.clear()
            history += Screen.Home
            screen = Screen.Result(out)
            render()
        }
    }

    private fun result(out: SetupApplier.Outcome) {
        title(if (out.failedCount == 0) "Done" else "Partly done")
        if (out.changedCount == 0 && out.failedCount == 0) body("Nothing needed to change.")
        out.changed.forEach { (s, n) -> body("✓ ${s.title}: $n change(s)") }
        out.failed.forEach { (s, n) -> body("✗ ${s.title}: $n couldn't be changed") }
        if (out.failedCount > 0) small("What couldn't change was left as it was. You can try again, or undo what did change.")
        if (out.changed.containsKey(SetupSection.APPEARANCE) || out.changed.containsKey(SetupSection.ACCESSIBILITY) || out.changed.containsKey(SetupSection.HOME)) {
            small("New looks and layouts show as you go back to Home.")
        }
        out.restoreId?.let { id -> button("Undo this", tag = "undo") { undo(id) } }
        button("Done", primary = true, tag = "done") { history.clear(); screen = Screen.Home; render() }
    }

    // ── Restore points ──────────────────────────────────────────────────────────

    private fun restorePoints() {
        title("Restore points")
        small("Kept on this device before each import (the last ${com.iptvapp.data.setup.RestoreStore.KEEP}, for up to 90 days). Undo puts back only what the import changed.")
        val all = bridge.restoreStore.all()
        if (all.isEmpty()) body("No imports yet.")
        all.forEach { p ->
            val state = when (p.status) {
                RestorePoint.Status.DONE -> "brought in"
                RestorePoint.Status.PARTIAL -> "partly brought in"
                RestorePoint.Status.UNDONE -> "undone"
                RestorePoint.Status.PARTLY_UNDONE -> "partly undone"
                RestorePoint.Status.APPLYING -> "cut short"
            }
            button("${p.label} · ${whenText(p.createdAtMs)}\nFrom ${p.source} · $state · ${p.sections.joinToString { it.title }}", tag = "rp:${p.id}") {
                val actions = ArrayList<Pair<String, () -> Unit>>()
                if (p.canUndo) actions += "Undo it" to { undo(p.id) }
                if (p.status == RestorePoint.Status.APPLYING) {
                    actions += "Finish it" to { recover(p, finish = true) }
                    actions += "Put back what it changed" to { recover(p, finish = false) }
                }
                actions += "Delete this restore point" to { bridge.restoreStore.delete(p.id); render() }
                AlertDialog.Builder(this).setTitle(p.label)
                    .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }
                    .setNegativeButton("Close", null).show()
            }
        }
    }

    private fun undo(id: String) {
        val p = bridge.restoreStore.get(id) ?: return
        work("Checking…") {
            val since = bridge.applier.changedSince(p)
            if (since.isEmpty()) { runUndo(id, false); return@work }
            AlertDialog.Builder(this).setTitle("Some of it changed since")
                .setMessage("${since.size} thing(s) this import set were changed again afterwards. Undo leaves those as they are now, unless you choose to put them back too.")
                .setPositiveButton("Keep my later changes") { _, _ -> work("Undoing…") { runUndo(id, false) } }
                .setNeutralButton("Put them back too") { _, _ -> work("Undoing…") { runUndo(id, true) } }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private suspend fun runUndo(id: String, alsoSince: Boolean) {
        val r = bridge.applier.undo(id, alsoSince) ?: run { toast("This import can't be undone."); return }
        bridge.afterChange(bridge.restoreStore.get(id)?.sections ?: SetupSection.entries.toSet())
        val msg = buildString {
            append("Put back ${r.reverted} change(s).")
            if (r.changedSince.isNotEmpty()) append(" ${r.changedSince.size} changed since were kept.")
            if (r.failed > 0) append(" ${r.failed} couldn't be put back.")
            if (r.providerChanged > 0) append(" ${r.providerChanged} tied to your TV provider were left as they are, because the provider login has changed since.")
        }
        AlertDialog.Builder(this).setTitle("Undone").setMessage(msg).setPositiveButton("OK", null).show()
        render()
    }

    private fun recover(p: RestorePoint, finish: Boolean) {
        work(if (finish) "Finishing…" else "Putting it back…") {
            if (finish) {
                val out = bridge.applier.resume(p.id)
                if (out != null) { bridge.afterChange(out.changed.keys); history.clear(); history += Screen.Home; screen = Screen.Result(out) }
            } else {
                bridge.applier.rollBack(p.id)?.let { r ->
                    toast("Put back ${r.reverted} change(s)." + if (r.providerChanged > 0) " ${r.providerChanged} tied to the old provider login were left." else "")
                }
                bridge.afterChange(p.sections)
            }
            render()
        }
    }

    // ── Files ───────────────────────────────────────────────────────────────────

    private fun pickFile() {
        runCatching { openFile.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }
            .onFailure { toast("This device has no file picker.") }
    }

    private fun readFile(uri: Uri) {
        work("Opening the setup…") {
            val text = withContext(Dispatchers.IO) {
                contentResolver.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > SetupCodec.MAX_BYTES) return@use null
                    }
                    out.toString("UTF-8")
                }
            }
            if (text == null) { toast("That file is too big to be an MKTV setup."); return@work }
            val pkg = try { SetupCodec.decode(text) } catch (e: SetupRejected) {
                AlertDialog.Builder(this).setTitle("Can't open this file").setMessage(e.reason).setPositiveButton("OK", null).show()
                return@work
            }
            if (pkg.kind == SetupKind.TEMPLATE) {
                AlertDialog.Builder(this).setTitle("Setup Profile \"${pkg.name}\"")
                    .setItems(arrayOf("Look at what it would change here", "Keep it in my Setup Profiles")) { _, i ->
                        if (i == 0) startPreview(pkg, "a file", null, null)
                        else if (bridge.templates.save(pkg)) { toast("Saved \"${pkg.name}\"."); go(Screen.Profiles) } else toast("You have the most Setup Profiles MKTV keeps.")
                    }.setNegativeButton("Cancel", null).show()
            } else startPreview(pkg, "a file", null, null)
        }
    }

    private fun saveFile(p: SetupPackage) {
        toSave = p
        val name = p.name.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "setup" }
        runCatching { createFile.launch("MKTV $name.json") }.onFailure { toSave = null; toast("This device has no file picker.") }
    }

    private fun writeFile(uri: Uri, p: SetupPackage) {
        work("Saving…") {
            withContext(Dispatchers.IO) {
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(SetupCodec.encode(p).toString(2).toByteArray(Charsets.UTF_8)) }
            }
            toast(if (p.kind == SetupKind.TEMPLATE) "Saved. It has no login or history, so it's fine to share." else "Saved. It has no login, but it does have your favorites: keep it for your own devices.")
        }
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────

    /** Runs [block] with the screen held (one thing at a time), [label] shown meanwhile. */
    private fun work(label: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        val wait = text(label, 17f, MUTED).also { column.addView(it, 0, matchWrap()) }
        job = lifecycleScope.launch {
            try {
                block()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                toast("Something went wrong: ${e.javaClass.simpleName}. Nothing was left half done; check Restore points.")
            } finally {
                busy = false
                column.removeView(wait)
                if (screen != Screen.Preview || plan != null) render()
            }
        }
    }

    private fun askName(title: String, start: String, onName: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(start); setSelection(start.length); isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        AlertDialog.Builder(this).setTitle(title).setView(input)
            .setPositiveButton("OK") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onName) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun countText(s: SetupSection, n: Int) = when (s) {
        SetupSection.FAVORITES -> "$n favorite(s)"
        SetupSection.NUMBERS -> "$n number(s)"
        SetupSection.MY_CHANNELS -> "$n channel(s)"
        SetupSection.PROGRESS -> "$n item(s)"
        else -> "$n setting(s)"
    }

    private fun whenText(ms: Long) = if (ms <= 0) "some time ago" else DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun columnWidth() = minOf(resources.displayMetrics.widthPixels, dp(1000))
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

    private fun button(label: String, primary: Boolean = false, tag: String, onClick: () -> Unit): Button =
        makeButton(label, primary, tag, onClick).also { column.addView(it, matchWrap().apply { topMargin = dp(10) }) }

    /** A section to tick: the label, then what it holds. */
    private fun toggle(label: String, blurb: String, tag: String, onClick: () -> Unit) {
        makeButton("$label\n$blurb", false, tag, onClick).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; textSize = 16f }
            .also { column.addView(it, matchWrap().apply { topMargin = dp(8) }) }
    }

    private fun makeButton(label: String, primary: Boolean, tag: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 17f
        minHeight = dp(56)
        isFocusable = true
        this.tag = tag
        background = focusable(if (primary) ACCENT_DARK else BUTTON)
        setTextColor(Color.WHITE)
        stateListAnimator = null
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setOnClickListener { if (!busy) onClick() }
    }

    private fun chipRow(items: List<Triple<String, String, () -> Unit>>) {
        val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        items.forEach { (label, tag, click) ->
            strip.addView(makeButton(label, false, tag, click).apply { textSize = 15f; minHeight = dp(48) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
        column.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(strip) }, matchWrap().apply { topMargin = dp(6) })
    }

    companion object {
        const val EXTRA_INBOX = "setup_inbox_tx"

        fun intent(context: Context): Intent = Intent(context, EasyTransferActivity::class.java)

        fun inboxIntent(context: Context, tx: String): Intent =
            intent(context).putExtra(EXTRA_INBOX, tx).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        private val BG = Color.parseColor("#0F1317")
        private val BUTTON = Color.parseColor("#2A333D")
        private val ACCENT = Color.parseColor("#8FC1FF")
        private val ACCENT_DARK = Color.parseColor("#2B5A8C")
        private val MUTED = Color.parseColor("#B4BEC8")
    }
}
