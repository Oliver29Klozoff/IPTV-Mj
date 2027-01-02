package com.iptvapp.ui.cinematic

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.R
import com.iptvapp.data.api.Category
import com.iptvapp.data.roost.FakeRoost
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.home.HomeActivity
import com.iptvapp.ui.home.TvHomeActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** v8.78: choosing a group where a Roost server's titles load by group, and the main provider's own buttons. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = TV)
class LibraryGroupsScreenTest {
    @get:Rule val screens = ScreenRule()
    private val asked = java.util.Collections.synchronizedList(ArrayList<String>())

    private fun <T> on(mode: InterfaceMode, touch: Boolean = false, roost: Boolean = true, block: RealScreens.() -> T): T {
        val r = RealScreens(screens, mode, touch)
        try {
            r.provider.tv = { path, socket ->
                val group = Regex("category_id=(\\w+)").find(path)?.groupValues?.get(1)
                val body = when {
                    group == null -> null
                    "get_vod_streams" in path -> "[" + FakeRoost.movie(900, "Brand New Film", group) + "]"
                    "get_series" in path -> "[" + FakeRoost.show(901, "Brand New Show", group) + "]"
                    else -> null
                }
                if (body != null) {
                    asked += path.substringAfter("action=")
                    socket.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray()); flush() }
                }
                body != null
            }
            if (roost) runBlocking {
                val source = com.google.gson.JsonPrimitive(1)
                r.app.prefs.saveGroupOrder(r.app.prefs.credentials.first(), "live", listOf(Category("1", "US| News", 0, source, null)))
            }
            return r.block()
        } finally {
            r.app.getSharedPreferences("group_order", 0).edit().clear().commit()
            r.close()
        }
    }

    private fun texts(v: View): List<TextView> = when (v) { is TextView -> listOf(v); is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }; else -> emptyList() }
    private fun chip(row: ViewGroup, label: String) = texts(row).firstOrNull { it.text.toString() == label }
    private fun sheet() = ShadowDialog.getLatestDialog().window!!.decorView
    private fun pick(label: String) { var v: View? = texts(sheet()).first { it.text.toString() == label }; while (v != null && !v.hasOnClickListeners()) v = v.parent as? View; v!!.performClick() }

    @Test fun onATvMoviesAndSeriesOpenAGroup() = InterfaceMode.entries.forEach { mode -> on(mode) {
        asked.clear()
        val a = open(TvHomeActivity::class.java); settle(40)
        for ((button, row, group, new) in listOf(
            listOf(R.id.btnTvMovies, R.id.tvGenreChipContainerFs, "US| Comedy", "vod"),
            listOf(R.id.btnTvSeries, R.id.tvGenreChipContainerFsSeries, "Series", "series"))) {
            a.findViewById<View>(button as Int).performClick(); settle(40)
            val chips = a.findViewById<ViewGroup>(row as Int)
            val note = a.findViewById<TextView>(if (new == "vod") R.id.tvMoviesGroupsNote else R.id.tvSeriesGroupsNote)
            assertTrue("says why there isn't more", note.isShown && "Choose a group" in note.text)
            shoot(a, "groups-note-$new")
            chip(chips, "Choose a group")!!.apply { requestFocus(); performClick() }
            settle(20)
            shootDialog("groups-$new")
            assertTrue("the remote is on the list", generateSequence(sheet().findFocus()) { it.parent as? View }.any { it is RecyclerView })
            pick(group as String); settle(40)
            assertTrue("not over one group", !note.isShown)
            assertNotNull("the chip says which is open", chip(chips, group))
            assertTrue(chip(chips, group)!!.isSelected)
            shoot(a, "group-open-$new")
            a.onBackPressedDispatcher.onBackPressed(); settle(20)
        }
        assertTrue(asked.any { it.startsWith("get_vod_streams") && "category_id=v2" in it })
        assertTrue(asked.any { it.startsWith("get_series") && "category_id=s1" in it })
        assertEquals("Brand New Film", runBlocking { app.db.vodDao().getVodByStreamId(900) }?.name)
    } }

    @Test fun anotherProviderHasNoGroupsChip() = on(InterfaceMode.CLASSIC, roost = false) {
        val a = open(TvHomeActivity::class.java); settle(40)
        a.findViewById<View>(R.id.btnTvMovies).performClick(); settle(40)
        assertNull(chip(a.findViewById(R.id.tvGenreChipContainerFs), "Choose a group"))
        assertTrue(!a.findViewById<View>(R.id.tvMoviesGroupsNote).isShown)
    }

    @Test @Config(qualifiers = "w411dp-h914dp-port-xxhdpi") fun onAPhoneSeriesOpenAGroup() = phoneSeries("phone")
    @Test @Config(qualifiers = "w914dp-h411dp-land-xxhdpi") fun onAPhoneOnItsSideToo() = phoneSeries("phone-land")

    @Test @Config(qualifiers = "w411dp-h914dp-port-xxhdpi") fun aCinematicPhoneSaysWhyThereIsNotMore() = on(InterfaceMode.CINEMATIC, touch = true) {
        val a = open(HomeActivity::class.java); settle(50)
        a.findViewById<com.google.android.material.tabs.TabLayout>(R.id.tabLayout).getTabAt(HomeActivity.TAB_MOVIES)?.select(); settle(50)
        val list = a.findViewById<RecyclerView>(R.id.rvChannels)
        list.scrollToPosition(2); settle(20)
        val note = texts(list).first { it.text.startsWith("Only movies from groups") }
        shoot(a, "groups-note-phone")
        note.performClick(); settle(20)
        pick("US| Comedy"); settle(40)
        assertTrue(asked.any { it.startsWith("get_vod_streams") && "category_id=v2" in it })

        // Nothing loaded at all: the way in is still there.
        a.onBackPressedDispatcher.onBackPressed(); settle(20)
        runBlocking { app.db.openHelper.writableDatabase.execSQL("DELETE FROM vod_streams"); app.db.invalidationTracker.refreshVersionsAsync() }; settle(50)
        val empty = a.findViewById<TextView>(R.id.tvCineEmpty)
        assertTrue(empty.isShown && "choose a group" in empty.text)
        fun y(v: View) = IntArray(2).also(v::getLocationOnScreen)[1]
        assertTrue("clear of the titles", y(empty) + empty.paddingTop >= a.findViewById<View>(R.id.topBar).let { y(it) + it.height })
        shoot(a, "groups-none-phone")
        empty.performClick(); settle(20)
        pick("US| Comedy"); settle(40)
        assertTrue(!empty.isShown)
    }

    private fun phoneSeries(name: String) = on(InterfaceMode.CLASSIC, touch = true) {
        asked.clear()
        val a = open(HomeActivity::class.java); settle(40)
        a.findViewById<com.google.android.material.tabs.TabLayout>(R.id.tabLayout).getTabAt(HomeActivity.TAB_SERIES)?.select(); settle(40)
        texts(a.window.decorView).first { it.text.toString() == "Choose a group" && it.isShown }.performClick(); settle(20)
        shootDialog("groups-$name")
        pick("Series"); settle(40)
        shoot(a, "group-open-$name")
        assertTrue(asked.any { it.startsWith("get_series") && "category_id=s1" in it })
        assertNotNull(texts(a.window.decorView).firstOrNull { it.text.toString() == "Brand New Show" && it.isShown })
        Unit
    }

    @Test @Config(qualifiers = "w411dp-h914dp-port-xxhdpi") fun theMainProviderRefreshesAndTestsOnAPhone() = cards("phone", touch = true)
    @Test fun andOnATv() = cards("tv", touch = false)

    private fun cards(name: String, touch: Boolean) = on(InterfaceMode.CLASSIC, touch, roost = false) {
        runBlocking { app.prefs.saveExtraServersWithNick(listOf(listOf(provider.address, "second", "x", "Second", ""))) }
        try {
            val a = open(com.iptvapp.ui.settings.SettingsActivity::class.java); settle(20)
            a.findViewById<View>(R.id.headerProviders).performClick(); settle(20)
            val cards = a.findViewById<ViewGroup>(R.id.llServers)
            assertEquals(2, cards.childCount)
            for (i in 0..1) for (label in listOf("Refresh Channels", "Test")) {
                val b = chip(cards.getChildAt(i) as ViewGroup, label)
                assertNotNull("card $i has $label", b)
                assertEquals("$label fits on one line", 1, b!!.lineCount)
                assertEquals("$label isn't cut", 0, b.layout.getEllipsisCount(0))
            }
            val main = cards.getChildAt(0) as ViewGroup
            chip(main, "Test")!!.performClick(); settle(30)
            assertTrue("says how it went", texts(main).any { it.isShown && (it.text.startsWith("✓") || it.text.startsWith("✗")) })
            cards.requestRectangleOnScreen(android.graphics.Rect(0, 0, cards.width, cards.height), true)
            shoot(a, "provider-cards-$name")
            chip(main, "Refresh Channels")!!.performClick(); settle(40)
            assertTrue(provider.asked.contains("get_live_streams"))
        } finally { runBlocking { app.prefs.saveExtraServersWithNick(emptyList()) } }
    }
}

private const val TV = "w960dp-h540dp-land-television-xhdpi-notouch-dpad"
