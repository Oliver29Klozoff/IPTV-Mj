package com.iptvapp.screensaver

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.iptvapp.R
import com.iptvapp.ui.screensaver.ScreensaverActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Starting by itself on real screens, and the screensaver's keys, modes and clean-up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScreensaverAndroidTest {
    @get:org.junit.Rule val screens = com.iptvapp.testing.ScreenRule()


    class PlainScreen : AppCompatActivity()
    class PlayerLikeScreen : AppCompatActivity(), ScreensaverGate.Never
    class GuardedScreen : AppCompatActivity(), ScreensaverGate.Guard {
        var allow = true
        override fun allowsScreensaver() = allow
    }

    private var settings = ScreensaverSettings(enabled = true, idleMinutes = 1)

    @Before
    fun setUp() {
        androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>().setTheme(R.style.Theme_IptvApp)
        ScreensaverGate.useSettingsForTest { settings }
    }

    @After
    fun tearDown() {
        ScreensaverGate.useSettingsForTest(null)
    }

    private fun <T : AppCompatActivity> front(cls: Class<T>): ActivityController<T> {
        val c = screens.track(Robolectric.buildActivity(cls)).setup().visible()
        c.get().setTheme(R.style.Theme_IptvApp)
        ScreensaverGate.onResumed(c.get())
        c.windowFocusChanged(true)
        return c
    }

    private fun idleFor(minutes: Int) = ScreensaverGate.setLastInputForTest(SystemClock.elapsedRealtime() - minutes * 60_000L)

    private fun startedScreensaver(a: AppCompatActivity): Boolean =
        shadowOf(a).nextStartedActivity?.component?.className == ScreensaverActivity::class.java.name

    // ── activation ──────────────────────────────────────────────────────────

    @Test
    fun startsAfterTheWaitOnAnIdleScreen() {
        val a = front(PlainScreen::class.java).get()
        idleFor(2)
        ScreensaverGate.runCheckForTest()
        assertTrue(startedScreensaver(a))
    }

    @Test
    fun aRecentKeyMeansNotYet() {
        val a = front(PlainScreen::class.java).get()
        idleFor(2)
        ScreensaverGate.onInput()
        ScreensaverGate.runCheckForTest()
        assertFalse(startedScreensaver(a))
    }

    @Test
    fun turnedOffMeansNever() {
        settings = settings.copy(enabled = false)
        val a = front(PlainScreen::class.java).get()
        idleFor(60)
        ScreensaverGate.runCheckForTest()
        assertFalse(startedScreensaver(a))
    }

    @Test
    fun neverWhileSomethingPlays() {
        val a = front(PlainScreen::class.java).get()
        shadowOf(a.getSystemService(Context.AUDIO_SERVICE) as AudioManager).setIsMusicActive(true)
        idleFor(10)
        ScreensaverGate.runCheckForTest()
        assertFalse(startedScreensaver(a))
        shadowOf(a.getSystemService(Context.AUDIO_SERVICE) as AudioManager).setIsMusicActive(false)
        ScreensaverGate.runCheckForTest()
        assertTrue(startedScreensaver(a))
    }

    /** A player that reports what we tell it, standing in for a muted mini player. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    class FakePlayer(var playing: Boolean) : androidx.media3.common.SimpleBasePlayer(android.os.Looper.getMainLooper()) {
        override fun getState(): State = State.Builder()
            .setAvailableCommands(androidx.media3.common.Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(listOf(MediaItemData.Builder("clip").build()))
            .setPlayWhenReady(playing, androidx.media3.common.Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(androidx.media3.common.Player.STATE_READY)
            .build()
        override fun handleSetVideoOutput(videoOutput: Any) = com.google.common.util.concurrent.Futures.immediateVoidFuture()
        override fun handleClearVideoOutput(videoOutput: Any?) = com.google.common.util.concurrent.Futures.immediateVoidFuture()
        fun set(on: Boolean) { playing = on; invalidateState() }
    }

    @Test
    fun neverOverASilentVideoOnAnOrdinaryScreen() {
        val a = front(PlainScreen::class.java).get()
        val fake = FakePlayer(true)
        a.setContentView(androidx.media3.ui.PlayerView(a).apply { player = fake })
        shadowOf(android.os.Looper.getMainLooper()).idle()
        idleFor(10)
        ScreensaverGate.runCheckForTest()
        assertFalse(startedScreensaver(a))
        fake.set(false)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        ScreensaverGate.runCheckForTest()
        assertTrue(startedScreensaver(a))
    }

    @Test
    fun neverOverPlaybackScreensOrAPlayingMiniPlayer() {
        val p = front(PlayerLikeScreen::class.java).get()
        idleFor(10)
        ScreensaverGate.runCheckForTest()
        assertFalse(startedScreensaver(p))

        val g = front(GuardedScreen::class.java).get()
        g.allow = false
        idleFor(10)
        ScreensaverGate.runCheckForTest()
        assertFalse(startedScreensaver(g))
        g.allow = true
        ScreensaverGate.runCheckForTest()
        assertTrue(startedScreensaver(g))
    }

    @Test
    fun neverWhileADialogOrMenuIsOpen() {
        val c = front(PlainScreen::class.java)
        c.windowFocusChanged(false)
        idleFor(10)
        ScreensaverGate.runCheckForTest()
        assertFalse(startedScreensaver(c.get()))
    }

    @Test
    fun leavingTheScreenCancelsTheWait() {
        val c = front(PlainScreen::class.java)
        idleFor(10)
        ScreensaverGate.onPaused(c.get())
        ScreensaverGate.runCheckForTest()
        assertFalse(startedScreensaver(c.get()))
        assertFalse(ScreensaverGate.facts(null).inFront)
    }

    // ── the screensaver itself ──────────────────────────────────────────────

    private fun screensaver(): ActivityController<ScreensaverActivity> =
        screens.track(Robolectric.buildActivity(ScreensaverActivity::class.java)).setup().visible()

    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    @Test
    fun arrowsMakeItInteractiveAndBackReturns() {
        val c = screensaver()
        val a = c.get()
        a.showForTest(ScreensaverSamples.snapshot(), ScreensaverSamples.settings, ScreensaverMode.CINEMATIC)
        assertFalse(a.isInteractive)
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertTrue(a.isInteractive)
        assertTrue(texts(a.window.decorView).contains("▶  Watch Now"))
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        assertTrue(a.isFinishing)
    }

    @Test
    fun theFirstPressOnlyWakesItUp() {
        val a = screensaver().get()
        a.showForTest(ScreensaverSamples.snapshot(), ScreensaverSamples.settings, ScreensaverMode.LIVE_TV)
        // OK while quiet doesn't tune anywhere: it only brings up the controls.
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
        assertTrue(a.isInteractive)
        assertNull(shadowOf(a).nextStartedActivity)
        assertFalse(a.isFinishing)
    }

    @Test
    fun everyModeShowsWithAndWithoutData() {
        val a = screensaver().get()
        for (m in ScreensaverMode.entries) {
            a.showForTest(ScreensaverSamples.snapshot(), ScreensaverSamples.settings, m)
            assertEquals(m, a.shownMode)
            a.showForTest(ScreensaverSnapshot(loadedAtMs = 1L), ScreensaverSamples.settings, m)
        }
        a.showForTest(ScreensaverSnapshot(loadedAtMs = 1L), ScreensaverSamples.settings, ScreensaverMode.LIVE_TV)
        assertTrue(texts(a.window.decorView).any { it.contains("Add favorite channels") })
        a.showForTest(ScreensaverSnapshot(loadedAtMs = 1L), ScreensaverSamples.settings, ScreensaverMode.CINEMATIC)
        assertTrue(texts(a.window.decorView).any { it.contains("No movies or series") })
    }

    @Test
    fun missingGuideAndWeatherAreSaidPlainly() {
        val a = screensaver().get()
        val snap = ScreensaverSamples.snapshot().let { s ->
            s.copy(channels = s.channels.map { it.copy(now = null, next = null, logo = null) }, weather = null, weatherState = WeatherState.UNAVAILABLE)
        }
        a.showForTest(snap, ScreensaverSamples.settings, ScreensaverMode.DASHBOARD)
        val shown = texts(a.window.decorView)
        assertTrue(shown.contains("Weather unavailable right now"))
        assertTrue(shown.contains("No guide info right now"))
    }

    @Test
    fun hidingPersonalThingsLeavesThemOffTheDashboard() {
        val a = screensaver().get()
        a.showForTest(ScreensaverSamples.snapshot(), ScreensaverSamples.settings.copy(hidePersonal = true), ScreensaverMode.DASHBOARD)
        val shown = texts(a.window.decorView).map { it.uppercase() }
        assertFalse(shown.contains("CONTINUE WATCHING"))
        assertFalse(shown.any { it.startsWith("ON NOW") })
        assertTrue(shown.contains("RECOMMENDED FOR YOU"))
    }

    @Test
    fun itStopsItsWorkWhenNotShownAndCleansUp() {
        val c = screensaver()
        val a = c.get()
        assertTrue(a.runningLoops > 0)
        c.pause().stop()
        assertEquals(0, a.runningLoops)
        c.start().resume()
        assertTrue(a.runningLoops > 0)
        c.pause().stop().destroy()
        assertEquals(0, a.runningLoops)
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun itNeverStartsItself() {
        val a = screensaver().get()
        assertTrue(a is ScreensaverGate.Never)
    }
}
