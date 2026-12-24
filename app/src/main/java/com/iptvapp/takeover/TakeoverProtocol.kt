package com.iptvapp.takeover

import com.iptvapp.handoff.HandoffCrypto
import com.iptvapp.handoff.HandoffProtocol
import com.iptvapp.handoff.MailboxEnvelope
import com.iptvapp.tv.LauncherLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * One provider login on this device. The address, name and password never leave it: another MKTV
 * with the same login works out the same [secret] by itself, and that names the mailbox they meet
 * in and locks what they leave there. The secret is made slowly on purpose, so that a mailbox name
 * is no help in guessing a password.
 */
class StreamLogin(val serverIndex: Int, serverUrl: String, private val username: String, private val password: String) {
    private val server = plain(serverUrl)

    /** Whether [address] is a stream of this login. */
    fun plays(address: String): Boolean =
        server.isNotEmpty() && username.isNotEmpty() && password.isNotEmpty() && plain(address).let {
            // host/live/name/password/123.ts
            it.startsWith("$server/") && it.removePrefix("$server/").substringAfter('/').startsWith("$username/$password/")
        }

    val secret: String get() {
        val identity = "$server\n$username\n$password"
        val known = HandoffCrypto.bytesToHex(java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8)))
        return secrets.getOrPut(known) {
            // SHA-1 here only because Android 7 (Fire Stick) has no other PBKDF2; every device must agree.
            val spec = PBEKeySpec(identity.toCharArray(), SALT, ROUNDS, 256)
            HandoffCrypto.bytesToHex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded)
        }
    }

    private companion object {
        val SALT = "MKTV same login v1".toByteArray(Charsets.UTF_8)
        const val ROUNDS = 60_000
        val secrets = ConcurrentHashMap<String, String>()

        /** The address without its scheme or a default port: the same server, however it was typed. */
        fun plain(url: String): String {
            val rest = LauncherLink.normalizeServer(url).substringAfter("://")
            val host = rest.substringBefore('/')
            return host.removeSuffix(":80").removeSuffix(":443") + rest.substring(host.length)
        }
    }
}

/** Where the messages wait: Firestore mailboxes/{box}/items/{item}, the same locked shape as Send to TV. */
interface TakeoverStore {
    suspend fun put(box: String, item: MailboxEnvelope.Item, expiresAtMs: Long)
    fun watch(box: String): Flow<List<MailboxEnvelope.Item>>
    suspend fun delete(box: String, id: String)
}

/** This device, as the others name it. */
data class Me(val id: String, val name: String)

/** What this device does with a login now. */
data class Holding(val watching: Boolean, val recording: Boolean)

/** Another MKTV using the login. [pass] is its one-time leave to ask it to stop. */
data class Holder(val id: String, val name: String, val watching: Boolean, val recording: Boolean, val pass: String)

enum class Answer(val wire: String) {
    /** It let go of the login. */
    STOPPED("stopped"),
    /** Somebody there chose to keep watching. */
    KEPT("kept"),
    /** Only a recording uses the login there, and a recording is never stopped from elsewhere. */
    RECORDING("recording"),
    NONE(""),
}

/** The four messages: who uses this login → I do; stop, please → what came of it. Nothing says what is being watched. */
internal object TakeoverWire {
    private val SALT = "MKTV take over v1".toByteArray(Charsets.UTF_8)
    /** Left behind (the asker was switched off): not answered any more, and cleared away. */
    const val STALE_MS = 10 * 60_000L
    /** The server refuses what has run out by its own clock, so a device whose clock is off gets a day. */
    const val EXPIRES_MS = 24 * 60 * 60_000L

    private fun part(secret: String, what: String) =
        HandoffCrypto.bytesToHex(HandoffCrypto.hkdf(HandoffCrypto.hexToBytes(secret), SALT, what.toByteArray(Charsets.UTF_8)))

    /** Every device using the login listens here. */
    fun askKey(login: StreamLogin) = part(login.secret, "ask")
    /** Only the device that asked listens here. */
    fun replyKey(login: StreamLogin, request: String) = part(login.secret, "reply $request")

    fun id(o: JSONObject, key: String): String? = (o.opt(key) as? String)?.takeIf(HandoffProtocol::isTxId)
    fun name(o: JSONObject): String = HandoffProtocol.safeText(o.optString("name"), 60).ifBlank { "Another device" }

    fun message(type: String, request: String, me: Me): JSONObject =
        JSONObject().put("t", type).put("r", request).put("from", me.id).put("name", HandoffProtocol.safeText(me.name, 60))
}

private suspend fun TakeoverStore.leave(key: String, message: JSONObject, wallMs: Long): Pair<String, String> {
    val item = MailboxEnvelope.seal(key, message, wallMs) ?: error("too big")
    val box = MailboxEnvelope.boxId(key)
    put(box, item, wallMs + TakeoverWire.EXPIRES_MS)
    return box to item.id
}

/**
 * The side that is watching: says so when a device with the same login asks, and stops when that
 * device asks for the stream and nobody here objects.
 */
class TakeoverHolder(
    private val store: TakeoverStore,
    private val scope: CoroutineScope,
    private val me: () -> Me,
    private val holding: suspend (StreamLogin) -> Holding,
    /** Shows who asks; false when somebody here chose to keep watching. */
    private val mayStop: suspend (name: String) -> Boolean,
    /** Lets go of the login's streams; false when that didn't work. */
    private val stop: suspend (StreamLogin, name: String) -> Boolean,
    private val clock: () -> Long,
    private val wall: () -> Long = System::currentTimeMillis,
) {
    private class Pass(val value: String, val untilMs: Long)

    private val listening = HashMap<String, Job>()
    private val passes = ConcurrentHashMap<String, Pass>()
    private val asking = AtomicBoolean(false)

    /** The logins in use now: listens for each, and for no others. */
    @Synchronized
    fun serve(logins: List<StreamLogin>) {
        val wanted = logins.associateBy { it.secret }
        (listening.keys - wanted.keys).forEach { listening.remove(it)?.cancel() }
        wanted.forEach { (secret, login) ->
            if (listening[secret]?.isActive != true) listening[secret] = scope.launch { listen(login) }
        }
    }

    private suspend fun listen(login: StreamLogin) {
        val key = TakeoverWire.askKey(login)
        val box = MailboxEnvelope.boxId(key)
        val seen = HashSet<String>()
        while (true) {
            try {
                store.watch(box).collect { items ->
                    for (item in items) if (seen.add(item.id)) {
                        if (kotlin.math.abs(wall() - item.sentAtMs) > TakeoverWire.STALE_MS) quietly { store.delete(box, item.id) }
                        else MailboxEnvelope.open(key, item, wall())?.let { m ->
                            // Not in this listener: asking somebody here takes a while, and the login may be let go meanwhile.
                            scope.launch { quietly { answer(login, m) } }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            delay(LISTEN_AGAIN_MS)
        }
    }

    private suspend fun answer(login: StreamLogin, m: JSONObject) {
        val self = me()
        val from = TakeoverWire.id(m, "from") ?: return
        val request = TakeoverWire.id(m, "r") ?: return
        if (from == self.id) return
        when (m.optString("t")) {
            "who" -> {
                val now = holding(login)
                if (!now.watching && !now.recording) return
                passes.entries.removeAll { it.value.untilMs < clock() }
                val pass = HandoffCrypto.randomHex(16)
                passes[request] = Pass(pass, clock() + PASS_MS)
                reply(login, TakeoverWire.message("here", request, self)
                    .put("watching", now.watching).put("recording", now.recording).put("pass", pass))
            }
            "take" -> {
                if (m.optString("to") != self.id) return
                // Good once, and only for a while by this device's own clock: an old message can't stop anything.
                val pass = passes.remove(request)?.takeIf { it.untilMs >= clock() } ?: return
                if (!HandoffCrypto.constantTimeEquals(pass.value, m.optString("pass"))) return
                val result = decide(login, TakeoverWire.name(m))
                reply(login, TakeoverWire.message("answer", request, self).put("a", result.wire))
            }
        }
    }

    private suspend fun decide(login: StreamLogin, name: String): Answer {
        val now = holding(login)
        if (!now.watching) return if (now.recording) Answer.RECORDING else Answer.STOPPED
        // Two at once: the first is on screen, and this one's asker hears that it wasn't let in.
        if (!asking.compareAndSet(false, true)) return Answer.KEPT
        try {
            if (!mayStop(name)) return Answer.KEPT
            return if (stop(login, name)) Answer.STOPPED else Answer.NONE
        } finally {
            asking.set(false)
        }
    }

    private suspend fun reply(login: StreamLogin, message: JSONObject) {
        withTimeoutOrNull(10_000) { store.leave(TakeoverWire.replyKey(login, message.getString("r")), message, wall()) }
    }

    companion object {
        const val PASS_MS = 3 * 60_000L
        private const val LISTEN_AGAIN_MS = 60_000L
    }
}

/** The side that was refused: finds who uses the login, and asks one of them for it. */
class TakeoverAsker(
    private val store: TakeoverStore,
    /** For clearing up after an answer, which nobody waits for. */
    private val scope: CoroutineScope,
    private val me: () -> Me,
    private val wall: () -> Long = System::currentTimeMillis,
) {
    class Inquiry(val login: StreamLogin, val request: String, val holders: List<Holder>)

    /** Every MKTV using [login] that answers in time. */
    suspend fun look(login: StreamLogin): Inquiry {
        val request = HandoffCrypto.randomHex(16)
        val found = LinkedHashMap<String, Holder>()
        val first = CompletableDeferred<Unit>()
        exchange(login, request, TakeoverWire.message("who", request, me()), LOOK_MS, { m ->
            val id = TakeoverWire.id(m, "from")
            val pass = TakeoverWire.id(m, "pass")
            if (m.optString("t") == "here" && id != null && pass != null && found.size < MOST) {
                found[id] = Holder(id, TakeoverWire.name(m), m.optBoolean("watching"), m.optBoolean("recording"), pass)
                first.complete(Unit)
            }
        }) {
            first.await()
            // Somebody else may be using it too, on a login with several streams.
            delay(OTHERS_MS)
        }
        return Inquiry(login, request, found.values.toList())
    }

    /** Asks [holder] to stop, and waits for somebody there to have had their say. */
    suspend fun take(inquiry: Inquiry, holder: Holder): Answer {
        val answer = CompletableDeferred<Answer>()
        val message = TakeoverWire.message("take", inquiry.request, me()).put("to", holder.id).put("pass", holder.pass)
        exchange(inquiry.login, inquiry.request, message, ANSWER_MS, { m ->
            if (m.optString("t") == "answer" && TakeoverWire.id(m, "from") == holder.id) {
                answer.complete(Answer.entries.firstOrNull { it.wire == m.optString("a") } ?: Answer.NONE)
            }
        }) { answer.await() }
        return if (answer.isCompleted) answer.await() else Answer.NONE
    }

    private suspend fun exchange(
        login: StreamLogin, request: String, message: JSONObject, timeoutMs: Long,
        read: (JSONObject) -> Unit, until: suspend () -> Unit,
    ) {
        val replyKey = TakeoverWire.replyKey(login, request)
        val replyBox = MailboxEnvelope.boxId(replyKey)
        val left = java.util.Collections.synchronizedSet(HashSet<Pair<String, String>>())
        try {
            withTimeoutOrNull(timeoutMs) {
                coroutineScope {
                    launch {
                        store.watch(replyBox).collect { items ->
                            for (item in items) if (left.add(replyBox to item.id)) MailboxEnvelope.open(replyKey, item, wall())?.let(read)
                        }
                    }
                    launch { left += store.leave(TakeoverWire.askKey(login), message, wall()) }
                    until()
                    coroutineContext.cancelChildren()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // No internet, or the mailbox is refused: the same as nobody answering.
        } finally {
            scope.launch { left.toList().forEach { (box, id) -> quietly { withTimeoutOrNull(10_000) { store.delete(box, id) } } } }
        }
    }

    companion object {
        const val LOOK_MS = 8_000L
        private const val OTHERS_MS = 1_000L
        /** The other device's countdown, its stream closing, and the way there and back. */
        const val ANSWER_MS = Takeover.COUNTDOWN_MS + 15_000L
        private const val MOST = 8
    }
}

private suspend fun quietly(block: suspend () -> Unit) {
    try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
}
