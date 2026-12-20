package com.iptvapp.support

import android.app.Application
import android.view.KeyEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Remote Control: only the person turns it on, risky presses need their yes, and it stops at once. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SupportRemoteControlTest {

    private class Screen : SupportExecutor {
        val pressed = mutableListOf<SupportKey>()
        val tapped = mutableListOf<Int>()
        val confirmed = mutableListOf<String>()
        val ran = mutableListOf<SupportAction>()
        var screenId = 1
        override suspend fun report() = SupportSecurityTest.sampleReport()
        override suspend fun run(action: SupportAction): Pair<Boolean, String> { ran += action; return true to "ok" }
        override fun screen() = SupportScreen(screenId, "Settings",
            listOf(SupportScreen.Item("Playback", true), SupportScreen.Item("Log out", false)), null)
        override fun press(key: SupportKey): PressResult { pressed += key; screenId++; return PressResult.Done }
        override fun tap(screenId: Int, index: Int): PressResult {
            tapped += index
            return if (index == 1) PressResult.Confirm("Log out", "tok1") else PressResult.Done
        }
        override fun confirm(token: String): String? { confirmed += token; return null }
    }

    private class World(val scope: TestScope) {
        val clock = { 1_800_000_000_000L + scope.testScheduler.currentTime }
        val db = MemorySupportDb(clock)
        val exec = Screen()
    }

    private suspend fun TestScope.connected(w: World, withControl: Boolean): Pair<SupportSession, SupportSession> {
        val r = SupportSession.getHelp(w.db.device("granny"), backgroundScope, w.clock, w.exec)
        val code = (r.state.value as SupportState.ShowingCode).code
        val h = SupportSession.helpSomeone(w.db.device("mike"), backgroundScope, w.clock, code, "Mike").first!!
        runCurrent()
        r.allow(withControl)
        runCurrent()
        return r to h
    }

    @Test
    fun offUntilThePersonTurnsItOn() = runTest {
        val w = World(this)
        val (r, h) = connected(w, withControl = false)
        assertFalse(r.control.value)
        assertFalse(h.control.value)
        assertFalse(h.key(SupportKey.UP))
        assertFalse(h.tap(0))
        assertNull(h.screen.value)
        r.setControl(true)
        runCurrent()
        assertTrue(h.control.value)
        assertEquals("Settings", h.screen.value?.name)
    }

    @Test
    fun aRebuiltScreenWithTheSameWordsIsSentAtOnce() = runTest {
        val w = World(this)
        val (_, h) = connected(w, withControl = true)
        val before = h.screen.value!!.id
        w.exec.screenId += 5
        advanceTimeBy(SupportSession.SCREEN_MS * 2)
        runCurrent()
        assertEquals(before + 5, h.screen.value!!.id)
    }

    private fun back(action: Int, repeat: Int, at: Long = 0L) = KeyEvent(0L, at, action, KeyEvent.KEYCODE_BACK, repeat)

    @Test
    fun holdingBackOnARemoteWithoutRepeatsStillEndsHelp() = runTest {
        val w = World(this)
        val (r, _) = connected(w, withControl = true)
        FamilySupport.useSessionForTest(r)
        try {
            val got = mutableListOf<Int>()
            var now = 50_000L
            FamilySupport.keyClock = { now }
            FamilySupport.filterKey(back(KeyEvent.ACTION_DOWN, 0)) { got += it.action; true }
            now += 2_000L
            FamilySupport.filterKey(back(KeyEvent.ACTION_UP, 0)) { got += it.action; true }
            runCurrent()
            assertTrue(got.isEmpty())
            assertTrue(r.state.value is SupportState.Ended)
        } finally { FamilySupport.useSessionForTest(null); FamilySupport.keyClock = { android.os.SystemClock.uptimeMillis() } }
    }

    /** The helper saw "Guide runs until Jan 21, 1970": guide times stored in seconds. */
    @Test
    fun guideTimesInSecondsBecomeMilliseconds() {
        assertEquals(1_766_150_000_000L, AndroidSupportExecutor.epochMs(1_766_150_000L))
        assertEquals(1_766_150_000_000L, AndroidSupportExecutor.epochMs(1_766_150_000_000L))
        assertEquals(0L, AndroidSupportExecutor.epochMs(0L))
    }

    /** Car head units stamp their keys with time 0: a quick press must still only go back. */
    @Test
    fun aQuickBackStampedWithTimeZeroDoesNotEndHelp() = runTest {
        val w = World(this)
        val (r, _) = connected(w, withControl = true)
        FamilySupport.useSessionForTest(r)
        try {
            var now = 90_000_000L
            FamilySupport.keyClock = { now }
            val got = mutableListOf<Int>()
            // Down at time 0 and up stamped hours later, but really let go 120 ms after it arrived.
            FamilySupport.filterKey(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0)) { got += it.action; true }
            now += 120L
            FamilySupport.filterKey(KeyEvent(0L, 90_000_000L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0)) { got += it.action; true }
            runCurrent()
            assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), got)
            assertTrue(r.state.value is SupportState.Live)
        } finally { FamilySupport.useSessionForTest(null); FamilySupport.keyClock = { android.os.SystemClock.uptimeMillis() } }
    }


    @Test
    fun whileHelpedAShortBackStillReachesTheScreen() = runTest {
        val w = World(this)
        val (r, _) = connected(w, withControl = true)
        FamilySupport.useSessionForTest(r)
        try {
            val got = mutableListOf<Int>()
            assertTrue(FamilySupport.filterKey(back(KeyEvent.ACTION_DOWN, 0)) { got += it.action; true })
            assertTrue(got.isEmpty()) // nothing acts on it before they let go
            FamilySupport.filterKey(back(KeyEvent.ACTION_UP, 0)) { got += it.action; true }
            assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), got)
            assertTrue(r.state.value is SupportState.Live)
        } finally { FamilySupport.useSessionForTest(null) }
    }

    @Test
    fun holdingBackEndsHelpAndTheScreenNeverSeesIt() = runTest {
        val w = World(this)
        val (r, _) = connected(w, withControl = true)
        FamilySupport.useSessionForTest(r)
        try {
            val got = mutableListOf<Int>()
            for (n in 0..14) FamilySupport.filterKey(back(KeyEvent.ACTION_DOWN, n)) { got += it.action; true }
            FamilySupport.filterKey(back(KeyEvent.ACTION_UP, 0)) { got += it.action; true }
            runCurrent()
            assertTrue(got.isEmpty())
            assertTrue(r.state.value is SupportState.Ended)
        } finally { FamilySupport.useSessionForTest(null) }
    }

    @Test
    fun withoutHelpBackGoesStraightThrough() {
        FamilySupport.useSessionForTest(null)
        val got = mutableListOf<Int>()
        FamilySupport.filterKey(back(KeyEvent.ACTION_DOWN, 0)) { got += it.action; true }
        assertEquals(listOf(KeyEvent.ACTION_DOWN), got)
    }

    @Test
    fun allowWithControlSendsTheScreenAndKeysWork() = runTest {
        val w = World(this)
        val (r, h) = connected(w, withControl = true)
        assertTrue(r.control.value && h.control.value)
        assertEquals(2, h.screen.value!!.items.size)
        assertTrue(h.key(SupportKey.DOWN))
        runCurrent()
        assertEquals(listOf(SupportKey.DOWN), w.exec.pressed)
        advanceTimeBy(SupportSession.SCREEN_MS + 10)
        runCurrent()
        assertEquals(w.exec.screenId, h.screen.value!!.id)
        assertTrue(w.exec.ran.isEmpty())
    }

    @Test
    fun askingForRemoteControlNeedsTheirYes() = runTest {
        val w = World(this)
        val (r, h) = connected(w, withControl = false)
        h.ask(SupportAction.REMOTE_CONTROL)
        runCurrent()
        assertFalse(h.control.value)
        r.answer(r.pendingAsk.value!!, yes = true)
        runCurrent()
        assertTrue(h.control.value)
        assertTrue("not run as an ordinary action", w.exec.ran.isEmpty())
    }

    @Test
    fun withRemoteControlASimpleFixRunsWithoutAQuestion() = runTest {
        val w = World(this)
        val (r, h) = connected(w, withControl = true)
        assertTrue(h.ask(SupportAction.REFRESH_GUIDE))
        runCurrent()
        assertNull(r.pendingAsk.value)
        assertEquals(listOf(SupportAction.REFRESH_GUIDE), w.exec.ran)
        assertTrue(h.log.value.any { it.text.startsWith("Refresh TV guide") && it.ok == true })
    }

    @Test
    fun withRemoteControlEveryFixRunsWithoutAQuestion() = runTest {
        val w = World(this)
        val (r, h) = connected(w, withControl = true)
        val fixes = SupportAction.entries.filter { it.simpleFix }
        for (a in fixes) {
            assertTrue(h.ask(a))
            runCurrent()
            assertNull(r.pendingAsk.value)
        }
        assertEquals(fixes, w.exec.ran)
    }

    @Test
    fun savingATrustedHelperAlwaysAsksAndBothSidesGetTheSameSecret() = runTest {
        val w = World(this)
        val (r, h) = connected(w, withControl = true)
        assertTrue(h.ask(SupportAction.REMEMBER_HELPER))
        runCurrent()
        val ask = r.pendingAsk.value
        assertEquals(SupportAction.REMEMBER_HELPER, ask?.action)
        assertNull(r.paired.value)
        assertNull(h.paired.value)
        r.answer(ask!!, yes = true)
        runCurrent()
        val secret = r.paired.value
        assertTrue(TrustedHelp.isSecret(secret))
        assertEquals(secret, h.paired.value)
        assertTrue(w.exec.ran.isEmpty())
    }

    @Test
    fun aNoToSavingLeavesNothingPaired() = runTest {
        val w = World(this)
        val (r, h) = connected(w, withControl = false)
        h.ask(SupportAction.REMEMBER_HELPER)
        runCurrent()
        r.answer(r.pendingAsk.value!!, yes = false)
        runCurrent()
        assertNull(r.paired.value)
        assertNull(h.paired.value)
    }

    @Test
    fun aHelperCannotSendAPairingSecret() {
        val m = SupportMessage.Pair("ab".repeat(32))
        val json = m.toJson()
        assertNull(SupportMessage.parse(json, from = 'h'))
        assertEquals(m, SupportMessage.parse(json, from = 'r'))
        assertNull(SupportMessage.parse(SupportMessage.Pair("xyz").toJson(), from = 'r'))
    }

    @Test
    fun withoutRemoteControlASimpleFixStillAsks() = runTest {
        val w = World(this)
        val (r, h) = connected(w, withControl = false)
        h.ask(SupportAction.REFRESH_GUIDE)
        runCurrent()
        assertEquals(SupportAction.REFRESH_GUIDE, r.pendingAsk.value?.action)
        assertTrue(w.exec.ran.isEmpty())
    }

    @Test
    fun aRiskyItemNeedsTheirYes() = runTest {
        val w = World(this)
        val (r, h) = connected(w, withControl = true)
        assertTrue(h.tap(1))
        runCurrent()
        val press = r.pendingPress.value!!
        assertEquals("Log out", press.label)
        assertTrue(w.exec.confirmed.isEmpty())
        assertTrue(h.log.value.any { it.text.contains("needs their yes") })
        r.answerPress(press, yes = false)
        runCurrent()
        assertTrue(w.exec.confirmed.isEmpty())
        assertTrue(h.log.value.any { it.text.contains("said no") })
        h.tap(1)
        runCurrent()
        r.answerPress(r.pendingPress.value!!, yes = true)
        runCurrent()
        assertEquals(listOf("tok1"), w.exec.confirmed)
    }

    @Test
    fun turningItOffStopsKeysAtOnce() = runTest {
        val w = World(this)
        val (r, h) = connected(w, withControl = true)
        r.setControl(false)
        // The helper hasn't heard yet and presses anyway: the person's device refuses it.
        assertTrue(h.key(SupportKey.OK))
        runCurrent()
        assertTrue(w.exec.pressed.isEmpty())
        assertFalse(h.control.value)
        assertFalse(h.key(SupportKey.OK))
        assertTrue(h.log.value.any { it.text.contains("Remote control is off") })
    }

    @Test
    fun theHelperCanHandControlBackButNotTakeIt() = runTest {
        val w = World(this)
        val (r, h) = connected(w, withControl = true)
        h.stopControl()
        runCurrent()
        assertFalse(r.control.value)
        assertNull(SupportMessage.parse("""{"t":"control","on":true}""", 'h'))
        assertNotNull(SupportMessage.parse("""{"t":"control","on":false}""", 'h'))
    }

    @Test
    fun keysAreRateLimited() = runTest {
        val w = World(this)
        val (_, h) = connected(w, withControl = true)
        repeat(20) { h.key(SupportKey.DOWN) }
        runCurrent()
        assertTrue(w.exec.pressed.size <= SupportSession.MAX_KEYS_PER_SECOND)
    }

    @Test
    fun endingStopsControl() = runTest {
        val w = World(this)
        val (r, h) = connected(w, withControl = true)
        r.end()
        runCurrent()
        assertFalse(r.control.value)
        assertFalse(h.control.value)
        assertFalse(h.key(SupportKey.UP))
    }

    @Test
    fun remoteMessagesOnlyFromTheRightSide() {
        assertNotNull(SupportMessage.parse("""{"t":"key","k":"up"}""", 'h'))
        assertNull(SupportMessage.parse("""{"t":"key","k":"up"}""", 'r'))
        assertNull(SupportMessage.parse("""{"t":"key","k":"text:hunter2"}""", 'h'))
        assertNull(SupportMessage.parse("""{"t":"key","k":"home"}""", 'h'))
        assertNull(SupportMessage.parse("""{"t":"tap","s":1,"i":999}""", 'h'))
        assertNull(SupportMessage.parse("""{"t":"tap","s":1,"i":0}""", 'r'))
        assertNull(SupportMessage.parse("""{"t":"screen","screen":{}}""", 'h'))
        assertNull(SupportMessage.parse("""{"t":"refused","text":"x"}""", 'h'))
    }

    @Test
    fun aLockedScreenCarriesNoItemsAndLabelsAreCleaned() {
        val o = JSONObject("""{"id":3,"name":"Login","lock":"Their login screen is open.","items":[{"l":"joe","f":true}]}""")
        val locked = SupportScreen.fromJson(o)
        assertTrue(locked.items.isEmpty())
        val open = SupportScreen.fromJson(JSONObject(
            """{"id":4,"name":"Settings","lock":null,"items":[{"l":"Server http://line.example:8080/get.php?username=joe","f":false}]}"""))
        assertFalse(open.items.single().label.contains("line.example"))
        assertFalse(open.items.single().label.contains("joe"))
        assertNull(open.lock)
    }
}
