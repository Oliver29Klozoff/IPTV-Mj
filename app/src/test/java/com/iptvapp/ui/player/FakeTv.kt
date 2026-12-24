package com.iptvapp.ui.player

import android.graphics.SurfaceTexture
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.view.Surface
import com.iptvapp.ui.cinematic.SampleProvider
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodec
import org.robolectric.shadows.ShadowMediaCodecList
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * A made-up live channel: a real MPEG-TS stream (25 pictures a second, a key picture every two
 * seconds, AAC sound) whose pictures hold nothing. [startMs] is where in the broadcast it starts.
 */
class FakeBroadcast(startMs: Long, private val bytesPerPicture: Int = 1_000) {
    private var picture = startMs / PICTURE_MS
    val atMs: Long get() = picture * PICTURE_MS
    private val counters = IntArray(0x2000)

    /** The next 40 ms. */
    fun next(): ByteArray {
        val out = ByteArrayOutputStream()
        val key = picture % PICTURES_PER_KEY == 0L
        val ticks = BASE + picture * PICTURE_TICKS
        if (picture % 10 == 0L || key) { section(out, 0, PAT); section(out, PMT_PID, PMT) }
        val unit = ByteArrayOutputStream().apply {
            write(START); write(byteArrayOf(9, 0xF0.toByte()))
            if (key) { write(START); write(SPS); write(START); write(PPS) }
            write(START); write(if (key) byteArrayOf(0x65, 0x88.toByte(), 0x84.toByte()) else byteArrayOf(0x41, 0x9A.toByte(), 0x24))
            write(ByteArray(if (key) bytesPerPicture * 4 else bytesPerPicture) { 0x55 })
        }.toByteArray()
        pes(out, VIDEO_PID, 0xE0, ticks, unit, pcr = ticks - PICTURE_TICKS * 5, key = key)
        // AAC frames whose time falls inside this picture's 40 ms.
        val first = (picture * PICTURE_TICKS + AAC_TICKS - 1) / AAC_TICKS
        val sound = ByteArrayOutputStream()
        var n = first
        while (n * AAC_TICKS < (picture + 1) * PICTURE_TICKS) { sound.write(AAC); n++ }
        if (WITH_SOUND && sound.size() > 0) pes(out, AUDIO_PID, 0xC0, BASE + first * AAC_TICKS, sound.toByteArray(), pcr = -1, key = false)
        picture++
        return out.toByteArray()
    }

    private fun pes(out: OutputStream, pid: Int, stream: Int, pts: Long, data: ByteArray, pcr: Long, key: Boolean) {
        val size = if (stream == 0xC0) data.size + 8 else 0
        val head = byteArrayOf(0, 0, 1, stream.toByte(), (size shr 8).toByte(), size.toByte(), 0x80.toByte(), 0x80.toByte(), 5,
            (0x21 or ((pts shr 29).toInt() and 0x0E)).toByte(), (pts shr 22).toByte(), (((pts shr 14).toInt() and 0xFE) or 1).toByte(), (pts shr 7).toByte(), (((pts shl 1).toInt() and 0xFE) or 1).toByte())
        packets(out, pid, head + data, pcr, key)
    }

    private fun packets(out: OutputStream, pid: Int, data: ByteArray, pcr: Long, key: Boolean) {
        var at = 0
        while (at < data.size) {
            val clock = at == 0 && pcr >= 0
            var field = if (clock) 8 else 0
            val room = 184 - field
            val take = minOf(room, data.size - at)
            // What is left of the last packet is filled up in its adaptation field.
            field += room - take
            val p = ByteArray(188)
            p[0] = 0x47
            p[1] = ((if (at == 0) 0x40 else 0) or (pid shr 8)).toByte()
            p[2] = pid.toByte()
            p[3] = ((if (field > 0) 0x30 else 0x10) or (counters[pid]++ and 15)).toByte()
            if (field > 0) {
                p[4] = (field - 1).toByte()
                if (field > 1) {
                    p[5] = ((if (clock) 0x10 else 0) or (if (key && at == 0) 0x40 else 0)).toByte()
                    for (i in 6 until 4 + field) p[i] = -1
                    if (clock) { p[6] = (pcr shr 25).toByte(); p[7] = (pcr shr 17).toByte(); p[8] = (pcr shr 9).toByte(); p[9] = (pcr shr 1).toByte(); p[10] = (((pcr and 1) shl 7).toInt() or 0x7E).toByte(); p[11] = 0 }
                }
            }
            System.arraycopy(data, at, p, 4 + field, take)
            out.write(p)
            at += take
        }
    }

    private fun section(out: OutputStream, pid: Int, body: ByteArray) {
        val p = ByteArray(188) { -1 }
        p[0] = 0x47; p[1] = (0x40 or (pid shr 8)).toByte(); p[2] = pid.toByte(); p[3] = (0x10 or (counters[pid]++ and 15)).toByte(); p[4] = 0
        System.arraycopy(body, 0, p, 5, body.size)
        out.write(p)
    }

    companion object {
        const val PICTURE_MS = 40L
        private const val PICTURES_PER_KEY = 50L
        private const val PICTURE_TICKS = 3_600L
        private const val AAC_TICKS = 1_920L
        private const val BASE = 900_000L
        /** Off: an AudioTrack on a computer never says how much it played, and the player's clock waits for that. */
        private const val WITH_SOUND = false
        private const val PMT_PID = 0x1000
        private const val VIDEO_PID = 0x100
        private const val AUDIO_PID = 0x101
        private val START = byteArrayOf(0, 0, 0, 1)
        private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        private val SPS = hex("6742c00dda05067e7c0440000003004000000c83c50aa8")
        private val PPS = hex("68ce32c8")
        private val AAC = ByteArray(107).also { f -> hex("fff14c80000ffc").copyInto(f); f[3] = (0x80 or (107 shr 11)).toByte(); f[4] = (107 shr 3).toByte(); f[5] = (((107 and 7) shl 5) or 0x1F).toByte() }
        private fun signed(body: ByteArray): ByteArray {
            var crc = -1
            for (b in body) { crc = crc xor (b.toInt() shl 24); repeat(8) { crc = if (crc < 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1 } }
            return body + byteArrayOf((crc shr 24).toByte(), (crc shr 16).toByte(), (crc shr 8).toByte(), crc.toByte())
        }
        private val PAT = signed(hex("00b00d0001c100000001f000"))
        private val PMT = signed(hex(if (WITH_SOUND) "02b0170001c10000e100f0001be100f0000fe101f000" else "02b0120001c10000e100f0001be100f000"))

        /** That much of the broadcast, as one file. */
        fun piece(fromMs: Long, toMs: Long, bytesPerPicture: Int = 1_000): ByteArray = FakeBroadcast(fromMs, bytesPerPicture).run {
            ByteArrayOutputStream().also { while (atMs < toMs) it.write(next()) }.toByteArray()
        }
    }
}

/**
 * Puts [FakeBroadcast]s on a [SampleProvider], the two ways IPTV providers do: one endless stream
 * that starts with what the provider has at hand ([burstMs]), or a list of the last [pieces] pieces.
 */
class FakeTv(
    private val provider: SampleProvider,
    private val pieceMs: Long = 0L,
    private val pieces: Int = 4,
    private val burstMs: Long = 5_000L,
    /** Before it answers a new channel: the account is checked, the stream is found. */
    private val answerMs: Long = 250L,
    /** How many times faster than the broadcast the line is. */
    private val speed: Int = 5,
    private val bytesPerPicture: Int = 1_000,
    /** Every [hiccupEveryMs] nothing arrives for [hiccupMs]; then what was held back comes at once. */
    private val hiccupEveryMs: Long = 0L,
    private val hiccupMs: Long = 0L,
) {
    /** Waits out a hiccup, if there is one now. */
    private fun hiccup() { if (hiccupEveryMs > 0) (hiccupMs - clock() % hiccupEveryMs).let { if (it > 0) Thread.sleep(it) } }
    /** Where in its broadcast a channel is, against the computer's clock. */
    private val phase = ConcurrentHashMap<Int, Long>()
    /** Streams open at once: never more than one per account. */
    val open = java.util.concurrent.atomic.AtomicInteger()
    @Volatile var mostOpen = 0
    /** Channels that refuse, by status, and how often still (for good if not said). */
    val refuses = ConcurrentHashMap<Int, Int>()
    val refusals = ConcurrentHashMap<Int, java.util.concurrent.atomic.AtomicInteger>()
    /** Channels that take their time to answer. */
    val slow = ConcurrentHashMap<Int, Long>()

    /** Off the air until then: what is open closes, and it refuses. */
    private val offUntil = ConcurrentHashMap<Int, Long>()
    fun off(id: Int, forMs: Long = 86_400_000L) { offUntil[id] = clock() + forMs }
    fun back(id: Int) { offUntil.remove(id) }
    private fun isOff(id: Int) = (offUntil[id] ?: 0L) > clock()
    /** Stays connected and says nothing more. */
    val silent: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    private fun clock() = System.nanoTime() / 1_000_000
    /** Makes [id]'s broadcast be [intoMs] into a piece (or into a key picture's two seconds) right now. */
    fun align(id: Int, intoMs: Long) { val every = if (pieceMs > 0) pieceMs else 2_000L; phase[id] = 600_000L + intoMs - clock() % every + every }
    private fun now(id: Int) = clock() + (phase[id] ?: 600_000L)

    init { provider.tv = ::serve }

    private fun OutputStream.head(status: Int, type: String, size: Int? = null) =
        write("HTTP/1.1 $status X\r\nContent-Type: $type\r\nConnection: close\r\n${size?.let { "Content-Length: $it\r\n" }.orEmpty()}\r\n".toByteArray())

    private fun serve(path: String, socket: java.net.Socket): Boolean {
        val out = socket.getOutputStream()
        PIECE.find(path)?.let { m ->
            val id = m.groupValues[1].toInt(); val n = m.groupValues[2].toLong()
            Thread.sleep(40)
            if (isOff(id)) { out.head(503, "text/plain", 0); out.flush(); return true }
            val bytes = FakeBroadcast.piece(n * pieceMs, (n + 1) * pieceMs, bytesPerPicture)
            out.head(200, "video/mp2t", bytes.size)
            val parts = 20
            for (i in 0 until parts) {
                Thread.sleep(pieceMs / speed / parts)
                hiccup()
                out.write(bytes, bytes.size * i / parts, bytes.size * (i + 1) / parts - bytes.size * i / parts)
            }
            out.flush()
            return true
        }
        val id = CHANNEL.find(path)?.groupValues?.get(1)?.toInt() ?: return false
        val request = SampleProvider.LiveRequest(id, android.os.SystemClock.elapsedRealtime())
        provider.live += request
        val first = provider.live.dropLast(1).lastOrNull()?.id != id
        hiccup()
        if (first || pieceMs == 0L || path.endsWith(".ts")) Thread.sleep(slow[id] ?: answerMs) else Thread.sleep(40)
        if (isOff(id)) { out.head(503, "text/plain", 0); out.flush(); return true }
        if ((refusals[id]?.getAndDecrement() ?: 1) > 0) refuses[id]?.let { out.head(it, "text/plain", 0); out.flush(); return true }
        // An extra provider is always asked for the stream (.ts), also when the main one is asked for its list.
        if (pieceMs > 0 && !path.substringBefore('?').endsWith(".ts")) {
            val newest = now(id) / pieceMs - 1
            val text = buildString {
                append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:${(pieceMs + 999) / 1000}\n#EXT-X-MEDIA-SEQUENCE:${newest - pieces + 1}\n")
                for (n in newest - pieces + 1..newest) append("#EXTINF:${pieceMs / 1000.0},\n/pieces/$id/$n.ts\n")
            }.toByteArray()
            out.head(200, "application/vnd.apple.mpegurl", text.size)
            out.write(text); out.flush()
            return true
        }
        mostOpen = maxOf(mostOpen, open.incrementAndGet())
        // Closed the moment the player lets go, not when the next picture can't be sent.
        val closed = java.util.concurrent.atomic.AtomicBoolean()
        fun left() { if (closed.compareAndSet(false, true)) { open.decrementAndGet(); request.closedAtMs = android.os.SystemClock.elapsedRealtime() } }
        kotlin.concurrent.thread(isDaemon = true) { runCatching { while (socket.getInputStream().read() >= 0) Unit }; left() }
        try {
            out.head(200, "video/mp2t")
            val stream = FakeBroadcast(now(id) - burstMs, bytesPerPicture)
            var sent = 0L
            while (!socket.isClosed && !closed.get() && !isOff(id)) {
                if (id in silent) { out.flush(); Thread.sleep(5); continue }
                if (stream.atMs + FakeBroadcast.PICTURE_MS > now(id)) { out.flush(); Thread.sleep(5); continue }
                hiccup()
                out.write(stream.next())
                sent++
                if (sent % 5 == 0L && now(id) - stream.atMs > 200) { out.flush(); Thread.sleep(5 * FakeBroadcast.PICTURE_MS / speed) }
            }
        } finally { left() }
        return true
    }

    companion object {
        private val PIECE = Regex("^/pieces/(\\d+)/(\\d+)\\.ts")
        private val CHANNEL = Regex("^/live/.*/(\\d+)\\.(ts|m3u8)")

        /** This device can decode H.264 and AAC, and pretends to. */
        fun decoders() {
            for (mime in listOf(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_AUDIO_AAC)) {
                val video = mime == MediaFormat.MIMETYPE_VIDEO_AVC
                val name = "test.decoder.${mime.substringAfter('/')}"
                val format = if (video) MediaFormat.createVideoFormat(mime, 1920, 1080) else MediaFormat.createAudioFormat(mime, 48_000, 2)
                val caps = MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder().setMediaFormat(format)
                if (video) caps.setColorFormats(intArrayOf(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible))
                caps.setProfileLevels(arrayOf(MediaCodecInfo.CodecProfileLevel().apply {
                    profile = if (video) MediaCodecInfo.CodecProfileLevel.AVCProfileHigh else MediaCodecInfo.CodecProfileLevel.AACObjectLC
                    level = if (video) MediaCodecInfo.CodecProfileLevel.AVCLevel51 else 0
                }))
                ShadowMediaCodecList.addCodec(MediaCodecInfoBuilder.newBuilder().setName(name).setIsEncoder(false).setCapabilities(caps.build()).build())
                ShadowMediaCodec.addDecoder(name, ShadowMediaCodec.CodecConfig(300_000, 300_000) { from, to ->
                    // Sound comes out as its 1,024 silent samples in stereo: the player's clock follows it.
                    if (video) to.put(from) else if (from.hasRemaining()) { from.position(from.limit()); to.put(ByteArray(4_096)) }
                })
            }
        }

        fun surface() = Surface(SurfaceTexture(1))
    }
}

/** On a Windows computer a file's address loses its folders, so the rewind buffer's pieces couldn't be found. */
@org.robolectric.annotation.Implements(android.net.Uri::class)
class ComputerFiles {
    companion object {
        @JvmStatic @org.robolectric.annotation.Implementation
        fun fromFile(file: java.io.File): android.net.Uri = android.net.Uri.parse("file://" + file.absolutePath.replace('\\', '/').let { if (it.startsWith("/")) it else "/$it" }.replace(" ", "%20"))
    }
}
