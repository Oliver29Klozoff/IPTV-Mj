package com.iptvapp.support

import com.iptvapp.support.AndroidSupportExecutor.Companion.probeReason
import com.iptvapp.support.AndroidSupportExecutor.Companion.providerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The provider check says what actually happened: busy is up, an expired account answered, and no addresses leak. */
class ProviderStatusWordsTest {
    @Test fun allConnectionsInUseIsAnsweringNotDown() {
        val s = providerStatus(true, 300, "Max connections reached (1/1) — another device is already using this account's connection limit")
        assertTrue(s, s.startsWith("Answering, all its connections in use"))
    }

    @Test fun anInactiveAccountAnsweredButHasAProblem() {
        assertEquals("Answering, but the account is expired", providerStatus(false, 200, "Account status: Expired — check with your provider"))
        assertEquals("Answering, but the account is not active", providerStatus(false, 200, "Account status: 123"))
        assertEquals("Answering, but the account is not active", providerStatus(false, 200, "Account status: secret.example — check"))
    }

    @Test fun realFailuresSayWhyInFixedWords() {
        assertEquals("Not answering (timed out)", providerStatus(false, null, "Timed out"))
        assertEquals("Not answering (server returned 451)", providerStatus(false, null, "Server returned 451"))
        assertEquals("Not answering (server address not found)", providerStatus(false, null, "Unable to resolve host \"secret.example\": No address"))
        assertEquals("Not answering (couldn't connect)", providerStatus(false, null, "Failed to connect to secret.example/1.2.3.4:8080"))
        assertEquals("Not answering (empty reply)", providerStatus(false, null, "Empty response from server"))
        assertEquals("Answering (120 ms)", providerStatus(true, 120, null))
        assertEquals("Playlist (no login to check)", providerStatus(null, null, null))
    }

    @Test fun noHostOrLoginEverLeaks() {
        listOf("Failed to connect to secret.example/1.2.3.4:8080", "Unable to resolve host secret.example", "weird secret.example user=bob")
            .forEach { assertFalse(probeReason(it).contains("secret")); assertFalse(probeReason(it).contains("bob")) }
    }

    @Test fun fixMyMktvCallsAnAccountProblemThatNotAnOutage() {
        val f = FixMyMktvTest.healthy().copy(providers = listOf(FixMyMktv.Provider("Main provider", false, "Answering, but the account is expired")))
        val p = FixMyMktv.diagnose(f).first { it.area == FixMyMktv.Area.PROVIDER }
        assertEquals("Main provider: account problem", p.title)
    }

    @Test fun anAccountProblemIsNotAdvisedAsAnOutage() {
        val f = FixMyMktvTest.healthy().copy(guideUntil = 0L, providers = listOf(FixMyMktv.Provider("Main provider", false, "Answering, but the account is expired")))
        val d = FixMyMktv.diagnose(f)
        assertFalse(d.any { it.detail.contains("answers again") })
        assertTrue(d.first { it.area == FixMyMktv.Area.GUIDE }.detail.contains("account problem"))
        assertFalse(FixMyMktv.nextSteps(d).any { it.contains("isn't answering") })
    }
}
