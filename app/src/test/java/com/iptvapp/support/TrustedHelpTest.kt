package com.iptvapp.support

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Trusted helper calls: only the pair can name or open them, and they're no good once old. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TrustedHelpTest {
    private val now = 1_800_000_000_000L
    private val secret = TrustedHelp.newSecret()

    @Test
    fun aCallOpensWithTheSameSecret() {
        assertTrue(TrustedHelp.isSecret(secret))
        val ring = TrustedHelp.seal(secret, "123456789", "SM-T220", now)
        val call = TrustedHelp.open(secret, ring, now + 5_000)
        assertEquals("123456789", call?.code)
        assertEquals("SM-T220", call?.device)
        assertFalse(ring.cipherHex.contains("123456789"))
    }

    @Test
    fun theMailboxNameIsFixedForAPairingAndHidesTheSecret() {
        val inbox = TrustedHelp.inbox(secret)
        assertEquals(inbox, TrustedHelp.inbox(secret))
        assertTrue(inbox.matches(Regex("^[0-9a-f]{64}$")))
        assertNotEquals(secret, inbox)
        assertNotEquals(inbox, TrustedHelp.inbox(TrustedHelp.newSecret()))
    }

    @Test
    fun anotherPairingCannotOpenIt() {
        val ring = TrustedHelp.seal(secret, "123456789", "TV", now)
        assertNull(TrustedHelp.open(TrustedHelp.newSecret(), ring, now))
    }

    @Test
    fun aChangedCallIsRefused() {
        val ring = TrustedHelp.seal(secret, "123456789", "TV", now)
        assertNull(TrustedHelp.open(secret, ring.copy(sentAtMs = now + 1), now))
        assertNull(TrustedHelp.open(secret, ring.copy(id = "ff".repeat(16)), now))
        val flipped = (if (ring.cipherHex[0] == '0') "1" else "0") + ring.cipherHex.substring(1)
        assertNull(TrustedHelp.open(secret, ring.copy(cipherHex = flipped), now))
    }

    @Test
    fun anOldOrFutureCallIsRefused() {
        val ring = TrustedHelp.seal(secret, "123456789", "TV", now)
        assertNotNull(TrustedHelp.open(secret, ring, now + TrustedHelp.RING_MAX_AGE_MS))
        assertNull(TrustedHelp.open(secret, ring, now + TrustedHelp.RING_MAX_AGE_MS + 1))
        assertNull(TrustedHelp.open(secret, ring, now - 3 * 60_000L))
        val missed = TrustedHelp.open(secret, ring, now + 60 * 60_000L, TrustedHelp.MISSED_MAX_AGE_MS)
        assertNotNull(missed)
        assertFalse(missed!!.live(now + 60 * 60_000L))
        assertTrue(missed.live(now + 60_000L))
    }

    @Test
    fun pairingsSurviveSavingAndDropBadOnes() {
        val a = TrustedHelp.Pair(secret, "Grandma's TV", helper = true, addedAtMs = now)
        val b = TrustedHelp.Pair(TrustedHelp.newSecret(), "MKTV rep", helper = false, addedAtMs = now)
        val back = TrustedHelp.fromJson(TrustedHelp.toJson(listOf(a, b)))
        assertEquals(listOf(a, b), back)
        assertTrue(TrustedHelp.fromJson("""[{"s":"nope","l":"x"}]""").isEmpty())
        assertTrue(TrustedHelp.fromJson("not json").isEmpty())
    }

    @Test
    fun savingTheSamePairingAgainReplacesItAndTheListIsCapped() {
        val a = TrustedHelp.Pair(secret, "Old name", helper = true, addedAtMs = now)
        val list = TrustedHelp.add(listOf(a), a.copy(label = "New name"))
        assertEquals(1, list.size)
        assertEquals("New name", list[0].label)
        val chosen = list[0].copy(group = "Family", favorite = true, shareHealth = true)
        val again = TrustedHelp.add(listOf(chosen), a.copy(label = "Again"))[0]
        assertEquals("Again", again.label)
        assertEquals("Family", again.group)
        assertTrue(again.favorite && again.shareHealth)
        var many = emptyList<TrustedHelp.Pair>()
        repeat(TrustedHelp.MAX_PAIRS + 3) { many = TrustedHelp.add(many, TrustedHelp.Pair(TrustedHelp.newSecret(), "d$it", true, now)) }
        assertEquals(TrustedHelp.MAX_PAIRS, many.size)
    }
}
