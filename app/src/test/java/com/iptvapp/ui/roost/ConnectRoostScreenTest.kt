package com.iptvapp.ui.roost

import android.view.KeyEvent
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.iptvapp.R
import com.iptvapp.data.roost.FakeRoost
import com.iptvapp.data.roost.ServerRoutes
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.cinematic.RealScreens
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
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch-dpad")
class ConnectRoostScreenTest {
    @get:Rule val screens = ScreenRule()
    private var real: RealScreens? = null
    private val roost = FakeRoost()

    @After fun close() {
        real?.app?.let { app -> ServerRoutes.all().forEach { ServerRoutes.save(app, it.home, null, false) } }
        ServerRoutes.resetForTest()
        roost.stop(); real?.close()
    }

    private fun ConnectRoostActivity.type(id: Int, s: String) = findViewById<EditText>(id).setText(s)
    private fun ConnectRoostActivity.status() = findViewById<TextView>(R.id.status).text.toString()
    private fun ConnectRoostActivity.connect(r: RealScreens) {
        findViewById<android.view.View>(R.id.btnConnect).performClick()
        repeat(20) { r.settle(5); if (findViewById<android.view.View>(R.id.progress).visibility != android.view.View.VISIBLE) return }
    }

    @Test fun fillInCheckAndSave() = run(InterfaceMode.CLASSIC, "tv")

    @Test @Config(sdk = [34], qualifiers = "w411dp-h891dp-port-xhdpi") fun onAPhone() = run(InterfaceMode.CINEMATIC, "phone")

    private fun run(mode: InterfaceMode, name: String) {
        val r = RealScreens(screens, mode).also { real = it }
        val a = r.open(ConnectRoostActivity::class.java)
        a.findViewById<android.view.View>(R.id.btnBack).requestFocus()
        r.press(a, KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue("the remote gets to the easy ways first", a.currentFocus?.id == R.id.btnUsePhone || a.currentFocus?.id == R.id.btnScan)
        r.press(a, KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("then to the first field", R.id.etHome, a.currentFocus?.id)
        r.press(a, KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(R.id.btnFind, a.currentFocus?.id)
        r.press(a, KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(R.id.etAway, a.currentFocus?.id)
        a.connect(r)
        assertEquals("Enter the address of Roost at home.", a.status())

        a.type(R.id.etHome, roost.address); a.type(R.id.etAway, "http://127.0.0.1:9")
        a.type(R.id.etUsername, "u"); a.type(R.id.etPassword, "p")
        roost.auth = 0
        a.connect(r)
        assertTrue(a.status(), a.status().startsWith("At home: Roost doesn't accept"))
        assertFalse(a.isFinishing)
        val seen = android.graphics.Rect()
        val line = a.findViewById<TextView>(R.id.status)
        assertTrue("the answer is on screen", line.getGlobalVisibleRect(seen) && seen.height() == line.height)
        r.shoot(a, "connect-roost-$name")

        roost.auth = 1
        a.connect(r)
        val ask = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(ask.isShowing)
        ask.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        repeat(20) { if (!a.isFinishing) r.settle(5) }
        assertTrue(a.isFinishing)
        val back = shadowOf(a).resultIntent
        assertEquals(0 to true, back.getIntExtra(ConnectRoostActivity.INDEX, -9) to back.getBooleanExtra(ConnectRoostActivity.IS_NEW, false))
        assertEquals("http://127.0.0.1:9", ServerRoutes.routeFor(roost.address)?.away)
    }
}
