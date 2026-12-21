package com.iptvapp.data.easy

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.home.TvSidebar
import com.iptvapp.data.setup.SetupSettings
import com.iptvapp.ui.easy.EasyHomeActivity
import com.iptvapp.ui.easy.EasyPlayerControls
import com.iptvapp.ui.home.HomeActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Easy Mode's switch, its buttons and where they go; pure rules, no screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class EasyModeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @After fun tearDown() = EasyMode.setOn(context, false)

    @Test fun offForEveryoneUntilChosen() {
        // Existing users keep Full MKTV: nothing turns it on but the setup button or Settings.
        assertFalse(EasyMode.isOn(context))
        assertEquals(HomeActivity::class.java.name, EasyMode.homeIntent(context).component?.className)
    }

    @Test fun theSwitchIsKeptAndPicksTheHomeScreen() {
        EasyMode.setOn(context, true)
        assertTrue(EasyMode.isOn(context))
        assertEquals(EasyHomeActivity::class.java.name, EasyMode.homeIntent(context).component?.className)
        // Kept across a restart: read back from storage, not memory.
        assertTrue(context.getSharedPreferences("easy_mode", Context.MODE_PRIVATE).getBoolean("on", false))
        EasyMode.setOn(context, false)
        assertEquals(HomeActivity::class.java.name, EasyMode.homeIntent(context).component?.className)
    }

    @Test fun theSixButtonsInOrder() {
        assertEquals(
            listOf("live", "movies", "series", "favorites", "continue", "help"),
            EasyMode.tiles(showMovies = true, showSeries = true).map { it.id },
        )
    }

    @Test fun moviesAndSeriesFollowTheirShowSwitches() {
        val tiles = EasyMode.tiles(showMovies = false, showSeries = false).map { it.id }
        assertEquals(listOf("live", "favorites", "continue", "help"), tiles)
        assertEquals(listOf("live", "series", "favorites", "continue", "help"), EasyMode.tiles(showMovies = false, showSeries = true).map { it.id })
        // "Show Watching tab" off hides Continue Watching too.
        assertEquals(listOf("live", "movies", "series", "favorites", "help"), EasyMode.tiles(showMovies = true, showSeries = true, showWatching = false).map { it.id })
    }

    @Test fun aTvLeavesOutSectionsItsSidebarHides() {
        val hidden = setOf(TvSidebar.Entry.HOME.id, TvSidebar.Entry.MOVIES.id)
        assertEquals(listOf("live", "series", "favorites", "help"), EasyMode.tiles(true, true, true, tv = true, hiddenTvSections = hidden).map { it.id })
        // The phone layout has no sidebar: the same set changes nothing there.
        assertEquals(6, EasyMode.tiles(true, true, true, tv = false, hiddenTvSections = hidden).size)
    }

    @Test fun phoneButtonsOpenTheirTabs() {
        assertEquals(EasyMode.Destination.PhoneTab(HomeActivity.TAB_LIVE), EasyMode.destination(EasyMode.Tile.LIVE, tv = false))
        assertEquals(EasyMode.Destination.PhoneTab(HomeActivity.TAB_MOVIES), EasyMode.destination(EasyMode.Tile.MOVIES, tv = false))
        assertEquals(EasyMode.Destination.PhoneTab(HomeActivity.TAB_SERIES), EasyMode.destination(EasyMode.Tile.SERIES, tv = false))
        assertEquals(EasyMode.Destination.PhoneTab(HomeActivity.TAB_FAVORITES), EasyMode.destination(EasyMode.Tile.FAVORITES, tv = false))
        assertEquals(EasyMode.Destination.PhoneTab(HomeActivity.TAB_HISTORY), EasyMode.destination(EasyMode.Tile.CONTINUE, tv = false))
        assertEquals(EasyMode.Destination.Help, EasyMode.destination(EasyMode.Tile.HELP, tv = false))
    }

    @Test fun tvButtonsOpenTheirSidebarSections() {
        assertEquals(EasyMode.Destination.TvSection(TvSidebar.Entry.LIVE.id), EasyMode.destination(EasyMode.Tile.LIVE, tv = true))
        assertEquals(EasyMode.Destination.TvSection(TvSidebar.Entry.MOVIES.id), EasyMode.destination(EasyMode.Tile.MOVIES, tv = true))
        assertEquals(EasyMode.Destination.TvSection(TvSidebar.Entry.SERIES.id), EasyMode.destination(EasyMode.Tile.SERIES, tv = true))
        assertEquals(EasyMode.Destination.TvSection(TvSidebar.Entry.FAVORITES.id), EasyMode.destination(EasyMode.Tile.FAVORITES, tv = true))
        assertEquals(EasyMode.Destination.TvSection(TvSidebar.Entry.HOME.id), EasyMode.destination(EasyMode.Tile.CONTINUE, tv = true))
        assertEquals(EasyMode.Destination.Help, EasyMode.destination(EasyMode.Tile.HELP, tv = true))
    }

    @Test fun easyTransferAndSetupProfilesNeverCarryIt() {
        // A device-local presentation switch: not one of the settings a setup copies or a profile applies.
        assertTrue(SetupSettings.all.none { it.key.contains("easy", ignoreCase = true) })
    }

    @Test fun thePlayerKeepsItsEverydayButtons() {
        val kept = listOf(
            com.iptvapp.R.id.btnPlayPause, com.iptvapp.R.id.btnBack, com.iptvapp.R.id.btnGuide, com.iptvapp.R.id.btnTracks,
            com.iptvapp.R.id.btnCast, com.iptvapp.R.id.btnSend, com.iptvapp.R.id.btnStartOver, com.iptvapp.R.id.btnUnlock,
        )
        assertTrue(kept.none { it in EasyPlayerControls.ADVANCED })
    }
}
