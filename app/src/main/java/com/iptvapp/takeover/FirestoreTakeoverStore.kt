package com.iptvapp.takeover

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.iptvapp.handoff.MailboxEnvelope
import com.iptvapp.sync.FirestoreMailboxStore
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

/** The mailbox Send to TV already uses, listened to instead of looked into. */
class FirestoreTakeoverStore(private val mail: FirestoreMailboxStore = FirestoreMailboxStore()) : TakeoverStore {
    override suspend fun put(box: String, item: MailboxEnvelope.Item, expiresAtMs: Long) = mail.put(box, item, expiresAtMs)
    override suspend fun delete(box: String, id: String) = mail.delete(box, id)

    override fun watch(box: String): Flow<List<MailboxEnvelope.Item>> = callbackFlow {
        val auth = FirebaseAuth.getInstance()
        if (auth.currentUser == null) auth.signInAnonymously().await()
        val reg = FirebaseFirestore.getInstance().collection(FirestoreMailboxStore.COLLECTION).document(box)
            .collection(FirestoreMailboxStore.ITEMS).limit(50).addSnapshotListener { snap, error ->
                if (error != null) { close(error); return@addSnapshotListener }
                trySend(snap?.documents.orEmpty().mapNotNull { d ->
                    MailboxEnvelope.Item(d.id, d.getString("n") ?: return@mapNotNull null, d.getString("c") ?: return@mapNotNull null,
                        d.getLong("at") ?: return@mapNotNull null)
                })
            }
        awaitClose { reg.remove() }
    }
}
