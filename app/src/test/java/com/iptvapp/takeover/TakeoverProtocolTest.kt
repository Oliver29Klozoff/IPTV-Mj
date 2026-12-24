package com.iptvapp.takeover

import com.iptvapp.handoff.MailboxEnvelope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The mailbox, in memory. Keeps everything that was ever put in it, to be looked through. */
class MemoryTakeoverStore : TakeoverStore {
    private val boxes = MutableStateFlow<Map<String, List<MailboxEnvelope.Item>>>(emptyMap())
    val ever: MutableList<Pair<String, MailboxEnvelope.Item>> = java.util.concurrent.CopyOnWriteArrayList()
    val left get() = boxes.value.values.sumOf { it.size }
    override suspend fun put(box: String, item: MailboxEnvelope.Item, expiresAtMs: Long) {
        ever += box to item
        boxes.update { it + (box to it[box].orEmpty() + item) }
    }
    override fun watch(box: String): Flow<List<MailboxEnvelope.Item>> = boxes.map { it[box].orEmpty() }.distinctUntilChanged()
    override suspend fun delete(box: String, id: String) = boxes.update { it + (box to it[box].orEmpty().filter { i -> i.id != id }) }
}

/** Two MKTVs with one login: who has it, and what it takes to get it. */
@OptIn(ExperimentalCoroutinesApi::class)
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class TakeoverProtocolTest {
    private val store = MemoryTakeoverStore()
    private val login = StreamLogin(-1, "http://tv.example.com:8080/", "ellery", "s3cret-pass")
    private val phone = Me("a".repeat(32), "Pixel")
    private val tv = Me("b".repeat(32), "Living Room TV")
    private val asked = ArrayList<String>()
    private val stopped = ArrayList<String>()

    private fun TestScope.holder(
        me: Me = tv, holding: () -> Holding = { Holding(watching = stopped.isEmpty(), recording = false) }, mayStop: suspend () -> Boolean = { true },
    ) = TakeoverHolder(store, backgroundScope, { me }, { holding() }, { asked += it; mayStop() }, { _, name -> stopped += name; true }, { currentTime })

    private fun TestScope.asker(me: Me = phone) = TakeoverAsker(store, backgroundScope, { me })

    @Test fun `a login is the same however its address was typed, and only then`() {
        assertEquals(login.secret, StreamLogin(3, "HTTP://TV.example.com:8080", "ellery", "s3cret-pass").secret)
        assertEquals(StreamLogin(0, "http://tv.example.com", "a", "b").secret, StreamLogin(0, "https://tv.example.com:443/", "a", "b").secret)
        assertNotEquals(login.secret, StreamLogin(-1, "http://tv.example.com:8080", "ellery", "other").secret)
        assertNotEquals(login.secret, StreamLogin(-1, "http://other.example.com:8080", "ellery", "s3cret-pass").secret)
    }

    @Test fun `it knows its own streams`() {
        for (kind in listOf("live", "movie", "series", "timeshift")) assertTrue(kind, login.plays("http://tv.example.com:8080/$kind/ellery/s3cret-pass/12.ts"))
        assertFalse(login.plays("http://tv.example.com:8080/live/ellery/other/12.ts"))
        assertFalse(login.plays("http://tv.example.com:80801/live/ellery/s3cret-pass/12.ts"))
        assertFalse(login.plays("http://127.0.0.1:9000/live/ellery/s3cret-pass/12.ts"))
        assertFalse(login.plays("file:///storage/recording.ts"))
        assertFalse(StreamLogin(0, "", "", "").plays("http://x/live///1.ts"))
    }

    @Test fun `the one watching is found by name, stops, and says so`() = runTest {
        holder().serve(listOf(login)); runCurrent()
        val inquiry = asker().look(login)
        assertEquals(listOf("Living Room TV"), inquiry.holders.map { it.name })
        assertTrue(inquiry.holders[0].watching)
        assertTrue("asking who it is stops nobody", stopped.isEmpty())
        assertEquals(Answer.STOPPED, asker().take(inquiry, inquiry.holders[0]))
        assertEquals(listOf("Pixel"), asked)
        assertEquals(listOf("Pixel"), stopped)
        // Nothing stays behind.
        advanceTimeBy(1_000)
        assertEquals(0, store.left)
    }

    @Test fun `keep watching keeps it`() = runTest {
        holder(mayStop = { delay(4_000); false }).serve(listOf(login)); runCurrent()
        val inquiry = asker().look(login)
        assertEquals(Answer.KEPT, asker().take(inquiry, inquiry.holders[0]))
        assertTrue(stopped.isEmpty())
    }

    @Test fun `the whole countdown fits in the wait for an answer`() = runTest {
        holder(mayStop = { delay(Takeover.COUNTDOWN_MS); true }).serve(listOf(login)); runCurrent()
        val inquiry = asker().look(login)
        assertEquals(Answer.STOPPED, asker().take(inquiry, inquiry.holders[0]))
    }

    @Test fun `a recording is named and never stopped`() = runTest {
        holder(holding = { Holding(watching = false, recording = true) }).serve(listOf(login)); runCurrent()
        val inquiry = asker().look(login)
        assertTrue(inquiry.holders[0].recording)
        assertEquals(Answer.RECORDING, asker().take(inquiry, inquiry.holders[0]))
        assertTrue(asked.isEmpty() && stopped.isEmpty())
    }

    @Test fun `nobody there, another login, and this device itself`() = runTest {
        val before = currentTime
        assertTrue(asker().look(login).holders.isEmpty())
        assertEquals(TakeoverAsker.LOOK_MS, currentTime - before)
        holder().serve(listOf(StreamLogin(0, "http://tv.example.com:8080", "someone", "else"))); runCurrent()
        assertTrue(asker().look(login).holders.isEmpty())
        holder(phone).serve(listOf(login)); runCurrent()
        assertTrue(asker().look(login).holders.isEmpty())
    }

    @Test fun `no answer once it is no longer in use`() = runTest {
        val h = holder()
        h.serve(listOf(login)); runCurrent()
        h.serve(emptyList()); runCurrent()
        assertTrue(asker().look(login).holders.isEmpty())
    }

    @Test fun `a message is good once, and a made-up one never`() = runTest {
        var plays = true
        val h = TakeoverHolder(store, backgroundScope, { tv }, { Holding(plays, false) }, { true }, { _, n -> stopped += n; true }, { currentTime })
        h.serve(listOf(login)); runCurrent()
        val inquiry = asker().look(login)
        val real = inquiry.holders[0]
        assertEquals(Answer.NONE, asker().take(inquiry, real.copy(pass = "0".repeat(32))))
        assertTrue(stopped.isEmpty())
        // The wrong guess used the pass up: it has to ask who it is again.
        assertEquals(Answer.NONE, asker().take(inquiry, real))
        val again = asker().look(login)
        assertEquals(Answer.STOPPED, asker().take(again, again.holders[0]))
        assertEquals(1, stopped.size)
        assertEquals(Answer.NONE, asker().take(again, again.holders[0]))
        assertEquals(1, stopped.size)
    }

    @Test fun `a pass runs out`() = runTest {
        holder().serve(listOf(login)); runCurrent()
        val inquiry = asker().look(login)
        advanceTimeBy(TakeoverHolder.PASS_MS + 1)
        assertEquals(Answer.NONE, asker().take(inquiry, inquiry.holders[0]))
        assertTrue(stopped.isEmpty())
    }

    @Test fun `no internet is the same as nobody`() = runTest {
        val broken = object : TakeoverStore {
            override suspend fun put(box: String, item: MailboxEnvelope.Item, expiresAtMs: Long) = error("offline")
            override fun watch(box: String): Flow<List<MailboxEnvelope.Item>> = error("offline")
            override suspend fun delete(box: String, id: String) = error("offline")
        }
        assertTrue(TakeoverAsker(broken, backgroundScope, { phone }).look(login).holders.isEmpty())
        TakeoverHolder(broken, backgroundScope, { tv }, { Holding(true, false) }, { true }, { _, _ -> true }, { currentTime }).serve(listOf(login))
        runCurrent()
    }

    @Test fun `the mailbox learns nothing`() = runTest {
        holder().serve(listOf(login)); runCurrent()
        val inquiry = asker().look(login)
        asker().take(inquiry, inquiry.holders[0])
        val stored = store.ever.joinToString("\n") { (box, i) -> "$box ${i.id} ${i.nonceHex} ${i.cipherHex}" }
        for (word in listOf("ellery", "s3cret", "example", "Pixel", "Living", login.secret)) {
            assertFalse(word, stored.contains(word, ignoreCase = true))
            assertFalse(word, stored.contains(word.toByteArray().joinToString("") { "%02x".format(it) }))
        }
        assertTrue(store.ever.all { (box, i) -> Regex("[0-9a-f]{64}").matches(box) && Regex("[0-9a-f]{32}").matches(i.id) })
        // Without the login, a message can't be made either.
        val other = MailboxEnvelope.seal("0".repeat(64), JSONObject().put("t", "who"), 0)!!
        assertEquals(null, MailboxEnvelope.open(TakeoverWire.askKey(login), other, 0))
    }
}
