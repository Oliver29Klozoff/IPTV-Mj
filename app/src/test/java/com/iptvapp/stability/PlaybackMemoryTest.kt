package com.iptvapp.stability

import android.database.sqlite.SQLiteBlobTooBigException
import android.database.sqlite.SQLiteException
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.upstream.Allocation
import androidx.media3.exoplayer.upstream.DefaultAllocator
import com.iptvapp.data.local.dao.isTornRead
import com.iptvapp.data.local.dao.rereadIfTorn
import com.iptvapp.data.repository.SharedDownload
import com.iptvapp.ui.player.HeadroomLoadControl
import com.iptvapp.ui.player.PlaybackMemory
import com.iptvapp.ui.player.SteadyPlay
import com.iptvapp.ui.player.TrimmedPeriod
import com.iptvapp.ui.player.TrimmedSourceFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger

/** v8.66: the parts the stability fixes are made of, on their own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PlaybackMemoryTest {
    /** What a Google service threw in the background, after the last test let go, isn't this one's (see ScreenRule). */
    @org.junit.Before fun notOurs() { runCatching { kotlinx.coroutines.test.runTest { } } }

    private val mb = 1024L * 1024

    // ── Memory ──

    private class Result(val most: Long, val stalledMs: Long, val leastAheadMs: Long, val behindAtEndMs: Long)

    /**
     * Ten minutes of a stream at [mbps] on a device giving MKTV [heapMb], of which the rest of MKTV
     * uses 90 MB, with the full player's own numbers (Extra buffering on, as it is by default).
     */
    private fun watch(mbps: Double, heapMb: Long, guarded: Boolean): Result {
        val perMs = mbps * 1_000_000 / 8 / 1000
        var position = 0L; var loaded = 0L; var kept = 0L
        // The player's real blocks, a thousandth of their size: 64 bytes here are 64 KB there.
        val blocks = DefaultAllocator(true, 64)
        val held = ArrayDeque<Allocation>()
        fun used() = 90 * mb + (held.size * 64L + blocks.unusedBytesAllocated) * 1024
        val memory = PlaybackMemory({ blocks.unusedBytesAllocated * 1024L }, blocks::trim, heap = { used() to heapMb * mb })
        val plain = DefaultLoadControl.Builder().setAllocator(blocks).setBufferDurationsMs(90_000, 240_000, 10_000, 15_000)
            // What Media3 works out for a stream with picture and sound (2,200 blocks).
            .setTargetBufferBytes(2_200 * 64)
            .setPrioritizeTimeOverSizeThresholds(true).setBackBuffer(120_000, true).build()
        val control: LoadControl = if (guarded) HeadroomLoadControl(plain, memory) else plain
        val id = PlayerId("playing")
        control.onPrepared(id)
        control.onTracksSelected(parameters(id, 0, 0, true), androidx.media3.exoplayer.source.TrackGroupArray.EMPTY, emptyArray())
        val memoryOf = control.getAllocator(id)
        fun settle() {
            val want = ((loaded - kept) * perMs / 65_536).toInt()
            while (held.size < want) held += memoryOf.allocate()
            while (held.size > want) memoryOf.release(held.removeFirst())
        }
        val period = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(MediaPeriod::class.java)) { _, m, a ->
            if (m.name == "discardBuffer") { kept = maxOf(kept, minOf((a[0] as Long) / 1000, position)); settle() }
            null
        } as MediaPeriod
        val trimmed: MediaPeriod = if (guarded) TrimmedPeriod(period, memory, 120_000_000L) else period
        var most = 0L; var stalled = 0L; var least = Long.MAX_VALUE; var playing = false; var rebuffering = false
        val step = 100L
        for (t in 0 until 600_000L step step) {
            val p = parameters(id, position, loaded - position, playing, rebuffering)
            // A 200 Mbps line: far faster than any of these play.
            if (control.shouldContinueLoading(p)) { loaded += (200.0 / mbps * step).toLong(); settle() }
            if (!playing) playing = control.shouldStartPlayback(parameters(id, position, loaded - position, false, rebuffering))
            if (playing) {
                position += step
                if (loaded <= position) { position = loaded; playing = false; rebuffering = true }
            } else if (t > 20_000) stalled += step
            if (t > 60_000) least = minOf(least, loaded - position)
            trimmed.discardBuffer(position * 1000 - control.getBackBufferDurationUs(id), true)
            most = maxOf(most, used())
        }
        return Result(most / mb, stalled, least, position - kept)
    }

    private val timeline = SinglePeriodTimeline(androidx.media3.common.C.TIME_UNSET, false, true, false, null, MediaItem.fromUri("http://example.test/a.ts"))
    private fun parameters(id: PlayerId, atMs: Long, aheadMs: Long, playing: Boolean, rebuffering: Boolean = false, speed: Float = 1f) =
        LoadControl.Parameters(id, timeline, MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0)), atMs * 1000, aheadMs * 1000, speed, playing, rebuffering,
            androidx.media3.common.C.TIME_UNSET, androidx.media3.common.C.TIME_UNSET)

    @Test fun `A 4K stream no longer needs more memory than there is`() {
        // What happened (v7.85, a Fire TV Stick 4K): more than all of it.
        val before = watch(25.0, 512, guarded = false)
        assertTrue("${before.most} MB", before.most > 512)
        for ((mbps, heap) in listOf(25.0 to 512L, 40.0 to 512L, 80.0 to 512L, 15.0 to 256L, 25.0 to 256L)) {
            val r = watch(mbps, heap, guarded = true)
            println("$mbps Mbps in $heap MB: at most ${r.most} MB, least ahead ${r.leastAheadMs} ms, stalled ${r.stalledMs} ms (unguarded ${watch(mbps, heap, false).most} MB)")
            assertTrue("$mbps Mbps in $heap MB used ${r.most}", r.most < heap * 0.93)
            assertEquals("$mbps Mbps in $heap MB: it plays on", 0L, r.stalledMs)
            assertTrue("$mbps Mbps in $heap MB had ${r.leastAheadMs} ms ahead", r.leastAheadMs >= 3_000)
        }
    }

    @Test fun `An ordinary channel holds just what it always did`() {
        for (mbps in listOf(3.0, 8.0)) {
            val before = watch(mbps, 512, guarded = false)
            val after = watch(mbps, 512, guarded = true)
            assertEquals(before.most, after.most)
            assertEquals(before.leastAheadMs, after.leastAheadMs)
            assertEquals("two minutes to go back in", before.behindAtEndMs, after.behindAtEndMs)
            assertEquals(120_000L, after.behindAtEndMs)
        }
    }

    @Test fun `Memory the player has set aside counts as free`() {
        assertEquals(PlaybackMemory.State.VERY_TIGHT, PlaybackMemory(heap = { 90L to 100L }).state())
        assertEquals(PlaybackMemory.State.TIGHT, PlaybackMemory(heap = { 75L to 100L }).state())
        assertEquals(PlaybackMemory.State.ROOMY, PlaybackMemory(spareBytes = { 30L }, heap = { 90L to 100L }).state())
    }

    /** Kotlin leaves Java's own default methods out when it passes an interface on: a forgotten one would quietly do nothing. */
    @Test fun `Everything else is passed on`() {
        val calls = ArrayList<String>()
        fun <T : Any> spy(type: Class<T>): T = type.cast(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(type)) { me, m, a ->
            when (m.name) { "equals" -> me === a[0]; "hashCode" -> 1; "toString" -> "spy"; else -> { calls += m.name; blank(m.returnType) } }
        })!!
        fun check(type: Class<*>, wrapped: Any, skip: Set<String> = emptySet()) {
            for (m in type.methods.filter { !Modifier.isStatic(it.modifiers) && it.name !in skip }) {
                calls.clear()
                m.isAccessible = true
                m.invoke(wrapped, *m.parameterTypes.map { blank(it) }.toTypedArray())
                assertTrue("${type.simpleName}.${m.name} is not passed on", m.name in calls)
            }
        }
        val memory = PlaybackMemory(heap = { 1L to 100L })
        check(MediaPeriod::class.java, TrimmedPeriod(spy(MediaPeriod::class.java), memory, 1L))
        check(MediaSource.Factory::class.java, TrimmedSourceFactory(spy(MediaSource.Factory::class.java), memory, 1L), skip = setOf("createMediaSource"))
        // Load control: only what Media3 calls now, not the older forms it keeps for old code.
        val control = HeadroomLoadControl(spy(LoadControl::class.java), memory)
        val now = LoadControl::class.java.methods.filter { m -> !Modifier.isStatic(m.modifiers) && DefaultLoadControl::class.java.declaredMethods.any { it.name == m.name && it.parameterTypes.contentEquals(m.parameterTypes) } }
        assertTrue(now.size >= 10)
        for (m in now) assertTrue("LoadControl.${m.name} is not passed on", HeadroomLoadControl::class.java.declaredMethods.any { it.name == m.name && it.parameterTypes.contentEquals(m.parameterTypes) })
        control.onStopped(PlayerId("x"))
        assertTrue("onStopped" in calls)
    }

    /** Media3's own player, on a real file: opened, played, moved about in and closed, with room and without. */
    @Test fun `A real player plays a real file through it`() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val file = java.io.File("src/androidTest/assets/launcher-fixture.mp4").absoluteFile
        assertTrue(file.path, file.exists())
        for (used in listOf(10L, 75L, 95L)) {
            var trims = 0
            val memory = PlaybackMemory(giveBack = { trims++ }, heap = { used to 100L })
            val player = androidx.media3.exoplayer.ExoPlayer.Builder(app)
                .setLoadControl(HeadroomLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(90_000, 240_000, 500, 1_000).setPrioritizeTimeOverSizeThresholds(true).setBackBuffer(120_000, true).build(), memory))
                .setMediaSourceFactory(TrimmedSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(app), memory, 120_000_000L)).build()
            var error: Throwable? = null
            player.addListener(object : androidx.media3.common.Player.Listener { override fun onPlayerError(e: androidx.media3.common.PlaybackException) { error = e } })
            fun until(what: String, ok: () -> Boolean) {
                var n = 0
                while (!ok() && error == null && n++ < 600) { org.robolectric.shadows.ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(3) }
                assertTrue("$what with $used% in use: state ${player.playbackState} at ${player.currentPosition} of ${player.duration}, $error", ok())
            }
            player.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(file)))
            player.prepare()
            player.play()
            until("opens") { player.playbackState == androidx.media3.common.Player.STATE_READY && player.duration > 0 }
            assertTrue("its tracks", player.currentTracks.groups.isNotEmpty())
            until("moves") { player.currentPosition > 200 }
            player.seekTo(player.duration / 2)
            until("goes to the middle") { player.playbackState != androidx.media3.common.Player.STATE_BUFFERING && player.currentPosition >= player.duration / 2 }
            player.seekTo(0)
            until("goes back") { player.playbackState == androidx.media3.common.Player.STATE_READY && player.currentPosition < player.duration / 2 }
            player.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(file)))
            until("opens another") { player.playbackState == androidx.media3.common.Player.STATE_READY }
            player.seekTo(player.duration - 1_000)
            until("ends") { player.playbackState == androidx.media3.common.Player.STATE_ENDED }
            player.release()
            assertEquals(used > 70, trims > 0)
        }
    }

    private fun blank(type: Class<*>): Any? = when (type) {
        Boolean::class.javaPrimitiveType -> false
        Int::class.javaPrimitiveType -> 0
        Long::class.javaPrimitiveType -> 0L
        Float::class.javaPrimitiveType -> 0f
        Void.TYPE -> null
        BooleanArray::class.java -> BooleanArray(0)
        IntArray::class.java -> IntArray(0)
        else -> when {
            type.isArray -> java.lang.reflect.Array.newInstance(type.componentType!!, 0)
            type == List::class.java -> ArrayList<Any>()
            type.isInterface -> Proxy.newProxyInstance(javaClass.classLoader, arrayOf(type)) { me, m, a -> if (m.name == "equals") me === a[0] else if (m.name == "hashCode") 1 else if (m.name == "toString") "blank" else null }
            type == androidx.media3.exoplayer.source.TrackGroupArray::class.java -> androidx.media3.exoplayer.source.TrackGroupArray.EMPTY
            type == androidx.media3.exoplayer.SeekParameters::class.java -> androidx.media3.exoplayer.SeekParameters.EXACT
            type == androidx.media3.exoplayer.LoadingInfo::class.java -> androidx.media3.exoplayer.LoadingInfo.Builder().build()
            else -> null
        }
    }

    // ── Trouble: new, or the same going on ──

    @Test fun `Only real playing makes trouble new trouble`() {
        val s = SteadyPlay(10_000)
        assertFalse("never opened", s.onTrouble(0))
        s.onReady(1_000)
        assertFalse("played two seconds", s.onTrouble(3_000))
        s.onReady(5_000); s.onNotReady(6_000)
        assertFalse("then loaded for half a minute", s.onTrouble(36_000))
        s.onReady(40_000); s.onNotReady(46_000); s.onReady(47_000)
        assertTrue("six seconds and four more", s.onTrouble(51_000))
        assertFalse("told once", s.onTrouble(51_001))
        s.onReady(60_000); s.onReady(65_000)
        assertTrue(s.onTrouble(70_000))
        s.onReady(80_000); s.reset()
        assertFalse("another stream", s.onTrouble(200_000))
    }

    // ── One download for everyone ──

    @Test fun `Those who ask together get one download, and a failed one is tried once more`() = runTest {
        val shared = SharedDownload<String>()
        val n = AtomicInteger()
        suspend fun ask(key: String, answer: (Int) -> Int) = shared.of(key) { val i = n.incrementAndGet(); delay(100); answer(i) }
        assertEquals(listOf(7, 7, 7), listOf(1, 2, 3).map { async { ask("a") { 7 } } }.map { it.await() })
        assertEquals(1, n.get())
        assertEquals("another provider is its own download", listOf(7, 7), listOf("a", "b").map { k -> async { ask(k) { 7 } } }.map { it.await() })
        assertEquals(3, n.get())
        n.set(0)
        assertEquals("nothing the first time", listOf(0, 9, 9, 9), listOf(1, 2, 3, 4).map { async { ask("a") { i -> if (i == 1) 0 else 9 } } }.map { it.await() })
        assertEquals(2, n.get())
        n.set(0)
        assertEquals("a provider without a guide isn't asked over and over", listOf(0, 0, 0, 0, 0), (1..5).map { async { ask("a") { 0 } } }.map { it.await() })
        assertEquals(2, n.get())
    }

    @Test fun `A download that is stopped or fails leaves the others theirs`() = runBlocking {
        val shared = SharedDownload<String>()
        val started = CompletableDeferred<Unit>()
        val first = async(Dispatchers.Default) { shared.of("a") { started.complete(Unit); delay(60_000); 1 } }
        started.await()
        val second = async(Dispatchers.Default) { shared.of("a") { 5 } }
        delay(50)
        first.cancelAndJoin()
        assertEquals(5, second.await())
        try { shared.of("a") { throw java.io.IOException("no route") }; fail() } catch (e: java.io.IOException) { }
        assertEquals("and nothing is left hanging", 6, shared.of("a") { 6 })
    }

    // ── Reads that meet a refresh ──

    @Test fun `Both ways Android says a row has gone are read again, a row too big is not`() = runTest {
        // Both from crash reports: v7.25, and v7.15 on Android 17.
        val gone = SQLiteBlobTooBigException("Row too big to fit into CursorWindow requiredPos=5630, totalRows=3617")
        assertTrue(isTornRead(gone))
        assertTrue(isTornRead(IllegalStateException("Couldn't read row 2709, col 0 from CursorWindow.  Make sure the Cursor is initialized correctly before accessing data from it.")))
        assertFalse(isTornRead(SQLiteBlobTooBigException("Row too big to fit into CursorWindow requiredPos=12, totalRows=3617")))
        assertFalse(isTornRead(SQLiteException("no such table")))
        var reads = 0
        assertEquals("guide", rereadIfTorn { if (++reads < 3) throw gone else "guide" })
        assertEquals(3, reads)
        reads = 0
        try { rereadIfTorn(maxAttempts = 2) { reads++; throw gone }; fail() } catch (e: SQLiteBlobTooBigException) { }
        assertEquals("not for ever", 3, reads)
        reads = 0
        try { rereadIfTorn { reads++; throw SQLiteException("no such table") }; fail() } catch (e: SQLiteException) { }
        assertEquals(1, reads)
    }
}
