package com.iptvapp.support

import com.iptvapp.handoff.HandoffCrypto
import org.json.JSONArray
import org.json.JSONObject

/**
 * Trusted helpers (v8.47): a person and their helper pair once, inside a help session the person
 * allowed, by sharing a random secret over the session's locked messages. After that the person
 * can call the helper: their MKTV starts an ordinary session and leaves its code, locked, in a
 * mailbox only the pair can name or open (support_rings/{inbox}/r/{id}). The helper's phone
 * watches that mailbox and shows a notification; tapping it joins with the code. The person
 * still taps Allow on their own screen every time.
 *
 * The mailbox name and key both come from the secret (HKDF-SHA256), so the database sees a
 * random-looking name and an AES-256-GCM blob. The additional data binds the mailbox, the
 * request and its send time. Pure JVM apart from org.json: unit-tested directly.
 */
object TrustedHelp {
    /** A call is only good while its code is (SupportSession.CODE_MS), less a margin to join in. */
    const val RING_MAX_AGE_MS = 9 * 60_000L
    /** An older call is still shown, as a missed request, for this long. */
    const val MISSED_MAX_AGE_MS = 24 * 60 * 60_000L
    private val SALT = "MKTV trusted helper v1".toByteArray(Charsets.UTF_8)
    private const val LABEL = "MKTV-TH1"

    /** A new pairing secret: 32 random bytes, 64 hex. */
    fun newSecret(): String = HandoffCrypto.randomHex(32)

    fun isSecret(s: String?): Boolean = s != null && s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }

    /** The mailbox name for a pairing: 64 hex characters. */
    fun inbox(secret: String): String =
        HandoffCrypto.bytesToHex(HandoffCrypto.hkdf(HandoffCrypto.hexToBytes(secret), SALT, "inbox".toByteArray(Charsets.UTF_8)))

    private fun key(secret: String): ByteArray =
        HandoffCrypto.hkdf(HandoffCrypto.hexToBytes(secret), SALT, "key".toByteArray(Charsets.UTF_8))

    private fun aad(inbox: String, id: String, sentAtMs: Long): ByteArray =
        listOf(LABEL, inbox, id, sentAtMs.toString()).joinToString("\n").toByteArray(Charsets.UTF_8)

    /** One call as stored. */
    data class Ring(val id: String, val nonceHex: String, val cipherHex: String, val sentAtMs: Long)

    /** What a call says: the support code, and what the calling device is. */
    data class Call(val code: String, val device: String, val sentAtMs: Long) {
        fun live(nowMs: Long): Boolean = sentAtMs >= nowMs - RING_MAX_AGE_MS
    }

    fun seal(secret: String, code: String, device: String, nowMs: Long): Ring {
        val body = JSONObject().put("v", 1).put("code", code).put("device", SupportText.clean(device, 60)).toString()
        val id = HandoffCrypto.randomHex(16)
        val s = HandoffCrypto.seal(key(secret), body.toByteArray(Charsets.UTF_8), aad(inbox(secret), id, nowMs))
        return Ring(id, s.nonceHex, s.cipherHex, nowMs)
    }

    /**
     * The call in [ring], or null when it isn't for this pairing, was changed, its code is no
     * good, or it's older than [maxAgeMs] (a caller's clock up to two minutes fast is allowed).
     * By default only calls young enough to join; [live] says whether one still is.
     */
    fun open(secret: String, ring: Ring, nowMs: Long, maxAgeMs: Long = RING_MAX_AGE_MS): Call? {
        if (ring.sentAtMs < nowMs - maxAgeMs || ring.sentAtMs > nowMs + 2 * 60_000L) return null
        val plain = HandoffCrypto.open(key(secret), HandoffCrypto.Sealed(ring.nonceHex, ring.cipherHex),
            aad(inbox(secret), ring.id, ring.sentAtMs)) ?: return null
        return try {
            val o = JSONObject(String(plain, Charsets.UTF_8))
            val code = SupportCrypto.normalizeCode(o.optString("code")) ?: return null
            Call(code, SupportText.clean(o.optString("device"), 60), ring.sentAtMs)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * One pairing as this device keeps it. [helper] true: this device is the helper and [label]
     * names the device it helps. False: this device calls [label] (always "MKTV rep").
     */
    data class Pair(val secret: String, val label: String, val helper: Boolean, val addedAtMs: Long) {
        val inbox: String get() = inbox(secret)
    }

    const val MAX_PAIRS = 12

    fun toJson(pairs: List<Pair>): String = JSONArray().apply {
        pairs.forEach { put(JSONObject().put("s", it.secret).put("l", it.label).put("h", it.helper).put("at", it.addedAtMs)) }
    }.toString()

    fun fromJson(json: String?): List<Pair> = try {
        val a = JSONArray(json ?: "[]")
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val s = o.optString("s")
            if (!isSecret(s)) null else Pair(s, SupportText.clean(o.optString("l"), 40).ifEmpty { "Their device" }, o.optBoolean("h"), o.optLong("at"))
        }.distinctBy { it.secret }.take(MAX_PAIRS)
    } catch (_: Exception) {
        emptyList()
    }

    /** [pairs] with [p] added (a repeat of the same secret replaces the old one), newest first. */
    fun add(pairs: List<Pair>, p: Pair): List<Pair> = (listOf(p) + pairs.filter { it.secret != p.secret }).take(MAX_PAIRS)
}
