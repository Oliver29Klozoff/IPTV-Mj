package com.iptvapp.ui.player

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*

class TurboTuneTest {
    @Test fun selectionsCancelledBeforeResolutionAreExcludedFromFailures() {
        val output = mutableListOf<String>()
        val trace = TuneTrace({ 100L }, output::add)
        trace.select("automatic")
        trace.select("automatic")
        trace.cancel()
        trace.cancel()
        assertEquals(1, output.count { "outcome=superseded" in it })
        assertEquals(1, output.count { "outcome=cancelled" in it })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun cancelledResolverCannotReopenOldChannel() = runTest {
        val played = mutableListOf<String>()
        val old = launch {
            val url = TurboTune.resolveLatest {
                try {
                    delay(500)
                } catch (_: CancellationException) {
                    // Model a provider resolver that catches cancellation and returns anyway.
                }
                "old"
            }
            played += url
        }
        runCurrent()
        old.cancel()
        launch { played += TurboTune.resolveLatest { "final" } }
        advanceUntilIdle()
        assertEquals(listOf("final"), played)
    }

    @Test fun resolverFailureStillReachesRecoveryCaller() = runTest {
        var recovered = false
        try {
            TurboTune.resolveLatest<String> { throw java.io.IOException("unavailable") }
        } catch (_: java.io.IOException) { recovered = true }
        assertTrue(recovered)
    }
    @Test fun offRetainsStartupAndSurfTiming() {
        assertEquals(5000, TurboTune.startupBufferMs("off", 5000, false))
        assertEquals(0L, TurboTune.debounceMs("off", 0))
    }
    @Test fun protectedRecoveryProfilesArePreserved() {
        assertEquals(10000, TurboTune.startupBufferMs("performance", 10000, true))
        assertEquals(500, TurboTune.startupBufferMs("automatic", 5000, false))
        assertEquals(300L, TurboTune.debounceMs("automatic", 300))
    }
    @Test fun speculativeStreamsRequirePerformanceAndMemory() {
        assertFalse(TurboTune.allowMediaPreload("automatic", false, false))
        assertFalse(TurboTune.allowMediaPreload("off", false, false))
        assertFalse(TurboTune.allowMediaPreload("performance", true, false))
        assertFalse(TurboTune.allowMediaPreload("performance", false, true))
        assertTrue(TurboTune.allowMediaPreload("performance", false, false))
    }
    @Test fun oldAndCancelledEventsCannotClaimSuccessfulTune() {
        var now = 100L
        val output = mutableListOf<String>()
        val trace = TuneTrace({ now }, output::add)
        trace.select("off")
        trace.commit("old")
        trace.select("automatic")
        trace.event("old", "video")
        trace.commit("new")
        now = 230
        trace.event("new", "ready")
        assertFalse(output.any { "event=video" in it })
        trace.event("new", "video")
        trace.event("new", "video")
        assertEquals(1, output.count { "event=video" in it })
        assertTrue(output.last().endsWith("elapsedMs=130"))
        trace.cancel()
        trace.event("new", "audio")
        assertFalse(output.any { "event=audio" in it })
    }
}

/** The timings shown on the picture (Stats), from the press on. */
class TuneTraceSummaryTest {
    private var now = 0L
    private val out = ArrayList<String>()
    private val trace = TuneTrace({ now }, out::add)

    private fun change(asked: Long, picture: Long?, playing: Long?) {
        val from = now
        trace.select("automatic")
        now = from + asked; trace.commit("live:-1:5")
        picture?.let { now = from + it; trace.event("live:-1:5", "video") }
        playing?.let { now = from + it; trace.event("live:-1:5", "ready") }
        now = from + 20_000
    }

    @Test fun nothingBeforeTheFirstChange() = org.junit.Assert.assertNull(trace.summary())

    @Test fun theLastChangeAndAllOfThem() {
        repeat(19) { change(20, 1_000, 2_000) }
        change(20, 3_000, 5_000)
        assertEquals("ZAP   picture 3.0 s, playing 5.0 s (MKTV 0.0 s)\nZAPS  20: picture 1.0 s (95% in 1.0 s), playing 2.0 s (95% in 2.0 s), failed 0", trace.summary())
        change(20, 9_000, 9_500)
        assertTrue(trace.summary()!!, "95% in 3.0 s" in trace.summary()!!)
    }

    @Test fun aChannelOnlyPassedDoesNotCountAndOneThatNeverCameDoes() {
        change(20, 1_000, 2_000)
        trace.select("automatic"); now += 200
        trace.select("automatic"); now += 200
        change(20, null, null)
        assertTrue(trace.summary()!!, trace.summary()!!.startsWith("ZAP   no picture\nZAPS  2:"))
        assertTrue(trace.summary()!!, trace.summary()!!.endsWith("failed 1"))
    }

    @Test fun aRefusalCountsAtOnceAndARecoveryDoesNot() {
        trace.select("automatic"); trace.commit("live:-1:5"); trace.event("live:-1:5", "error")
        assertTrue(trace.summary()!!, trace.summary()!!.endsWith("no picture"))
        now += 900; trace.event("live:-1:5", "video")
        assertTrue(trace.summary()!!, trace.summary()!!.endsWith("failed 0"))
    }

    /** Pressed on Home: it counts from there, not from when this screen was up. */
    @Test fun aPressOnAnotherScreen() {
        now = 5_000
        trace.select("automatic", 4_200); trace.commit("live:-1:5")
        now = 6_200; trace.event("live:-1:5", "video")
        assertTrue(trace.summary()!!, trace.summary()!!.startsWith("ZAP   picture 2.0 s, playing — (MKTV 0.8 s)"))
    }

    @Test fun itNeverSaysWhichChannelOrWhere() {
        change(20, 1_000, 2_000)
        assertFalse((out + trace.summary()!!).any { "live:" in it || "http" in it })
    }
}
