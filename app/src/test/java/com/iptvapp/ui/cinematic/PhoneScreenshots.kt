package com.iptvapp.ui.cinematic

import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.guide.EpgTimelineActivity
import com.iptvapp.ui.home.HomeActivity
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The same on a phone and on its side (the car box's layout), into app/build/cine-shots (CINE_SHOTS=1). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneScreenshots {
    @get:Rule val screens = ScreenRule()
    @Before fun onlyWhenAsked() = assumeTrue(System.getenv("CINE_SHOTS") == "1")

    private fun shots(name: String) = InterfaceMode.entries.forEach { mode ->
        RealScreens(screens, mode, touch = true).run {
            val home = open(HomeActivity::class.java)
            settle(60)
            shoot(home, "$name-home")
            shoot(open(EpgTimelineActivity::class.java).also { settle(60) }, "$name-guide")
            shoot(open(com.iptvapp.ui.series.SeriesDetailActivity::class.java, android.content.Intent(app, com.iptvapp.ui.series.SeriesDetailActivity::class.java)
                .putExtra("series_id", 700).putExtra("series_name", "Harbor Lights").putExtra("series_cover", provider.picture("series0"))).also { settle(40) }, "$name-series")
            close()
        }
    }

    @Test @Config(sdk = [34], qualifiers = "w411dp-h891dp-port-420dpi") fun phone() = shots("phone")
    @Test @Config(sdk = [34], qualifiers = "w891dp-h411dp-land-420dpi") fun onItsSide() = shots("side")
    @Test @Config(sdk = [34], qualifiers = "w1024dp-h600dp-land-mdpi") fun carBox() = shots("car")
}
