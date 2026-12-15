package com.iptvapp.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PhoneLoginTest {

    private fun form(s: String, u: String, p: String) =
        listOf("s" to s, "u" to u, "p" to p).joinToString("&") { (k, v) -> "$k=" + java.net.URLEncoder.encode(v, "UTF-8") }

    @Test
    fun aFilledInFormBecomesALogin() {
        assertEquals(
            PhoneLoginServer.Login("http://provider.tv:8080", "jan", "p@ss&word=1"),
            PhoneLoginServer.parseLogin(form("http://provider.tv:8080", "jan", "p@ss&word=1"))
        )
    }

    @Test
    fun aServerWithoutHttpIsKeptForTheTvToChooseHttpsOrHttp() {
        // The TV's login (ServerAddress) decides https / http; the phone page doesn't guess.
        assertEquals("provider.tv:8080", PhoneLoginServer.parseLogin(form("provider.tv:8080/", "jan", "x"))?.serverUrl)
        assertEquals("https://p.example", PhoneLoginServer.parseLogin(form(" \"https://p.example\"\n", " jan ", "x"))?.serverUrl)
        assertEquals("http://p.tv:8080/base", PhoneLoginServer.parseLogin(form("http://p.tv:8080/base/", "jan", "x"))?.serverUrl)
    }

    @Test
    fun refusalsSayWhichFieldIsWrong() {
        assertEquals(null, PhoneLoginServer.problemWith(form("p.tv", "jan", "x")))
        assert(PhoneLoginServer.problemWith(form("p.tv:99999", "jan", "x"))!!.contains("port"))
        assert(PhoneLoginServer.problemWith(form("p.tv", "", "x"))!!.contains("username"))
        assert(PhoneLoginServer.problemWith(form("p.tv", "jan", ""))!!.contains("password"))
    }

    // ── The phone page's session ─────────────────────────────────────────────────────────

    private var now = 1_000_000L
    private fun server() = PhoneLoginServer(ttlMs = 15 * 60_000L, clock = { now })
    private fun post(s: PhoneLoginServer, body: String, path: String = s.path) = s.respond("POST", path, body)
    private fun text(r: LanFormServer.Reply) = String(r.body, Charsets.UTF_8)
    private val good get() = form("p.tv:8080", "jan", "secret") + "&js=1"

    @Test
    fun aWrongPathIsNotFoundAndNothingIsDelivered() {
        val s = server()
        val r = post(s, good, "/0123456789abcdef0123456789abcdef")
        assertEquals("404 Not Found", r.status)
        assertNull(r.deliver)
        assertEquals("404 Not Found", s.respond("GET", "/", null).status)
        // A guess at the status page is no better.
        assertEquals("404 Not Found", s.respond("GET", "/0123456789abcdef0123456789abcdef/status", null).status)
    }

    @Test
    fun aGoodSendIsDeliveredOnceAndFurtherSendsWaitForTheOutcome() {
        val s = server()
        val first = post(s, good)
        assertEquals("200 OK", first.status)
        assertEquals(PhoneLoginServer.Login("p.tv:8080", "jan", "secret"), first.deliver)
        assertEquals(LanFormServer.State.WORKING, s.state)
        val second = post(s, good)
        assertEquals("409 Conflict", second.status)
        assertNull(second.deliver)
        // The TV couldn't sign in: the phone may fix it and send again.
        s.markFailed("Username or password not accepted.")
        assert(text(s.respond("GET", s.path + "/status", null)).contains("\"state\":\"failed\""))
        assertEquals("200 OK", post(s, good).status)
    }

    @Test
    fun aUsedSessionRefusesEverything() {
        val s = server()
        post(s, good)
        s.markDone("Signed in.")
        val again = post(s, good)
        assertEquals("410 Gone", again.status)
        assertNull(again.deliver)
        assertEquals("410 Gone", s.respond("GET", s.path, null).status)
        assert(text(s.respond("GET", s.path + "/status", null)).contains("\"state\":\"done\""))
    }

    @Test
    fun theSessionExpires() {
        val s = server()
        assertEquals("200 OK", s.respond("GET", s.path, null).status)
        now += 15 * 60_000L
        assertEquals(true, s.isExpired())
        val late = post(s, good)
        assertEquals("410 Gone", late.status)
        assertNull(late.deliver)
        assert(text(s.respond("GET", s.path + "/status", null)).contains("\"state\":\"expired\""))
    }

    @Test
    fun sendsAreLimitedPerSession() {
        val s = server()
        val bad = form("", "", "") + "&js=1"
        repeat(LanFormServer.MAX_POSTS) { assertEquals("400 Bad Request", post(s, bad).status) }
        val over = post(s, good)
        assertEquals("429 Too Many Requests", over.status)
        assertNull(over.deliver)
        assert(text(s.respond("GET", s.path + "/status", null)).contains("\"state\":\"locked\""))
    }

    @Test
    fun aTooLongSendGetsAClearAnswerThePageCanRead() {
        val s = server()
        val r = s.respond("POST", s.path + "?js=1", null, tooLong = true)
        assertEquals("400 Bad Request", r.status)
        assert(text(r).contains("too long"))
        assert(text(r).startsWith("{"))
        assertNull(r.deliver)
    }

    @Test
    fun aLongPasteFitsWhatTheTvReads() {
        val s = server()
        val page = text(s.respond("GET", s.path, null))
        assert(page.contains("maxlength=\"${PhoneLoginServer.PASTE_MAX_CHARS}\""))
        // Worst case, every character encodes to 9 bytes (%XX%XX%XX).
        val message = "Server: p.tv\nUsername: jan\nPassword: x\n" + "é".repeat(PhoneLoginServer.PASTE_MAX_CHARS - 40)
        val body = "a=parse&js=1&t=" + java.net.URLEncoder.encode(message, "UTF-8")
        assert(body.toByteArray().size <= 64 * 1024)
        assert(text(post(s, body)).contains("\"username\":\"jan\""))
    }

    @Test
    fun aBodyThatDidNotArriveWholeIsNeverUsed() {
        val s = server()
        val r = s.respond("POST", s.path, null)
        assertEquals("400 Bad Request", r.status)
        assertNull(r.deliver)
    }

    @Test
    fun pasteIsReadOnTheTvAndFieldsComeBackForChecking() {
        val s = server()
        val msg = "Server: p.tv:8080\nUsername: jan\nPassword: s3cret"
        val r = post(s, "a=parse&js=1&t=" + java.net.URLEncoder.encode(msg, "UTF-8"))
        val json = text(r)
        assertEquals("200 OK", r.status)
        assertNull("A paste is never treated as a send", r.deliver)
        assert(json.contains("\"server\":\"p.tv:8080\""))
        assert(json.contains("\"username\":\"jan\""))
        assert(json.contains("\"missing\":[]"))
        assertEquals(LanFormServer.State.WAITING, s.state)
        val partial = text(post(s, "a=parse&js=1&t=" + java.net.URLEncoder.encode("Username: jan", "UTF-8")))
        assert(partial.contains("\"s\"") && partial.contains("\"p\""))
    }

    @Test
    fun pastedValuesAreEscapedInThePage() {
        val s = server()
        val evil = "Username: \"><script>alert(1)</script>\nPassword: x</script>\nServer: p.tv"
        val page = text(post(s, "a=parse&t=" + java.net.URLEncoder.encode(evil, "UTF-8")))
        assertFalse(page.contains("<script>alert(1)"))
        assertFalse(page.contains("x</script>"))
        val json = text(post(s, "a=parse&js=1&t=" + java.net.URLEncoder.encode(evil, "UTF-8")))
        assertFalse(json.contains("</script>"))
    }

    @Test
    fun thePageHasThePasswordToggleAndLabels() {
        val s = server()
        val page = text(s.respond("GET", s.path, null))
        assert(page.contains("<label for=\"s\">Server address</label>"))
        assert(page.contains("<label for=\"p\">Password</label>"))
        assert(page.contains("id=\"show\""))
        assert(page.contains("aria-pressed"))
        assert(page.contains("Paste the whole message"))
        assert(page.contains("'" + s.path + "'"))
    }

    @Test
    fun responsesAreLockedDown() {
        assert(LanFormServer.CSP.contains("default-src 'none'"))
        assert(LanFormServer.CSP.contains("connect-src 'self'"))
        assert(LanFormServer.CSP.contains("frame-ancestors 'none'"))
        assert(LanFormServer.tokenMatches("/abc", "/abc"))
        assertFalse(LanFormServer.tokenMatches("/abd", "/abc"))
        assertFalse(LanFormServer.tokenMatches("/ab", "/abc"))
        assertEquals("\"a\\\"b\\u003c/x\\u003e\"", LanFormServer.jsonString("a\"b</x>"))
    }

    @Test
    fun eachSessionHasItsOwnPath() {
        assert(server().path != server().path)
        assertEquals(33, server().path.length)
    }

    @Test
    fun spacesPastedAroundTheLoginAreDropped() {
        val login = PhoneLoginServer.parseLogin(form("http://p.tv", "  jan\n", " secret "))
        assertEquals("jan", login?.username)
        assertEquals("secret", login?.password)
    }

    @Test
    fun missingServerOrUsernameOrABadAddressIsRefused() {
        assertNull(PhoneLoginServer.parseLogin(form("", "jan", "x")))
        assertNull(PhoneLoginServer.parseLogin(form("http://p.tv", "", "x")))
        assertNull(PhoneLoginServer.parseLogin(form("ftp://p.tv", "jan", "x")))
        assertNull(PhoneLoginServer.parseLogin(form("http://", "jan", "x")))
        assertNull(PhoneLoginServer.parseLogin("s=%ZZ&u=jan"))
        assertNull(PhoneLoginServer.parseLogin(""))
    }

    @Test
    fun punctuationAtTheEndsOfALoginIsKept() {
        val login = PhoneLoginServer.parseLogin(form("http://p.tv", "'jan\"", "<secret>"))
        assertEquals("'jan\"", login?.username)
        assertEquals("<secret>", login?.password)
    }

    @Test
    fun aMissingPasswordIsRefusedWhileThePhoneCanStillFixIt() {
        assertNull(PhoneLoginServer.parseLogin(form("http://p.tv", "jan", "")))
        assertNull(PhoneLoginServer.parseLogin(form("http://p.tv", "jan", "   ")))
    }

    @Test
    fun aLoginNeverPrintsItself() {
        val text = PhoneLoginServer.Login("http://p.tv", "jan", "secret").toString() +
            LoginShareCode.Login("http://p.tv", "jan", "secret").toString()
        assertFalse(text.contains("secret") || text.contains("jan") || text.contains("p.tv"))
    }

    @Test
    fun theShareCodeRoundTrips() {
        val code = LoginShareCode.encode("http://provider.tv:8080", "jan", "pässword/+=")
        assert(code.startsWith("mktv://restore?d="))
        assertEquals(LoginShareCode.Login("http://provider.tv:8080", "jan", "pässword/+="), LoginShareCode.decode(code))
        // The login screen's scanner also accepts the bare payload.
        assertEquals("jan", LoginShareCode.decode(code.substringAfter("d="))?.username)
    }

    @Test
    fun codesInTheOldPaddedFormStillRead() {
        val json = """{"s":"http://p.tv","u":"jan","p":"x"}"""
        val padded = android.util.Base64.encodeToString(json.toByteArray(), android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP)
        assertEquals("jan", LoginShareCode.decode("mktv://restore?d=$padded")?.username)
    }

    @Test
    fun otherCodesAreNotLogins() {
        assertNull(LoginShareCode.decode("https://example.com"))
        assertNull(LoginShareCode.decode("mktv://restore"))
        assertNull(LoginShareCode.decode("mktv://play/v2/12/abc"))
        val noUser = android.util.Base64.encodeToString("""{"s":"http://p.tv"}""".toByteArray(), android.util.Base64.URL_SAFE)
        assertNull(LoginShareCode.decode(noUser))
    }

    @Test
    fun aReplyThatNeverReachedThePhoneLetsItSendAgain() {
        val s = server()
        val lost = post(s, good)
        assertEquals(LanFormServer.State.WORKING, s.state)
        // The phone disconnected while the answer was being written: the login is never used.
        s.deliveryFailed(lost)
        assertEquals(LanFormServer.State.WAITING, s.state)
        assertEquals("200 OK", post(s, good).status)
    }

    @Test
    fun aFailedReplyWithoutAResultChangesNothing() {
        val s = server()
        post(s, good)
        val refused = post(s, good)
        assertNull(refused.deliver)
        s.deliveryFailed(refused)
        assertEquals(LanFormServer.State.WORKING, s.state)
        s.markDone("Signed in.")
        s.deliveryFailed(post(s, good))
        assertEquals(LanFormServer.State.DONE, s.state)
    }
}
