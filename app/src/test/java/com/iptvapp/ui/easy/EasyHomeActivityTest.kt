package com.iptvapp.ui.easy

import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.easy.EasyMode
import com.iptvapp.ui.home.HomeActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The Easy home: its buttons, where they go, Back to it, and the round trip to Full MKTV. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EasyHomeActivityTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun idle() {
        repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
    }

    @Before fun on() = EasyMode.setOn(context, true)
    @After fun off() = EasyMode.setOn(context, false)

    @Test fun showsTheButtonsAndOpensTheirScreens() {
        val c = Robolectric.buildActivity(EasyHomeActivity::class.java).setup()
        idle()
        val a = c.get()
        assertFalse(a.isFinishing)
        for (id in listOf("live", "movies", "series", "favorites", "continue", "help")) {
            assertNotNull("no $id button", a.window.decorView.findViewWithTag<View>(id))
        }
        a.window.decorView.findViewWithTag<View>("live").performClick()
        idle()
        val started = shadowOf(a).nextStartedActivity
        assertEquals(HomeActivity::class.java.name, started.component?.className)
        assertEquals(HomeActivity.TAB_LIVE, started.getIntExtra(EasyMode.EXTRA_PHONE_TAB, -1))

        a.window.decorView.findViewWithTag<View>("continue").performClick()
        idle()
        assertEquals(HomeActivity.TAB_HISTORY, shadowOf(a).nextStartedActivity.getIntExtra(EasyMode.EXTRA_PHONE_TAB, -1))
        c.pause().stop().destroy()
    }

    @Test fun getHelpAsksFirstAndStartsNothingByItself() {
        val c = Robolectric.buildActivity(EasyHomeActivity::class.java).setup()
        idle()
        c.get().window.decorView.findViewWithTag<View>("help").performClick()
        idle()
        // Only the choice is on screen: no help flow has started.
        assertNull(shadowOf(c.get()).nextStartedActivity)
        c.pause().stop().destroy()
    }

    @Test fun turnsAndKeepsItsButtons() {
        val c = Robolectric.buildActivity(EasyHomeActivity::class.java).setup()
        idle()
        c.configurationChange(Configuration(c.get().resources.configuration).apply { orientation = Configuration.ORIENTATION_LANDSCAPE })
        idle()
        assertNotNull(c.get().window.decorView.findViewWithTag<View>("live"))
        c.pause().stop().destroy()
    }

    @Test fun switchingToFullTurnsItOffAndOpensTheUsualHome() {
        val c = Robolectric.buildActivity(EasyHomeActivity::class.java).setup()
        idle()
        EasyHomeActivity.switchToFull(c.get())
        assertFalse(EasyMode.isOn(context))
        assertEquals(HomeActivity::class.java.name, shadowOf(c.get()).nextStartedActivity.component?.className)
        c.pause().stop().destroy()
    }

    @Test fun hidingMoviesInSettingsTakesItsButtonAwayOnReturn() {
        val c = Robolectric.buildActivity(EasyHomeActivity::class.java).setup()
        idle()
        assertNotNull(c.get().window.decorView.findViewWithTag<View>("movies"))
        c.pause().stop()
        kotlinx.coroutines.runBlocking { c.get().prefs.setShowMovies(false) }
        try {
            c.restart().resume()
            idle()
            assertNull(c.get().window.decorView.findViewWithTag<View>("movies"))
            assertNotNull(c.get().window.decorView.findViewWithTag<View>("live"))
        } finally {
            kotlinx.coroutines.runBlocking { c.get().prefs.setShowMovies(true) }
            c.pause().stop().destroy()
        }
    }

    @Test fun oneBackDoesNotCloseMktv() {
        val c = Robolectric.buildActivity(EasyHomeActivity::class.java).setup()
        idle()
        c.get().onBackPressedDispatcher.onBackPressed()
        assertFalse(c.get().isFinishing)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        c.get().onBackPressedDispatcher.onBackPressed()
        assertTrue(c.get().isFinishing)
    }

    @Test fun withEasyModeOffItHandsOverToTheUsualHome() {
        EasyMode.setOn(context, false)
        val c = Robolectric.buildActivity(EasyHomeActivity::class.java).setup()
        idle()
        assertTrue(c.get().isFinishing)
        assertEquals(HomeActivity::class.java.name, shadowOf(c.get()).nextStartedActivity.component?.className)
    }
}
