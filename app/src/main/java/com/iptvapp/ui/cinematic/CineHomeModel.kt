package com.iptvapp.ui.cinematic

import com.iptvapp.data.home.HomeCard
import com.iptvapp.data.home.HomeLayout
import com.iptvapp.data.home.HomeRow
import com.iptvapp.data.home.TvSidebar
import com.iptvapp.data.search.SearchHit

/**
 * What the Cinematic Home shows, from the same rows Classic's Home gets (SmartHome): so hidden
 * rows, Smart Rows, Top Favorites and a Kids profile's limits already apply. Plain data, so the
 * choices can be tested.
 */
object CineHomeModel {

    /** [HeroKind.FEATURED]: a title from Movies or Series, not started yet. */
    enum class HeroKind { RESUME, LIVE, GUIDE, FEATURED }

    /**
     * The top of Home. [card] is what OK opens: the title to carry on with, or a favorite channel
     * when there is none. With neither, the Guide.
     */
    data class Hero(
        val kind: HeroKind,
        val title: String = "",
        /** "S2 E4" for an episode; the program on now for a channel. */
        val detail: String = "",
        val remainingMs: Long? = null,
        val progress: Int? = null,
        val card: HomeCard? = null,
        /** On Movies and Series: its page beside Play or Resume, instead of the TV Guide. */
        val browse: Boolean = false,
    )

    /** [live]: the favorites row, drawn as wide live cards. */
    data class Row(val row: HomeRow, val live: Boolean = false)

    data class Home(val hero: Hero, val rows: List<Row>)

    fun build(rows: List<HomeRow>): Home {
        val continueRow = rows.firstOrNull { it.id == HomeLayout.Builtin.CONTINUE.id }
        val favorites = rows.firstOrNull { it.id == HomeLayout.Builtin.FAVORITES.id && it.cards.isNotEmpty() }
            ?: rows.firstOrNull { it.id == HomeLayout.Builtin.TOP_FAVORITES.id && it.cards.isNotEmpty() }
        val resume = continueRow?.cards?.firstOrNull { it.progress != null && (it.hit is SearchHit.Movie || it.hit is SearchHit.Episode) }
        val channel = favorites?.cards?.firstOrNull { it.hit is SearchHit.Channel && !it.line.isNullOrBlank() }
            ?: favorites?.cards?.firstOrNull { it.hit is SearchHit.Channel }
        val hero = when {
            resume != null -> Hero(HeroKind.RESUME, titleOf(resume), (resume.hit as? SearchHit.Episode)?.let { "S${it.season} E${it.episode}" }.orEmpty(),
                resume.remainingMs, resume.progress, resume)
            channel != null -> Hero(HeroKind.LIVE, titleOf(channel), channel.line.orEmpty(), progress = channel.airProgress, card = channel)
            else -> Hero(HeroKind.GUIDE)
        }
        val out = ArrayList<Row>()
        if (favorites != null) out += Row(favorites, live = true)
        for (r in rows) {
            if (r === favorites) continue
            // What the top already offers isn't repeated under it.
            val shown = if (r === continueRow && resume != null) r.copy(cards = r.cards - resume) else r
            if (shown.cards.isEmpty() && shown.emptyText == null && !shown.customize) continue
            if (r === continueRow && resume != null && shown.cards.isEmpty()) continue
            out += Row(shown)
        }
        return Home(hero, out)
    }

    /** What Movies or Series leads with: the one to carry on with, else the newest that has a picture. */
    fun featured(rows: List<HomeRow>, picture: (HomeCard) -> Boolean): Hero? {
        val resume = rows.firstOrNull { it.id == HomeLayout.Builtin.CONTINUE.id }?.cards?.firstOrNull { it.progress != null }
        if (resume != null) return Hero(HeroKind.RESUME, titleOf(resume), (resume.hit as? SearchHit.Episode)?.let { "S${it.season} E${it.episode}" }.orEmpty(),
            resume.remainingMs, resume.progress, resume, browse = true)
        val card = rows.asSequence().flatMap { it.cards }.let { all -> all.firstOrNull(picture) ?: all.firstOrNull() } ?: return null
        return Hero(HeroKind.FEATURED, titleOf(card), card = card, browse = true)
    }

    fun titleOf(card: HomeCard): String = (card.hit as? SearchHit.Episode)?.series?.title ?: card.hit.title

    /**
     * What a card is, whatever else changed about it: watching something changes its row in the
     * database, and its card has to stay the same card or the remote loses its place.
     */
    fun keyOf(card: HomeCard): String = when (val h = card.hit) {
        is SearchHit.Channel -> "c" + channel(h.channel?.streamId, h.merged?.serverIndex, h.merged?.streamId)
        is SearchHit.Program -> "p" + channel(h.channel?.streamId, h.merged?.serverIndex, h.merged?.streamId) +
            if (h.kind == SearchHit.Kind.ON_NOW) "" else "@${h.startMs}"
        is SearchHit.Movie -> "m" + channel(h.vod?.streamId, h.merged?.serverIndex, h.merged?.streamId)
        is SearchHit.Series -> "s" + channel(h.series?.seriesId, h.merged?.serverIndex, h.merged?.seriesId)
        is SearchHit.Episode -> "e" + channel(h.series.series?.seriesId, h.series.merged?.serverIndex, h.series.merged?.seriesId)
        is SearchHit.Recording -> "r${h.recording.id}"
        is SearchHit.MovieChannelHit -> "mc${h.channel.key}@${h.startMs}"
    }

    private fun channel(main: Int?, server: Int?, id: Int?) = if (main != null) "-1:$main" else "$server:$id"

    /** "1 h 12 min left", rounded up so it never says 0. */
    fun remaining(ms: Long): String {
        val minutes = ((ms + 59_999L) / 60_000L).coerceAtLeast(1L)
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h == 0L -> "$m min left"
            m == 0L -> "$h h left"
            else -> "$h h $m min left"
        }
    }

    /** The bar along the top, in this order; anything else shown in the sidebar goes under More. */
    private val BAR = listOf(
        TvSidebar.Entry.HOME, TvSidebar.Entry.LIVE, TvSidebar.Entry.GUIDE, TvSidebar.Entry.MOVIES,
        TvSidebar.Entry.SERIES, TvSidebar.Entry.RECORDINGS, TvSidebar.Entry.SEARCH,
    )

    data class NavItem(val id: String, val label: String)

    /** [shown]: the sidebar entries showing now, in the sidebar's order (Customize Sidebar decides). */
    fun bar(shown: List<String>): Pair<List<NavItem>, List<NavItem>> {
        val bar = BAR.filter { it.id in shown }.map { NavItem(it.id, if (it == TvSidebar.Entry.LIVE) "Live TV" else it.label) }
        val more = shown.filter { id -> bar.none { it.id == id } }.mapNotNull { id -> TvSidebar.Entry.of(id)?.let { NavItem(id, it.label) } }
        return bar to more
    }
}
