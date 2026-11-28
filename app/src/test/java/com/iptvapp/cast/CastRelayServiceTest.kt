package com.iptvapp.cast

import org.junit.Assert.assertEquals
import org.junit.Test

class CastRelayServiceTest {
    @Test
    fun theNotificationNamesTheChannelAndTheChromecast() {
        assertEquals("ESPN to Living Room TV", CastRelayService.notificationText("ESPN", "Living Room TV"))
        assertEquals("ESPN to Den", CastRelayService.notificationText(" ESPN ", " Den "))
    }

    @Test
    fun aMissingPartStillReadsSensibly() {
        assertEquals("ESPN · keep this phone on the same Wi-Fi", CastRelayService.notificationText("ESPN", null))
        assertEquals("MKTV to Den", CastRelayService.notificationText("", "Den"))
    }
}
