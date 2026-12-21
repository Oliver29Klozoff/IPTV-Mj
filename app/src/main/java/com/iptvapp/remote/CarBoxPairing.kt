package com.iptvapp.remote

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import com.iptvapp.util.isLargeScreenDevice
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * "Let my phone pair with this device": for a car box or tablet that shows MKTV's phone layout.
 *
 * Only a TV could be paired with before: the phone pairs from its Remote screen with the server the
 * TV home screen runs. A car box that reports itself as a phone never ran that server, so a phone
 * couldn't find it or send it anything. With this on, this device runs the same server and takes
 * the TV's side of pairing, Play on TV and Easy Transfer. Its own screens stay the phone layout.
 *
 * The server runs only while all three hold: the switch is on, the phone layout's home screen
 * exists (the player and Settings open over it), and an MKTV screen is on show. Turning the switch
 * off or leaving MKTV stops it at once. Off by default: a phone carried around shouldn't listen
 * on public Wi-Fi. Pairing still needs the number confirmed on this screen, the same as on a TV.
 */
object CarBoxPairing {
    private const val PREFS = "carbox_pairing"
    private const val KEY_ENABLED = "enabled"

    /** What starts and stops the listener; tests swap it. */
    internal interface Server {
        fun start(context: Context)
        fun stop()
    }

    internal var server: Server = object : Server {
        override fun start(context: Context) = RemoteControlServer.start(context)
        override fun stop() = RemoteControlServer.stop()
    }

    private var homes = 0
    private var visible = 0
    private var serverOn = false
    private var installed = false

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    /** Saves the switch and starts or stops the listener at once. */
    @Synchronized
    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply()
        update(context.applicationContext)
    }

    /** The phone layout's home screen was created; it counts as on show from its onStart on. */
    @Synchronized
    fun homeOpened(activity: Activity) {
        homes++
        update(activity.applicationContext)
    }

    @Synchronized
    fun homeClosed(context: Context) {
        homes = (homes - 1).coerceAtLeast(0)
        update(context.applicationContext)
    }

    /** True while the listener is running for this switch. */
    @Synchronized
    fun isListening(): Boolean = serverOn

    /** From Application.onCreate, before any screen starts, so every start is matched by its stop. */
    @Synchronized
    fun install(app: Application) {
        if (installed) return
        installed = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) = synchronized(this@CarBoxPairing) {
                visible++
                update(activity.applicationContext)
            }
            override fun onActivityStopped(activity: Activity) = synchronized(this@CarBoxPairing) {
                visible = (visible - 1).coerceAtLeast(0)
                update(activity.applicationContext)
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    private fun update(context: Context) {
        val want = homes > 0 && visible > 0 && isEnabled(context) && !context.isLargeScreenDevice()
        if (want && !serverOn) {
            server.start(context)
            serverOn = true
        } else if (!want && serverOn) {
            server.stop()
            serverOn = false
        }
    }

    /** Tests only: back to a fresh start. */
    @Synchronized
    internal fun resetForTest() {
        homes = 0
        visible = 0
        serverOn = false
    }

    /** Tests only: an MKTV screen came on show or went away. */
    @Synchronized
    internal fun visibleForTest(context: Context, delta: Int) {
        visible = (visible + delta).coerceAtLeast(0)
        update(context.applicationContext)
    }

    /**
     * This device's local IPv4 address, to type on the phone when its search doesn't find this one
     * (a phone's own hotspot often hides it). Wi-Fi and Ethernet first; null when there is none.
     */
    fun localAddress(): String? = try {
        val candidates = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { runCatching { it.isUp && !it.isLoopback && !it.isVirtual }.getOrDefault(false) }
            .flatMap { iface -> iface.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }.map { iface.name to it } }
        pickAddress(candidates.map { (name, addr) -> name to (addr.hostAddress ?: "") })
    } catch (_: Exception) {
        null
    }

    /** Wi-Fi (wlan) and Ethernet (eth) before anything else, such as a mobile data link. */
    internal fun pickAddress(candidates: List<Pair<String, String>>): String? {
        val usable = candidates.filter { it.second.isNotBlank() }
        return (usable.firstOrNull { it.first.startsWith("wlan") || it.first.startsWith("eth") } ?: usable.firstOrNull())?.second
    }
}
