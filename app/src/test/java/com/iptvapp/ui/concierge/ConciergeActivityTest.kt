package com.iptvapp.ui.concierge

import android.content.res.Configuration
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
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

    @Test fun opensEmpty() {
        val a = Robolectric.buildActivity(ConciergeActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(a.isFinishing)
    }

    @Test fun opensWithARequestAndTurns() {
        val intent = ConciergeActivity.intent(ApplicationProvider.getApplicationContext())
            .putExtra(ConciergeActivity.EXTRA_ASK, "comedy movies from the 90s")
        val c = Robolectric.buildActivity(ConciergeActivity::class.java, intent).setup()
        shadowOf(Looper.getMainLooper()).idle()
        c.configurationChange(Configuration(c.get().resources.configuration).apply { orientation = Configuration.ORIENTATION_LANDSCAPE })
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(c.get().isFinishing)
    }
}
