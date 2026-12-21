package com.iptvapp.ui.concierge

import android.content.res.Configuration
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.local.PrefsSnapshot
import com.iptvapp.data.local.dataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The screen opens (v8.52 crashed here on every open: a focus lookup found nothing). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConciergeActivityTest {

    /**
     * The app-wide settings snapshot may still be catching up with an earlier test's settings (for
     * example a larger text size); a screen built in between is rebuilt as it comes forward, which
     * Robolectric can't do part way through setup(). Wait until it agrees with the stored settings.
     */
    @Before fun settledSettings() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.content.Context>()
        val stored = app.dataStore.data.first()
        PrefsSnapshot.read(app) { }
        kotlinx.coroutines.withTimeoutOrNull(5_000) { PrefsSnapshot.awaitForTest { it == stored } }
        Unit
    }

    @Test fun opensEmpty() {
        val c = Robolectric.buildActivity(ConciergeActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(c.get().isFinishing)
        // Stopped again: app-wide "a screen is open" counters (Family Support) mustn't leak into other tests.
        c.pause().stop()
    }

    @Test fun opensWithARequestAndTurns() {
        val intent = ConciergeActivity.intent(ApplicationProvider.getApplicationContext())
            .putExtra(ConciergeActivity.EXTRA_ASK, "comedy movies from the 90s")
        val c = Robolectric.buildActivity(ConciergeActivity::class.java, intent).setup()
        shadowOf(Looper.getMainLooper()).idle()
        // The manifest keeps the screen through a turn (configChanges), so a turn is this call, as on a phone.
        c.get().onConfigurationChanged(Configuration(c.get().resources.configuration).apply { orientation = Configuration.ORIENTATION_LANDSCAPE })
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(c.get().isFinishing)
        c.pause().stop()
    }
}
