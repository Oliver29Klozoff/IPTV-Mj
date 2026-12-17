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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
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
import java.time.ZoneId
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/** Smart Channels against a real catalog database and a fake provider: matching, lookups, schedules. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartChannelEngineTest {
    private lateinit var context: Context
    private lateinit var db: IptvDatabase
    private lateinit var repository: XtreamRepository
    private lateinit var prefs: PreferencesManager
    /** Every details lookup: "host vod_id". */
    private val asked = ConcurrentLinkedQueue<String>()
    private val providerDown = AtomicBoolean(false)

    /** What the fake provider says about each movie: cast, director, genre, release date. */
    private val info = mapOf(
        1 to listOf("Sylvester Stallone, Talia Shire", "John G. Avildsen", "Drama", "1976-11-21"),
        2 to listOf("Sylvester Stallone, Richard Crenna", "Ted Kotcheff", "Action, Thriller", "1982-10-22"),
        3 to listOf("Arnold Schwarzenegger, Linda Hamilton", "James Cameron", "Action, Science Fiction", "1984-10-26"),
        4 to listOf("Tom Hanks, Elizabeth Perkins", "Penny Marshall", "Comedy", "1988-06-03"),
        5 to listOf("Roy Scheider, Robert Shaw", "Steven Spielberg", "Thriller", "1975-06-20"),
        6 to listOf("Tom Hanks, Matt Damon", "Steven Spielberg", "War, Drama", "1998-07-24"),
        7 to listOf("Sylvester Stallone, Brigitte Nielsen", "George P. Cosmatos", "Action", "1986-05-23"),
        66 to listOf("Sylvester Stallone", "Nobody", "Action", "1990"),
        // The extra provider's copy of First Blood and a film only it has.
        900 to listOf("Sylvester Stallone, Richard Crenna", "Ted Kotcheff", "Action", "1982"),
        901 to listOf("Arnold Schwarzenegger, Carl Weathers", "John McTiernan", "Action", "1987"),
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.filesDir.resolve("movie_channels").deleteRecursively()
        context.getSharedPreferences(CustomChannelStore.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(MovieChannels.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.queryParameter("action")) {
                "get_vod_info" -> {
                    val id = request.url.queryParameter("vod_id")!!.toInt()
                    asked += "${request.url.host} $id"
                    if (providerDown.get()) return@addInterceptor okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(503).message("down").body("".toResponseBody(null)).build()
                    val i = info[id]
                    if (i == null) """{"info":{"duration_secs":5400}}"""
                    else """{"info":{"duration_secs":5400,"actors":"${i[0]}","director":"${i[1]}","genre":"${i[2]}","releasedate":"${i[3]}"}}"""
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
            prefs.saveExtraServersWithNick(listOf(listOf("http://backup.test", "u2", "p2", "Trex", "", "true", "xtream", "")))
            db.categoryDao().upsertCategories(listOf(
                CategoryEntity("10", "Movies", 0, "vod"),
                CategoryEntity("11", "Action Movies", 0, "vod"),
                CategoryEntity("12", "Comedy", 0, "vod"),
                CategoryEntity("66", "XXX Adults", 0, "vod"),
            ))
            db.vodDao().upsertVod(listOf(
                vod(1, "Rocky", "10", "8.1"),
                vod(2, "First Blood", "11", "7.7"),
                vod(3, "The Terminator", "11", "8.0"),
                vod(4, "Big", "12", "7.3"),
                vod(5, "Jaws", "10", "8.1"),
                vod(6, "Saving Private Ryan", "10", "8.6"),
                vod(7, "Cobra", "11", "5.8"),
                vod(66, "Grown-ups only", "66", "6.0"),
            ))
            db.mergedVodDao().upsertAll(listOf(merged(900, "First Blood"), merged(901, "Predator")))
        }
        // The settings store outlives a test in this process: start each one with Kids-safe off.
        runBlocking { prefs.setActiveProfileKids(false) }
        repository = XtreamRepository(api, db, prefs, client)
    }

    @After
    fun tearDown() {
        db.close()
        context.filesDir.resolve("movie_channels").deleteRecursively()
    }

    private fun vod(id: Int, name: String, cat: String, rating: String?) = VodEntity(streamId = id, name = name, streamIcon = null,
        categoryId = cat, rating = rating, containerExtension = "mp4", added = (1_700_000_000L + id).toString())

    private fun merged(id: Int, name: String) = MergedVodEntity(serverIndex = 0, streamId = id, name = name, streamIcon = null,
        serverNickname = "Trex", categoryId = "70", categoryName = "Movies", rating = "7.5", containerExtension = "mkv", added = null)

    private val zone = ZoneId.systemDefault()
    private val july = java.time.LocalDate.of(2026, 7, 15).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    private val julyDay = MovieChannelSchedule.dayNumber(MovieChannelSchedule.dayStartMs(july, zone), zone)
    private fun mc() = MovieChannels(context, repository).also { it.usOnly = false; it.clock = { july } }
    private fun smart(rules: SmartRules) = CustomChannel(id = CustomChannel.newId(), name = "Smart", rules = rules, createdDay = julyDay)
    private suspend fun MovieChannels.custom(id: String) = channels(july).first { it.key == id }
    private fun names(slots: List<MovieChannelSchedule.Slot<MovieChannels.Title>>) = slots.map { it.item.name }.toSet()

    @Test
    fun anActorChannelLearnsCastInBoundedStepsAndPlaysOnlyConfirmedMatches() = runBlocking {
        val m = mc()
        val rules = SmartRules(actors = listOf("Sylvester Stallone"))
        val first = m.scanSmart(rules)
        // Nothing is known yet: everything waits to be looked up; nothing is guessed from titles.
        assertTrue(first.matches.isEmpty())
        assertEquals(9, first.pending)
        assertTrue("a scan asks the provider nothing", asked.isEmpty())
        assertEquals(4, m.learnSmart(first, max = 4))
        assertEquals(4, asked.size)
        // The best-rated unknowns are looked up first.
        assertTrue(asked.any { it.endsWith(" 6") } && asked.any { it.endsWith(" 1") })
        m.learnSmart(m.scanSmart(rules), max = 100)
        val done = m.scanSmart(rules)
        // Kids-safe is off: the adult title is an ordinary match. First Blood plays once (main copy first).
        assertEquals(setOf("Rocky", "First Blood", "Cobra", "Grown-ups only"), done.matches.map { it.name }.toSet())
        assertEquals(-1, done.matches.first { it.name == "First Blood" }.serverIndex)
        assertEquals(0, done.pending)
        // Looked-up movies are never asked about again.
        val before = asked.size
        assertEquals(0, m.learnSmart(done, max = 100))
        assertEquals(before, asked.size)
        // Saved, it plays exactly those; with Kids-safe on, never the adult one.
        val c = m.saveSmart(smart(rules), done)!!
        assertEquals(setOf("Rocky", "First Blood", "Cobra", "Grown-ups only"), names(m.lineup(m.custom(c.id), july)))
        prefs.setActiveProfileKids(true)
        assertFalse(names(m.lineup(m.custom(c.id), july)).contains("Grown-ups only"))
        assertFalse(m.scanSmart(rules).matches.any { it.name == "Grown-ups only" })
    }

    @Test
    fun combinedRulesUseDetailsAndCategories() = runBlocking {
        val m = mc()
        // Action AND 1980–1999 AND (Stallone OR Schwarzenegger) AND rating >= 6.0
        val rules = SmartRules(actors = listOf("Stallone", "Schwarzenegger"), genres = listOf("action"), minYear = 1980, maxYear = 1999, minRating = 6.0)
        m.learnSmart(m.scanSmart(SmartRules(actors = listOf("x"))), max = 100)
        val s = m.scanSmart(rules)
        // Cobra is rated 5.8; Rocky is a 1976 drama; the adult title isn't rated high enough... it is 6.0 and 1990 action:
        assertEquals(setOf("First Blood", "The Terminator", "Grown-ups only", "Predator"), s.matches.map { it.name }.toSet())
        // Directors aren't actors.
        val spielberg = m.scanSmart(SmartRules(directors = listOf("Steven Spielberg"), minRating = 8.5))
        assertEquals(listOf("Saving Private Ryan"), spielberg.matches.map { it.name })
        // Only the extra provider.
        val trexKey = repository.movieChannelExtraServers().single().key
        val trexRules = SmartRules(genres = listOf("action"), providers = listOf(trexKey))
        // Its copy of First Blood wasn't looked up (the main copy was): this channel looks up its own.
        assertEquals(1, m.scanSmart(trexRules).pending)
        m.learnSmart(m.scanSmart(trexRules), max = 10)
        val trex = m.scanSmart(trexRules)
        assertEquals(setOf("First Blood", "Predator"), trex.matches.map { it.name }.toSet())
        assertTrue(trex.matches.all { it.serverIndex == 0 })
        // People search lists who's been seen, most movies first.
        assertEquals("Sylvester Stallone", m.searchPeople("stal", actors = true).first().name)
        assertEquals(MovieDetailsStore.Role.DIRECTOR, m.personRole("spielberg"))
    }

    @Test
    fun newMatchesJoinTomorrowAndTodayStaysAsItWas() = runBlocking {
        val m = mc()
        val rules = SmartRules(genres = listOf("action"))
        val c = m.saveSmart(smart(rules), m.scanSmart(rules))!!
        while (m.refreshSmartRunning()) kotlinx.coroutines.delay(20)
        val today = names(m.lineup(m.custom(c.id), july))
        assertTrue("First Blood" in today)
        assertFalse("Rambo" in today)
        db.vodDao().upsertVod(listOf(vod(8, "Rambo", "11", "6.5")))
        m.refreshSmartSoon(force = true)
        while (m.refreshSmartRunning()) kotlinx.coroutines.delay(20)
        // Today is unchanged (what may be on now keeps playing); tomorrow has the new film.
        assertEquals(today, names(m.lineup(m.custom(c.id), july)))
        val tomorrow = july + 24 * 3600_000L
        assertTrue("Rambo" in names(m.lineup(m.custom(c.id), tomorrow)))
        // A film that left the catalog is gone at once, even from today.
        db.vodDao().deleteStaleByIds(listOf(2))
        m.forgetCatalogForTest()
        assertFalse("First Blood" in names(m.lineup(m.custom(c.id), july)))
    }

    @Test
    fun aMovieLeftOutOfOneChannelStaysOutAndCanComeBack() = runBlocking {
        val m = mc()
        val rules = SmartRules(genres = listOf("action"))
        var c = m.saveSmart(smart(rules), m.scanSmart(rules))!!
        val key = m.scanSmart(rules).matches.first { it.name == "The Terminator" }.key
        c = m.saveSmart(c.copy(rules = c.rules!!.withExcluded(key, true)), null)!!
        assertFalse("The Terminator" in names(m.lineup(m.custom(c.id), july)))
        assertTrue(m.scanSmart(c.rules!!).excluded.any { it.key == key })
        // Not the same as Not Interested: another channel still plays it.
        val other = m.saveSmart(smart(rules).copy(name = "Other"), m.scanSmart(rules))!!
        assertTrue("The Terminator" in names(m.lineup(m.custom(other.id), july)))
        // It survives the round trip to another device.
        assertEquals(listOf(key), CustomChannel.fromJson(c.toJson())!!.rules!!.excluded)
        c = m.saveSmart(c.copy(rules = c.rules!!.withExcluded(key, false)), null)!!
        assertTrue("The Terminator" in names(m.lineup(m.custom(c.id), july)))
    }

    @Test
    fun aCopyKeepsTheRulesAndSitsAfterTheOriginal() = runBlocking {
        val m = mc()
        val rules = SmartRules(genres = listOf("action"), minRating = 6.0)
        val a = m.saveSmart(smart(rules).copy(name = "Action"), m.scanSmart(rules))!!
        val b = m.saveSmart(smart(SmartRules(genres = listOf("comedy"))).copy(name = "Comedy"), null)!!
        val copy = m.duplicateCustom(a.id)!!
        assertEquals(listOf(a.id, copy.id, b.id), m.customDefinitions().map { it.id })
        assertEquals("Action 2", copy.name)
        assertEquals(rules.matchSignature, copy.rules!!.matchSignature)
        // The copy works out its own list now, so it has at least what the original plays today.
        assertTrue(names(m.lineup(m.custom(copy.id), july)).containsAll(names(m.lineup(m.custom(a.id), july))))
        assertTrue(names(m.lineup(m.custom(copy.id), july)).isNotEmpty())
        assertEquals(null, m.duplicateCustom("gone"))
    }

    @Test
    fun aChannelSavedOffSaysWhenMoviesMatch() = runBlocking {
        val m = mc()
        val rules = SmartRules(keywords = listOf("Die Hard"))
        val scan = m.scanSmart(rules)
        assertTrue(scan.matches.isEmpty())
        val c = m.saveSmart(smart(rules).copy(enabled = false), scan)!!
        while (m.refreshSmartRunning()) kotlinx.coroutines.delay(20)
        val heard = kotlinx.coroutines.CompletableDeferred<String>()
        val listen = launch(kotlinx.coroutines.Dispatchers.Default) { m.refreshed.collect { if (c.name in it) heard.complete(it) } }
        kotlinx.coroutines.delay(50)
        db.vodDao().upsertVod(listOf(vod(9, "Die Hard", "11", "8.2")))
        m.forgetCatalogForTest()
        m.refreshSmartSoon(force = true)
        val said = kotlinx.coroutines.withTimeout(10_000) { heard.await() }
        listen.cancel()
        assertTrue(said, "Switch it on" in said)
        // Still off: nothing switches itself on.
        assertFalse(m.customDefinitions().first { it.id == c.id }.enabled)
    }

    @Test
    fun usOnlyAppliesAtOnceToASavedList() = runBlocking {
        db.categoryDao().upsertCategories(listOf(CategoryEntity("13", "EN | Comedy", 0, "vod")))
        db.vodDao().upsertVod(listOf(vod(10, "Airplane!", "13", "7.7")))
        val m = mc()
        val rules = SmartRules(genres = listOf("comedy"))
        val c = m.saveSmart(smart(rules), m.scanSmart(rules))!!
        while (m.refreshSmartRunning()) kotlinx.coroutines.delay(20)
        assertEquals(setOf("Big", "Airplane!"), names(m.lineup(m.custom(c.id), july)))
        m.usOnly = true
        assertEquals(setOf("Airplane!"), names(m.lineup(m.custom(c.id), july)))
    }

    @Test
    fun aPickedChannelPlaysOnlyTicks() = runBlocking {
        val m = mc()
        val rules = SmartRules(genres = listOf("action")).deselectAll()
        val none = m.scanSmart(rules)
        assertTrue(none.matches.isEmpty())
        val key = none.excluded.first { it.name == "The Terminator" }.key
        // Saved with nothing ticked: plays nothing.
        var c = m.saveSmart(smart(rules), none)!!
        while (m.refreshSmartRunning()) kotlinx.coroutines.delay(20)
        assertEquals(emptySet<String>(), names(m.lineup(m.custom(c.id), july)))
        // Ticked later: it plays today, not only from tomorrow.
        val ticked = rules.withExcluded(key, false)
        c = m.saveSmart(c.copy(rules = ticked), m.scanSmart(ticked))!!
        assertEquals(setOf("The Terminator"), names(m.lineup(m.custom(c.id), july)))
    }

    @Test
    fun aChannelFromAnotherDeviceMatchesThisCatalog() = runBlocking {
        val m = mc()
        // Sent from a phone: rules only, no match list. It works one out from this catalog when it first plays.
        val got = m.saveCustom(smart(SmartRules(genres = listOf("comedy"))))!!
        assertEquals(setOf("Big"), names(m.lineup(m.custom(got.id), july)))
        assertEquals(1, m.smartStatus(got)!!.total)
    }

    @Test
    fun aFailingProviderIsLeftAlone() = runBlocking {
        val m = mc()
        db.vodDao().upsertVod((100 until 130).map { vod(it, "Filler $it", "10", null) })
        // A provider that refuses: a pass stops after a few failures and asks again only tomorrow.
        providerDown.set(true)
        val s = m.scanSmart(SmartRules(actors = listOf("Tom Hanks")))
        m.learnSmart(s, max = 100)
        val tried = asked.size
        assertTrue("stopped early: $tried", tried < s.pending)
        m.learnSmart(m.scanSmart(SmartRules(actors = listOf("Tom Hanks"))), max = 100)
        assertEquals("failures aren't retried the same day", asked.size, asked.toSet().size)
    }

    @Test
    fun theDailyAllowanceCapsLookups() = runBlocking {
        val m = mc()
        val rules = SmartRules(actors = listOf("Nobody At All"))
        context.getSharedPreferences(MovieChannels.PREFS, Context.MODE_PRIVATE).edit()
            .putString("smartLookups/${CustomChannelStore.hash(repository.movieChannelProvider()!!)}", "$julyDay:${MovieChannels.DAILY_LOOKUPS - 2}").commit()
        assertEquals(2, m.smartLookupsLeft())
        assertEquals(2, m.learnSmart(m.scanSmart(rules), max = 100))
        assertEquals(0, m.smartLookupsLeft())
        assertEquals(0, m.learnSmart(m.scanSmart(rules), max = 100))
        assertEquals(2, asked.size)
    }
}
