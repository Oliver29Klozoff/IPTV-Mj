package com.iptvapp.handoff

import org.json.JSONObject

/**
 * One of My Channels left online for a paired TV that the phone can't reach on Wi-Fi (Firestore
 * mailboxes/{box}/items/{item}). Both the mailbox name and the key come from the pairing secret
 * (HKDF-SHA256), so the database sees a random-looking name and an AES-256-GCM blob: no channel,
 * title, provider or device detail. The additional data binds the mailbox, the item and the send
 * time, so a blob can't be moved to another item or re-dated.
 *
 * Pure JVM apart from org.json: unit-tested directly.
 */
object MailboxEnvelope {
    const val VERSION = 1L
    /** Unread items older than this are dropped (the TV deletes them; rules cap expiry at 8 days). */
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    /** Largest payload sent (the locked copy is twice this in hex, under Firestore's 1 MiB). */
    const val MAX_PLAIN_BYTES = 400_000
    private val SALT = "MKTV mailbox v1".toByteArray(Charsets.UTF_8)
    private const val LABEL = "MKTV-MB1"

    /** What goes in the database: the fields of one item. */
    data class Item(val id: String, val nonceHex: String, val cipherHex: String, val sentAtMs: Long)

    /** The mailbox name for a pairing: 64 hex characters. */
    fun boxId(secret: String): String =
        HandoffCrypto.bytesToHex(HandoffCrypto.hkdf(HandoffCrypto.secretBytes(secret), SALT, "box".toByteArray(Charsets.UTF_8)))

    private fun key(secret: String): ByteArray =
        HandoffCrypto.hkdf(HandoffCrypto.secretBytes(secret), SALT, "key".toByteArray(Charsets.UTF_8))

    private fun aad(box: String, itemId: String, sentAtMs: Long): ByteArray =
        listOf(LABEL, box, itemId, sentAtMs.toString()).joinToString("\n").toByteArray(Charsets.UTF_8)

    /** Locks [payload] for the TV paired under [secret]; null when it's too big to send. */
    fun seal(secret: String, payload: JSONObject, nowMs: Long): Item? {
        val plain = payload.toString().toByteArray(Charsets.UTF_8)
        if (plain.size > MAX_PLAIN_BYTES) return null
        val id = HandoffCrypto.randomHex(16)
        val sealed = HandoffCrypto.seal(key(secret), plain, aad(boxId(secret), id, nowMs))
        return Item(id, sealed.nonceHex, sealed.cipherHex, nowMs)
    }

    /**
     * The payload in [item], or null when it isn't for this pairing, was changed, or is more than
     * [MAX_AGE_MS] old (a sender's clock up to a day fast is allowed).
     */
    fun open(secret: String, item: Item, nowMs: Long): JSONObject? {
        if (item.sentAtMs < nowMs - MAX_AGE_MS || item.sentAtMs > nowMs + 24L * 60 * 60 * 1000) return null
        val plain = HandoffCrypto.open(key(secret), HandoffCrypto.Sealed(item.nonceHex, item.cipherHex),
            aad(boxId(secret), item.id, item.sentAtMs)) ?: return null
        return try { JSONObject(String(plain, Charsets.UTF_8)) } catch (_: Exception) { null }
    }

    /** The fields of a Send to TV payload a mailbox may carry: one of My Channels, nothing else. */
    private val ALLOWED = setOf(
        "version", "syncedAt", "device", "providers",
        "customChannelSingle", "customChannelPickNames", "customChannelCategoryNames",
    )

    /** [json] reduced to one of My Channels, or null when it doesn't carry one. */
    fun onlyMyChannel(json: JSONObject): JSONObject? {
        if (json.optJSONObject("customChannelSingle") == null) return null
        val out = JSONObject()
        for (k in ALLOWED) if (json.has(k)) out.put(k, json.get(k))
        return out
    }
}
