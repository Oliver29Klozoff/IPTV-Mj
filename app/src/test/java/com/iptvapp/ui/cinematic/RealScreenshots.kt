package com.iptvapp.ui.cinematic

import android.view.KeyEvent
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.guide.EpgTimelineActivity
import com.iptvapp.ui.home.TvHomeActivity
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The real screens in both interfaces, into app/build/cine-shots (CINE_SHOTS=1). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch-dpad")
class RealScreenshots {
    @get:Rule val screens = ScreenRule()
    @Before fun onlyWhenAsked() = assumeTrue(System.getenv("CINE_SHOTS") == "1")

    private fun both(block: RealScreens.() -> Unit) = InterfaceMode.entries.forEach { RealScreens(screens, it).apply { block(); close() } }

    @Test fun tvHome() = both {
        val a = open(TvHomeActivity::class.java)
        settle(60)
        shoot(a, "tv-home")
    }

    @Test fun guide() = both {
        val a = open(EpgTimelineActivity::class.java)
        settle(60)
        press(a, KeyEvent.KEYCODE_DPAD_DOWN, 2)
        settle(20)
        println("tv-guide classic: line ${a.findViewById<android.view.View>(com.iptvapp.R.id.viewNowNeedle).translationX} pill ${a.findViewById<android.view.View>(com.iptvapp.R.id.tvNowPill).let { it.translationX + it.width / 2 }}")
        shoot(a, "tv-guide")
    }

    @Test fun guideOverAChannel() {
        val r = RealScreens(screens, InterfaceMode.CINEMATIC)
        val host = object : com.iptvapp.ui.guide.GuidePreview.Host {
            override fun placePreview(bounds: android.graphics.Rect?) = println("tv-guide-over cinematic: picture at $bounds")
            override val previewChannel = -1 to 102
        }
        com.iptvapp.ui.guide.GuidePreview.start(host)
        val a = r.open(com.iptvapp.ui.guide.EpgTimelineOverActivity::class.java)
        r.settle(60)
        r.shoot(a, "tv-guide-over")
    }

    private fun section(button: Int, name: String) = both {
        val a = open(TvHomeActivity::class.java)
        settle(40)
        a.findViewById<android.view.View>(button).performClick()
        settle(40)
        shoot(a, name)
    }

    @Test fun live() = section(com.iptvapp.R.id.btnTvLive, "tv-live")
    @Test fun favorites() = section(com.iptvapp.R.id.btnTvFavorites, "tv-favorites")
    @Test fun movies() = section(com.iptvapp.R.id.btnTvMovies, "tv-movies")

    private fun page(type: Class<out android.app.Activity>, name: String, prepare: RealScreens.(android.content.Intent) -> Unit = {}, then: RealScreens.(android.app.Activity) -> Unit = {}) = both {
        val a = open(type, android.content.Intent(app, type).also { prepare(it) })
        settle(40)
        then(a)
        shoot(a, name)
    }

    @Test fun moviePage() = page(com.iptvapp.ui.vod.VodDetailActivity::class.java, "tv-movie-page", {
        it.putExtra("vod_stream_id", 500).putExtra("vod_name", "The Long Tide").putExtra("vod_cover", provider.picture("movie0")).putExtra("vod_rating", "7.4")
    })
    @Test fun seriesPage() = page(com.iptvapp.ui.series.SeriesDetailActivity::class.java, "tv-series-page", {
        it.putExtra("series_id", 700).putExtra("series_name", "Harbor Lights").putExtra("series_cover", provider.picture("series0"))
    })
    @Test fun recordings() = page(com.iptvapp.ui.recordings.TvRecordingActivity::class.java, "tv-recordings")
    @Test fun search() = page(com.iptvapp.ui.search.SearchActivity::class.java, "tv-search", then = { a ->
        a.window.decorView.findViewsOfType(android.widget.EditText::class.java).first().setText("long")
        settle(40)
    })
    @Test fun settings() = page(com.iptvapp.ui.settings.SettingsActivity::class.java, "tv-settings")
    @Test fun personalize() = page(com.iptvapp.ui.home.HomeCustomizeActivity::class.java, "tv-personalize")
    @Test fun look() = page(com.iptvapp.ui.home.HomeCustomizeActivity::class.java, "tv-look", { it.putExtra(com.iptvapp.ui.home.HomeCustomizeActivity.EXTRA_INITIAL_TAB, 1) })
    @Test fun seriesGrid() = section(com.iptvapp.R.id.btnTvSeries, "tv-series")
    @Test fun otherSettings() = page(com.iptvapp.ui.settings.SettingsActivity::class.java, "tv-settings-playback", then = { a -> a.findViewById<android.view.View>(com.iptvapp.R.id.headerPlayback).performClick() })
    @Test fun largeText() = both {
        largeText()
        val a = open(TvHomeActivity::class.java)
        settle(60)
        shoot(a, "tv-large-text-home")
        shoot(open(EpgTimelineActivity::class.java).also { settle(60) }, "tv-large-text-guide")
    }
    @Test fun dialog() = both {
        val a = open(com.iptvapp.ui.settings.SettingsActivity::class.java)
        androidx.appcompat.app.AlertDialog.Builder(a).setTitle("Delete download?").setMessage("This removes the downloaded copy from this device.")
            .setPositiveButton("Delete", null).setNegativeButton("Cancel", null).show()
        shootDialog("tv-dialog")
        androidx.appcompat.app.AlertDialog.Builder(a).setItems(arrayOf("Favorites", "Categories", "Sports", "Settings"), null).show()
        shootDialog("tv-dialog-list")
    }
    @Test fun player() = both {
        val a = open(com.iptvapp.ui.player.PlayerActivity::class.java, android.content.Intent(app, com.iptvapp.ui.player.PlayerActivity::class.java)
            .putExtra("stream_url", provider.address + "/live/none").putExtra("stream_title", "Discovery North").putExtra("stream_id", 102))
        settle(10)
        press(a, KeyEvent.KEYCODE_DPAD_CENTER)
        shoot(a, "tv-player")
    }
    @Test fun movieChannels() = page(com.iptvapp.ui.moviechannels.MovieChannelsActivity::class.java, "tv-movie-channels")
    @Test fun sports() = page(com.iptvapp.ui.guide.SportsActivity::class.java, "tv-sports")
    @Test fun concierge() = page(com.iptvapp.ui.concierge.ConciergeActivity::class.java, "tv-concierge")
}

private fun <T : android.view.View> android.view.View.findViewsOfType(type: Class<T>): List<T> {
    val out = ArrayList<T>()
    fun walk(v: android.view.View) {
        if (type.isInstance(v)) out += type.cast(v)!!
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
    }
    walk(this)
    return out
}
