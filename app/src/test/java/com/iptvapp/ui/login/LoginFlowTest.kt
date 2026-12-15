package com.iptvapp.ui.login

import com.iptvapp.ui.login.LoginFlow.Field
import com.iptvapp.ui.login.LoginFlow.Mark
import com.iptvapp.ui.login.LoginFlow.Stage
import com.iptvapp.ui.login.LoginFlow.State
import com.iptvapp.util.LoginProblem
import com.iptvapp.util.ProviderLoginException
import com.iptvapp.util.Resource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

@OptIn(ExperimentalCoroutinesApi::class)
class LoginFlowTest {

    /** A fake provider: answers per address; records every try and what was "saved". */
    private class FakeProvider(val answers: Map<String, () -> Resource<*>>) {
        val tried = mutableListOf<String>()
        var saved: String? = null
        var gate: CompletableDeferred<Unit>? = null
        suspend fun auth(url: String, u: String, p: String, onResponse: () -> Unit): Resource<*> {
            tried += url
            gate?.await()
            val answer = answers[url]?.invoke() ?: Resource.Error("refused", ConnectException("refused"))
            if (answer !is Resource.Error || answer.cause is ProviderLoginException) onResponse()
            if (answer is Resource.Success<*>) saved = "$url|$u|$p"
            return answer
        }
    }

    private fun TestScope.flow(
        provider: FakeProvider,
        channels: suspend () -> Result<Int> = { Result.success(120) },
        online: Boolean = true,
    ) = LoginFlow(this, provider::auth, channels, { online })

    private val ok: () -> Resource<*> = { Resource.Success(Unit) }

    @Test
    fun signsInLoadsChannelsAndIsReady() = runTest {
        val provider = FakeProvider(mapOf("http://p.tv:8080" to ok))
        val f = flow(provider)
        assertTrue(f.start("p.tv:8080", "jan", "pw"))
        advanceUntilIdle()
        assertEquals(State.Ready("http://p.tv:8080", 120), f.state.value)
        assertEquals("http://p.tv:8080|jan|pw", provider.saved)
    }

    @Test
    fun aSecondStartWhileSigningInIsIgnored() = runTest {
        val provider = FakeProvider(mapOf("http://p.tv:8080" to ok)).apply { gate = CompletableDeferred() }
        val f = flow(provider)
        assertTrue(f.start("p.tv:8080", "jan", "pw"))
        runCurrent()
        assertFalse(f.start("p.tv:8080", "jan", "pw"))
        assertFalse(f.start("other.tv:8080", "eve", "x"))
        provider.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("http://p.tv:8080"), provider.tried)
        assertTrue(f.state.value is State.Ready)
    }

    @Test
    fun stagesAreReportedInOrder() = runTest {
        val provider = FakeProvider(mapOf("http://p.tv:8080" to ok)).apply { gate = CompletableDeferred() }
        val channelsGate = CompletableDeferred<Unit>()
        val f = flow(provider, channels = { channelsGate.await(); Result.success(5) })
        f.start("p.tv:8080", "jan", "pw")
        runCurrent()
        assertEquals(State.Working(Stage.CONNECTING), f.state.value)
        provider.gate!!.complete(Unit)
        runCurrent()
        assertEquals(State.Working(Stage.LOADING_CHANNELS), f.state.value)
        channelsGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(State.Ready("http://p.tv:8080", 5), f.state.value)
    }

    @Test
    fun formProblemsAreReportedPerFieldAndNothingIsTried() = runTest {
        val provider = FakeProvider(emptyMap())
        val f = flow(provider)
        assertFalse(f.start("  ", "", " "))
        val failed = f.state.value as State.Failed
        assertNull(failed.problem)
        assertEquals(setOf(Field.SERVER, Field.USERNAME, Field.PASSWORD), failed.fieldErrors.keys)
        assertFalse(f.start("ftp://p.tv", "jan", "pw"))
        assertTrue((f.state.value as State.Failed).fieldErrors.containsKey(Field.SERVER))
        assertTrue(provider.tried.isEmpty())
    }

    @Test
    fun wrongPasswordIsReportedAndNothingIsSaved() = runTest {
        val provider = FakeProvider(mapOf("http://p.tv:8080" to { Resource.Error("x", ProviderLoginException(LoginProblem.BAD_CREDENTIALS)) }))
        val f = flow(provider)
        f.start("p.tv:8080", "jan", "wrong")
        advanceUntilIdle()
        val failed = f.state.value as State.Failed
        assertEquals(LoginProblem.BAD_CREDENTIALS, failed.problem)
        assertTrue(failed.fieldErrors.containsKey(Field.PASSWORD))
        assertNull(provider.saved)
        // Recoverable: it can be tried again right away.
        assertTrue(f.start("p.tv:8080", "jan", "right"))
    }

    @Test
    fun noSchemeTriesHttpsThenFallsBackToHttpWhenUnreachable() = runTest {
        val provider = FakeProvider(mapOf("http://p.tv" to ok))
        val f = flow(provider)
        f.start("p.tv", "jan", "pw")
        advanceUntilIdle()
        assertEquals(listOf("https://p.tv", "http://p.tv"), provider.tried)
        assertEquals("http://p.tv", (f.state.value as State.Ready).serverUrl)
    }

    @Test
    fun neverFallsBackAfterACertificateError() = runTest {
        val provider = FakeProvider(mapOf(
            "https://p.tv" to { Resource.Error("tls", SSLHandshakeException("bad cert")) },
            "http://p.tv" to ok,
        ))
        val f = flow(provider)
        f.start("p.tv", "jan", "pw")
        advanceUntilIdle()
        assertEquals(listOf("https://p.tv"), provider.tried)
        assertEquals(LoginProblem.TLS, (f.state.value as State.Failed).problem)
        assertNull(provider.saved)
    }

    @Test
    fun aTypedSchemeIsNeverSwitched() = runTest {
        val provider = FakeProvider(mapOf("http://p.tv" to ok))
        val f = flow(provider)
        f.start("https://p.tv", "jan", "pw")
        advanceUntilIdle()
        assertEquals(listOf("https://p.tv"), provider.tried)
        assertEquals(LoginProblem.CONNECTION_FAILED, (f.state.value as State.Failed).problem)
    }

    @Test
    fun accountAnswersStopTheFallback() = runTest {
        val provider = FakeProvider(mapOf(
            "https://p.tv" to { Resource.Error("x", ProviderLoginException(LoginProblem.ACCOUNT_INACTIVE, "Expired")) },
            "http://p.tv" to ok,
        ))
        val f = flow(provider)
        f.start("p.tv", "jan", "pw")
        advanceUntilIdle()
        val failed = f.state.value as State.Failed
        assertEquals(LoginProblem.ACCOUNT_INACTIVE, failed.problem)
        assertEquals("Expired", failed.detail)
        assertEquals(listOf("https://p.tv"), provider.tried)
    }

    @Test
    fun aHangingSecureTryGivesUpAndFallsBack() = runTest {
        val provider = FakeProvider(mapOf("http://p.tv" to ok))
        val f = LoginFlow(this, { url, u, p, cb ->
            if (url.startsWith("https")) { provider.tried += url; awaitCancellation() } else provider.auth(url, u, p, cb)
        }, { Result.success(1) }, { true }, httpsProbeTimeoutMs = 1_000)
        f.start("p.tv", "jan", "pw")
        advanceUntilIdle()
        assertEquals(listOf("https://p.tv", "http://p.tv"), provider.tried)
        assertTrue(f.state.value is State.Ready)
    }

    @Test
    fun anAnsweredSecureTryIsNeverCutOffBySavingSlowly() = runTest {
        val tried = mutableListOf<String>()
        val f = LoginFlow(this, { url, _, _, onResponse ->
            tried += url
            kotlinx.coroutines.delay(900)   // answer just before the limit…
            onResponse()
            kotlinx.coroutines.delay(5_000) // …then a slow save
            Resource.Success(Unit)
        }, { Result.success(1) }, { true }, httpsProbeTimeoutMs = 1_000)
        f.start("p.tv", "jan", "pw")
        advanceUntilIdle()
        assertEquals(listOf("https://p.tv"), tried)
        assertEquals("https://p.tv", (f.state.value as State.Ready).serverUrl)
    }

    @Test
    fun networkErrorsAreClassified() = runTest {
        fun failWith(e: Throwable, online: Boolean = true): LoginProblem? {
            val provider = FakeProvider(mapOf("http://p.tv:80" to { Resource.Error("x", e) }))
            val f = flow(provider, online = online)
            f.start("p.tv:80", "jan", "pw")
            advanceUntilIdle()
            return (f.state.value as State.Failed).problem
        }
        assertEquals(LoginProblem.DNS, failWith(UnknownHostException("p.tv")))
        assertEquals(LoginProblem.NO_INTERNET, failWith(UnknownHostException("p.tv"), online = false))
        assertEquals(LoginProblem.TIMEOUT, failWith(SocketTimeoutException()))
        assertEquals(LoginProblem.CONNECTION_FAILED, failWith(ConnectException()))
        assertEquals(LoginProblem.INVALID_ADDRESS, failWith(com.google.gson.JsonSyntaxException("not json")))
        assertEquals(LoginProblem.UNKNOWN, failWith(RuntimeException("?")))
    }

    @Test
    fun cancelBeforeTheProviderAnswersSavesNothing() = runTest {
        val provider = FakeProvider(mapOf("http://p.tv:8080" to ok)).apply { gate = CompletableDeferred() }
        val f = flow(provider)
        f.start("p.tv:8080", "jan", "pw")
        runCurrent()
        assertTrue(f.cancel())
        assertEquals(State.Idle, f.state.value)
        provider.gate!!.complete(Unit)
        advanceUntilIdle()
        assertNull(provider.saved)
        assertFalse(f.isBusy)
    }

    @Test
    fun cannotCancelOnceTheProviderHasAnswered() = runTest {
        val answered = CompletableDeferred<Unit>()
        val f = LoginFlow(this, { _, _, _, onResponse -> onResponse(); answered.await(); Resource.Success(Unit) },
            { Result.success(1) }, { true })
        f.start("p.tv:80", "jan", "pw")
        runCurrent()
        assertEquals(State.Working(Stage.VERIFYING), f.state.value)
        assertFalse(f.cancel())
        answered.complete(Unit)
        advanceUntilIdle()
        assertTrue(f.state.value is State.Ready)
    }

    @Test
    fun cannotCancelOnceSignedIn() = runTest {
        val provider = FakeProvider(mapOf("http://p.tv:8080" to ok))
        val gate = CompletableDeferred<Unit>()
        val f = flow(provider, channels = { gate.await(); Result.success(3) })
        f.start("p.tv:8080", "jan", "pw")
        runCurrent()
        assertEquals(State.Working(Stage.LOADING_CHANNELS), f.state.value)
        assertFalse(f.cancel())
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(f.state.value is State.Ready)
    }

    @Test
    fun emptyCatalogAndFailedCatalogAreDistinguished() = runTest {
        val empty = flow(FakeProvider(mapOf("http://p.tv:80" to ok)), channels = { Result.success(0) })
        empty.start("p.tv:80", "jan", "pw")
        advanceUntilIdle()
        val e = empty.state.value as State.Ready
        assertEquals(0, e.liveChannels)
        assertNull(e.catalogProblem)

        val broken = flow(FakeProvider(mapOf("http://p.tv:80" to ok)), channels = { Result.failure(SocketTimeoutException()) })
        broken.start("p.tv:80", "jan", "pw")
        advanceUntilIdle()
        assertEquals(LoginProblem.TIMEOUT, (broken.state.value as State.Ready).catalogProblem)
    }

    @Test
    fun beforeCatalogRunsAfterSignInAndBeforeChannels() = runTest {
        val order = mutableListOf<String>()
        val provider = FakeProvider(mapOf("http://p.tv:80" to ok))
        val f = LoginFlow(this, { url, u, p, cb -> provider.auth(url, u, p, cb).also { order += "auth" } },
            { order += "channels"; Result.success(1) }, { true })
        f.start("p.tv:80", "jan", "pw") { order += "restore" }
        advanceUntilIdle()
        assertEquals(listOf("auth", "restore", "channels"), order)
    }

    @Test
    fun checklistOnlyTicksWhatHappened() {
        assertEquals(List(5) { Mark.PENDING }, LoginFlow.marks(State.Idle))
        assertEquals(Mark.ACTIVE, LoginFlow.marks(State.Working(Stage.CONNECTING))[0])
        assertEquals(listOf(Mark.DONE, Mark.ACTIVE), LoginFlow.marks(State.Working(Stage.VERIFYING)).take(2))
        assertEquals(listOf(Mark.DONE, Mark.DONE, Mark.DONE, Mark.BACKGROUND, Mark.DONE), LoginFlow.marks(State.Ready("u", 10)))
        assertEquals(Mark.FAILED, LoginFlow.marks(State.Ready("u", 0))[2])
        assertEquals(Mark.PENDING, LoginFlow.marks(State.Ready("u", 0))[4])
    }

    @Test
    fun returningSignedInUsersSkipTheLoginScreen() {
        assertTrue(LoginFlow.skipLogin(loggedIn = true, State.Idle))
        assertTrue(LoginFlow.skipLogin(loggedIn = true, State.Failed(LoginProblem.TIMEOUT)))
        assertFalse(LoginFlow.skipLogin(loggedIn = false, State.Idle))
        // Mid-setup the login is already saved, but the setup screen stays until it's done.
        assertFalse(LoginFlow.skipLogin(loggedIn = true, State.Working(Stage.LOADING_CHANNELS)))
        assertFalse(LoginFlow.skipLogin(loggedIn = true, State.Ready("u", 3)))
    }

    @Test
    fun failureTextNeverHoldsTheLogin() {
        for (p in LoginProblem.values()) {
            val text = LoginFlow.describe(State.Failed(p, "Expired"))
            assertNotNull(text)
            assertFalse(text!!.contains("topsecret"))
        }
        assertTrue(LoginFlow.describe(State.Failed(LoginProblem.ACCOUNT_INACTIVE, "Expired"))!!.contains("Expired"))
        assertTrue(LoginFlow.describe(State.Failed(LoginProblem.ACCESS_DENIED, "HTTP 403"))!!.contains("HTTP 403"))
        assertNull(LoginFlow.describe(State.Failed(null, fieldErrors = mapOf(Field.SERVER to "x"))))
    }
}
