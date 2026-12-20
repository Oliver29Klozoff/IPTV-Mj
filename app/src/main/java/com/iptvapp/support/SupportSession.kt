package com.iptvapp.support

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.security.KeyPair

/** A session document as the rules allow it (firestore.rules, support_sessions). */
data class SupportDoc(
    val owner: String,
    val recipientKey: String,
    val state: String,
    val expiresAtMs: Long,
    val helper: String? = null,
    val helperKey: String? = null,
    val helperName: String? = null,
) {
    companion object {

        const val OPEN = "open"
        const val ASKED = "asked"
        const val LIVE = "live"
        const val CLOSED = "closed"
    }
}

/** Helper: a picture of the person's screen. [screenId] is the [SupportScreen] it shows. */
class SupportPicture(val screenId: Int, val jpeg: ByteArray, val seq: Long)

/** A value from a live listener, and whether it came from the local cache (no connection). */
data class Watched<T>(val value: T, val offline: Boolean)

/** Where sessions live. The real one is Firestore (FirestoreSupportStore); tests use memory. */
interface SupportStore {
    /** This device's member tag: SHA-256 of its sign-in id. */
    suspend fun myTag(): String
    /** Opens [sid] when it's free or its old session has expired; false when one is still running. */
    suspend fun open(sid: String, ownerTag: String, recipientKey: String, expiresAtMs: Long): Boolean
    suspend fun read(sid: String): SupportDoc?
    /** False when the code was already used, ended or ran out. */
    suspend fun claim(sid: String, helperTag: String, helperKey: String, sealedName: String, expiresAtMs: Long): Boolean
    suspend fun allow(sid: String, expiresAtMs: Long)
    suspend fun close(sid: String)
    /** The owner clears the session and the messages it can see. */
    suspend fun remove(sid: String)
    fun watch(sid: String): Flow<Watched<SupportDoc?>>
    suspend fun send(sid: String, wire: SupportCrypto.Wire, expiresAtMs: Long)
    fun inbox(sid: String): Flow<Watched<List<SupportCrypto.Wire>>>
    suspend fun delete(sid: String, messageId: String)
    /** The person being helped: the latest picture of their screen, written over the last one. */
    suspend fun sendPicture(sid: String, wire: SupportCrypto.PictureWire, expiresAtMs: Long)
    /** The helper: the latest picture, as it changes. */
    fun pictures(sid: String): Flow<SupportCrypto.PictureWire?>
}

/** What the person being helped runs when they say yes. Android: SupportActions. */
interface SupportExecutor {
    suspend fun report(): SupportReport
    /** Does [action]; true and a short result, or false and why not. */
    suspend fun run(action: SupportAction): Pair<Boolean, String>

    // Remote Control. Called on the main thread; null / Refused when not supported.
    /** What MKTV is showing now. */
    fun screen(): SupportScreen? = null
    /** A JPEG of [screen] as it looks, with private parts covered; null when it can't be shown. */
    suspend fun picture(screen: SupportScreen): ByteArray? = null
    fun press(key: SupportKey): PressResult = PressResult.Refused("Remote control isn't available on this device.")
    fun tap(screenId: Int, index: Int): PressResult = PressResult.Refused("Remote control isn't available on this device.")
    /** Does what [PressResult.Confirm.token] stood for, after the person said yes; null when done, else why not. */
    fun confirm(token: String): String? = "That's no longer on their screen."
}

/** What happened to a helper's key or tap on the person's device. */
sealed class PressResult {
    data object Done : PressResult()
    data class Refused(val reason: String) : PressResult()
    /** Something like Log out or Delete: only after the person says yes. */
    data class Confirm(val label: String, val token: String) : PressResult()
}

/** A helper's press the person must allow first. */
data class SupportPress(val id: String, val label: String, val token: String)

enum class SupportRole { RECIPIENT, HELPER }

sealed class SupportState {
    data object Idle : SupportState()
    data object Starting : SupportState()
    /** Get Help: the code is on screen. */
    data class ShowingCode(val code: String, val expiresAtMs: Long) : SupportState()
    /** Get Help: someone used the code; the person must allow or decline. */
    data class Asked(val helperName: String, val checkNumber: String, val expiresAtMs: Long) : SupportState()
    /** Help Someone: waiting for the other person to allow. */
    data class Waiting(val checkNumber: String) : SupportState()
    data class Live(val peerName: String, val checkNumber: String, val endsAtMs: Long) : SupportState()
    data class Ended(val reason: EndReason) : SupportState()
}

enum class EndReason(val message: String) {
    YOU_ENDED("Support has ended."),
    OTHER_ENDED("Support has ended. The other person ended it."),
    DECLINED("They said no, so you are not connected."),
    YOU_DECLINED("You said no. Nobody is connected."),
    EXPIRED("The support session ran out of time. Start a new one if you still need help."),
    CODE_EXPIRED("The code ran out of time. Make a new one if you still need help."),
    NO_ANSWER("They didn't answer in time. Ask them for a new code."),
    FAILED("Something went wrong with the connection. Please try again."),
}

/** One line in a helper's activity list, or a note the person being helped is shown. */
data class SupportLogEntry(val atMs: Long, val text: String, val ok: Boolean? = null)

/**
 * One Family Support session, on either side. Everything runs on [scope]'s dispatcher (the main
 * thread in the app), so state needs no locks.
 */
class SupportSession private constructor(
    val role: SupportRole,
    private val store: SupportStore,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val executor: SupportExecutor?,
) {
    private val _state = MutableStateFlow<SupportState>(SupportState.Starting)
    val state: StateFlow<SupportState> = _state.asStateFlow()

    /** True while the listener is running from the cache: the connection is down. */
    private val _offline = MutableStateFlow(false)
    val offline: StateFlow<Boolean> = _offline.asStateFlow()

    /** True when the other device hasn't been heard from for a while during a live session. */
    private val _peerQuiet = MutableStateFlow(false)
    val peerQuiet: StateFlow<Boolean> = _peerQuiet.asStateFlow()

    // Person being helped.
    private val _pendingAsk = MutableStateFlow<SupportMessage.Ask?>(null)
    val pendingAsk: StateFlow<SupportMessage.Ask?> = _pendingAsk.asStateFlow()
    private val _notes = MutableStateFlow<List<String>>(emptyList())
    /** Instructions from the helper not yet dismissed, oldest first. */
    val notes: StateFlow<List<String>> = _notes.asStateFlow()

    // Helper.
    private val _report = MutableStateFlow<SupportReport?>(null)
    val report: StateFlow<SupportReport?> = _report.asStateFlow()
    private val _log = MutableStateFlow<List<SupportLogEntry>>(emptyList())
    val log: StateFlow<List<SupportLogEntry>> = _log.asStateFlow()
    /** Remote Control is on (both sides). Only the person being helped turns it on. */
    private val _control = MutableStateFlow(false)
    val control: StateFlow<Boolean> = _control.asStateFlow()
    /** Helper: the person's screen, as text. */
    private val _screen = MutableStateFlow<SupportScreen?>(null)
    val screen: StateFlow<SupportScreen?> = _screen.asStateFlow()
    /**
     * A trusted pairing made in this session (either side): the shared secret, once the person
     * said yes. FamilySupport keeps it.
     */
    private val _paired = MutableStateFlow<String?>(null)
    val paired: StateFlow<String?> = _paired.asStateFlow()

    /** Helper: the latest picture of the person's screen, while Remote Control is on. */
    private val _picture = MutableStateFlow<SupportPicture?>(null)
    val picture: StateFlow<SupportPicture?> = _picture.asStateFlow()
    private var lastPictureSeq = 0L
    // Person: what was last sent as a picture.
    private var pictureSeq = 0L
    private var lastPictureHash = ""
    private var lastPictureScreen = -1
    private var lastPictureTryMs = 0L
    private var lastPictureSentMs = 0L
    /** Person: Firestore refused or failed a picture; pictures stop, the text screen goes on. */
    private var picturesBroken = 0
    /** Person: a press was just used, so the next picture goes out at once. */
    private var pictureNow = false
    /** Person: a press that needs their yes (Log out, Delete and the like). */
    private val _pendingPress = MutableStateFlow<SupportPress?>(null)
    val pendingPress: StateFlow<SupportPress?> = _pendingPress.asStateFlow()
    private var screenJob: Job? = null
    private var lastScreen: SupportScreen? = null
    private var lastScreenSentMs = 0L
    private val keyTimes = ArrayDeque<Long>()
    private val _awaiting = MutableStateFlow<Set<String>>(emptySet())
    /** Asks sent and not yet answered (ids). */
    val awaiting: StateFlow<Set<String>> = _awaiting.asStateFlow()

    private var code = ""
    private var sid = ""
    private lateinit var pair: KeyPair
    private var myPublic = ""
    private var keys: SupportCrypto.Keys? = null
    private var expiresAtMs = 0L
    private var sendSeq = 0L
    private var lastPeerSeq = 0L
    private var lastHeardMs = 0L
    private var lastReportSentMs = 0L
    private var peerName = ""
    private val asked = HashMap<String, SupportAction>()
    private var askedAtMs = 0L
    private var pendingSinceMs = 0L
    private var running = false
    private val jobs = mutableListOf<Job>()

    val isOver: Boolean get() = _state.value is SupportState.Ended
    val isLive: Boolean get() = _state.value is SupportState.Live

    // ── starting ─────────────────────────────────────────────────────────────

    /** Get Help: makes a code. False when it couldn't (no connection). */
    private suspend fun startAsRecipient(): Boolean {
        pair = SupportCrypto.newKeyPair()
        myPublic = SupportCrypto.publicHex(pair)
        val tag = call { store.myTag() } ?: return fail()
        repeat(5) {
            val c = SupportCrypto.newCode()
            val id = SupportCrypto.sessionId(c)
            val exp = clock() + CODE_MS
            val opened = call { store.open(id, tag, myPublic, exp) } ?: return fail()
            if (opened) {
                code = c; sid = id; expiresAtMs = exp
                _state.value = SupportState.ShowingCode(c, exp)
                watchDoc()
                tick()
                return true
            }
        }
        return fail()
    }

    /** Help Someone: what happened when the code was tried. */
    enum class Join(val message: String) {
        OK(""),
        BAD_CODE("A support code has 9 numbers. Please check it and try again."),
        NOT_FOUND("That code didn't work. Check the numbers, or ask for a new code."),
        USED("That code has already been used. Ask for a new code."),
        EXPIRED("That code has run out of time. Ask for a new code."),
        OFFLINE("Couldn't reach the internet. Check your connection and try again."),
    }

    private suspend fun startAsHelper(input: String, name: String): Join {
        val c = SupportCrypto.normalizeCode(input) ?: return Join.BAD_CODE.also { _state.value = SupportState.Idle }
        val id = SupportCrypto.sessionId(c)
        val tag = call { store.myTag() } ?: return Join.OFFLINE.also { _state.value = SupportState.Idle }
        val doc = try {
            withTimeoutOrNull(CALL_MS) { Result.success(store.read(id)) } ?: Result.failure(IllegalStateException())
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Result.failure(e)
        }
        if (doc.isFailure) return Join.OFFLINE.also { _state.value = SupportState.Idle }
        val d = doc.getOrNull() ?: return Join.NOT_FOUND.also { _state.value = SupportState.Idle }
        if (d.state != SupportDoc.OPEN) return Join.USED.also { _state.value = SupportState.Idle }
        if (d.expiresAtMs < clock() - CLOCK_GRACE_MS) return Join.EXPIRED.also { _state.value = SupportState.Idle }
        pair = SupportCrypto.newKeyPair()
        myPublic = SupportCrypto.publicHex(pair)
        val k = SupportCrypto.keys(pair, d.recipientKey, c, id, d.recipientKey, myPublic)
            ?: return Join.NOT_FOUND.also { _state.value = SupportState.Idle }
        // Every helper shows as the MKTV rep; the name passed in isn't used.
        val cleanName = HELPER_NAME
        val exp = clock() + ASK_MS
        val claimed = call { store.claim(id, tag, myPublic, SupportCrypto.sealName(k, id, cleanName), exp) }
            ?: return Join.OFFLINE.also { _state.value = SupportState.Idle }
        if (!claimed) return Join.USED.also { _state.value = SupportState.Idle }
        code = c; sid = id; keys = k; expiresAtMs = exp; peerName = "them"
        _state.value = SupportState.Waiting(k.checkNumber)
        watchDoc()
        tick()
        return Join.OK
    }

    // ── the person being helped ──────────────────────────────────────────────

    /** Allow Help; [withControl] also turns Remote Control on. */
    fun allow(withControl: Boolean = false) {
        val s = _state.value as? SupportState.Asked ?: return
        scope.launch {
            val exp = clock() + LIVE_MS
            if (call { store.allow(sid, exp) } == null) { finish(EndReason.FAILED); return@launch }
            expiresAtMs = exp
            lastHeardMs = clock()
            _state.value = SupportState.Live(s.helperName, s.checkNumber, exp)
            startLive()
            sendReport(force = true)
            if (withControl) setControl(true)
        }
    }

    /** Remote Control on or off, from the person's own screen. */
    fun setControl(on: Boolean) {
        if (role != SupportRole.RECIPIENT || !isLive || _control.value == on) return
        _control.value = on
        if (!on) {
            screenJob?.cancel()
            screenJob = null
            _pendingPress.value = null
        }
        scope.launch {
            send(SupportMessage.Control(on))
            if (on) startScreen()
        }
    }

    /** The person's answer to a press that needed it. */
    fun answerPress(press: SupportPress, yes: Boolean) {
        if (_pendingPress.value?.id != press.id) return
        _pendingPress.value = null
        scope.launch {
            if (!yes) { send(SupportMessage.Refused("They said no to \u201c${press.label}\u201d.")); return@launch }
            if (!_control.value) return@launch
            val why = executor?.confirm(press.token)
            if (why != null) send(SupportMessage.Refused(why))
            lastScreenSentMs = 0L
        }
    }

    /** Decline. */
    fun decline() {
        if (_state.value !is SupportState.Asked) return
        end(EndReason.YOU_DECLINED)
    }

    /** The person's answer to [ask]. Nothing happens without a yes here. */
    fun answer(ask: SupportMessage.Ask, yes: Boolean, asked: Boolean = true) {
        if (_pendingAsk.value?.id != ask.id) return
        _pendingAsk.value = null
        scope.launch {
            if (!yes) {
                send(SupportMessage.Result(ask.id, SupportMessage.Outcome.DECLINED, "They said no."))
                return@launch
            }
            if (ask.action == SupportAction.REMEMBER_HELPER) {
                val secret = TrustedHelp.newSecret()
                if (send(SupportMessage.Pair(secret))) {
                    _paired.value = secret
                    send(SupportMessage.Result(ask.id, SupportMessage.Outcome.DONE, "Saved. Next time they can call you straight away."))
                } else {
                    send(SupportMessage.Result(ask.id, SupportMessage.Outcome.FAILED, "That didn't save. Try again."))
                }
                return@launch
            }
            if (ask.action == SupportAction.REMOTE_CONTROL) {
                setControl(true)
                send(SupportMessage.Result(ask.id, SupportMessage.Outcome.DONE, "Remote control is on. You can move around MKTV for them."))
                return@launch
            }
            val ex = executor ?: return@launch
            running = true
            send(SupportMessage.Result(ask.id, SupportMessage.Outcome.WORKING, if (asked) "They said yes. Working on it…" else "Working on it…"))
            val result = try {
                withTimeoutOrNull(ACTION_MS) { ex.run(ask.action) } ?: (false to "It's still going after 5 minutes.")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                false to "It didn't work this time."
            } finally {
                running = false
            }
            if (isOver) return@launch
            val outcome = if (result.first) SupportMessage.Outcome.DONE else SupportMessage.Outcome.FAILED
            send(SupportMessage.Result(ask.id, outcome, SupportText.clean(result.second, SupportMessage.MAX_RESULT)))
            sendReport(force = true)
        }
    }

    fun dismissNote() {
        _notes.value = _notes.value.drop(1)
    }

    // ── the helper ───────────────────────────────────────────────────────────

    fun requestReport() {
        if (!isLive) return
        scope.launch { send(SupportMessage.DiagRequest) }
    }

    /** Asks the other person to do [action]. False when one is already waiting for an answer. */
    fun ask(action: SupportAction): Boolean {
        if (!isLive || _awaiting.value.isNotEmpty()) return false
        val id = com.iptvapp.handoff.HandoffCrypto.randomHex(8)
        asked[id] = action
        askedAtMs = clock()
        _awaiting.value = setOf(id)
        addLog("Asked them to: ${action.question.replaceFirstChar { it.lowercase() }}. Waiting for their answer…")
        scope.launch {
            if (!send(SupportMessage.Ask(id, action))) {
                _awaiting.value = emptySet()
                addLog("Couldn't send that. Check the internet.", ok = false)
            }
        }
        return true
    }

    /** Remote Control: press [key] on the person's MKTV. False when it's off. */
    fun key(key: SupportKey): Boolean {
        if (!isLive || !_control.value) return false
        scope.launch { if (!send(SupportMessage.Key(key))) addLog("Couldn't send that. Check the internet.", ok = false) }
        return true
    }

    /** Remote Control: select item [index] of the screen last seen. */
    fun tap(index: Int): Boolean {
        val sc = _screen.value ?: return false
        if (!isLive || !_control.value || index !in sc.items.indices) return false
        scope.launch { if (!send(SupportMessage.Tap(sc.id, index))) addLog("Couldn't send that. Check the internet.", ok = false) }
        return true
    }

    /**
     * Remote Control: select what's at ([fx], [fy]) on the picture, as fractions of its width and
     * height. Null when sent, else why not (the picture is behind the screen, or nothing is there).
     */
    fun tapAt(fx: Float, fy: Float): String? {
        val sc = _screen.value ?: return "Waiting for their screen."
        val pic = _picture.value ?: return "Waiting for their screen."
        if (!isLive || !_control.value) return "Remote control is off."
        if (pic.screenId != sc.id) return "Their screen is changing. Try again in a moment."
        val s = SupportScreen.Box.SCALE
        val i = sc.itemAt((fx * s).toInt().coerceIn(0, s - 1), (fy * s).toInt().coerceIn(0, s - 1))
            ?: return "Nothing to select there. Tap a button or a row, or use the arrow keys."
        return if (tap(i)) null else "Couldn't send that."
    }

    /** The helper hands control back. */
    fun stopControl() {
        if (role != SupportRole.HELPER || !_control.value) return
        _control.value = false
        _picture.value = null
        scope.launch { send(SupportMessage.Control(false)) }
    }

    fun note(text: String): Boolean {
        val clean = SupportText.clean(text, SupportMessage.MAX_NOTE)
        if (!isLive || clean.isEmpty()) return false
        scope.launch {
            if (send(SupportMessage.Note(clean))) addLog("You wrote: $clean")
            else addLog("Couldn't send that. Check the internet.", ok = false)
        }
        return true
    }

    // ── both ─────────────────────────────────────────────────────────────────

    /** Ends the session for both sides. */
    fun end(reason: EndReason = EndReason.YOU_ENDED) {
        if (isOver) return
        val wasOwner = role == SupportRole.RECIPIENT
        val id = sid
        finish(reason)
        if (id.isEmpty()) return
        // Not on [scope]'s jobs: those were just cancelled. The store's own calls time out.
        scope.launch {
            call { store.close(id) }
            if (wasOwner) call { store.remove(id) }
        }
    }

    private fun finish(reason: EndReason) {
        if (isOver) return
        jobs.forEach { it.cancel() }
        jobs.clear()
        _pendingAsk.value = null
        _pendingPress.value = null
        _control.value = false
        _picture.value = null
        screenJob = null
        _awaiting.value = emptySet()
        _peerQuiet.value = false
        _state.value = SupportState.Ended(reason)
    }

    private fun fail(): Boolean {
        _state.value = SupportState.Ended(EndReason.FAILED)
        return false
    }

    private fun watchDoc() {
        jobs += scope.launch {
            store.watch(sid).collect { w ->
                _offline.value = w.offline
                if (!w.offline) onDoc(w.value)
            }
        }
    }

    private fun onDoc(doc: SupportDoc?) {
        if (isOver) return
        val st = _state.value
        if (doc == null || doc.state == SupportDoc.CLOSED) {
            val reason = when {
                st is SupportState.Waiting -> EndReason.DECLINED
                st is SupportState.Asked || st is SupportState.ShowingCode -> EndReason.OTHER_ENDED
                else -> EndReason.OTHER_ENDED
            }
            // The other side closed it: tidy away what this side owns.
            end(reason)
            return
        }
        when (role) {
            SupportRole.RECIPIENT -> if (st is SupportState.ShowingCode && doc.state == SupportDoc.ASKED) {
                val hk = doc.helperKey
                val hn = doc.helperName
                val k = if (hk != null && hn != null) SupportCrypto.keys(pair, hk, code, sid, myPublic, hk) else null
                val name = k?.let { SupportCrypto.openName(it, sid, hn!!) }?.let { SupportText.name(it) }
                if (k == null || name.isNullOrEmpty()) { end(EndReason.FAILED); return }
                keys = k
                // Shown as the MKTV rep whatever name an older helper typed.
                peerName = HELPER_NAME
                expiresAtMs = doc.expiresAtMs
                _state.value = SupportState.Asked(HELPER_NAME, k.checkNumber, doc.expiresAtMs)
            }
            SupportRole.HELPER -> if (st is SupportState.Waiting && doc.state == SupportDoc.LIVE) {
                expiresAtMs = doc.expiresAtMs
                lastHeardMs = clock()
                _state.value = SupportState.Live("them", st.checkNumber, doc.expiresAtMs)
                startLive()
                addLog("They said yes. You're connected.", ok = true)
                scope.launch { send(SupportMessage.DiagRequest) }
            }
        }
    }

    private fun startLive() {
        jobs += scope.launch {
            store.inbox(sid).collect { w ->
                if (!w.offline || w.value.isNotEmpty()) onInbox(w.value)
            }
        }
        if (role == SupportRole.HELPER) jobs += scope.launch {
            store.pictures(sid).collect { w -> if (w != null) onPicture(w) }
        }
        jobs += scope.launch {
            while (isActive) {
                delay(PING_MS)
                send(SupportMessage.Ping)
            }
        }
    }

    private suspend fun onInbox(wires: List<SupportCrypto.Wire>) {
        val k = keys ?: return
        val peer = if (role == SupportRole.RECIPIENT) 'h' else 'r'
        val key = if (role == SupportRole.RECIPIENT) k.helperToRecipient else k.recipientToHelper
        for (w in wires.filter { it.from == peer }.sortedBy { it.seq }) {
            if (isOver) return
            // Old or repeated: drop it. Nothing that fails to open is ever acted on.
            val body = if (w.seq > lastPeerSeq) SupportCrypto.open(key, sid, w) else null
            val msg = body?.let { SupportMessage.parse(it, peer) }
            if (msg != null) {
                lastPeerSeq = w.seq
                lastHeardMs = clock()
                _peerQuiet.value = false
                handle(msg)
            }
            call { store.delete(sid, w.id) }
        }
    }

    /** Helper: a new picture. Old, repeated or unopenable ones are dropped. */
    private fun onPicture(w: SupportCrypto.PictureWire) {
        val k = keys ?: return
        if (isOver || w.seq <= lastPictureSeq) return
        val (screenId, jpeg) = SupportCrypto.openPicture(k.recipientToHelper, sid, w) ?: return
        lastPictureSeq = w.seq
        if (_control.value) _picture.value = SupportPicture(screenId, jpeg, w.seq)
    }

    private suspend fun handle(msg: SupportMessage) {
        when (role) {
            SupportRole.RECIPIENT -> when (msg) {
                SupportMessage.DiagRequest -> sendReport(force = false)
                is SupportMessage.Ask ->
                    if (_pendingAsk.value != null || running) {
                        send(SupportMessage.Result(msg.id, SupportMessage.Outcome.BUSY, "They're still answering your last request."))
                    } else {
                        _pendingAsk.value = msg
                        pendingSinceMs = clock()
                        // Remote Control on: a simple fix goes ahead without a question.
                        if (_control.value && msg.action.simpleFix) answer(msg, yes = true, asked = false)
                    }
                is SupportMessage.Note -> if (_notes.value.size < MAX_NOTES) _notes.value = _notes.value + msg.text
                is SupportMessage.Key -> onPress { it.press(msg.key) }
                is SupportMessage.Tap -> onPress { it.tap(msg.screenId, msg.index) }
                is SupportMessage.Control -> if (!msg.on) setControl(false)
                else -> Unit
            }
            SupportRole.HELPER -> when (msg) {
                is SupportMessage.Diag -> _report.value = msg.report
                is SupportMessage.Screen -> _screen.value = msg.screen
                is SupportMessage.Control -> if (_control.value != msg.on) {
                    _control.value = msg.on
                    if (!msg.on) { _screen.value = null; _picture.value = null }
                    addLog(if (msg.on) "Remote control is on. Use the keys below to move around their MKTV."
                        else "Remote control is off.", ok = msg.on)
                }
                is SupportMessage.Refused -> addLog(msg.text, ok = false)
                is SupportMessage.Pair -> if (_paired.value == null) _paired.value = msg.secret
                is SupportMessage.Result -> {
                    val action = asked[msg.id] ?: return
                    val what = action.button
                    when (msg.outcome) {
                        SupportMessage.Outcome.WORKING -> addLog("$what: ${msg.text}")
                        SupportMessage.Outcome.DONE -> { done(msg.id); addLog("$what: ${msg.text.ifEmpty { "Done." }}", ok = true) }
                        SupportMessage.Outcome.FAILED -> { done(msg.id); addLog("$what: ${msg.text.ifEmpty { "It didn't work." }}", ok = false) }
                        SupportMessage.Outcome.DECLINED -> { done(msg.id); addLog("$what: they said no.", ok = false) }
                        SupportMessage.Outcome.UNANSWERED -> { done(msg.id); addLog("$what: no answer in time. You can ask again.", ok = false) }
                        SupportMessage.Outcome.BUSY -> { done(msg.id); addLog("$what: ${msg.text}", ok = false) }
                    }
                }
                else -> Unit
            }
        }
    }

    /** A helper's key or tap: only with Remote Control on, at most [MAX_KEYS_PER_SECOND] a second. */
    private suspend fun onPress(block: (SupportExecutor) -> PressResult) {
        val ex = executor ?: return
        if (!_control.value) { send(SupportMessage.Refused("Remote control is off.")); return }
        val now = clock()
        while (keyTimes.isNotEmpty() && now - keyTimes.first() > 1_000L) keyTimes.removeFirst()
        if (keyTimes.size >= MAX_KEYS_PER_SECOND) return
        keyTimes.addLast(now)
        if (_pendingPress.value != null) { send(SupportMessage.Refused("They're answering a question on their screen.")); return }
        when (val r = try { block(ex) } catch (e: Exception) { PressResult.Refused("That didn't work.") }) {
            PressResult.Done -> { lastScreenSentMs = 0L; pictureNow = true }
            is PressResult.Refused -> send(SupportMessage.Refused(r.reason))
            is PressResult.Confirm -> {
                _pendingPress.value = SupportPress(com.iptvapp.handoff.HandoffCrypto.randomHex(8), SupportText.clean(r.label, SupportScreen.MAX_LABEL), r.token)
                send(SupportMessage.Refused("\u201c${SupportText.clean(r.label, SupportScreen.MAX_LABEL)}\u201d needs their yes. They're being asked now."))
            }
        }
    }

    /** While Remote Control is on, sends the screen whenever it changes (and now and then anyway). */
    private fun startScreen() {
        screenJob?.cancel()
        val ex = executor ?: return
        lastScreen = null
        lastScreenSentMs = 0L
        lastPictureHash = ""
        pictureNow = true
        screenJob = scope.launch {
            while (isActive && _control.value && !isOver) {
                val sc = try { ex.screen() } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    null
                }
                val now = clock()
                if (sc != null && (!sc.sameAs(lastScreen) || sc.id != lastScreen?.id || now - lastScreenSentMs > SCREEN_REFRESH_MS)) {
                    if (send(SupportMessage.Screen(sc))) { lastScreen = sc; lastScreenSentMs = now }
                }
                if (sc != null && sc.lock == null && sc.id == lastScreen?.id) sendPicture(ex, sc)
                delay(SCREEN_MS)
            }
        }
        jobs += screenJob!!
    }

    /**
     * Person: a picture of [sc], at most one every [PICTURE_MS] (sooner after a press), and only
     * when it looks different or the screen changed. A locked screen sends none.
     */
    private suspend fun sendPicture(ex: SupportExecutor, sc: SupportScreen) {
        val k = keys ?: return
        val now = clock()
        if (picturesBroken >= MAX_PICTURE_FAILURES) return
        if (!pictureNow && now - lastPictureTryMs < PICTURE_MS) return
        if (now - lastPictureSentMs < PICTURE_MIN_GAP_MS) return
        pictureNow = false
        lastPictureTryMs = now
        val jpeg = try { ex.picture(sc) } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        } ?: return
        if (jpeg.size > MAX_PICTURE_BYTES) return
        val hash = SupportCrypto.sha256Hex(com.iptvapp.handoff.HandoffCrypto.bytesToHex(jpeg))
        if (hash == lastPictureHash && sc.id == lastPictureScreen && now - lastPictureSentMs < PICTURE_REFRESH_MS) return
        if (!isLive || !_control.value) return
        pictureSeq++
        val wire = SupportCrypto.sealPicture(k.recipientToHelper, sid, pictureSeq, sc.id, jpeg, now)
        if (call { store.sendPicture(sid, wire, expiresAtMs) } != null) {
            lastPictureHash = hash; lastPictureScreen = sc.id; lastPictureSentMs = now; picturesBroken = 0
        } else picturesBroken++
    }

    private fun done(id: String) {
        asked.remove(id)
        _awaiting.value = _awaiting.value - id
    }

    private suspend fun sendReport(force: Boolean) {
        val ex = executor ?: return
        val now = clock()
        if (!force && now - lastReportSentMs < REPORT_GAP_MS) return
        lastReportSentMs = now
        val report = try { ex.report().cleaned() } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return
        }
        send(SupportMessage.Diag(report))
    }

    private suspend fun send(msg: SupportMessage): Boolean {
        val k = keys ?: return false
        if (!isLive) return false
        val from = if (role == SupportRole.RECIPIENT) 'r' else 'h'
        val key = if (role == SupportRole.RECIPIENT) k.recipientToHelper else k.helperToRecipient
        sendSeq++
        val wire = SupportCrypto.seal(key, sid, from, sendSeq, msg.toJson(), clock())
        return call { store.send(sid, wire, expiresAtMs) } != null
    }

    /** Ends the session when its time is up, and notices a silent peer. */
    private fun tick() {
        jobs += scope.launch {
            while (isActive) {
                delay(TICK_MS)
                val now = clock()
                when (val st = _state.value) {
                    is SupportState.ShowingCode -> if (now >= st.expiresAtMs) end(EndReason.CODE_EXPIRED)
                    is SupportState.Asked -> if (now >= st.expiresAtMs) end(EndReason.CODE_EXPIRED)
                    is SupportState.Waiting -> if (now >= expiresAtMs + CLOCK_GRACE_MS) end(EndReason.NO_ANSWER)
                    is SupportState.Live -> {
                        if (now >= st.endsAtMs) { end(EndReason.EXPIRED); return@launch }
                        // A question left unanswered goes away here a little before the helper may ask again.
                        val waiting = _pendingAsk.value
                        if (waiting != null && now - pendingSinceMs > ANSWER_MS - ANSWER_MARGIN_MS) {
                            _pendingAsk.value = null
                            send(SupportMessage.Result(waiting.id, SupportMessage.Outcome.UNANSWERED, "No answer in time."))
                        }
                        _peerQuiet.value = now - lastHeardMs > QUIET_MS
                        if (_awaiting.value.isNotEmpty() && now - askedAtMs > ANSWER_MS) {
                            _awaiting.value.forEach { asked.remove(it) }
                            _awaiting.value = emptySet()
                            addLog("No answer yet. You can ask again.", ok = false)
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun addLog(text: String, ok: Boolean? = null) {
        _log.value = (_log.value + SupportLogEntry(clock(), text, ok)).takeLast(MAX_LOG)
    }

    /** Runs a store call with a time limit; null when it failed or timed out. */
    private suspend fun <T> call(block: suspend () -> T): T? = try {
        withTimeoutOrNull(CALL_MS) { block() }
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        null
    }

    companion object {
        /** What the person being helped sees the helper called. */
        const val HELPER_NAME = "MKTV rep"
        const val CODE_MS = 10 * 60_000L
        const val ASK_MS = 4 * 60_000L
        const val LIVE_MS = 60 * 60_000L
        const val PING_MS = 45_000L
        const val QUIET_MS = 150_000L
        const val TICK_MS = 1_000L
        const val CALL_MS = 20_000L
        const val ACTION_MS = 5 * 60_000L
        const val REPORT_GAP_MS = 5_000L
        /** A helper may ask again when a question has had no answer for this long. */
        const val ANSWER_MS = 3 * 60_000L
        const val ANSWER_MARGIN_MS = 20_000L
        const val CLOCK_GRACE_MS = 60_000L
        const val MAX_NOTES = 3
        const val MAX_LOG = 60
        const val MAX_KEYS_PER_SECOND = 8
        const val SCREEN_MS = 700L
        const val SCREEN_REFRESH_MS = 15_000L
        /** A picture of the screen at most this often while it changes. */
        const val PICTURE_MS = 1_000L
        /** Never faster than this, even right after a press (one write a second per document). */
        const val PICTURE_MIN_GAP_MS = 500L
        /** The same picture again after this long, in case the helper missed it. */
        const val PICTURE_REFRESH_MS = 30_000L
        /** Under firestore.rules' limit for the locked picture (300,000 bytes) with room for the lock. */
        const val MAX_PICTURE_BYTES = 290_000
        const val MAX_PICTURE_FAILURES = 5

        /** Get Help. The session is in [SupportSession.state] (Ended(FAILED) when no code could be made). */
        suspend fun getHelp(store: SupportStore, scope: CoroutineScope, clock: () -> Long, executor: SupportExecutor): SupportSession =
            SupportSession(SupportRole.RECIPIENT, store, scope, clock, executor).also { it.startAsRecipient() }

        /** Help Someone. Null session with the reason when the code couldn't be used. */
        suspend fun helpSomeone(store: SupportStore, scope: CoroutineScope, clock: () -> Long, code: String, name: String): Pair<SupportSession?, Join> {
            val s = SupportSession(SupportRole.HELPER, store, scope, clock, null)
            val result = s.startAsHelper(code, name)
            return (if (result == Join.OK) s else null) to result
        }
    }
}
