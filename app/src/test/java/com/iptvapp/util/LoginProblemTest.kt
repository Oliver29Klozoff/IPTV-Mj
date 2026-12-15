package com.iptvapp.util

import com.google.gson.Gson
import com.iptvapp.data.api.XtreamAuthResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

class LoginProblemTest {

    private fun answer(json: String): XtreamAuthResponse = Gson().fromJson(json, XtreamAuthResponse::class.java)

    private fun problemFor(json: String): LoginProblem? = try {
        checkLoginAnswer(answer(json))
        null
    } catch (e: ProviderLoginException) {
        e.problem
    }

    private val active = """{"user_info":{"username":"jan","password":"x","status":"Active","auth":1,
        "exp_date":"1900000000","is_trial":"0","active_cons":"0","max_connections":"1","allowed_output_formats":["ts"]},
        "server_info":{"url":"p.tv","port":"80"}}"""

    @Test
    fun anActiveAccountIsAccepted() {
        assertEquals(null, problemFor(active))
        assertEquals(null, problemFor(active.replace("\"Active\"", "\"active\"")))
    }

    @Test
    fun authZeroIsAWrongLoginNotAnInactiveAccount() {
        // What Xtream panels send for a wrong username or password.
        assertEquals(LoginProblem.BAD_CREDENTIALS, problemFor("""{"user_info":{"auth":0}}"""))
        assertEquals(LoginProblem.BAD_CREDENTIALS, problemFor("""{"user_info":{"auth":"0"}}"""))
        assertEquals(LoginProblem.BAD_CREDENTIALS, problemFor("""{"user_info":{"auth":false}}"""))
    }

    @Test
    fun anExpiredAccountSaysSoWithTheProvidersWord() {
        val e = try {
            checkLoginAnswer(answer(active.replace("\"Active\"", "\"Expired\"")))
            fail(); return
        } catch (e: ProviderLoginException) { e }
        assertEquals(LoginProblem.ACCOUNT_INACTIVE, e.problem)
        assertEquals("Expired", e.detail)
        assertEquals(LoginProblem.ACCOUNT_INACTIVE, problemFor(active.replace("\"Active\"", "\"Banned\"")))
    }

    @Test
    fun answersWithoutAnAccountAreNotBlamedOnThePassword() {
        assertEquals(LoginProblem.UNEXPECTED_RESPONSE, problemFor("{}"))
        assertEquals(LoginProblem.UNEXPECTED_RESPONSE, problemFor("""{"user_info":{}}"""))
        // Signed in (auth 1) but no status: treated as refused, it can't be confirmed.
        assertEquals(LoginProblem.BAD_CREDENTIALS, problemFor("""{"user_info":{"auth":1}}"""))
    }

    @Test
    fun providerStatusWordsAreCleaned() {
        assertEquals("Expired", LoginProblem.statusWord("Expired"))
        assertEquals("scriptalertscript", LoginProblem.statusWord("<script>alert(1)</script>"))
        assertEquals(null, LoginProblem.statusWord("123"))
        assertTrue(LoginProblem.statusWord("x".repeat(100))!!.length <= 24)
    }

    @Test
    fun httpStatusesOnlyBlameWhatTheyProve() {
        // 401/403 usually come from a proxy or block in front of the panel, not the password.
        assertEquals(LoginProblem.ACCESS_DENIED, LoginProblem.forHttpStatus(401))
        assertEquals(LoginProblem.ACCESS_DENIED, LoginProblem.forHttpStatus(403))
        assertEquals(LoginProblem.ACCESS_DENIED, LoginProblem.forHttpStatus(451))
        assertEquals(LoginProblem.INVALID_ADDRESS, LoginProblem.forHttpStatus(404))
        assertEquals(LoginProblem.SERVER_ERROR, LoginProblem.forHttpStatus(503))
        assertEquals(LoginProblem.UNEXPECTED_RESPONSE, LoginProblem.forHttpStatus(302))
    }

    @Test
    fun exceptionsAreClassifiedThroughTheirCauses() {
        assertEquals(LoginProblem.DNS, LoginProblem.classify(UnknownHostException("p.tv"), online = true))
        assertEquals(LoginProblem.NO_INTERNET, LoginProblem.classify(UnknownHostException("p.tv"), online = false))
        assertEquals(LoginProblem.TIMEOUT, LoginProblem.classify(SocketTimeoutException(), online = true))
        assertEquals(LoginProblem.TLS, LoginProblem.classify(SSLHandshakeException("x"), online = true))
        assertEquals(LoginProblem.TLS, LoginProblem.classify(SSLPeerUnverifiedException("x"), online = true))
        assertEquals(LoginProblem.TLS, LoginProblem.classify(IOException("wrapped", CertificateException("x")), online = true))
        assertEquals(LoginProblem.CONNECTION_FAILED, LoginProblem.classify(ConnectException("refused"), online = true))
        assertEquals(LoginProblem.NO_INTERNET, LoginProblem.classify(ConnectException("refused"), online = false))
        assertEquals(LoginProblem.INVALID_ADDRESS, LoginProblem.classify(com.google.gson.JsonSyntaxException("x"), online = true))
        assertEquals(LoginProblem.INVALID_ADDRESS, LoginProblem.classify(IllegalStateException("Expected BEGIN_OBJECT but was STRING"), online = true))
        assertEquals(LoginProblem.TIMEOUT, LoginProblem.classify(java.io.InterruptedIOException("timeout"), online = true))
        assertEquals(LoginProblem.UNKNOWN, LoginProblem.classify(RuntimeException("?"), online = true))
        // A provider's answer proves there is a connection, whatever the network check says.
        assertEquals(LoginProblem.BAD_CREDENTIALS, LoginProblem.classify(ProviderLoginException(LoginProblem.BAD_CREDENTIALS), online = false))
    }

    @Test
    fun onlyNonSecurityFailuresAllowTheHttpFallback() {
        assertFalse(LoginProblem.TLS.allowsHttpFallback)
        assertFalse(LoginProblem.BAD_CREDENTIALS.allowsHttpFallback)
        assertFalse(LoginProblem.ACCOUNT_INACTIVE.allowsHttpFallback)
        assertFalse(LoginProblem.DNS.allowsHttpFallback)
        assertFalse(LoginProblem.NO_INTERNET.allowsHttpFallback)
        assertTrue(LoginProblem.CONNECTION_FAILED.allowsHttpFallback)
        assertTrue(LoginProblem.TIMEOUT.allowsHttpFallback)
        assertTrue(LoginProblem.INVALID_ADDRESS.allowsHttpFallback)
    }

    @Test
    fun messagesNeverRepeatTheErrorText() {
        val secret = "http://p.tv/player_api.php?username=jan&password=topsecret"
        val p = LoginProblem.classify(IOException(secret), online = true)
        assertFalse(p.title.contains("topsecret") || p.message.contains("topsecret"))
        for (problem in LoginProblem.values()) {
            assertTrue(problem.title.isNotBlank() && problem.message.isNotBlank())
            assertFalse(problem.message.contains("Xtream") || problem.message.contains("EPG") || problem.message.contains("XMLTV"))
        }
        assertFalse(ProviderLoginException(LoginProblem.BAD_CREDENTIALS).message!!.contains("topsecret"))
    }
}
