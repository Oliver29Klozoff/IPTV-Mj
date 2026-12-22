package com.iptvapp.ui.cinematic

import com.iptvapp.data.home.HomeRow
import com.iptvapp.data.home.TvSidebar
import com.iptvapp.data.theme.AppBaseTheme
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.ui.cinematic.CineHomeModel.HeroKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CineHomeModelTest {

    @Test
    fun `the newest thing being watched is on top, and isn't repeated under it`() {
        val home = CineHomeModel.build(CineSamples.home())
        assertEquals(HeroKind.RESUME, home.hero.kind)
        assertEquals("Harbor Lights", home.hero.title)
        assertEquals("S2 E4", home.hero.detail)
        assertEquals(38, home.hero.progress)
        val more = home.rows.first { it.row.id == "continue" }
        assertEquals(listOf("The Long Tide", "Night Signal"), more.row.cards.map(CineHomeModel::titleOf))
    }

    @Test
    fun `favorite channels come straight after the top, wherever the layout has them`() {
        val home = CineHomeModel.build(CineSamples.home())
        assertEquals("favorites", home.rows[0].row.id)
        assertTrue(home.rows[0].live)
        assertEquals(listOf("favorites", "continue", "recommended", "customize"), home.rows.map { it.row.id })
        assertEquals(1, home.rows.count { it.live })
    }

    @Test
    fun `with nothing to resume, a favorite with something on, then the guide`() {
        val live = CineHomeModel.build(listOf(CineSamples.row(HomeRow.Kind.FAVORITES,
            CineSamples.channel(1, "Quiet One", null), CineSamples.channel(2, "Sports One", "Cup Night"))))
        assertEquals(HeroKind.LIVE, live.hero.kind)
        assertEquals("Sports One", live.hero.title)
        assertEquals("Cup Night", live.hero.detail)
        val none = CineHomeModel.build(emptyList())
        assertEquals(HeroKind.GUIDE, none.hero.kind)
        assertNull(none.hero.card)
        assertTrue(none.rows.isEmpty())
    }

    @Test
    fun `a Continue Watching row hidden in Customize Home isn't brought back by the top`() {
        // SmartHome leaves hidden rows out, so there is nothing to resume from here.
        val home = CineHomeModel.build(CineSamples.home().filter { it.id != "continue" })
        assertEquals(HeroKind.LIVE, home.hero.kind)
        assertFalse(home.rows.any { it.row.id == "continue" })
    }

    @Test
    fun `the row leaves when the top took its only title, and empty rows are skipped unless kept`() {
        val rows = listOf(CineSamples.row(HomeRow.Kind.CONTINUE, CineSamples.movie(1, "One", 50, 60_000L)),
            CineSamples.row(HomeRow.Kind.RECENT), HomeRow(HomeRow.Kind.RECORDINGS, emptyList(), emptyText = "Your recordings will appear here."))
        val home = CineHomeModel.build(rows)
        assertEquals("One", home.hero.title)
        assertEquals("", home.hero.detail)
        assertEquals(listOf("recordings"), home.rows.map { it.row.id })
    }

    @Test
    fun `time left`() {
        assertEquals("1 min left", CineHomeModel.remaining(4_000))
        assertEquals("26 min left", CineHomeModel.remaining(26 * 60_000L))
        assertEquals("1 h left", CineHomeModel.remaining(60 * 60_000L))
        assertEquals("1 h 12 min left", CineHomeModel.remaining(71 * 60_000L + 1))
    }

    @Test
    fun `every sidebar entry is in the bar or under More, and hidden ones in neither`() {
        val all = TvSidebar.Entry.entries.map { it.id }
        val (bar, more) = CineHomeModel.bar(all)
        assertEquals(listOf("Home", "Live TV", "Guide", "Movies", "Series", "Recordings", "Search"), bar.map { it.label })
        assertEquals(all.toSet(), (bar + more).map { it.id }.toSet())
        val (bar2, more2) = CineHomeModel.bar(all - "movies" - "sports")
        assertFalse((bar2 + more2).any { it.id == "movies" || it.id == "sports" })
    }

    @Test
    fun `graphite belongs to Cinematic, and Classic's look never changes`() {
        assertEquals(AppBaseTheme.OLED_BLACK, AppBaseTheme.shown(null, InterfaceMode.CLASSIC))
        assertEquals(AppBaseTheme.GRAPHITE, AppBaseTheme.shown(null, InterfaceMode.CINEMATIC))
        // A theme someone chose stays in both.
        for (mode in InterfaceMode.entries) assertEquals(AppBaseTheme.MIDNIGHT_NAVY, AppBaseTheme.shown("midnight_navy", mode))
        // Graphite chosen in Cinematic, then back to Classic.
        assertEquals(AppBaseTheme.OLED_BLACK, AppBaseTheme.shown("graphite", InterfaceMode.CLASSIC))
        assertEquals(listOf(AppBaseTheme.OLED_BLACK, AppBaseTheme.MIDNIGHT_NAVY, AppBaseTheme.CHARCOAL_DARK), AppBaseTheme.offered(InterfaceMode.CLASSIC))
        assertEquals(AppBaseTheme.entries.toSet(), AppBaseTheme.offered(InterfaceMode.CINEMATIC).toSet())
        assertEquals(InterfaceMode.CLASSIC, InterfaceMode.fromId(null))
        assertEquals(InterfaceMode.CLASSIC, InterfaceMode.fromId("something else"))
    }
}
