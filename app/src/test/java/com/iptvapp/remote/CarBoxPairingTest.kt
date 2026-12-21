package com.iptvapp.remote

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.handoff.Handoff
import com.iptvapp.util.isLargeScreenDevice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** "Let my phone pair with this device": a phone-layout car box takes the TV's side only when switched on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CarBoxPairingTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private var starts = 0
    private var stops = 0
    private val realServer = CarBoxPairing.server

    @org.junit.Before
    fun setUp() {
        CarBoxPairing.resetForTest()
        CarBoxPairing.server = object : CarBoxPairing.Server {
            override fun start(context: Context) { starts++ }
            override fun stop() { stops++ }
        }
    }

    @After
    fun tearDown() {
        CarBoxPairing.setEnabled(context, false)
        CarBoxPairing.resetForTest()
        CarBoxPairing.server = realServer
    }

    private fun openHome(): android.app.Activity {
        val home = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).create().get()
        CarBoxPairing.homeOpened(home)
        return home
    }

    @Test
    fun listensOnlyWithTheSwitchOnHomeOpenAndMktvOnShow() {
        val home = openHome()
        CarBoxPairing.visibleForTest(context, +1)
        assertFalse("switch off: no listener", CarBoxPairing.isListening())
        assertEquals(0, starts)

        CarBoxPairing.setEnabled(context, true)
        assertTrue(CarBoxPairing.isListening())
        assertEquals(1, starts)

        // Turning the switch off in Settings stops it at once, not when Home comes back.
        CarBoxPairing.setEnabled(context, false)
        assertFalse(CarBoxPairing.isListening())
        assertEquals(1, stops)

        CarBoxPairing.setEnabled(context, true)
        assertEquals(2, starts)
        CarBoxPairing.homeClosed(home)
        assertFalse(CarBoxPairing.isListening())
        assertEquals(2, stops)
    }

    @Test
    fun leavingMktvStopsListeningAndComingBackStartsAgain() {
        CarBoxPairing.setEnabled(context, true)
        openHome()
        assertFalse("not on show yet", CarBoxPairing.isListening())
        CarBoxPairing.visibleForTest(context, +1)
        assertTrue(CarBoxPairing.isListening())
        // The player opening over Home: one screen starts before the other stops.
        CarBoxPairing.visibleForTest(context, +1)
        CarBoxPairing.visibleForTest(context, -1)
        assertTrue(CarBoxPairing.isListening())
        assertEquals(1, starts)
        // Home pressed: nothing of MKTV on show.
        CarBoxPairing.visibleForTest(context, -1)
        assertFalse(CarBoxPairing.isListening())
        assertEquals(1, stops)
        CarBoxPairing.visibleForTest(context, +1)
        assertTrue(CarBoxPairing.isListening())
        assertEquals(2, starts)
    }

    @Test
    fun offByDefaultSoAPhoneStaysAPhone() {
        assertFalse(context.isLargeScreenDevice())
        assertFalse(CarBoxPairing.isEnabled(context))
        assertFalse(Handoff.isTv(context))
        val hello = Handoff.selfHello(context)
        assertEquals("phone", hello.type)
    }

    @Test
    fun switchedOnACarBoxAnswersAsATvOnTheRemotePort() {
        CarBoxPairing.setEnabled(context, true)
        assertTrue(Handoff.isTv(context))
        val hello = Handoff.selfHello(context)
        assertEquals("tv", hello.type)
        assertEquals(RemoteControlServer.PORT, hello.port)
        // Its screens stay the phone layout.
        assertFalse(context.isLargeScreenDevice())
    }

    @Test
    fun switchedOffAgainItIsAPhoneAgain() {
        CarBoxPairing.setEnabled(context, true)
        CarBoxPairing.setEnabled(context, false)
        assertFalse(Handoff.isTv(context))
    }

    @Test
    fun theAddressShownPrefersWifiOrEthernet() {
        assertEquals("10.0.0.7", CarBoxPairing.pickAddress(listOf("rmnet0" to "10.20.1.2", "wlan0" to "10.0.0.7")))
        assertEquals("192.168.1.9", CarBoxPairing.pickAddress(listOf("eth0" to "192.168.1.9")))
        assertEquals("10.20.1.2", CarBoxPairing.pickAddress(listOf("rmnet0" to "10.20.1.2", "wlan0" to "")))
        assertNull(CarBoxPairing.pickAddress(emptyList()))
    }
}
