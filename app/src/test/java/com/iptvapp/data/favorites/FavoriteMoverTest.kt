package com.iptvapp.data.favorites

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.Category
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.favorites.FavoriteMatch.Verdict
import com.iptvapp.data.home.TopFavorites
import com.iptvapp.data.home.TopFavoritesStore
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.local.entities.MergedChannelEntity
import com.iptvapp.data.repository.XtreamRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/** v8.75: favorites go to another provider with their folder and place, and come back with Undo. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FavoriteMoverTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: IptvDatabase
    private lateinit var prefs: PreferencesManager
    private lateinit var repo: XtreamRepository
    private lateinit var mover: FavoriteMover
    private var folder = 0
    private val old = listOf("http://old.test", "u2", "p2", "Old", "", "true", "xtream", "")
    private val roost = listOf("http://roost.test", "u3", "p3", "Home", "", "true", "xtream", "")

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        prefs = PreferencesManager(context)
        prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
        prefs.saveCredentials("http://main.test", "u", "p")
        prefs.saveExtraServersWithNick(listOf(old, roost))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val body = if (chain.request().url.queryParameter("action") == "get_live_streams")
                """[{"num":1,"name":"US| ESPN FHD","stream_id":501,"category_id":"1"},{"num":2,"name":"US| CNN","stream_id":502,"category_id":"1"}]"""
            else """[{"category_id":"1","category_name":"US| ALL","parent_id":0}]"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("x").body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        repo = XtreamRepository(Retrofit.Builder().baseUrl("http://localhost/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build().create(XtreamApiService::class.java), db, prefs, client)
        mover = FavoriteMover(db, prefs, repo)
        folder = repo.createFavoriteFolder("Sports")
        db.channelDao().upsertChannels(listOf(ChannelEntity(5, "US| ESPN HD", null, "1", null, 0, num = 1, isFavorite = true, favOrder = 2, favoriteFolderId = folder, manualGenre = "Other"),
            ChannelEntity(6, "US| Not a favorite", null, "1", null, 0, num = 2)))
        db.mergedChannelDao().upsertAll(listOf(
            MergedChannelEntity(0, 7, "US| CNN", null, 1, "Old", categoryId = "1", categoryName = "News", isFavorite = true, favOrder = 1),
            MergedChannelEntity(0, 8, "US| Only here", null, 2, "Old", categoryId = "1", categoryName = "News", isFavorite = true, favOrder = 3),
            MergedChannelEntity(1, 501, "US| ESPN FHD", null, 1, "Home", categoryId = "1", categoryName = "US| ALL"),
            MergedChannelEntity(1, 502, "US| CNN", null, 2, "Home", categoryId = "1", categoryName = "US| ALL"),
            MergedChannelEntity(1, 503, "US| CNN", null, 3, "Home", categoryId = "1", categoryName = "US| ALL", isHidden = true)))
        TopFavoritesStore.update(prefs) { TopFavorites.State(listOf(TopFavorites.ref(-1, 5), TopFavorites.ref(-1, 6))) }
        Unit
    }

    @After fun tearDown() { runBlocking { prefs.saveExtraServersWithNick(emptyList()); TopFavoritesStore.update(prefs) { TopFavorites.State() } }; db.close() }

    private suspend fun home() = mover.servers().first { it.name == "Home" }
    private suspend fun picks() = mover.plan(home()).filter { it.verdict == Verdict.SURE }.map { FavoriteMover.Pick(it.favorite, it.options.first().streamId) }
    private suspend fun favorites() = repo.getFavoriteChannels().first().map { "main ${it.streamId}" } +
        repo.getMergedAllFavorites().first().map { "${it.serverIndex} ${it.streamId}" }

    @Test fun theyMoveWithFolderAndPlaceAndComeBack() = runBlocking {
        val plan = mover.plan(home())
        assertEquals("in Favorites' order", listOf("US| CNN", "US| ESPN HD", "US| Only here"), plan.map { it.favorite.channel.name })
        assertEquals(listOf(listOf(502), listOf(501), emptyList()), plan.map { r -> r.options.map { it.streamId } })
        val done = mover.apply(home(), picks(), keepOld = false)!!
        assertEquals(2 to 0, done.moved to done.skipped)
        assertEquals("the one not found stays", listOf("1 502", "1 501", "0 8"), favorites())
        val espn = db.mergedChannelDao().getByIndexAndId(1, 501)!!
        assertEquals(listOf(folder, 2, "Other"), listOf(espn.favoriteFolderId, espn.favOrder, espn.manualGenre))
        assertEquals(listOf(TopFavorites.ref(1, 501), TopFavorites.ref(-1, 6)), TopFavoritesStore.load(prefs).items)
        assertEquals("only the rest is left to move", listOf(8), mover.plan(home()).map { it.favorite.place.streamId })
        assertTrue(mover.undo(done))
        assertEquals(listOf("main 5", "0 7", "0 8"), favorites())
        assertEquals(folder, db.channelDao().getChannelById(5)!!.favoriteFolderId)
        assertNull(db.mergedChannelDao().getByIndexAndId(1, 501)!!.favoriteFolderId)
        assertEquals(listOf(TopFavorites.ref(-1, 5), TopFavorites.ref(-1, 6)), TopFavoritesStore.load(prefs).items)
    }

    @Test fun keepingBothOnlyAdds() = runBlocking {
        mover.apply(home(), picks(), keepOld = true)
        assertEquals(setOf("main 5", "0 7", "0 8", "1 501", "1 502"), favorites().toSet())
        assertEquals(TopFavorites.ref(-1, 5), TopFavoritesStore.load(prefs).items.first())
    }

    @Test fun aFavoriteAlreadyThereKeepsItsOwnPlaceAndTwoCanBecomeOne() = runBlocking {
        db.mergedChannelDao().putFavorite(1, 501, true, null, 40, null)
        val both = mover.plan(home()).filter { it.options.isNotEmpty() }.map { FavoriteMover.Pick(it.favorite, 501) }
        val done = mover.apply(home(), both, keepOld = false)!!
        assertEquals(listOf("0 8", "1 501"), favorites())
        assertEquals(40, db.mergedChannelDao().getByIndexAndId(1, 501)!!.favOrder)
        mover.undo(done)
        assertEquals("it was one before", listOf("main 5", "0 7", "0 8", "1 501"), favorites())
    }

    @Test fun nothingChangesOnceTheProvidersHave() = runBlocking {
        val home = home(); val picks = picks(); val before = favorites()
        prefs.saveExtraServersWithNick(listOf(roost)) // Home is number 0 now, where Old was.
        assertNull(mover.apply(home, picks, keepOld = false))
        prefs.saveExtraServersWithNick(listOf(old, roost))
        assertEquals(before, favorites())
        val done = mover.apply(home(), picks, keepOld = false)!!
        prefs.saveExtraServersWithNick(listOf(roost, old))
        assertFalse(mover.undo(done))
    }

    @Test fun aChannelGoneMeanwhileIsLeftAlone() = runBlocking {
        val picks = picks()
        db.mergedChannelDao().bulkSetHidden(1, listOf(502))
        val done = mover.apply(home(), picks, keepOld = false)!!
        assertEquals(1 to 1, done.moved to done.skipped)
        assertTrue("0 7" in favorites())
    }

    @Test fun backToTheMainProviderWorksToo() = runBlocking {
        db.mergedChannelDao().putFavorite(1, 501, true, folder, 4, null)
        val main = mover.servers().first { it.index == -1 }
        db.channelDao().putFavorite(5, false, null, 0, null)
        val row = mover.plan(main).first { it.favorite.place.streamId == 501 }
        assertEquals(listOf(5), row.options.map { it.streamId })
        mover.apply(main, listOf(FavoriteMover.Pick(row.favorite, 5)), keepOld = false)
        assertEquals(folder, db.channelDao().getChannelById(5)!!.favoriteFolderId)
        assertTrue("main 5" in favorites() && "1 501" !in favorites())
    }

    @Test fun theirOrderSurvivesARefresh() = runBlocking {
        mover.apply(home(), picks(), keepOld = false)
        assertEquals(emptyMap<Int, String>(), repo.refreshMergedChannels(1))
        assertEquals(listOf(2, folder), db.mergedChannelDao().getByIndexAndId(1, 501)!!.let { listOf(it.favOrder, it.favoriteFolderId) })
        assertEquals(1, db.mergedChannelDao().getByIndexAndId(1, 502)!!.favOrder)
    }

    @Test fun searchLooksOnlyOnTheChosenProvider() = runBlocking {
        assertEquals(listOf(502), mover.search(home(), "cnn").map { it.streamId })
        assertEquals(emptyList<Int>(), mover.search(home(), " ").map { it.streamId })
    }

    @Test fun aKidsProfileIsNotShownAdultChannels() = runBlocking {
        db.mergedChannelDao().upsertAll(listOf(MergedChannelEntity(1, 510, "US| CNN", null, 0, "Home", categoryId = "9", categoryName = "XXX ADULTS")))
        assertTrue(510 in mover.plan(home()).first().options.map { it.streamId })
        prefs.switchProfilePrefs("kid", kids = true, removeNames = emptySet()) {}
        assertFalse(510 in mover.plan(home()).first().options.map { it.streamId })
        prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
        Unit
    }

    @Test fun aServerThatJoinsProvidersSaysWhoseAChannelIs() = runBlocking {
        val group = com.google.gson.Gson().fromJson("""{"category_id":"1","category_name":"US| ALL","parent_id":0,"roost_source":7,"roost_source_name":"Old"}""", Category::class.java)
        prefs.saveGroupOrder(com.iptvapp.data.local.ServerCredentials("http://roost.test", "u3", "p3", true), "live", listOf(group))
        assertEquals("Old", mover.plan(home()).first().options.first().provider)
    }
}
