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
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

/** My Channels against a real (in-memory) catalog and a fake provider, through MovieChannels. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CustomMovieChannelsTest {
    private lateinit var context: Context
    private lateinit var db: IptvDatabase
    private lateinit var repository: XtreamRepository
    private lateinit var prefs: PreferencesManager
    private val vodInfoCalls = AtomicInteger()
    /** The fake provider's running time for each film (90 minutes unless set). */
    @Volatile private var runtimeOf: (Int) -> Int = { 5400 }
    /** The provider's series lookups fail (a passing outage). */
    @Volatile private var seriesDown = false

    // Eight half-hour episodes, listed out of order across two seasons.
    @Volatile private var seriesInfo = """{"info":{"name":"Show"},"episodes":{
        "2":[{"id":"21","episode_num":1,"title":"Back","container_extension":"mkv","season":2,"info":{"duration_secs":1800}},
             {"id":"22","episode_num":2,"title":"Again","container_extension":"mkv","season":2,"info":{"duration_secs":1800}}],
        "1":[{"id":"13","episode_num":3,"title":"Third","container_extension":"mkv","season":1,"info":{"duration_secs":1800}},
             {"id":"11","episode_num":1,"title":"Pilot","container_extension":"mkv","season":1,"info":{"duration_secs":1800}},
             {"id":"12","episode_num":2,"title":"Second","container_extension":"mkv","season":1,"info":{"duration_secs":1800}},
             {"id":"14","episode_num":4,"title":"Fourth","container_extension":"mkv","season":1,"info":{"duration_secs":1800}},
             {"id":"15","episode_num":5,"title":"Fifth","container_extension":"mkv","season":1,"info":{"duration_secs":1800}},
             {"id":"16","episode_num":6,"title":"Sixth","container_extension":"mkv","season":1,"info":{"duration_secs":1800}}]}}"""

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
                "get_vod_info" -> { vodInfoCalls.incrementAndGet(); """{"info":{"duration_secs":${runtimeOf(request.url.queryParameter("vod_id")!!.toInt())}}}""" }
                "get_series_info" -> if (seriesDown) "not json" else seriesInfo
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
            // Settings live in one DataStore per test process: a Kids profile left on by an earlier
            // test would hide the restricted title before this test turns it on. Start from a
            // grown-up profile, and wait until the in-memory copy the catalog reads has it too.
            setKids(false)
            db.categoryDao().upsertCategories(listOf(
                CategoryEntity("10", "Action", 0, "vod"),
                CategoryEntity("30", "4K Action", 0, "vod"),
                CategoryEntity("66", "XXX Adults", 0, "vod"),
                CategoryEntity("20", "Comedy Series", 0, "series"),
            ))
            db.vodDao().upsertVod((1..4).map { movie(it, "10") } + listOf(
                movie(66, "66").copy(name = "Grown-ups only"),
                movie(40, "10").copy(name = "Star Wars: A New Hope (1977)"),
                movie(41, "30").copy(name = "Star Wars: A New Hope (1977) [4K]"),
                movie(42, "10").copy(name = "Star Trek (2009)"),
            ))
            db.seriesDao().upsertSeries(listOf(
                SeriesEntity(seriesId = 7, name = "Show", cover = null, plot = null, genre = null, rating = null, categoryId = "20"),
            ))
        }
        repository = XtreamRepository(api, db, prefs, client)
    }

    /** Sets Kids safe mode and waits (bounded) for PrefsSnapshot, which kidsSafeModeNow reads. */
    private suspend fun setKids(kids: Boolean) {
        prefs.setActiveProfileKids(kids)
        prefs.kidsSafeModeNow() // starts the snapshot if no one has yet
        kotlinx.coroutines.withTimeout(5_000) {
            com.iptvapp.data.local.PrefsSnapshot.awaitForTest {
                (it[androidx.datastore.preferences.core.booleanPreferencesKey("profiles_active_kids")] ?: false) == kids
            }
        }
    }

    @After
    fun tearDown() {
        runBlocking { setKids(false) }
        db.close()
        context.filesDir.resolve("movie_channels").deleteRecursively()
    }

    private fun movie(id: Int, category: String) = VodEntity(
        streamId = id, name = "Movie $id", streamIcon = null, categoryId = category, rating = null,
        containerExtension = "mp4", added = null,
    )

    private fun mc() = MovieChannels(context, repository).also { it.usOnly = false }
    private val zone = ZoneId.systemDefault()
    private val july = java.time.LocalDate.of(2026, 7, 15).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    private val julyDay = MovieChannelSchedule.dayNumber(MovieChannelSchedule.dayStartMs(july, zone), zone)

    private fun def(vararg picks: String, name: String = "Mine", order: CustomChannel.Order = CustomChannel.Order.SHUFFLE) =
        CustomChannel(id = CustomChannel.newId(), name = name, picks = picks.toList(), order = order, createdDay = julyDay)

    private suspend fun MovieChannels.custom(id: String) = channels(july).first { it.key == id }

    private fun ids(slots: List<MovieChannelSchedule.Slot<MovieChannels.Title>>) = slots.map { it.item.id }

    @Test
    fun builtInChannelsKeepTheirKeysAndNumbers() = runBlocking {
        val m = mc()
        val before = m.channels(july)
        m.saveCustom(def("v1"))!!
        val after = m.channels(july)
        val mine = after.single { it.kind == MovieChannels.Kind.CUSTOM }
        assertEquals(before.map { it.key to it.number }, after.filter { it !== mine }.map { it.key to it.number })
        assertEquals(1001, mine.number)
        // Out of the holiday season: first in the list.
        assertSame(mine, after.first())
    }

    @Test
    fun inTheHolidaySeasonMyChannelsComeFirstAndTheHolidayChannelsLast() = runBlocking {
        db.categoryDao().upsertCategories(listOf(CategoryEntity("90", "Christmas Movies", 0, "vod")))
        db.vodDao().upsertVod(listOf(movie(900, "90").copy(name = "Elf (2003)"), movie(901, "90").copy(name = "Holiday Inn (1942)")))
        val december = java.time.LocalDate.of(2026, 12, 15).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val m = mc()
        val before = m.channels(december)
        val holidays = before.takeLastWhile { it.categoryId == MovieGenres.CHRISTMAS }
        assertTrue(holidays.isNotEmpty())
        val c = m.saveCustom(def("v1"))!!
        val after = m.channels(december)
        assertEquals(c.id, after.first().key)
        assertEquals(holidays.map { it.key }, after.takeLast(holidays.size).map { it.key })
        // Nothing built in changes its number.
        assertEquals(before.map { it.key to it.number }, after.filter { it.key != c.id }.map { it.key to it.number })
    }

    @Test
    fun startOverPlaysTheTitleFromItsStartAndMovesTheRestOfTheChannelLater() = runBlocking {
        val m = mc()
        val action = m.channels(july).first { it.key == "g:action" }
        val before = m.lineup(action, july)
        val on = MovieChannelSchedule.playingAt(before, july)!!
        val next = MovieChannelSchedule.nextAfter(before, july)!!
        val into = july - on.startMs
        assertTrue(into > 0)

        val restart = m.startOver(action, on.startMs) { july }!!
        val moved = restart.channel
        assertEquals(into, moved.delayMs)
        assertEquals(on.item.id, restart.title.id)
        assertEquals(0L, restart.offsetMs)
        assertEquals(july, restart.slotStartMs)
        assertEquals(july + (on.endMs - on.startMs), restart.slotEndMs)
        // Listed with the delay (the guide, list and Quick Peek all read channels()), kept after a restart.
        assertEquals(into, mc().channels(july).first { it.key == "g:action" }.delayMs)
        val after = m.lineup(moved, july)
        val nowOn = MovieChannelSchedule.playingAt(after, july)!!
        assertEquals(on.item.id, nowOn.item.id)
        assertEquals(july, nowOn.startMs)
        val nextOn = MovieChannelSchedule.nextAfter(after, july)!!
        assertEquals(next.item.id, nextOn.item.id)
        assertEquals(next.startMs + into, nextOn.startMs)
        // Other channels keep their times.
        val other = m.channels(july).first { it.kind == MovieChannels.Kind.MOVIES }
        assertEquals(0L, other.delayMs)

        // Started over again later: the delays add up.
        val later = july + 600_000L
        val again = m.startOver(moved, july) { later }!!.channel
        assertEquals(into + 600_000L, again.delayMs)
        assertEquals(later, MovieChannelSchedule.playingAt(m.lineup(again, later), later)!!.startMs)

        // Back to schedule: what every other device shows.
        val back = m.backToSchedule(again)
        assertEquals(0L, back.delayMs)
        assertEquals(0L, m.channels(july).first { it.key == "g:action" }.delayMs)
        assertEquals(ids(before), ids(m.lineup(back, july)))
    }

    @Test
    fun startOverRestartsTheTitleThePlayerShowsEvenWhenTheNextOneStartedEarly() = runBlocking {
        val m = mc()
        val action = m.channels(july).first { it.key == "g:action" }
        val slots = m.lineup(action, july)
        val on = MovieChannelSchedule.playingAt(slots, july)!!
        val next = MovieChannelSchedule.nextAfter(slots, july)!!
        // Tuned in the last minute: the player already shows the next title.
        val lastMinute = on.endMs - 30_000L
        val restart = m.startOver(action, next.startMs) { lastMinute }!!
        assertEquals(next.item.id, restart.title.id)
        // Played from its start now, a few seconds early, as tuning in the last minute already does.
        assertEquals(0L, restart.offsetMs)
        assertEquals(next.startMs, restart.slotStartMs)
        // Never moved ahead of the schedule: no delay.
        assertEquals(0L, restart.channel.delayMs)
    }

    @Test
    fun aStartedOverChannelStillFillsTheWholeGuideDayWithoutGaps() = runBlocking {
        val m = mc()
        val c = m.saveCustom(def("v1", "v2", "v3"))!!
        val moved = m.startOver(m.custom(c.id), 0L) { july }!!.channel
        val dayStart = MovieChannelSchedule.dayStartMs(july, zone)
        val dayEnd = MovieChannelSchedule.nextDayStartMs(dayStart, zone)
        for (at in listOf(dayStart, july)) {
            val slots = m.lineup(moved, at)
            assertTrue(slots.first().startMs <= at)
            assertTrue(slots.last().endMs >= dayEnd)
            slots.zipWithNext().forEach { (x, y) -> assertEquals(x.endMs, y.startMs) }
        }
        assertTrue(m.lineupKept(moved, dayStart))
        // Another profile has its own schedule.
        m.startOver(m.channels(july).first { it.key == "g:action" }, 0L) { july }
        prefs.switchProfilePrefs("kid-profile", kids = false, removeNames = emptySet()) {}
        assertEquals(0L, m.channels(july).first { it.key == "g:action" }.delayMs)
    }

    @Test
    fun aChannelIsKeptAcrossRestarts() = runBlocking {
        val saved = mc().saveCustom(def("v1", "s7", name = "Saturday"))!!
        // A new MovieChannels: the app started again.
        val again = mc().customDefinitions()
        assertEquals(listOf(saved), again)
    }

    @Test
    fun aChannelTurnedOffLeavesTheListButIsKept() = runBlocking {
        val m = mc()
        val c = m.saveCustom(def("v1"))!!
        m.setCustomEnabled(c.id, false)
        assertTrue(m.channels(july).none { it.key == c.id })
        assertFalse(m.customDefinitions().single().enabled)
        m.setCustomEnabled(c.id, true)
        assertNotNull(m.channels(july).firstOrNull { it.key == c.id })
        m.deleteCustom(c.id)
        assertTrue(m.customDefinitions().isEmpty())
    }

    @Test
    fun aChannelPlaysOnlyItsPicksTheSameOnEveryDevice() = runBlocking {
        val m = mc()
        val c = m.saveCustom(def("v1", "v2"))!!
        val slots = m.lineup(m.custom(c.id), july)
        assertTrue(slots.isNotEmpty())
        assertEquals(setOf("v1", "v2"), ids(slots).toSet())
        // Another device (a fresh MovieChannels) works out the same day.
        assertEquals(ids(slots), ids(mc().lineup(mc().custom(c.id), july)))
        val tune = m.tune(m.custom(c.id), july)!!
        assertTrue(tune.url.contains("/movie/"))
        assertTrue(tune.offsetMs >= 0)
    }

    @Test
    fun anEditRebuildsOnlyThatChannelAndAnOldRevisionIsNeverServedAsTheNewOne() = runBlocking {
        val m = mc()
        val c = m.saveCustom(def("v1", "v2"))!!
        val action = m.channels(july).first { it.key == "g:action" }
        val actionDay = m.lineup(action, july)
        val oldChannel = m.custom(c.id)
        val oldDay = m.lineup(oldChannel, july)

        m.saveCustom(c.copy(picks = listOf("v3")))
        val newChannel = m.custom(c.id)
        assertEquals(c.revision + 1, newChannel.custom!!.revision)
        assertEquals(setOf("v3"), ids(m.lineup(newChannel, july)).toSet())
        // The old revision's day is its own; the other channel's day wasn't built again.
        assertEquals(ids(oldDay), ids(m.lineup(oldChannel, july)))
        assertSame(actionDay, m.lineup(action, july))
    }

    @Test
    fun aSeriesPlaysItsEpisodesInOrder() = runBlocking {
        val m = mc()
        val c = m.saveCustom(def("s7", order = CustomChannel.Order.IN_ORDER))!!
        val order = listOf("e11", "e12", "e13", "e14", "e15", "e16", "e21", "e22")
        for (day in listOf(july, july + 86_400_000L, july + 3 * 86_400_000L)) {
            val got = ids(m.lineup(m.custom(c.id), day))
            assertTrue(got.size > 8)
            // Each episode is followed by the next one (back to the first after the last).
            got.zipWithNext().forEach { (a, b) -> assertEquals("$a then $b", order[(order.indexOf(a) + 1) % order.size], b) }
        }
    }

    @Test
    fun usOnlyOffersAndPlaysOnlyUsOrEnglishTitles() = runBlocking {
        db.categoryDao().upsertCategories(listOf(
            CategoryEntity("50", "|EN| Drama", 0, "vod"),
            CategoryEntity("51", "|FR| Drame", 0, "vod"),
            CategoryEntity("52", "US | Series", 0, "series"),
            CategoryEntity("53", "|DE| Serien", 0, "series"),
        ))
        db.vodDao().upsertVod(listOf(
            movie(500, "50").copy(name = "Heat (1995)", isFavorite = true),
            movie(501, "51").copy(name = "Heat Francais (1995)", isFavorite = true),
        ))
        db.seriesDao().upsertSeries(listOf(
            SeriesEntity(seriesId = 520, name = "Heat Show", cover = null, plot = null, genre = null, rating = null, categoryId = "52"),
            SeriesEntity(seriesId = 530, name = "Heat Serie", cover = null, plot = null, genre = null, rating = null, categoryId = "53"),
        ))
        // The pickers, typed or not.
        assertEquals(listOf(500), repository.movieChannelPickMovies("Heat", 50, englishOnly = true).map { it.streamId })
        assertTrue(repository.movieChannelPickMovies("", 50, englishOnly = true).all { it.categoryId == "50" })
        assertEquals(listOf(520), repository.movieChannelPickSeries("Heat", 50, englishOnly = true).map { it.seriesId })
        assertEquals(listOf(520), repository.movieChannelPickSeries("", 50, englishOnly = true).map { it.seriesId })
        assertEquals(listOf(500), repository.movieChannelFavoriteMovies(englishOnly = true).map { it.streamId })
        assertEquals(setOf("50"), repository.movieChannelEnglishCategories("vod", true))
        // Switched off: everything.
        assertEquals(setOf(500, 501), repository.movieChannelPickMovies("Heat", 50).map { it.streamId }.toSet())
        // A channel of favorites and title words plays only the English copies while US ONLY is on.
        val m = mc().also { it.usOnly = true }
        val c = m.saveCustom(def().copy(favorites = true, titleMatch = "Heat"))!!
        assertEquals(setOf("v500"), ids(m.lineup(m.custom(c.id), july)).toSet())
        m.usOnly = false
        assertEquals(setOf("v500", "v501"), ids(m.lineup(m.custom(c.id), july)).toSet())
    }

    @Test
    fun kidsSafeKeepsRestrictedTitlesOffAChannel() = runBlocking {
        val m = mc()
        val c = m.saveCustom(def("v66", "v1").copy(categoryIds = listOf("66")))!!
        assertEquals(2, m.previewCustom(c, july).movies)
        setKids(true)
        val p = m.previewCustom(c, july)
        assertEquals(1, p.movies)
        assertFalse(p.sample.any { it.contains("Grown-ups") })
        assertEquals(setOf("v1"), ids(m.lineup(m.custom(c.id), july)).toSet())
        // The picker can't offer it either.
        assertTrue(repository.movieChannelPickMovies("Grown", 50).isEmpty())
    }

    @Test
    fun eachProviderAndProfileHasItsOwnChannels() = runBlocking {
        val m = mc()
        val c = m.saveCustom(def("v1"))!!
        prefs.saveCredentials("http://other.test", "u", "p")
        assertTrue(m.customDefinitions().isEmpty())
        assertTrue(m.channels(july).none { it.kind == MovieChannels.Kind.CUSTOM })
        prefs.saveCredentials("http://provider.test", "u", "p")
        assertEquals(listOf(c.id), m.customDefinitions().map { it.id })

        val primaryOwner = m.scheduleOwner()
        prefs.switchProfilePrefs("kid-profile", kids = false, removeNames = emptySet()) {}
        assertTrue(m.customDefinitions().isEmpty())
        // The guide starts over for another profile (its owner changed).
        assertFalse(primaryOwner == m.scheduleOwner())
        prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
        assertEquals(listOf(c.id), m.customDefinitions().map { it.id })
    }

    @Test
    fun removedTitlesDropOutAndAnEmptyChannelPlaysNothing() = runBlocking {
        val m = mc()
        val some = m.saveCustom(def("v1", "v999", "s404"))!!
        val p = m.previewCustom(some, july)
        assertEquals(1, p.movies)
        assertEquals(0, p.series)
        val gone = m.saveCustom(def("v999"))!!
        assertTrue(m.previewCustom(gone, july).isEmpty)
        assertTrue(m.lineup(m.custom(gone.id), july).isEmpty())
        assertNull(m.airing(m.custom(gone.id), july))
        assertNull(m.tune(m.custom(gone.id), july))
    }

    @Test
    fun favoritesAndTitleWordsFindTheirFilmsOnce() = runBlocking {
        val m = mc()
        db.vodDao().setFavorite(3, true)
        val favs = m.previewCustom(def().copy(favorites = true), july)
        assertEquals(listOf("Movie 3"), favs.sample)
        // "Star Wars": the HD and 4K copies are one film; Star Trek isn't a match.
        val sw = m.previewCustom(def().copy(titleMatch = "star wars"), july)
        assertEquals(1, sw.movies)
        assertTrue(sw.sample.single().startsWith("Star Wars"))
        assertFalse(sw.sample.single().contains("4K"))
    }

    @Test
    fun theGuideAndQuickPeekListMyChannelsUnderTheirTab() = runBlocking {
        val m = mc()
        val c = m.saveCustom(def("v1", name = "Movie Night"))!!
        val channels = m.channels(july)
        val tabs = MovieChannelPeek.tabs(channels)
        assertTrue(tabs.any { it.id == MovieChannels.MY_CHANNELS })
        assertEquals(listOf(c.id), MovieChannels.channelsInTab(channels, MovieChannels.MY_CHANNELS).map { it.key })
        assertNotNull(m.airing(m.custom(c.id), july))
    }

    @Test
    fun aDayOfShorterFilmsCarriesOnThroughThePicksInsteadOfRepeating() = runBlocking {
        // 30 films of 90 minutes (the fake provider's running time), none looked up yet.
        db.vodDao().upsertVod((101..130).map { movie(it, "10") })
        val m = mc()
        val c = m.saveCustom(def(*(101..130).map { "v$it" }.toTypedArray(), order = CustomChannel.Order.IN_ORDER))!!
        val day = ids(m.lineup(m.custom(c.id), july))
        assertEquals(16, day.size)
        assertEquals("no film twice in one day", day.size, day.toSet().size)
        // Worked out again with every running time now known (a restart): the same day.
        assertEquals(day, ids(mc().lineup(mc().custom(c.id), july)))
    }

    @Test
    fun inOrderEveryPickGetsItsTurnEvenWhenFewerFitInADay() = runBlocking {
        // Twelve three-hour films: eight fit in a day, so day two must start with the ninth.
        runtimeOf = { 3 * 3600 }
        db.vodDao().upsertVod((201..212).map { movie(it, "10") })
        val m = mc()
        val c = m.saveCustom(def(*(201..212).map { "v$it" }.toTypedArray(), order = CustomChannel.Order.IN_ORDER))!!
        val played = ArrayList<String>()
        for (d in 0 until 3) played += ids(m.lineup(m.custom(c.id), july + d * 86_400_000L))
        assertEquals((201..208).map { "v$it" }, played.take(8))
        assertEquals((209..212).map { "v$it" } + (201..204).map { "v$it" }, played.subList(8, 16))
        // A restart (a fresh MovieChannels, the same device): tomorrow is the same.
        assertEquals(played.subList(8, 16), ids(mc().lineup(mc().custom(c.id), july + 86_400_000L)))
        // Asked for a later day first (the guide's tomorrow), it still follows on from today.
        val other = mc()
        val c2 = other.saveCustom(def(*(201..212).map { "v$it" }.toTypedArray(), order = CustomChannel.Order.IN_ORDER))!!
        assertEquals(played.subList(8, 16), ids(other.lineup(other.custom(c2.id), july + 86_400_000L)))
    }

    @Test
    fun aSeriesNeverSkipsOrRepeatsEpisodesFromOneDayToTheNext() = runBlocking {
        val m = mc()
        val c = m.saveCustom(def("s7", "v1", order = CustomChannel.Order.SHUFFLE))!!
        val order = listOf("e11", "e12", "e13", "e14", "e15", "e16", "e21", "e22")
        val episodes = ArrayList<String>()
        for (d in 0 until 3) {
            val day = m.lineup(m.custom(c.id), july + d * 86_400_000L)
            // The day's last title may be cut at 5 a.m.: it's shown again from its start the next day.
            val last = day.last()
            val whole = if (last.endMs - last.startMs < 1800_000L && last.item.episodeId != null) day.dropLast(1) else day
            episodes += ids(whole).filter { it.startsWith("e") }
        }
        episodes.zipWithNext().forEach { (a, b) -> assertEquals("$a then $b", order[(order.indexOf(a) + 1) % order.size], b) }
    }

    @Test
    fun aSeriesThatCouldntBeLookedUpComesBackOnceItCan() = runBlocking {
        seriesDown = true
        val m = mc()
        val c = m.saveCustom(def("s7", "v1"))!!
        val without = ids(m.lineup(m.custom(c.id), july))
        assertTrue(without.isNotEmpty())
        assertTrue(without.none { it.startsWith("e") })
        // Not kept, so the guide knows to ask for that row again.
        assertFalse(m.lineupKept(m.custom(c.id), july))
        // Back up: the same day is built again, with the series in.
        seriesDown = false
        assertTrue(ids(m.lineup(m.custom(c.id), july)).any { it.startsWith("e") })
        assertTrue(m.lineupKept(m.custom(c.id), july))
    }

    @Test
    fun anEpisodeWithoutARunningTimeGetsAnEpisodesLength() = runBlocking {
        seriesInfo = """{"info":{"name":"Show"},"episodes":{"1":[
            {"id":"11","episode_num":1,"title":"Pilot","container_extension":"mkv","season":1,"info":{}},
            {"id":"12","episode_num":2,"title":"Second","container_extension":"mkv","season":1,"info":{"duration":"oops"}}]}}"""
        val m = mc()
        val c = m.saveCustom(def("s7"))!!
        val slots = m.lineup(m.custom(c.id), july)
        val full = slots.dropLast(1)
        assertTrue(full.isNotEmpty())
        full.forEach { assertEquals(MovieChannelSchedule.DEFAULT_EPISODE_SEC * 1000L, it.endMs - it.startMs) }
    }

    @Test
    fun aSeriesRunCutByTheDayFinishesNextDayThenTheNextPickPlays() = runBlocking {
        // Five-hour episodes: a run of six can't fit in a day.
        seriesInfo = """{"info":{"name":"Show"},"episodes":{"1":[""" + (1..8).joinToString(",") {
            """{"id":"$it","episode_num":$it,"title":"Part $it","container_extension":"mkv","season":1,"info":{"duration_secs":18000}}"""
        } + "]}}"
        val m = mc()
        val c = m.saveCustom(def("s7", "v1", order = CustomChannel.Order.IN_ORDER))!!
        val played = ArrayList<String>()
        for (d in 0 until 3) played += ids(m.lineup(m.custom(c.id), july + d * 86_400_000L))
        assertTrue("the film after the series gets its turn: $played", "v1" in played)
        // The run of six, each episode once in order (one cut at 5 a.m. is shown again from its start).
        assertEquals(listOf("e1", "e2", "e3", "e4", "e5", "e6"), played.takeWhile { it != "v1" }.distinct())
    }

    @Test
    fun aOneFilmChannelAsksForItsRunningTimeOnce() = runBlocking {
        val m = mc()
        val c = m.saveCustom(def("v4"))!!
        vodInfoCalls.set(0)
        assertTrue(m.lineup(m.custom(c.id), july).size > 1)
        assertEquals(1, vodInfoCalls.get())
    }
}
