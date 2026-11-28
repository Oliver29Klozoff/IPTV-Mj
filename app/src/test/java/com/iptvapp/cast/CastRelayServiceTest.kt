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

    @Test
    fun anIdleReceiverLetsThePhoneSleep() {
        val idle = com.google.android.gms.cast.MediaStatus.PLAYER_STATE_IDLE
        org.junit.Assert.assertEquals(60_000L, CastRelayService.idleStopDelayMs(idle, com.google.android.gms.cast.MediaStatus.IDLE_REASON_ERROR))
        org.junit.Assert.assertEquals(60_000L, CastRelayService.idleStopDelayMs(idle, com.google.android.gms.cast.MediaStatus.IDLE_REASON_FINISHED))
        org.junit.Assert.assertNull("a channel change is not the end", CastRelayService.idleStopDelayMs(idle, com.google.android.gms.cast.MediaStatus.IDLE_REASON_INTERRUPTED))
        org.junit.Assert.assertNull(CastRelayService.idleStopDelayMs(com.google.android.gms.cast.MediaStatus.PLAYER_STATE_PLAYING, null))
        org.junit.Assert.assertNull(CastRelayService.idleStopDelayMs(com.google.android.gms.cast.MediaStatus.PLAYER_STATE_BUFFERING, null))
        org.junit.Assert.assertEquals(30 * 60_000L, CastRelayService.idleStopDelayMs(com.google.android.gms.cast.MediaStatus.PLAYER_STATE_PAUSED, null))
        org.junit.Assert.assertNull("no status yet: still loading", CastRelayService.idleStopDelayMs(null, null))
    }
}
