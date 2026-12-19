package com.iptvapp.support

import android.app.Application
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Family Support from code to goodbye, both sides, against a rules-checking memory store. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SupportSessionTest {

    private class FakeExecutor : SupportExecutor {
        val ran = mutableListOf<SupportAction>()
        var reports = 0
        override suspend fun report(): SupportReport { reports++; return SupportSecurityTest.sampleReport() }
        override suspend fun run(action: SupportAction): Pair<Boolean, String> {
            ran += action
            return true to "Guide refresh started."
        }
    }

    private class World(val scope: TestScope) {
        val base = 1_800_000_000_000L
        val clock = { base + scope.testScheduler.currentTime }
        val db = MemorySupportDb(clock)
        val granny = db.device("granny")
        val mike = db.device("mike")
        val mallory = db.device("mallory")
        val exec = FakeExecutor()
    }

    private suspend fun TestScope.connected(w: World): Pair<SupportSession, SupportSession> {
        val r = SupportSession.getHelp(w.granny, backgroundScope, w.clock, w.exec)
        val code = (r.state.value as SupportState.ShowingCode).code
        val (h, join) = SupportSession.helpSomeone(w.mike, backgroundScope, w.clock, code, "Mike")
        assertEquals(SupportSession.Join.OK, join)
        runCurrent()
        val asked = r.state.value as SupportState.Asked
        assertEquals("MKTV rep", asked.helperName) // whatever name the helper's app sent
        assertEquals((h!!.state.value as SupportState.Waiting).checkNumber, asked.checkNumber)
        r.allow()
        runCurrent()
        assertTrue(r.isLive)
        assertTrue(h.isLive)
        return r to h
    }

    @Test
    fun theHelperSeesTheReportOnlyAfterThePersonAllowsIt() = runTest {
        val w = World(this)
        val r = SupportSession.getHelp(w.granny, backgroundScope, w.clock, w.exec)
        val code = (r.state.value as SupportState.ShowingCode).code
        val (h, _) = SupportSession.helpSomeone(w.mike, backgroundScope, w.clock, code, "Mike")
        runCurrent()
        assertTrue(r.state.value is SupportState.Asked)
        assertNull(h!!.report.value)
        assertEquals(0, w.exec.reports)
        assertFalse(h.ask(SupportAction.REFRESH_GUIDE))
        r.allow()
        runCurrent()
        assertNotNull(h.report.value)
        assertEquals("NVIDIA SHIELD Android TV", h.report.value!!.device)
    }

    @Test
    fun everyActionWaitsForTheirYes() = runTest {
        val w = World(this)
        val (r, h) = connected(w)
        assertTrue(h.ask(SupportAction.REFRESH_GUIDE))
        assertFalse("one question at a time", h.ask(SupportAction.REFRESH_CHANNELS))
        runCurrent()
        val ask = r.pendingAsk.value!!
        assertEquals(SupportAction.REFRESH_GUIDE, ask.action)
        assertTrue(w.exec.ran.isEmpty())
        r.answer(ask, yes = true)
        runCurrent()
        assertEquals(listOf(SupportAction.REFRESH_GUIDE), w.exec.ran)
        assertTrue(h.awaiting.value.isEmpty())
        assertTrue(h.log.value.any { it.ok == true && it.text.contains("Guide refresh started") })
    }

    @Test
    fun aDeclinedActionDoesNothing() = runTest {
        val w = World(this)
        val (r, h) = connected(w)
        h.ask(SupportAction.RECONNECT_STREAM)
        runCurrent()
        r.answer(r.pendingAsk.value!!, yes = false)
        runCurrent()
        assertTrue(w.exec.ran.isEmpty())
        assertTrue(h.log.value.last().text.contains("they said no"))
        assertTrue(h.ask(SupportAction.CONNECTION_TEST))
    }

    @Test
    fun anUnansweredQuestionCanBeAskedAgainLater() = runTest {
        val w = World(this)
        val (r, h) = connected(w)
        h.ask(SupportAction.REFRESH_GUIDE)
        runCurrent()
        advanceTimeBy(SupportSession.ANSWER_MS + 2_000)
        runCurrent()
        assertTrue(h.awaiting.value.isEmpty())
        // The person's screen dropped the old question too, so the new one reaches them.
        assertTrue(h.ask(SupportAction.REFRESH_CHANNELS))
        runCurrent()
        assertEquals(SupportAction.REFRESH_CHANNELS, r.pendingAsk.value?.action)
        assertTrue(h.log.value.any { it.text.contains("no answer in time") })
    }

    @Test
    fun aReplayedOrForgedMessageIsIgnored() = runTest {
        val w = World(this)
        val (r, h) = connected(w)
        val sid = w.db.docs.value.keys.single()
        h.ask(SupportAction.REFRESH_GUIDE)
        runCurrent()
        val sent = w.db.sent.last { it.wire.from == 'h' && it.wire.cipherHex.length > 100 }
        r.answer(r.pendingAsk.value!!, yes = true)
        runCurrent()
        assertEquals(1, w.exec.ran.size)
        // The same envelope again (straight into the database, past the rules).
        w.db.msgs.value = w.db.msgs.value + (sid to (w.db.msgs.value[sid].orEmpty() + (sent.wire.id to sent)))
        runCurrent()
        assertNull(r.pendingAsk.value)
        // A forged one with a higher number but no valid lock.
        val forged = sent.wire.copy(id = "f".repeat(32), seq = 999)
        w.db.msgs.value = w.db.msgs.value + (sid to (w.db.msgs.value[sid].orEmpty() + (forged.id to MemorySupportDb.Msg(forged, sent.expiresAtMs))))
        runCurrent()
        assertNull(r.pendingAsk.value)
        assertEquals(1, w.exec.ran.size)
    }

    @Test
    fun declineLeavesNobodyConnected() = runTest {
        val w = World(this)
        val r = SupportSession.getHelp(w.granny, backgroundScope, w.clock, w.exec)
        val (h, _) = SupportSession.helpSomeone(w.mike, backgroundScope, w.clock, (r.state.value as SupportState.ShowingCode).code, "Mike")
        runCurrent()
        r.decline()
        runCurrent()
        assertEquals(SupportState.Ended(EndReason.YOU_DECLINED), r.state.value)
        assertEquals(SupportState.Ended(EndReason.DECLINED), h!!.state.value)
        assertTrue(w.db.docs.value.isEmpty())
    }

    @Test
    fun wrongUsedAndExpiredCodesAreRefused() = runTest {
        val w = World(this)
        assertEquals(SupportSession.Join.BAD_CODE, SupportSession.helpSomeone(w.mike, backgroundScope, w.clock, "12345", "Mike").second)
        assertEquals(SupportSession.Join.NOT_FOUND, SupportSession.helpSomeone(w.mike, backgroundScope, w.clock, "123456789", "Mike").second)
        val r = SupportSession.getHelp(w.granny, backgroundScope, w.clock, w.exec)
        val code = (r.state.value as SupportState.ShowingCode).code
        assertEquals(SupportSession.Join.OK, SupportSession.helpSomeone(w.mike, backgroundScope, w.clock, code, "Mike").second)
        assertEquals(SupportSession.Join.USED, SupportSession.helpSomeone(w.mallory, backgroundScope, w.clock, code, "Mallory").second)
        val sidUsed = SupportCrypto.sessionId(code)
        assertFalse(w.mallory.claim(sidUsed, w.mallory.tag, SupportCrypto.publicHex(SupportCrypto.newKeyPair()), "ab".repeat(40), w.clock() + 60_000))

        val r2 = SupportSession.getHelp(w.granny, backgroundScope, w.clock, w.exec)
        val code2 = (r2.state.value as SupportState.ShowingCode).code
        advanceTimeBy(SupportSession.CODE_MS + 2_000)
        runCurrent()
        assertEquals(SupportState.Ended(EndReason.CODE_EXPIRED), r2.state.value)
        val late = SupportSession.helpSomeone(w.mike, backgroundScope, w.clock, code2, "Mike").second
        assertTrue(late == SupportSession.Join.NOT_FOUND || late == SupportSession.Join.EXPIRED || late == SupportSession.Join.USED)
    }

    @Test
    fun theSessionRunsOutByItself() = runTest {
        val w = World(this)
        val (r, h) = connected(w)
        advanceTimeBy(SupportSession.LIVE_MS + 2_000)
        runCurrent()
        assertTrue(r.isOver)
        assertTrue(h.isOver)
        assertTrue(w.db.docs.value.isEmpty())
    }

    @Test
    fun eitherSideCanEndIt() = runTest {
        val w = World(this)
        val (r, h) = connected(w)
        h.end()
        runCurrent()
        assertEquals(SupportState.Ended(EndReason.YOU_ENDED), h.state.value)
        assertEquals(SupportState.Ended(EndReason.OTHER_ENDED), r.state.value)
        assertTrue("the person's device clears it away", w.db.docs.value.isEmpty())

        val (r2, h2) = connected(w)
        r2.end()
        runCurrent()
        assertEquals(SupportState.Ended(EndReason.OTHER_ENDED), h2.state.value)
        assertFalse(h2.ask(SupportAction.REFRESH_GUIDE))
    }

    @Test
    fun anOutsiderCanNeitherReadNorSend() = runTest {
        val w = World(this)
        val (r, h) = connected(w)
        val sid = w.db.docs.value.keys.single()
        h.note("Hello")
        runCurrent()
        val seen = mutableListOf<List<SupportCrypto.Wire>>()
        val job = backgroundScope.launch { w.mallory.inbox(sid).collect { seen += it.value } }
        runCurrent()
        assertTrue(seen.all { it.isEmpty() })
        job.cancel()
        val fake = SupportCrypto.seal(ByteArray(32), sid, 'h', 50, """{"t":"ask","id":"0123abcd","a":"refresh_guide"}""", w.clock())
        assertTrue(runCatching { w.mallory.send(sid, fake, w.clock() + 1000) }.isFailure)
        assertTrue(runCatching { w.mallory.close(sid) }.isFailure)
        assertTrue(r.isLive)
        assertNull(r.pendingAsk.value)
    }

    @Test
    fun notesArriveCleaned() = runTest {
        val w = World(this)
        val (r, h) = connected(w)
        assertTrue(h.note("Go to http://line.example:8080/get.php?username=joe&password=x and press OK"))
        runCurrent()
        val note = r.notes.value.single()
        assertFalse(note, note.contains("line.example") || note.contains("joe"))
        assertTrue(note.contains("press OK"))
        r.dismissNote()
        assertTrue(r.notes.value.isEmpty())
    }

    @Test
    fun aDroppedConnectionIsNoticed() = runTest {
        val w = World(this)
        val (r, h) = connected(w)
        w.granny.offline.value = true
        runCurrent()
        assertTrue(r.offline.value)
        advanceTimeBy(SupportSession.QUIET_MS + 5_000)
        runCurrent()
        assertTrue(h.peerQuiet.value)
        w.granny.offline.value = false
        advanceTimeBy(SupportSession.PING_MS + 2_000)
        runCurrent()
        assertFalse(r.offline.value)
        assertFalse(h.peerQuiet.value)
        assertTrue(r.isLive && h.isLive)
    }

    @Test
    fun aHelperOfflineIsToldTheirRequestDidNotGo() = runTest {
        val w = World(this)
        val (_, h) = connected(w)
        w.mike.offline.value = true
        assertTrue(h.ask(SupportAction.REFRESH_GUIDE))
        runCurrent()
        assertTrue(h.awaiting.value.isEmpty())
        assertTrue(h.log.value.last().text.contains("Couldn't send"))
    }

}
