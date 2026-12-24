package com.iptvapp.takeover

import android.content.Intent
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.cinematic.RealScreens
import com.iptvapp.ui.player.PlayerActivity
import com.iptvapp.ui.player.StreamSlot
import com.iptvapp.ui.takeover.TakeoverAskActivity
import com.iptvapp.ui.takeover.WatchingElsewhereActivity
import com.iptvapp.util.ConnectionGate
import com.iptvapp.util.Connectivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

/** The pop-ups on MKTV's own screens, with another MKTV (made up here) on the same login. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch-dpad")
class TakeoverScreensTest {
    @get:Rule val screens = ScreenRule()
    private lateinit var real: RealScreens
    private val store = MemoryTakeoverStore()
    private val other = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var login: StreamLogin
    private var watchingThere = true
    private var letGo = true

    @Before fun open() {
        ConnectionGate.override = Connectivity.ONLINE
        StreamSlot.forgetForTest()
        real = RealScreens(screens, InterfaceMode.CLASSIC)
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(real.app)
        login = StreamLogin(-1, real.provider.address, "someone", "nothing")
        Takeover.storeForTest(store)
        // This device's own recording would have the login otherwise.
        runBlocking { real.app.db.recordingDao().getAnyActive()?.let { real.app.db.recordingDao().updateStatus(it.id, "DONE") } }
    }

    @After fun close() {
        other.cancel()
        ConnectionGate.override = null
        screens.closeAll()
        StreamSlot.forgetForTest()
        real.close()
    }

    private fun waitFor(what: String, seconds: Int = 30, ok: () -> Boolean) {
        val until = System.nanoTime() + seconds * 1_000_000_000L
        while (!ok()) {
            if (System.nanoTime() > until) throw AssertionError("not in time: $what")
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(20)
        }
    }

    private fun otherTv(holding: () -> Holding = { Holding(watchingThere, false) }) = TakeoverHolder(
        store, other, { Me("b".repeat(32), "Living Room TV") }, { holding() }, { letGo }, { _, _ -> watchingThere = false; true }, { System.nanoTime() / 1_000_000 },
    ).serve(listOf(login))

    private fun player() = real.open(PlayerActivity::class.java, Intent(real.app, PlayerActivity::class.java)
        .putExtra("stream_url", "${real.provider.address}/live/someone/nothing/102.ts").putExtra("stream_title", "Discovery North").putExtra("stream_id", 102))

    private fun dialog() = (ShadowDialog.getLatestDialog() as? AlertDialog)?.takeIf { it.isShowing }
    private fun AlertDialog.words() = findViewById<android.widget.TextView>(android.R.id.message)!!.text.toString()
    private fun status(a: PlayerActivity) = a.findViewById<android.widget.TextView>(com.iptvapp.R.id.tvRetryStatus).text.toString()

    @Test fun `refused by the provider, watch here instead`() {
        real.provider.liveStatus = { if (watchingThere) 460 else 200 }
        otherTv()
        val a = player()
        waitFor("the question") { dialog() != null }
        assertTrue(dialog()!!.words(), dialog()!!.words().startsWith("Living Room TV is watching"))
        assertTrue("nothing happens until the person says so", watchingThere)
        dialog()!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        waitFor("the other one to stop") { !watchingThere }
        waitFor("being told") { status(a).startsWith("Living Room TV stopped") }
        val tries = real.provider.live.size
        waitFor("the channel to be opened here") { real.provider.live.size > tries }
        assertFalse(dialog() != null)
    }

    @Test fun `someone there keeps watching, and it isn't asked again at once`() {
        real.provider.liveStatus = { 460 }
        letGo = false
        otherTv()
        player()
        waitFor("the question") { dialog() != null }
        dialog()!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        waitFor("the answer") { org.robolectric.shadows.ShadowToast.getTextOfLatestToast() == "Someone is still watching on Living Room TV" }
        assertTrue(watchingThere)
        val tries = real.provider.live.size
        waitFor("its own tries to go on") { real.provider.live.size > tries }
        assertFalse(dialog() != null)
    }

    @Test fun `a recording there is only named`() {
        real.provider.liveStatus = { 460 }
        otherTv { Holding(watching = false, recording = true) }
        player()
        waitFor("the news") { dialog() != null }
        assertTrue(dialog()!!.words(), dialog()!!.words().startsWith("Living Room TV is recording"))
        assertEquals("OK", dialog()!!.getButton(AlertDialog.BUTTON_POSITIVE).text)
        assertEquals(android.view.View.GONE, dialog()!!.getButton(AlertDialog.BUTTON_NEGATIVE).visibility)
    }

    @Test fun `no other MKTV has it - no pop-up, and the player says so`() {
        real.provider.liveStatus = { 460 }
        val a = player()
        waitFor("being told") { "no other MKTV answered" in status(a) }
        assertFalse(dialog() != null)
    }

    // ── Asked, while something plays here ───────────────────────────────────

    /** A player with a picture, on [address]. */
    private inner class Playing(address: String) {
        var state = Player.STATE_IDLE
        private var listener: Player.Listener? = null
        private val item = MediaItem.fromUri(address)
        private val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { self, m, args ->
            when (m.name) {
                "addListener" -> { listener = args[0] as Player.Listener; null }
                "getPlaybackState" -> state
                "getCurrentMediaItem" -> item
                "stop" -> { turn(Player.STATE_IDLE); null }
                "hashCode" -> System.identityHashCode(self)
                "equals" -> self === args[0]
                else -> null
            }
        } as Player
        fun turn(to: Int) { state = to; listener!!.onPlaybackStateChanged(to) }
        init { StreamSlot.watch(player); turn(Player.STATE_READY) }
    }

    private fun asker() = TakeoverAsker(store, other, { Me("a".repeat(32), "Pixel") })

    /** Finds this device as the phone would. */
    private fun found(): TakeoverAsker.Inquiry {
        var inquiry: TakeoverAsker.Inquiry? = null
        waitFor("this device to answer", 40) {
            val look = other.async { asker().look(login) }
            while (!look.isCompleted) { ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS); Thread.sleep(10) }
            inquiry = runBlocking { look.await() }
            inquiry!!.holders.isNotEmpty()
        }
        return inquiry!!
    }

    private fun started(): Intent? = shadowOf(real.app).nextStartedActivity

    private fun settings() = real.open(com.iptvapp.ui.settings.SettingsActivity::class.java)

    @Test fun `asked with nobody there, it stops after the countdown and says who is watching`() {
        settings()
        val playing = Playing("${real.provider.address}/live/someone/nothing/102.ts")
        val inquiry = found()
        assertTrue(inquiry.holders.single().watching)
        while (started() != null) Unit
        val answer = other.async { asker().take(inquiry, inquiry.holders[0]) }
        waitFor("the question") { Takeover.ask.value != null }
        assertEquals("Pixel", Takeover.ask.value!!.name)
        var next: Intent? = null
        waitFor("it on screen") { started()?.also { next = it } != null }
        assertEquals(TakeoverAskActivity::class.java.name, next!!.component!!.className)
        assertTrue("the player isn't put in its small window", next!!.flags and Intent.FLAG_ACTIVITY_NO_USER_ACTION != 0)
        assertEquals("still playing", Player.STATE_READY, playing.state)
        waitFor("the end of it") { answer.isCompleted }
        assertEquals(Answer.STOPPED, runBlocking { answer.await() })
        assertEquals(Player.STATE_IDLE, playing.state)
        assertEquals(WatchingElsewhereActivity::class.java.name, started()!!.component!!.className)
        assertEquals(null, Takeover.ask.value)
    }

    @Test fun `keep watching, with the remote`() {
        settings()
        val playing = Playing("${real.provider.address}/live/someone/nothing/102.ts")
        val inquiry = found()
        val answer = other.async { asker().take(inquiry, inquiry.holders[0]) }
        waitFor("the question") { Takeover.ask.value != null }
        val a = screens.track(Robolectric.buildActivity(TakeoverAskActivity::class.java)).setup().get()
        waitFor("it on screen") { dialog() != null }
        waitFor("OK on the remote to keep it", 5) { dialog()!!.getButton(AlertDialog.BUTTON_POSITIVE).isFocused }
        dialog()!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        waitFor("the answer") { answer.isCompleted }
        assertEquals(Answer.KEPT, runBlocking { answer.await() })
        assertEquals(Player.STATE_READY, playing.state)
        assertTrue(a.isFinishing)
    }

    @Test fun `the screen that is left goes away by itself`() {
        val c = screens.track(Robolectric.buildActivity(WatchingElsewhereActivity::class.java, WatchingElsewhereActivity.intent(real.app, "Pixel"))).setup()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(c.get().isFinishing)
        c.get().window.decorView.let { v -> assertEquals("touch ${v.isInTouchMode} ${v.findFocus()}", "Watch here again", (v.findFocus() as? android.widget.TextView)?.text?.toString()) }
        c.pause().stop()
        assertTrue(c.get().isFinishing)
    }
}
