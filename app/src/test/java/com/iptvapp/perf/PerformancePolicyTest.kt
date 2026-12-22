package com.iptvapp.perf

import com.iptvapp.perf.PerformancePolicy.Companion.COOLDOWN_MS
import com.iptvapp.perf.PerformancePolicy.Companion.MEMORY_HOLD_MS
import com.iptvapp.perf.PerformancePolicy.Companion.RECOVERY_HOLD_MS
import com.iptvapp.perf.PerformancePolicy.Companion.STALL_SETTLE_MS
import com.iptvapp.perf.PerformancePolicy.Companion.STALL_WINDOW_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformancePolicyTest {
    private var now = 1_000_000L
    private val policy = PerformancePolicy({ now })

    private fun stall(times: Int, gapMs: Long = 5_000L) = repeat(times) { now += gapMs; policy.onStall() }

    @Test fun aHealthySessionStaysNormalAndNeedsNoTimer() {
        policy.onTune()
        now += 60_000
        assertEquals(PerfLevel.NORMAL, policy.evaluate())
        assertNull(policy.nextCheckInMs())
        assertEquals(0, policy.transitions)
    }

    @Test fun rebuffersRightAfterATuneOrSeekDoNotCount() {
        policy.onTune()
        assertFalse(policy.onStall())
        now += STALL_SETTLE_MS - 1
        assertFalse(policy.onStall())
        now += 1
        assertTrue(policy.onStall())
        policy.onSeek()
        assertFalse(policy.onStall())
        // Even ten tune-time rebuffers in a row (rapid channel changes) leave the level alone.
        repeat(10) { now += 1_000; policy.onTune(); policy.onStall() }
        assertEquals(PerfLevel.NORMAL, policy.evaluate())
    }

    @Test fun sustainedStallsReduceThenConstrain() {
        stall(2)
        assertEquals(PerfLevel.NORMAL, policy.evaluate())
        stall(1)
        assertEquals(PerfLevel.REDUCED, policy.evaluate())
        stall(3)
        assertEquals(PerfLevel.CONSTRAINED, policy.evaluate())
    }

    @Test fun aLowRamDeviceReactsToFewerStalls() {
        val small = PerformancePolicy({ now }, lowRamDevice = true)
        repeat(2) { now += 5_000; small.onStall() }
        assertEquals(PerfLevel.REDUCED, small.evaluate())
    }

    @Test fun memoryWarningsMapByLevelAndBackgroundLevelsAreIgnored() {
        assertFalse(policy.onMemoryTrim(20)) // UI hidden
        assertFalse(policy.onMemoryTrim(5))  // running moderate
        assertEquals(PerfLevel.NORMAL, policy.evaluate())
        assertTrue(policy.onMemoryTrim(PerformancePolicy.TRIM_RUNNING_LOW))
        assertEquals(PerfLevel.REDUCED, policy.evaluate())
        assertTrue(policy.onMemoryTrim(PerformancePolicy.TRIM_RUNNING_CRITICAL))
        assertEquals(PerfLevel.CONSTRAINED, policy.evaluate())
    }

    @Test fun aWeakerWarningDoesNotSoftenAStrongerOne() {
        policy.onMemoryTrim(PerformancePolicy.TRIM_RUNNING_CRITICAL)
        policy.evaluate()
        now += 10_000
        policy.onMemoryTrim(PerformancePolicy.TRIM_RUNNING_LOW)
        assertEquals(PerfLevel.CONSTRAINED, policy.evaluate())
    }

    @Test fun recoveryWaitsForTheHoldAndStepsDownOneLevelAtATime() {
        policy.onMemoryTrim(PerformancePolicy.TRIM_RUNNING_CRITICAL)
        assertEquals(PerfLevel.CONSTRAINED, policy.evaluate())
        now += MEMORY_HOLD_MS
        assertEquals("calm starts the hold, no change yet", PerfLevel.CONSTRAINED, policy.evaluate())
        now += RECOVERY_HOLD_MS - 1
        assertEquals(PerfLevel.CONSTRAINED, policy.evaluate())
        now += 1
        assertEquals("one step, not straight to normal", PerfLevel.REDUCED, policy.evaluate())
        now += RECOVERY_HOLD_MS - 1
        assertEquals(PerfLevel.REDUCED, policy.evaluate())
        now += 1
        assertEquals(PerfLevel.NORMAL, policy.evaluate())
        assertEquals(3, policy.transitions)
    }

    @Test fun repeatedSignalsDoNotFlapTheLevel() {
        // A memory warning every 30 s for ten minutes: one change in, none back out meanwhile.
        repeat(20) {
            policy.onMemoryTrim(PerformancePolicy.TRIM_RUNNING_LOW)
            policy.evaluate()
            now += 30_000
        }
        assertEquals(PerfLevel.REDUCED, policy.level)
        assertEquals(1, policy.transitions)
    }

    @Test fun aSignalDuringTheHoldRestartsIt() {
        policy.onMemoryTrim(PerformancePolicy.TRIM_RUNNING_LOW)
        policy.evaluate()
        now += MEMORY_HOLD_MS
        policy.evaluate() // hold starts
        now += RECOVERY_HOLD_MS - 5_000
        policy.onMemoryTrim(PerformancePolicy.TRIM_RUNNING_LOW)
        policy.evaluate()
        now += 10_000
        assertEquals(PerfLevel.REDUCED, policy.evaluate())
    }

    @Test fun stallsUseALooserThresholdToLeaveThanToEnter() {
        stall(3, gapMs = 30_000) // at +30 s, +60 s, +90 s
        assertEquals(PerfLevel.REDUCED, policy.evaluate())
        // The first has aged out: two left is below the entry count but enough to stay.
        now += STALL_WINDOW_MS - 60_000 + 1
        assertEquals(PerfLevel.REDUCED, policy.evaluate())
        assertEquals("no calm hold has started", 29_999L, policy.nextCheckInMs())
        // Down to one: calm, and normal after the hold.
        now += 30_000
        policy.evaluate()
        now += RECOVERY_HOLD_MS
        assertEquals(PerfLevel.NORMAL, policy.evaluate())
    }

    @Test fun thermalUsesSeparateEntryAndExitStatuses() {
        policy.onThermal(PerformancePolicy.THERMAL_LIGHT)
        assertEquals(PerfLevel.NORMAL, policy.evaluate())
        policy.onThermal(PerformancePolicy.THERMAL_MODERATE)
        assertEquals(PerfLevel.REDUCED, policy.evaluate())
        policy.onThermal(PerformancePolicy.THERMAL_LIGHT)
        now += RECOVERY_HOLD_MS * 3
        assertEquals("light is still too warm to leave", PerfLevel.REDUCED, policy.evaluate())
        assertNull("thermal holds by callback, not a timer", policy.nextCheckInMs())
        policy.onThermal(0)
        policy.evaluate()
        now += RECOVERY_HOLD_MS
        assertEquals(PerfLevel.NORMAL, policy.evaluate())
    }

    @Test fun cooldownSeparatesChanges() {
        policy.onThermal(PerformancePolicy.THERMAL_MODERATE)
        policy.evaluate()
        policy.onThermal(0)
        // Calm from the first moment: the hold (60 s) already covers the cooldown (30 s).
        assertTrue(RECOVERY_HOLD_MS >= COOLDOWN_MS)
        policy.evaluate()
        now += COOLDOWN_MS
        assertEquals(PerfLevel.REDUCED, policy.evaluate())
    }

    @Test fun nextCheckPointsAtTheEarliestPossibleRecovery() {
        policy.onMemoryTrim(PerformancePolicy.TRIM_RUNNING_LOW)
        policy.evaluate()
        assertEquals(MEMORY_HOLD_MS, policy.nextCheckInMs())
        now += MEMORY_HOLD_MS
        policy.evaluate()
        assertEquals(RECOVERY_HOLD_MS, policy.nextCheckInMs())
    }
}
