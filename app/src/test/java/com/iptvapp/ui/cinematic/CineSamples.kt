package com.iptvapp.ui.cinematic

import com.iptvapp.data.home.HomeCard
import com.iptvapp.data.home.HomeRow
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.local.entities.SeriesEntity
import com.iptvapp.data.local.entities.VodEntity
import com.iptvapp.data.search.SearchHit

/** Made-up titles and channels for the Cinematic tests and pictures. None of this ships. */
object CineSamples {
    fun channel(id: Int, name: String, now: String?, progress: Int? = 40, icon: String? = null) = HomeCard(
        SearchHit.Channel(ChannelEntity(id, name, icon, "1", "epg$id", 0, num = id), null, null), line = now, airProgress = progress)

    fun movie(id: Int, name: String, progress: Int? = null, leftMs: Long? = null, poster: String? = null) = HomeCard(
        SearchHit.Movie(VodEntity(id, name, poster, "1", "7.4", "mkv", null), null, null), progress = progress, remainingMs = leftMs)

    fun seriesHit(id: Int, name: String, cover: String? = null) =
        SearchHit.Series(SeriesEntity(id, name, cover, null, null, null, "1"), null, null)

    fun series(id: Int, name: String, cover: String? = null) = HomeCard(seriesHit(id, name, cover))

    fun episode(id: Int, name: String, season: Int, episode: Int, progress: Int, leftMs: Long, cover: String? = null) = HomeCard(
        SearchHit.Episode(seriesHit(id, name, cover), season, episode, ""), line = "S${season}E$episode", progress = progress, remainingMs = leftMs)

    fun row(kind: HomeRow.Kind, vararg cards: HomeCard) = HomeRow(kind, cards.toList())

    /** [art]: a picture for a title, by name (null: none, so the words show). */
    fun home(art: (String) -> String? = { null }): List<HomeRow> = listOf(
        row(HomeRow.Kind.CONTINUE,
            episode(1, "Harbor Lights", 2, 4, 38, 26 * 60_000L, art("Harbor Lights")),
            movie(2, "The Long Tide", 61, 47 * 60_000L, art("The Long Tide")),
            movie(3, "Night Signal", 12, 101 * 60_000L, art("Night Signal"))),
        row(HomeRow.Kind.FAVORITES,
            channel(11, "City News 24", "Morning Report", 62),
            channel(12, "Sports One", "Cup Night: Semifinal", 35),
            channel(13, "Discovery North", "Rivers of Ice", 80),
            channel(14, "Kitchen TV", "Sunday Table", 15),
            channel(15, "Movie Classics", null, null)),
        row(HomeRow.Kind.RECOMMENDED,
            movie(21, "Paper Moons", poster = art("Paper Moons")), movie(22, "Copper Canyon", poster = art("Copper Canyon")),
            series(23, "Field Notes", art("Field Notes")), movie(24, "Low Orbit", poster = art("Low Orbit")),
            movie(25, "The Quiet Mile"), series(26, "Glasshouse", art("Glasshouse")), movie(27, "Saltwater", poster = art("Saltwater")),
            movie(28, "Second Winter", poster = art("Second Winter"))),
        HomeRow(null, emptyList(), id = "customize", customize = true),
    )
}
