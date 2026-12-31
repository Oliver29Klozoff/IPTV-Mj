package com.iptvapp.ui.favorites

import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.R
import com.iptvapp.data.local.entities.MergedChannelEntity
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.cinematic.RealScreens
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** v8.75: the Move favorites screen itself, with a remote and turned on its side. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch-dpad")
class MoveFavoritesScreenTest {
    @get:Rule val screens = ScreenRule()
    private var real: RealScreens? = null

    @After fun close() { real?.close() }

    private fun MoveFavoritesActivity.text(id: Int) = findViewById<TextView>(id).let { if (it.isShown) it.text.toString() else null }
    private fun MoveFavoritesActivity.lines(): List<String> = findViewById<RecyclerView>(R.id.list).let { l ->
        (0 until l.childCount).map { l.getChildAt(it).findViewById<TextView>(R.id.title).text.toString() }
    }

    private fun press(button: Int) {
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(button).performClick()
        real!!.settle()
    }

    @Test fun moveCheckAndUndo() {
        val r = RealScreens(screens, InterfaceMode.CLASSIC).also { real = it }
        runBlocking {
            r.app.prefs.saveExtraServersWithNick(listOf(listOf("http://127.0.0.1:9", "u", "p", "Home Roost", "", "true", "xtream", "")))
            r.app.db.mergedChannelDao().upsertAll(listOf("City News 24" to "US| News", "Sports One FHD" to "US| Sports", "Discovery North" to "CA| Nature", "Kitchen Television" to "US| Food")
                .mapIndexed { i, (n, g) -> MergedChannelEntity(0, 900 + i, n, null, i, "Home Roost", categoryId = "$i", categoryName = g) })
        }
        val main = { runBlocking { r.app.db.channelDao().getFavoriteChannels().first().map { it.streamId } } }
        val moved = { runBlocking { r.app.db.mergedChannelDao().getAllFavorites().first().map { it.streamId } } }
        val a = r.open(MoveFavoritesActivity::class.java)
        r.shoot(a, "move-favorites-tv")
        assertEquals("To: Home Roost", a.text(R.id.btnTarget))
        assertEquals("Move 2", a.text(R.id.btnMove))
        assertEquals("another country is asked", listOf("Please check (1)", "Discovery North", "Not found on Home Roost (2)"), a.lines().take(3))

        assertEquals("no login name", "From Main provider", a.findViewById<RecyclerView>(R.id.list).getChildAt(1).findViewById<TextView>(R.id.detail).text.toString().substringBefore("\n"))

        // With the remote: down to the row to check, and take the suggestion.
        a.findViewById<View>(R.id.btnMove).requestFocus()
        r.press(a, KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Discovery North", a.currentFocus!!.findViewById<TextView>(R.id.title).text.toString())
        a.currentFocus!!.performClick(); r.settle()
        val choice = ShadowDialog.getLatestDialog() as AlertDialog
        assertEquals("Discovery North · CA| Nature", choice.listView.adapter.getItem(0))
        choice.listView.performItemClick(null, 0, 0); r.settle()
        assertEquals("Move 3", a.text(R.id.btnMove))

        a.findViewById<View>(R.id.btnMove).performClick(); r.settle()
        r.shootDialog("move-favorites-ask")
        press(AlertDialog.BUTTON_POSITIVE)
        r.shoot(a, "move-favorites-done")
        assertEquals(listOf(900, 901, 902), moved())
        assertEquals(listOf(103, 104), main())
        assertEquals("the remote is still somewhere", R.id.btnUndo, a.currentFocus?.id)

        // Looking at the other provider doesn't lose Undo.
        a.findViewById<View>(R.id.btnTarget).performClick(); r.settle()
        (ShadowDialog.getLatestDialog() as AlertDialog).listView.performItemClick(null, 0, 0); r.settle()
        assertTrue(a.findViewById<View>(R.id.btnUndo).isShown)
        a.findViewById<View>(R.id.btnUndo).performClick(); r.settle()
        assertEquals(emptyList<Int>(), moved())
        assertEquals(listOf(100, 101, 102, 103, 104), main())
        assertEquals(null, a.text(R.id.btnUndo))
    }

    @Config(qualifiers = "w411dp-h891dp-port-420dpi")
    @Test fun oneProviderSaysWhatToDo() {
        val r = RealScreens(screens, InterfaceMode.CINEMATIC, touch = true).also { real = it }
        val a = r.open(MoveFavoritesActivity::class.java)
        r.shoot(a, "move-favorites-one")
        assertTrue(a.text(R.id.status)!!.startsWith("This needs two providers"))
        assertEquals(null, a.text(R.id.btnMove))
    }
}
