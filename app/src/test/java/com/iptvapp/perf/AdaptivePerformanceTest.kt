package com.iptvapp.perf

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AdaptivePerformanceTest {
    private var now = 5_000_000L
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        AdaptivePerformance.uninstall()
        AdaptivePerformance.resetForTest({ now })
    }

    @After fun tearDown() {
        AdaptivePerformance.uninstall()
        AdaptivePerformance.resetForTest({ now })
    }

    @Test fun installRegistersOnceAndUninstallCleansUp() {
        AdaptivePerformance.install(app)
        AdaptivePerformance.install(app) // a second call is a no-op
        assertTrue(AdaptivePerformance.isInstalledForTest())
        AdaptivePerformance.onMemoryTrim(PerformancePolicy.TRIM_RUNNING_LOW)
        assertTrue("a recovery re-check is scheduled", AdaptivePerformance.hasPendingRecheckForTest())
        AdaptivePerformance.uninstall()
        assertFalse(AdaptivePerformance.isInstalledForTest())
        assertFalse(AdaptivePerformance.hasThermalListenerForTest())
        assertFalse(AdaptivePerformance.hasPendingRecheckForTest())
    }

    @Test fun aMemoryWarningFromAndroidReachesThePolicy() {
        AdaptivePerformance.install(app)
        AdaptivePerformance.resetForTest({ now })
        app.onTrimMemory(PerformancePolicy.TRIM_RUNNING_CRITICAL)
        assertEquals(PerfLevel.CONSTRAINED, AdaptivePerformance.level.value)
        assertFalse(AdaptivePerformance.allowsPreviews())
        assertFalse(AdaptivePerformance.allowsPreload())
        assertFalse(AdaptivePerformance.allowsPrefetch())
        assertFalse(AdaptivePerformance.allowsAnimation())
        assertEquals(1, AdaptivePerformance.Counters.memoryWarnings.get())
    }

    @Test fun aMissingThermalApiLeavesMemoryAndStallsWorking() {
        // Without install (no thermal listener at all), the other signals still drive the level.
        assertFalse(AdaptivePerformance.hasThermalListenerForTest())
        repeat(3) { now += 20_000; AdaptivePerformance.onStall() }
        assertEquals(PerfLevel.REDUCED, AdaptivePerformance.level.value)
        assertTrue(AdaptivePerformance.allowsPrefetch())
        assertFalse(AdaptivePerformance.allowsPreviews())
    }

    @Test fun listenersHearEachChangeOnceAndCountersStayPrivacySafe() {
        val heard = mutableListOf<PerfLevel>()
        AdaptivePerformance.addListenerForTest { heard += it }
        AdaptivePerformance.onTune()
        AdaptivePerformance.onStall() // the tune's own rebuffer
        repeat(3) { now += 20_000; AdaptivePerformance.onStall() }
        AdaptivePerformance.onStall()
        assertEquals(listOf(PerfLevel.REDUCED), heard)
        assertEquals(1, AdaptivePerformance.Counters.stallsIgnored.get())
        assertEquals(4, AdaptivePerformance.Counters.stalls.get())
        val summary = AdaptivePerformance.summary()
        assertTrue(summary, summary.startsWith("Performance: reduced"))
        assertFalse(summary.contains("http"))
    }

    @Test fun aClosingPlayerCannotClearTheStreamOfThePlayerThatReplacedIt() {
        val old = Any()
        val new = Any()
        AdaptivePerformance.holdPlayerStream(old, -1)
        AdaptivePerformance.holdPlayerStream(new, 2) // a movie on another provider
        AdaptivePerformance.releasePlayerStream(old)
        assertEquals(2, AdaptivePerformance.playerStreamServer())
        AdaptivePerformance.releasePlayerStream(new)
        assertEquals(null, AdaptivePerformance.playerStreamServer())
    }

    @Test fun recoveryRestoresOptionalWork() {
        AdaptivePerformance.onMemoryTrim(PerformancePolicy.TRIM_RUNNING_LOW)
        assertFalse(AdaptivePerformance.allowsPreviews())
        now += PerformancePolicy.MEMORY_HOLD_MS
        AdaptivePerformance.reevaluate()
        now += PerformancePolicy.RECOVERY_HOLD_MS
        AdaptivePerformance.reevaluate()
        assertEquals(PerfLevel.NORMAL, AdaptivePerformance.level.value)
        assertTrue(AdaptivePerformance.allowsPreviews())
        assertTrue(AdaptivePerformance.allowsPreload())
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class OptionalWorkTest {
    @Test fun previewsNeedAKnownSpareConnection() {
        assertFalse("unknown limit", PreviewCapacity.allows(null, 0, true, 0))
        assertFalse("unknown active count", PreviewCapacity.allows(2, null, true, 0))
        assertFalse("account check failed", PreviewCapacity.allows(2, 0, null, 0))
        assertFalse("account not active", PreviewCapacity.allows(2, 0, false, 0))
        assertFalse("full", PreviewCapacity.allows(2, 2, true, 0))
        assertTrue(PreviewCapacity.allows(2, 1, true, 1))
        assertTrue(PreviewCapacity.allows(1, 0, true, 0))
    }

    @Test fun recordingsAndThePlayerAreCountedBeforeThePanelSeesThem() {
        // The panel still says 0, but a recording and the full player hold both connections.
        assertFalse(PreviewCapacity.allows(2, 0, true, localStreams = 2))
        // One recording on a one-connection account: no preview.
        assertFalse(PreviewCapacity.allows(1, 0, true, localStreams = 1))
    }

    @Test fun eachProviderIsJudgedOnItsOwnAccount() {
        data class Account(val max: Int?, val active: Int?, val local: Int)
        val accounts = mapOf(-1 to Account(1, 1, 1), 0 to Account(3, 1, 0), 1 to Account(null, null, 0))
        val allowed = accounts.filter { (_, a) -> PreviewCapacity.allows(a.max, a.active, true, a.local) }.keys
        assertEquals(setOf(0), allowed)
    }

    @Test fun nothingWaitsAtTheNormalLevel() = runTest {
        val deferral = WorkDeferral(MutableStateFlow(PerfLevel.NORMAL))
        assertTrue(deferral.awaitCalm("epg"))
    }

    @Test fun workWaitsForRecoveryAndADuplicateIsMerged() = runTest {
        val level = MutableStateFlow(PerfLevel.REDUCED)
        var deferred = 0
        var merged = 0
        val deferral = WorkDeferral(level, maxWaitMs = 60_000, onDeferred = { deferred++ }, onCoalesced = { merged++ })
        val first = async { deferral.awaitCalm("epg") }
        runCurrent()
        assertTrue(deferral.waitingForTest("epg"))
        assertFalse("duplicate dropped", deferral.awaitCalm("epg"))
        assertTrue("another kind is not merged", async { deferral.awaitCalm("episodes") }.let { runCurrent(); it.isActive })
        level.value = PerfLevel.NORMAL
        runCurrent()
        assertTrue(first.await())
        assertFalse(deferral.waitingForTest("epg"))
        assertEquals(2, deferred)
        assertEquals(1, merged)
    }

    @Test fun waitingIsBounded() = runTest {
        val deferral = WorkDeferral(MutableStateFlow(PerfLevel.CONSTRAINED), maxWaitMs = 60_000)
        val job = async { deferral.awaitCalm("epg") }
        advanceTimeBy(59_999)
        runCurrent()
        assertTrue(job.isActive)
        advanceTimeBy(2)
        runCurrent()
        assertTrue("runs anyway after the bound", job.await())
        assertFalse(deferral.waitingForTest("epg"))
    }
}
