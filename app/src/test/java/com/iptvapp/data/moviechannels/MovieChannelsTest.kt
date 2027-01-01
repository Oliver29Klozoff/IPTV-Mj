package com.iptvapp.data.moviechannels

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.CategoryEntity
import com.iptvapp.data.local.entities.SeriesEntity
import com.iptvapp.data.local.entities.VodEntity
import com.iptvapp.data.repository.XtreamRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.util.concurrent.atomic.AtomicInteger

/** Movie Channels against a real (in-memory) catalog and a fake provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MovieChannelsTest {
    private lateinit var context: Context
    private lateinit var db: IptvDatabase
    private lateinit var repository: XtreamRepository
    private val vodInfoCalls = AtomicInteger()
    private val seriesInfoCalls = AtomicInteger()

    // Movie 1: seconds as a number; 2: seconds as text; 3: only "duration"; others: nothing.
    private fun vodInfo(id: Int) = when (id) {
        1 -> """{"info":{"duration_secs":5400,"duration":"01:30:00"}}"""
        2 -> """{"info":{"duration_secs":"6300"}}"""
        3 -> """{"info":{"duration":"01:45:00"}}"""
        else -> """{"info":{}}"""
    }

    // Eight episodes of 30 minutes, listed out of order across two seasons.
    private val seriesInfo = """{"info":{"name":"Show"},"episodes":{
        "2":[{"id":"21","episode_num":1,"title":"Back","container_extension":"mkv","season":2,"info":{"duration_secs":1800}},
             {"id":"22","episode_num":2,"title":"Again","container_extension":"mkv","season":2,"info":{"duration":"00:30:00"}}],
        "1":[{"id":"13","episode_num":3,"title":"Third","container_extension":"mkv","season":1,"info":{"duration_secs":"1800"}},
             {"id":"11","episode_num":1,"title":"Pilot","container_extension":"mkv","season":1,"info":{"duration_secs":1800}},
             {"id":"12","episode_num":2,"title":"Second","container_extension":"mkv","season":1,"info":{"duration_secs":1800}},
             {"id":"14","episode_num":4,"title":"Fourth","container_extension":"mkv","season":1,"info":{"duration_secs":1800}},
             {"id":"15","episode_num":5,"title":"Fifth","container_extension":"mkv","season":1,"info":{"duration_secs":1800}},
             {"id":"16","episode_num":6,"title":"Sixth","container_extension":"mkv","season":1,"info":{"duration_secs":1800}}]}}"""

    private val otherSeriesInfo = """{"info":{"name":"Other"},"episodes":{
        "1":[{"id":"91","episode_num":1,"title":"Elsewhere","container_extension":"mkv","season":1,"info":{"duration_secs":900}}]}}"""

    private lateinit var prefs: PreferencesManager
    @Volatile private var switchLoginOnVodInfo: String? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.filesDir.resolve("movie_channels").deleteRecursively()
        db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.queryParameter("action")) {
                "get_vod_info" -> {
                    vodInfoCalls.incrementAndGet()
                    switchLoginOnVodInfo?.let { url -> switchLoginOnVodInfo = null; runBlocking { prefs.saveCredentials(url, "u2", "p2") } }
                    vodInfo(request.url.queryParameter("vod_id")!!.toInt())
                }
                "get_series_info" -> {
                    seriesInfoCalls.incrementAndGet()
                    // Another provider's series 7 is a different show with its own episode ids.
                    if (request.url.host == "other.test" || request.url.queryParameter("username") == "BB") otherSeriesInfo else seriesInfo
                }
                else -> providerReplies[request.url.queryParameter("action")] ?: "[]"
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
            db.categoryDao().upsertCategories(listOf(
                CategoryEntity("10", "Action", 0, "vod"),
                CategoryEntity("11", "Empty Movies", 0, "vod"),
                CategoryEntity("20", "Comedy Series", 0, "series"),
            ))
            db.vodDao().upsertVod((1..4).map { movie(it, "10") })
            db.seriesDao().upsertSeries(listOf(
                SeriesEntity(seriesId = 7, name = "Show", cover = null, plot = null, genre = null, rating = null, categoryId = "20"),
            ))
        }
        repository = XtreamRepository(api, db, prefs, client)
    }

    @After
    fun tearDown() {
        db.close()
        context.filesDir.resolve("movie_channels").deleteRecursively()
    }

    private fun movie(id: Int, category: String) = VodEntity(
        streamId = id, name = "Movie $id", streamIcon = null, categoryId = category, rating = null,
        containerExtension = "mp4", added = null,
    )

    // US only is on by default; most of these categories carry no US or EN tag.
    private fun channels() = MovieChannels(context, repository).also { it.usOnly = false }
    private val zone = ZoneId.systemDefault()

    /** What the fake provider answers for other actions (get_vod_streams and so on); "[]" when unset. */
    private val providerReplies = java.util.concurrent.ConcurrentHashMap<String, String>()

    @Test
    fun refreshDownloadsTheCatalogAndRebuildsTheChannels() = runBlocking {
        val mc = channels()
        // No holiday films yet: no Christmas channels (and that finding is kept for a while).
        assertTrue(mc.channels(december).none { it.categoryId == MovieGenres.CHRISTMAS })
        providerReplies["get_vod_categories"] = """[{"category_id":"10","category_name":"Action","parent_id":0}]"""
        providerReplies["get_vod_streams"] = "[" + ((1..4).map { it to "Movie $it" } + (50 to "Elf (2003)")).joinToString(",") { (id, name) ->
            """{"num":$id,"name":"$name","stream_type":"movie","stream_id":$id,"category_id":"10","container_extension":"mp4"}"""
        } + "]"
        val message = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { mc.refreshed.first() }
        mc.refresh()
        val said = kotlinx.coroutines.withTimeout(30_000) { message.await() }
        assertTrue(said, said.startsWith("Refreshed: 5 movies · "))
        // The provider listed no series this time, so the stored one is kept and the message says so.
        assertTrue(said, said.contains("1 series were kept"))
        assertEquals(1, mc.generation.value)
        assertTrue(!mc.refreshing.value)
        // Elf arrived: the Christmas Classics channel shows up straight away, not minutes later.
        assertTrue(mc.channels(december).any { it.key == MovieGenres.CHRISTMAS_CLASSICS_KEY })
    }

    @Test
    fun categoriesBecomeNumberedChannelsMoviesFirst() = runBlocking {
        val list = channels().channels(july)
        // The genre channel the "Action" category makes comes first.
        assertEquals(listOf("g:action", "v:10", "s:20"), list.map { it.key })
        assertEquals(listOf(1, 2, 3), list.map { it.number })
        assertEquals(listOf("Action", "Action", "Comedy Series"), list.map { it.name })
    }

    private val july = java.time.LocalDate.of(2026, 7, 15).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val december = java.time.LocalDate.of(2026, 12, 10).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test
    fun genreChannelsPoolTheirCategoriesAndPlayEachFilmOnce() = runBlocking {
        db.categoryDao().upsertCategories(listOf(
            CategoryEntity("30", "|EN| 4K ACTION", 0, "vod"),
            CategoryEntity("31", "|EN| ACTION/THRILLER", 0, "vod"),
            CategoryEntity("32", "|FR| ACTION", 0, "vod"),
        ))
        db.vodDao().upsertVod(listOf(
            movie(301, "30").copy(name = "Die Hard (1988) [4K]"),
            movie(311, "31").copy(name = "EN - Die Hard (1988)"),
            movie(312, "31").copy(name = "Heat"),
            movie(321, "32").copy(name = "Le Samourai"),
        ))
        // US only is on unless switched off: untagged "Action" and the French category drop out.
        val mc = MovieChannels(context, repository)
        assertTrue(mc.usOnly)
        val list = mc.channels(july)
        assertEquals(listOf("g:action", "g:thriller"), list.take(2).map { it.key })
        assertEquals(setOf("v:30", "v:31"), list.filter { it.kind == MovieChannels.Kind.MOVIES }.map { it.key }.toSet())
        assertTrue(list.none { it.kind == MovieChannels.Kind.SERIES }) // "Comedy Series" isn't tagged either
        val action = list.first()
        // The HD category first, so its copy of a film is the one that plays.
        assertEquals(listOf("31", "30"), action.categoryIds)
        assertEquals(listOf("31"), list[1].categoryIds)
        val ids = mc.lineup(action, System.currentTimeMillis()).map { it.item.vodStreamId }.toSet()
        assertEquals(setOf(311, 312), ids)

        mc.usOnly = false
        val all = mc.channels(july).first { it.key == "g:action" }
        assertEquals(setOf("10", "30", "31", "32"), all.categoryIds.toSet())
        assertEquals("30", all.categoryIds.last())
        assertTrue(mc.lineup(all, System.currentTimeMillis()).any { it.item.vodStreamId == 321 })
    }

    @Test
    fun christmasPlaysHolidayFilmsFromEveryCategoryInTheSeason() = runBlocking {
        db.vodDao().upsertVod(listOf(
            movie(41, "10").copy(name = "The Christmas Chronicles"),
            movie(42, "10").copy(name = "Elf (2003)"),
            movie(43, "10").copy(name = "Self Reliance"),
        ))
        // A newer 4K copy of film 41: the HD one is still the copy that plays.
        db.categoryDao().upsertCategories(listOf(CategoryEntity("40", "4K MOVIES", 0, "vod")))
        db.vodDao().upsertVod(listOf(movie(44, "40").copy(name = "The Christmas Chronicles [4K]", added = "9999999999")))
        val mc = channels()
        assertTrue(mc.channels(july).none { it.key == "g:christmas" })
        // Elf is a classic, so Christmas Classics has it; the Christmas channels are last in the list.
        val all = mc.channels(december)
        val (classics, christmas) = all.takeLast(2)
        assertEquals(MovieGenres.CHRISTMAS_CLASSICS_KEY, classics.key)
        assertEquals("g:christmas", christmas.key)
        assertEquals(listOf(all.size - 1, all.size), listOf(classics.number, christmas.number))
        // The others keep the numbers they have out of the season.
        assertEquals(mc.channels(july).map { it.key to it.number }, all.dropLast(2).map { it.key to it.number })
        assertEquals(MovieGenres.CHRISTMAS, MovieChannels.tabs(all).last().id)
        val ids = mc.lineup(christmas, System.currentTimeMillis()).map { it.item.vodStreamId }.toSet()
        assertEquals(setOf(41, 42), ids)
        assertEquals(setOf(42), mc.lineup(classics, System.currentTimeMillis()).map { it.item.vodStreamId }.toSet())
    }

    @Test
    fun christmasClassicsPlaysOnlyTheWellKnownFilms() = runBlocking {
        db.categoryDao().upsertCategories(listOf(CategoryEntity("50", "|EN| COMEDY", 0, "vod")))
        db.vodDao().upsertVod(listOf(
            movie(51, "50").copy(name = "|EN| Home Alone (1990)"),
            movie(52, "50").copy(name = "Home Alone 2: Lost in New York (1992)"),
            movie(53, "50").copy(name = "The Santa Clause"),
            movie(54, "50").copy(name = "Die Hard (1988)"),
            movie(55, "50").copy(name = "A Very Merry Christmas Wedding"),
            movie(56, "50").copy(name = "Home Alone: The Holiday Heist"),
            movie(57, "50").copy(name = "Bad Santa"),
            movie(58, "50").copy(name = "It's a Wonderful Life (1946)"),
            movie(59, "50").copy(name = "The Grinch (2018)"),
            movie(60, "50").copy(name = "A Christmas Story"),
            movie(61, "50").copy(name = "Elf (2003)"),
            movie(62, "50").copy(name = "National Lampoon's Christmas Vacation"),
        ))
        val mc = channels()
        val all = mc.channels(december)
        // The Christmas channels are the last nine.
        val list = all.takeLast(9)
        val now = System.currentTimeMillis()
        suspend fun films(n: Int) = mc.lineup(list[n], now).map { it.item.vodStreamId }.toSet()
        // The owner's layout: 1-4 Home Alone/Elf/Santa Clause/Vacation, 5-6 Gremlins/Die Hard/
        // Bad Santa/specials, 7 the Grinch, 8 the rest; then the Christmas channel.
        val k = MovieGenres.CHRISTMAS_CLASSICS_KEY
        assertEquals(listOf(k) + (2..8).map { "$k-$it" } + "g:christmas", list.take(9).map { it.key })
        assertEquals(listOf("Christmas Classics", "Christmas Classics 4", "Christmas Classics 8"), listOf(0, 3, 7).map { list[it].name })
        assertEquals((all.size - 8..all.size).toList(), list.map { it.number })
        (0..3).forEach { assertEquals(setOf(51, 52, 53, 61, 62), films(it)) }
        assertEquals(setOf(54, 57), films(4))
        assertEquals(setOf(54, 57), films(5))
        assertEquals(setOf(59), films(6))
        assertEquals(setOf(60), films(7))
        // Sisters: the same films, each starting on a different one.
        assertEquals(4, (0..3).map { mc.lineup(list[it], now).first().item.id }.toSet().size)
        assertTrue(mc.lineup(list[4], now).first().item.id != mc.lineup(list[5], now).first().item.id)
        val classics = list[0]
        // Both sit in the Christmas tab, and there's one Christmas tab.
        assertEquals(1, MovieChannels.tabs(list).count { it.id == MovieGenres.CHRISTMAS })
        assertTrue(MovieChannels.channelsInTab(list, MovieGenres.CHRISTMAS).map { it.key }
            .containsAll(listOf(MovieGenres.CHRISTMAS_CLASSICS_KEY, "g:christmas")))
        assertTrue(mc.channels(july).none { it.key == MovieGenres.CHRISTMAS_CLASSICS_KEY })
    }

    @Test
    fun noHolidayFilmsMeansNoChristmasChannel() = runBlocking {
        assertTrue(channels().channels(december).none { it.key == "g:christmas" })
    }

    @Test
    fun moviesPlayForTheirRealRunningTimesFromFiveAm() = runBlocking {
        val mc = channels()
        val action = mc.channels().first { it.kind == MovieChannels.Kind.MOVIES }
        val now = System.currentTimeMillis()
        val slots = mc.lineup(action, now)
        val dayStart = MovieChannelSchedule.dayStartMs(now, zone)
        assertEquals(dayStart, slots.first().startMs)
        assertEquals(MovieChannelSchedule.nextDayStartMs(dayStart, zone), slots.last().endMs)
        val expected = mapOf(1 to 5400, 2 to 6300, 3 to 6300, 4 to MovieChannelSchedule.DEFAULT_MOVIE_SEC)
        // The first round, before the list starts over (each movie once).
        for (slot in slots.take(4)) {
            assertEquals(slot.item.name, expected.getValue(slot.item.vodStreamId) * 1000L, slot.endMs - slot.startMs)
        }
        // "01:45:00" from the duration field: 6300 s.
        assertEquals(6300 * 1000L, slots.first { it.item.vodStreamId == 3 }.let { it.endMs - it.startMs })
    }

    @Test
    fun runningTimesAreAskedOnceAndKept() = runBlocking {
        val mc = channels()
        val action = mc.channels().first { it.kind == MovieChannels.Kind.MOVIES }
        mc.lineup(action, System.currentTimeMillis())
        assertEquals(4, vodInfoCalls.get())
        mc.lineup(action, System.currentTimeMillis())
        assertEquals(4, vodInfoCalls.get())
        // A new start of the app reads them from the file: the same schedule, no new calls.
        val again = channels()
        val first = mc.lineup(action, System.currentTimeMillis()).map { it.item.id to it.startMs }
        assertEquals(first, again.lineup(again.channels().first { it.kind == MovieChannels.Kind.MOVIES }, System.currentTimeMillis()).map { it.item.id to it.startMs })
        assertEquals(4, vodInfoCalls.get())
    }

    @Test
    fun tuningInJoinsTheTitleWhereTheScheduleIs() = runBlocking {
        val mc = channels()
        val action = mc.channels().first { it.kind == MovieChannels.Kind.MOVIES }
        val now = System.currentTimeMillis()
        val slot = MovieChannelSchedule.playingAt(mc.lineup(action, now), now)!!
        val tune = mc.tune(action, now)
        assertNotNull(tune)
        if (slot.endMs - now >= 60_000L) {
            assertEquals(slot.item.id, tune!!.title.id)
            // Tuning goes by the clock after loading: a few milliseconds on at most.
            assertTrue(tune.offsetMs - (now - slot.startMs) in 0L..5_000L)
        } else {
            assertEquals(0L, tune!!.offsetMs)
        }
        assertTrue(tune.url.contains("/movie/") && tune.url.endsWith(".mp4"))
    }

    @Test
    fun theLastMinuteStartsTheNextTitleInstead() = runBlocking {
        val mc = channels()
        val action = mc.channels().first { it.kind == MovieChannels.Kind.MOVIES }
        // Tomorrow's line-up: its times are all still to come (a time already past becomes now).
        val tomorrow = MovieChannelSchedule.nextDayStartMs(MovieChannelSchedule.dayStartMs(System.currentTimeMillis(), zone), zone)
        val slots = mc.lineup(action, tomorrow)
        val tune = mc.tune(action, slots[0].endMs - 30_000L)!!
        assertEquals(slots[1].item.id, tune.title.id)
        assertEquals(0L, tune.offsetMs)
        assertEquals(slots[1].startMs, tune.slotStartMs)
    }

    @Test
    fun justBeforeFiveAmWhatsNextIsTheNewDaysFirstTitle() = runBlocking {
        val mc = channels()
        val action = mc.channels().first { it.kind == MovieChannels.Kind.MOVIES }
        val fiveAm = MovieChannelSchedule.nextDayStartMs(MovieChannelSchedule.dayStartMs(System.currentTimeMillis(), zone), zone)
        val airing = mc.airing(action, fiveAm - 60_000L)!!
        // The day's last title stops at 5 a.m., and the next day's line-up starts there.
        assertEquals(fiveAm, airing.now.endMs)
        assertEquals(fiveAm, airing.next!!.startMs)
        assertEquals(mc.lineup(action, fiveAm).first().item.id, airing.next!!.item.id)
        // At 5 a.m. that title is on.
        assertEquals(airing.next!!.item.id, mc.airing(action, fiveAm)!!.now.item.id)
    }

    @Test
    fun theNightTheClocksGoBackIsOneScheduleWithoutAGap() = runBlocking {
        val saved = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"))
        try {
            val ny = ZoneId.of("America/New_York")
            val mc = channels()
            val action = mc.channels().first { it.kind == MovieChannels.Kind.MOVIES }
            val dayStart = java.time.LocalDate.of(2026, 10, 31).atTime(5, 0).atZone(ny).toInstant().toEpochMilli()
            val dayEnd = java.time.LocalDate.of(2026, 11, 1).atTime(5, 0).atZone(ny).toInstant().toEpochMilli()
            assertEquals(25 * 3_600_000L, dayEnd - dayStart)
            // 1:30 a.m. comes twice that night; both are in the same day's line-up, one after the other.
            val oneThirty = java.time.LocalDateTime.of(2026, 11, 1, 1, 30).atZone(ny)
            val first = oneThirty.withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
            val second = oneThirty.withLaterOffsetAtOverlap().toInstant().toEpochMilli()
            val a1 = mc.airing(action, first)!!
            val a2 = mc.airing(action, second)!!
            assertTrue(a1.now.contains(first) && a2.now.contains(second))
            assertTrue(a1.now.startMs >= dayStart && a2.now.endMs <= dayEnd)
            val slots = mc.lineup(action, first)
            assertEquals(dayStart, slots.first().startMs)
            assertEquals(dayEnd, slots.last().endMs)
            assertTrue(slots.zipWithNext().all { (a, b) -> a.endMs == b.startMs })
            val last = mc.airing(action, dayEnd - 60_000L)!!
            assertEquals(dayEnd, last.now.endMs)
            assertEquals(dayEnd, last.next!!.startMs)
        } finally {
            java.util.TimeZone.setDefault(saved)
        }
    }

    @Test
    fun aSeriesChannelRunsMarathonsInEpisodeOrder() = runBlocking {
        val mc = channels()
        val series = mc.channels().first { it.kind == MovieChannels.Kind.SERIES }
        val slots = mc.lineup(series, System.currentTimeMillis())
        assertTrue(slots.isNotEmpty())
        // One series: six-episode runs, 30 minutes each, carrying on in season/episode order.
        assertTrue(slots.take(6).all { it.endMs - it.startMs == 1800_000L })
        val order = listOf("e11", "e12", "e13", "e14", "e15", "e16", "e21", "e22")
        val ids = slots.take(6).map { it.item.id }
        val from = order.indexOf(ids[0])
        assertEquals((0 until 6).map { order[(from + it) % order.size] }, ids)
        assertTrue(slots.first().item.name.startsWith("S"))
        assertEquals("Show", slots.first().item.seriesName)
        assertEquals(1, seriesInfoCalls.get())
        val tune = mc.tune(series, slots[2].startMs + 60_000L)!!
        assertTrue(tune.url.contains("/series/"))
    }

    @Test
    fun episodesAreKeptPerProvider() = runBlocking {
        val mc = channels()
        val series = mc.channels().first { it.kind == MovieChannels.Kind.SERIES }
        assertTrue(mc.lineup(series, System.currentTimeMillis()).all { it.item.id.startsWith("e1") || it.item.id.startsWith("e2") })
        prefs.saveCredentials("http://other.test", "u2", "p2")
        val other = mc.lineup(series, System.currentTimeMillis())
        assertTrue(other.isNotEmpty())
        assertTrue(other.all { it.item.id == "e91" })
        // A 15-minute episode from duration_secs 900.
        assertEquals(900_000L, other.first().let { it.endMs - it.startMs })
    }

    @Test
    fun switchingToAKidsProfileDropsAdultTitlesFromACachedChannel() = runBlocking {
        db.vodDao().upsertVod(listOf(movie(5, "10").copy(name = "XXX Late Night")))
        val mc = channels()
        val action = mc.channels().first { it.kind == MovieChannels.Kind.MOVIES }
        assertTrue(mc.lineup(action, System.currentTimeMillis()).any { it.item.vodStreamId == 5 })
        prefs.setActiveProfileKids(true)
        assertTrue(mc.lineup(action, System.currentTimeMillis()).none { it.item.vodStreamId == 5 })
    }

    @Test
    fun answersArrivingAfterALoginChangeAreNotKeptForTheOldOne() = runBlocking {
        val mc = channels()
        val action = mc.channels().first { it.kind == MovieChannels.Kind.MOVIES }
        // The login changes while the first running time is being asked for.
        switchLoginOnVodInfo = "http://other.test"
        mc.lineup(action, System.currentTimeMillis())
        // Back on the first login: the answer that came in after the change was not kept for it, so
        // at least that movie is asked again (the others may have answered before the change).
        prefs.saveCredentials("http://provider.test", "u", "p")
        vodInfoCalls.set(0)
        val again = channels()
        again.lineup(again.channels().first { it.kind == MovieChannels.Kind.MOVIES }, System.currentTimeMillis())
        assertTrue(vodInfoCalls.get() >= 1)
    }

    @Test
    fun loginsWithTheSameHashKeepTheirOwnChannels() = runBlocking {
        // "Aa" and "BB" hash alike, and so do the two logins built from them.
        assertEquals("http://provider.test Aa".hashCode(), "http://provider.test BB".hashCode())
        prefs.saveCredentials("http://provider.test", "Aa", "p")
        val mc = channels()
        val series = mc.channels().first { it.kind == MovieChannels.Kind.SERIES }
        assertTrue(mc.lineup(series, System.currentTimeMillis()).none { it.item.id == "e91" })
        prefs.saveCredentials("http://provider.test", "BB", "p")
        assertTrue(mc.lineup(series, System.currentTimeMillis()).all { it.item.id == "e91" })
        assertEquals("e91", mc.tune(series)!!.title.id)
    }

    @Test
    fun aTimeAlreadyPastTunesToNow() = runBlocking {
        val mc = channels()
        val action = mc.channels().first { it.kind == MovieChannels.Kind.MOVIES }
        val now = System.currentTimeMillis()
        val tune = mc.tune(action, now - 6 * 3_600_000L)!!
        val after = System.currentTimeMillis()
        // Joined where the channel is now, not six hours back.
        assertTrue(tune.slotEndMs > now)
        assertTrue(tune.slotStartMs <= after + 60_000L) // the next title, inside the last minute
    }

    @Test
    fun withoutALoginThereIsNoSchedule() = runBlocking {
        PreferencesManager(context).clearCredentials()
        val mc = channels()
        val action = MovieChannels.Channel("v:10", 1, "Action", MovieChannels.Kind.MOVIES, "10")
        assertTrue(mc.lineup(action, System.currentTimeMillis()).isEmpty())
        assertNull(mc.tune(action))
    }
}
