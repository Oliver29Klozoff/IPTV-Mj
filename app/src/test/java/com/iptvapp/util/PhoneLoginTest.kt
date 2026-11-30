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
    fun aServerPastedWithoutHttpGetsIt() {
        assertEquals("http://provider.tv:8080", PhoneLoginServer.parseLogin(form("provider.tv:8080/", "jan", "x"))?.serverUrl)
        assertEquals("https://p.example", PhoneLoginServer.parseLogin(form(" \"https://p.example\"\n", " jan ", "x"))?.serverUrl)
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
}
