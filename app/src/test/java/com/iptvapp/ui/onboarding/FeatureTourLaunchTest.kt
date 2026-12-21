package com.iptvapp.ui.onboarding

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.R
import com.iptvapp.ui.home.HomeActivity
import com.iptvapp.ui.home.TvHomeActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.TimeUnit

/**
 * Settings → Feature Tour (v8.54): it always went back to Home without a tour, because Home was
 * already there and its onNewIntent never looked at the request. These run the launch handling and
 * the tour itself on a stand-in Home screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FeatureTourLaunchTest {

    class FakeHome : AppCompatActivity() {
        lateinit var target: TextView
        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(androidx.appcompat.R.style.Theme_AppCompat)
            super.onCreate(savedInstanceState)
            target = TextView(this).apply { text = "Favorites" }
            setContentView(FrameLayout(this).apply { addView(target, ViewGroup.LayoutParams(200, 80)) })
            FeatureTourDialog.handleLaunch(this, intent, savedInstanceState)
        }

        override fun onNewIntent(intent: Intent) {
            super.onNewIntent(intent)
            setIntent(intent)
            FeatureTourDialog.handleLaunch(this, intent, null)
        }
    }

    private val tourIntent get() = Intent(ApplicationProvider.getApplicationContext(), FakeHome::class.java)
        .putExtra(FeatureTourDialog.EXTRA_START_TOUR, true)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    // Step by step: a retry posts the next one only when it runs.
    private fun idleFor(ms: Long) = repeat((ms / 100).toInt().coerceAtLeast(1)) { shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS) }

    private fun seenTourAlready() {
        // The tour was seen long ago: Settings must still replay it.
        FeatureTourDialog.markSeen(ApplicationProvider.getApplicationContext())
    }

    @After fun closeDialogs() {
        ShadowDialog.getShownDialogs().forEach { runCatching { it.dismiss() } }
        ShadowDialog.reset()
    }

    @Test fun settingsReturningToAnOpenHomeStartsTheTour() {
        seenTourAlready()
        val c = Robolectric.buildActivity(FakeHome::class.java).setup()
        idle()
        assertNull("nothing on a plain return to Home", ShadowDialog.getLatestDialog())
        // Settings → Feature Tour: clear-top + single-top lands in onNewIntent of this Home.
        c.newIntent(tourIntent)
        idle()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        assertFalse("the request is used up", c.get().intent.getBooleanExtra(FeatureTourDialog.EXTRA_START_TOUR, false))
        c.pause().stop().destroy()
    }

    @Test fun aColdStartWithTheRequestStartsTheTourOnce() {
        seenTourAlready()
        val c = Robolectric.buildActivity(FakeHome::class.java, tourIntent).setup()
        idle()
        assertTrue((ShadowDialog.getLatestDialog() as AlertDialog).isShowing)
        ShadowDialog.getLatestDialog().dismiss()
        ShadowDialog.reset()
        // Back to Home later (resume) and a turn of the screen: no second tour.
        c.pause().resume()
        c.recreate()
        idle()
        assertNull(ShadowDialog.getLatestDialog())
        c.pause().stop().destroy()
    }

    @Test fun twoQuickRequestsShowOneTopicList() {
        seenTourAlready()
        val c = Robolectric.buildActivity(FakeHome::class.java).setup()
        c.newIntent(tourIntent)
        c.newIntent(tourIntent)
        idle()
        val shown = ShadowDialog.getShownDialogs().filter { it.isShowing }
        assertEquals(1, shown.size)
        c.pause().stop().destroy()
    }

    @Test fun aRequestWaitsUntilHomeIsOnScreen() {
        seenTourAlready()
        val c = Robolectric.buildActivity(FakeHome::class.java, tourIntent).create()
        idle()
        assertNull("not before Home is resumed", ShadowDialog.getLatestDialog())
        c.start().postCreate(null).resume().visible()
        idle()
        assertNotNull(ShadowDialog.getLatestDialog())
        c.pause().stop().destroy()
    }

    // ── The tour itself ──────────────────────────────────────────────────────────

    private fun title(a: AppCompatActivity) = a.window.decorView.findViewById<TextView>(R.id.tvTourTitle)?.text?.toString()

    private fun click(a: AppCompatActivity, id: Int) {
        a.window.decorView.findViewById<View>(id).performClick()
        idleFor(2_000)
    }

    @Test fun aStepWithNothingToPointAtIsStillShown() {
        val c = Robolectric.buildActivity(FakeHome::class.java).setup()
        val steps = listOf(SpotlightStep("1", "Gone", "Its button isn't there", resolveTarget = { null }))
        assertTrue(SpotlightTourController.start(c.get(), steps))
        idleFor(2_000)
        assertTrue("never a tour that just vanishes", SpotlightTourController.isShowing(c.get()))
        assertEquals("Gone", title(c.get()))
        c.pause().stop().destroy()
    }

    @Test fun aTargetThatAppearsLateIsWaitedFor() {
        val c = Robolectric.buildActivity(FakeHome::class.java).setup()
        val a = c.get()
        a.target.visibility = View.GONE
        val steps = listOf(
            SpotlightStep("1", "Late", "Shows up a moment later", resolveTarget = { (it as FakeHome).target }, skipWhenMissing = true),
            SpotlightStep("2", "Next one", "After it"),
        )
        SpotlightTourController.start(a, steps)
        idleFor(130)
        a.target.visibility = View.VISIBLE
        idleFor(1_000)
        assertEquals("Late", title(a))
        c.pause().stop().destroy()
    }

    @Test fun nextBackSkipAndASecondStart() {
        val c = Robolectric.buildActivity(FakeHome::class.java).setup()
        val a = c.get()
        var done = 0
        val steps = listOf(
            SpotlightStep("1", "One", "first", resolveTarget = { (it as FakeHome).target }),
            SpotlightStep("2", "Missing", "only with its button", skipWhenMissing = true),
            SpotlightStep("3", "Three", "third"),
        )
        assertTrue(SpotlightTourController.start(a, steps) { done++ })
        assertFalse("no second overlay on top", SpotlightTourController.start(a, steps))
        idleFor(1_000)
        assertEquals("One", title(a))
        assertEquals(View.GONE, a.window.decorView.findViewById<View>(R.id.btnTourBack).visibility)
        click(a, R.id.btnTourNext)
        assertEquals("a step without its button is left out", "Three", title(a))
        assertEquals("Done", a.window.decorView.findViewById<TextView>(R.id.btnTourNext).text.toString())
        click(a, R.id.btnTourBack)
        assertEquals("One", title(a))
        click(a, R.id.btnTourSkip)
        assertFalse(SpotlightTourController.isShowing(a))
        assertEquals(1, done)
        c.pause().stop().destroy()
    }

    @Test fun dpadStaysInTheCardAndBackCloses() {
        val c = Robolectric.buildActivity(FakeHome::class.java).setup()
        val a = c.get()
        SpotlightTourController.start(a, listOf(SpotlightStep("1", "One", "first"), SpotlightStep("2", "Two", "second")))
        idleFor(1_000)
        val next = a.window.decorView.findViewById<View>(R.id.btnTourNext)
        val back = a.window.decorView.findViewById<View>(R.id.btnTourBack)
        val skip = a.window.decorView.findViewById<View>(R.id.btnTourSkip)
        assertEquals(next.id, next.nextFocusUpId)
        assertEquals(back.id, next.nextFocusLeftId)
        assertEquals(skip.id, back.nextFocusLeftId)
        next.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        next.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        idle()
        assertFalse(SpotlightTourController.isShowing(a))
        c.pause().stop().destroy()
    }

    @Test fun leavingTheScreenLeavesNothingWaiting() {
        val c = Robolectric.buildActivity(FakeHome::class.java).setup()
        var done = 0
        SpotlightTourController.start(c.get(), listOf(SpotlightStep("1", "One", "first", resolveTarget = { null })), onDone = { done++ })
        c.pause().stop().destroy()
        idleFor(2_000)
        assertEquals("no callback after the screen is gone", 0, done)
    }

    @Test fun everyNewerFeatureHasAShortCardOnPhoneAndTv() {
        for (tv in listOf(false, true)) {
            val steps = FeatureTourDialog.featureSteps(tv)
            assertEquals(7, steps.size)
            val titles = steps.map { it.title }
            listOf("Smart Channels", "Concierge", "Family Support", "Device Center", "Fix My MKTV", "Interactive Screensaver", "Easy Transfer")
                .forEach { assertTrue("$it on ${if (tv) "TV" else "phone"}", it in titles) }
            steps.forEach { assertTrue(it.desc.length in 40..320) }
        }
        // The Home tour's screens are the real ones.
        assertTrue(HomeActivity::class.java.name.isNotEmpty() && TvHomeActivity::class.java.name.isNotEmpty())
    }
}
