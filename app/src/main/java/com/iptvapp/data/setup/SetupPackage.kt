package com.iptvapp.data.setup

import org.json.JSONObject

/**
 * Easy Transfer & Setup Profiles (v8.54): what one MKTV setup holds. It never holds a provider
 * login, a link, a key or token, a pairing or support secret, recordings or photos. Settings travel
 * only by the typed list in [SetupSettings]; everything provider-dependent travels as ids plus the
 * names needed to find the same thing on another provider.
 */
enum class SetupSection(val id: String, val title: String, val blurb: String, val personalOnly: Boolean = false) {
    APPEARANCE("appearance", "Look & theme", "Theme, accent colour and card size"),
    ACCESSIBILITY("accessibility", "Text size & accessibility", "High-Visibility mode, text size, focus and on-screen time"),
    HOME("home", "Home screen & menus", "Home layouts, viewing style, sidebar, rows and tabs"),
    FAVORITES("favorites", "Favorites & folders", "Favorite channels, movies, series and categories, with their folders and order"),
    NUMBERS("numbers", "Channel numbers", "The channel numbers you set yourself"),
    MY_CHANNELS("my_channels", "My Channels & Smart Channels", "Your own Movie Channels and Smart Channel rules (not today's schedules)"),
    MOVIE_PREFS("movie_prefs", "Movie Channel preferences", "Years, rating and decade channels for Movie Channels"),
    GUIDE("guide", "Guide & channel list", "Guide refresh, channel order and numbering, sports and duplicates"),
    PLAYBACK("playback", "Audio, subtitles & playback", "Languages, subtitle style and player options"),
    SCREENSAVER("screensaver", "Screensaver", "Screensaver look and timing (never your photos)"),
    PROGRESS(
        "progress", "Watch progress", "Where you stopped in movies and series, for Continue Watching (your own devices only)",
        personalOnly = true,
    );

    companion object {
        fun of(id: String?): SetupSection? = entries.firstOrNull { it.id == id }
    }
}

/** A copy of one person's own MKTV ([PERSONAL]) or a reusable template for anyone ([TEMPLATE]). */
enum class SetupKind(val id: String) {
    PERSONAL("personal"), TEMPLATE("template");

    companion object {
        fun of(id: String?): SetupKind? = entries.firstOrNull { it.id == id }
    }
}

/** What a favorite is. Categories are the main provider's live categories. */
enum class FavKind(val id: String) {
    CHANNEL("ch"), MOVIE("vod"), SERIES("ser"), CATEGORY("cat");

    companion object {
        fun of(id: String?): FavKind? = entries.firstOrNull { it.id == id }
    }
}

/**
 * One favorite. [provider] is a provider tag ([SetupTags]); empty in a template, which is matched
 * by [name] only. [id] is the item's id on that provider. [folder] is a folder name, never an id.
 */
data class FavItem(
    val kind: FavKind,
    val provider: String,
    val id: String,
    val name: String,
    val folder: String? = null,
    val order: Int? = null,
    /**
     * A main-provider channel kept in the combined (all providers) channel list rather than the
     * main list: the same id can be in both, so it goes back to the list it came from.
     */
    val combined: Boolean = false,
)

/** A channel number the person set themselves, on the main provider's channel [id]. */
data class NumberItem(val provider: String, val id: Int, val name: String, val number: Int)

/** Watch progress: a movie, a series or one episode ([season]/[episode] of series [id]). */
enum class ProgressKind(val id: String) {
    MOVIE("vod"), SERIES("ser"), EPISODE("ep");

    companion object {
        fun of(id: String?): ProgressKind? = entries.firstOrNull { it.id == id }
    }
}

data class ProgressItem(
    val kind: ProgressKind,
    val provider: String,
    val id: Int,
    val name: String,
    val watchedMs: Long,
    val durationMs: Long,
    val season: Int = 0,
    val episode: Int = 0,
    val watchedAt: Long = 0L,
    /** Which viewing or choice this is (WatchCodec), so a copy never undoes a newer one. Null from before v8.61. */
    val mark: String? = null,
)

/**
 * A setup. [settings] holds only keys [SetupSettings] knows, with values it accepted. [myChannels]
 * are CustomChannel JSON (checked again by CustomChannel.fromJson where it lands); [pickNames] and
 * [categoryNames] are their titles and category names, for another provider. [tagKey] says how
 * provider tags were made: [SetupTags.FILE] (a file), [SetupTags.PAIR] (the pairing of the device
 * it came from) or empty (a template: none).
 */
data class SetupPackage(
    val id: String,
    val kind: SetupKind,
    val name: String,
    val createdAtMs: Long,
    val sourceName: String,
    val sourceTv: Boolean,
    val appVersion: Int,
    val sections: Set<SetupSection>,
    val tagKey: String = "",
    /** Provider tags by the source's slot (-1 = main provider); empty in a template. */
    val providers: Map<Int, String> = emptyMap(),
    val settings: Map<String, Any> = emptyMap(),
    val favorites: List<FavItem> = emptyList(),
    val folders: List<String> = emptyList(),
    val numbers: List<NumberItem> = emptyList(),
    val myChannels: List<JSONObject> = emptyList(),
    val pickNames: Map<String, String> = emptyMap(),
    val categoryNames: Map<String, String> = emptyMap(),
    val moviePrefs: JSONObject? = null,
    val decadeChannels: Set<Int> = emptySet(),
    val progress: List<ProgressItem> = emptyList(),
    /** Items the file had that weren't valid and were left out when it was read. */
    val droppedOnRead: Int = 0,
) {
    override fun toString() = "SetupPackage($id, ${kind.id}, ${sections.map { it.id }})"

    /** How much each section carries, for lists and previews. */
    fun count(section: SetupSection): Int = when (section) {
        SetupSection.FAVORITES -> favorites.size
        SetupSection.NUMBERS -> numbers.size
        SetupSection.MY_CHANNELS -> myChannels.size
        SetupSection.MOVIE_PREFS -> (if (moviePrefs != null) 1 else 0) + decadeChannels.size
        SetupSection.PROGRESS -> progress.size
        else -> settings.keys.count { SetupSettings.byKey[it]?.section == section }
    }
}

/** Why a setup was refused (shown to the person). */
class SetupRejected(val reason: String) : Exception(reason)
