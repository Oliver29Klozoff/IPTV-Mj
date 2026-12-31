package com.iptvapp.ui.player

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.cinematic.PhoneTour
import com.iptvapp.ui.cinematic.RealScreens
import com.iptvapp.util.ConnectionGate
import com.iptvapp.util.Connectivity
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** The real player and the real rewind buffer, on a made-up provider (see FakeTv), at real speed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch-dpad", shadows = [ComputerFiles::class])
abstract class OnFakeTv {
    @get:Rule val screens = ScreenRule()
    private var real: RealScreens? = null
    private var before = System.nanoTime()

    @Before fun decoders() {
        ConnectionGate.override = Connectivity.ONLINE
        FakeTv.decoders()
        // What the tests before left in this process counts as memory in use, and with 85% used the
        // player rightly holds only 5 s ahead (PlaybackMemoryTest has that). These have room, as on a device.
        PlaybackMemory.heapNow = { 30L to 100L }
        val was = memoryUsed()
        if (was > 50) { System.gc(); println("MEMORY $was% in use, ${memoryUsed()}% once cleared") }
        // Or every animation runs in no time and puts the device's clock ahead by as long as it takes.
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
    }

    /** How far the device's clock has got away from the computer's: the measurements are off by that much. */
    private fun memoryUsed() = Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) * 100 / it.maxMemory() }

    /** Set up before the player opens. */
    protected open fun prepare(r: RealScreens) {}

    protected fun skewMs() = (at() - clockAt) - (System.nanoTime() - nanoAt) / 1_000_000
    private var clockAt = 0L
    private var nanoAt = 0L
    protected fun mark() { clockAt = at(); nanoAt = System.nanoTime() }

    @After fun clean() { ConnectionGate.override = null; PlaybackMemory.heapNow = PlaybackMemory.Companion::processHeap; screens.closeAll(); real?.close(); PhoneTour.become("phone") }

    protected fun tick() {
        Thread.sleep(1)
        val now = System.nanoTime()
        val ms = (now - before) / 1_000_000
        if (ms > 0) { before += ms * 1_000_000; ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS) }
    }
    /** The device's clock carries on from now, not from where the computer's got to meanwhile. */
    protected fun carryOn() { before = System.nanoTime() }
    protected fun at() = SystemClock.elapsedRealtime()
    protected fun run(ms: Long) { val until = at() + ms; while (at() < until) tick() }
    protected fun press(a: Activity, code: Int) { a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)) }

    protected fun real(mode: InterfaceMode, minutes: Int, format: String): RealScreens {
        val r = RealScreens(screens, mode).also { real = it }
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(r.app)
        kotlinx.coroutines.runBlocking { r.app.prefs.setTimeshiftMinutes(minutes); r.app.prefs.setPreferredFormat(format) }
        return r
    }

    /** What one player showed: which item, what, when. */
    class Watch(val player: ExoPlayer) : AnalyticsListener {
        class Seen(val item: MediaItem?, val what: String, val atMs: Long)
        val seen = ArrayList<Seen>()
        private fun item(e: AnalyticsListener.EventTime) = if (e.timeline.isEmpty) null else e.timeline.getWindow(e.windowIndex, Timeline.Window()).mediaItem
        private fun add(e: AnalyticsListener.EventTime, what: String) { seen += Seen(item(e), what, e.realtimeMs) }
        override fun onRenderedFirstFrame(e: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) = add(e, "picture")
        override fun onIsPlayingChanged(e: AnalyticsListener.EventTime, isPlaying: Boolean) = add(e, if (isPlaying) "playing" else if (player.playbackState == Player.STATE_BUFFERING) "waiting" else "stopped ${player.playbackState} ${player.playWhenReady} ${player.playbackSuppressionReason}")
        override fun onAudioPositionAdvancing(e: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) = add(e, "sound")
        override fun onPlayerError(e: AnalyticsListener.EventTime, error: androidx.media3.common.PlaybackException) = add(e, "error ${error.errorCodeName}")
        init { player.addAnalyticsListener(this); player.setVideoSurface(FakeTv.surface()) }
    }

    protected fun f(a: Activity, n: String): Any? = a.javaClass.getDeclaredField(n).apply { isAccessible = true }.get(a)

    class Started(val r: RealScreens, val show: FakeTv, val a: PlayerActivity, var watch: Watch)

    protected fun start(name: String, minutes: Int, format: String, tv: (RealScreens) -> FakeTv): Started = start(name, minutes, format, InterfaceMode.CLASSIC, tv)

    protected fun start(name: String, minutes: Int, format: String, mode: InterfaceMode, tv: (RealScreens) -> FakeTv): Started {
        real?.close()
        val r = real(mode, minutes, format)
        val show = tv(r)
        prepare(r)
        val a = screens.track(Robolectric.buildActivity(PlayerActivity::class.java, Intent(r.app, PlayerActivity::class.java)
            .putExtra("stream_url", r.provider.address + "/live/someone/nothing/100.$format").putExtra("stream_title", "First").putExtra("stream_id", 100))).setup().visible().get()
        before = System.nanoTime()
        retryReads(a)
        mark()
        val watch = Watch(f(a, "player") as ExoPlayer)
        val began = at()
        while (watch.seen.none { it.what == "playing" } && at() - began < 45_000) tick()
        if (name.isNotEmpty()) println("ZAPPICTURE|$name|the first channel played after ${at() - began} ms: ${watch.seen.map { "${it.what}@${it.atMs - began}" }}")
        return Started(r, show, a, watch)
    }

    /** On a Windows computer the list can't be opened in the instant it is replaced. On a device it always can. */
    private fun retryReads(a: PlayerActivity) {
        val field = a.javaClass.getDeclaredField("playbackDataSourceFactory").apply { isAccessible = true }
        val inner = field.get(a) as androidx.media3.datasource.DataSource.Factory
        field.set(a, androidx.media3.datasource.DataSource.Factory {
            val source = inner.createDataSource()
            object : androidx.media3.datasource.DataSource by source {
                override fun open(spec: androidx.media3.datasource.DataSpec): Long {
                    for (i in 1..20) try { return source.open(spec) } catch (e: java.io.IOException) {
                        if (i == 20 || generateSequence<Throwable>(e) { it.cause }.none { it is java.io.FileNotFoundException }) throw e
                        source.close(); Thread.sleep(3)
                    }
                    error("not reached")
                }
            }
        })
    }

    /** Home's own way into the full screen player. */
    protected fun openPlayer(a: com.iptvapp.ui.home.TvHomeActivity, url: String, id: Int) {
        val int = Int::class.javaPrimitiveType!!; val long = Long::class.javaPrimitiveType!!
        @Suppress("UNCHECKED_CAST") fun of(t: Class<*>, v: Any?) = org.robolectric.util.ReflectionHelpers.ClassParameter<Any?>(t as Class<Any?>, v)
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(a, "openPlayer", of(String::class.java, url), of(String::class.java, "Kitchen TV"), of(int, id), of(IntArray::class.java, intArrayOf(100, 101, 102, 103)),
            of(Boolean::class.javaPrimitiveType!!, false), of(long, 0L), of(int, -1), of(int, -1), of(long, 0L), of(int, 0), of(String::class.java, ""), of(int, -1))
    }
    /** The full screen players opened from [a] and not looked at yet. */
    protected fun opened(a: Activity): List<Intent> = generateSequence { org.robolectric.Shadows.shadowOf(a).nextStartedActivityForResult }.map { it.intent }.filter { it.component?.className == PlayerActivity::class.java.name }.toList()

    /** A channel picked from Recent Channels that may be in no list the player has. */
    protected fun pickRecent(a: PlayerActivity, channel: com.iptvapp.data.local.entities.ChannelEntity) {
        val panel = f(a, "recents")!!
        val host = panel.javaClass.declaredFields.first { it.type.simpleName == "Host" }.apply { isAccessible = true }.get(panel)
        host.javaClass.methods.first { it.name == "tune" }.apply { isAccessible = true }.invoke(host, channel, null)
    }

    @Suppress("UNCHECKED_CAST") protected fun list(a: Activity) = f(a, "channels") as List<com.iptvapp.data.local.entities.ChannelEntity>
}
