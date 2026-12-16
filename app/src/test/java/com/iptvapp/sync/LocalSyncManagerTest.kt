package com.iptvapp.sync

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.home.TopFavorites
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.handoff.AppHandoffCatalog
import com.iptvapp.handoff.HandoffCrypto
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/** Wi-Fi favorites sync: no logins on the wire, and provider-specific ids only between the same provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LocalSyncManagerTest {
    private lateinit var db: IptvDatabase
    private lateinit var prefs: PreferencesManager
    private lateinit var sync: LocalSyncManager
    private lateinit var mc: com.iptvapp.data.moviechannels.MovieChannels
    private val token = "a".repeat(64)

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        val client = OkHttpClient()
        val api = Retrofit.Builder().baseUrl("http://localhost/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build()
            .create(XtreamApiService::class.java)
        prefs = PreferencesManager(context)
        runBlocking {
            prefs.saveCredentials("http://provider.test", "user1", "secret-pass")
            prefs.saveExtraServersWithNick(listOf(listOf("http://backup.test", "user2", "backup-pass", "Backup", "", "true", "xtream", "")))
            db.channelDao().upsertChannels(listOf(channel(10, "CNN"), channel(11, "ESPN"), channel(12, "HBO")))
            // The DataStore outlives each test; start every test from the same settings.
            prefs.setFavoriteLiveCategoryIds(emptySet())
            prefs.setTopFavoritesJson("")
        }
        val repo = XtreamRepository(api, db, prefs, client)
        sync = LocalSyncManager(db, prefs, repo, com.iptvapp.data.smart.SmartChannelStore(db, repo), com.iptvapp.data.moviechannels.MovieChannels(context, repo).also { mc = it })
    }

    @After
    fun tearDown() = db.close()

    private fun channel(id: Int, name: String, favorite: Boolean = false) = ChannelEntity(
        streamId = id, name = name, streamIcon = null, categoryId = "1", epgChannelId = null, tvArchive = 0,
        num = id, isFavorite = favorite
    )

    private fun tag(url: String, user: String) = HandoffCrypto.providerTag(token, AppHandoffCatalog.identity(url, user))

    private fun payload(primary: String, extra: String? = null, favorites: Map<Int, String>) = JSONObject().apply {
        put("device", "Pixel")
        put("providers", JSONObject().put("-1", primary).apply { if (extra != null) put("0", extra) })
        put("favoriteChannelIds", JSONArray(favorites.keys.toList()))
        put("channelNames", JSONObject(favorites.mapKeys { it.key.toString() }))
        put("favoriteCategoryIds", JSONArray(listOf("77")))
        // Slot 3 is a provider disabled on the sender: no tag, so it can't be trusted here.
        put("topFavorites", TopFavorites.toJson(TopFavorites.State(listOf(TopFavorites.ref(-1, 10), TopFavorites.ref(0, 500), TopFavorites.ref(3, 77)))))
    }

    @Test
    fun payloadCarriesNoLoginOrServerAddress() = runBlocking {
        db.channelDao().setFavorite(10, true)
        val text = sync.buildSyncPayload(token).toString()
        for (secret in listOf("secret-pass", "backup-pass", "user1", "user2", "provider.test", "backup.test")) {
            assertFalse("payload leaks $secret", text.contains(secret))
        }
        val providers = JSONObject(text).getJSONObject("providers")
        assertEquals(tag("http://provider.test", "user1"), providers.getString("-1"))
        assertEquals(tag("http://backup.test", "user2"), providers.getString("0"))
    }

    @Test
    fun sameProviderAppliesById() = runBlocking {
        val p = payload(tag("http://provider.test", "user1"), tag("http://backup.test", "user2"), mapOf(11 to "ESPN"))
        val result = sync.applySyncPayload(p, token)
        assertTrue(result.success)
        assertEquals(listOf(11), db.channelDao().getFavoriteChannelIds())
        assertTrue("77" in prefs.favoriteLiveCategoryIds.first())
        // Top Favorites on verified providers only: the disabled slot 3 entry is dropped.
        assertEquals(listOf(TopFavorites.ref(-1, 10), TopFavorites.ref(0, 500)), TopFavorites.parse(prefs.topFavoritesJson.first()).items)
    }

    @Test
    fun differentProviderMatchesByExactNameOnly() = runBlocking {
        // Id 10 is CNN here but "Fox" on the sender: it must not become a favorite. HBO's id is
        // unknown here, so it's found by name; "ESP" is no exact name and is skipped.
        val p = payload("someone-elses-tag", favorites = mapOf(10 to "Fox", 999 to "HBO", 998 to "ESP"))
        val result = sync.applySyncPayload(p, token)
        assertTrue(result.success)
        assertEquals(listOf(12), db.channelDao().getFavoriteChannelIds())
        assertFalse("77" in prefs.favoriteLiveCategoryIds.first())
        assertEquals("", prefs.topFavoritesJson.first())
    }

    private fun merged(id: Int, name: String, favorite: Boolean = false) = com.iptvapp.data.local.entities.MergedChannelEntity(
        serverIndex = 0, streamId = id, name = name, streamIcon = null, num = id, serverNickname = "Backup",
        categoryId = "1", categoryName = "News", isFavorite = favorite
    )

    @Test
    fun otherProvidersFavoritesTravelByProviderTag() = runBlocking {
        db.mergedChannelDao().upsertAll(listOf(merged(500, "BBC", favorite = true), merged(501, "Sky")))
        val sent = sync.buildSyncPayload(token)
        val extras = sent.getJSONArray("extraFavorites")
        assertEquals(1, extras.length())
        assertEquals(tag("http://backup.test", "user2"), extras.getJSONObject(0).getString("p"))
        assertFalse(sent.toString().contains("backup-pass"))

        // Arrives on a device with the same backup provider: favorited by id there.
        db.mergedChannelDao().setFavorite(0, 500, false)
        val p = payload(tag("http://provider.test", "user1"), tag("http://backup.test", "user2"), emptyMap())
            .put("extraFavorites", JSONArray()
                .put(JSONObject().put("p", tag("http://backup.test", "user2")).put("i", 501).put("n", "Sky"))
                .put(JSONObject().put("p", "unknown-provider").put("i", 500).put("n", "BBC")))
        assertTrue(sync.applySyncPayload(p, token).success)
        assertEquals(listOf(501), db.mergedChannelDao().getAllFavorites().first().map { it.streamId })
    }

    @Test
    fun extraFavoriteLandsOnThisDevicesMainProviderWhenTagsMatch() = runBlocking {
        // On the sender this provider is an extra; here it's the main one.
        val p = payload("someone-elses-tag", favorites = emptyMap())
            .put("extraFavorites", JSONArray().put(JSONObject().put("p", tag("http://provider.test", "user1")).put("i", 11).put("n", "ESPN")))
        assertTrue(sync.applySyncPayload(p, token).success)
        assertEquals(listOf(11), db.channelDao().getFavoriteChannelIds())
    }

    @Test
    fun sendersMainProviderThatIsAnExtraHereGoesThereById() = runBlocking {
        // The sender's main provider is this device's backup. Its "CNN" (id 500) must land on the
        // backup's id 500, not on this device's main-provider CNN (id 10) by name.
        db.mergedChannelDao().upsertAll(listOf(merged(500, "CNN")))
        val p = payload(tag("http://backup.test", "user2"), favorites = mapOf(500 to "CNN"))
        val result = sync.applySyncPayload(p, token)
        assertTrue(result.success)
        assertEquals(emptyList<Int>(), db.channelDao().getFavoriteChannelIds())
        assertEquals(listOf(500), db.mergedChannelDao().getAllFavorites().first().map { it.streamId })
        assertFalse(result.message.contains("matched by name"))
    }

    @Test
    fun playOnTvResolvesTheExactChannelOnlyOnTheSameProvider() = runBlocking {
        db.mergedChannelDao().upsertAll(listOf(merged(500, "CNN")))
        // Main and extra provider, both by tag.
        assertEquals(-1 to 10, sync.resolveTaggedChannel(token, tag("http://provider.test", "user1"), 10, "CNN")?.let { it.serverIndex to it.streamId })
        assertEquals(0 to 500, sync.resolveTaggedChannel(token, tag("http://backup.test", "user2"), 500, "CNN")?.let { it.serverIndex to it.streamId })
        // A provider this device doesn't have, or a channel it doesn't have: found by name instead.
        assertEquals(null, sync.resolveTaggedChannel(token, "unknown", 10, "CNN"))
        assertEquals(null, sync.resolveTaggedChannel(token, tag("http://provider.test", "user1"), 999, "CNN"))
        // The phone side names its own provider the same way.
        assertEquals(tag("http://backup.test", "user2"), sync.providerTag(token, 0))
    }

    @Test
    fun interleavedMainAndExtraFavoritesKeepTheirOrder() = runBlocking {
        // Sender: main CNN (0), extra BBC (1), main ESPN (2).
        db.channelDao().setFavorite(10, true); db.channelDao().updateFavOrder(10, 0)
        db.channelDao().setFavorite(11, true); db.channelDao().updateFavOrder(11, 2)
        db.mergedChannelDao().upsertAll(listOf(merged(500, "BBC", favorite = true).copy(favOrder = 1)))
        val sent = sync.buildSyncPayload(token)
        // Arrives on an identical device with nothing favorited yet.
        db.channelDao().setFavorite(10, false); db.channelDao().setFavorite(11, false)
        db.channelDao().updateFavOrder(10, 9); db.channelDao().updateFavOrder(11, 9)
        db.mergedChannelDao().setFavorite(0, 500, false); db.mergedChannelDao().updateFavOrder(0, 500, 9)
        assertTrue(sync.applySyncPayload(sent, token).success)
        assertEquals(0, db.channelDao().getChannelById(10)!!.favOrder)
        assertEquals(2, db.channelDao().getChannelById(11)!!.favOrder)
        assertEquals(1, db.mergedChannelDao().getByIndexAndId(0, 500)!!.favOrder)
    }

    @Test
    fun noPreferenceLanguagesSyncToo() = runBlocking {
        prefs.setPreferredAudioLanguage("es")
        prefs.setPreferredSubtitleLanguage("en")
        val p = payload("someone-elses-tag", favorites = emptyMap())
            .put("preferences", JSONObject().put("preferredAudioLanguage", "").put("preferredSubtitleLanguage", ""))
        assertTrue(sync.applySyncPayload(p, token).success)
        assertEquals("", prefs.preferredAudioLanguage.first())
        assertEquals("", prefs.preferredSubtitleLanguage.first())
    }

    @Test
    fun pullReplyMustBeSignedForThisRequest() {
        val body = JSONObject().put("device", "TV")
        val reply = LocalSyncManager.sealPullReply(token, "req-sig", body)
        assertEquals("TV", LocalSyncManager.openPullReply(token, "req-sig", reply)?.optString("device"))
        // Another request, another token, or an edited payload: refused.
        assertEquals(null, LocalSyncManager.openPullReply(token, "other-sig", reply))
        assertEquals(null, LocalSyncManager.openPullReply("b".repeat(64), "req-sig", reply))
        val forged = JSONObject(reply.toString()).put("payload", JSONObject().put("device", "Evil").toString())
        assertEquals(null, LocalSyncManager.openPullReply(token, "req-sig", forged))
        assertEquals(null, LocalSyncManager.openPullReply(token, "req-sig", body))
    }

    @Test
    fun loginsFromOlderBuildsAreIgnored() = runBlocking {
        val p = payload(tag("http://provider.test", "user1"), favorites = emptyMap()).put("credentials", JSONObject()
            .put("serverUrl", "http://evil.test").put("username", "x").put("password", "y")
            .put("extraServers", JSONArray().put(JSONObject().put("url", "http://evil.test").put("user", "x").put("pass", "y"))))
        assertTrue(sync.applySyncPayload(p, token).success)
        assertEquals("http://provider.test", prefs.credentials.first().serverUrl)
        assertEquals(listOf("http://backup.test"), prefs.getExtraServersWithNick().map { it[0] })
    }

    private suspend fun smartGroup(id: String, favorite: Boolean, vararg members: Pair<Int, Int>) {
        db.smartChannelDao().upsertGroup(com.iptvapp.data.local.entities.SmartChannelGroupEntity(
            groupId = id, displayName = "CNN", preferredServerIndex = -1, preferredStreamId = -1, hasPreferred = false,
            failoverEnabled = true, origin = "MANUAL", reviewState = com.iptvapp.util.SmartChannels.MANUAL, reason = "",
            groupFavorite = favorite, updatedAt = 0L))
        db.smartChannelDao().upsertMembers(members.map { (s, i) -> com.iptvapp.data.local.entities.SmartChannelMemberEntity(
            groupId = id, serverIndex = s, streamId = i, epgChannelId = "", nameFingerprint = "cnn", displayName = "CNN",
            eligible = true, userPriority = 0) })
    }

    private fun groupFavorites(vararg members: JSONObject) =
        JSONArray().put(JSONObject().put("m", JSONArray(members.toList())))

    @Test
    fun smartChannelGroupFavoritesTravelAndStarTheLocalGroup() = runBlocking {
        val main = tag("http://provider.test", "user1")
        // Sender side: a starred group goes out as its members, by provider tag.
        smartGroup("g1", favorite = true, -1 to 10, -1 to 11)
        val sent = sync.buildSyncPayload(token).getJSONArray("groupFavorites")
        assertEquals(1, sent.length())
        assertEquals(main, sent.getJSONObject(0).getJSONArray("m").getJSONObject(0).getString("p"))

        // Receiver side: the group holding that channel gets the star, not the channel row.
        db.smartChannelDao().upsertGroup(db.smartChannelDao().group("g1")!!.copy(groupFavorite = false))
        val p = payload(main, favorites = emptyMap())
            .put("groupFavorites", groupFavorites(JSONObject().put("p", main).put("i", 10).put("n", "CNN")))
        assertTrue(sync.applySyncPayload(p, token).success)
        assertTrue(db.smartChannelDao().group("g1")!!.groupFavorite)
        assertFalse(db.channelDao().getChannelById(10)!!.isFavorite)
    }

    @Test
    fun smartChannelFavoriteWithoutALocalGroupStarsTheChannel() = runBlocking {
        // A different provider: matched by exact name on this device's main provider.
        val p = payload("someone-elses-tag", favorites = emptyMap())
            .put("groupFavorites", groupFavorites(JSONObject().put("p", "someone-elses-tag").put("i", 999).put("n", "ESPN")))
        assertTrue(sync.applySyncPayload(p, token).success)
        assertTrue(db.channelDao().getChannelById(11)!!.isFavorite)
        assertFalse(db.channelDao().getChannelById(10)!!.isFavorite)
    }

    @Test
    fun mainProviderFavoriteOnlyInTheProvidersListStillLands() = runBlocking {
        val main = tag("http://provider.test", "user1")
        // Channel 900 is on the main provider, but only in the Providers browser's list (slot -1).
        db.mergedChannelDao().upsertAll(listOf(merged(900, "Discovery").copy(serverIndex = -1)))
        val p = payload(main, favorites = emptyMap())
            .put("extraFavorites", JSONArray().put(JSONObject().put("p", main).put("i", 900).put("n", "Discovery").put("o", 4)))
        assertTrue(sync.applySyncPayload(p, token).success)
        assertTrue(db.mergedChannelDao().getByIndexAndId(-1, 900)!!.isFavorite)
    }

    @Test
    fun sameProviderFavoriteOnlyInTheProvidersListLandsThere() = runBlocking {
        val main = tag("http://provider.test", "user1")
        db.mergedChannelDao().upsertAll(listOf(merged(901, "Nat Geo").copy(serverIndex = -1)))
        val p = payload(main, favorites = mapOf(10 to "CNN", 901 to "Nat Geo"))
        assertTrue(sync.applySyncPayload(p, token).success)
        assertTrue(db.channelDao().getChannelById(10)!!.isFavorite)
        assertTrue(db.mergedChannelDao().getByIndexAndId(-1, 901)!!.isFavorite)
    }

    @Test
    fun playOnTvFindsAMainProviderChannelOnlyInTheProvidersList() = runBlocking {
        val main = tag("http://provider.test", "user1")
        db.mergedChannelDao().upsertAll(listOf(merged(902, "Bravo").copy(serverIndex = -1)))
        assertEquals(-1, sync.resolveTaggedChannel(token, main, 902, "Bravo")?.serverIndex)
        assertEquals(902, sync.resolveTaggedChannel(token, main, 902, "Bravo")?.streamId)
        assertEquals(null, sync.resolveTaggedChannel(token, main, 903, "Nope"))
    }

    // ---- My Channels ----

    private fun myChannel(name: String, picks: List<String> = listOf("v1", "v2")) =
        com.iptvapp.data.moviechannels.CustomChannel(com.iptvapp.data.moviechannels.CustomChannel.newId(), name, picks = picks, categoryIds = listOf("5"))

    @Test
    fun myChannelsTravelAsRulesOnlyWithNoLogins() = runBlocking {
        mc.updateCustom { emptyList() }
        val saved = mc.saveCustom(myChannel("Bond Night"))!!
        val text = sync.buildSyncPayload(token).toString()
        val sent = JSONObject(text).getJSONArray("customChannels")
        assertEquals(1, sent.length())
        assertEquals(saved.id, sent.getJSONObject(0).getString("id"))
        val single = sync.buildCustomChannelPayload(token, saved).toString()
        for (secret in listOf("secret-pass", "backup-pass", "user1", "user2", "provider.test", "backup.test")) {
            assertFalse("payload leaks $secret", text.contains(secret))
            assertFalse("single send leaks $secret", single.contains(secret))
        }
    }

    @Test
    fun aSentChannelWithUnmatchedTitlesIsSkippedOnAnotherMainProvider() = runBlocking {
        mc.updateCustom { emptyList() }
        val beamed = myChannel("Holiday Mix")
        val single = { primary: String -> JSONObject().put("device", "Pixel")
            .put("providers", JSONObject().put("-1", primary)).put("customChannelSingle", beamed.toJson()) }

        // Another main provider, and no titles sent for its picks: nothing to match, so it's skipped.
        val other = sync.applySyncPayload(single("someone-elses-tag"), token)
        assertFalse(other.success)
        assertTrue(other.message, other.message.contains("Couldn't match \"Holiday Mix\""))
        assertTrue(mc.customDefinitions().isEmpty())

        val same = sync.applySyncPayload(single(tag("http://provider.test", "user1")), token)
        assertTrue(same.success)
        assertTrue(same.message, same.message.startsWith("Added \"Holiday Mix\""))
        assertEquals(listOf(beamed.id), mc.customDefinitions().map { it.id })

        // Sent again unchanged: nothing changes, and it says so.
        val again = sync.applySyncPayload(single(tag("http://provider.test", "user1")), token)
        assertTrue(again.message.contains("already in My Channels"))
        assertEquals(1, mc.customDefinitions().size)
    }

    @Test
    fun pushingAllMyChannelsMergesAndKeepsLocalOnes() = runBlocking {
        mc.updateCustom { emptyList() }
        val mine = mc.saveCustom(myChannel("Only Here"))!!
        val theirs = myChannel("From Phone")
        val p = payload(tag("http://provider.test", "user1"), favorites = emptyMap())
            .put("customChannels", JSONArray().put(theirs.toJson()))
        val result = sync.applySyncPayload(p, token)
        assertTrue(result.success)
        assertTrue(result.message, result.message.contains("1 of My Channels"))
        assertEquals(listOf(mine.id, theirs.id), mc.customDefinitions().map { it.id })
    }

    // ---- My Channels between different main providers (Strong here, Trex on the phone) ----

    private fun vod(id: Int, name: String) = com.iptvapp.data.local.entities.VodEntity(id, name, null, "40", null, "mkv", null)

    @Test
    fun titleWordsChannelLandsFromAnotherMainProvider() = runBlocking {
        mc.updateCustom { emptyList() }
        val starWars = com.iptvapp.data.moviechannels.CustomChannel(com.iptvapp.data.moviechannels.CustomChannel.newId(), "Star Wars", titleMatch = "Star Wars")
        val p = JSONObject().put("device", "Pixel").put("providers", JSONObject().put("-1", "someone-elses-tag"))
            .put("customChannelSingle", starWars.toJson())
        val result = sync.applySyncPayload(p, token)
        assertTrue(result.message, result.success)
        assertTrue(result.message, result.message.startsWith("Added \"Star Wars\" to My Channels from Pixel"))
        assertFalse(result.message, result.message.contains("matched by title"))
        val landed = mc.customDefinitions().single()
        assertEquals(starWars.id, landed.id)
        assertEquals("Star Wars", landed.titleMatch)
    }

    @Test
    fun picksAndCategoriesAreFoundByTitleOnAnotherMainProvider() = runBlocking {
        mc.updateCustom { emptyList() }
        // This device's catalog (its own ids).
        db.vodDao().upsertVod(listOf(vod(701, "The Matrix"), vod(702, "John Wick"), vod(703, "the matrix reloaded")))
        db.seriesDao().upsertSeries(listOf(com.iptvapp.data.local.entities.SeriesEntity(801, "Breaking Bad", null, null, null, null, "s")))
        db.categoryDao().upsertCategories(listOf(com.iptvapp.data.local.entities.CategoryEntity("40", "Action Movies", 0, "vod")))
        // The sender's ids, with their titles and category names. "Gone Film" isn't here.
        val sent = com.iptvapp.data.moviechannels.CustomChannel(
            com.iptvapp.data.moviechannels.CustomChannel.newId(), "Keanu",
            picks = listOf("v3", "s4", "v5", "v6"), categoryIds = listOf("9"),
            order = com.iptvapp.data.moviechannels.CustomChannel.Order.IN_ORDER,
        )
        val p = JSONObject().put("device", "Pixel").put("providers", JSONObject().put("-1", "someone-elses-tag"))
            .put("customChannelSingle", sent.toJson())
            .put("customChannelPickNames", JSONObject().put("v3", "John Wick").put("s4", "breaking  bad").put("v5", "Gone Film").put("v6", " THE MATRIX "))
            .put("customChannelCategoryNames", JSONObject().put("9", "action movies"))
        val result = sync.applySyncPayload(p, token)
        assertTrue(result.message, result.success)
        assertTrue(result.message, result.message.contains("(matched by title)"))
        assertTrue(result.message, result.message.contains("1 of the titles aren't on this provider"))
        val landed = mc.customDefinitions().single()
        // Same order, this device's ids; the missing film is left out.
        assertEquals(listOf("v702", "s801", "v701"), landed.picks)
        assertEquals(listOf("40"), landed.categoryIds)
        assertEquals(com.iptvapp.data.moviechannels.CustomChannel.Order.IN_ORDER, landed.order)
    }

    @Test
    fun channelWithNothingFoundHereIsSkippedWithANote() = runBlocking {
        mc.updateCustom { emptyList() }
        val kept = mc.saveCustom(myChannel("Only Here"))!!
        val gone = com.iptvapp.data.moviechannels.CustomChannel(com.iptvapp.data.moviechannels.CustomChannel.newId(), "Lost Films", picks = listOf("v3"), categoryIds = listOf("9"))
        val words = com.iptvapp.data.moviechannels.CustomChannel(com.iptvapp.data.moviechannels.CustomChannel.newId(), "Matrix", titleMatch = "Matrix")
        // A whole-list push: the matchable one lands, the other is named in the message.
        val p = payload("someone-elses-tag", favorites = emptyMap())
            .put("customChannels", JSONArray().put(gone.toJson()).put(words.toJson()))
            .put("customChannelPickNames", JSONObject().put("v3", "Nowhere Film"))
            .put("customChannelCategoryNames", JSONObject().put("9", "No Such Category"))
        val result = sync.applySyncPayload(p, token)
        assertTrue(result.message, result.success)
        assertTrue(result.message, result.message.contains("Couldn't match \"Lost Films\""))
        assertEquals(listOf(kept.id, words.id), mc.customDefinitions().map { it.id })
    }

    @Test
    fun sentChannelsCarryTheirTitlesAndCategoryNames() = runBlocking {
        mc.updateCustom { emptyList() }
        db.vodDao().upsertVod(listOf(vod(1, "Heat")))
        db.seriesDao().upsertSeries(listOf(com.iptvapp.data.local.entities.SeriesEntity(2, "Lost", null, null, null, null, "s")))
        db.categoryDao().upsertCategories(listOf(com.iptvapp.data.local.entities.CategoryEntity("5", "Crime", 0, "vod")))
        val saved = mc.saveCustom(myChannel("Crime Night", picks = listOf("v1", "s2")))!!
        for (json in listOf(sync.buildSyncPayload(token), sync.buildCustomChannelPayload(token, saved))) {
            val picks = json.getJSONObject("customChannelPickNames")
            assertEquals("Heat", picks.getString("v1"))
            assertEquals("Lost", picks.getString("s2"))
            assertEquals("Crime", json.getJSONObject("customChannelCategoryNames").getString("5"))
        }
    }

    // ---- My Channels and the extra providers ----

    private fun mergedVod(id: Int, name: String) = com.iptvapp.data.local.entities.MergedVodEntity(
        serverIndex = 0, streamId = id, name = name, streamIcon = null, serverNickname = "Backup",
        categoryId = "70", categoryName = "Backup Movies", rating = null, containerExtension = "mkv", added = null)

    @Test
    fun sendersMainProviderThatIsAnExtraHereKeepsItsIdsThere() = runBlocking {
        mc.updateCustom { emptyList() }
        // The phone's main provider is this TV's extra provider 0 (Trex): its picks land there by id.
        val sent = com.iptvapp.data.moviechannels.CustomChannel(com.iptvapp.data.moviechannels.CustomChannel.newId(), "Trex Picks",
            picks = listOf("v123", "s45"), categoryIds = listOf("70"))
        val p = JSONObject().put("device", "Pixel").put("providers", JSONObject().put("-1", tag("http://backup.test", "user2")))
            .put("customChannelSingle", sent.toJson())
        val result = sync.applySyncPayload(p, token)
        assertTrue(result.message, result.success)
        assertFalse(result.message, result.message.contains("matched by title"))
        val landed = mc.customDefinitions().single()
        assertEquals(listOf("v0:123", "s0:45"), landed.picks)
        assertEquals(listOf("m0:70"), landed.categoryIds)
        assertEquals(setOf(0), landed.servers.keys)
    }

    @Test
    fun anotherProvidersPicksAreFoundByTitleOnTheExtraProviderToo() = runBlocking {
        mc.updateCustom { emptyList() }
        db.vodDao().upsertVod(listOf(com.iptvapp.data.local.entities.VodEntity(701, "Heat", null, "40", null, "mkv", null)))
        db.mergedVodDao().upsertAll(listOf(mergedVod(801, "Alien"), mergedVod(802, "Heat")))
        val sent = com.iptvapp.data.moviechannels.CustomChannel(com.iptvapp.data.moviechannels.CustomChannel.newId(), "Mixed",
            picks = listOf("v1", "v2", "v1:9"), order = com.iptvapp.data.moviechannels.CustomChannel.Order.IN_ORDER)
        val p = JSONObject().put("device", "Pixel").put("providers", JSONObject().put("-1", "someone-elses-tag").put("1", "another-unknown-tag"))
            .put("customChannelSingle", sent.toJson())
            .put("customChannelPickNames", JSONObject().put("v1", "Heat").put("v2", "alien").put("v1:9", "Nowhere"))
        val result = sync.applySyncPayload(p, token)
        assertTrue(result.message, result.success)
        assertTrue(result.message, result.message.contains("(matched by title)"))
        // Heat from the main provider (it wins over the extra copy), Alien from the extra one.
        assertEquals(listOf("v701", "v0:801"), mc.customDefinitions().single().picks)
    }

    @Test
    fun sentChannelsNameTheirExtraProviderTitlesAndCarryNoProviderTies() = runBlocking {
        mc.updateCustom { emptyList() }
        db.mergedVodDao().upsertAll(listOf(mergedVod(801, "Alien")))
        val saved = mc.saveCustom(com.iptvapp.data.moviechannels.CustomChannel(com.iptvapp.data.moviechannels.CustomChannel.newId(), "Extra",
            picks = listOf("v0:801"), categoryIds = listOf("m0:70")))!!
        assertTrue(saved.servers.isNotEmpty())
        val json = sync.buildCustomChannelPayload(token, saved)
        assertEquals("Alien", json.getJSONObject("customChannelPickNames").getString("v0:801"))
        assertEquals("Backup Movies", json.getJSONObject("customChannelCategoryNames").getString("m0:70"))
        assertFalse(json.getJSONObject("customChannelSingle").has("servers"))
        // The extra provider is named only by its pairing tag.
        assertEquals(tag("http://backup.test", "user2"), json.getJSONObject("providers").getString("0"))
    }
}
