package com.iptvapp.data.roost

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Tells a Roost server what only the player can see (Roost's docs/PLAYER-API.md): that a picture
 * froze, so it can move a channel to its next place; how long a picture took; what this device decodes.
 *
 * Only a server that is known to be a Roost is asked anything, and only what its login answer
 * offers. Each request is sent once, waits a few seconds at most, and never stands in the way of
 * playing: when one fails, everything goes on as with any other provider. No address is logged.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
object RoostReports {
    /** A live channel's address, taken apart. */
    internal data class Place(val base: String, val username: String, val password: String, val id: Int, val list: Boolean) {
        val login get() = "$base\n$username\n$password"
    }

    private class Known(val events: Set<String>, val library: Set<String>, val until: Long, val network: Int)

    private val known = ConcurrentHashMap<String, Known>()
    private val roosts = ConcurrentHashMap<String, Boolean>()
    private val locks = ConcurrentHashMap<String, Any>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Whether the server's groups came with their providers, which only Roost says. */
    @Volatile private var namesProviders: (base: String, username: String, password: String) -> Boolean = { _, _, _ -> false }
    /** What this device plays: video and audio, in Roost's names. */
    @Volatile internal var plays: () -> Pair<List<String>, List<String>> = { emptyList<String>() to emptyList() }
    internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    private val client by lazy {
        OkHttpClient.Builder().addInterceptor(ServerRoutes.interceptor)
            .connectTimeout(3, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).callTimeout(4, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).build()
    }

    fun install(context: Context, passthroughOff: () -> Boolean, namesProviders: (String, String, String) -> Boolean) {
        val app = context.applicationContext
        this.namesProviders = namesProviders
        plays = { decodes(app, passthroughOff()) }
    }

    /** Signs in ahead of the first channel, so Roost already knows what this device plays. */
    fun started(serverUrl: String, username: String, password: String) {
        if (username.isBlank() || password.isBlank()) return
        val base = serverUrl.trimEnd('/')
        if (base.toHttpUrlOrNull() == null) return
        scope.launch { quietly { learn(Place(base, username, password, 0, false)) } }
    }

    /** A live channel is opening. Asks, in the background, what its server wants to hear. */
    fun opened(url: String) {
        val place = placeOf(url) ?: return
        scope.launch { quietly { learn(place) } }
    }

    /** What this server can do with its movies and series: "search", "parts", "titles". Empty for an older Roost or any other provider. */
    suspend fun library(serverUrl: String, username: String, password: String): Set<String> = withContext(Dispatchers.IO) {
        val base = serverUrl.trimEnd('/')
        if (username.isBlank() || password.isBlank() || base.toHttpUrlOrNull() == null) emptySet()
        else quietly { learn(Place(base, username, password, 0, false)).library }.orEmpty()
    }

    /** Whether the server of [url] wants to hear of a frozen picture. Goes by what is known: no waiting. */
    fun listens(url: String): Boolean = known.isNotEmpty() && placeOf(url)?.let { known[it.login] }?.events?.contains("frozen") == true

    /** The picture of [url] stands still. True: Roost has another place for it, and opening it again gets that one. */
    suspend fun frozen(url: String): Boolean = withContext(Dispatchers.IO) {
        val place = placeOf(url) ?: return@withContext false
        quietly { ask(place, "roost_report", "stream_id" to "${place.id}", "event" to "frozen")?.optBoolean("switched") } == true
    }

    /** The first picture of [url], [ms] after the viewer asked for it. */
    fun picture(url: String, ms: Long) {
        val place = placeOf(url)?.takeIf { !it.list && ms in 0..120_000 } ?: return
        scope.launch {
            quietly {
                if ("picture" in learn(place).events) ask(place, "roost_report", "stream_id" to "${place.id}", "event" to "picture", "ms" to "$ms")
            }
        }
    }

    private inline fun <T> quietly(block: () -> T): T? = try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }

    /** What this server offers now. Asked again after a while (Roost forgets the device when it restarts) or on another network. */
    private fun learn(place: Place): Known = synchronized(locks.getOrPut(place.login) { Any() }) {
        known[place.login]?.takeIf { clock() < it.until && it.network == ServerRoutes.networkNow }?.let { return it }
        val network = ServerRoutes.networkNow
        val roost = if (isRoost(place)) quietly { ask(place, null) } else null
        val offer = roost?.optJSONObject("roost")
        fun listed(key: String) = offer?.optJSONArray(key)?.let { list -> (0 until list.length()).map { list.optString(it) }.toSet() }.orEmpty()
        val now = Known(listed("report"), listed("library"), clock() + if (roost != null) KNOWN_MS else FAILED_MS, network)
        known[place.login] = now
        if (offer?.optBoolean("device") == true) quietly {
            val (video, audio) = plays()
            if (video.isNotEmpty()) ask(place, "roost_device", "video" to video.joinToString(","), "audio" to audio.joinToString(","))
        }
        now
    }

    /** Other providers are never asked anything: it has an away address, names its groups' providers, or is on this network and says so. */
    private fun isRoost(place: Place): Boolean {
        if (ServerRoutes.routeFor(place.base) != null || namesProviders(place.base, place.username, place.password)) return true
        if (!onThisNetwork(place.base)) return false
        if (roosts[place.base] == true) return true
        return ServerRoutes.isRoost(place.base).also { roosts[place.base] = it }
    }

    private fun onThisNetwork(base: String): Boolean {
        val host = base.toHttpUrlOrNull()?.host ?: return false
        val n = host.split('.').map { it.toIntOrNull() ?: -1 }
        if (n.size != 4 || n.any { it !in 0..255 }) return host.endsWith(".local") || host.endsWith(".ts.net") || !host.contains('.')
        return n[0] == 10 || n[0] == 127 || (n[0] == 192 && n[1] == 168) || (n[0] == 172 && n[1] in 16..31) || (n[0] == 100 && n[1] in 64..127)
    }

    private fun ask(place: Place, action: String?, vararg more: Pair<String, String>): JSONObject? {
        val url: HttpUrl = "${place.base}/player_api.php".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("username", place.username)?.addQueryParameter("password", place.password)
            ?.apply { action?.let { addQueryParameter("action", it) }; more.forEach { (k, v) -> addQueryParameter(k, v) } }
            ?.build() ?: return null
        return client.newCall(Request.Builder().url(url).header("User-Agent", "MKTV").build()).execute().use { r ->
            if (r.isSuccessful) JSONObject(r.peekBody(256 * 1024).string()) else null
        }
    }

    /** {base}/live/{user}/{pass}/{id}[.ts|.m3u8], or the same without "live". Films, episodes and replays are none of this. */
    internal fun placeOf(url: String): Place? {
        val u = url.toHttpUrlOrNull() ?: return null
        val parts = u.pathSegments
        if (parts.size < 3) return null
        val file = Regex("(\\d+)(?:\\.(ts|m3u8))?").matchEntire(parts.last()) ?: return null
        val id = file.groupValues[1].toIntOrNull() ?: return null
        val (username, password) = parts[parts.size - 3] to parts[parts.size - 2]
        var before = parts.dropLast(3)
        if (before.lastOrNull() in OTHERS) return null
        if (before.lastOrNull() == "live") before = before.dropLast(1)
        if (username.isEmpty() || password.isEmpty()) return null
        val base = u.newBuilder().query(null).fragment(null).encodedPath("/").apply { before.forEach { addPathSegment(it) } }.build().toString().trimEnd('/')
        return Place(base, username, password, id, file.groupValues[2] == "m3u8")
    }

    /** Only what the player also finds inside a live stream: it reads no AV1, VVC, MPEG-1 or Opus there. */
    private fun decodes(app: Context, passthroughOff: Boolean): Pair<List<String>, List<String>> {
        fun has(mime: String) = try { MediaCodecSelector.DEFAULT.getDecoderInfos(mime, false, false).isNotEmpty() } catch (_: Exception) { false }
        val through = if (passthroughOff) null else try { AudioCapabilities.getCapabilities(app, AudioAttributes.DEFAULT, null) } catch (_: Exception) { null }
        fun sent(encoding: Int) = through?.supportsEncoding(encoding) == true
        val video = listOf("mpeg2" to MimeTypes.VIDEO_MPEG2, "h264" to MimeTypes.VIDEO_H264, "hevc" to MimeTypes.VIDEO_H265).filter { has(it.second) }.map { it.first }
        val audio = listOfNotNull(
            "mp2".takeIf { has(MimeTypes.AUDIO_MPEG_L2) },
            "aac".takeIf { has(MimeTypes.AUDIO_AAC) },
            "ac3".takeIf { has(MimeTypes.AUDIO_AC3) || sent(C.ENCODING_AC3) },
            "eac3".takeIf { has(MimeTypes.AUDIO_E_AC3) || sent(C.ENCODING_E_AC3) },
        )
        return video to audio
    }

    internal fun resetForTest() {
        known.clear(); roosts.clear()
        namesProviders = { _, _, _ -> false }
        plays = { emptyList<String>() to emptyList() }
        clock = { System.nanoTime() / 1_000_000 }
    }

    private val OTHERS = setOf("movie", "series", "timeshift")
    private const val KNOWN_MS = 5 * 60_000L
    private const val FAILED_MS = 30_000L
}
