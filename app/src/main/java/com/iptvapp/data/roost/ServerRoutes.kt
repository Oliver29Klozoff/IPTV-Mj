package com.iptvapp.data.roost

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Looper
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A home server (Roost) with one address at home and another one away from it.
 *
 * The saved provider always has the home address: favorites, history, the guide and everything two
 * devices share are kept under it. Only the request itself goes to the other address, as late as
 * possible: [interceptor] on the app's HTTP client, and [resolve] where something else connects.
 *
 * At home means Roost itself answers at the home address. That is asked without the login, so on
 * someone else's network a device that happens to have the same address is never sent it.
 */
object ServerRoutes {
    /** [full]: the away address lists everything too (a VPN home), so lists may be refreshed there. */
    data class Route(val home: String, val away: String, val full: Boolean)

    private class State(val route: Route) {
        @Volatile var atHome: Boolean? = null
        @Volatile var checkedAt = 0L
        /** The network it was checked on (see [network]). */
        @Volatile var checkedOn = -1
    }

    @Volatile private var states: List<State> = emptyList()
    @Volatile private var network = 0
    private var context: Context? = null
    private var watching = false
    private val background = Executors.newSingleThreadExecutor { r -> Thread(r, "ServerRoutes").apply { isDaemon = true } }
    private val asking = java.util.concurrent.atomic.AtomicBoolean(false)

    private val probe: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS)
            .followRedirects(false).retryOnConnectionFailure(true)
            // A kept connection could be one from the network just left.
            .connectionPool(okhttp3.ConnectionPool(0, 1, TimeUnit.SECONDS)).build()
    }

    /** Whether Roost answers at this address. Replaced in tests. */
    @Volatile internal var isRoost: (String) -> Boolean = ::asksForRoost
    internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    fun install(context: Context) {
        val app = context.applicationContext
        this.context = app
        states = read(app).map(::State)
        if (states.isNotEmpty()) watchNetwork(app)
    }

    // Only with a route saved: nobody else needs it.
    @Synchronized private fun watchNetwork(app: Context) {
        if (watching) return
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        try {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                private var last: Any? = null
                override fun onAvailable(n: Network) = changed(n)
                override fun onLinkPropertiesChanged(n: Network, p: LinkProperties) = changed(n to p.linkAddresses.toSet())
                private fun changed(now: Any) { if (now != last) { last = now; networkChanged() } }
            })
            watching = true
        } catch (_: Exception) {
        }
    }

    internal fun networkChanged() {
        network++
        askLater()
    }

    /** Counts the networks this device has been on (only watched while there is a route). */
    internal val networkNow: Int get() = network

    fun all(): List<Route> = states.map { it.route }

    fun routeFor(serverUrl: String): Route? = stateFor(serverUrl)?.route

    /** Saves the away address of the server at [home]; null or blank takes it away. */
    @Synchronized fun save(context: Context, home: String, away: String?, full: Boolean) {
        val key = home.trimEnd('/')
        val rest = states.filterNot { sameServer(it.route.home, key) }
        states = if (away.isNullOrBlank() || sameServer(key, away)) rest else rest + State(Route(key, away.trimEnd('/'), full))
        write(context)
        if (states.isNotEmpty()) watchNetwork(context.applicationContext)
    }

    /** The provider's address was edited: its away address goes along, unless another provider still has the old one. */
    fun moved(from: String, to: String, stillUsed: Boolean) {
        val app = context ?: return
        val route = routeFor(from)?.takeIf { sameServer(it.home, from) && !sameServer(from, to) } ?: return
        if (routeFor(to) == null) save(app, to, route.away, route.full)
        if (!stillUsed) save(app, from, null, false)
    }

    /**
     * [url] as it should be asked now. Finds out first whether this is home, which can take a few
     * seconds on a new network; on the main thread it goes by what is known, and asks in the background.
     */
    fun resolve(url: String): String {
        val s = stateFor(url) ?: return url
        return if (atHome(s)) url else swap(url, s.route)
    }

    /** Whether lists from [serverUrl] would now come from an away address that leaves some of them out. */
    fun listsAreShort(serverUrl: String): Boolean {
        val s = stateFor(serverUrl) ?: return false
        return !s.route.full && !atHome(s)
    }

    /**
     * On the app's HTTP client, before anything that logs. When the chosen address can't be reached
     * and this turns out to be the other place, the request is sent once more, there.
     */
    val interceptor = Interceptor { chain ->
        val request = chain.request()
        val url = request.url.toString()
        val s = stateFor(url) ?: return@Interceptor chain.proceed(request)
        val home = atHome(s)
        try {
            send(chain, request, url, s, home)
        } catch (e: IOException) {
            if (chain.call().isCanceled() || request.method != "GET") throw e
            ask(s, olderThan = 3_000)
            val now = s.atHome != false
            if (now == home || chain.call().isCanceled()) throw e
            send(chain, request, url, s, now)
        }
    }

    private fun send(chain: Interceptor.Chain, request: Request, url: String, s: State, home: Boolean): Response =
        // At home it answers at once or not at all.
        if (home) chain.withConnectTimeout(minOf(6_000, chain.connectTimeoutMillis()), TimeUnit.MILLISECONDS).proceed(request)
        else chain.proceed(request.newBuilder().url(swap(url, s.route)).build())

    private fun atHome(s: State): Boolean {
        val stale = s.checkedOn != network || s.atHome == null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (stale) askLater()
        } else if (stale) {
            ask(s, olderThan = 0)
        } else if (s.atHome == false && clock() - s.checkedAt > RECHECK_MS) {
            // Roost may only have been restarting: no need to wait for the answer.
            askLater()
        }
        return s.atHome != false
    }

    private fun askLater() {
        if (!asking.compareAndSet(false, true)) return
        background.execute {
            asking.set(false)
            states.forEach { ask(it, olderThan = 3_000) }
        }
    }

    /** Asks, unless that was done on this network less than [olderThan] ms ago (or while this waited). */
    private fun ask(s: State, olderThan: Long) {
        val from = clock()
        synchronized(s) {
            val known = s.checkedOn == network && s.atHome != null
            if (known && (s.checkedAt >= from || clock() - s.checkedAt < olderThan || olderThan == 0L)) return
            val on = network
            val home = try { isRoost(s.route.home) } catch (_: Exception) { false }
            s.atHome = home
            s.checkedAt = clock()
            s.checkedOn = on
        }
    }

    private fun asksForRoost(home: String): Boolean {
        fun get(path: String): String? = try {
            probe.newCall(Request.Builder().url(home + path).header("User-Agent", "MKTV").build()).execute().use { r ->
                if (r.code != 200) null else r.peekBody(4096).string()
            }
        } catch (_: IOException) { null }
        // Its front page: "… is running. Add it to an IPTV app as an Xtream source."
        return get("/")?.contains("Add it to an IPTV app") == true
    }

    private fun stateFor(url: String): State? {
        val all = states
        if (all.isEmpty()) return null
        return all.firstOrNull { under(url, it.route.home) }
    }

    private fun under(url: String, base: String): Boolean {
        // By far most addresses are other servers': told apart without reading them fully.
        val b = base.toHttpUrlOrNull() ?: return false
        if (!url.contains(b.host, ignoreCase = true)) return false
        val u = url.toHttpUrlOrNull() ?: return false
        if (u.scheme != b.scheme || u.host != b.host || u.port != b.port) return false
        val path = b.encodedPath.trimEnd('/')
        return u.encodedPath == path || u.encodedPath.startsWith("$path/")
    }

    fun sameServer(a: String, b: String): Boolean = under(a, b) && under(b, a)

    private fun swap(url: String, route: Route): String {
        val authority = url.indexOf("://") + 3
        val end = url.indexOfAny(charArrayOf('/', '?', '#'), authority).let { if (it < 0) url.length else it }
        val base = route.home.toHttpUrlOrNull()?.encodedPath?.trimEnd('/').orEmpty()
        return route.away + url.substring(end).removePrefix(base)
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("server_routes", Context.MODE_PRIVATE)

    private fun read(context: Context): List<Route> = try {
        val list = JSONArray(prefs(context).getString("routes", "[]"))
        (0 until list.length()).map { list.getJSONObject(it) }.map { Route(it.getString("home"), it.getString("away"), it.optBoolean("full")) }
    } catch (_: Exception) { emptyList() }

    private fun write(context: Context) {
        this.context = context.applicationContext
        val list = JSONArray()
        states.forEach { list.put(JSONObject().put("home", it.route.home).put("away", it.route.away).put("full", it.route.full)) }
        prefs(context).edit().putString("routes", list.toString()).apply()
    }

    internal fun resetForTest() {
        states = emptyList()
        isRoost = ::asksForRoost
    }

    private const val RECHECK_MS = 30_000L
}

/** Lists weren't refreshed: away from home the server leaves some out, and what's missing would lose its favorites. */
class AwayFromHome(what: String) : Exception("You're away from home, so your $what stay as they are. They refresh when you're back.")
