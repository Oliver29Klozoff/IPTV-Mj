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

    // ── Device Center mail (v8.48) ───────────────────────────────────────────

    /**
     * What a piece of mail is for. Each has its own box name and key from the pairing secret, so a
     * health summary can't be read as a request, a request can't be replayed as a reply, and the
     * call inbox above is a different box again.
     */
    enum class Purpose(val label: String) {
        /** Person → helper: the latest health summary (one item, replaced). */
        HEALTH("health"),
        /** Helper → person: a support request, troubleshooting tip or update suggestion. */
        TO_PERSON("to-person"),
        /** Person → helper: the answer to a support request. */
        TO_HELPER("to-helper"),
    }

    private const val MAIL_LABEL = "MKTV-TH1-MAIL"

    /** The 64-hex box name for [purpose]. Fits the mailboxes rules (firestore.rules). */
    fun box(secret: String, purpose: Purpose): String =
        HandoffCrypto.bytesToHex(HandoffCrypto.hkdf(HandoffCrypto.hexToBytes(secret), SALT, "${purpose.label}-box".toByteArray(Charsets.UTF_8)))

    private fun mailKey(secret: String, purpose: Purpose): ByteArray =
        HandoffCrypto.hkdf(HandoffCrypto.hexToBytes(secret), SALT, "${purpose.label}-key".toByteArray(Charsets.UTF_8))

    /** The fixed item id of a pairing's health summary: only the latest is ever kept. */
    fun healthItemId(secret: String): String =
        HandoffCrypto.bytesToHex(HandoffCrypto.hkdf(HandoffCrypto.hexToBytes(secret), SALT, "health-item".toByteArray(Charsets.UTF_8), 16))

    private fun mailAad(purpose: Purpose, box: String, id: String, sentAtMs: Long): ByteArray =
        listOf(MAIL_LABEL, purpose.label, box, id, sentAtMs.toString()).joinToString("\n").toByteArray(Charsets.UTF_8)

    /** One item as stored at mailboxes/{box}/items/{id}. */
    data class Mail(val box: String, val id: String, val nonceHex: String, val cipherHex: String, val sentAtMs: Long)

    fun sealMail(secret: String, purpose: Purpose, body: String, nowMs: Long, id: String = HandoffCrypto.randomHex(16)): Mail {
        val box = box(secret, purpose)
        val s = HandoffCrypto.seal(mailKey(secret, purpose), body.toByteArray(Charsets.UTF_8), mailAad(purpose, box, id, nowMs))
        return Mail(box, id, s.nonceHex, s.cipherHex, nowMs)
    }

    /**
     * The body of [mail], or null when it isn't this pairing's mail for [purpose], was changed
     * (box, id, time or text), is older than [maxAgeMs], or claims to be from the future (a
     * television's clock up to ten minutes fast is allowed).
     */
    fun openMail(secret: String, purpose: Purpose, mail: Mail, nowMs: Long, maxAgeMs: Long): String? {
        if (mail.box != box(secret, purpose)) return null
        if (mail.sentAtMs < nowMs - maxAgeMs || mail.sentAtMs > nowMs + 10 * 60_000L) return null
        val plain = HandoffCrypto.open(mailKey(secret, purpose), HandoffCrypto.Sealed(mail.nonceHex, mail.cipherHex),
            mailAad(purpose, mail.box, mail.id, mail.sentAtMs)) ?: return null
        return String(plain, Charsets.UTF_8)
    }

    /**
     * One pairing as this device keeps it. [helper] true: this device is the helper and [label]
     * names the device it helps. False: this device calls [label] (always "MKTV rep").
     *
     * Device Center (v8.48), helper side only and never shared: [model], [deviceType] and
     * [versionCode] as last seen, the household [group] and [favorite]. Person side only:
     * [shareHealth], whether this helper gets health summaries (off until the person turns it on).
     */
    data class Pair(
        val secret: String, val label: String, val helper: Boolean, val addedAtMs: Long,
        val model: String = "", val deviceType: String = "", val versionCode: Int = 0,
        val group: String = "", val favorite: Boolean = false, val shareHealth: Boolean = false,
    ) {
        val inbox: String get() = inbox(secret)
    }

    const val MAX_PAIRS = 12

    fun toJson(pairs: List<Pair>): String = JSONArray().apply {
        pairs.forEach {
            put(JSONObject().put("s", it.secret).put("l", it.label).put("h", it.helper).put("at", it.addedAtMs)
                .put("m", it.model).put("t", it.deviceType).put("vc", it.versionCode).put("g", it.group)
                .put("f", it.favorite).put("sh", it.shareHealth))
        }
    }.toString()

    fun fromJson(json: String?): List<Pair> = try {
        val a = JSONArray(json ?: "[]")
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val s = o.optString("s")
            if (!isSecret(s)) null else Pair(s, SupportText.clean(o.optString("l"), 40).ifEmpty { "Their device" }, o.optBoolean("h"), o.optLong("at"),
                model = SupportText.clean(o.optString("m"), 60), deviceType = SupportText.clean(o.optString("t"), 20),
                versionCode = o.optInt("vc"), group = SupportText.clean(o.optString("g"), 30),
                favorite = o.optBoolean("f"), shareHealth = o.optBoolean("sh"))
        }.distinctBy { it.secret }.take(MAX_PAIRS)
    } catch (_: Exception) {
        emptyList()
    }

    /**
     * [pairs] with [p] added, newest first. A repeat of the same secret takes the new name but
     * keeps the Device Center choices already made (group, favorite, sharing, last seen device).
     */
    fun add(pairs: List<Pair>, p: Pair): List<Pair> {
        val old = pairs.firstOrNull { it.secret == p.secret }
        val merged = if (old == null) p else old.copy(label = p.label, addedAtMs = p.addedAtMs,
            model = p.model.ifEmpty { old.model }, deviceType = p.deviceType.ifEmpty { old.deviceType },
            versionCode = if (p.versionCode > 0) p.versionCode else old.versionCode)
        return (listOf(merged) + pairs.filter { it.secret != p.secret }).take(MAX_PAIRS)
    }
}
