package com.iptvapp.ui.roost

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.EditText
import android.widget.TextView
import com.iptvapp.R
import com.iptvapp.data.roost.FakeRoost
import com.iptvapp.data.roost.RoostFinder
import com.iptvapp.data.roost.ServerRoutes
import com.iptvapp.data.theme.InterfaceMode
import com.iptvapp.testing.ScreenRule
import com.iptvapp.ui.cinematic.RealScreens
import com.iptvapp.ui.login.LoginActivity
import com.iptvapp.util.LoginShareCode
import com.iptvapp.util.PhoneLoginServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.URLEncoder

/** v8.82: a Roost already set up on one device comes to another without typing its addresses. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch-dpad")
class RoostSetupTest {
    @get:Rule val screens = ScreenRule()
    private val home = FakeRoost()
    private val away = FakeRoost(front = null, full = false)
    private var real: RealScreens? = null
    private val port get() = home.address.substringAfterLast(':').toInt()

    @Before fun network() { RoostFinder.ownAddress = { "127.0.0.1" }; RoostFinder.port = port; RoostFinder.neighbors = { listOf("127.0.0.1", "127.0.0.2") } }

    @After fun close() {
        RoostFinder.resetForTest()
        real?.app?.let { app -> ServerRoutes.all().forEach { ServerRoutes.save(app, it.home, null, false) }; com.iptvapp.testing.offMain { app.prefs.saveExtraServersWithNick(emptyList()) } }
        ServerRoutes.resetForTest()
        home.stop(); away.stop(); real?.close()
    }

    private fun start(touch: Boolean = false) = RealScreens(screens, InterfaceMode.CLASSIC, touch).also { real = it }
    private fun android.app.Activity.field(id: Int) = findViewById<EditText>(id).text.toString()
    private fun RealScreens.until(what: String, ok: () -> Boolean) { repeat(60) { if (ok()) return; settle(4) }; throw AssertionError("never: $what") }

    @Test fun aCodeHoldsBothAddressesAndOldOnesStillRead() {
        val code = LoginShareCode.encode("http://10.0.0.5:8180", "jan", "word", "https://roost.example.com", true)
        assertEquals(LoginShareCode.Login("http://10.0.0.5:8180", "jan", "word", "https://roost.example.com", true), LoginShareCode.decode(code))
        assertEquals("without one it is as it always was", LoginShareCode.encode("http://p.tv", "a", "b"), LoginShareCode.encode("http://p.tv", "a", "b", "", true))
        assertFalse("word" in LoginShareCode.decode(code).toString())
        for (odd in listOf("roost.example.com", "ftp://x.com", "javascript:alert(1)", "http://"))
            assertEquals(odd, "", LoginShareCode.decode(LoginShareCode.encode("http://p.tv", "a", "b", odd, true))!!.away)
        assertFalse(LoginShareCode.decode(LoginShareCode.encode("http://p.tv", "a", "b", "odd", true))!!.awayFull)
    }

    @Test fun theNeighborsAreThisNetworkOnly() {
        val all = RoostFinder.around("192.168.50.33")
        assertEquals(254, all.size)
        assertTrue(all.first() == "192.168.50.1" && all.last() == "192.168.50.254")
    }

    @Test fun findingAsksOnlyForTheFrontPage() = runBlocking {
        val app = start().app
        assertEquals(RoostFinder.Result.Found(listOf(home.address)), RoostFinder.find(app))
        assertTrue("no login is sent: ${home.asked}", home.asked.all { it == "/" })
        RoostFinder.port = away.address.substringAfterLast(':').toInt()
        assertEquals("something else at that port isn't Roost", RoostFinder.Result.Found(emptyList()), RoostFinder.find(app))
        RoostFinder.ownAddress = { null }
        assertEquals(RoostFinder.Result.NoNetwork, RoostFinder.find(app))
    }

    @Test fun findFillsTheHomeAddress() = find("tv", false)
    @Test @Config(qualifiers = "w914dp-h411dp-land-xxhdpi") fun findOnAPhoneOnItsSide() = find("phone-land", true)
    @Test @Config(qualifiers = "w411dp-h914dp-port-xxhdpi") fun findOnAPhone() = find("phone", true)

    private fun find(name: String, touch: Boolean) {
        val r = start(touch); val a = r.open(ConnectRoostActivity::class.java); r.settle()
        r.shoot(a, "roost-setup-$name")
        a.findViewById<View>(R.id.btnFind).performClick()
        r.until("found") { a.field(R.id.etHome) == home.address }
        assertEquals(R.id.etUsername, a.currentFocus?.id)
        home.front = null; a.findViewById<EditText>(R.id.etHome).setText("")
        a.findViewById<View>(R.id.btnFind).performClick()
        r.until("none found") { a.findViewById<TextView>(R.id.status).text.startsWith("No Roost found") }
        assertEquals("", a.field(R.id.etHome))
    }

    @Test fun aCodePastedOnThePhoneSetsUpBothAddresses() {
        val r = start(); val a = r.open(ConnectRoostActivity::class.java); r.settle()
        onWifi(a)
        a.findViewById<View>(R.id.btnUsePhone).performClick(); r.settle()
        r.shootDialog("roost-phone")
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(dialog.isShowing)
        val server = ConnectRoostActivity::class.java.getDeclaredField("phoneServer").apply { isAccessible = true }.get(a) as PhoneLoginServer
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        val code = LoginShareCode.encode(home.address, "someone", "secret-word", away.address)
        val socket = com.iptvapp.util.LanFormServer::class.java.getDeclaredField("serverSocket").apply { isAccessible = true }.get(server) as java.net.ServerSocket
        // As a phone does it: the login is only handed on once the phone has its answer.
        fun send(body: String) = (java.net.URL("http://127.0.0.1:${socket.localPort}${server.path}").openConnection() as java.net.HttpURLConnection).run {
            requestMethod = "POST"; doOutput = true; connectTimeout = 5_000; readTimeout = 5_000
            outputStream.use { it.write(body.toByteArray()) }
            inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        }
        val found = send("a=parse&js=1&t=" + enc(code))
        assertTrue(found, "\"found\":true" in found)
        send("js=1&s=${enc(home.address)}&u=someone&p=secret-word")
        r.until("closed by itself") { !dialog.isShowing }
        r.until("saved") { a.isFinishing }
        assertEquals(away.address, ServerRoutes.routeFor(home.address)?.away)
        assertEquals(listOf(home.address, "someone", "secret-word"), runBlocking { r.app.prefs.getExtraServersWithNick() }.single().take(3))
    }

    private fun onWifi(a: android.app.Activity) {
        val cm = a.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
        val address = android.net.LinkAddress::class.java.getDeclaredConstructor(java.net.InetAddress::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(java.net.InetAddress.getByName("192.168.50.33"), 24)
        val links = android.net.LinkProperties()
        android.net.LinkProperties::class.java.getMethod("addLinkAddress", android.net.LinkAddress::class.java).invoke(links, address)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        shadowOf(cm).setLinkProperties(cm.activeNetwork, links)
    }

    private fun loginScreen(link: String): Pair<RealScreens, LoginActivity> {
        val r = start()
        return r to r.open(LoginActivity::class.java, Intent(r.app, LoginActivity::class.java).setData(Uri.parse(link))).also { r.settle() }
    }

    @Test fun signingInWithAPastedCodeWorksAwayFromHome() {
        home.front = null // Not home now.
        val (r, a) = loginScreen(LoginShareCode.encode("http://other.tv", "x", "y"))
        (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("", LoginShareCode.encode(home.address, "someone", "secret-word", away.address)))
        LoginActivity::class.java.getDeclaredMethod("pasteFromClipboard").apply { isAccessible = true }.invoke(a)
        assertEquals(home.address, a.field(R.id.etServerUrl))
        assertTrue("it says where the login goes", away.address in a.findViewById<TextView>(R.id.tvPasteResult).text)
        assertNull("nothing is saved before Connect", ServerRoutes.routeFor(home.address))
        a.findViewById<View>(R.id.btnLogin).performClick()
        r.until("asked at the away address") { away.asked.any { "username=someone" in it } }
        assertEquals(away.address, ServerRoutes.routeFor(home.address)?.away)
        assertTrue("home got no login", home.asked.none { "username=" in it })
    }

    @Test fun aSignInThatFailsLeavesNoAwayAddressBehind() {
        home.front = null; away.auth = 0
        val (r, a) = loginScreen(LoginShareCode.encode("http://other.tv", "x", "y"))
        (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("", LoginShareCode.encode(home.address, "someone", "secret-word", away.address)))
        LoginActivity::class.java.getDeclaredMethod("pasteFromClipboard").apply { isAccessible = true }.invoke(a)
        a.findViewById<EditText>(R.id.etPassword).setText("")
        a.findViewById<View>(R.id.btnLogin).performClick(); r.settle()
        assertNull("an empty field", ServerRoutes.routeFor(home.address))
        a.findViewById<EditText>(R.id.etPassword).setText("wrong")
        a.findViewById<View>(R.id.btnLogin).performClick()
        r.until("refused") { away.asked.any { "username=someone" in it } && ServerRoutes.routeFor(home.address) == null }
        away.auth = 1; away.asked.clear()
        a.findViewById<View>(R.id.btnLogin).performClick()
        r.until("trying again still knows it") { away.asked.any { "username=someone" in it } }
        r.settle()
        assertEquals(away.address, ServerRoutes.routeFor(home.address)?.away)
    }

    @Test fun aLinkFromOutsideBringsNoHiddenAddress() {
        val (_, a) = loginScreen(LoginShareCode.encode(home.address, "someone", "secret-word", away.address))
        assertEquals(home.address, a.field(R.id.etServerUrl))
        a.findViewById<View>(R.id.btnLogin).performClick(); real!!.settle()
        assertNull(ServerRoutes.routeFor(home.address))
        assertTrue(away.asked.isEmpty())
    }

    @Test fun theRouteIsNotUsedForAnotherServerTypedSince() {
        val (_, a) = loginScreen(LoginShareCode.encode("http://other.tv", "x", "y"))
        (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("", LoginShareCode.encode("http://10.9.9.9:8180", "someone", "secret-word", away.address)))
        LoginActivity::class.java.getDeclaredMethod("pasteFromClipboard").apply { isAccessible = true }.invoke(a)
        a.findViewById<EditText>(R.id.etServerUrl).setText(home.address)
        a.findViewById<View>(R.id.btnLogin).performClick(); real!!.settle()
        assertTrue(ServerRoutes.all().isEmpty())
    }
}
