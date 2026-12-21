package com.iptvapp.data.setup

import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * A setup sent to a paired MKTV device on the same Wi-Fi, inside the paired-device channel (every
 * message sealed with the pairing's key, both ends checked, replays and stale messages refused:
 * HandoffEnvelope). It travels gzipped in numbered parts ("setup-offer", then "setup-part"s);
 * the receiver checks the size, the parts and a SHA-256 of the whole, reads it with
 * [SetupCodec] and keeps it in its inbox. It is never applied on arrival: the person on that
 * device previews it and says yes or no ("setup-status" tells the sender which).
 */
object SetupWire {
    const val OFFER = "setup-offer"
    const val PART = "setup-part"
    const val STATUS = "setup-status"
    val TYPES = setOf(OFFER, PART, STATUS)

    /** A setup on the wire, gzipped. */
    const val MAX_WIRE_BYTES = 512 * 1024
    /** Raw bytes per part (as base64 it stays well inside a sealed message). */
    const val CHUNK = 3_600
    val MAX_PARTS = (MAX_WIRE_BYTES + CHUNK - 1) / CHUNK

    fun gzip(text: String): ByteArray = ByteArrayOutputStream().also { out ->
        GZIPOutputStream(out).use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }.toByteArray()

    /** Unzips at most [limit] bytes; null when it's bigger or not gzip. */
    fun gunzip(bytes: ByteArray, limit: Int = SetupCodec.MAX_BYTES): String? = try {
        GZIPInputStream(ByteArrayInputStream(bytes)).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > limit) return null
            }
            out.toString("UTF-8")
        }
    } catch (_: Exception) {
        null
    }

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun parts(bytes: ByteArray): List<ByteArray> = (0 until (bytes.size + CHUNK - 1) / CHUNK).map { i ->
        bytes.copyOfRange(i * CHUNK, minOf(bytes.size, (i + 1) * CHUNK))
    }

    fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
    fun unb64(s: String): ByteArray? = try { Base64.decode(s, Base64.NO_WRAP) } catch (_: Exception) { null }
}

/**
 * Setups received from paired devices, waiting for the person here (files/setup/inbox). At most
 * one delivery is being received at a time and a few wait; each waits [KEEP_MS] at most.
 */
class SetupInbox(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    companion object {
        const val KEEP_MS = 24L * 3_600_000
        const val MAX_WAITING = 3
        /** A delivery that stops part way is dropped after this. */
        const val ASSEMBLY_TTL_MS = 2 * 60_000L
        private val TX = Regex("[0-9a-f]{32}")
        private val SHA = Regex("[0-9a-f]{64}")
    }

    enum class State(val id: String) {
        WAITING("waiting"), APPLIED("applied"), DECLINED("declined");

        companion object {
            fun of(id: String?) = entries.firstOrNull { it.id == id }
        }
    }

    class Entry(val tx: String, val peerId: String, val peerName: String, val receivedAtMs: Long, val state: State, val pkg: SetupPackage, val note: String = "")

    private class Assembly(val tx: String, val peerId: String, val size: Int, val sha: String, val parts: Array<ByteArray?>, val startedAt: Long)

    private var assembly: Assembly? = null
    /** Deliveries finished or refused here (their tx can't be offered again). */
    private val finished = LinkedHashSet<String>()

    private fun file(tx: String) = File(dir, "$tx.json")

    private fun failed(reason: String) = JSONObject().put("state", "failed").put("reason", reason)

    /** An offer of [size] gzipped bytes in [parts] parts from paired device [peerId]. [busy]: an import runs here now. */
    @Synchronized
    fun offer(peerId: String, tx: String, size: Int, parts: Int, sha: String, busy: Boolean): JSONObject {
        val now = clock()
        if (!TX.matches(tx) || !SHA.matches(sha)) return failed("The request wasn't valid")
        if (tx in finished || file(tx).exists()) return failed("This setup was already received")
        if (size !in 1..SetupWire.MAX_WIRE_BYTES) return failed("This setup is too big to send")
        if (parts != (size + SetupWire.CHUNK - 1) / SetupWire.CHUNK) return failed("The request wasn't valid")
        if (busy) return failed("This device is bringing in another setup right now")
        val a = assembly
        if (a != null && a.tx != tx && now - a.startedAt < SetupInbox.ASSEMBLY_TTL_MS) return failed("This device is receiving another setup right now")
        assembly = Assembly(tx, peerId, size, sha, arrayOfNulls(parts), now)
        return JSONObject().put("state", "ready")
    }

    /**
     * Part [index] of delivery [tx]. When the last one is in, the whole is checked and read and
     * [onReceived] is told (it shows the preview or a notice); the reply says "received".
     */
    @Synchronized
    fun part(peerId: String, tx: String, index: Int, data: String, peerName: String, onReceived: (Entry) -> Unit): JSONObject {
        val a = assembly?.takeIf { it.tx == tx && it.peerId == peerId } ?: return failed("Start the transfer again")
        if (clock() - a.startedAt > ASSEMBLY_TTL_MS) { assembly = null; return failed("The transfer took too long. Try again.") }
        if (index !in a.parts.indices) return failed("The request wasn't valid")
        val bytes = SetupWire.unb64(data) ?: return failed("The request wasn't valid")
        val expected = if (index == a.parts.lastIndex) a.size - SetupWire.CHUNK * index else SetupWire.CHUNK
        if (bytes.size != expected) return failed("The request wasn't valid")
        val had = a.parts[index]
        if (had != null && !had.contentEquals(bytes)) return failed("The request wasn't valid")
        a.parts[index] = bytes
        if (a.parts.any { it == null }) return JSONObject().put("state", "more")
        assembly = null
        finished += tx
        if (finished.size > 64) finished.remove(finished.first())
        val whole = ByteArrayOutputStream(a.size).apply { a.parts.forEach { write(it!!) } }.toByteArray()
        if (SetupWire.sha256(whole) != a.sha) return failed("The setup arrived damaged. Try again.")
        val text = SetupWire.gunzip(whole) ?: return failed("The setup arrived damaged. Try again.")
        val pkg = try { SetupCodec.decode(text) } catch (e: SetupRejected) { return failed(e.reason) }
        val entry = Entry(tx, peerId, SetupText.clean(peerName, 60).ifEmpty { "another device" }, clock(), State.WAITING, pkg)
        save(entry)
        trim()
        onReceived(entry)
        return JSONObject().put("state", "received")
    }

    /** What happened to delivery [tx] here, for the device that sent it (only that device). */
    @Synchronized
    fun status(peerId: String, tx: String): JSONObject {
        val e = get(tx)?.takeIf { it.peerId == peerId }
            ?: return JSONObject().put("state", if (assembly?.tx == tx) "receiving" else "gone")
        return JSONObject().put("state", e.state.id).apply { if (e.note.isNotEmpty()) put("note", e.note) }
    }

    @Synchronized
    fun get(tx: String): Entry? {
        if (!TX.matches(tx)) return null
        val f = file(tx).takeIf { it.exists() } ?: return null
        return try {
            val o = JSONObject(f.readText())
            val e = Entry(
                tx, o.optString("peer"), o.optString("name"), o.optLong("at"),
                State.of(o.optString("state")) ?: State.WAITING, SetupCodec.decode(o.getJSONObject("pkg")), o.optString("note"),
            )
            if (clock() - e.receivedAtMs > KEEP_MS) { f.delete(); null } else e
        } catch (_: Exception) {
            f.delete()
            null
        }
    }

    /** Setups waiting for an answer here, newest first. */
    @Synchronized
    fun waiting(): List<Entry> = (dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
        .mapNotNull { get(it.name.removeSuffix(".json")) }
        .filter { it.state == State.WAITING }
        .sortedByDescending { it.receivedAtMs }

    /** The person here answered (applied or declined); the sender sees it in [status]. */
    @Synchronized
    fun answer(tx: String, state: State, note: String = "") {
        val e = get(tx) ?: return
        save(Entry(e.tx, e.peerId, e.peerName, e.receivedAtMs, state, e.pkg, SetupText.clean(note, 200)))
    }

    @Synchronized
    fun remove(tx: String) { if (TX.matches(tx)) file(tx).delete() }

    private fun save(e: Entry) {
        dir.mkdirs()
        SetupFiles.writeAtomically(
            file(e.tx),
            JSONObject().put("tx", e.tx).put("peer", e.peerId).put("name", e.peerName).put("at", e.receivedAtMs)
                .put("state", e.state.id).put("note", e.note).put("pkg", SetupCodec.encode(e.pkg)).toString(),
        )
    }

    private fun trim() {
        val all = (dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray()).mapNotNull { get(it.name.removeSuffix(".json")) }
        all.filter { it.state == State.WAITING }.sortedByDescending { it.receivedAtMs }.drop(MAX_WAITING).forEach { remove(it.tx) }
        all.filter { it.state != State.WAITING }.sortedByDescending { it.receivedAtMs }.drop(MAX_WAITING).forEach { remove(it.tx) }
    }
}
