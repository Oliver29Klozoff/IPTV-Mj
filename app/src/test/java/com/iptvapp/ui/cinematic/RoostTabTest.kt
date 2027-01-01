package com.iptvapp.ui.cinematic

import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import com.iptvapp.R
import com.iptvapp.data.roost.FakeRoost
import com.iptvapp.data.roost.ServerRoutes
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.settings.SettingsActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** v8.79 Settings, Roost: everything for a Roost server under one tab. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch-dpad")
class RoostTabTest {
    @get:Rule val screens = ScreenRule()
    private val home = FakeRoost().apply {
        offers = """{"api":1,"report":["frozen","picture"],"device":true,"groups":["roost_source","roost_source_name"]}"""
        movieGroups = """[{"category_id":"10","category_name":"Action","parent_id":0,"roost_source":1}]""" }
    private val away = FakeRoost(front = null, full = false)

    @After fun stop() { ServerRoutes.resetForTest(); home.stop(); away.stop() }

    private fun on(touch: Boolean, connected: Boolean, block: RealScreens.(SettingsActivity) -> Unit) {
        val r = RealScreens(screens, InterfaceMode.CLASSIC, touch)
        try {
            if (connected) {
                runBlocking { r.app.prefs.saveExtraServersWithNick(listOf(listOf(home.address, "someone", "secret-word", "Roost", ""))) }
                ServerRoutes.save(r.app, home.address, away.address, false)
            }
            val a = r.open(SettingsActivity::class.java); r.settle()
            a.findViewById<View>(R.id.headerRoost).performClick(); r.settle()
            r.block(a)
        } finally {
            runBlocking { r.app.prefs.saveExtraServersWithNick(emptyList()); r.app.prefs.setProviderGroupOrder(false) }
            r.app.prefs.roostByGroup = true
            ServerRoutes.save(r.app, home.address, null, false)
            r.app.getSharedPreferences("group_order", 0).edit().clear().commit()
            r.close()
        }
    }

    private fun SettingsActivity.text(id: Int) = findViewById<TextView>(id).text.toString()
    private fun SettingsActivity.shown(id: Int) = findViewById<View>(id).isShown
    private fun RealScreens.waitFor(a: SettingsActivity, words: String) {
        for (i in 0 until 40) { if (words in a.text(R.id.tvRoostResult)) return; settle(5) }
        throw AssertionError("\"$words\" never came: ${a.text(R.id.tvRoostResult)}")
    }

    private fun RealScreens.waitNow(a: SettingsActivity, words: String) {
        for (i in 0 until 40) { if (words in a.text(R.id.tvRoostNow)) return; settle(5) }
        throw AssertionError("\"$words\" never came: ${a.text(R.id.tvRoostNow)}")
    }

    @Test fun awayItSaysSo() = on(false, connected = true) { a ->
        home.front = null
        ServerRoutes.networkChanged()
        a.findViewById<View>(R.id.headerAdvanced).performClick()
        a.findViewById<View>(R.id.headerRoost).performClick()
        waitNow(a, "away from home")
        assertFalse("its service doesn't count streams", "in use" in a.text(R.id.tvRoostNow))
    }

    @Test @Config(qualifiers = "w411dp-h914dp-port-xxhdpi") fun phone() = connected("phone", true)
    @Test @Config(qualifiers = "w914dp-h411dp-land-xxhdpi") fun phoneOnItsSide() = connected("phone-land", true)
    @Test fun tv() = connected("tv", false)

    private fun connected(name: String, touch: Boolean) = on(touch, connected = true) { a ->
        assertEquals("Roost", a.text(R.id.tvRoostName))
        assertEquals("At home: ${home.address}", a.text(R.id.tvRoostHome))
        assertEquals("Away: ${away.address}", a.text(R.id.tvRoostAway))
        waitNow(a, "needs an update for 3")
        assertTrue(a.text(R.id.tvRoostNow), a.text(R.id.tvRoostNow).startsWith("Now: connected at home · 1 of 3 streams"))
        assertEquals("3 of 6 work here", a.text(R.id.tvRoostFeatures))
        a.findViewById<View>(R.id.rowRoostFeatures).performClick(); settle()
        shootDialog("roost-can-do-$name")
        org.robolectric.shadows.ShadowDialog.getLatestDialog().dismiss(); settle()
        a.findViewById<View>(R.id.btnRoostCheck).performClick()
        waitFor(a, "Away: works.")
        assertTrue(a.text(R.id.tvRoostResult).startsWith("At home: works."))
        settle()
        val seen = android.graphics.Rect()
        assertTrue("how it went is on the screen", a.findViewById<View>(R.id.tvRoostResult).let { it.getGlobalVisibleRect(seen) && seen.height() == it.height })
        shoot(a, "roost-tab-$name")
        a.findViewById<View>(R.id.rowRoostShare).performClick(); settle()
        shootDialog("roost-share-$name")
        val share = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        share.findViewById<View>(R.id.btnCopyLogin).performClick()
        val copied = (a.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip!!.getItemAt(0).text.toString()
        assertEquals(com.iptvapp.util.LoginShareCode.Login(home.address, "someone", "secret-word", away.address), com.iptvapp.util.LoginShareCode.decode(copied))
        share.dismiss(); settle()
        a.findViewById<View>(R.id.btnRoostRefresh).performClick()
        waitFor(a, "Movie and series groups refreshed")
        assertTrue("its channels are here", runBlocking { app.db.mergedChannelDao().getAll().first() }.any { it.name == "City News" })
        assertEquals("its groups are listed", listOf("Action"), runBlocking { app.prefs.groupNames(com.iptvapp.data.local.ServerCredentials(home.address, "someone", "secret-word", true), "vod") }.values.toList())
        assertTrue("no titles are downloaded", home.asked.none { "get_vod_streams" in it })
        fun texts(v: View): List<String> = when (v) { is TextView -> listOf(v.text.toString()); is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }; else -> emptyList() }
        assertFalse("the password is never shown", texts(a.findViewById(R.id.sectionRoost)).any { "secret-word" in it })
    }

    /** v8.84 */
    @Test fun aRefreshShowsHowFarItIs() = refreshing("tv", false)
    @Test @Config(qualifiers = "w411dp-h914dp-port-xxhdpi") fun aRefreshShowsHowFarItIsOnAPhone() = refreshing("phone", true)

    private fun refreshing(name: String, touch: Boolean) = on(touch, connected = true) { a ->
        val bar = a.findViewById<android.widget.ProgressBar>(R.id.progressRoostRefresh)
        assertFalse(bar.isShown)
        home.live = (1..6_000).joinToString(",", "[", "]") { FakeRoost.channel(it, "Channel $it") }
        val gate = java.util.concurrent.CountDownLatch(1)
        home.liveGate = gate
        try {
            a.findViewById<View>(R.id.btnRoostRefresh).performClick()
            waitFor(a, "so far")
            // The count climbs until the list stops half way; on a busy PC it is first seen earlier.
            fun count() = Regex("([\\d,]+) so far").find(a.text(R.id.tvRoostResult))!!.groupValues[1].replace(",", "").toInt()
            for (i in 0 until 500) { if (count() >= 2_000) break; settle(2) }
            val read = count()
            assertTrue("about half has come in: $read", read in 2_000..4_000)
            assertTrue("nobody knows how many will come", bar.isShown && bar.isIndeterminate)
            assertFalse(a.findViewById<View>(R.id.btnRoostRefresh).isEnabled)
            val seen = android.graphics.Rect()
            assertTrue("it is on the screen", bar.getGlobalVisibleRect(seen) && seen.height() == bar.height)
            shoot(a, "roost-refreshing-$name")
        } finally { gate.countDown() }
        // Saving thousands of channels takes this test database some seconds.
        var filled = 0
        for (i in 0 until 2_000) {
            if ("Movie and series groups refreshed" in a.text(R.id.tvRoostResult)) break
            if ("Saving channels" in a.text(R.id.tvRoostResult)) { assertFalse(bar.isIndeterminate); filled = maxOf(filled, bar.progress) }
            settle(2)
        }
        assertTrue("the bar fills while they are saved: $filled", filled >= 33)
        assertTrue(a.text(R.id.tvRoostResult), "Movie and series groups refreshed" in a.text(R.id.tvRoostResult))
        assertFalse("the bar goes away", bar.isShown)
        assertTrue(a.findViewById<View>(R.id.btnRoostRefresh).isEnabled)
        assertEquals(6_000, runBlocking { app.db.mergedChannelDao().getAll().first() }.size)
    }

    @Test fun aServerThatIsOffSaysSo() = on(false, connected = true) { a ->
        home.stop(); away.stop()
        a.findViewById<View>(R.id.btnRoostCheck).performClick()
        waitFor(a, "Away: no answer")
        waitNow(a, "no answer from Roost")
        assertFalse(a.shown(R.id.rowRoostFeatures))
        assertTrue(a.findViewById<View>(R.id.btnRoostCheck).isEnabled)
    }

    @Test fun withoutRoostOnlyConnectingIsOffered() = on(false, connected = false) { a ->
        assertEquals("Not connected", a.text(R.id.tvRoostName))
        assertEquals("Connect to Roost", a.text(R.id.btnConnectRoost))
        for (id in listOf(R.id.tvRoostAway, R.id.tvRoostNow, R.id.rowRoostFeatures, R.id.rowRoostShare, R.id.btnRoostCheck, R.id.btnRoostRefresh, R.id.rowRoostMoveFavorites)) assertFalse(a.shown(id))
        shoot(a, "roost-tab-none")
        a.findViewById<View>(R.id.btnConnectRoost).performClick()
        assertEquals(com.iptvapp.ui.roost.ConnectRoostActivity::class.java.name, shadowOf(a).nextStartedActivity.component?.className)
    }

    @Test @Config(qualifiers = "w411dp-h914dp-port-xxhdpi") fun swipingFollowsTheTabsOnScreen() = on(true, connected = false) { a ->
        fun swipe(left: Boolean) {
            val w = a.window.decorView.width.toFloat(); val y = a.window.decorView.height / 2f
            val from = if (left) w * .8f else w * .2f; val to = w - from
            for ((action, x) in listOf(0 to from, 2 to (from + to) / 2, 2 to to, 1 to to)) a.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, action, x, y, 0))
            settle()
        }
        swipe(left = true); assertTrue(a.shown(R.id.sectionDevices))
        swipe(left = false); assertTrue(a.shown(R.id.sectionRoost))
        swipe(left = false); assertTrue(a.shown(R.id.sectionProviders))
        a.findViewById<View>(R.id.headerAdvanced).performClick()
        swipe(left = true); assertTrue("the last one stays", a.shown(R.id.sectionAdvanced))
    }

    @Test fun theSwitchesSaveAndHeadingsFollowTheOtherPlace() = on(false, connected = true) { a ->
        val group = a.findViewById<CheckBox>(R.id.cbRoostByGroup)
        assertTrue(group.isChecked)
        group.performClick()
        assertFalse(app.prefs.roostByGroup)
        val here = a.findViewById<CheckBox>(R.id.cbRoostHeadings); val there = a.findViewById<CheckBox>(R.id.cbProviderGroupOrder)
        fun saved() = runBlocking { app.prefs.providerGroupOrder.first() }
        here.performClick(); settle()
        assertTrue(there.isChecked); assertTrue(saved())
        there.performClick(); settle()
        assertFalse(here.isChecked); assertFalse(saved())
    }
}
