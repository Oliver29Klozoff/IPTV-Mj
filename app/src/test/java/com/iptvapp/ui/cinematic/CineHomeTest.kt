package com.iptvapp.ui.cinematic

import android.app.Application
import android.view.KeyEvent
import android.view.View
import com.iptvapp.R
import com.iptvapp.data.home.HomeRow
import com.iptvapp.testing.ScreenRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class CineHomeTest {

    @get:Rule val screens = ScreenRule()

    private fun open(rows: List<HomeRow> = CineSamples.home()) = CineStage(screens).apply { show(rows) }

    @Test
    fun `Resume has the remote, and one OK carries on with that title`() {
        val s = open()
        assertEquals(R.id.btnCineMain, s.focused?.id)
        assertEquals("Resume, Harbor Lights, S2 E4  ·  26 min left", s.focusedWords)
        s.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(listOf("resume Harbor Lights"), s.asked.filter { it != "backdrop" })
        s.home.resumeReady()
        assertEquals("Resume", (s.focused as android.widget.TextView).text.toString())
    }

    @Test
    fun `Down from Resume is the favorites, and Up comes back`() {
        val s = open()
        s.press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Morning Report, City News 24", s.focusedWords)
        s.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Cup Night: Semifinal, Sports One", s.focusedWords)
        s.press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(R.id.btnCineMain, s.focused?.id)
        s.press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("Home, open", s.focusedWords)
        s.press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(R.id.btnCineMain, s.focused?.id)
    }

    @Test
    fun `every row is reached by Down alone, and Down stops at the last`() {
        val s = open()
        val seen = (0 until 8).map { s.press(KeyEvent.KEYCODE_DPAD_DOWN); s.focusedWords.orEmpty() }
        assertTrue(seen.toString(), seen[1].startsWith("The Long Tide"))
        assertTrue(seen.toString(), seen[2].startsWith("Paper Moons"))
        assertEquals("Customize Home", seen[3])
        assertEquals("Customize Home", seen.last())
        s.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("customize", s.asked.last())
    }

    @Test
    fun `the ends of a row stop there`() {
        val s = open()
        s.press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(true, s.press(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals("Morning Report, City News 24", s.focusedWords)
        repeat(9) { s.press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertEquals("No program information, Movie Classics", s.focusedWords)
    }

    @Test
    fun `Back goes up, then to Home in the bar, then out`() {
        val s = open()
        repeat(3) { s.press(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertEquals(true, s.press(KeyEvent.KEYCODE_BACK))
        assertEquals(R.id.btnCineMain, s.focused?.id)
        assertEquals(true, s.press(KeyEvent.KEYCODE_BACK))
        assertEquals("Home, open", s.focusedWords)
        // Not ours any more: the screen's own "press Back again to exit".
        assertNull(s.press(KeyEvent.KEYCODE_BACK))
    }

    @Test
    fun `the bar opens each place, with the rest under More`() {
        val s = open()
        s.press(KeyEvent.KEYCODE_DPAD_UP)
        s.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Live TV", s.focusedWords)
        s.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("nav live", s.asked.last())
        repeat(6) { s.press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertEquals("More", s.focusedWords)
        s.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("more favorites,providers,categories,sports,movie_channels,concierge,voice,settings", s.asked.last())
    }

    @Test
    fun `back from a section, the remote is where it was`() {
        val s = open()
        s.press(KeyEvent.KEYCODE_DPAD_DOWN)
        s.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        s.home.hide()
        s.settle()
        assertNull(s.home.key(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        s.home.show()
        s.settle()
        assertEquals("Cup Night: Semifinal, Sports One", s.focusedWords)
    }

    @Test
    fun `a refresh leaves the remote alone, and never leaves it on nothing`() {
        val s = open()
        s.press(KeyEvent.KEYCODE_DPAD_DOWN)
        s.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        // The same channels, a minute later.
        s.home.submit(CineSamples.home().map { r ->
            if (r.id == "favorites") r.copy(cards = r.cards.map { it.copy(airProgress = (it.airProgress ?: 0) + 1) }) else r
        })
        s.settle()
        assertEquals("Cup Night: Semifinal, Sports One", s.focusedWords)
        // Everything gone (a Kids profile, all rows hidden).
        s.home.submit(emptyList())
        s.settle()
        assertNotNull(s.focused)
        assertEquals("TV Guide", (s.focused as android.widget.TextView).text.toString())
        s.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("guide", s.asked.last())
    }

    @Test
    fun `back from watching something in a row, it is on top and the remote is on Resume`() {
        val s = open()
        repeat(2) { s.press(KeyEvent.KEYCODE_DPAD_DOWN) }
        s.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue(s.focusedWords.orEmpty().startsWith("Night Signal"))
        s.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("open Night Signal", s.asked.last())
        s.home.submit(CineSamples.home().map { r ->
            if (r.id == "continue") r.copy(cards = listOf(r.cards[2].copy(progress = 30)) + r.cards.take(2)) else r
        })
        s.settle()
        assertTrue(s.focusedWords.orEmpty(), s.focusedWords.orEmpty().startsWith("Resume, Night Signal"))
    }

    @Test
    fun `a title's wide picture is asked for once, not at every refresh`() {
        val s = open()
        repeat(3) { s.home.submit(CineSamples.home()); s.settle(2) }
        assertEquals(1, s.asked.count { it == "backdrop" })
    }

    @Test
    fun `holding OK on a card opens its menu`() {
        val s = open()
        s.press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue(s.focused!!.performLongClick())
        assertEquals("menu City News 24", s.asked.last())
    }

    @Test
    fun `four favorites fit across the screen`() {
        val s = open()
        val cards = s.home.b.cineRows.findViewHolderForAdapterPosition(1)!!.itemView.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.cineRowCards)
        val whole = (0 until cards.childCount).map { cards.getChildAt(it) }.count { it.left >= 0 && it.right <= s.home.b.root.width }
        assertEquals(4, whole)
        // And they are on the first screen, whole.
        val row = s.home.b.cineRows.findViewHolderForAdapterPosition(1)!!.itemView
        assertTrue("row ${row.top}..${row.bottom} of ${s.home.b.root.height}", row.bottom <= s.home.b.root.height)
        assertEquals(View.VISIBLE, row.visibility)
    }
}
