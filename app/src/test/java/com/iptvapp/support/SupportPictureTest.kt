package com.iptvapp.support

import android.app.Application
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Remote Control's picture of the screen: locked, only while allowed, and a tap on it is an ordinary tap. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SupportPictureTest {

    /** A screen with two rows: Playback across the top, Log out below it. */
    private class Screen : SupportExecutor {
        val tapped = mutableListOf<Pair<Int, Int>>()
        var screenId = 1
        var lock: String? = null
        var jpeg = ByteArray(64) { (it * 7 + 1).toByte() }
        var pictures = 0
        var failPictures = false
        override suspend fun report() = SupportSecurityTest.sampleReport()
        override suspend fun run(action: SupportAction): Pair<Boolean, String> = true to "ok"
        override fun screen() = SupportScreen(screenId, "Settings",
            if (lock != null) emptyList() else listOf(
                SupportScreen.Item("Playback", true, SupportScreen.Box(0, 0, 10_000, 2_000)),
                SupportScreen.Item("Log out", false, SupportScreen.Box(0, 2_000, 10_000, 4_000)),
            ), lock)
        override suspend fun picture(screen: SupportScreen): ByteArray? { pictures++; return if (screen.lock == null && !failPictures) jpeg else null }
        override fun press(key: SupportKey): PressResult { screenId++; return PressResult.Done }
        override fun tap(screenId: Int, index: Int): PressResult { tapped += screenId to index; return PressResult.Done }
    }

    private class World(val scope: TestScope) {
        val clock = { 1_800_000_000_000L + scope.testScheduler.currentTime }
        val db = MemorySupportDb(clock)
        val exec = Screen()
    }

    private suspend fun TestScope.connected(w: World, withControl: Boolean = true): Pair<SupportSession, SupportSession> {
        val r = SupportSession.getHelp(w.db.device("granny"), backgroundScope, w.clock, w.exec)
        val code = (r.state.value as SupportState.ShowingCode).code
        val h = SupportSession.helpSomeone(w.db.device("mike"), backgroundScope, w.clock, code, "Mike").first!!
        runCurrent()
        r.allow(withControl)
        runCurrent()
        advanceTimeBy(SupportSession.SCREEN_MS)
        runCurrent()
        return r to h
    }

    @Test
    fun theHelperSeesThePictureAndOnlyTheyCanOpenIt() = runTest {
        val w = World(this)
        val (_, h) = connected(w)
        val pic = h.picture.value
        assertNotNull(pic)
        assertArrayEquals(w.exec.jpeg, pic!!.jpeg)
        assertEquals(h.screen.value!!.id, pic.screenId)
        // What's stored is locked: the JPEG isn't in it, and an outsider's listener gets nothing.
        val stored = w.db.sentPictures.last()
        assertFalse(String(stored.cipher, Charsets.ISO_8859_1).contains(String(w.exec.jpeg, Charsets.ISO_8859_1)))
        val sid = w.db.pictures.value.keys.single()
        assertNull(w.db.device("mallory").pictures(sid).first())
    }

    @Test
    fun aTapOnThePictureSelectsTheItemUnderIt() = runTest {
        val w = World(this)
        val (_, h) = connected(w)
        val id = h.screen.value!!.id
        assertNull(h.tapAt(0.5f, 0.3f))
        runCurrent()
        assertEquals(listOf(id to 1), w.exec.tapped)
        // Empty space selects nothing.
        assertNotNull(h.tapAt(0.5f, 0.9f))
        runCurrent()
        assertEquals(1, w.exec.tapped.size)
    }

    @Test
    fun aPictureBehindTheScreenSelectsNothing() = runTest {
        val w = World(this)
        val (_, h) = connected(w)
        // The screen moves on; its text arrives but no picture of it can be taken yet.
        w.exec.failPictures = true
        w.exec.screenId += 3
        advanceTimeBy(SupportSession.SCREEN_MS * 2)
        runCurrent()
        assertEquals(w.exec.screenId, h.screen.value!!.id)
        assertEquals("Their screen is changing. Try again in a moment.", h.tapAt(0.5f, 0.1f))
        runCurrent()
        assertTrue(w.exec.tapped.isEmpty())
        w.exec.failPictures = false
        advanceTimeBy(SupportSession.PICTURE_MS * 2)
        runCurrent()
        assertEquals(h.screen.value!!.id, h.picture.value!!.screenId)
    }

    @Test
    fun theSamePictureIsntSentAgainAndAPressSendsOneAtOnce() = runTest {
        val w = World(this)
        val (_, h) = connected(w)
        val first = w.db.sentPictures.size
        assertEquals(1, first)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(first, w.db.sentPictures.size)
        w.exec.jpeg = w.exec.jpeg + 42
        h.key(SupportKey.DOWN)
        runCurrent()
        advanceTimeBy(SupportSession.SCREEN_MS)
        runCurrent()
        assertEquals(first + 1, w.db.sentPictures.size)
    }

    @Test
    fun aLockedScreenSendsNoPicture() = runTest {
        val w = World(this)
        w.exec.lock = "Their login screen is open. They need to do this themselves."
        val (_, h) = connected(w)
        advanceTimeBy(3_000)
        runCurrent()
        assertTrue(w.db.sentPictures.isEmpty())
        assertNull(h.picture.value)
    }

    @Test
    fun noPicturesWithoutRemoteControlAndTheyStopWhenItsTurnedOff() = runTest {
        val w = World(this)
        val (r, h) = connected(w, withControl = false)
        advanceTimeBy(3_000)
        runCurrent()
        assertTrue(w.db.sentPictures.isEmpty())
        r.setControl(true)
        advanceTimeBy(SupportSession.SCREEN_MS)
        runCurrent()
        assertNotNull(h.picture.value)
        r.setControl(false)
        runCurrent()
        assertNull(h.picture.value)
        val sent = w.db.sentPictures.size
        w.exec.jpeg = w.exec.jpeg + 1
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(sent, w.db.sentPictures.size)
        assertNull(h.picture.value)
    }

    @Test
    fun aForgedOrReplayedPictureIsIgnored() = runTest {
        val w = World(this)
        val (_, h) = connected(w)
        val good = h.picture.value!!
        val sid = w.db.pictures.value.keys.single()
        // Sealed with a key that isn't the session's.
        val forged = SupportCrypto.sealPicture(ByteArray(32) { 7 }, sid, 99, 1, byteArrayOf(1, 2, 3), w.clock())
        w.db.pictures.value = w.db.pictures.value + (sid to forged)
        runCurrent()
        assertEquals(good.seq, h.picture.value!!.seq)
        // The real one again, older than what was shown: dropped.
        w.db.pictures.value = w.db.pictures.value + (sid to w.db.sentPictures.first())
        runCurrent()
        assertEquals(good.seq, h.picture.value!!.seq)
    }

    @Test
    fun endingHelpRemovesThePicture() = runTest {
        val w = World(this)
        val (r, _) = connected(w)
        assertEquals(1, w.db.pictures.value.size)
        r.end()
        runCurrent()
        assertTrue(w.db.pictures.value.isEmpty())
    }

    @Test
    fun picturesAreBoundToTheirSessionAndNumber() {
        val key = ByteArray(32) { it.toByte() }
        val jpeg = ByteArray(5000) { (it * 31).toByte() }
        val w = SupportCrypto.sealPicture(key, "s1", 4, 77, jpeg, 1_000L)
        val opened = SupportCrypto.openPicture(key, "s1", w)!!
        assertEquals(77, opened.first)
        assertArrayEquals(jpeg, opened.second)
        assertNull(SupportCrypto.openPicture(key, "s2", w))
        assertNull(SupportCrypto.openPicture(key, "s1", SupportCrypto.PictureWire(5, w.nonceHex, w.cipher, w.sentAtMs)))
        assertNull(SupportCrypto.openPicture(key, "s1", SupportCrypto.PictureWire(4, w.nonceHex, w.cipher, w.sentAtMs + 1)))
    }

    @Test
    fun boxesTravelAndBadOnesAreDropped() {
        val sc = SupportScreen(3, "Home", listOf(
            SupportScreen.Item("Row", false, SupportScreen.Box(0, 0, 10_000, 5_000)),
            SupportScreen.Item("Button", true, SupportScreen.Box(100, 100, 900, 900)),
            SupportScreen.Item("Old", false),
        ), null)
        val back = SupportScreen.fromJson(JSONObject(sc.toJson().toString()))
        assertEquals(sc, back)
        // The smallest box under the finger wins: the button inside the row.
        assertEquals(1, back.itemAt(500, 500))
        assertEquals(0, back.itemAt(5_000, 500))
        assertNull(back.itemAt(5_000, 9_000))
        val bad = JSONObject(sc.toJson().toString())
        bad.getJSONArray("items").getJSONObject(0).put("b", org.json.JSONArray().put(5).put(5).put(2).put(20_000))
        assertNull(SupportScreen.fromJson(bad).items[0].box)
    }
}
