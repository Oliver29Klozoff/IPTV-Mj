package com.iptvapp.support

import com.iptvapp.support.FixMyMktv.Area
import com.iptvapp.support.FixMyMktv.Attempt
import com.iptvapp.support.FixMyMktv.Outcome
import com.iptvapp.support.FixMyMktv.Repair
import com.iptvapp.support.FixMyMktv.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Fix My MKTV: honest findings, the right safe repair, verified outcomes and bounded automatic fixes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FixMyMktvTest {
    companion object {
        const val NOW = 1_800_000_000_000L
        const val H = 3_600_000L

        /** A healthy device; tests change one thing at a time. */
        fun healthy() = FixMyMktv.Facts(
            nowMs = NOW, internetOk = true, internet = "Wi-Fi, online",
            providers = listOf(FixMyMktv.Provider("Main provider", true, "Answering (120 ms)")),
            channels = 850, channelsUpdatedAt = NOW - 2 * H,
            guideRefreshedAt = NOW - 5 * H, guideUntil = NOW + 72 * H,
            playerOnScreen = false, playback = "Nothing playing", playbackOk = true,
            stalls24h = 0, retries24h = 0, storageFreeBytes = 8_000_000_000L, safeGuideMatches = 0,
        )
    }

    private fun find(f: FixMyMktv.Facts, a: Area) = FixMyMktv.diagnose(f).first { it.area == a }

    @Test fun healthyHasNothingToFix() {
        val d = FixMyMktv.diagnose(healthy())
        assertTrue(d.all { it.status == Status.OK })
        assertTrue(FixMyMktv.repairs(d).isEmpty())
    }

    @Test fun offlineBlamesTheInternetNotTheProviderAndOffersNoDownloads() {
        val f = healthy().copy(internetOk = false, internet = "No connection", guideUntil = 0L, channels = 0)
        val d = FixMyMktv.diagnose(f)
        assertEquals(Status.PROBLEM, find(f, Area.INTERNET).status)
        assertEquals(Status.UNKNOWN, find(f, Area.PROVIDER).status)
        assertTrue("no repair that needs the internet", FixMyMktv.repairs(d).isEmpty())
        assertTrue(FixMyMktv.nextSteps(d).any { it.contains("router") })
    }

    @Test fun providerUnknownIsNotAFailure() {
        val f = healthy().copy(providers = listOf(FixMyMktv.Provider("Main provider", null, "Not watched recently")))
        assertEquals(Status.UNKNOWN, find(f, Area.PROVIDER).status)
        val down = healthy().copy(providers = listOf(FixMyMktv.Provider("Main provider", false, "Not answering (timed out)")))
        assertEquals(Status.PROBLEM, find(down, Area.PROVIDER).status)
        assertTrue(FixMyMktv.nextSteps(FixMyMktv.diagnose(down)).any { it.contains("subscription") })
    }

    @Test fun staleOrMissingGuideOffersAGuideRefresh() {
        listOf(0L, NOW - H, NOW + H).forEach { until ->
            val g = find(healthy().copy(guideUntil = until), Area.GUIDE)
            assertEquals(Status.PROBLEM, g.status)
            assertEquals(Repair.REFRESH_GUIDE, g.repair)
        }
        val old = find(healthy().copy(guideRefreshedAt = NOW - 72 * H), Area.GUIDE)
        assertEquals(Status.WARN, old.status)
        assertEquals(Repair.REFRESH_GUIDE, old.repair)
    }

    @Test fun anUnreadableGuideIsUnknownNotEmpty() {
        val g = find(healthy().copy(guideUntil = -1L), Area.GUIDE)
        assertEquals(Status.UNKNOWN, g.status)
        assertNull(g.repair)
        assertNull(FixMyMktv.autoRepair(FixMyMktv.diagnose(healthy().copy(guideUntil = -1L)), emptyMap(), NOW, false))
    }

    @Test fun safeGuideMatchesOfferedOnlyWhenTheGuideIsOtherwiseFine() {
        val g = find(healthy().copy(safeGuideMatches = 4), Area.GUIDE)
        assertEquals(Repair.APPLY_GUIDE_MATCHES, g.repair)
        assertEquals(Status.WARN, g.status)
        assertEquals(Status.OK, find(healthy().copy(safeGuideMatches = -1), Area.GUIDE).status)
    }

    @Test fun noChannelsOffersAChannelRefresh() {
        val c = find(healthy().copy(channels = 0), Area.CHANNELS)
        assertEquals(Status.PROBLEM, c.status)
        assertEquals(Repair.REFRESH_CHANNELS, c.repair)
        assertEquals(Status.UNKNOWN, find(healthy().copy(channels = -1), Area.CHANNELS).status)
    }

    @Test fun pausedOrHealthyPlaybackIsNeverRestarted() {
        listOf("Paused", "Finished", "Playing a live channel", "Paused (home screen player)").forEach { s ->
            val p = find(healthy().copy(playerOnScreen = true, playback = s, playbackOk = true), Area.PLAYBACK)
            assertEquals(Status.OK, p.status)
            assertNull(p.repair)
        }
        val broken = find(healthy().copy(playerOnScreen = true, playback = "Stopped: playback error", playbackOk = false), Area.PLAYBACK)
        assertEquals(Repair.RECONNECT_STREAM, broken.repair)
    }

    @Test fun repairsAreListedOnceInOrder() {
        val f = healthy().copy(channels = 0, guideUntil = 0L, playerOnScreen = true, playbackOk = false, playback = "Stopped: playback error")
        assertEquals(listOf(Repair.RECONNECT_STREAM, Repair.REFRESH_CHANNELS, Repair.REFRESH_GUIDE), FixMyMktv.repairs(FixMyMktv.diagnose(f)))
    }

    @Test fun verifyJudgesOnTheFreshCheck() {
        val fixedGuide = healthy()
        assertEquals(Outcome.SUCCEEDED, FixMyMktv.verify(Repair.REFRESH_GUIDE, true, false, fixedGuide))
        // The download "worked" but the guide still runs out: not fixed.
        assertEquals(Outcome.FAILED, FixMyMktv.verify(Repair.REFRESH_GUIDE, true, false, healthy().copy(guideUntil = NOW + H)))
        assertEquals(Outcome.FAILED, FixMyMktv.verify(Repair.REFRESH_GUIDE, false, false, fixedGuide))
        assertEquals(Outcome.RUNNING, FixMyMktv.verify(Repair.REFRESH_GUIDE, true, true, null))
        assertEquals(Outcome.UNKNOWN, FixMyMktv.verify(Repair.REFRESH_GUIDE, true, false, null))
        assertEquals(Outcome.SUCCEEDED, FixMyMktv.verify(Repair.REFRESH_CHANNELS, true, false, healthy()))
        assertEquals(Outcome.FAILED, FixMyMktv.verify(Repair.REFRESH_CHANNELS, true, false, healthy().copy(channels = 0)))
        val playing = healthy().copy(playerOnScreen = true, playback = "Playing a live channel", playbackOk = true)
        assertEquals(Outcome.SUCCEEDED, FixMyMktv.verify(Repair.RECONNECT_STREAM, true, false, playing))
        assertEquals(Outcome.RUNNING, FixMyMktv.verify(Repair.RECONNECT_STREAM, true, false, playing.copy(playback = "Loading")))
        assertEquals(Outcome.FAILED, FixMyMktv.verify(Repair.RECONNECT_STREAM, true, false, playing.copy(playbackOk = false, playback = "Stopped: playback error")))
        assertEquals(Outcome.UNKNOWN, FixMyMktv.verify(Repair.RECONNECT_STREAM, true, false, healthy()))
        assertEquals(Outcome.SUCCEEDED, FixMyMktv.verify(Repair.APPLY_GUIDE_MATCHES, true, false, healthy()))
        assertEquals(Outcome.FAILED, FixMyMktv.verify(Repair.APPLY_GUIDE_MATCHES, false, false, healthy().copy(safeGuideMatches = 3)))
    }

    @Test fun autoRunsOnlyClearDownloadProblems() {
        val broken = FixMyMktv.diagnose(healthy().copy(guideUntil = 0L))
        assertEquals(Repair.REFRESH_GUIDE, FixMyMktv.autoRepair(broken, emptyMap(), NOW, recording = false))
        // Warnings, playback and guide matches are never automatic.
        assertNull(FixMyMktv.autoRepair(FixMyMktv.diagnose(healthy().copy(guideRefreshedAt = NOW - 72 * H)), emptyMap(), NOW, false))
        assertNull(FixMyMktv.autoRepair(FixMyMktv.diagnose(healthy().copy(playerOnScreen = true, playbackOk = false, playback = "x")), emptyMap(), NOW, false))
        assertNull(FixMyMktv.autoRepair(FixMyMktv.diagnose(healthy().copy(safeGuideMatches = 5)), emptyMap(), NOW, false))
    }

    @Test fun autoWaitsDuringRecordingOfflineOrAFailingService() {
        val broken = healthy().copy(guideUntil = 0L)
        assertNull(FixMyMktv.autoRepair(FixMyMktv.diagnose(broken), emptyMap(), NOW, recording = true))
        assertNull(FixMyMktv.autoRepair(FixMyMktv.diagnose(broken.copy(internetOk = false)), emptyMap(), NOW, false))
        val down = broken.copy(providers = listOf(FixMyMktv.Provider("Main provider", false, "Not answering")))
        assertNull(FixMyMktv.autoRepair(FixMyMktv.diagnose(down), emptyMap(), NOW, false))
    }

    @Test fun autoBacksOffAfterIneffectiveTries() {
        val broken = FixMyMktv.diagnose(healthy().copy(guideUntil = 0L))
        var a = FixMyMktv.record(emptyMap(), Repair.REFRESH_GUIDE, NOW, Outcome.FAILED)
        assertNull("rests 12 h after one miss", FixMyMktv.autoRepair(broken, a, NOW + 11 * H, false))
        assertEquals(Repair.REFRESH_GUIDE, FixMyMktv.autoRepair(broken, a, NOW + 12 * H, false))
        repeat(6) { a = FixMyMktv.record(a, Repair.REFRESH_GUIDE, NOW, Outcome.FAILED) }
        assertEquals(FixMyMktv.AUTO_MAX_MS, FixMyMktv.cooldown(a[Repair.REFRESH_GUIDE]!!.failures))
        assertNull(FixMyMktv.autoRepair(broken, a, NOW + 47 * H, false))
        // A success clears the count.
        a = FixMyMktv.record(a, Repair.REFRESH_GUIDE, NOW, Outcome.SUCCEEDED)
        assertEquals(0, a[Repair.REFRESH_GUIDE]!!.failures)
        // An unknown result keeps the count but restarts the wait.
        a = FixMyMktv.record(mapOf(Repair.REFRESH_GUIDE to Attempt(0L, 2)), Repair.REFRESH_GUIDE, NOW, Outcome.UNKNOWN)
        assertEquals(Attempt(NOW, 2), a[Repair.REFRESH_GUIDE])
    }

    @Test fun autoPicksOneRepairAtATimeChannelsFirst() {
        val both = FixMyMktv.diagnose(healthy().copy(guideUntil = 0L, channels = 0))
        assertEquals(Repair.REFRESH_CHANNELS, FixMyMktv.autoRepair(both, emptyMap(), NOW, false))
        val tried = FixMyMktv.record(emptyMap(), Repair.REFRESH_CHANNELS, NOW, Outcome.FAILED)
        assertEquals(Repair.REFRESH_GUIDE, FixMyMktv.autoRepair(both, tried, NOW + H, false))
    }

    @Test fun savedStateSurvivesAndIgnoresJunk() {
        val a = mapOf(Repair.REFRESH_GUIDE to Attempt(NOW, 3), Repair.REFRESH_CHANNELS to Attempt(NOW - H, 0))
        assertEquals(a, FixMyMktv.attemptsFromJson(FixMyMktv.attemptsToJson(a)))
        assertEquals(emptyMap<Repair, Attempt>(), FixMyMktv.attemptsFromJson("not json"))
        val log = (1..15).map { FixMyMktv.AutoLog(NOW + it, Repair.REFRESH_GUIDE, Outcome.SUCCEEDED) }
        val back = FixMyMktv.logFromJson(FixMyMktv.logToJson(log))
        assertEquals(FixMyMktv.AUTO_LOG_MAX, back.size)
        assertEquals(NOW + 15, back.last().atMs)
        assertTrue(FixMyMktv.logFromJson("""[{"at":1,"r":"bogus","o":"FAILED"}]""").isEmpty())
    }

    @Test fun lowStorageIsReportedButNeverRepaired() {
        val s = find(healthy().copy(storageFreeBytes = 200_000_000L), Area.STORAGE)
        assertEquals(Status.PROBLEM, s.status)
        assertNull(s.repair)
        assertTrue(s.detail.contains("never deletes"))
    }

    @Test fun theLastNextStepIsAlwaysAPerson() {
        assertTrue(FixMyMktv.nextSteps(FixMyMktv.diagnose(healthy())).last().contains(SupportSession.HELPER_NAME))
    }
}
