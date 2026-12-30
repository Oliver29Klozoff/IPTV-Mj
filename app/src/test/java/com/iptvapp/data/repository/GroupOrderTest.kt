package com.iptvapp.data.repository

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/** v8.73: groups as the provider sends them, so providers joined by one server stay together. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GroupOrderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: IptvDatabase
    private lateinit var prefs: PreferencesManager
    private lateinit var repo: XtreamRepository
    private var code = 200
    private var nothing = false
    /** "host action" to "id:name" groups, as sent. */
    private val sent = HashMap<String, List<String>>()

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        prefs = PreferencesManager(context)
        prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
        prefs.saveCredentials("http://joined.test", "u", "p")
        prefs.saveExtraServersWithNick(listOf(listOf("http://extra.test", "u2", "p2", "Extra", "", "true", "xtream", "")))
        prefs.setProviderGroupOrder(false)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            val body = if (nothing) "null" else sent["${r.url.host} ${r.url.queryParameter("action")}"].orEmpty().joinToString(",", "[", "]") {
                """{"category_id":"${it.substringBefore(":")}","category_name":"${it.substringAfter(":").substringBefore("@")}","parent_id":0${source(it)}}"""
            }
            Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("x").body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        repo = XtreamRepository(Retrofit.Builder().baseUrl("http://localhost/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build().create(XtreamApiService::class.java), db, prefs, client)
    }

    /** "…@2" is from Roost's provider 2, "…@2=Acme TV" with its name. */
    private fun source(group: String): String {
        val from = group.substringAfter("@", "").ifEmpty { return "" }
        val name = from.substringAfter("=", "")
        return ",\"roost_source\":" + from.substringBefore("=") + if (name.isEmpty()) "" else ",\"roost_source_name\":\"$name\""
    }

    private suspend fun above(vararg ids: String, server: Int = -1, favorites: Set<String> = emptySet()) =
        repo.groupHeadings().first().above(ids.map { id -> GroupHeadings.Group(server, "live", id, id in favorites) })

    @Test fun eachProviderOfRoostGetsAHeading() = runBlocking {
        sent["joined.test get_live_categories"] = listOf("1:Antenna", "11:NEWS@7=Acme TV", "12:SPORTS@7=Acme TV", "21:NEWS@2")
        repo.fetchLiveCategories()
        assertEquals("A to Z: none", listOf(null, null, null), above("11", "12", "21"))
        prefs.setProviderGroupOrder(true)
        assertEquals(listOf("Roost", "Acme TV", null, "Provider 2"), above("1", "11", "12", "21"))
        assertEquals("favorites on top stay without one", listOf(null, "Acme TV", "Provider 2"), above("21", "11", "21", favorites = setOf("21")).let { it.take(2) + above("11", "21")[1] })
        assertEquals("only favorites", listOf("Acme TV", "Provider 2"), above("11", "21", favorites = setOf("11", "21")))
        assertEquals("one provider needs none", listOf(null, null), above("11", "12"))
        assertEquals("a row that isn't a group", listOf(null, "Acme TV", "Provider 2"), above("x", "11", "21"))
        // Another provider in MKTV after Roost's, so its groups don't look like Roost's last one's.
        assertEquals(listOf("Acme TV", "Extra"), repo.groupHeadings().first().above(listOf(
            GroupHeadings.Group(-1, "live", "11"), GroupHeadings.Group(0, "live", "3"))))
        // A new name arrives though the order is the same; and one that stops saying loses its headings.
        sent["joined.test get_live_categories"] = listOf("1:Antenna", "11:NEWS@7=Beta", "12:SPORTS@7=Beta", "21:NEWS@2")
        repo.fetchLiveCategories()
        assertEquals(listOf("Beta", "Provider 2"), above("11", "21"))
        sent["joined.test get_live_categories"] = listOf("1:Antenna", "11:NEWS", "12:SPORTS", "21:NEWS")
        repo.fetchLiveCategories()
        assertEquals(listOf(null, null), above("11", "21"))
    }

    @Test fun twoProvidersOfOneNameStayTwo() = runBlocking {
        sent["joined.test get_live_categories"] = listOf("11:NEWS@1=Acme", "12:SPORTS@1=Acme", "21:NEWS@2=Acme")
        repo.fetchLiveCategories(); prefs.setProviderGroupOrder(true)
        assertEquals(listOf("Acme", null, "Acme"), above("11", "12", "21"))
    }

    @Test fun anOddProviderNeverCostsTheList() = runBlocking {
        sent["joined.test get_live_categories"] = listOf("""11:NEWS@{"a":1}""", "12:SPORTS@null", "21:MORE@\"x\"")
        repo.fetchLiveCategories(); prefs.setProviderGroupOrder(true)
        assertEquals(listOf("11", "12", "21"), live())
        assertEquals(listOf("Roost", null, "Provider x"), above("11", "12", "21"))
    }

    @After fun tearDown() { runBlocking { prefs.setProviderGroupOrder(false); prefs.saveExtraServersWithNick(emptyList()) }; db.close() }

    private suspend fun live() = repo.inGroupOrder(repo.getLiveCategories(), -1, "live") { it.categoryId }.first().map { it.categoryId }

    @Test fun providersStayTogetherOnlyWhenChosen() = runBlocking {
        // Two providers, each with News and Sports: Z to A on purpose.
        sent["joined.test get_live_categories"] = listOf("11:US| SPORTS", "12:US| NEWS", "21:US| SPORTS", "22:US| NEWS")
        repo.fetchLiveCategories()
        assertEquals(setOf("12", "22"), live().take(2).toSet())
        prefs.setProviderGroupOrder(true)
        assertEquals(listOf("11", "12", "21", "22"), live())
        // Another order chosen on the server is followed at the next refresh.
        sent["joined.test get_live_categories"] = listOf("21:US| SPORTS", "22:US| NEWS", "11:US| SPORTS", "12:US| NEWS")
        repo.fetchLiveCategories()
        assertEquals(listOf("21", "22", "11", "12"), live())
        // What Movie Channels and others read stays A to Z.
        assertEquals(setOf("12", "22"), repo.getLiveCategories().first().take(2).map { it.categoryId }.toSet())
    }

    @Test fun moviesHaveTheirOwnOrder() = runBlocking {
        sent["joined.test get_vod_categories"] = listOf("5:WAR", "6:ACTION")
        repo.fetchVodCategories(); prefs.setProviderGroupOrder(true)
        assertEquals(listOf("5", "6"), repo.inGroupOrder(repo.getVodCategories(), -1, "vod") { it.categoryId }.first().map { it.categoryId })
    }

    /** Turned on with lists already stored: their order is asked for at once, also from extra providers. */
    @Test fun turningItOnLearnsTheOrder() = runBlocking {
        sent["extra.test get_live_categories"] = listOf("3:ZULU", "1:ALPHA")
        prefs.setProviderGroupOrder(true)
        val stored = kotlinx.coroutines.flow.flowOf(listOf("1", "2", "3"))
        assertEquals("not known yet: as it was", listOf("1", "2", "3"), repo.inGroupOrder(stored, 0, "live") { it }.first())
        assertTrue(repo.loadGroupOrder())
        assertEquals("one that wasn't sent comes last", listOf("3", "1", "2"), repo.inGroupOrder(stored, 0, "live") { it }.first())
        nothing = true
        assertFalse("answered, with no list", repo.loadGroupOrder())
        nothing = false; code = 503
        assertFalse(repo.loadGroupOrder())
        assertEquals("a refusal forgets nothing", listOf("3", "1", "2"), repo.inGroupOrder(stored, 0, "live") { it }.first())
    }
}
