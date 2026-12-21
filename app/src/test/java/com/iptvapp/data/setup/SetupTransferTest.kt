package com.iptvapp.data.setup

import com.iptvapp.handoff.Fx
import com.iptvapp.handoff.HandoffEnvelope
import com.iptvapp.handoff.HandoffProtocol
import com.iptvapp.handoff.ReplayGuard
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Easy Transfer over the paired-device channel: parts, checks, limits and the inbox. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SetupTransferTest {

    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_000_000L
    private val inbox by lazy { SetupInbox(tmp.newFolder("inbox")) { now } }

    private val peer = "a".repeat(32)
    private val stranger = "c".repeat(32)

    private fun pkg(favorites: Int = 3) = SetupPackage(
        id = SetupFiles.newId(), kind = SetupKind.PERSONAL, name = "Living room", createdAtMs = 1L, sourceName = "Phone",
        sourceTv = false, appVersion = 692, sections = setOf(SetupSection.FAVORITES), tagKey = SetupTags.PAIR,
        providers = mapOf(-1 to "a".repeat(64)),
        favorites = (0 until favorites).map { FavItem(FavKind.CHANNEL, "a".repeat(64), "$it", "Channel $it") },
    )

    private class Wire(val tx: String, val bytes: ByteArray, val parts: List<ByteArray>, val sha: String)

    private fun wire(p: SetupPackage = pkg(), tx: String = "1".repeat(32)): Wire {
        val bytes = SetupWire.gzip(SetupCodec.encode(p).toString())
        return Wire(tx, bytes, SetupWire.parts(bytes), SetupWire.sha256(bytes))
    }

    private fun offer(w: Wire, from: String = peer, busy: Boolean = false) =
        inbox.offer(from, w.tx, w.bytes.size, w.parts.size, w.sha, busy).optString("state")

    private fun sendAll(w: Wire, from: String = peer, received: MutableList<SetupInbox.Entry> = mutableListOf()): String {
        var last = ""
        for ((i, p) in w.parts.withIndex()) {
            val r = inbox.part(from, w.tx, i, SetupWire.b64(p), "Pixel") { received += it }
            last = r.optString("state")
            if (last != "more") return last
        }
        return last
    }

    @Test fun aWholeSetupArrivesAndWaitsForAnAnswer() {
        val w = wire(pkg(favorites = 2_000)) // several parts
        assertTrue(w.parts.size > 1)
        assertEquals("ready", offer(w))
        val received = mutableListOf<SetupInbox.Entry>()
        assertEquals("received", sendAll(w, received = received))
        assertEquals(1, received.size)
        val e = inbox.get(w.tx)!!
        assertEquals(SetupInbox.State.WAITING, e.state)
        assertEquals(2_000, e.pkg.favorites.size)
        assertEquals("Pixel", e.peerName)
        assertEquals(listOf(w.tx), inbox.waiting().map { it.tx })
        assertEquals("waiting", inbox.status(peer, w.tx).optString("state"))
    }

    @Test fun onlyTheSenderSeesWhatHappened() {
        val w = wire()
        offer(w); sendAll(w)
        inbox.answer(w.tx, SetupInbox.State.APPLIED, "12 favorites added")
        val mine = inbox.status(peer, w.tx)
        assertEquals("applied", mine.optString("state"))
        assertEquals("12 favorites added", mine.optString("note"))
        assertEquals("gone", inbox.status(stranger, w.tx).optString("state"))
        assertTrue(inbox.waiting().isEmpty())
    }

    @Test fun malformedOffersAreRefused() {
        val w = wire()
        assertEquals("failed", inbox.offer(peer, "nothex", w.bytes.size, w.parts.size, w.sha, false).optString("state"))
        assertEquals("failed", inbox.offer(peer, w.tx, w.bytes.size, w.parts.size, "short", false).optString("state"))
        assertEquals("failed", inbox.offer(peer, w.tx, w.bytes.size, w.parts.size + 1, w.sha, false).optString("state"))
        assertEquals("failed", inbox.offer(peer, w.tx, 0, 0, w.sha, false).optString("state"))
        val tooBig = SetupWire.MAX_WIRE_BYTES + 1
        assertEquals("failed", inbox.offer(peer, w.tx, tooBig, (tooBig + SetupWire.CHUNK - 1) / SetupWire.CHUNK, w.sha, false).optString("state"))
    }

    @Test fun anImportHereOrAnotherDeliveryMakesItWait() {
        val w = wire()
        assertEquals("failed", offer(w, busy = true))
        assertEquals("ready", offer(w))
        val other = wire(tx = "2".repeat(32))
        assertEquals("failed", offer(other, from = stranger))
        now += SetupInbox.ASSEMBLY_TTL_MS + 1 // the first one stalled
        assertEquals("ready", offer(other, from = stranger))
    }

    @Test fun partsFromAnotherDeviceOrOutOfShapeAreRefused() {
        val w = wire(pkg(favorites = 2_000))
        offer(w)
        assertEquals("failed", inbox.part(stranger, w.tx, 0, SetupWire.b64(w.parts[0]), "x") {}.optString("state"))
        assertEquals("failed", inbox.part(peer, w.tx, w.parts.size, SetupWire.b64(w.parts[0]), "x") {}.optString("state"))
        assertEquals("failed", inbox.part(peer, w.tx, 0, SetupWire.b64(w.parts[0].copyOf(10)), "x") {}.optString("state"))
        assertEquals("failed", inbox.part(peer, w.tx, 0, "%%%not base64%%%", "x") {}.optString("state"))
        // The same part twice is fine; a different one in its place is not.
        assertEquals("more", inbox.part(peer, w.tx, 0, SetupWire.b64(w.parts[0]), "x") {}.optString("state"))
        assertEquals("more", inbox.part(peer, w.tx, 0, SetupWire.b64(w.parts[0]), "x") {}.optString("state"))
        val swapped = w.parts[0].copyOf().also { it[0] = (it[0] + 1).toByte() }
        assertEquals("failed", inbox.part(peer, w.tx, 0, SetupWire.b64(swapped), "x") {}.optString("state"))
    }

    @Test fun aDamagedSetupIsNotKept() {
        val w = wire()
        val bad = Wire(w.tx, w.bytes, w.parts, "f".repeat(64))
        assertEquals("ready", offer(bad))
        assertEquals("failed", sendAll(bad))
        assertNull(inbox.get(w.tx))
        // The same delivery can't be offered again afterwards.
        assertEquals("failed", offer(w))
    }

    @Test fun aSecondDeliveryWithTheSameIdIsRefused() {
        val w = wire()
        offer(w); sendAll(w)
        assertEquals("failed", offer(w))
    }

    @Test fun aDeliveryThatStallsIsDropped() {
        val w = wire(pkg(favorites = 2_000))
        offer(w)
        inbox.part(peer, w.tx, 0, SetupWire.b64(w.parts[0]), "x") {}
        now += SetupInbox.ASSEMBLY_TTL_MS + 1
        assertEquals("failed", inbox.part(peer, w.tx, 1, SetupWire.b64(w.parts[1]), "x") {}.optString("state"))
        assertEquals("failed", inbox.part(peer, w.tx, 1, SetupWire.b64(w.parts[1]), "x") {}.optString("state"))
    }

    @Test fun notASetupOrAZipBombIsRefused() {
        val junk = SetupWire.gzip("""{"format":"something-else"}""")
        val w = Wire("3".repeat(32), junk, SetupWire.parts(junk), SetupWire.sha256(junk))
        offer(w)
        assertEquals("failed", sendAll(w))
        assertNull(inbox.get(w.tx))

        val huge = SetupWire.gzip(" ".repeat(SetupCodec.MAX_BYTES + 10))
        assertNull(SetupWire.gunzip(huge))
        assertNull(SetupWire.gunzip(byteArrayOf(1, 2, 3)))
    }

    @Test fun onlyAFewWaitAndOldOnesExpire() {
        repeat(SetupInbox.MAX_WAITING + 2) { i ->
            val w = wire(tx = "%032x".format(i + 10))
            offer(w); sendAll(w)
            now += 1_000
        }
        assertEquals(SetupInbox.MAX_WAITING, inbox.waiting().size)
        now += SetupInbox.KEEP_MS + 1
        assertTrue(inbox.waiting().isEmpty())
    }

    @Test fun aMaximumPartFitsInsideOneSealedMessageAndCantBeReplayed() {
        val msg = JSONObject().put("t", SetupWire.PART).put("tx", "f".repeat(32)).put("i", SetupWire.MAX_PARTS - 1)
            .put("d", SetupWire.b64(ByteArray(SetupWire.CHUNK) { 0x7f }))
        assertTrue(msg.toString().toByteArray().size <= HandoffProtocol.MAX_MESSAGE_BYTES)
        val at = 5_000_000L
        val body = HandoffEnvelope.seal(Fx.SECRET, Fx.PHONE_ID, Fx.TV_ID, "POST", "/handoff/setup-part", msg, at).toString()
        assertTrue(body.length <= HandoffProtocol.MAX_ENVELOPE_BYTES)
        val replay = ReplayGuard()
        val first = HandoffEnvelope.open(body, Fx.TV_ID, "POST", "/handoff/setup-part", at, { listOf(Fx.SECRET) }, replay)
        assertTrue(first is HandoffEnvelope.OpenResult.Ok)
        val again = HandoffEnvelope.open(body, Fx.TV_ID, "POST", "/handoff/setup-part", at, { listOf(Fx.SECRET) }, replay)
        assertTrue(again is HandoffEnvelope.OpenResult.Refused)
        val wrongKey = HandoffEnvelope.open(body, Fx.TV_ID, "POST", "/handoff/setup-part", at, { listOf(Fx.OTHER_SECRET) }, ReplayGuard())
        assertTrue(wrongKey is HandoffEnvelope.OpenResult.Refused)
        assertTrue(SetupWire.TYPES.all { it in HandoffProtocol.MESSAGE_TYPES })
    }

    @Test fun theLargestAllowedSetupStillHasABoundedPartCount() {
        assertNotNull(SetupWire.MAX_PARTS)
        assertTrue(SetupWire.MAX_PARTS <= 200)
    }
}
