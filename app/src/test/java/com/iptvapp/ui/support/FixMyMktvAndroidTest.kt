package com.iptvapp.ui.support

import android.app.Application
import android.content.Context
import android.view.FocusFinder
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.support.FixMyMktvRunner
import com.iptvapp.support.FixMyMktvTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Fix My MKTV on real views: plain findings, one button per safe repair, the opt-in switch, D-pad. */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
class FixMyMktvAndroidTest {
    @get:org.junit.Rule val screens = com.iptvapp.testing.ScreenRule()

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private fun texts(v: View, out: MutableList<String> = mutableListOf()): List<String> {
        if (v is TextView) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun launch() = screens.track(Robolectric.buildActivity(FixMyMktvActivity::class.java)).setup().visible().get()
        .also { ShadowLooper.idleMainLooper() }

    private fun all(a: FixMyMktvActivity) = texts(a.window.decorView).joinToString("\n")

    @Test fun startsWithOneClearButtonAndAutomaticFixesOff() {
        val a = launch()
        val t = all(a)
        assertTrue(t.contains("Check now"))
        assertTrue(t.contains("Fix problems automatically: Off"))
        assertFalse(FixMyMktvRunner.auto(ctx))
        a.window.decorView.findViewWithTag<Button>("auto").performClick()
        assertTrue(FixMyMktvRunner.auto(ctx))
        assertTrue(all(a).contains("Fix problems automatically: On"))
        a.window.decorView.findViewWithTag<Button>("auto").performClick()
        assertFalse(FixMyMktvRunner.auto(ctx))
    }

    @Test fun problemsComeFirstWithTheirRepairAndAWayToAPerson() {
        val a = launch()
        a.show(FixMyMktvTest.healthy().copy(guideUntil = 0L, channels = 0))
        val t = all(a)
        assertTrue(t.contains("Found 2 things to look at."))
        assertTrue(t.indexOf("No TV guide listings") < t.indexOf("Connected"))
        assertNotNull(a.window.decorView.findViewWithTag<Button>("fix:guide"))
        assertNotNull(a.window.decorView.findViewWithTag<Button>("fix:channels"))
        assertTrue(t.contains("Fix everything safe (2)"))
        assertTrue(t.contains("Still not working?"))
        assertNotNull(a.window.decorView.findViewWithTag<Button>("help"))
    }

    @Test fun healthyShowsNoRepairsAndNoHelpNag() {
        val a = launch()
        a.show(FixMyMktvTest.healthy())
        val t = all(a)
        assertTrue(t.contains("Everything looks fine."))
        assertFalse(t.contains("Fix everything safe"))
        assertFalse(t.contains("Still not working?"))
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun dpadReachesEveryButtonInOrder() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val a = launch()
        a.show(FixMyMktvTest.healthy().copy(guideUntil = 0L))
        repeat(8) { ShadowLooper.idleMainLooper(); Thread.sleep(50) }
        val root = a.window.decorView.findViewById<ViewGroup>(android.R.id.content)
        val first = root.findViewWithTag<Button>("fix:guide")
        var v: View? = first
        val seen = mutableListOf<Any?>()
        while (v != null && seen.size < 20) {
            seen += v.tag
            v = FocusFinder.getInstance().findNextFocus(root, v, View.FOCUS_DOWN)
        }
        assertTrue(seen.toString(), seen.containsAll(listOf("fix:guide", "check", "help", "auto", "back")))
        assertEquals("back", seen.last())
    }
}
