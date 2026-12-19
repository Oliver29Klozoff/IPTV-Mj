package com.iptvapp.support

import com.iptvapp.handoff.HandoffCrypto
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.KeyAgreement

/**
 * Family Support's locks. The two devices have never met, so they agree a key on the spot:
 * each makes a one-time P-256 key pair, and ECDH gives both the same secret. The support code is
 * mixed into the key as well, so a session can only be read by someone who had the code AND was
 * the one device let in. Everything after that is [HandoffCrypto]'s AES-256-GCM, with a key per
 * direction and additional data that binds the session, the message id, the sender, its sequence
 * number and the send time.
 *
 * Pure JVM: unit-tested directly. P-256 and ECDH exist on every Android version MKTV runs on
 * (Fire TV is API 25, where X25519 isn't available).
 */
object SupportCrypto {
    const val CODE_DIGITS = 9
    private const val LABEL = "MKTV-SUP1"
    private val random = SecureRandom()

    /** A fresh support code: [CODE_DIGITS] random digits. */
    fun newCode(): String = buildString { repeat(CODE_DIGITS) { append(random.nextInt(10)) } }

    /** "482913507" as "482 913 507", easier to read out over the phone. */
    fun formatCode(code: String): String = code.chunked(3).joinToString(" ")

    /**
     * The code in [input] (spaces, dashes and a scanned "MKTV-SUPPORT:" prefix allowed), or null
     * when it isn't exactly [CODE_DIGITS] digits.
     */
    fun normalizeCode(input: String): String? {
        val body = input.trim().removePrefix(QR_PREFIX).filterNot { it == ' ' || it == '-' || it == '\u00a0' }
        return body.takeIf { it.length == CODE_DIGITS && it.all { c -> c in '0'..'9' } }
    }

    const val QR_PREFIX = "MKTV-SUPPORT:"

    /** What the "Get Help" QR code holds: only the code. */
    fun qrText(code: String): String = QR_PREFIX + code

    /** The session's name in the database: a SHA-256 of the code, 64 hex. */
    fun sessionId(code: String): String = sha256Hex("MKTV support v1\n$code")

    /** How the rules name a member: SHA-256 of their sign-in id (firestore.rules supportTag). */
    fun memberTag(uid: String): String = sha256Hex(uid)

    fun sha256Hex(text: String): String =
        HandoffCrypto.bytesToHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    // ── keys ─────────────────────────────────────────────────────────────────

    fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"), random)
        generateKeyPair()
    }

    /** A public key as 04 ‖ X ‖ Y, 130 hex (the rules check this shape). */
    fun publicHex(pair: KeyPair): String {
        val w = (pair.public as ECPublicKey).w
        return "04" + HandoffCrypto.bytesToHex(fixed32(w.affineX)) + HandoffCrypto.bytesToHex(fixed32(w.affineY))
    }

    private fun fixed32(n: BigInteger): ByteArray {
        val raw = n.toByteArray()
        return when {
            raw.size == 32 -> raw
            raw.size > 32 -> raw.copyOfRange(raw.size - 32, raw.size)
            else -> ByteArray(32 - raw.size) + raw
        }
    }

    // P-256 (FIPS 186-4 D.1.2.3).
    private val P = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
    private val A = P.subtract(BigInteger.valueOf(3))
    private val B = BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16)

    /** A peer's public key, or null when it isn't a point on P-256. */
    fun parsePublic(hex: String, curve: ECParameterSpec): ECPublicKey? = try {
        if (hex.length != 130 || !hex.startsWith("04") || !hex.all { it in '0'..'9' || it in 'a'..'f' }) null
        else {
            val x = BigInteger(1, HandoffCrypto.hexToBytes(hex.substring(2, 66)))
            val y = BigInteger(1, HandoffCrypto.hexToBytes(hex.substring(66)))
            val onCurve = x < P && y < P &&
                y.modPow(BigInteger.valueOf(2), P) == x.modPow(BigInteger.valueOf(3), P).add(A.multiply(x)).add(B).mod(P)
            if (!onCurve) null
            else KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), curve)) as ECPublicKey
        }
    } catch (_: Exception) {
        null
    }

    /** Both directions' keys and the check number the two screens show. */
    class Keys(val recipientToHelper: ByteArray, val helperToRecipient: ByteArray, val checkNumber: String)

    /**
     * The session keys, the same on both devices. [mine] is this device's pair; [peerHex] the other
     * public key. Null when the other key isn't valid.
     */
    fun keys(mine: KeyPair, peerHex: String, code: String, sessionId: String, recipientHex: String, helperHex: String): Keys? {
        val peer = parsePublic(peerHex, (mine.public as ECPublicKey).params) ?: return null
        val shared = try {
            KeyAgreement.getInstance("ECDH").run {
                init(mine.private)
                doPhase(peer, true)
                generateSecret()
            }
        } catch (_: Exception) {
            return null
        }
        val salt = MessageDigest.getInstance("SHA-256").digest("MKTV support v1\ncode\n$code".toByteArray(Charsets.UTF_8))
        val info = "$sessionId\n$recipientHex\n$helperHex"
        fun derive(label: String, length: Int = 32) =
            HandoffCrypto.hkdf(shared, salt, "$label\n$info".toByteArray(Charsets.UTF_8), length)
        val check = derive("check", 4).fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xff) } % 10_000
        return Keys(derive("r>h"), derive("h>r"), check.toString().padStart(4, '0'))
    }

    // ── sealing ──────────────────────────────────────────────────────────────

    /** The helper's name, sealed under the helper's key: nonce ‖ ciphertext in hex. */
    fun sealName(keys: Keys, sessionId: String, name: String): String {
        val s = HandoffCrypto.seal(keys.helperToRecipient, name.toByteArray(Charsets.UTF_8), nameAad(sessionId))
        return s.nonceHex + s.cipherHex
    }

    fun openName(keys: Keys, sessionId: String, sealed: String): String? {
        if (sealed.length < 24 + 34) return null
        val plain = HandoffCrypto.open(keys.helperToRecipient,
            HandoffCrypto.Sealed(sealed.substring(0, 24), sealed.substring(24)), nameAad(sessionId)) ?: return null
        return String(plain, Charsets.UTF_8)
    }

    private fun nameAad(sessionId: String) = "$LABEL\nname\n$sessionId".toByteArray(Charsets.UTF_8)

    private fun messageAad(sessionId: String, id: String, from: Char, seq: Long, sentAtMs: Long) =
        listOf(LABEL, "msg", sessionId, id, from.toString(), seq.toString(), sentAtMs.toString())
            .joinToString("\n").toByteArray(Charsets.UTF_8)

    /** One message as stored: the plain fields the rules check, and the locked body. */
    data class Wire(val id: String, val from: Char, val seq: Long, val nonceHex: String, val cipherHex: String, val sentAtMs: Long)

    fun seal(key: ByteArray, sessionId: String, from: Char, seq: Long, body: String, nowMs: Long): Wire {
        val id = HandoffCrypto.randomHex(16)
        val s = HandoffCrypto.seal(key, body.toByteArray(Charsets.UTF_8), messageAad(sessionId, id, from, seq, nowMs))
        return Wire(id, from, seq, s.nonceHex, s.cipherHex, nowMs)
    }

    /**
     * A picture of the screen as stored: only the person being helped sends them, one document
     * written over each time. The locked body is the screen id (4 bytes) and the JPEG.
     */
    class PictureWire(val seq: Long, val nonceHex: String, val cipher: ByteArray, val sentAtMs: Long)

    private fun pictureAad(sessionId: String, seq: Long, sentAtMs: Long) =
        listOf(LABEL, "pic", sessionId, seq.toString(), sentAtMs.toString()).joinToString("\n").toByteArray(Charsets.UTF_8)

    fun sealPicture(key: ByteArray, sessionId: String, seq: Long, screenId: Int, jpeg: ByteArray, nowMs: Long): PictureWire {
        val body = java.nio.ByteBuffer.allocate(4 + jpeg.size).putInt(screenId).put(jpeg).array()
        val s = HandoffCrypto.seal(key, body, pictureAad(sessionId, seq, nowMs))
        return PictureWire(seq, s.nonceHex, HandoffCrypto.hexToBytes(s.cipherHex), nowMs)
    }

    /** The screen id and JPEG, or null when it was changed, moved, or isn't for this key. */
    fun openPicture(key: ByteArray, sessionId: String, wire: PictureWire): Pair<Int, ByteArray>? {
        val plain = HandoffCrypto.open(key, HandoffCrypto.Sealed(wire.nonceHex, HandoffCrypto.bytesToHex(wire.cipher)),
            pictureAad(sessionId, wire.seq, wire.sentAtMs)) ?: return null
        if (plain.size < 5) return null
        return java.nio.ByteBuffer.wrap(plain, 0, 4).int to plain.copyOfRange(4, plain.size)
    }

    /** The body, or null when it was changed, moved, or isn't for this key. */
    fun open(key: ByteArray, sessionId: String, wire: Wire): String? {
        val plain = HandoffCrypto.open(key, HandoffCrypto.Sealed(wire.nonceHex, wire.cipherHex),
            messageAad(sessionId, wire.id, wire.from, wire.seq, wire.sentAtMs)) ?: return null
        return String(plain, Charsets.UTF_8)
    }
}
