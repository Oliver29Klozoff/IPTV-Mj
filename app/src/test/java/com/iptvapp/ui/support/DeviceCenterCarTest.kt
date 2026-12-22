package com.iptvapp.ui.support

import android.app.Application
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** On a car device Device Center only says to use another device: nothing to tap while driving. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-car")
class DeviceCenterCarTest {
    @get:org.junit.Rule val screens = com.iptvapp.testing.ScreenRule()

    @Test
    fun aCarGetsNoDashboard() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        DeviceCenterSamples.seed(ctx)
        (ctx.getSystemService(android.content.Context.UI_MODE_SERVICE) as android.app.UiModeManager).enableCarMode(0)
        val a = screens.track(Robolectric.buildActivity(DeviceCenterActivity::class.java)).setup().visible().get()
        val texts = mutableListOf<String>()
        fun walk(v: android.view.View) {
            if (v is TextView) texts += v.text.toString()
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(a.window.decorView)
        assertTrue(texts.any { it.contains("isn't available on a car device") })
        assertFalse(texts.any { it.contains("Dad's Fire Stick") })
    }
}
