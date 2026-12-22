package com.iptvapp.perf

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

/**
 * The Smart Performance Engine on the device: feeds [PerformancePolicy] with Android's memory
 * warnings, thermal status (Android 10+, where the device reports it) and the player's genuine
 * rebuffers, and publishes the [level] optional work checks.
 *
 * It only ever turns optional work down: previews, neighbor preloading, guide prefetch, artwork
 * cache size, screensaver animation and automatic background refreshes. It never touches a
 * playing stream, a recording, an alarm or a saved setting. Everything stays on this device.
 *
 * Installed once from IptvApplication. No service, no polling: one delayed re-check is scheduled
 * only while a recovery is pending.
 */
object AdaptivePerformance {
    private const val TAG = "MKTV_PERF"

    /** Privacy-safe numbers for the debug report: counts only, never titles, channels or URLs. */
    object Counters {
        val transitions = AtomicInteger()
        val stalls = AtomicInteger()
        val stallsIgnored = AtomicInteger()
        val previewsSkipped = AtomicInteger()
        val preloadsSkipped = AtomicInteger()
        val prefetchesSkipped = AtomicInteger()
        val deferred = AtomicInteger()
        val coalesced = AtomicInteger()
        val memoryWarnings = AtomicInteger()

        fun reset() = listOf(transitions, stalls, stallsIgnored, previewsSkipped, preloadsSkipped,
            prefetchesSkipped, deferred, coalesced, memoryWarnings).forEach { it.set(0) }
    }

    private val _level = MutableStateFlow(PerfLevel.NORMAL)
    val level: StateFlow<PerfLevel> = _level.asStateFlow()

    private var clock: () -> Long = SystemClock::elapsedRealtime
    private var policy = PerformancePolicy(clock)
    @Volatile private var handler: Handler? = null
    @Volatile private var app: Application? = null
    @Volatile private var memoryCallbacks: ComponentCallbacks2? = null
    @Volatile private var thermalListener: Any? = null
    private var recheckPending = false
    private val recheck = Runnable { recheckPending = false; reevaluate() }
    /** Called on the main thread whenever the level changes (artwork cache, tests). */
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(PerfLevel) -> Unit>()

    // The full player's stream (live, movie or episode), by owner so a closing player
    // cannot clear the one that replaced it.
    @Volatile private var playerStream: Pair<Any, Int>? = null

    /** The full player (or PiP) opened a stream on provider [serverIndex] (-1 primary). */
    @Synchronized
    fun holdPlayerStream(owner: Any, serverIndex: Int) { playerStream = owner to serverIndex }

    /** That player closed. Does nothing if a newer player holds the stream. */
    @Synchronized
    fun releasePlayerStream(owner: Any) { if (playerStream?.first === owner) playerStream = null }

    /** Provider the full player is streaming from, or null. */
    fun playerStreamServer(): Int? = playerStream?.second

    /** Optional stream previews (Home live and VOD tiles) run only at the normal level. */
    fun allowsPreviews(): Boolean = _level.value == PerfLevel.NORMAL

    /** Preparing neighbor channels before CH+/CH− runs only at the normal level. */
    fun allowsPreload(): Boolean = _level.value == PerfLevel.NORMAL

    /** Guide text prefetch for the rows on screen. Stored guide data is always shown. */
    fun allowsPrefetch(): Boolean = _level.value != PerfLevel.CONSTRAINED

    /** Decorative motion such as the animated screensaver backdrop. */
    fun allowsAnimation(): Boolean = _level.value == PerfLevel.NORMAL

    @Synchronized
    fun install(application: Application) {
        if (app != null) return
        app = application
        handler = Handler(Looper.getMainLooper())
        val am = application.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        policy = PerformancePolicy(clock, lowRamDevice = am?.isLowRamDevice == true)
        val callbacks = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) = onMemoryTrim(level)
            override fun onConfigurationChanged(newConfig: Configuration) {}
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = onMemoryTrim(PerformancePolicy.TRIM_COMPLETE)
        }
        application.registerComponentCallbacks(callbacks)
        memoryCallbacks = callbacks
        registerThermal(application)
        listeners += ::applyArtworkCache
    }

    /** Undo [install]: listeners off, pending re-check cancelled. Used by tests and never needed in the app. */
    @Synchronized
    fun uninstall() {
        val application = app
        memoryCallbacks?.let { application?.unregisterComponentCallbacks(it) }
        memoryCallbacks = null
        if (application != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = application.getSystemService(Context.POWER_SERVICE) as? PowerManager
            (thermalListener as? PowerManager.OnThermalStatusChangedListener)?.let {
                try { pm?.removeThermalStatusListener(it) } catch (_: Exception) {}
            }
        }
        thermalListener = null
        handler?.removeCallbacks(recheck)
        recheckPending = false
        handler = null
        app = null
        listeners.clear()
    }

    internal fun isInstalledForTest() = app != null
    internal fun hasThermalListenerForTest() = thermalListener != null
    internal fun hasPendingRecheckForTest() = recheckPending

    /** Tests: a fresh policy on a fake clock, counters at zero. */
    @Synchronized
    internal fun resetForTest(fakeClock: () -> Long, lowRam: Boolean = false) {
        clock = fakeClock
        policy = PerformancePolicy(fakeClock, lowRam)
        _level.value = PerfLevel.NORMAL
        Counters.reset()
    }

    internal fun addListenerForTest(listener: (PerfLevel) -> Unit) { listeners += listener }

    fun onMemoryTrim(trimLevel: Int) {
        val counted = synchronized(this) { policy.onMemoryTrim(trimLevel) }
        if (!counted) return
        Counters.memoryWarnings.incrementAndGet()
        reevaluate()
    }

    fun onThermal(status: Int) {
        synchronized(this) { policy.onThermal(status) }
        reevaluate()
    }

    /** The full player started a new channel, title, backup copy or reconnect. */
    fun onTune() = synchronized(this) { policy.onTune() }

    /** The full player seeked or skipped. */
    fun onSeek() = synchronized(this) { policy.onSeek() }

    /** The player rebuffered after it had started playing (not a tune or a seek). */
    fun onStall() {
        val counted = synchronized(this) { policy.onStall() }
        (if (counted) Counters.stalls else Counters.stallsIgnored).incrementAndGet()
        if (counted) reevaluate()
    }

    /** Re-applies the signals now. Main thread or not; listeners always run on the main thread. */
    fun reevaluate() {
        val (before, after, nextMs) = synchronized(this) {
            val before = policy.level
            val after = policy.evaluate()
            Triple(before, after, policy.nextCheckInMs())
        }
        handler?.let { h ->
            h.removeCallbacks(recheck)
            recheckPending = nextMs != null
            if (nextMs != null) h.postDelayed(recheck, nextMs)
        }
        if (before == after) return
        Counters.transitions.incrementAndGet()
        _level.value = after
        Log.i(TAG, "level $before -> $after")
        val notify = { listeners.forEach { runCatching { it(after) } } }
        val h = handler
        if (h == null || Looper.myLooper() == Looper.getMainLooper()) notify() else h.post(notify)
    }

    /** One line for the debug report. */
    fun summary(): String = with(Counters) {
        "Performance: ${_level.value.name.lowercase()} · changes ${transitions.get()} · stalls ${stalls.get()}" +
            " (ignored ${stallsIgnored.get()}) · memory warnings ${memoryWarnings.get()} · skipped previews ${previewsSkipped.get()}" +
            ", preloads ${preloadsSkipped.get()}, guide prefetch ${prefetchesSkipped.get()} · deferred ${deferred.get()}" +
            " (merged ${coalesced.get()}) · thermal ${if (thermalListener != null) "on" else "not reported"}"
    }

    private fun registerThermal(application: Application) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val pm = application.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        try {
            val listener = PowerManager.OnThermalStatusChangedListener { onThermal(it) }
            pm.addThermalStatusListener(application.mainExecutor, listener)
            thermalListener = listener
            synchronized(this) { policy.onThermal(pm.currentThermalStatus) }
        } catch (e: Exception) {
            // Some TV boxes have no thermal HAL; memory and stalls still drive the level.
            Log.i(TAG, "thermal status not available: ${e.javaClass.simpleName}")
        }
    }

    /** Smaller artwork memory cache while under pressure; normal size back at the normal level. */
    private fun applyArtworkCache(level: PerfLevel) {
        val context = app ?: return
        try {
            val glide = com.bumptech.glide.Glide.get(context)
            glide.setMemoryCategory(
                if (level == PerfLevel.NORMAL) com.bumptech.glide.MemoryCategory.NORMAL
                else com.bumptech.glide.MemoryCategory.LOW
            )
            if (level == PerfLevel.CONSTRAINED) glide.clearMemory()
        } catch (e: Exception) {
            Log.w(TAG, "artwork cache not adjusted: ${e.javaClass.simpleName}")
        }
    }
}
