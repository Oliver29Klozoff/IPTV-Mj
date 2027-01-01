package com.iptvapp.data.roost

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.iptvapp.data.roost.RoostStatus.Feature
import com.iptvapp.data.roost.RoostStatus.Support
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoostStatusTest {
    private fun login(roost: String?, user: String = """{"auth":1,"active_cons":"1","max_connections":"3"}""") =
        Gson().fromJson("""{"user_info":$user${roost?.let { ",\"roost\":$it" } ?: ""}}""", JsonObject::class.java)

    private val newest = """{"api":1,"report":["frozen","picture"],"device":true,"groups":["roost_source","roost_source_name"],"library":["search","parts","titles"]}"""
    private val build464 = """{"api":1,"report":["frozen","picture"],"device":true,"groups":["roost_source"]}"""

    @Test fun aNewRoostAtHomeDoesEverything() {
        val s = RoostStatus.of(login(newest), away = false)
        assertEquals("Now: connected at home · 1 of 3 streams in use on this login", s.now())
        assertEquals("All 6 work", s.summary())
    }

    @Test fun anOlderOneSaysWhatAnUpdateBrings() {
        val s = RoostStatus.of(login(build464), away = false)
        assertEquals(listOf(Feature.SEARCH, Feature.PARTS, Feature.TITLES), s.tooOld)
        assertEquals(Support.TURNED_OFF, s.features[Feature.NAMES])
        assertTrue(s.now().endsWith("\nYour Roost needs an update for 3 of the things MKTV can do with it."))
        assertEquals("2 of 6 work here", s.summary())
        assertTrue("newer than build 476" in s.details())
    }

    @Test fun oneThatSaysNothingOfItselfAtHomeIsTooOldForAll() {
        assertEquals(Feature.values().toList(), RoostStatus.of(login(null), away = false).tooOld)
    }

    /** Its service always says 0 streams: that is no count. It is no reason to call Roost old either. */
    @Test fun awayNothingIsSaidThatTheServiceDoesNotKnow() {
        for (roost in listOf(null, FakeRoost.OUTSIDE)) {
            val s = RoostStatus.of(login(roost, """{"auth":1,"active_cons":"0","max_connections":"3"}"""), away = true)
            assertEquals("Now: connected, away from home · this login allows 3 streams at once", s.now())
            assertTrue(s.tooOld.isEmpty())
            assertEquals(Support.HOME_ONLY, s.features[Feature.FREEZES])
            assertEquals(if (roost == null) Support.NOT_HERE else Support.YES, s.features[Feature.SEARCH])
        }
    }

    @Test fun aVpnHomeCountsStreams() {
        assertTrue("1 of 3 streams" in RoostStatus.of(login(newest), away = true).now())
    }

    @Test fun withOneAddressItSaysOnlyWhatIsKnown() {
        val s = RoostStatus.of(login(null), away = null)
        assertTrue(s.now().startsWith("Now: connected · this login allows"))
        assertTrue(s.features.values.all { it == Support.NOT_HERE })
    }

    @Test fun oddAnswersDoNoHarm() {
        val s = RoostStatus.of(login("""{"api":1,"report":"frozen","device":"yes","groups":[{}],"library":null}""", """{"active_cons":null,"max_connections":"0"}"""), away = false)
        assertEquals("Now: connected at home", s.now().lines().first())
        assertFalse(s.features.values.any { it == Support.YES })
    }

    @Test fun whenItFailsItSaysWhy() {
        assertEquals("Now: no answer from Roost", RoostStatus(RoostConnector.Answer.NO_ANSWER).now())
    }
}
