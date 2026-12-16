package com.iptvapp.sync

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.moviechannels.CustomChannel
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.handoff.HandoffCrypto
import com.iptvapp.handoff.MailboxEnvelope
import com.iptvapp.ui.moviechannels.MyChannelMailboxCheck
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/** Send to TV off Wi-Fi: My Channels left locked in the online mailbox and added by the TV. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MyChannelMailboxTest {
    private lateinit var db: IptvDatabase
    private lateinit var sync: LocalSyncManager
    private lateinit var mc: MovieChannels
    private val secret = "a".repeat(64)
    private val otherSecret = "b".repeat(64)
    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    /** An in-memory mailbox: box → item id → (item, expiry). */
    private class FakeStore : MailboxStore {
        val boxes = LinkedHashMap<String, LinkedHashMap<String, Pair<MailboxEnvelope.Item?, Long>>>()
        var failing = false
        override suspend fun put(box: String, item: MailboxEnvelope.Item, expiresAtMs: Long) {
            if (failing) throw java.io.IOException("offline")
            boxes.getOrPut(box) { LinkedHashMap() }[item.id] = item to expiresAtMs
        }
        override suspend fun list(box: String, limit: Int): List<Pair<String, MailboxEnvelope.Item?>> {
            if (failing) throw java.io.IOException("offline")
            return boxes[box].orEmpty().entries.take(limit).map { it.key to it.value.first }
        }
        override suspend fun delete(box: String, id: String) { boxes[box]?.remove(id) }
        fun count() = boxes.values.sumOf { it.size }
    }
    private val store = FakeStore()

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        val client = OkHttpClient()
        val api = Retrofit.Builder().baseUrl("http://localhost/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build()
            .create(XtreamApiService::class.java)
        val prefs = PreferencesManager(context)
        runBlocking { prefs.saveCredentials("http://provider.test", "user1", "secret-pass") }
        val repo = XtreamRepository(api, db, prefs, client)
        mc = MovieChannels(context, repo)
        sync = LocalSyncManager(db, prefs, repo, com.iptvapp.data.smart.SmartChannelStore(db, repo), mc)
        sync.useMailboxStore(store)
        runBlocking { mc.updateCustom { emptyList() } }
    }

    @After
    fun tearDown() = db.close()

    private fun myChannel(name: String) = CustomChannel(CustomChannel.newId(), name, picks = listOf("v1", "v2"), categoryIds = listOf("5"))

    @Test
    fun theMailboxNameAndLockComeFromThePairingOnly() {
        val box = MailboxEnvelope.boxId(secret)
        assertTrue(box.matches(Regex("^[0-9a-f]{64}$")))
        assertEquals(box, MailboxEnvelope.boxId(secret))
        assertNotEquals(box, MailboxEnvelope.boxId(otherSecret))
        // Not the secret itself, nor the provider tag made from it.
        assertNotEquals(secret, box)
        val payload = JSONObject().put("customChannelSingle", JSONObject().put("name", "Bond Night"))
        val item = MailboxEnvelope.seal(secret, payload, now)!!
        assertTrue(item.id.matches(Regex("^[0-9a-f]{32}$")))
        assertTrue(item.nonceHex.matches(Regex("^[0-9a-f]{24}$")))
        assertFalse(item.cipherHex.contains(HandoffCrypto.bytesToHex("Bond Night".toByteArray())))
        assertEquals("Bond Night", MailboxEnvelope.open(secret, item, now + day)!!.getJSONObject("customChannelSingle").getString("name"))
    }

    @Test
    fun aChangedMovedForeignOrOldItemDoesNotOpen() {
        val item = MailboxEnvelope.seal(secret, JSONObject().put("customChannelSingle", JSONObject()), now)!!
        assertNull("another pairing", MailboxEnvelope.open(otherSecret, item, now))
        val flipped = item.cipherHex.replaceRange(0, 1, if (item.cipherHex[0] == '0') "1" else "0")
        assertNull("changed", MailboxEnvelope.open(secret, item.copy(cipherHex = flipped), now))
        assertNull("moved to another item", MailboxEnvelope.open(secret, item.copy(id = "f".repeat(32)), now))
        assertNull("re-dated", MailboxEnvelope.open(secret, item.copy(sentAtMs = now - 1), now))
        assertNull("over a week old", MailboxEnvelope.open(secret, item, now + 8 * day))
        assertNotNull("six days is fine", MailboxEnvelope.open(secret, item, now + 6 * day))
        assertNull("sent more than a day ahead", MailboxEnvelope.open(secret, item, now - 2 * day))
    }

    @Test
    fun onlyOneOfMyChannelsTravelsByMailbox() {
        val full = JSONObject().put("device", "Pixel").put("favoriteChannelIds", org.json.JSONArray().put(1))
            .put("customChannels", org.json.JSONArray()).put("customChannelSingle", JSONObject().put("name", "x"))
            .put("customChannelPickNames", JSONObject())
        val kept = MailboxEnvelope.onlyMyChannel(full)!!
        assertEquals(setOf("device", "customChannelSingle", "customChannelPickNames"), kept.keys().asSequence().toSet())
        assertNull(MailboxEnvelope.onlyMyChannel(JSONObject().put("favoriteChannelIds", org.json.JSONArray())))
        // Too big to fit under Firestore's limit once locked.
        val huge = JSONObject().put("customChannelSingle", JSONObject().put("name", "x".repeat(MailboxEnvelope.MAX_PLAIN_BYTES)))
        assertNull(MailboxEnvelope.seal(secret, huge, now))
    }

    @Test
    fun aChannelSentOffWifiArrivesOnTheTvAndLeavesTheMailbox() = runBlocking {
        val saved = mc.saveCustom(myChannel("Bond Night"))!!
        val sent = sync.mailCustomChannel("Living room", secret, saved, now)
        assertTrue(sent.message, sent.success)
        assertTrue(sent.queued)
        assertEquals("Sent \"Bond Night\". It appears on Living room the next time MKTV is open there.", sent.message)
        assertEquals(1, store.count())
        // Nothing readable is stored: no name, logins or provider address.
        val stored = store.boxes[MailboxEnvelope.boxId(secret)]!!.values.single()
        val text = stored.first.toString()
        for (s in listOf("Bond Night", "secret-pass", "user1", "provider.test")) assertFalse(text.contains(s))
        assertTrue(stored.second <= now + MailboxEnvelope.MAX_AGE_MS)

        // The TV hasn't got it yet; it checks its mailbox.
        mc.updateCustom { emptyList() }
        val results = sync.collectMailbox(listOf(otherSecret, secret), now + 60_000)
        assertEquals(1, results.size)
        assertTrue(results[0].message, results[0].message.startsWith("Added \"Bond Night\""))
        assertEquals(listOf(saved.id), mc.customDefinitions().map { it.id })
        assertEquals(0, store.count())
        assertTrue(sync.collectMailbox(listOf(secret), now + 120_000).isEmpty())
    }

    @Test
    fun junkAndForeignItemsAreDeletedUnread() = runBlocking {
        val box = MailboxEnvelope.boxId(secret)
        // Locked for another pairing but left in this box, unreadable fields, and a week-old one.
        val foreign = MailboxEnvelope.seal(otherSecret, JSONObject().put("customChannelSingle", myChannel("Not mine").toJson()), now)!!
        val old = MailboxEnvelope.seal(secret, JSONObject().put("customChannelSingle", myChannel("Old").toJson()), now - 8 * day)!!
        store.boxes[box] = linkedMapOf(foreign.id to (foreign to 0L), "0".repeat(32) to (null to 0L), old.id to (old to 0L))
        // A favorites sync dressed up as a mailbox item: favorites aren't applied, nor is the channel missing.
        val favorites = MailboxEnvelope.seal(secret, JSONObject().put("favoriteChannelIds", org.json.JSONArray().put(10)), now)!!
        store.boxes[box]!![favorites.id] = favorites to 0L
        assertTrue(sync.collectMailbox(listOf(secret), now).isEmpty())
        assertEquals(0, store.count())
        assertTrue(mc.customDefinitions().isEmpty())
    }

    @Test
    fun aChannelTheTvFailedToAddStaysForTheNextCheck() = runBlocking {
        val saved = mc.saveCustom(myChannel("Bond Night"))!!
        assertTrue(sync.mailCustomChannel("Living room", secret, saved, now).success)
        // The TV's database fails while adding it: kept, and nothing shown.
        db.close()
        assertTrue(sync.collectMailbox(listOf(secret), now).isEmpty())
        assertEquals(1, store.count())
    }

    @Test
    fun offlineSaysSoAndTheTvCarriesOn() = runBlocking {
        store.failing = true
        val saved = mc.saveCustom(myChannel("Bond Night"))!!
        val res = sync.mailCustomChannel("Living room", secret, saved, now)
        assertFalse(res.success)
        assertFalse(res.queued)
        assertEquals("Couldn't reach Living room or the internet. Try again when this phone is online.", res.message)
        assertTrue(sync.collectMailbox(listOf(secret), now).isEmpty())
    }

    @Test
    fun theTvChecksOnComingUpAndEveryFiveMinutes() {
        val minute = 60_000L
        assertTrue(MyChannelMailboxCheck.due(now, 0L, comingUp = true))
        assertFalse(MyChannelMailboxCheck.due(now, now - 30_000, comingUp = true))
        assertTrue(MyChannelMailboxCheck.due(now, now - minute, comingUp = true))
        assertFalse(MyChannelMailboxCheck.due(now, now - 4 * minute, comingUp = false))
        assertTrue(MyChannelMailboxCheck.due(now, now - 5 * minute, comingUp = false))
        // Clock set back.
        assertTrue(MyChannelMailboxCheck.due(now, now + minute, comingUp = false))
    }
}
