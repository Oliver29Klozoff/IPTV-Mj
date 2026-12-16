package com.iptvapp.sync

import com.iptvapp.handoff.MailboxEnvelope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Where Send to TV leaves one of My Channels when the TV isn't reachable on Wi-Fi: Firestore
 * mailboxes/{box}/items/{item}, holding only [MailboxEnvelope] fields (see firestore.rules).
 */
interface MailboxStore {
    suspend fun put(box: String, item: MailboxEnvelope.Item, expiresAtMs: Long)
    /** Up to [limit] items: each id with its fields, or null fields when they don't parse. */
    suspend fun list(box: String, limit: Int): List<Pair<String, MailboxEnvelope.Item?>>
    suspend fun delete(box: String, id: String)
}

/** The real mailbox, on the app's Firebase project, signed in anonymously like cloud sync. */
class FirestoreMailboxStore : MailboxStore {
    private val auth by lazy { com.google.firebase.auth.FirebaseAuth.getInstance() }
    private val firestore by lazy { com.google.firebase.firestore.FirebaseFirestore.getInstance() }

    private suspend fun signIn() {
        if (auth.currentUser == null) auth.signInAnonymously().await()
    }

    private fun items(box: String) = firestore.collection(COLLECTION).document(box).collection(ITEMS)

    override suspend fun put(box: String, item: MailboxEnvelope.Item, expiresAtMs: Long) = withContext(Dispatchers.IO) {
        signIn()
        items(box).document(item.id).set(mapOf(
            "v" to MailboxEnvelope.VERSION,
            "n" to item.nonceHex,
            "c" to item.cipherHex,
            "at" to item.sentAtMs,
            "exp" to com.google.firebase.Timestamp(java.util.Date(expiresAtMs)),
        )).await()
        Unit
    }

    override suspend fun list(box: String, limit: Int): List<Pair<String, MailboxEnvelope.Item?>> = withContext(Dispatchers.IO) {
        signIn()
        items(box).limit(limit.toLong()).get().await().documents.map { d ->
            val n = d.getString("n")
            val c = d.getString("c")
            val at = d.getLong("at")
            d.id to if (n != null && c != null && at != null) MailboxEnvelope.Item(d.id, n, c, at) else null
        }
    }

    override suspend fun delete(box: String, id: String) = withContext(Dispatchers.IO) {
        signIn()
        items(box).document(id).delete().await()
        Unit
    }

    companion object {
        const val COLLECTION = "mailboxes"
        const val ITEMS = "items"
    }
}
