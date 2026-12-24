package com.iptvapp.ui.cinematic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import java.util.concurrent.ConcurrentHashMap

/** Answers movie and series pages and draws their pictures, on this computer only. Everything else is refused. */
class SampleProvider {
    private val pictures = ConcurrentHashMap<String, ByteArray>()
    val asked: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())
    /** Streams it says it has (nothing in them). */
    @Volatile var plays: Regex? = null
    /** One request for a live stream: which channel, and when (the device's clock). */
    class LiveRequest(val id: Int, val atMs: Long, @Volatile var closedAtMs: Long = 0L)
    val live: MutableList<LiveRequest> = java.util.concurrent.CopyOnWriteArrayList()
    /** Set to answer live streams: they open and say nothing until the player lets go. Or a refusal, by status. */
    @Volatile var liveStatus: ((Int) -> Int)? = null
    /** Answers what it wants to by itself (see FakeTv): true if it did. */
    @Volatile var tv: ((String, java.net.Socket) -> Boolean)? = null
    /** Its whole guide (xmltv.php), if it has one, and how often that was downloaded. */
    @Volatile var guide: String? = null
    val guides = java.util.concurrent.atomic.AtomicInteger()
    private val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    val address: String

    /** One request, one answer, closed. */
    private fun answer(socket: java.net.Socket) = socket.use {
        val reader = it.getInputStream().bufferedReader()
        val path = reader.readLine()?.split(' ')?.getOrNull(1) ?: return@use
        while (!reader.readLine().isNullOrEmpty()) Unit
        if (tv?.invoke(path, it) == true) return@use
        val (type, body) = when {
            path.startsWith("/art/") -> "image/png" to pictures[path.removePrefix("/art/")]
            liveStatus != null && LIVE.containsMatchIn(path) -> {
                val request = LiveRequest(LIVE.find(path)!!.groupValues[1].toInt(), android.os.SystemClock.elapsedRealtime())
                live += request
                val status = liveStatus!!(request.id)
                val out = it.getOutputStream()
                out.write("HTTP/1.1 $status X\r\nContent-Type: video/mp2t\r\nConnection: close\r\n${if (status == 200) "" else "Content-Length: 0\r\n"}\r\n".toByteArray())
                out.flush()
                if (status == 200) runCatching { while (it.getInputStream().read() >= 0) Unit }
                request.closedAtMs = android.os.SystemClock.elapsedRealtime()
                return@use
            }
            plays?.matches(path) == true -> "video/mp2t" to ByteArray(1)
            path.startsWith("/xmltv.php") && guide != null -> {
                guides.incrementAndGet()
                // Long enough for another refresh to start meanwhile.
                Thread.sleep(400)
                "application/xml" to guide!!.toByteArray()
            }
            path.startsWith("/player_api.php") -> {
                val action = Regex("action=(\\w+)").find(path)?.groupValues?.get(1).orEmpty()
                asked += action
                "application/json" to when (action) {
                    "get_vod_info" -> MOVIE
                    "get_series_info" -> SERIES
                    else -> null
                }?.replace("HOST", address)?.toByteArray()
            }
            else -> "text/plain" to null
        }
        it.getOutputStream().apply {
            write("HTTP/1.1 ${if (body == null) "500 No" else "200 OK"}\r\nContent-Type: $type\r\nContent-Length: ${body?.size ?: 0}\r\nConnection: close\r\n\r\n".toByteArray())
            body?.let(::write)
            flush()
        }
    }

    init {
        address = "http://127.0.0.1:${server.localPort}"
        kotlin.concurrent.thread(isDaemon = true, name = "sample-provider") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { answer(socket) } }
            }
        }
        for (n in 0 until 3) picture("wide$n", 960, 540)
        for (n in 1..6) picture("ep$n", 320, 180)
    }

    fun stop() = server.close()

    /** Draws "\$name.png" (made-up landscapes, not anyone's artwork) and returns its address. */
    fun picture(name: String, w: Int = 300, h: Int = 450): String {
        pictures.getOrPut("$name.png") { draw(name, w, h) }
        return "$address/art/$name.png"
    }

    /** A made-up channel's logo: its initials on nothing, as most real ones are. */
    fun logo(channel: String): String {
        val name = "logo" + channel.filter(Char::isLetterOrDigit)
        pictures.getOrPut("$name.png") {
            val bmp = Bitmap.createBitmap(240, 120, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val hue = ((channel.hashCode() * 7919) and 0x7FFFFFFF) % 360f
            p.color = Color.HSVToColor(floatArrayOf(hue, 0.6f, 0.95f))
            c.drawRoundRect(6f, 26f, 74f, 94f, 18f, 18f, p)
            p.color = Color.WHITE
            p.textSize = 62f
            p.isFakeBoldText = true
            c.drawText(channel.split(' ').take(2).joinToString("") { it.take(1) }.uppercase(), 88f, 82f, p)
            java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
        return "$address/art/$name.png"
    }

    private fun draw(name: String, w: Int, h: Int): ByteArray {
        val hue = ((name.hashCode() * 7919) and 0x7FFFFFFF) % 360f
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun hsv(a: Float, s: Float, v: Float) = Color.HSVToColor(floatArrayOf((a + 360) % 360, s, v))
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), hsv(hue, 0.55f, 0.35f), hsv(hue + 50, 0.6f, 0.75f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = RadialGradient(w * 0.72f, h * 0.38f, h * 0.35f, Color.argb(230, 255, 232, 190), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        for (layer in 0..2) {
            p.color = hsv(hue + 20, 0.5f, 0.30f - layer * 0.09f)
            c.drawPath(Path().apply {
                moveTo(0f, h.toFloat())
                val base = h * (0.62f + layer * 0.12f)
                for (i in 0..12) lineTo(w * i / 12f, base + kotlin.math.sin(i * 1.3 + layer * 2 + hue).toFloat() * h * 0.05f)
                lineTo(w.toFloat(), h.toFloat()); close()
            }, p)
        }
        return java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private companion object {
        val LIVE = Regex("^/live/.*/(\\d+)\\.(ts|m3u8)")
        const val PLOT = "When the last ferry leaves without its captain, four people on the island have until morning to work out why, and which of them already knew."
        const val MOVIE = """{"info":{"name":"The Long Tide","plot":"$PLOT","genre":"Drama, Mystery","releasedate":"2021-03-04","duration":"01:50:00","rating":"7.4","actors":"R. Ellery, S. Okafor, J. Lind","director":"M. Aster","youtube_trailer":"abc","backdrop_path":["HOST/art/wide0.png"]},"movie_data":null}"""
        val SERIES = """{"info":{"name":"Harbor Lights","plot":"$PLOT","genre":"Drama","rating":"8.0","youtube_trailer":"abc","backdrop_path":["HOST/art/wide1.png"]},"seasons":[],"episodes":{""" +
            (1..2).joinToString(",") { s -> "\"$s\":[" + (1..6).joinToString(",") { e ->
                """{"id":"$s${e}0","episode_num":$e,"title":"${listOf("The Ferry", "Low Water", "What the Lamp Saw", "A Second Key", "Fog", "Home by Morning")[e - 1]}","container_extension":"mkv","season":$s,"info":{"plot":"$PLOT","movie_image":"HOST/art/ep$e.png"}}"""
            } + "]" } + "}}"
    }
}
