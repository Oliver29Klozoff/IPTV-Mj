package com.iptvapp.ui.player

import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** The full screen player waits only for a stream that was really there, and only what is left of the wait. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class StreamSlotTest {
    private val made = ArrayList<ExoPlayer>()
    private fun player() = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build().also { made += it; StreamSlot.watch(it) }
    private fun pass(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    private fun ExoPlayer.open() { setMediaItem(MediaItem.fromUri("http://127.0.0.1:1/x.ts")); prepare() }

    @Before fun fresh() = StreamSlot.forgetForTest()
    @After fun release() { made.forEach { it.release() }; StreamSlot.forgetForTest() }

    @Test fun `nothing was playing`() { player(); assertEquals(0L, StreamSlot.waitMs()) }

    @Test fun `what is left of the wait`() {
        player().apply { open(); stop() }
        assertEquals(1_200L, StreamSlot.waitMs())
        pass(700); assertEquals(500L, StreamSlot.waitMs())
        pass(500); assertEquals(0L, StreamSlot.waitMs())
    }

    @Test fun `stopping what was already stopped starts no new wait`() {
        val p = player().apply { open(); stop() }
        pass(1_200)
        p.stop(); p.clearMediaItems()
        assertEquals(0L, StreamSlot.waitMs())
    }

    @Test fun `one that is still open, and its own`() {
        val p = player().apply { open() }
        pass(300)
        // Its request may have been refused meanwhile: only opened again does it hold a stream.
        p.open()
        assertEquals(1_200L, StreamSlot.waitMs())
        assertEquals(0L, StreamSlot.waitMs(self = p))
    }

    @Test fun `released without a word`() {
        player().apply { open(); release() }
        assertEquals(1_200L, StreamSlot.waitMs())
        pass(1_200); assertEquals(0L, StreamSlot.waitMs())
    }
}
