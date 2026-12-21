package com.iptvapp.stability

import android.app.Activity
import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.dataStore
import com.iptvapp.ui.home.LiveChannelPreviewPlayer
import com.iptvapp.ui.home.PreviewOwner
import com.iptvapp.ui.home.TilePreviewPlayer
import com.iptvapp.ui.player.NetworkReconnect
import com.iptvapp.util.CrashGuard
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/** v8.57 Stability & Reliability: one test per defect fixed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class StabilityRegressionTest {
    private val app: android.app.Application = ApplicationProvider.getApplicationContext()

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))

    @After fun tearDown() {
        LiveChannelPreviewPlayer.releaseAll()
        TilePreviewPlayer.releaseAll()
        CrashGuard.markStable(app)
    }

    // ── A focus preview stops with its screen ──

    @Test fun aLivePreviewWaitingToStartNeverStartsOnceItsScreenIsHidden() {
        PreviewOwner.install(app)
        val home = Robolectric.buildActivity(Activity::class.java).setup()
        val asked = AtomicInteger()
        LiveChannelPreviewPlayer.onChannelFocused(home.get(), "101", PlayerView(app)) { asked.incrementAndGet(); null }
        assertTrue(LiveChannelPreviewPlayer.isPendingForTest())
        // OK on the row: the full player opens over the list, which stops.
        home.pause().stop()
        assertFalse(LiveChannelPreviewPlayer.isPendingForTest())
        idle(3_000)
        assertEquals("no stream was looked up for a hidden screen", 0, asked.get())
    }

    @Test fun anotherScreenStoppingLeavesThePreviewAlone() {
        PreviewOwner.install(app)
        val home = Robolectric.buildActivity(Activity::class.java).setup()
        val other = Robolectric.buildActivity(Activity::class.java).setup()
        val asked = AtomicInteger()
        LiveChannelPreviewPlayer.onChannelFocused(home.get(), "102", PlayerView(app)) { asked.incrementAndGet(); null }
        other.pause().stop()
        assertTrue(LiveChannelPreviewPlayer.isPendingForTest())
        idle(3_000)
        assertEquals(1, asked.get())
    }

    @Test fun aMoviePreviewStopsWithItsScreenToo() {
        PreviewOwner.install(app)
        val home = Robolectric.buildActivity(Activity::class.java).setup()
        val asked = AtomicInteger()
        TilePreviewPlayer.onTileFocused(home.get(), "m1", PlayerView(app)) { asked.incrementAndGet(); null }
        assertTrue(TilePreviewPlayer.isPendingForTest())
        home.pause().stop()
        assertFalse(TilePreviewPlayer.isPendingForTest())
        idle(2_000)
        assertEquals(0, asked.get())
    }

    @Test fun theOwnerIsFoundThroughAThemedContext() {
        val home = Robolectric.buildActivity(Activity::class.java).setup().get()
        val themed = android.view.ContextThemeWrapper(home, android.R.style.Theme_DeviceDefault)
        assertTrue(PreviewOwner.activityOf(themed) === home)
        assertNull(PreviewOwner.activityOf(app))
    }

    // ── "A live channel is playing" belongs to this process ──

    @Test fun aSavedLivePlaybackFlagFromAnEndedProcessIsIgnored() = runBlocking {
        // What v8.56 left behind when the player was killed before its onDestroy ran.
        app.dataStore.edit { it[intPreferencesKey("live_playback_active_server_index")] = 2 }
        val prefs = PreferencesManager(app)
        prefs.clearLivePlaybackActive()
        app.dataStore.edit { it[intPreferencesKey("live_playback_active_server_index")] = 2 }
        assertNull("no player open in this process", prefs.livePlaybackActiveServerIndex.first())
        prefs.setLivePlaybackActive(2)
        assertEquals(2, prefs.livePlaybackActiveServerIndex.first())
        prefs.clearLivePlaybackActive()
        assertNull(prefs.livePlaybackActiveServerIndex.first())
        assertNull("the old saved value is tidied away", app.dataStore.data.first()[intPreferencesKey("live_playback_active_server_index")])
    }

    // ── Network changes reconnect only a player on screen ──

    @Test fun aNetworkChangeReconnectsOnlyAnOpenPlayerOnScreen() {
        val wifi = Any()
        val wifiAgain = Any()
        assertTrue(NetworkReconnect.shouldReconnect(wifi, wifiAgain, playerOpen = true, inSight = true))
        // Asleep / in the background: released player, onStart opens a fresh one.
        assertFalse(NetworkReconnect.shouldReconnect(wifi, wifiAgain, playerOpen = false, inSight = false))
        assertFalse(NetworkReconnect.shouldReconnect(wifi, wifiAgain, playerOpen = true, inSight = false))
        // Registration's first callback, and the same network again, aren't changes.
        assertFalse(NetworkReconnect.shouldReconnect(null, wifi, playerOpen = true, inSight = true))
        assertFalse(NetworkReconnect.shouldReconnect(wifi, wifi, playerOpen = true, inSight = true))
    }

    // ── A crash means the next start doesn't open full screen by itself ──

    @Test fun aCrashMakesTheNextStartSafeUntilARunIsStable() {
        val ctx: Context = app
        assertFalse(CrashGuard.safeStart(ctx))
        CrashGuard.recordCrash(ctx)
        assertTrue(CrashGuard.safeStart(ctx))
        CrashGuard.recordCrash(ctx)
        assertTrue(CrashGuard.safeStart(ctx))
        CrashGuard.markStable(ctx)
        assertFalse(CrashGuard.safeStart(ctx))
    }
}
