package com.iptvapp.perf

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Whether an optional stream preview may open a connection on one provider account.
 *
 * A preview is never worth knocking a real stream off a provider's connection limit, so unknown
 * capacity (the panel did not say, or the account check failed) means no preview. [localStreams]
 * is what this device already holds on that account (the full player or PiP, recordings), which
 * the panel may not have counted yet.
 */
object PreviewCapacity {
    fun allows(maxConnections: Int?, activeConnections: Int?, accountActive: Boolean?, localStreams: Int): Boolean {
        if (accountActive != true) return false
        if (maxConnections == null || activeConnections == null || maxConnections <= 0) return false
        return maxConnections - maxOf(activeConnections, localStreams) >= 1
    }
}

/**
 * Holds back nonessential background refreshes while the device is under pressure.
 *
 * - **Bounded:** a refresh waits at most [maxWaitMs], then runs anyway, so a guide is never left
 *   stale because one evening stayed busy.
 * - **Coalesced:** while one refresh of a kind is waiting, a duplicate of the same kind is
 *   dropped (it would only repeat the same work right after).
 * - At the normal level nothing waits, so healthy sessions behave exactly as before.
 *
 * Recordings, alarms, reminders and anything the person asked for never go through this.
 */
class WorkDeferral(
    private val level: StateFlow<PerfLevel>,
    private val maxWaitMs: Long = MAX_WAIT_MS,
    private val onDeferred: () -> Unit = {},
    private val onCoalesced: () -> Unit = {},
) {
    companion object {
        /** Under WorkManager's ten-minute limit, with room for the refresh itself. */
        const val MAX_WAIT_MS = 4 * 60_000L

        val shared by lazy {
            WorkDeferral(
                AdaptivePerformance.level,
                onDeferred = { AdaptivePerformance.Counters.deferred.incrementAndGet() },
                onCoalesced = { AdaptivePerformance.Counters.coalesced.incrementAndGet() },
            )
        }
    }

    private val waiting = ConcurrentHashMap<String, Boolean>()

    /**
     * Waits for the normal level, up to the bound. Returns false when the same [kind] is already
     * waiting, in which case the caller skips its duplicate run.
     */
    suspend fun awaitCalm(kind: String): Boolean {
        if (level.value == PerfLevel.NORMAL) return true
        if (waiting.putIfAbsent(kind, true) != null) {
            onCoalesced()
            return false
        }
        onDeferred()
        try {
            withTimeoutOrNull(maxWaitMs) { level.first { it == PerfLevel.NORMAL } }
        } finally {
            waiting.remove(kind)
        }
        return true
    }

    internal fun waitingForTest(kind: String) = waiting.containsKey(kind)
}
