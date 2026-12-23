package com.iptvapp.ui.cinematic

import android.view.KeyEvent
import android.view.View
import com.iptvapp.R
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.guide.EpgTimelineOverActivity
import com.iptvapp.ui.guide.GuidePreview
import com.iptvapp.ui.home.TvHomeActivity
import com.iptvapp.ui.series.SeriesDetailActivity
import com.iptvapp.ui.settings.SettingsActivity
import com.iptvapp.ui.vod.VodDetailActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Cinematic on Android 7.1, which the Fire TV Stick 4K runs: its screens open and take the remote. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch-dpad")
class CineOldAndroidTest {
    @get:Rule val screens = ScreenRule()

    @Test
    fun `Home, a section, the guide over a channel, and the pages`() {
        val s = RealScreens(screens, InterfaceMode.CINEMATIC)
        try {
            val home = s.open(TvHomeActivity::class.java)
            s.settle(40)
            assertEquals(862, home.resources.configuration.mcc)
            assertEquals(R.id.btnCineMain, home.currentFocus?.id)
            s.press(home, KeyEvent.KEYCODE_DPAD_DOWN)
            assertTrue(home.findViewById<View>(R.id.cineRows).hasFocus())
            home.findViewById<View>(R.id.btnTvLive).performClick()
            s.settle(40)
            assertTrue(home.findViewById<View>(R.id.tvRvCategories).hasFocus())

            val host = object : GuidePreview.Host {
                override fun placePreview(bounds: android.graphics.Rect?) {}
                override val previewChannel = -1 to 102
            }
            GuidePreview.start(host)
            val guide = s.open(EpgTimelineOverActivity::class.java)
            s.settle(40)
            assertTrue(guide.findViewById<CineCutoutView>(R.id.cineGuideBack).opening != null)
            guide.finish()
            GuidePreview.end(host)

            for (type in listOf(VodDetailActivity::class.java, SeriesDetailActivity::class.java, SettingsActivity::class.java)) {
                val a = s.open(type, android.content.Intent(s.app, type).putExtra("vod_stream_id", 500).putExtra("vod_name", "The Long Tide").putExtra("series_id", 700).putExtra("series_name", "Harbor Lights"))
                s.settle(20)
                assertTrue(type.simpleName, !a.isFinishing && a.window.decorView.findFocus() != null)
            }
        } finally { s.close() }
    }
}
