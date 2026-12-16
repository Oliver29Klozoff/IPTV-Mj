package com.iptvapp.data.moviechannels

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.CategoryEntity
import com.iptvapp.data.local.entities.MergedVodEntity
import com.iptvapp.data.local.entities.VodEntity
import com.iptvapp.data.repository.XtreamRepository
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.time.ZoneId
import java.util.concurrent.ConcurrentLinkedQueue

/** My Channels playing from the main provider and an extra one (Settings → Providers) side by side. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SecondaryProviderChannelsTest {
    private lateinit var context: Context
    private lateinit var db: IptvDatabase
    private lateinit var repository: XtreamRepository
    private lateinit var prefs: PreferencesManager
    /** Which provider each running-time lookup went to ("host vod_id"). */
    private val asked = ConcurrentLinkedQueue<String>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.filesDir.resolve("movie_channels").deleteRecursively()
        context.getSharedPreferences(CustomChannelStore.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(MovieChannels.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        // The main provider's films run 90 minutes, the extra one's 60: a running time that crossed
        // providers would show in the schedule.
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val host = request.url.host
            val body = when (request.url.queryParameter("action")) {
                "get_vod_info" -> {
                    asked += "$host ${request.url.queryParameter("vod_id")}"
                    """{"info":{"duration_secs":${if (host == "provider.test") 5400 else 3600}}}"""
                }
                else -> "[]"
            }
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val api = Retrofit.Builder().baseUrl("http://localhost/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build()
            .create(XtreamApiService::class.java)
        prefs = PreferencesManager(context)
        runBlocking {
            prefs.saveCredentials("http://provider.test", "u", "p")
            prefs.saveExtraServersWithNick(listOf(extra("http://backup.test", "Trex")))
            db.categoryDao().upsertCategories(listOf(CategoryEntity("10", "Action", 0, "vod")))
            db.vodDao().upsertVod(listOf(
                vod(5, "Heat (1995)"),
                vod(40, "Star Wars: A New Hope (1977)"),
            ))
            db.mergedVodDao().upsertAll(listOf(
                // The same id as the main provider's Heat, but another film.
                merged(0, 5, "Alien (1979)"),
                merged(0, 900, "Star Wars: A New Hope (1977)"),
                merged(0, 901, "Star Wars: The Empire Strikes Back (1980)"),
                merged(0, 902, "Blade Runner (1982)", category = "77"),
            ))
        }
        repository = XtreamRepository(api, db, prefs, client)
    }

    @After
    fun tearDown() {
        db.close()
        context.filesDir.resolve("movie_channels").deleteRecursively()
    }

    private fun extra(url: String, nick: String) = listOf(url, "u2", "p2", nick, "", "true", "xtream", "")

    private fun vod(id: Int, name: String) = VodEntity(streamId = id, name = name, streamIcon = null, categoryId = "10",
        rating = null, containerExtension = "mp4", added = null)

    private fun merged(server: Int, id: Int, name: String, category: String = "70") = MergedVodEntity(
        serverIndex = server, streamId = id, name = name, streamIcon = null, serverNickname = "Trex",
        categoryId = category, categoryName = if (category == "77") "Sci-Fi Classics" else "Movies", rating = null,
        containerExtension = "mkv", added = null,
    )

    private fun mc() = MovieChannels(context, repository).also { it.usOnly = false }
    private val zone = ZoneId.systemDefault()
    private val july = java.time.LocalDate.of(2026, 7, 15).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    private val julyDay = MovieChannelSchedule.dayNumber(MovieChannelSchedule.dayStartMs(july, zone), zone)

    private fun def(vararg picks: String, categories: List<String> = emptyList(), match: String = "") = CustomChannel(
        id = CustomChannel.newId(), name = "Mine", picks = picks.toList(), categoryIds = categories, titleMatch = match,
        order = CustomChannel.Order.IN_ORDER, createdDay = julyDay,
    )

    private suspend fun MovieChannels.custom(id: String) = channels(july).first { it.key == id }

    @Test
    fun picksAndCategoryKeysReadBothProviders() {
        for (k in listOf("v123", "s45", "v0:123", "s1:45")) assertEquals(k, CustomChannel.Companion.Entry.parse(k)!!.sortKey)
        assertEquals(CustomChannel.Companion.Entry.Movie(123, 0), CustomChannel.Companion.Entry.parse("v0:123"))
        assertEquals(CustomChannel.Companion.Entry.Show(45, -1), CustomChannel.Companion.Entry.parse("s45"))
        for (bad in listOf("v", "v:1", "v0:", "v1:2:3", "x5", "v-1", "v100:1", "v 1")) assertNull(bad, CustomChannel.Companion.Entry.parse(bad))
        // A show's place in its episodes is kept apart from the same id on another provider.
        assertTrue(CustomChannel.Companion.Entry.Show(45, 0).progressId < 0)
        assertEquals(45, CustomChannel.Companion.Entry.Show(45).progressId)
        assertEquals(CategoryKey(-1, "30"), CategoryKey.parse("30"))
        assertEquals(CategoryKey(2, "30"), CategoryKey.parse("m2:30"))
        assertEquals("m2:30", CategoryKey(2, "30").key)
        assertEquals(CategoryKey(-1, "m3u_5"), CategoryKey.parse("m3u_5"))
        // Older saved channels read as before; an extra-provider tie round-trips.
        val c = CustomChannel.fromJson(def("v1", "v0:5").copy(servers = mapOf(0 to "abc")).toJson())!!
        assertEquals(listOf("v1", "v0:5"), c.picks)
        assertEquals(mapOf(0 to "abc"), c.servers)
        assertEquals(setOf(0), c.extraServerIndexes)
    }

    @Test
    fun aChannelPlaysBothProvidersWithoutMixingTheirIds() = runBlocking {
        val m = mc()
        val c = m.saveCustom(def("v5", "v0:5"))!!
        // Saved with the extra provider it means (a hash of its login, not the login).
        assertEquals(setOf(0), c.servers.keys)
        assertFalse(c.servers.values.single().contains("backup"))
        val slots = m.lineup(m.custom(c.id), july)
        val heat = slots.first { it.item.id == "v5" }
        val alien = slots.first { it.item.id == "v0:5" }
        assertEquals("Heat (1995)", heat.item.name)
        assertEquals("Alien (1979)", alien.item.name)
        assertEquals(0, alien.item.serverIndex)
        // Each provider's running time, asked of that provider.
        assertEquals(90 * 60_000L, heat.endMs - heat.startMs)
        assertEquals(60 * 60_000L, alien.endMs - alien.startMs)
        assertTrue(asked.toString(), "provider.test 5" in asked && "backup.test 5" in asked)
        // Tuned in during Alien: its link is on the extra provider, with that provider's login.
        // (Tuning never goes back before the real clock, so this is a day still to come.)
        val later = java.time.LocalDate.of(2030, 7, 15).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val channel = m.custom(c.id)
        val alienLater = m.lineup(channel, later).first { it.item.id == "v0:5" && it.startMs > System.currentTimeMillis() }
        val tune = m.tune(channel, alienLater.startMs + 60_000L)!!
        assertEquals("v0:5", tune.title.id)
        assertTrue(tune.url, tune.url.startsWith("http://backup.test") && "/u2/p2/5.mkv" in tune.url)
    }

    @Test
    fun titleWordsAndCategoriesReachTheExtraProviderAndTheMainCopyWins() = runBlocking {
        val m = mc()
        val words = m.saveCustom(def(match = "Star Wars"))!!
        val names = m.lineup(m.custom(words.id), july).map { it.item.id }.distinct()
        // A New Hope from the main provider (not its extra copy), Empire from the extra one.
        assertTrue(names.toString(), "v40" in names && "v0:901" in names)
        assertFalse(names.toString(), "v0:900" in names)
        val cats = m.saveCustom(def(categories = listOf("m0:77")))!!
        assertEquals(listOf("v0:902"), m.lineup(m.custom(cats.id), july).map { it.item.id }.distinct())
    }

    @Test
    fun movingTheExtraProvidersKeepsAPickOnItsOwnProvider() = runBlocking {
        val m = mc()
        val c = m.saveCustom(def("v0:5"))!!
        // Another provider is added in front: Trex is now extra provider 1, and provider 0 has a
        // different film under id 5.
        prefs.saveExtraServersWithNick(listOf(extra("http://other.test", "Other"), extra("http://backup.test", "Trex")))
        db.mergedVodDao().clearAll()
        db.mergedVodDao().upsertAll(listOf(merged(0, 5, "Wrong Film"), merged(1, 5, "Alien (1979)")))
        val slot = m.lineup(m.custom(c.id), july).first()
        assertEquals("Alien (1979)", slot.item.name)
        assertEquals(1, slot.item.serverIndex)
        // The editor sees it in today's numbering, still tied to Trex.
        val current = m.withCurrentServers(c)
        assertEquals(listOf("v1:5"), current.picks)
        assertEquals(c.servers.values.single(), current.servers[1])
        // Trex switched off: the pick is left out rather than played from another provider.
        val channel = m.custom(c.id)
        prefs.saveExtraServersWithNick(listOf(extra("http://other.test", "Other"), extra("http://backup.test", "Trex").toMutableList().also { it[5] = "false" }))
        // The schedule already worked out doesn't play it from another provider either.
        assertNull(m.tune(channel, slot.startMs + 60_000L))
        val fresh = mc()
        assertTrue(fresh.lineup(channel, july).isEmpty())
        assertNotNull(c)
    }
}
