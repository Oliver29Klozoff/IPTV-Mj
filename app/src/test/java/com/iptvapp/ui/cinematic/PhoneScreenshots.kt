package com.iptvapp.ui.cinematic

import android.app.Activity
import android.content.Intent
import com.iptvapp.R
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.ui.guide.EpgTimelineActivity
import com.iptvapp.ui.home.HomeActivity
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every phone screen, opened for real on made-up data, into app/build/cine-shots (CINE_SHOTS=1).
 * CINE_ONLY: a pattern for the screens wanted (all). CINE_SIZE: phone, small, side, sidesmall, car,
 * big, large-text (phone). CINE_MODE: cinematic, classic (both).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PhoneScreenshots {
    @get:Rule val screens = ScreenRule()
    @Before fun onlyWhenAsked() = assumeTrue(System.getenv("CINE_SHOTS") == "1")

    @Test fun phoneScreens() {
        val only = Regex(System.getenv("CINE_ONLY") ?: ".*")
        val sizes = (System.getenv("CINE_SIZE") ?: "phone").split(',')
        val modes = (System.getenv("CINE_MODE") ?: "cinematic,classic").split(',').map { id -> InterfaceMode.entries.first { it.id == id } }
        val failed = ArrayList<String>()
        for (size in sizes) {
            PhoneTour.become(size)
            for (mode in modes) for ((name, shoot) in PhoneTour.SCREENS) {
                if (!only.matches(name)) continue
                val r = RealScreens(screens, mode, touch = true)
                try {
                    if (size == "large-text") r.largeText()
                    r.shoot(r.shoot(), "$size-$name")
                } catch (e: Throwable) {
                    failed += "$size $name ${mode.id}: $e ${e.stackTrace.take(6)} ${generateSequence(e.cause) { it.cause }.lastOrNull()?.let { c -> "$c ${c.stackTrace.take(6)}" }}"
                } finally {
                    screens.closeAll()
                    r.close()
                }
            }
        }
        if (failed.isNotEmpty()) throw AssertionError(failed.joinToString("\n"))
    }
}

/** How to get to each phone screen. */
object PhoneTour {
    val SIZES = mapOf(
        "phone" to "w411dp-h891dp-port-420dpi", "small" to "w360dp-h640dp-port-xhdpi", "big" to "w448dp-h998dp-port-480dpi",
        "side" to "w891dp-h411dp-land-420dpi", "sidesmall" to "w640dp-h360dp-land-xhdpi",
        "car" to "w1024dp-h600dp-land-mdpi", "large-text" to "w411dp-h891dp-port-420dpi",
    )

    fun turn(rotation: Int) = org.robolectric.Shadows.shadowOf(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        .getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)).setRotation(rotation)

    /** A phone on its side is a tall screen, turned; the car box's is wide by nature (CinePhone.isPhone). */
    fun become(size: String) {
        turn(android.view.Surface.ROTATION_0)
        RuntimeEnvironment.setQualifiers(SIZES.getValue(size))
        if (size.startsWith("side")) turn(android.view.Surface.ROTATION_90)
    }

    private fun home(tab: Int): RealScreens.() -> Activity = {
        open(HomeActivity::class.java).also { a ->
            settle(50)
            a.findViewById<com.google.android.material.tabs.TabLayout>(R.id.tabLayout).getTabAt(tab)?.select()
            settle(40)
        }
    }

    private var held: Any? = null

    /** Another provider, with a few channels, movies and series of its own. */
    fun RealScreens.others() = kotlinx.coroutines.runBlocking {
        app.prefs.setShowProviders(true)
        app.prefs.saveExtraServersWithNick(listOf(listOf(provider.address, "someone", "nothing", "Second")))
        app.db.mergedChannelDao().upsertAll(listOf("City News 24", "Harbor Sports HD", "Old Movies").mapIndexed { i, n ->
            com.iptvapp.data.local.entities.MergedChannelEntity(serverIndex = 0, streamId = 900 + i, name = n, streamIcon = if (i == 1) null else provider.logo(n), num = i + 1, serverNickname = "Second", categoryId = "c1", categoryName = "US| Mixed", isFavorite = i == 0) })
        app.db.mergedVodDao().upsertAll(listOf("Night Signal", "Paper Moons", "Low Orbit").mapIndexed { i, n ->
            com.iptvapp.data.local.entities.MergedVodEntity(serverIndex = 0, streamId = 950 + i, name = n, streamIcon = provider.picture("movie${i + 1}"), serverNickname = "Second", categoryId = "m1", categoryName = "Films", rating = "7.$i", containerExtension = "mkv", added = null, isFavorite = i == 1) })
        settle(10)
    }

    /** Live TV with a channel started from its list. */
    private fun RealScreens.live(): HomeActivity = open(HomeActivity::class.java).also { a ->
        settle(50)
        a.findViewById<com.google.android.material.tabs.TabLayout>(R.id.tabLayout).getTabAt(HomeActivity.TAB_FAVORITES)?.select()
        settle(40)
        a.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rvChannels).getChildAt(1)?.performClick()
        settle(30)
    }

    private fun page(type: Class<out Activity>, prepare: RealScreens.(Intent) -> Unit = {}): RealScreens.() -> Activity = {
        open(type, Intent(app, type).also { prepare(it) }).also { settle(40) }
    }

    private fun settings(header: Int): RealScreens.() -> Activity = {
        open(com.iptvapp.ui.settings.SettingsActivity::class.java).also { settle(20); it.findViewById<android.view.View>(header)?.performClick(); settle(20) }
    }

    val SCREENS: Map<String, RealScreens.() -> Activity> = linkedMapOf(
        "home" to home(HomeActivity.TAB_HOME),
        "more" to { open(HomeActivity::class.java).also { a -> settle(50); a.findViewById<CineNavBar>(R.id.cineNav)?.onPick?.invoke(CineNavBar.Place.MORE); settle(30) } },
        "wall" to { open(HomeActivity::class.java).also { a ->
            settle(50)
            a.findViewById<com.google.android.material.tabs.TabLayout>(R.id.tabLayout).getTabAt(HomeActivity.TAB_MOVIES)?.select()
            settle(40)
            a.window.decorView.findViewWithText("Drama")?.performClick()
            settle(40)
        } },
        "favorites" to home(HomeActivity.TAB_FAVORITES),
        "live" to home(HomeActivity.TAB_LIVE),
        "categories" to home(HomeActivity.TAB_CATEGORIES),
        "movies" to home(HomeActivity.TAB_MOVIES),
        "series" to home(HomeActivity.TAB_SERIES),
        "onnow" to home(HomeActivity.TAB_GUIDE),
        "history" to home(HomeActivity.TAB_HISTORY),
        "providers" to { others(); home(HomeActivity.TAB_PROVIDERS)().also { a -> a.findViewById<RecyclerView>(R.id.rvCategories).getChildAt(1)?.performClick(); settle(20)
            a.findViewById<RecyclerView>(R.id.rvCategories).getChildAt(0)?.performClick(); settle(30) } },
        "providermovies" to { others(); home(HomeActivity.TAB_PROVIDERS)().also { a -> a.findViewById<android.view.View>(R.id.btnProvidersModeMovies).performClick(); settle(20)
            a.findViewById<RecyclerView>(R.id.rvCategories).getChildAt(1)?.performClick(); settle(20); a.findViewById<RecyclerView>(R.id.rvCategories).getChildAt(0)?.performClick(); settle(30) } },
        "nothing" to { app.db.openHelper.writableDatabase.run { listOf("channels", "vod_streams", "series", "epg_entries", "recordings", "episode_watched", "categories").forEach { execSQL("DELETE FROM $it") } }
            open(HomeActivity::class.java).also { settle(50) } },
        "noart" to { app.db.openHelper.writableDatabase.run { execSQL("UPDATE vod_streams SET streamIcon = NULL, watchedMs = 0"); execSQL("UPDATE series SET cover = NULL"); execSQL("UPDATE channels SET streamIcon = NULL"); execSQL("DELETE FROM episode_watched") }
            provider.stop()
            open(HomeActivity::class.java).also { settle(50) } },
        "guide" to page(EpgTimelineActivity::class.java),
        "playing" to { live().also { settle(20) } },
        "dock" to { live().also { a -> a.findViewById<CineNavBar>(R.id.cineNav)?.onPick?.invoke(CineNavBar.Place.MOVIES); settle(40) } },
        "guideart" to { open(EpgTimelineActivity::class.java).also { a -> settle(50); a.window.decorView.findViewWithText("The Long Tide")?.let { (it.parent as android.view.View).performClick() }; settle(60) } },
        "guideover" to {
            com.iptvapp.ui.guide.GuidePreview.start(object : com.iptvapp.ui.guide.GuidePreview.Host {
                override fun placePreview(bounds: android.graphics.Rect?) = println("guideover: picture at $bounds")
                override val previewChannel = -1 to 102
            }.also { held = it })
            open(com.iptvapp.ui.guide.EpgTimelineOverActivity::class.java).also { settle(60) }
        },
        "sheet" to { open(HomeActivity::class.java).also { a ->
            settle(50)
            a.findViewById<com.google.android.material.tabs.TabLayout>(R.id.tabLayout).getTabAt(HomeActivity.TAB_LIVE)?.select()
            settle(40)
            a.findViewById<android.view.View>(R.id.btnCineCategories).performClick()
            shootDialog("sheet")
        } },
        "dialog" to { open(com.iptvapp.ui.settings.SettingsActivity::class.java).also { a ->
            androidx.appcompat.app.AlertDialog.Builder(a).setTitle("Delete recording?").setMessage("This removes the file from this phone.").setPositiveButton("Delete", null).setNegativeButton("Cancel", null).show()
            shootDialog("dialog")
        } },
        "guidescrolled" to { open(EpgTimelineActivity::class.java).also { a -> settle(40); a.findViewById<com.google.android.material.appbar.AppBarLayout>(R.id.cineGuideBar)?.setExpanded(false, false); settle(20) } },
        "moviepage" to page(com.iptvapp.ui.vod.VodDetailActivity::class.java) {
            it.putExtra("vod_stream_id", 500).putExtra("vod_name", "The Long Tide").putExtra("vod_cover", provider.picture("movie0")).putExtra("vod_rating", "7.4")
        },
        "othermoviepage" to page(com.iptvapp.ui.vod.MergedVodDetailActivity::class.java) {
            it.putExtra("server_index", 0).putExtra("vod_stream_id", 900).putExtra("vod_name", "Night Signal").putExtra("vod_cover", provider.picture("movie1"))
                .putExtra("vod_rating", "7.1").putExtra("server_nickname", "Second")
        },
        "seriespage" to page(com.iptvapp.ui.series.SeriesDetailActivity::class.java) {
            it.putExtra("series_id", 700).putExtra("series_name", "Harbor Lights").putExtra("series_cover", provider.picture("series0"))
        },
        "recordings" to page(com.iptvapp.ui.recordings.RecordingSchedulerActivity::class.java),
        "seriesrecording" to page(com.iptvapp.ui.recordings.SeriesRecordingActivity::class.java),
        "search" to { open(com.iptvapp.ui.search.SearchActivity::class.java, Intent(app, com.iptvapp.ui.search.SearchActivity::class.java)
            .putExtra(com.iptvapp.ui.search.SearchActivity.EXTRA_QUERY, "long")).also { settle(50) } },
        "searchempty" to page(com.iptvapp.ui.search.SearchActivity::class.java),
        "moviechannels" to page(com.iptvapp.ui.moviechannels.MovieChannelsActivity::class.java),
        "moviechannelguide" to page(com.iptvapp.ui.moviechannels.MovieChannelGuideActivity::class.java),
        "mychannels" to page(com.iptvapp.ui.moviechannels.CustomChannelsActivity::class.java),
        "mychanneleditor" to page(com.iptvapp.ui.moviechannels.CustomChannelEditorActivity::class.java),
        "smartchanneleditor" to page(com.iptvapp.ui.moviechannels.SmartChannelEditorActivity::class.java),
        "moviechannelprefs" to page(com.iptvapp.ui.moviechannels.MovieChannelPrefsActivity::class.java),
        "sports" to page(com.iptvapp.ui.guide.SportsActivity::class.java),
        "concierge" to page(com.iptvapp.ui.concierge.ConciergeActivity::class.java),
        "settings" to page(com.iptvapp.ui.settings.SettingsActivity::class.java),
        "settingsplayback" to settings(R.id.headerPlayback),
        "personalize" to page(com.iptvapp.ui.home.HomeCustomizeActivity::class.java),
        "look" to page(com.iptvapp.ui.home.HomeCustomizeActivity::class.java) { it.putExtra(com.iptvapp.ui.home.HomeCustomizeActivity.EXTRA_INITIAL_TAB, 1) },
        "stats" to page(com.iptvapp.ui.stats.WatchStatsActivity::class.java),
        "remote" to page(com.iptvapp.ui.remote.RemoteActivity::class.java),
        "smartchannels" to page(com.iptvapp.ui.smart.SmartChannelManageActivity::class.java),
        "guidehealth" to page(com.iptvapp.ui.epg.EpgHealthActivity::class.java),
        "screensaversettings" to page(com.iptvapp.ui.screensaver.ScreensaverSettingsActivity::class.java),
        "help" to page(com.iptvapp.ui.support.FamilySupportActivity::class.java),
        "devices" to page(com.iptvapp.ui.support.DeviceCenterActivity::class.java),
        "fix" to page(com.iptvapp.ui.support.FixMyMktvActivity::class.java),
        "transfer" to page(com.iptvapp.ui.setup.EasyTransferActivity::class.java),
        "easy" to {
            com.iptvapp.data.easy.EasyMode.setOn(app, true)
            open(com.iptvapp.ui.easy.EasyHomeActivity::class.java).also { settle(40); com.iptvapp.data.easy.EasyMode.setOn(app, false) }
        },
        "multiview" to page(com.iptvapp.ui.mosaic.MosaicActivity::class.java) { it.putExtra(com.iptvapp.ui.mosaic.MosaicActivity.EXTRA_STANDARD_LAYOUT, true) },
        "login" to { kotlinx.coroutines.runBlocking { app.prefs.clearCredentials() }; page(com.iptvapp.ui.login.LoginActivity::class.java)() },
        "homerow" to page(com.iptvapp.ui.home.HomeCollectionActivity::class.java) { it.putExtra(com.iptvapp.ui.home.HomeCollectionActivity.EXTRA_SECTION, com.iptvapp.data.home.HomeLayout.Builtin.TOP_FAVORITES.id) },
        "fixchannel" to page(com.iptvapp.ui.epg.EpgFixChannelActivity::class.java) { it.putExtra("stream_id", 103).putExtra("name", "Kitchen TV").putExtra("epg_id", "epg3").putExtra("provider", "Primary") },
        "player" to { open(com.iptvapp.ui.player.PlayerActivity::class.java, Intent(app, com.iptvapp.ui.player.PlayerActivity::class.java)
            .putExtra("stream_url", provider.address + "/live/none").putExtra("stream_title", "Discovery North").putExtra("stream_id", 102)).also { a ->
            settle(10)
            press(a, android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        } },
    )
}

private fun android.view.View.findViewWithText(text: String): android.view.View? {
    if (this is android.widget.TextView && this.text.toString() == text && isShown) return this
    if (this is android.view.ViewGroup) for (i in 0 until childCount) getChildAt(i).findViewWithText(text)?.let { return it }
    return null
}
