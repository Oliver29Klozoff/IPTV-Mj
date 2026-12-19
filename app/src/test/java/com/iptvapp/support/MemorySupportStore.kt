package com.iptvapp.support

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * The support database in memory, shared by several devices. Each device gets its own [Device]
 * view signed in as its own uid, and the views apply the same checks as firestore.rules
 * (support_sessions), so a test that passes here would be allowed there.
 */
class MemorySupportDb(private val clock: () -> Long) {
    class Msg(val wire: SupportCrypto.Wire, val expiresAtMs: Long)

    val docs = MutableStateFlow<Map<String, SupportDoc>>(emptyMap())
    val msgs = MutableStateFlow<Map<String, Map<String, Msg>>>(emptyMap())
    /** support_sessions/{sid}/p/r: the latest picture of each session. */
    val pictures = MutableStateFlow<Map<String, SupportCrypto.PictureWire>>(emptyMap())
    /** Every picture ever accepted. */
    val sentPictures = mutableListOf<SupportCrypto.PictureWire>()
    /** Every write refused by the rules, for assertions. */
    val refused = mutableListOf<String>()
    /** Every message ever accepted, for the replay tests. */
    val sent = mutableListOf<Msg>()

    fun device(uid: String) = Device(uid)

    inner class Device(val uid: String) : SupportStore {
        val tag = SupportCrypto.memberTag(uid)
        val offline = MutableStateFlow(false)

        private fun online() { if (offline.value) throw java.io.IOException("offline") }

        private fun deny(what: String): Nothing {
            refused += "$uid: $what"
            throw SecurityException("PERMISSION_DENIED: $what")
        }

        private fun isMember(d: SupportDoc) = d.owner == tag || d.helper == tag

        override suspend fun myTag(): String { online(); return tag }

        override suspend fun open(sid: String, ownerTag: String, recipientKey: String, expiresAtMs: Long): Boolean {
            online()
            val now = clock()
            val old = docs.value[sid]
            if (old != null && old.expiresAtMs > now) return false
            if (ownerTag != tag || expiresAtMs > now + 15 * 60_000L || !recipientKey.matches(Regex("^04[0-9a-f]{128}$"))) deny("open")
            docs.value = docs.value + (sid to SupportDoc(ownerTag, recipientKey, SupportDoc.OPEN, expiresAtMs))
            msgs.value = msgs.value - sid
            return true
        }

        override suspend fun read(sid: String): SupportDoc? { online(); return docs.value[sid] }

        override suspend fun claim(sid: String, helperTag: String, helperKey: String, sealedName: String, expiresAtMs: Long): Boolean {
            online()
            val d = docs.value[sid] ?: return false
            val now = clock()
            if (d.state != SupportDoc.OPEN || now >= d.expiresAtMs || helperTag != tag || tag == d.owner) {
                refused += "$uid: claim"
                return false
            }
            if (expiresAtMs > now + 8 * 60_000L || !helperKey.matches(Regex("^04[0-9a-f]{128}$")) ||
                sealedName.length !in 56..424) deny("claim shape")
            docs.value = docs.value + (sid to d.copy(state = SupportDoc.ASKED, helper = tag, helperKey = helperKey,
                helperName = sealedName, expiresAtMs = expiresAtMs))
            return true
        }

        override suspend fun allow(sid: String, expiresAtMs: Long) {
            online()
            val d = docs.value[sid] ?: deny("allow missing")
            val now = clock()
            if (d.owner != tag || d.state != SupportDoc.ASKED || now >= d.expiresAtMs || expiresAtMs > now + 66 * 60_000L) deny("allow")
            docs.value = docs.value + (sid to d.copy(state = SupportDoc.LIVE, expiresAtMs = expiresAtMs))
        }

        override suspend fun close(sid: String) {
            online()
            val d = docs.value[sid] ?: deny("close missing")
            if (!isMember(d)) deny("close")
            docs.value = docs.value + (sid to d.copy(state = SupportDoc.CLOSED))
        }

        override suspend fun remove(sid: String) {
            online()
            val d = docs.value[sid] ?: return
            if (d.owner != tag && d.expiresAtMs >= clock()) deny("remove")
            msgs.value = msgs.value - sid
            pictures.value = pictures.value - sid
            docs.value = docs.value - sid
        }

        override fun watch(sid: String): Flow<Watched<SupportDoc?>> =
            combine(docs, offline) { all, off -> Watched(all[sid], off) }.distinctUntilChanged()

        override suspend fun send(sid: String, wire: SupportCrypto.Wire, expiresAtMs: Long) {
            online()
            val d = docs.value[sid] ?: deny("send missing")
            val rightSide = (wire.from == 'r' && d.owner == tag) || (wire.from == 'h' && d.helper == tag)
            if (d.state != SupportDoc.LIVE || clock() >= d.expiresAtMs || !rightSide || expiresAtMs > d.expiresAtMs) deny("send")
            val box = msgs.value[sid].orEmpty()
            if (box.containsKey(wire.id)) deny("send overwrite")
            val m = Msg(wire, expiresAtMs)
            sent += m
            msgs.value = msgs.value + (sid to (box + (wire.id to m)))
        }

        override fun inbox(sid: String): Flow<Watched<List<SupportCrypto.Wire>>> =
            combine(msgs, docs, offline) { all, d, off ->
                val doc = d[sid]
                // Not a member: the listener is refused, so nothing arrives.
                val visible = if (doc != null && isMember(doc)) all[sid].orEmpty().values.map { it.wire } else emptyList()
                Watched(visible, off)
            }.distinctUntilChanged()

        override suspend fun delete(sid: String, messageId: String) {
            online()
            val d = docs.value[sid] ?: return
            if (!isMember(d)) deny("delete")
            msgs.value = msgs.value + (sid to (msgs.value[sid].orEmpty() - messageId))
        }

        override suspend fun sendPicture(sid: String, wire: SupportCrypto.PictureWire, expiresAtMs: Long) {
            online()
            val d = docs.value[sid] ?: deny("picture missing")
            // As firestore.rules: only the person being helped, while live, a locked body up to 300,000 bytes.
            if (d.state != SupportDoc.LIVE || clock() >= d.expiresAtMs || d.owner != tag || expiresAtMs > d.expiresAtMs ||
                wire.seq !in 1..1_000_000 || !wire.nonceHex.matches(Regex("^[0-9a-f]{24}$")) || wire.cipher.size !in 32..300_000) deny("picture")
            sentPictures += wire
            pictures.value = pictures.value + (sid to wire)
        }

        override fun pictures(sid: String): Flow<SupportCrypto.PictureWire?> =
            combine(pictures, docs) { all, d ->
                val doc = d[sid]
                if (doc != null && isMember(doc)) all[sid] else null
            }.distinctUntilChanged()

        /** An outsider's raw view, for the "can't read it" tests. */
        fun rawMessages(sid: String): List<SupportCrypto.Wire> = msgs.value[sid].orEmpty().values.map { it.wire }
    }
}
