package com.iptvapp.data.roost

import android.content.Context
import com.iptvapp.util.LanFormServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.net.InetSocketAddress
import java.net.Socket

/**
 * "Find my Roost": looks for it on this device's own Wi-Fi or Ethernet, at Roost's usual port. Only asks
 * for the front page, as [ServerRoutes] does: no login is sent to anything that answers.
 */
object RoostFinder {
    sealed class Result {
        /** Not on a home network, or only on mobile data. */
        object NoNetwork : Result()
        data class Found(val addresses: List<String>) : Result()
    }

    /** This device's address on the home network; replaced in tests, as are the next two. */
    @Volatile internal var ownAddress: (Context) -> String? = { LanFormServer.lanIpv4(it) }
    @Volatile internal var port = RoostConnector.PORT
    @Volatile internal var neighbors: (String) -> List<String> = ::around

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun find(context: Context): Result = coroutineScope {
        val own = ownAddress(context) ?: return@coroutineScope Result.NoNetwork
        val few = Dispatchers.IO.limitedParallelism(AT_ONCE)
        Result.Found(neighbors(own).map { host ->
            async(few) { "http://$host:$port".takeIf { opens(host) && ServerRoutes.isRoost(it) } }
        }.awaitAll().filterNotNull())
    }

    /** The 254 addresses that share the first three numbers, as home routers hand them out. */
    internal fun around(own: String): List<String> = own.substringBeforeLast('.').let { net -> (1..254).map { "$net.$it" } }

    private fun opens(host: String): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), WAIT_MS) }
        true
    } catch (_: java.io.IOException) { false }

    internal fun resetForTest() {
        ownAddress = { LanFormServer.lanIpv4(it) }
        port = RoostConnector.PORT
        neighbors = ::around
    }

    private const val AT_ONCE = 40
    // A device that sleeps on Wi-Fi can take most of a second to answer the first time.
    private const val WAIT_MS = 1_000
}
