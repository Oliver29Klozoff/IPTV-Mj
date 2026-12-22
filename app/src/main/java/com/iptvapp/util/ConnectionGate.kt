package com.iptvapp.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.util.concurrent.CopyOnWriteArrayList

/** What the device knows about its own internet connection. */
enum class Connectivity {
    /** The default network is validated: the internet is reachable. */
    ONLINE,

    /** A network is up but has not been validated (still checking, or this network can't be checked). */
    UNKNOWN,

    /** Confirmed: no network, a network without internet, or one that lost the validation it had. */
    OFFLINE,

    /**
     * A network has just come up on a device whose networks do validate, and this one hasn't yet:
     * a router that restarted brings Wi-Fi back a minute before the internet. Held like an outage,
     * for [ConnectivityState.CHECKING_MS] at most, then [UNKNOWN].
     */
    CHECKING,
}

/**
 * The default network as NetworkCallback reports it. Pure, so the decisions can be tested.
 *
 * Only a confirmed outage is [Connectivity.OFFLINE]. A network that was never validated stays
 * [Connectivity.UNKNOWN] and playback treats it as online, so a box whose network can't be
 * validated (blocked check, some car hotspots) keeps its normal retries and backups.
 */
class ConnectivityState(private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private var known = false
    private var deviceValidates = false
    private var arrivedAt = 0L
    private var network: Any? = null
    private var internet = false
    private var validated = false
    private var everValidated = false

    @Synchronized fun onAvailable(n: Any) {
        known = true
        if (n != network) {
            network = n
            arrivedAt = nowMs()
            internet = true
            validated = false
            everValidated = false
        }
    }

    @Synchronized fun onCapabilities(n: Any, hasInternet: Boolean, isValidated: Boolean) {
        known = true
        if (n != network) {
            network = n
            arrivedAt = nowMs()
            everValidated = false
        }
        internet = hasInternet
        validated = isValidated
        if (isValidated) {
            everValidated = true
            deviceValidates = true
        }
    }

    @Synchronized fun onLost(n: Any) {
        known = true
        if (n == network) {
            network = null
            internet = false
            validated = false
            everValidated = false
        }
    }

    /** Null before the first callback: ask the system directly then. */
    @Synchronized fun current(): Connectivity? = when {
        !known -> null
        network == null || !internet -> Connectivity.OFFLINE
        validated -> Connectivity.ONLINE
        everValidated -> Connectivity.OFFLINE
        deviceValidates && nowMs() - arrivedAt < CHECKING_MS -> Connectivity.CHECKING
        else -> Connectivity.UNKNOWN
    }

    companion object { const val CHECKING_MS = 120_000L }
}

/**
 * Whether a playback failure can be the stream's fault. During a confirmed local outage it
 * cannot: nothing is scored, no retry or switch budget is spent, and no provider is changed.
 */
object ConnectionGate {
    private val state = ConnectivityState()
    private val listeners = CopyOnWriteArrayList<(Connectivity) -> Unit>()
    @Volatile private var installed = false
    @Volatile private var last: Connectivity? = null

    /** Tests set this to simulate a connection. Null means the real one. */
    @Volatile var override: Connectivity? = null
        set(value) {
            field = value
            if (value != null) notifyIfChanged(value)
            else { last = null; lastOutAt = null }
        }

    /** When an outage was last seen, so a failure that beat the system's notice is still excused. */
    @Volatile private var lastOutAt: Long? = null
    @Volatile private var lastAskedAt: Long? = null
    private fun clockMs() = System.nanoTime() / 1_000_000L

    /** A failure waits this long before it is scored: the outage behind it may not be known yet. */
    const val GRACE_MS = 5_000L

    fun install(context: Context) {
        if (installed) return
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        try {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { state.onAvailable(network); changed() }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    state.onCapabilities(
                        network,
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                    )
                    changed()
                }
                override fun onLost(network: Network) { state.onLost(network); changed() }
            })
            installed = true
        } catch (_: Exception) {
        }
    }

    fun current(context: Context?): Connectivity = override ?: state.current() ?: snapshot(context)

    /** A confirmed outage, or a network still coming back from one: hold scores, retries and switches. */
    fun isOffline(context: Context?): Boolean {
        val out = !countsAgainstStream(current(context))
        if (out) lastOutAt = clockMs()
        return out
    }

    /** Failures only count against a stream, a channel or a provider when the device is not offline. */
    fun countsAgainstStream(connectivity: Connectivity): Boolean =
        connectivity != Connectivity.OFFLINE && connectivity != Connectivity.CHECKING

    /**
     * Something failed: asks the system to check the network again, so an outage behind working
     * Wi-Fi is noticed in seconds. Only Android's own check runs; no provider is contacted.
     */
    fun suspect(context: Context?) {
        if (override != null || context == null) return
        val t = clockMs()
        lastAskedAt?.let { if (t - it < 10_000L) return }
        lastAskedAt = t
        try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            cm.activeNetwork?.let { cm.reportNetworkConnectivity(it, false) }
        } catch (_: Exception) {
        }
    }

    /** Waits [GRACE_MS], then says whether an outage explains a failure that happened just now. */
    suspend fun excused(context: Context?): Boolean {
        val since = clockMs() - GRACE_MS
        if (isOffline(context)) return true
        suspect(context)
        kotlinx.coroutines.delay(GRACE_MS)
        return isOffline(context) || lastOutAt?.let { it >= since } == true
    }

    fun addListener(l: (Connectivity) -> Unit) { listeners += l }
    fun removeListener(l: (Connectivity) -> Unit) { listeners -= l }

    private fun changed() {
        if (override != null) return
        notifyIfChanged(state.current() ?: return)
    }

    private fun notifyIfChanged(now: Connectivity) {
        // Going out and coming back both mark the outage: it lasted until now.
        if (!countsAgainstStream(now) || last?.let { !countsAgainstStream(it) } == true) lastOutAt = clockMs()
        if (now == last) return
        last = now
        for (l in listeners) try { l(now) } catch (_: Exception) {}
    }

    /** Before any callback. Without a validation answer this is UNKNOWN, never OFFLINE. */
    private fun snapshot(context: Context?): Connectivity {
        val cm = context?.applicationContext?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return Connectivity.UNKNOWN
        return try {
            val network = cm.activeNetwork ?: return Connectivity.OFFLINE
            val caps = cm.getNetworkCapabilities(network) ?: return Connectivity.UNKNOWN
            when {
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> Connectivity.OFFLINE
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> Connectivity.ONLINE
                else -> Connectivity.UNKNOWN
            }
        } catch (_: Exception) {
            Connectivity.UNKNOWN
        }
    }
}

/**
 * How the player waits out a confirmed outage: check often, try the stream quietly now and then
 * in case validation is wrong, and stop by itself after [MAX_WAIT_MS] with a manual retry left.
 */
object OfflineWait {
    const val CHECK_MS = 5_000L
    const val PROBE_EVERY_MS = 30_000L
    const val MAX_WAIT_MS = 10 * 60_000L

    const val WAITING = "Waiting for the internet connection… Press OK or tap to retry now."
    const val STILL_WAITING = "Still no internet connection. Press OK or tap to try again."
    const val MINI_WAITING = "Waiting for the internet connection. Playback will carry on by itself."

    enum class Step { WAIT, PROBE, RESUME, STOP }

    /** One check, [waitedMs] after the wait began. */
    fun step(waitedMs: Long, connectivity: Connectivity): Step = when {
        ConnectionGate.countsAgainstStream(connectivity) -> Step.RESUME
        waitedMs >= MAX_WAIT_MS -> Step.STOP
        waitedMs > 0L && waitedMs % PROBE_EVERY_MS == 0L -> Step.PROBE
        else -> Step.WAIT
    }
}
