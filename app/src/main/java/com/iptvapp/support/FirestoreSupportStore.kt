package com.iptvapp.support

import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.util.Date

/**
 * Family Support sessions in Firestore: support_sessions/{sid} and its m/{mid} messages, on the
 * app's own Firebase project with the same anonymous sign-in as cloud sync. firestore.rules
 * decides who may do what; this only writes the shapes those rules accept.
 */
class FirestoreSupportStore : SupportStore {
    private val auth by lazy { FirebaseAuth.getInstance() }
    private val db by lazy { FirebaseFirestore.getInstance() }

    private suspend fun uid(): String {
        auth.currentUser?.let { return it.uid }
        return auth.signInAnonymously().await().user?.uid ?: error("not signed in")
    }

    private fun session(sid: String) = db.collection(SESSIONS).document(sid)
    private fun messages(sid: String) = session(sid).collection(MESSAGES)
    private fun picture(sid: String) = session(sid).collection(PICTURES).document(PICTURE)

    override suspend fun myTag(): String = SupportCrypto.memberTag(uid())

    override suspend fun open(sid: String, ownerTag: String, recipientKey: String, expiresAtMs: Long): Boolean {
        uid()
        val ref = session(sid)
        return try {
            db.runTransaction { t ->
                val old = t.get(ref)
                val oldExp = old.getTimestamp("exp")?.toDate()?.time ?: 0L
                if (old.exists() && oldExp > System.currentTimeMillis()) false
                else {
                    t.set(ref, mapOf(
                        "v" to 1L, "o" to ownerTag, "rk" to recipientKey, "st" to SupportDoc.OPEN,
                        "exp" to Timestamp(Date(expiresAtMs)),
                    ))
                    true
                }
            }.await()
        } catch (e: FirebaseFirestoreException) {
            // Someone else's session that hasn't quite run out by the server's clock: try another code.
            if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) false else throw e
        }
    }

    override suspend fun read(sid: String): SupportDoc? {
        uid()
        return parse(session(sid).get(Source.SERVER).await())
    }

    override suspend fun claim(sid: String, helperTag: String, helperKey: String, sealedName: String, expiresAtMs: Long): Boolean {
        uid()
        return try {
            session(sid).update(mapOf(
                "st" to SupportDoc.ASKED, "h" to helperTag, "hk" to helperKey, "hn" to sealedName,
                "exp" to Timestamp(Date(expiresAtMs)),
            )).await()
            true
        } catch (e: FirebaseFirestoreException) {
            if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED || e.code == FirebaseFirestoreException.Code.NOT_FOUND) false
            else throw e
        }
    }

    override suspend fun allow(sid: String, expiresAtMs: Long) {
        uid()
        session(sid).update(mapOf("st" to SupportDoc.LIVE, "exp" to Timestamp(Date(expiresAtMs)))).await()
    }

    override suspend fun close(sid: String) {
        uid()
        session(sid).update("st", SupportDoc.CLOSED).await()
    }

    override suspend fun remove(sid: String) {
        uid()
        try {
            messages(sid).get(Source.SERVER).await().documents.forEach { it.reference.delete().await() }
        } catch (_: Exception) {
            // Locked leftovers are unreadable without the session's key; the session itself still goes.
        }
        try { picture(sid).delete().await() } catch (_: Exception) { }
        session(sid).delete().await()
    }

    override fun watch(sid: String): Flow<Watched<SupportDoc?>> = callbackFlow {
        uid()
        val reg = session(sid).addSnapshotListener(MetadataChanges.INCLUDE) { snap, error ->
            if (error != null) {
                // Gone, or no longer ours to read: the session is over for this device.
                if (error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) trySend(Watched(null, false))
                return@addSnapshotListener
            }
            if (snap != null) trySend(Watched(parse(snap), snap.metadata.isFromCache))
        }
        awaitClose { reg.remove() }
    }

    override suspend fun send(sid: String, wire: SupportCrypto.Wire, expiresAtMs: Long) {
        uid()
        messages(sid).document(wire.id).set(mapOf(
            "f" to wire.from.toString(), "q" to wire.seq, "n" to wire.nonceHex, "c" to wire.cipherHex,
            "at" to wire.sentAtMs, "exp" to Timestamp(Date(expiresAtMs)),
        )).await()
    }

    override fun inbox(sid: String): Flow<Watched<List<SupportCrypto.Wire>>> = callbackFlow {
        uid()
        val reg = messages(sid).addSnapshotListener(MetadataChanges.INCLUDE) { snap, error ->
            if (error != null || snap == null) return@addSnapshotListener
            val wires = snap.documents.mapNotNull { d ->
                val f = d.getString("f")?.singleOrNull() ?: return@mapNotNull null
                val q = d.getLong("q") ?: return@mapNotNull null
                val n = d.getString("n") ?: return@mapNotNull null
                val c = d.getString("c") ?: return@mapNotNull null
                val at = d.getLong("at") ?: return@mapNotNull null
                SupportCrypto.Wire(d.id, f, q, n, c, at)
            }
            trySend(Watched(wires, snap.metadata.isFromCache))
        }
        awaitClose { reg.remove() }
    }

    override suspend fun sendPicture(sid: String, wire: SupportCrypto.PictureWire, expiresAtMs: Long) {
        uid()
        picture(sid).set(mapOf(
            "q" to wire.seq, "n" to wire.nonceHex, "c" to com.google.firebase.firestore.Blob.fromBytes(wire.cipher),
            "at" to wire.sentAtMs, "exp" to Timestamp(Date(expiresAtMs)),
        )).await()
    }

    override fun pictures(sid: String): Flow<SupportCrypto.PictureWire?> = callbackFlow {
        uid()
        val reg = picture(sid).addSnapshotListener { snap, error ->
            if (error != null || snap == null) return@addSnapshotListener
            val q = snap.getLong("q")
            val n = snap.getString("n")
            val c = snap.getBlob("c")?.toBytes()
            val at = snap.getLong("at")
            trySend(if (q != null && n != null && c != null && at != null) SupportCrypto.PictureWire(q, n, c, at) else null)
        }
        awaitClose { reg.remove() }
    }

    override suspend fun delete(sid: String, messageId: String) {
        uid()
        messages(sid).document(messageId).delete().await()
    }

    private fun parse(d: DocumentSnapshot): SupportDoc? {
        if (!d.exists()) return null
        return SupportDoc(
            owner = d.getString("o") ?: return null,
            recipientKey = d.getString("rk") ?: return null,
            state = d.getString("st") ?: return null,
            expiresAtMs = d.getTimestamp("exp")?.toDate()?.time ?: return null,
            helper = d.getString("h"),
            helperKey = d.getString("hk"),
            helperName = d.getString("hn"),
        )
    }

    companion object {
        const val SESSIONS = "support_sessions"
        const val MESSAGES = "m"
        const val PICTURES = "p"
        /** The one picture document, written by the person being helped ("r"). */
        const val PICTURE = "r"
    }
}
