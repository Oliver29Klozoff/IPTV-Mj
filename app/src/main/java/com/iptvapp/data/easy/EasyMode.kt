package com.iptvapp.data.easy

import android.content.Context
import android.content.Intent
import com.iptvapp.data.home.TvSidebar
import com.iptvapp.ui.home.HomeActivity
import com.iptvapp.util.isLargeScreenDevice

/**
 * Easy Mode: a simpler MKTV for first-time and nontechnical viewers. One home screen of large
 * buttons (Live TV, Movies, Series, Favorites, Continue Watching, Get Help) opens MKTV's own
 * screens, and the player hides its advanced buttons.
 *
 * Only how MKTV is presented changes. It is a switch on this device, off unless someone turns it
 * on (first-time setup or Settings), and turning it off brings Full MKTV back exactly as it was:
 * no favorites, providers, logins, history, layouts or settings are written or removed. It is not
 * part of Easy Transfer or Setup Profiles (it lives outside the settings they copy).
 */
object EasyMode {
    private const val PREFS = "easy_mode"
    private const val KEY_ON = "on"

    fun isOn(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, false)

    fun setOn(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).apply()
    }

    /** The Easy home's buttons, in order. */
    enum class Tile(val id: String, val label: String, val hint: String) {
        LIVE("live", "Live TV", "Channels playing now"),
        MOVIES("movies", "Movies", "Films to watch any time"),
        SERIES("series", "Series", "TV shows, episode by episode"),
        FAVORITES("favorites", "Favorites", "The channels you starred"),
        CONTINUE("continue", "Continue Watching", "Pick up where you left off"),
        HELP("help", "Get Help", "Check MKTV or ask someone you trust");

        companion object {
            fun of(id: String?): Tile? = entries.firstOrNull { it.id == id }
        }
    }

    /**
     * The tiles to show. Movies and Series follow Settings' "Show Movies tab" / "Show Series tab",
     * the same switches that hide them in Full MKTV, so Easy Mode never brings back what was hidden.
     * Continue Watching follows "Show Watching tab" (pass true on TV, which has no such tab).
     * On a TV, a button whose sidebar section is hidden ([hiddenTvSections]: Customize Sidebar's
     * hidden entries, and "home" when Customize Home hides the Home tab) is left out too, since the
     * TV home would open something else in its place.
     */
    fun tiles(
        showMovies: Boolean,
        showSeries: Boolean,
        showWatching: Boolean = true,
        tv: Boolean = false,
        hiddenTvSections: Set<String> = emptySet(),
    ): List<Tile> = Tile.entries.filter {
        val shown = when (it) {
            Tile.MOVIES -> showMovies
            Tile.SERIES -> showSeries
            Tile.CONTINUE -> showWatching
            else -> true
        }
        shown && !(tv && (destination(it, tv = true) as? Destination.TvSection)?.sectionId in hiddenTvSections)
    }

    /** Where a tile goes: a phone-layout Home tab, a TV sidebar section, or the help choices. */
    sealed class Destination {
        data class PhoneTab(val tab: Int) : Destination()
        data class TvSection(val sectionId: String) : Destination()
        object Help : Destination()
    }

    fun destination(tile: Tile, tv: Boolean): Destination = when (tile) {
        Tile.HELP -> Destination.Help
        Tile.LIVE -> if (tv) Destination.TvSection(TvSidebar.Entry.LIVE.id) else Destination.PhoneTab(HomeActivity.TAB_LIVE)
        Tile.MOVIES -> if (tv) Destination.TvSection(TvSidebar.Entry.MOVIES.id) else Destination.PhoneTab(HomeActivity.TAB_MOVIES)
        Tile.SERIES -> if (tv) Destination.TvSection(TvSidebar.Entry.SERIES.id) else Destination.PhoneTab(HomeActivity.TAB_SERIES)
        Tile.FAVORITES -> if (tv) Destination.TvSection(TvSidebar.Entry.FAVORITES.id) else Destination.PhoneTab(HomeActivity.TAB_FAVORITES)
        // The TV home's first rows are Continue Watching and Recently Watched; phones have the Watching tab.
        Tile.CONTINUE -> if (tv) Destination.TvSection(TvSidebar.Entry.HOME.id) else Destination.PhoneTab(HomeActivity.TAB_HISTORY)
    }

    /** Extras the home screens read when an Easy tile opens them. */
    const val EXTRA_PHONE_TAB = "easy_phone_tab"
    const val EXTRA_TV_SECTION = "easy_tv_section"

    /** The screen MKTV opens on: the Easy home while Easy Mode is on, otherwise the usual home. */
    fun homeIntent(context: Context): Intent {
        val cls = when {
            isOn(context) -> com.iptvapp.ui.easy.EasyHomeActivity::class.java
            context.isLargeScreenDevice() -> com.iptvapp.ui.home.TvHomeActivity::class.java
            else -> HomeActivity::class.java
        }
        return Intent(context, cls)
    }
}
