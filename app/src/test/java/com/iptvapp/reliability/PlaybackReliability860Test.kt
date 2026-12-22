package com.iptvapp.reliability

import com.iptvapp.ui.player.FeedTracker
import com.iptvapp.ui.player.OfflineWaiter
import com.iptvapp.util.BackupCapacity
import com.iptvapp.util.ConnectionGate
import com.iptvapp.util.Connectivity
import com.iptvapp.util.ConnectivityState
import com.iptvapp.util.OfflineWait
import com.iptvapp.util.StallMonitor
import com.iptvapp.util.SwitchReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v8.60: local outages, recording protection, failover scoring, settle stalls and switch reasons (pure parts). */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackReliability860Test {

    @After fun reset() { ConnectionGate.override = null }

    // ---- 1. Connection awareness -------------------------------------------------------------

    @Test fun beforeAnyCallbackTheStateIsUnknownToTheTracker() {
        assertNull(ConnectivityState().current())
    }

    @Test fun aValidatedNetworkIsOnlineAndLosingItIsConfirmedOffline() {
        val s = ConnectivityState()
        val wifi = Any()
        s.onAvailable(wifi)
        s.onCapabilities(wifi, hasInternet = true, isValidated = true)
        assertEquals(Connectivity.ONLINE, s.current())
        s.onLost(wifi)
        assertEquals(Connectivity.OFFLINE, s.current())
    }

    @Test fun aNetworkThatWasNeverValidatedIsUnknownNotOffline() {
        // Some boxes can't validate at all (blocked check, car hotspot): they must keep normal recovery.
        val s = ConnectivityState()
        val net = Any()
        s.onAvailable(net)
        s.onCapabilities(net, hasInternet = true, isValidated = false)
        assertEquals(Connectivity.UNKNOWN, s.current())
        assertTrue(ConnectionGate.countsAgainstStream(Connectivity.UNKNOWN))
    }

    @Test fun aNetworkThatLostItsValidationIsOffline() {
        // Router up, internet behind it down.
        val s = ConnectivityState()
        val wifi = Any()
        s.onCapabilities(wifi, hasInternet = true, isValidated = true)
        s.onCapabilities(wifi, hasInternet = true, isValidated = false)
        assertEquals(Connectivity.OFFLINE, s.current())
        assertFalse(ConnectionGate.countsAgainstStream(Connectivity.OFFLINE))
    }

    @Test fun movingToAnotherNetworkStartsItsValidationOver() {
        val s = ConnectivityState()
        val wifi = Any()
        val mobile = Any()
        s.onCapabilities(wifi, hasInternet = true, isValidated = true)
        s.onAvailable(mobile)
        assertEquals("a new network is still being checked", Connectivity.CHECKING, s.current())
        s.onCapabilities(mobile, hasInternet = true, isValidated = true)
        assertEquals(Connectivity.ONLINE, s.current())
        // The old network going away later does not take the new one down.
        s.onLost(wifi)
        assertEquals(Connectivity.ONLINE, s.current())
    }

    @Test fun wifiThatIsBackBeforeTheInternetIsHeldForTwoMinutesAtMost() {
        var now = 0L
        val s = ConnectivityState { now }
        val before = Any()
        val after = Any()
        s.onCapabilities(before, hasInternet = true, isValidated = true)
        s.onLost(before)
        now = 20_000L
        s.onAvailable(after)
        s.onCapabilities(after, hasInternet = true, isValidated = false)
        now = 80_000L
        assertEquals(Connectivity.CHECKING, s.current())
        assertFalse(ConnectionGate.countsAgainstStream(Connectivity.CHECKING))
        // A network that never validates is not held for good.
        now = 20_000L + ConnectivityState.CHECKING_MS
        assertEquals(Connectivity.UNKNOWN, s.current())
    }

    @Test fun aFailureJustBeforeTheOutageIsNoticedIsExcusedAndARealOneIsNot() = runTest {
        ConnectionGate.override = Connectivity.ONLINE
        assertFalse("online throughout: a real failure", ConnectionGate.excused(null))
        val late = async { ConnectionGate.excused(null) }
        runCurrent()
        ConnectionGate.override = Connectivity.OFFLINE
        ConnectionGate.override = Connectivity.ONLINE // a short blip, over before the grace is
        assertTrue(late.await())
    }

    /** A player stand-in on a simulated clock. */
    private class Rig(scope: CoroutineScope) {
        var net = Connectivity.OFFLINE
        var resumes = 0
        var probes = 0
        val shown = mutableListOf<Boolean>()
        var hidden = 0
        val waiter = OfflineWaiter({ scope }, { net }, { shown += it }, { hidden++ }, { probes++ }, { resumes++ })
    }

    @Test fun aSixtySecondOutageResumesOnceHoweverManySignalsArrive() = runTest {
        val r = Rig(this)
        assertTrue(r.waiter.enter())
        assertFalse("a failed quiet try carries on the same wait", r.waiter.enter())
        advanceTimeBy(59_000L)
        assertEquals(0, r.resumes)
        r.net = Connectivity.ONLINE
        r.waiter.connectionChanged(r.net)
        r.waiter.connectionChanged(r.net)
        advanceUntilIdle()
        assertEquals(1, r.resumes)
        assertFalse(r.waiter.waiting)
    }

    @Test fun aMissingCallbackIsCoveredByTheWaitsOwnCheck() = runTest {
        val r = Rig(this)
        r.waiter.enter()
        advanceTimeBy(21_000L)
        r.net = Connectivity.UNKNOWN
        advanceUntilIdle()
        assertEquals(1, r.resumes)
    }

    @Test fun eachDropGetsItsOwnWaitAndItsOwnSingleResume() = runTest {
        val r = Rig(this)
        repeat(4) {
            r.net = Connectivity.OFFLINE
            r.waiter.enter()
            advanceTimeBy(7_000L)
            r.net = Connectivity.ONLINE
            r.waiter.connectionChanged(r.net)
        }
        advanceUntilIdle()
        assertEquals(4, r.resumes)
    }

    @Test fun aTuneOrAStopSilencesTheWaitAndLateSignals() = runTest {
        val r = Rig(this)
        r.waiter.enter()
        advanceTimeBy(12_000L)
        r.waiter.end()
        r.net = Connectivity.ONLINE
        r.waiter.connectionChanged(r.net)
        r.waiter.retryNow()
        advanceUntilIdle()
        assertEquals(0, r.resumes)
        assertEquals(1, r.hidden)
    }

    @Test fun afterTenMinutesItStopsTryingButOkAndTheConnectionStillWork() = runTest {
        val r = Rig(this)
        r.waiter.enter()
        advanceUntilIdle()
        assertEquals(19, r.probes)
        assertTrue(r.waiter.waiting)
        assertEquals("still waiting", true, r.shown.last())
        r.waiter.retryNow()
        assertEquals("OK really tries the stream, even if the system says offline", 20, r.probes)
        r.net = Connectivity.ONLINE
        r.waiter.connectionChanged(r.net)
        advanceUntilIdle()
        assertEquals(1, r.resumes)
    }

    @Test fun anOutageIsNotPartOfTheTuneTimeAndTheStreamSettlesAgain() {
        val t = FeedTracker(StallMonitor())
        t.open(FeedTracker.Key(-1, 1), 0L)
        t.reopened(60_000L)
        val start = t.onReady(61_500L).filterIsInstance<FeedTracker.Report.Started>().single()
        assertEquals(1_500L, start.tuneMs)
        assertFalse(t.onBuffering(65_000L))
        t.onReady(66_000L)
        assertEquals(0, t.flush(70_000L).filterIsInstance<FeedTracker.Report.Watched>().single().stalls)
    }

    @Test fun aNetworkWithoutInternetIsOffline() {
        val s = ConnectivityState()
        val lan = Any()
        s.onCapabilities(lan, hasInternet = false, isValidated = false)
        assertEquals(Connectivity.OFFLINE, s.current())
    }

    @Test fun theWaitChecksOftenProbesNowAndThenAndStopsAfterTenMinutes() {
        val off = Connectivity.OFFLINE
        assertEquals(OfflineWait.Step.WAIT, OfflineWait.step(OfflineWait.CHECK_MS, off))
        assertEquals(OfflineWait.Step.PROBE, OfflineWait.step(OfflineWait.PROBE_EVERY_MS, off))
        assertEquals(OfflineWait.Step.PROBE, OfflineWait.step(2 * OfflineWait.PROBE_EVERY_MS, off))
        assertEquals(OfflineWait.Step.WAIT, OfflineWait.step(OfflineWait.PROBE_EVERY_MS + OfflineWait.CHECK_MS, off))
        assertEquals(OfflineWait.Step.STOP, OfflineWait.step(OfflineWait.MAX_WAIT_MS, off))
        // Back, or merely not confirmed down any more: reconnect.
        assertEquals(OfflineWait.Step.RESUME, OfflineWait.step(OfflineWait.CHECK_MS, Connectivity.ONLINE))
        assertEquals(OfflineWait.Step.RESUME, OfflineWait.step(OfflineWait.CHECK_MS, Connectivity.UNKNOWN))
        // A ten-minute wait at 5 s checks probes the stream at most 20 times: bounded.
        val probes = (1..(OfflineWait.MAX_WAIT_MS / OfflineWait.CHECK_MS)).count {
            OfflineWait.step(it * OfflineWait.CHECK_MS, off) == OfflineWait.Step.PROBE
        }
        assertEquals(19, probes)
    }

    @Test fun listenersHearEachChangeOnceEvenWhenTheConnectionFlaps() {
        ConnectionGate.override = Connectivity.UNKNOWN
        val heard = mutableListOf<Connectivity>()
        val l: (Connectivity) -> Unit = { heard += it }
        ConnectionGate.addListener(l)
        try {
            ConnectionGate.override = Connectivity.ONLINE
            ConnectionGate.override = Connectivity.OFFLINE
            ConnectionGate.override = Connectivity.OFFLINE
            ConnectionGate.override = Connectivity.ONLINE
            ConnectionGate.override = Connectivity.OFFLINE
            ConnectionGate.override = Connectivity.ONLINE
        } finally {
            ConnectionGate.removeListener(l)
        }
        assertEquals(
            listOf(Connectivity.ONLINE, Connectivity.OFFLINE, Connectivity.ONLINE, Connectivity.OFFLINE, Connectivity.ONLINE),
            heard,
        )
        assertTrue(ConnectionGate.isOffline(null).not())
    }

    @Test fun anOfflineStallPausesTheClockButIsNeitherScoredNorASwitch() {
        val t = FeedTracker(StallMonitor())
        val k = FeedTracker.Key(-1, 1)
        t.open(k, 0L)
        t.onReady(1_000L)
        // Well past the settle window, three offline stalls in a minute: normally a switch.
        assertFalse(t.onBuffering(60_000L, countable = false))
        t.onReady(61_000L)
        assertFalse(t.onBuffering(70_000L, countable = false))
        t.onReady(71_000L)
        assertFalse(t.onBuffering(80_000L, countable = false))
        val watched = t.flush(80_000L).filterIsInstance<FeedTracker.Report.Watched>().single()
        assertEquals(0, watched.stalls)
        // Playing time only: 1-60 s, 61-70 s, 71-80 s.
        assertEquals((59_000 + 9_000 + 9_000) / 60_000f, watched.minutes, 0.001f)
    }

    // ---- 2. Recording protection -------------------------------------------------------------

    @Test fun aOneStreamAccountThatIsRecordingIsNeverATarget() {
        assertFalse(BackupCapacity.allows(0, -1, recordingsOnTarget = 1, maxConnections = 1, activeConnections = 1, accountActive = true))
        // The panel may not have counted our recording yet: our own count wins.
        assertFalse(BackupCapacity.allows(0, -1, recordingsOnTarget = 1, maxConnections = 1, activeConnections = 0, accountActive = true))
    }

    @Test fun aRecordingAccountNeedsConfirmedSpareCapacity() {
        assertTrue(BackupCapacity.allows(0, -1, recordingsOnTarget = 1, maxConnections = 2, activeConnections = 1, accountActive = true))
        // Unknown limits, an unknown count or an inactive account: keep the recording safe.
        assertFalse(BackupCapacity.allows(0, -1, 1, maxConnections = null, activeConnections = 1, accountActive = true))
        assertFalse(BackupCapacity.allows(0, -1, 1, maxConnections = 2, activeConnections = null, accountActive = true))
        assertFalse(BackupCapacity.allows(0, -1, 1, maxConnections = 2, activeConnections = 1, accountActive = null))
        assertFalse(BackupCapacity.allows(0, -1, 1, maxConnections = 2, activeConnections = 1, accountActive = false))
        assertFalse(BackupCapacity.allows(0, -1, 1, maxConnections = 0, activeConnections = 0, accountActive = true))
    }

    @Test fun anAccountAtItsLimitIsSkippedAndUnknownLimitsBehaveAsBefore() {
        assertFalse(BackupCapacity.allows(0, -1, 0, maxConnections = 1, activeConnections = 1, accountActive = true))
        assertTrue(BackupCapacity.allows(0, -1, 0, maxConnections = 2, activeConnections = 1, accountActive = true))
        assertTrue("not recording, panel silent: unchanged behaviour", BackupCapacity.allows(0, -1, 0, null, null, null))
    }

    @Test fun anotherCopyOnTheSameAccountReusesItsOwnConnectionUnlessARecordingNeedsIt() {
        assertTrue(BackupCapacity.allows(0, 0, 0, maxConnections = 1, activeConnections = 1, accountActive = true))
        assertFalse(BackupCapacity.allows(0, 0, recordingsOnTarget = 1, maxConnections = 1, activeConnections = 1, accountActive = true))
        assertTrue(BackupCapacity.allows(0, 0, recordingsOnTarget = 1, maxConnections = 2, activeConnections = 2, accountActive = true))
        assertFalse(BackupCapacity.allows(0, 0, recordingsOnTarget = 1, null, null, null))
    }

    @Test fun thePlayerAlreadyOnTheTargetCountsToo() {
        assertFalse(BackupCapacity.allows(0, -1, 0, maxConnections = 1, activeConnections = 0, accountActive = true, playerOnTarget = true))
        assertTrue(BackupCapacity.allows(0, -1, 0, maxConnections = 2, activeConnections = 1, accountActive = true, playerOnTarget = true))
    }

    // ---- 3. Name-match failover scoring ------------------------------------------------------

    @Test fun aMidPlayLossIsScoredExactlyOnce() {
        val t = FeedTracker(StallMonitor())
        val k = FeedTracker.Key(0, 5)
        t.open(k, 0L)
        t.onReady(2_000L)
        // onPlayerError after it played: not a failed start.
        assertTrue(t.onFailed(90_000L).isEmpty())
        val first = t.onLost(90_000L)
        assertEquals(1, first.count { it is FeedTracker.Report.Lost })
        // A second path (or a late callback) reporting the same loss adds nothing.
        assertTrue(t.onLost(90_500L).none { it is FeedTracker.Report.Lost })
        // Opening the backup carries nothing more for the lost copy.
        val opened = t.open(FeedTracker.Key(1, 7), 91_000L, automatic = true)
        assertTrue(opened.none { it is FeedTracker.Report.Lost })
    }

    @Test fun aCopyThatNeverPlayedIsAFailedStartNotALoss() {
        val t = FeedTracker(StallMonitor())
        t.open(FeedTracker.Key(-1, 3), 0L)
        val failed = t.onFailed(4_000L)
        assertEquals(listOf(false), failed.filterIsInstance<FeedTracker.Report.Started>().map { it.played })
        // The failover then leaves it: no Lost on top of the failed start, and no second start.
        assertTrue(t.onLost(30_000L).isEmpty())
    }

    @Test fun aNewCopyGetsItsOwnLossAfterASwitch() {
        val t = FeedTracker(StallMonitor())
        t.open(FeedTracker.Key(-1, 1), 0L)
        t.onReady(1_000L)
        assertEquals(1, t.onLost(50_000L).count { it is FeedTracker.Report.Lost })
        t.open(FeedTracker.Key(0, 2), 50_000L, automatic = true)
        t.onReady(51_000L)
        val second = t.onLost(400_000L)
        assertEquals(FeedTracker.Key(0, 2), second.filterIsInstance<FeedTracker.Report.Lost>().single().key)
    }

    // ---- 4. Settle-window stalls ---------------------------------------------------------------

    @Test fun stallsInTheSettleWindowAreNotScored() {
        val m = StallMonitor()
        m.newChannel(0L)
        assertFalse(m.onStall(3_000L))
        assertFalse(m.onStall(9_000L))
        assertEquals(0, m.drainStalls())
        // After the window, a stall is real evidence.
        m.onStall(20_000L)
        assertEquals(1, m.drainStalls())
    }

    @Test fun genuineStallsStillSwitchAndTheSwitchLimitsHold() {
        val m = StallMonitor()
        m.newChannel(0L)
        assertFalse(m.onStall(20_000L))
        assertFalse(m.onStall(40_000L))
        assertTrue("three in two minutes after settling", m.onStall(60_000L))
        m.switched(60_000L)
        // The backup gets its cooldown: stalls inside it never switch again.
        assertFalse(m.onStall(80_000L))
        assertFalse(m.onStall(90_000L))
        assertFalse(m.onStall(100_000L))
        m.switched(400_000L)
        // Budget of two switches spent: no third, however bad.
        assertFalse(m.onStall(800_000L))
        assertFalse(m.onStall(810_000L))
        assertFalse(m.onStall(820_000L))
    }

    @Test fun aQuickZapWithOneSettlingRebufferLeavesTheCopyUnscored() {
        val t = FeedTracker(StallMonitor())
        val k = FeedTracker.Key(-1, 9)
        t.open(k, 0L)
        t.onReady(1_000L)
        assertFalse(t.onBuffering(5_000L))
        t.onReady(6_000L)
        val left = t.open(FeedTracker.Key(-1, 10), 12_000L)
        val watched = left.filterIsInstance<FeedTracker.Report.Watched>().single()
        assertEquals(0, watched.stalls)
    }

    // ---- 5. Switch reasons ----------------------------------------------------------------------

    @Test fun aSwitchReasonIsPlainAndNeverCarriesALoginOrAddress() {
        assertEquals("Switched to Backup because the previous source stopped playing.", SwitchReason.failed("Backup"))
        assertEquals("Switched to Backup because the previous source kept stalling.", SwitchReason.stalled(" Backup "))
        assertEquals("Switched to another copy because the previous source kept stalling.", SwitchReason.stalled(""))
        assertTrue(SwitchReason.failed("http://u:p@panel.example").contains("another copy"))
        assertTrue(SwitchReason.failed("x?username=a&password=b").contains("another copy"))
        assertFalse(SwitchReason.failed("http://u:p@panel.example").contains("panel"))
    }
}
