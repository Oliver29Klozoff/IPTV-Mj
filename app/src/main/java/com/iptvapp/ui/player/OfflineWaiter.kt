package com.iptvapp.ui.player

import com.iptvapp.util.ConnectionGate
import com.iptvapp.util.Connectivity
import com.iptvapp.util.OfflineWait
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * One wait through a confirmed local outage that broke playback. The player supplies what to do;
 * this decides when. It resumes at most once per wait however many signals say the connection is
 * back (the network callback, the listener, its own check), and [end] (a tune, a stop, a picture)
 * silences everything still queued. Call on the main thread.
 */
class OfflineWaiter(
    private val scope: () -> CoroutineScope,
    private val connectivity: () -> Connectivity,
    private val show: (stillWaiting: Boolean) -> Unit,
    private val hide: () -> Unit,
    /** Try the stream without scoring it. [manual] when the viewer asked. */
    private val probe: (manual: Boolean) -> Unit,
    private val resume: () -> Unit,
) {
    var waiting = false
        private set
    private var job: Job? = null

    /** Starts a wait. Already waiting (a probe failed), it carries on: no restart, no new clock. */
    fun enter(): Boolean {
        if (waiting) {
            show(job?.isActive != true)
            return false
        }
        waiting = true
        begin()
        return true
    }

    private fun begin() {
        show(false)
        job?.cancel()
        job = scope().launch {
            var waited = 0L
            while (true) {
                delay(OfflineWait.CHECK_MS)
                waited += OfflineWait.CHECK_MS
                if (!waiting) return@launch
                when (OfflineWait.step(waited, connectivity())) {
                    OfflineWait.Step.RESUME -> { finish(); return@launch }
                    OfflineWait.Step.PROBE -> probe(false)
                    // Checking stops, but a connection signal or the viewer still brings it back.
                    OfflineWait.Step.STOP -> { show(true); return@launch }
                    OfflineWait.Step.WAIT -> Unit
                }
            }
        }
    }

    /** Some signal says the network changed. */
    fun connectionChanged(now: Connectivity) {
        if (waiting && ConnectionGate.countsAgainstStream(now)) finish()
    }

    /** The viewer asked. Even while offline the stream is really tried, in case validation is wrong. */
    fun retryNow() {
        if (!waiting) return
        if (ConnectionGate.countsAgainstStream(connectivity())) finish()
        else {
            begin()
            probe(true)
        }
    }

    fun end() {
        if (!waiting) return
        waiting = false
        job?.cancel()
        job = null
        hide()
    }

    private fun finish() {
        end()
        resume()
    }
}
