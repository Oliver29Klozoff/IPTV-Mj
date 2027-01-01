package com.iptvapp.data.roost

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A stand-in for Roost on this computer. [front]: what its first page says; null makes it an address away from home. */
class FakeRoost(@Volatile var front: String? = FRONT, @Volatile var full: Boolean = true, @Volatile var auth: Int = 1) {
    val asked = CopyOnWriteArrayList<String>()
    @Volatile var live = CHANNELS
    /** The channel list stops half way until this opens. */
    @Volatile var liveGate: java.util.concurrent.CountDownLatch? = null
    /** What its login answer says under "roost" on its own network. */
    @Volatile var offers = "{\"api\":1}"
    @Volatile var switched = true
    @Volatile var movieGroups = "[]"
    @Volatile var seriesGroups = "[]"
    /** Group to its titles. */
    @Volatile var movies = emptyMap<String, List<String>>()
    @Volatile var shows = emptyMap<String, List<String>>()
    /** What a group answers for "total" at each part, when not the real number. */
    @Volatile var totals: ((offset: Int) -> Int)? = null
    /** Titles are answered with an error. */
    @Volatile var fail = false
    /** Runs once, before titles are answered. */
    @Volatile var beforeTitles: (() -> Unit)? = null
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val address = "http://127.0.0.1:${server.localPort}"

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) { try { s.use(::answer) } catch (_: Exception) {} }
            }
        }
    }

    private fun answer(s: Socket) {
        val lines = s.getInputStream().bufferedReader()
        val target = lines.readLine()?.split(" ")?.getOrNull(1) ?: return
        while (!lines.readLine().isNullOrEmpty()) Unit
        asked += target
        val path = target.substringBefore('?')
        val action = Regex("action=(\\w+)").find(target)?.groupValues?.get(1)
        fun titles(all: Map<String, List<String>>): Pair<Int, String> {
            beforeTitles?.also { beforeTitles = null }?.invoke()
            val group = Regex("category_id=(\\w+)").find(target)?.groupValues?.get(1)
            return if (fail) 503 to "Not yet" else 200 to "[" + (if (group == null) all.values.flatten() else all[group].orEmpty()).joinToString(",") + "]"
        }
        fun search(): Pair<Int, String> {
            beforeTitles?.also { beforeTitles = null }?.invoke()
            if (fail) return 503 to "Not yet"
            fun param(name: String) = Regex("[?&]$name=([^&]*)").find(target)?.groupValues?.get(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
            val all = if (param("kind") == "movie") movies else shows
            val words = param("text")?.lowercase()?.split(" ").orEmpty()
            fun plain(t: String) = java.text.Normalizer.normalize(t.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("[^a-z0-9 ]"), "")
            val hits = (param("category_id")?.let { all[it].orEmpty() } ?: all.values.flatten())
                .filter { t -> plain(Regex("\"name\":\"([^\"]*)").find(t)!!.groupValues[1]).let { n -> words.all { it in n } } }
            val offset = param("offset")!!.toInt()
            return 200 to """{"total":${totals?.invoke(offset) ?: hits.size},"items":[${hits.drop(offset).take(param("limit")!!.toInt()).joinToString(",")}]}"""
        }
        fun groups(): String {
            val movie = "kind=movie" in target
            return (if (movie) movies else shows).entries.joinToString(",", "[", "]") { """{"category_id":"${it.key}","category_name":"x","roost_titles":${it.value.size}}""" }
        }
        val (code, body) = when {
            path == "/" -> front?.let { 200 to it } ?: (404 to "Not found")
            path != "/player_api.php" -> 200 to "picture"
            action == null && auth == 0 -> 200 to """{"user_info":{"auth":0}}"""
            action == null -> 200 to """{"user_info":{"auth":1,"status":"Active","active_cons":"1","max_connections":"3"},"server_info":{}${if (full) ",\"roost\":$offers" else ""}}"""
            action == "get_live_categories" -> 200 to """[{"category_id":"1","category_name":"US| NEWS","parent_id":0}]"""
            action == "get_live_streams" -> 200 to live
            action == "get_vod_categories" -> 200 to movieGroups
            action == "get_series_categories" -> 200 to seriesGroups
            action == "get_vod_streams" -> titles(movies)
            action == "get_series" -> titles(shows)
            action == "roost_search" -> search()
            action == "roost_groups" -> 200 to groups()
            action == "roost_report" -> 200 to """{"switched":$switched,"why":"test"}"""
            action == "roost_device" -> 200 to "{}"
            else -> 200 to "[]"
        }
        val bytes = body.toByteArray()
        s.getOutputStream().apply {
            write("HTTP/1.1 $code X\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            val gate = liveGate.takeIf { action == "get_live_streams" }
            val first = if (gate == null) 0 else bytes.size / 2
            write(bytes, 0, first); flush()
            gate?.await(60, java.util.concurrent.TimeUnit.SECONDS)
            write(bytes, first, bytes.size - first); flush()
        }
    }

    fun stop() = server.close()

    companion object {
        const val LIBRARY = """{"api":1,"report":["frozen"],"device":true,"library":["search","parts","titles"]}"""
        /** What its service for away from home says. */
        const val OUTSIDE = """{"api":1,"report":[],"device":false,"groups":[],"library":["search","parts","titles"]}"""
        const val FRONT = "Roost is running. Add it to an IPTV app as an Xtream source.\n"
        fun channel(id: Int, name: String) = """{"num":$id,"name":"$name","stream_type":"live","stream_id":$id,"stream_icon":"","epg_channel_id":"","added":"1","category_id":"1","tv_archive":0}"""
        fun movie(id: Int, name: String, group: String) = """{"num":$id,"name":"$name","stream_type":"movie","stream_id":$id,"stream_icon":"","rating":"","added":"$id","category_id":"$group","container_extension":"mp4"}"""
        fun show(id: Int, name: String, group: String) = """{"num":$id,"name":"$name","series_id":$id,"cover":"","plot":"","genre":"Drama","rating":"","category_id":"$group"}"""
        val CHANNELS = "[" + channel(1, "City News") + "," + channel(2, "Antenna 5") + "]"
    }
}
