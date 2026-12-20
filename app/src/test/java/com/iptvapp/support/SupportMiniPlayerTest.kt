package com.iptvapp.support

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** Family Support's Retry/Reconnect reach a home screen's mini player, not only the full-screen player. */
class SupportMiniPlayerTest {
    private class Fake {
        var state = Player.STATE_READY
        var playing = true
        var error: PlaybackException? = null
        var plays = 0
        val player: Player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, m, _ ->
            when (m.name) {
                "getPlaybackState" -> state
                "isPlaying" -> playing
                "getPlayerError" -> error
                "play" -> { plays++; playing = true; null }
                else -> null
            }
        } as Player
    }

    private fun mini(f: Fake?, showing: Boolean = true, vod: Boolean = false, onRestart: () -> Unit = {}) =
        SupportPlayer.Mini({ f?.player }, { showing }, { vod }, { onRestart(); true })

    @Test fun playingLiveIsReported() {
        assertEquals("Playing a live channel on the home screen" to true, mini(Fake()).supportStatus())
        assertEquals("Playing a movie or episode on the home screen" to true, mini(Fake(), vod = true).supportStatus())
    }

    @Test fun nothingShowingIsNothingPlaying() {
        assertEquals("Nothing playing" to true, mini(null).supportStatus())
        assertEquals("Nothing playing" to true, mini(Fake(), showing = false).supportStatus())
        assertFalse(mini(Fake(), showing = false).supportRetry())
        assertFalse(mini(null).supportReconnect())
    }

    @Test fun errorIsNotOkAndRetryRestarts() {
        val f = Fake().apply { state = Player.STATE_IDLE; playing = false; error = PlaybackException("x", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED) }
        var restarts = 0
        val m = mini(f) { restarts++ }
        assertFalse(m.supportStatus().second)
        assertTrue(m.supportRetry())
        assertEquals(1, restarts)
    }

    @Test fun pausedRetryJustPlays() {
        val f = Fake().apply { playing = false }
        var restarts = 0
        assertTrue(mini(f) { restarts++ }.supportRetry())
        assertEquals(1, f.plays)
        assertEquals(0, restarts)
    }

    @Test fun reconnectAlwaysReloads() {
        var restarts = 0
        assertTrue(mini(Fake()) { restarts++ }.supportReconnect())
        assertEquals(1, restarts)
    }

    @Test fun registrationFollowsTheLatestScreen() {
        val home = mini(Fake())
        val player = mini(Fake(), vod = true)
        SupportPlayer.register(home)
        SupportPlayer.register(player)      // the full-screen player opens over Home
        SupportPlayer.unregister(home)      // Home's onStop comes after: must not clear the player
        assertTrue(SupportPlayer.control() === player)
        SupportPlayer.register(home)        // back to Home
        SupportPlayer.unregister(player)    // the player's onStop after Home's onStart
        assertTrue(SupportPlayer.control() === home)
        SupportPlayer.unregister(home)
    }
}
