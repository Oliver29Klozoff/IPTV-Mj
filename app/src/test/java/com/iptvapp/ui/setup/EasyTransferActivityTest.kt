package com.iptvapp.ui.setup

import android.content.res.Configuration
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/** Easy Transfer opens, moves between its screens, turns, and goes back without crashing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EasyTransferActivityTest {

    private fun idle() {
        repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
    }

    private fun ActivityController<EasyTransferActivity>.tap(tag: String) {
        val v = get().window.decorView.findViewWithTag<View>(tag)
        assertNotNull("no button $tag", v)
        v.performClick()
        idle()
    }

    private fun ActivityController<EasyTransferActivity>.back() {
        get().onBackPressedDispatcher.onBackPressed()
        idle()
    }

    @Test fun opensAndVisitsEachScreen() {
        val c = Robolectric.buildActivity(EasyTransferActivity::class.java).setup()
        idle()
        assertFalse(c.get().isFinishing)
        c.tap("copy"); c.back()
        c.tap("profiles"); c.back()
        c.tap("restore"); c.back()
        assertFalse(c.get().isFinishing)
        c.back()
        c.pause().stop()
    }

    @Test fun turnsWithoutLosingTheScreen() {
        val c = Robolectric.buildActivity(EasyTransferActivity::class.java).setup()
        idle()
        c.tap("profiles")
        c.get().onConfigurationChanged(Configuration(c.get().resources.configuration).apply { orientation = Configuration.ORIENTATION_LANDSCAPE })
        idle()
        assertFalse(c.get().isFinishing)
        c.pause().stop()
    }

    @Test fun anUnknownDeliveryOpensTheHomeScreen() {
        val intent = EasyTransferActivity.inboxIntent(ApplicationProvider.getApplicationContext(), "0".repeat(32))
        val c = Robolectric.buildActivity(EasyTransferActivity::class.java, intent).setup()
        idle()
        assertNotNull(c.get().window.decorView.findViewWithTag<View>("copy"))
        c.pause().stop()
    }
}
