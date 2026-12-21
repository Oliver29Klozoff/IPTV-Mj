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

    @After
    fun tearDown() = CarBoxPairing.setEnabled(context, false)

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
