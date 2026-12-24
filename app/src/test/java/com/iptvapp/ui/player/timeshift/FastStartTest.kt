package com.iptvapp.ui.player.timeshift

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import com.iptvapp.ui.player.FakeBroadcast
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** v8.67: the rewind buffer has a channel's first seconds ready sooner, and holds no less of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FastStartTest {
    private val root: File = Files.createTempDirectory("faststart").toFile()
    private fun store() = TimeshiftStore(File(root, "s1"), 1_800_000L, 100_000_000L, { 10_000_000_000L })
    @org.junit.After fun clean() { root.deleteRecursively() }

    private fun list(first: Long, n: Int, seconds: Int) = "#EXTM3U\n#EXT-X-TARGETDURATION:$seconds\n#EXT-X-MEDIA-SEQUENCE:$first\n" +
        (first until first + n).joinToString("") { "#EXTINF:$seconds.0,\np$it.ts\n" }

    /** Which pieces it takes at first, and how many were there when the player was told. */
    private fun opening(startMs: Long, n: Int, seconds: Int): Pair<List<String>, Int> {
        val took = ArrayList<String>(); var told = -1
        val store = store()
        val ingest = HlsIngest(store, startMs = startMs, onFirst = { told = store.segmentCount() }) { url, onData -> took += url.substringAfterLast('/'); onData(ByteArray(376) { 0x47 }, 376); true }
        ingest.ingest("http://provider/live/1.m3u8", list(100, n, seconds))
        return took to told
    }

    @Test fun `enough pieces for the player to start with, and it is told at the first`() {
        assertEquals(listOf("p101.ts", "p102.ts", "p103.ts") to 1, opening(15_000, 4, 6))
        assertEquals(listOf("p100.ts", "p101.ts") to 1, opening(15_000, 2, 10))
        assertEquals("all there is", listOf("p100.ts") to 1, opening(15_000, 1, 6))
    }

    /** Sports Mode stays close to the game: three seconds are one piece, the newest. */
    @Test fun `no more than the player wants`() {
        assertEquals(listOf("p103.ts") to 1, opening(3_000, 4, 6))
        assertEquals(listOf("p103.ts") to 1, opening(0, 4, 6))
    }

    @Test fun `the list goes on after the pieces it began with`() {
        val took = ArrayList<String>()
        val store = store()
        val ingest = HlsIngest(store, startMs = 12_000) { url, onData -> took += url.substringAfterLast('/'); onData(ByteArray(376) { 0x47 }, 376); true }
        assertTrue(ingest.ingest("http://provider/1.m3u8", list(100, 4, 6)) is Step.Grew)
        assertTrue(ingest.started)
        assertEquals(Step.Wait, ingest.ingest("http://provider/1.m3u8", list(100, 4, 6)))
        assertEquals(Step.Grew, ingest.ingest("http://provider/1.m3u8", list(101, 4, 6)))
        assertEquals(listOf("p102.ts", "p103.ts", "p104.ts"), took)
        assertEquals(3, store.segmentCount())
    }

    /** [read] hands out the piece in bits; false breaks it off. */
    private fun asItComes(n: Int, seconds: Int, startMs: Long, read: (String, (ByteArray, Int) -> Unit) -> Boolean): Triple<HlsIngest, TimeshiftStore, IntArray> {
        val store = store(); val told = intArrayOf(-1)
        val ingest = HlsIngest(store, startMs = startMs, onFirst = { told[0] = store.segmentCount() }, fetch = read)
        return Triple(ingest, store, told)
    }
    private fun bits(bytes: ByteArray, onData: (ByteArray, Int) -> Unit) { val b = ByteArray(1_000); bytes.inputStream().use { while (true) { val k = it.read(b); if (k < 0) break; onData(b, k) } } }

    @Test fun `a piece can be played while it arrives`() {
        val held = ArrayList<Int>(); lateinit var store: TimeshiftStore
        val made = asItComes(4, 6, 12_000) { url, onData ->
            val n = url.substringAfterLast("p").substringBefore(".").toLong()
            bits(FakeBroadcast.piece(n * 6_000, n * 6_000 + 6_000)) { b, k -> onData(b, k); held += store.segmentCount() }
            true
        }
        store = made.second
        assertTrue(made.first.ingest("http://provider/1.m3u8", list(100, 4, 6)) is Step.Grew)
        assertEquals("the player is told after the first second of it", 1, made.third[0])
        assertTrue("$held", held[held.size / 2] >= 5)
        assertEquals("and it adds up to what the provider said", 12_000L, store.retainedDurationMs())
        assertEquals(Step.Wait, made.first.ingest("http://provider/1.m3u8", list(100, 4, 6)))
        assertEquals(Step.Grew, made.first.ingest("http://provider/1.m3u8", list(101, 4, 6)))
        assertEquals(18_000L, store.retainedDurationMs())
        assertFalse(store.playlistFile.readText().contains("DISCONTINUITY"))
    }

    /** Half a minute in, a piece of the provider's becomes bits of two seconds that begin with a key picture. */
    @Test fun `later on the bits are longer`() {
        val (ingest, store, _) = asItComes(4, 6, 6_000) { url, onData -> val n = url.substringAfterLast("p").substringBefore(".").toLong(); bits(FakeBroadcast.piece(n * 6_000, n * 6_000 + 6_000), onData); true }
        for (n in 100L..110L) ingest.ingest("http://provider/1.m3u8", list(n, 4, 6))
        val seconds = Regex("#EXTINF:([\\d.]+)").findAll(store.playlistFile.readText()).map { it.groupValues[1].toDouble() }.toList()
        assertTrue("$seconds", seconds.take(15).all { it <= 1.1 } && seconds.takeLast(9).all { it in 1.7..2.3 })
        assertEquals(66_000L, store.retainedDurationMs())
    }

    /** Ten seconds of a 4K channel at 25 Mbps: more than the 20 MB a piece could have, and it was held in memory whole. */
    @Test fun `a long piece of a 4K channel`() {
        var most = 0L
        val (ingest, store, _) = asItComes(2, 10, 0) { _, onData ->
            val stream = FakeBroadcast(1_010_000, bytesPerPicture = 115_000)
            var given = 0L
            while (stream.atMs < 1_020_000) { val b = stream.next(); given += b.size; onData(b, b.size); most = maxOf(most, given - File(root, "s1").walkTopDown().filter { it.isFile }.sumOf { it.length() }) }
            true
        }
        assertTrue(ingest.ingest("http://provider/1.m3u8", list(100, 2, 10)) is Step.Grew)
        assertTrue("${store.totalBytes}", store.totalBytes > 28_000_000)
        assertEquals(10_000L, store.retainedDurationMs())
        assertTrue("held at most $most bytes", most < 6_000_000)
    }

    @Test fun `sound that isn't a transport stream is stored as it came`() {
        val sound = ByteArray(5_000) { (it % 251).toByte() }
        val (ingest, store, _) = asItComes(1, 6, 0) { _, onData -> bits(sound, onData); true }
        assertTrue(ingest.ingest("http://provider/1.m3u8", list(100, 1, 6)) is Step.Grew)
        assertEquals(1, store.segmentCount())
        assertTrue(File(store.playlistFile.parentFile, "seg-00000000.ts").readBytes().contentEquals(sound))
    }

    private fun TimeshiftStore.bytes() = playlistFile.readLines().filter { it.endsWith(".ts") }.map { File(playlistFile.parentFile, it).readBytes() }

    /** It is asked for again: nothing is stored twice, and nothing is missing. */
    @Test fun `a piece that breaks off half way`() {
        val piece = FakeBroadcast.piece(618_000, 624_000)
        val untouched = asItComes(4, 6, 6_000) { _, onData -> bits(piece, onData); true }.let { (i, s, _) -> i.ingest("http://provider/1.m3u8", list(100, 4, 6)); s.bytes().also { s.deleteAll() } }
        var times = 0
        val (ingest, store, told) = asItComes(4, 6, 6_000) { _, onData -> if (times++ == 0) { bits(piece.copyOf(piece.size / 2 + 77), onData); false } else { bits(piece, onData); true } }
        assertEquals(Step.Failed, ingest.ingest("http://provider/1.m3u8", list(100, 4, 6)))
        assertEquals("the player has begun with what there is", 1, told[0])
        assertTrue(store.segmentCount() in 2..3)
        // The list has moved on meanwhile: it still goes on with this piece.
        assertEquals(Step.Grew, ingest.ingest("http://provider/1.m3u8", list(100, 5, 6)))
        assertTrue(store.bytes().take(untouched.size).zip(untouched).all { (a, b) -> a.contentEquals(b) })
        assertFalse(store.playlistFile.readText().contains("DISCONTINUITY"))
    }

    @Test fun `the rest of a piece that is no longer on offer`() {
        var times = 0
        val (ingest, store, _) = asItComes(4, 6, 6_000) { _, onData -> if (times++ == 0) { bits(FakeBroadcast.piece(618_000, 621_000), onData); false } else { bits(FakeBroadcast.piece(630_000, 636_000), onData); true } }
        assertEquals(Step.Failed, ingest.ingest("http://provider/1.m3u8", list(100, 4, 6)))
        val kept = store.segmentCount()
        assertEquals(Step.Grew, ingest.ingest("http://provider/1.m3u8", list(105, 1, 6)))
        assertTrue(store.segmentCount() > kept)
        assertEquals("what follows is marked as a gap", 1, Regex("DISCONTINUITY").findAll(store.playlistFile.readText()).count())
    }

    @Test fun `one that breaks off before anything came is asked for again`() {
        var times = 0
        val (ingest, store, _) = asItComes(4, 6, 6_000) { _, onData -> if (times++ == 0) false else { bits(FakeBroadcast.piece(618_000, 624_000), onData); true } }
        assertEquals(Step.Failed, ingest.ingest("http://provider/1.m3u8", list(100, 4, 6)))
        assertFalse(ingest.started)
        assertTrue(ingest.ingest("http://provider/1.m3u8", list(100, 4, 6)) is Step.Grew)
        assertEquals(6_000L, store.retainedDurationMs())
        assertFalse(store.playlistFile.readText().contains("DISCONTINUITY"))
    }

    /** The channel is left between two pieces: the next one isn't asked for. */
    @Test fun `leaving while it begins`() {
        var running = true; var asked = 0
        val ingest = HlsIngest(store(), stillRunning = { running }, startMs = 15_000) { _, onData -> asked++; running = false; onData(ByteArray(376) { 0x47 }, 376); true }
        assertEquals(Step.Failed, ingest.ingest("http://provider/1.m3u8", list(100, 4, 6)))
        assertEquals(1, asked)
    }

    /** One endless stream, cut: how long each piece is. */
    private fun cut(ms: Long, from: Long, afterMs: Long = 0L, cutter: TsCutter = TsCutter(clock = { 0L })): List<TsCutter.Cut> {
        val stream = FakeBroadcast(from + afterMs)
        val out = ArrayList<TsCutter.Cut>()
        while (stream.atMs < from + afterMs + ms) stream.next().let { out += cutter.feed(it, 0, it.size) }
        return out
    }

    @Test fun `short pieces first, then longer ones that begin with a key picture`() {
        val pieces = cut(60_000, from = 700)
        val start = pieces.takeWhile { it.durationMs < 1_900 }
        assertTrue("${start.map { it.durationMs }}", start.sumOf { it.durationMs } in 20_000L..22_000L && start.all { it.durationMs in 500L..1_100L })
        val later = pieces.drop(start.size)
        assertTrue("${later.map { it.durationMs }}", later.drop(1).all { it.durationMs == 2_000L })
        assertTrue(later.drop(1).all { p -> (0 until p.bytes.size / 188).any { TsCutter.randomAccess(p.bytes, it * 188) } })
        assertTrue("whole packets", pieces.all { it.bytes.size % 188 == 0 })
        assertTrue("tables first", pieces.drop(1).all { TsCutter.pidOf(it.bytes, 0) == 0 })
        assertEquals("nothing is lost or counted twice", 60_000.0, pieces.sumOf { it.durationMs }.toDouble(), 5_000.0)
    }

    @Test fun `short pieces again after the connection dropped`() {
        val cutter = TsCutter(clock = { 0L })
        cut(40_000, from = 0, cutter = cutter)
        cutter.markDiscontinuity()
        val after = cut(6_000, from = 50_000, cutter = cutter)
        assertTrue("${after.map { it.durationMs }}", after.size >= 4 && after.first().discontinuity && after.drop(1).none { it.discontinuity })
    }

    // ── where live is ──

    /** Two pieces of ten seconds to begin with: 20 s behind the newest, and up to 25 while the next one comes. */
    @Test fun `a channel just tuned to is live, however long its pieces are`() {
        val spot = LiveSpot()
        for (behind in listOf(20_000L, 16_000L, 25_000L, 15_500L, 24_000L)) assertTrue(behind - spot.holdbackMs(15_000, behind) <= 0)
        spot.movedAway(18_000)
        assertEquals("ten seconds back from there is ten seconds behind", 10_000L, 28_000L - spot.holdbackMs(15_000, 28_000))
        spot.movedAway(28_000)
        assertEquals("and ten more are twenty", 20_000L, 38_000L - spot.holdbackMs(15_000, 38_000))
        assertEquals("a pause counts from where it began", 60_000L, 78_000L - spot.holdbackMs(15_000, null))
        spot.backToLive()
        assertEquals(25_000L, spot.holdbackMs(15_000, 25_000))
        spot.tuned()
        assertEquals("the next channel has its own", 15_000L, spot.holdbackMs(15_000, 12_000))
    }

    @Test fun `a line that keeps stopping doesn't move live for ever`() = assertEquals(30_000L, LiveSpot().holdbackMs(15_000, 90_000))

    // ── a list the player gets handed ──

    private fun DataSource.text(url: String): Pair<String, String> { open(DataSpec(Uri.parse(url))); val b = ByteArray(4_096); val out = StringBuilder(); while (true) { val n = read(b, 0, b.size); if (n < 0) break; out.append(String(b, 0, n)) }; return out.toString() to uri.toString().also { close() } }

    @Test fun `the player's first request for a list that was just read is answered with it, once`() {
        var now = 0L; var asked = 0
        val seen = SeenPlaylist { now }
        val source = seen.over(DataSource.Factory { asked++; androidx.media3.datasource.ByteArrayDataSource("from the provider".toByteArray()) }).createDataSource()
        asked = 0
        seen.put("http://p/live/1.m3u8", "http://edge/x/1.m3u8?t=1", "#EXTM3U\nseen")
        assertEquals("another channel's isn't", "from the provider", source.text("http://p/live/2.m3u8").first)
        assertEquals("#EXTM3U\nseen" to "http://edge/x/1.m3u8?t=1", source.text("http://p/live/1.m3u8"))
        assertEquals("the next time it is asked for", "from the provider", source.text("http://p/live/1.m3u8").first)
        seen.put("http://p/live/1.m3u8", "http://p/live/1.m3u8", "#EXTM3U\nold")
        now = SeenPlaylist.FRESH_MS
        assertEquals("a live list is soon old", "from the provider", source.text("http://p/live/1.m3u8").first)
    }

    // ── how often the player looks ──

    private fun parse(parsers: androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory, text: String) =
        parsers.createPlaylistParser().parse(Uri.parse("file:///s1/index.m3u8"), text.byteInputStream()) as HlsMediaPlaylist

    @Test fun `the player looks twice a second, and the list says what it always said`() {
        val text = TimeshiftPlaylist.render(listOf(TimeshiftPlaylist.Segment(7, 1_000, "seg-00000007.ts", false), TimeshiftPlaylist.Segment(8, 4_000, "seg-00000008.ts", true)))
        assertTrue(text.contains("#EXT-X-TARGETDURATION:8"))
        val parsers = RewindPlaylist.parsers(DefaultHlsPlaylistParserFactory())
        val quick = parse(parsers, text); val plain = parse(DefaultHlsPlaylistParserFactory(), text)
        assertEquals(RewindPlaylist.LOOK_AGAIN_MS * 1_000, quick.targetDurationUs)
        assertEquals(8_000_000L, plain.targetDurationUs)
        assertEquals(plain.mediaSequence, quick.mediaSequence)
        assertEquals(plain.durationUs, quick.durationUs)
        assertEquals(plain.segments.map { Triple(it.url, it.durationUs, it.relativeDiscontinuitySequence) }, quick.segments.map { Triple(it.url, it.durationUs, it.relativeDiscontinuitySequence) })
        assertFalse(quick.hasEndTag)
        assertTrue(parse(parsers, text + "#EXT-X-ENDLIST\n").hasEndTag)
    }

    @Test fun `an unchanged list isn't worked through again`() {
        val parsers = RewindPlaylist.parsers(DefaultHlsPlaylistParserFactory())
        val a = TimeshiftPlaylist.render(listOf(TimeshiftPlaylist.Segment(1, 1_000, "seg-00000001.ts", false)))
        val b = TimeshiftPlaylist.render(listOf(TimeshiftPlaylist.Segment(1, 1_000, "seg-00000001.ts", false), TimeshiftPlaylist.Segment(2, 1_000, "seg-00000002.ts", false)))
        val first = parse(parsers, a)
        assertSame(first, parse(parsers, a))
        assertEquals(2, parse(parsers, b).segments.size)
        assertEquals(1, parse(parsers, a).segments.size)
    }

    @Test fun `it still counts as stuck, no sooner than before`() = assertTrue(RewindPlaylist.STUCK_MS >= 28_000L)
}
