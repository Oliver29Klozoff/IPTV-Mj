package com.iptvapp.util

import com.iptvapp.util.CredentialParser.Field
import com.iptvapp.util.CredentialParser.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialParserTest {

    private fun parse(text: String) = CredentialParser.parse(text)

    @Test
    fun providerWelcomeMessage() {
        val r = parse(
            """
            Thank you for your order! 🎉
            Here are your login details:

            🌐 Server URL: http://line.provider.tv:8080
            👤 Username: jan123
            🔑 Password: Xy7#pq!2
            Expiry: 2027-01-01
            Max connections: 2
            Download our app at https://provider.tv/app
            """.trimIndent()
        )
        assertEquals(Kind.LOGIN, r.kind)
        assertEquals("http://line.provider.tv:8080", r.server)
        assertEquals("jan123", r.username)
        assertEquals("Xy7#pq!2", r.password)
        assertTrue(r.missing.isEmpty())
        assertTrue(r.ambiguous.isEmpty())
    }

    @Test
    fun labelVariantsAndSeparators() {
        val r = parse("HOST = provider.tv:25461\nuser name - jan\nPWD=secret")
        assertEquals("provider.tv:25461", r.server)
        assertEquals("jan", r.username)
        assertEquals("secret", r.password)
        val p = parse("Portal: http://p.tv\nLogin: jan\nPass: x1")
        assertEquals("http://p.tv", p.server)
        assertEquals("jan", p.username)
        assertEquals("x1", p.password)
    }

    @Test
    fun valueOnTheLineAfterItsLabel() {
        val r = parse("Username:\njan\nPassword:\n  s3cret  \nServer:\nhttp://p.tv")
        assertEquals("jan", r.username)
        assertEquals("s3cret", r.password)
        assertEquals("http://p.tv", r.server)
    }

    @Test
    fun severalLabelsOnOneLine() {
        val r = parse("Username: jan Password: abc123 URL: http://p.tv:80")
        assertEquals("jan", r.username)
        assertEquals("abc123", r.password)
        assertEquals("http://p.tv:80", r.server)
    }

    @Test
    fun whatsAppBoldAroundValues() {
        val r = parse("*Username:* *jan*\n*Password:* *pa*ss*\nServer: *p.tv:8080*")
        assertEquals("jan", r.username)
        // Passwords are kept exactly: stars could be part of them.
        assertEquals("*pa*ss*", r.password)
        assertEquals("p.tv:8080", r.server)
    }

    @Test
    fun xtreamPlaylistLinkGivesAllThree() {
        val r = parse("Your M3U: http://p.tv:8080/get.php?username=jan&password=p%40ss&type=m3u_plus&output=ts")
        assertEquals(Kind.LOGIN, r.kind)
        assertEquals("http://p.tv:8080", r.server)
        assertEquals("jan", r.username)
        assertEquals("p@ss", r.password)
    }

    @Test
    fun punctuationAtTheEndOfALoginLinkIsPartOfThePassword() {
        assertEquals("secret!", parse("http://p.tv/get.php?username=jan&password=secret!").password)
        assertEquals("pw.", parse("Link: http://p.tv/get.php?username=jan&password=pw.").password)
        assertEquals("ab'cd", parse("http://p.tv/get.php?username=jan&password=ab'cd").password)
        assertEquals("ab'cd", parse("Link: 'http://p.tv/get.php?username=jan&password=ab'cd'").password)
        val labeled = parse("Server: 'http://provider.tv/get.php?username=user&password=secret'")
        assertEquals("secret", labeled.password)
        assertTrue(labeled.ambiguous.isEmpty())
        // Other links still lose sentence punctuation after them.
        assertEquals("http://p.tv/list.m3u", parse("Your playlist is http://p.tv/list.m3u.").m3uUrl)
    }

    @Test
    fun linkWithBasePathKeepsIt() {
        val r = parse("http://p.tv/iptv/player_api.php?username=jan&password=x")
        assertEquals("http://p.tv/iptv", r.server)
    }

    @Test
    fun linkAndLabelsThatAgreeAreNotAmbiguous() {
        val r = parse(
            "Server: p.tv:8080\nUsername: jan\nPassword: x\nM3U: http://p.tv:8080/get.php?username=jan&password=x&type=m3u"
        )
        assertTrue(r.ambiguous.isEmpty())
        assertEquals("http://p.tv:8080", r.server)
        assertEquals("jan", r.username)
        assertEquals("x", r.password)
    }

    @Test
    fun conflictingValuesAreLeftEmptyNotGuessed() {
        val r = parse("Username: jan\nPassword: one\nPassword: two\nServer: a.tv\nServer: b.tv")
        assertEquals("jan", r.username)
        assertNull(r.password)
        assertNull(r.server)
        assertEquals(setOf(Field.PASSWORD, Field.SERVER), r.ambiguous)
        assertEquals(setOf(Field.PASSWORD, Field.SERVER), r.missing)
    }

    @Test
    fun missingFieldsAreReported() {
        val r = parse("Username: jan\nPassword: x")
        assertEquals(Kind.LOGIN, r.kind)
        assertEquals(setOf(Field.SERVER), r.missing)
    }

    @Test
    fun plainPlaylistLinkIsAnM3uNotAServer() {
        val r = parse("http://lists.example.com/my/playlist.m3u8")
        assertEquals(Kind.M3U, r.kind)
        assertEquals("http://lists.example.com/my/playlist.m3u8", r.m3uUrl)
        assertNull(r.server)
        val labeled = parse("Playlist: http://lists.example.com/abc")
        assertEquals(Kind.M3U, labeled.kind)
    }

    @Test
    fun aLoneAddressIsTheServer() {
        val r = parse("  provider.tv:8080  ")
        assertEquals(Kind.LOGIN, r.kind)
        assertEquals("provider.tv:8080", r.server)
        assertEquals(setOf(Field.USERNAME, Field.PASSWORD), r.missing)
    }

    @Test
    fun ordinaryTextIsNothing() {
        assertEquals(Kind.NOTHING, parse("Hello, see you tomorrow at 8!").kind)
        assertEquals(Kind.NOTHING, parse("").kind)
        assertEquals(Kind.NOTHING, parse("hello").kind)
        // Words that merely start like labels are not labels.
        assertEquals(Kind.NOTHING, parse("Userland is great\nPassport: ready").kind)
    }

    @Test
    fun specialCharactersInPasswordsSurvive() {
        val r = parse("Username: jan\nPassword: p@ss w:rd=\"x\"&<>\\")
        assertEquals("p@ss w:rd=\"x\"&<>\\", r.password)
        val quoted = parse("Password: \"  spaced  \"")
        assertEquals("  spaced  ", quoted.password)
    }

    @Test
    fun oversizedInputIsRefusedWhole() {
        val r = parse("Username: jan\n" + "x".repeat(CredentialParser.MAX_INPUT_CHARS))
        assertEquals(Kind.TOO_LONG, r.kind)
        assertNull(r.username)
    }

    @Test
    fun malformedLinksAreIgnored() {
        assertEquals(Kind.NOTHING, parse("http://p.tv/get.php?username=&password=").kind)
        assertNull(CredentialParser.loginLink("http://p.tv/get.php"))
        assertNull(CredentialParser.loginLink("ftp://p.tv/get.php?username=a&password=b"))
        assertNull(CredentialParser.loginLink("http:///get.php?username=a&password=b"))
        assertNull(CredentialParser.loginLink("http://p.tv/index.html?username=a&password=b"))
    }

    @Test
    fun shareCodeIsDecodedThroughTheGivenDecoder() {
        val code = "mktv://restore?d=eyJzIjoiaHR0cDovL3AudHYiLCJ1IjoiamFuIiwicCI6IngifQ"
        val r = CredentialParser.parse(code) { raw ->
            if (raw == code) CredentialParser.ShareLogin("http://p.tv", "jan", "x") else null
        }
        assertEquals(Kind.SHARE_CODE, r.kind)
        assertEquals("http://p.tv", r.server)
        assertEquals("jan", r.username)
        assertEquals("x", r.password)
        // An mktv:// link that doesn't decode is nothing, not a server.
        assertEquals(Kind.NOTHING, CredentialParser.parse("mktv://restore?d=bad") { null }.kind)
    }

    @Test
    fun resultsNeverPrintValues() {
        val r = parse("Server: p.tv\nUsername: jan\nPassword: topsecret")
        val text = r.toString() + CredentialParser.ShareLogin("p.tv", "jan", "topsecret").toString()
        assertFalse(text.contains("topsecret"))
        assertFalse(text.contains("jan"))
        assertFalse(text.contains("p.tv"))
    }

    @Test
    fun descriptionsNameFieldsNotValues() {
        val r = parse("Username: jan\nPassword: topsecret")
        val text = CredentialParser.describe(r, "tap Connect")
        assertTrue(text.contains("server address"))
        assertFalse(text.contains("topsecret"))
        assertTrue(CredentialParser.describe(parse("Server: p.tv\nUsername: a\nPassword: b"), "tap Connect").contains("tap Connect"))
    }
}
