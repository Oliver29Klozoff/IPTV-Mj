package com.iptvapp.support

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Family Support's codes, keys, message checks and redaction. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SupportSecurityTest {

    @Test
    fun codesAreNineDigitsAndNormalize() {
        repeat(50) {
            val c = SupportCrypto.newCode()
            assertTrue(c, c.length == 9 && c.all { it.isDigit() })
        }
        assertEquals("482913507", SupportCrypto.normalizeCode(" 482 913 507 "))
        assertEquals("482913507", SupportCrypto.normalizeCode("482-913-507"))
        assertEquals("482913507", SupportCrypto.normalizeCode(SupportCrypto.qrText("482913507")))
        assertNull(SupportCrypto.normalizeCode("48291350"))
        assertNull(SupportCrypto.normalizeCode("4829135070"))
        assertNull(SupportCrypto.normalizeCode("48291350x"))
        assertNull(SupportCrypto.normalizeCode("https://evil.example/482913507"))
        assertEquals("482 913 507", SupportCrypto.formatCode("482913507"))
    }

    @Test
    fun sessionIdIsAHashThatHidesTheCode() {
        val id = SupportCrypto.sessionId("482913507")
        assertTrue(Regex("^[0-9a-f]{64}$").matches(id))
        assertEquals(id, SupportCrypto.sessionId("482913507"))
        assertNotEquals(id, SupportCrypto.sessionId("482913508"))
        assertFalse(id.contains("482913507"))
        // The rules compute the member tag the same way (firestore-tests check the match).
        assertEquals("9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08", SupportCrypto.memberTag("test"))
    }

    @Test
    fun bothDevicesGetTheSameKeysAndCheckNumber() {
        val r = SupportCrypto.newKeyPair()
        val h = SupportCrypto.newKeyPair()
        val rHex = SupportCrypto.publicHex(r)
        val hHex = SupportCrypto.publicHex(h)
        assertTrue(Regex("^04[0-9a-f]{128}$").matches(rHex))
        val sid = SupportCrypto.sessionId("123456789")
        val kr = SupportCrypto.keys(r, hHex, "123456789", sid, rHex, hHex)!!
        val kh = SupportCrypto.keys(h, rHex, "123456789", sid, rHex, hHex)!!
        assertEquals(kr.checkNumber, kh.checkNumber)
        assertTrue(Regex("^\\d{4}$").matches(kr.checkNumber))
        assertTrue(kr.recipientToHelper.contentEquals(kh.recipientToHelper))
        assertFalse(kr.recipientToHelper.contentEquals(kr.helperToRecipient))
        // The code is part of the key: the right keys with the wrong code don't match.
        val wrongCode = SupportCrypto.keys(h, rHex, "123456780", sid, rHex, hHex)!!
        assertFalse(kr.recipientToHelper.contentEquals(wrongCode.recipientToHelper))
    }

    @Test
    fun anOutsiderWithTheCodeCannotOpenMessages() {
        val r = SupportCrypto.newKeyPair(); val h = SupportCrypto.newKeyPair(); val m = SupportCrypto.newKeyPair()
        val rHex = SupportCrypto.publicHex(r); val hHex = SupportCrypto.publicHex(h)
        val sid = SupportCrypto.sessionId("123456789")
        val kh = SupportCrypto.keys(h, rHex, "123456789", sid, rHex, hHex)!!
        val wire = SupportCrypto.seal(kh.helperToRecipient, sid, 'h', 1, "{\"t\":\"ping\"}", 1000)
        val km = SupportCrypto.keys(m, rHex, "123456789", sid, rHex, hHex)!!
        assertNull(SupportCrypto.open(km.helperToRecipient, sid, wire))
        assertNotNull(SupportCrypto.open(kh.helperToRecipient, sid, wire))
    }

    @Test
    fun aChangedOrMovedMessageIsRefused() {
        val key = ByteArray(32) { it.toByte() }
        val sid = SupportCrypto.sessionId("111111111")
        val w = SupportCrypto.seal(key, sid, 'h', 3, "{\"t\":\"ping\"}", 5000)
        assertNotNull(SupportCrypto.open(key, sid, w))
        val flipped = w.cipherHex.replaceRange(0, 1, if (w.cipherHex[0] == 'a') "b" else "a")
        assertNull(SupportCrypto.open(key, sid, w.copy(cipherHex = flipped)))
        assertNull(SupportCrypto.open(key, sid, w.copy(seq = 4)))
        assertNull(SupportCrypto.open(key, sid, w.copy(from = 'r')))
        assertNull(SupportCrypto.open(key, sid, w.copy(sentAtMs = 5001)))
        assertNull(SupportCrypto.open(key, sid, w.copy(id = "0".repeat(32))))
        assertNull(SupportCrypto.open(key, SupportCrypto.sessionId("222222222"), w))
    }

    @Test
    fun aPublicKeyOffTheCurveIsRefused() {
        val pair = SupportCrypto.newKeyPair()
        val good = SupportCrypto.publicHex(pair)
        val params = (pair.public as java.security.interfaces.ECPublicKey).params
        assertNotNull(SupportCrypto.parsePublic(good, params))
        val bad = good.substring(0, 129) + (if (good.last() == '0') "1" else "0")
        assertNull(SupportCrypto.parsePublic(bad, params))
        assertNull(SupportCrypto.parsePublic("04" + "0".repeat(128), params))
        assertNull(SupportCrypto.parsePublic("not a key", params))
        assertNull(SupportCrypto.keys(pair, bad, "123456789", "s", good, bad))
    }

    @Test
    fun helperNameIsSealedAndCleaned() {
        val r = SupportCrypto.newKeyPair(); val h = SupportCrypto.newKeyPair()
        val rHex = SupportCrypto.publicHex(r); val hHex = SupportCrypto.publicHex(h)
        val sid = SupportCrypto.sessionId("123456789")
        val kh = SupportCrypto.keys(h, rHex, "123456789", sid, rHex, hHex)!!
        val sealed = SupportCrypto.sealName(kh, sid, "Mike")
        assertTrue(sealed.length in 56..424)
        assertFalse(sealed.contains("Mike"))
        val kr = SupportCrypto.keys(r, hHex, "123456789", sid, rHex, hHex)!!
        assertEquals("Mike", SupportCrypto.openName(kr, sid, sealed))
        assertEquals((96 + 16) * 2 + 24, SupportCrypto.sealName(kh, sid, "🙂".repeat(24)).length)
        assertEquals("Mike O'Neil", SupportText.name("  Mike O'Neil!\u202e "))
        assertEquals(24, SupportText.name("A".repeat(60)).length)
        assertEquals("", SupportText.name("<<>>"))
    }

    @Test
    fun textIsScrubbedOfAddressesLoginsAndTokens() {
        val raw = "Open http://line.trex.example:8080/live/joe/secret/1.ts then call 192.168.1.20:8000, " +
            "mail joe@example.com, username=joe password=hunter2 token: abc " +
            "key eyJhbGciOiJIUzI1NiJ9abcdefghijklmnop and cdn.provider.tv/path\u202e"
        val clean = SupportText.clean(raw, 1000)
        for (bad in listOf("trex", "joe", "secret", "192.168", "example.com", "hunter2", "eyJhbGci", "provider.tv", "\u202e")) {
            assertFalse("$bad left in: $clean", clean.contains(bad))
        }
        assertEquals("Refresh the guide.", SupportText.clean("Refresh the guide.", 100))
        assertEquals("NVIDIA SHIELD Android TV", SupportText.clean("NVIDIA SHIELD Android TV", 100))
        assertEquals("8.39 (677)", SupportText.clean("8.39 (677)", 100))
        assertEquals(10, SupportText.clean("x".repeat(50) + " y", 10).length)
    }

    @Test
    fun onlyTheRightSideMaySendEachMessage() {
        assertNotNull(SupportMessage.parse("""{"t":"ask","id":"0123abcd","a":"refresh_guide"}""", 'h'))
        assertNull(SupportMessage.parse("""{"t":"ask","id":"0123abcd","a":"refresh_guide"}""", 'r'))
        assertNull(SupportMessage.parse("""{"t":"ask","id":"0123abcd","a":"factory_reset"}""", 'h'))
        assertNull(SupportMessage.parse("""{"t":"ask","id":"x","a":"refresh_guide"}""", 'h'))
        assertNull(SupportMessage.parse("""{"t":"diag","report":{}}""", 'h'))
        assertNotNull(SupportMessage.parse("""{"t":"diag","report":{}}""", 'r'))
        assertNull(SupportMessage.parse("""{"t":"result","id":"0123abcd","o":"done","text":"x"}""", 'h'))
        assertNull(SupportMessage.parse("""{"t":"shell","cmd":"rm -rf /"}""", 'h'))
        assertNull(SupportMessage.parse("not json", 'h'))
        assertNull(SupportMessage.parse("""{"t":"note","text":"   "}""", 'h'))
        val note = SupportMessage.parse("""{"t":"note","text":"${"a".repeat(900)}"}""", 'h') as SupportMessage.Note
        assertTrue(note.text.length <= SupportMessage.MAX_NOTE)
    }

    @Test
    fun noDestructiveActionExists() {
        val names = SupportAction.entries.joinToString(" ") { it.wire + " " + it.button }.lowercase()
        for (bad in listOf("delete", "reset", "password", "login", "logout", "remove", "clear", "uninstall")) {
            assertFalse(bad, names.contains(bad))
        }
    }

    @Test
    fun aReportCarriesOnlyItsOwnFieldsAndIsCleaned() {
        val o = sampleReport().toJson()
            .put("serverUrl", "http://line.example:8080")
            .put("password", "hunter2")
            .put("history", "Channel 4, Channel 5")
        o.getJSONArray("providers").getJSONObject(0).put("status", "answering at http://line.example:8080/player_api.php?username=joe&password=x")
        val back = SupportReport.fromJson(JSONObject(o.toString()))
        val again = back.toJson().toString()
        for (bad in listOf("line.example", "hunter2", "serverUrl", "history", "joe", "player_api")) {
            assertFalse("$bad in $again", again.contains(bad))
        }
        assertEquals(sampleReport().channels, back.channels)
        assertEquals("Main provider", back.providers.single().label)
    }

    @Test
    fun dashboardFlagsWhatNeedsAttention() {
        val now = 1_800_000_000_000L
        val lines = sampleReport().copy(internetOk = false, guideUntil = now + 60_000L, guideRefreshedAt = 0L)
            .lines(now) { "t" }
        assertTrue(lines.first { it.label == "Internet" }.warn)
        assertTrue(lines.first { it.label == "Guide runs until" }.warn)
        assertEquals("never", lines.first { it.label == "Guide last refreshed" }.value)
        assertFalse(lines.first { it.label == "MKTV" }.warn)
    }

    companion object {
        fun sampleReport() = SupportReport(
            app = "8.39 (677)", device = "NVIDIA SHIELD Android TV", android = "11 (API 30)",
            internet = "Ethernet, online", internetOk = true,
            providers = listOf(SupportReport.Provider("Main provider", "Answering (240 ms)", true, 1_799_990_000_000L, 1_800_100_000_000L)),
            channels = 1234, guideRefreshedAt = 1_799_990_000_000L, guideAutoRefresh = "Every 12 h",
            guideUntil = 1_800_100_000_000L, playback = "Playing", playbackOk = true,
            stalls24h = 1, retries24h = 2, storageFree = "3.2 GB", collectedAt = 1_800_000_000_000L,
        )
    }
}
