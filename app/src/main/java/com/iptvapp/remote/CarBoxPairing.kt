package com.iptvapp.remote

import android.content.Context
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * "Let my phone pair with this device": for a car box or tablet that shows MKTV's phone layout.
 *
 * Only a TV could be paired with before: the phone pairs from its Remote screen with the server the
 * TV home screen runs. A car box that reports itself as a phone never ran that server, so a phone
 * couldn't find it or send it anything. With this on, the phone layout's home screen runs the same
 * server while it is open, and this device takes the TV's side of pairing, Play on TV and Easy
 * Transfer. Its own screens stay the phone layout.
 *
 * Off by default: a phone carried around shouldn't listen on public Wi-Fi. Pairing still needs the
 * number confirmed on this screen, the same as on a TV.
 */
object CarBoxPairing {
    private const val PREFS = "carbox_pairing"
    private const val KEY_ENABLED = "enabled"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply()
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
