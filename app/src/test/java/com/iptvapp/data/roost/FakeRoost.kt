package com.iptvapp.data.roost

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** A stand-in for Roost on this computer. [front]: what its first page says; null makes it an address away from home. */
class FakeRoost(@Volatile var front: String? = FRONT, @Volatile var full: Boolean = true, @Volatile var auth: Int = 1) {
    val asked = CopyOnWriteArrayList<String>()
    @Volatile var live = CHANNELS
    private val threads = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = threads
        createContext("/") { x ->
            asked += x.requestURI.toString()
            val action = Regex("action=(\\w+)").find(x.requestURI.query.orEmpty())?.groupValues?.get(1)
            val (code, body) = when {
                x.requestURI.path == "/" -> front?.let { 200 to it } ?: (404 to "Not found")
                x.requestURI.path != "/player_api.php" -> 200 to "picture"
                action == null && auth == 0 -> 200 to """{"user_info":{"auth":0}}"""
                action == null -> 200 to """{"user_info":{"auth":1,"status":"Active"},"server_info":{}${if (full) ",\"roost\":{\"api\":1}" else ""}}"""
                action == "get_live_categories" -> 200 to """[{"category_id":"1","category_name":"US| NEWS","parent_id":0}]"""
                action == "get_live_streams" -> 200 to live
                else -> 200 to "[]"
            }
            val bytes = body.toByteArray()
            x.sendResponseHeaders(code, bytes.size.toLong())
            x.responseBody.use { it.write(bytes) }
        }
        start()
    }
    val address = "http://127.0.0.1:${server.address.port}"
    fun stop() { server.stop(0); threads.shutdownNow() }

    companion object {
        const val FRONT = "Roost is running. Add it to an IPTV app as an Xtream source.\n"
        fun channel(id: Int, name: String) = """{"num":$id,"name":"$name","stream_type":"live","stream_id":$id,"stream_icon":"","epg_channel_id":"","added":"1","category_id":"1","tv_archive":0}"""
        val CHANNELS = "[" + channel(1, "City News") + "," + channel(2, "Antenna 5") + "]"
    }
}
