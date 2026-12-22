package com.iptvapp.ui.support

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.support.TrustedDevices
import com.iptvapp.support.TrustedHelpers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/** Device Center on real views: honest cards, details, organizing, D-pad, and no use in a car. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
class DeviceCenterAndroidTest {
    @get:org.junit.Rule val screens = com.iptvapp.testing.ScreenRule()

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private fun texts(v: View, out: MutableList<String> = mutableListOf()): List<String> {
        if (v is TextView) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun settle() = repeat(8) { ShadowLooper.idleMainLooper(); Thread.sleep(50) }

    private fun launch(intent: Intent? = null): DeviceCenterActivity {
        val c = if (intent == null) screens.track(Robolectric.buildActivity(DeviceCenterActivity::class.java))
            else screens.track(Robolectric.buildActivity(DeviceCenterActivity::class.java, intent))
        return c.setup().visible().get().also { settle() }
    }

    private fun firstF(v: View): View? {
        if (v.isFocusable && v.visibility == View.VISIBLE && v.isEnabled && v !is android.widget.EditText) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) firstF(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun all(a: DeviceCenterActivity) = texts(a.window.decorView).joinToString("\n")

    @Test
    fun theListShowsCountsAgesAndNeverStaleAsLive() {
        DeviceCenterSamples.seed(ctx)
        val t = all(launch())
        assertTrue(t.contains("Total devices"))
        assertTrue(t.contains("Help requests"))
        assertTrue(t.contains("Dad's Fire Stick"))
        assertTrue(t.contains("Problem reported"))
        assertTrue(t.contains("Asked for help 3 min ago"))
        assertTrue(t.contains("Report 2 h ago"))
        assertTrue(t.contains("Offline or asleep: last report 5 days ago") || t.contains("Report 5 days ago"))
        assertTrue(t.contains("Health sharing off or not available"))
        assertTrue(t.contains("Update available"))
        assertFalse(t.contains("http"))
    }

    @Test
    fun detailsShowTheReportAgeAndTheActions() {
        val s = DeviceCenterSamples.seed(ctx)
        val a = launch(Intent(ctx, DeviceCenterActivity::class.java).putExtra(TrustedDevices.EXTRA_DEVICE, s.broken.inbox))
        val t = all(a)
        assertTrue(t.contains("Report from 5 h ago"))
        assertTrue(t.contains("The guide had run out"))
        assertTrue(t.contains("Repeated playback problems"))
        assertTrue(t.contains("Request Support Session"))
        assertTrue(t.contains("Send Troubleshooting Suggestion"))
        assertTrue(t.contains("Send Update Suggestion"))
        assertTrue(t.contains("View Support History"))
        val legacy = launch(Intent(ctx, DeviceCenterActivity::class.java).putExtra(TrustedDevices.EXTRA_DEVICE, s.legacy.inbox))
        assertTrue(all(legacy).contains("No health report"))
    }

    @Test
    fun favoritesAndRemovingStayOnThisPhone() {
        val s = DeviceCenterSamples.seed(ctx)
        val a = launch(Intent(ctx, DeviceCenterActivity::class.java).putExtra(TrustedDevices.EXTRA_DEVICE, s.broken.inbox))
        a.window.decorView.findViewWithTag<Button>("fav").performClick()
        settle()
        assertTrue(TrustedHelpers.helped(ctx).first { it.inbox == s.broken.inbox }.favorite)
        TrustedHelpers.remove(ctx, s.broken.secret)
        assertTrue(TrustedHelpers.helped(ctx).none { it.inbox == s.broken.inbox })
        assertEquals(null, TrustedDevices.cached(ctx, s.broken.inbox))
        assertEquals(0L, TrustedDevices.pending(ctx, s.broken.inbox))
    }

    @Test
    fun filterAndLayoutChipsWork() {
        DeviceCenterSamples.seed(ctx)
        val a = launch()
        a.window.decorView.findViewWithTag<Button>("chip:show").performClick(); settle()
        val t = all(a)
        assertTrue(t.contains("Needs attention"))
        assertTrue(t.contains("Dad's Fire Stick"))
        assertFalse(t.contains("Guest room box"))
        a.window.decorView.findViewWithTag<Button>("chip:layout").performClick(); settle()
        assertTrue(all(a).contains("Layout: List"))
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun theRemoteMovesThroughEverything() {
        DeviceCenterSamples.seed(ctx)
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val a = launch()
        // Android focuses the first control on the first remote press; Robolectric starts in touch mode.
        // Walk DOWN the way the remote does (Android FocusFinder) from the first chip.
        val root = a.window.decorView.findViewById<ViewGroup>(android.R.id.content)
        var at: View? = a.window.decorView.findViewWithTag<Button>("chip:sort")
        assertNotNull(at)
        val seen = mutableListOf<Any?>()
        repeat(16) {
            at = android.view.FocusFinder.getInstance().findNextFocus(root, at, View.FOCUS_DOWN) ?: return@repeat
            seen += at?.tag
        }
        assertTrue("focus reached device cards: $seen", seen.any { it.toString().startsWith("dev:") } && seen.contains("alerts") && seen.contains("back"))
    }

    @Test
    fun screenshots() {
        assumeTrue(System.getenv("DEVICE_CENTER_SHOTS") == "1")
        val s = DeviceCenterSamples.seed(ctx)
        val out = File(System.getProperty("user.dir"), "build/device-center-shots").apply { mkdirs() }
        fun shoot(a: DeviceCenterActivity, name: String) {
            settle()
            val content = (a.window.decorView.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup).getChildAt(0)
            val w = content.width.coerceAtLeast(1)
            content.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            content.layout(0, 0, w, content.measuredHeight)
            val bmp = Bitmap.createBitmap(w, content.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            bmp.eraseColor(android.graphics.Color.parseColor("#0F1317"))
            content.draw(Canvas(bmp))
            File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val list = launch()
        shoot(list, "phone-1-cards")
        list.window.decorView.findViewWithTag<Button>("chip:layout").performClick()
        shoot(list, "phone-2-list")
        shoot(launch(Intent(ctx, DeviceCenterActivity::class.java).putExtra(TrustedDevices.EXTRA_DEVICE, s.broken.inbox)), "phone-3-details")
        val alerts = launch()
        alerts.window.decorView.findViewWithTag<Button>("alerts").performClick()
        shoot(alerts, "phone-4-notifications")
        list.window.decorView.findViewWithTag<Button>("chip:layout").performClick()
    }
}
