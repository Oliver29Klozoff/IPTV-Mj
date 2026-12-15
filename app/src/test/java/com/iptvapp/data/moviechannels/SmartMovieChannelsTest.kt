package com.iptvapp.data.moviechannels

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.CategoryEntity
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

/** Smart Movie Channels against a real (in-memory) catalog and a fake provider, through MovieChannels. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartMovieChannelsTest {
    private lateinit var context: Context
    private lateinit var db: IptvDatabase
    private lateinit var repository: XtreamRepository
    private lateinit var prefs: PreferencesManager
    /** Release dates the fake provider's movie info gives (none unless set). */
    @Volatile private var releaseOf: (Int) -> String? = { null }
    /** Running times the fake provider gives (90 minutes unless set). */
    @Volatile private var runtimeOf: (Int) -> Int = { 5400 }

    private val zone = ZoneId.systemDefault()
    private val day = 86_400_000L
    private val july = java.time.LocalDate.of(2026, 7, 15).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    private val julyDay = MovieChannelSchedule.dayNumber(MovieChannelSchedule.dayStartMs(july, zone), zone)
    private fun noonOf(d: Long) = java.time.LocalDate.ofEpochDay(d).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.filesDir.resolve("movie_channels").deleteRecursively()
        for (p in listOf(CustomChannelStore.PREFS, MovieChannels.PREFS, SmartPrefsStore.PREFS)) {
            context.getSharedPreferences(p, Context.MODE_PRIVATE).edit().clear().commit()
        }
        // Smart Movie Channels began a month before the test day (it starts the day after an update).
        context.getSharedPreferences(SmartPrefsStore.PREFS, Context.MODE_PRIVATE).edit().putLong("smart_from_day", julyDay - 30).commit()
        db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.queryParameter("action")) {
                "get_vod_info" -> {
                    val id = request.url.queryParameter("vod_id")!!.toInt()
                    val date = releaseOf(id)?.let { ""","releasedate":"$it"""" } ?: ""
                    """{"info":{"duration_secs":${runtimeOf(id)}$date}}"""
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
            db.categoryDao().upsertCategories(listOf(
                CategoryEntity("70", "EN | Thriller", 0, "vod"),
                CategoryEntity("71", "EN | Thriller 4K", 0, "vod"),
                CategoryEntity("80", "EN | Christmas Movies", 0, "vod"),
                CategoryEntity("60", "EN | Oldies", 0, "vod"),
                CategoryEntity("90", "EN | Nineties", 0, "vod"),
            ))
            db.vodDao().upsertVod(listOf(
                movie(701, "70", "Old Thriller (1975)", "8.0"),
                movie(702, "70", "New Thriller (1995)", "7.0"),
                movie(703, "70", "Mystery Box", null),
                movie(704, "70", "Fresh Thriller (2015)", "6.0"),
                movie(712, "71", "New Thriller (1995) [4K]", "7.0"),
                movie(713, "71", "New Thriller (2018)", "5.0"),
                movie(801, "80", "Rudolph the Red-Nosed Reindeer (1964)", null),
                movie(802, "80", "Frosty the Snowman (1969)", null),
                movie(601, "60", "Black and White (1951)", null),
                movie(602, "60", "Silver Screen (1955)", null),
            ) + (1..100).map { movie(9000 + it, "90", "Nineties Film $it (${1990 + it % 10})", null) })
        }
        repository = XtreamRepository(api, db, prefs, client)
    }

    @After
    fun tearDown() {
        db.close()
        context.filesDir.resolve("movie_channels").deleteRecursively()
    }

    private fun movie(id: Int, category: String, name: String, rating: String?) = VodEntity(
        streamId = id, name = name, streamIcon = null, categoryId = category, rating = rating,
        containerExtension = "mp4", added = null,
    )

    private fun mc() = MovieChannels(context, repository).also { it.usOnly = false; it.clock = { july } }
    private suspend fun MovieChannels.channel(key: String, at: Long = july) = channels(at).first { it.key == key }
    private suspend fun MovieChannels.ids(key: String, at: Long = july) = lineup(channel(key, at), at).map { it.item.id }.toSet()

    @Test
    fun regularChannelsPlay1980AndNewerByDefaultAndDaysBeforeKeepTheOldPick() = runBlocking {
        val m = mc()
        val got = m.ids("g:thriller")
        assertFalse("1975 is before 1980", "v701" in got)
        assertTrue("v702" in got)
        assertTrue("unknown years play by default", "v703" in got)
        assertTrue("v704" in got)
        // The 4K copy of the same film plays once (the HD one); the 2018 remake is its own film.
        assertFalse("v712" in got)
        assertTrue("v713" in got)
        // Before Smart Movie Channels began, the channel played its whole pool.
        assertTrue("v701" in m.ids("g:thriller", noonOf(julyDay - 31)))
    }

    @Test
    fun aPreferenceChangeStartsTomorrowUnlessAppliedNowAndNeverServesAnOldDay() = runBlocking {
        val m = mc()
        val today = m.lineup(m.channel("g:thriller"), july).map { it.item.id }
        m.setSmartPrefs(SmartPrefs(minYear = 2010))
        // Today, as already shown, stays.
        assertEquals(today, m.lineup(m.channel("g:thriller"), july).map { it.item.id })
        assertTrue(m.smartPending())
        // Unknown years still play (the default).
        assertEquals(setOf("v703", "v704", "v713"), m.ids("g:thriller", july + day))
        // Apply now: today follows too.
        m.applySmartNow()
        assertFalse(m.smartPending())
        assertEquals(setOf("v703", "v704", "v713"), m.ids("g:thriller"))
        // Strict: no unknown years, applied now.
        m.setSmartPrefs(SmartPrefs(minYear = 0, includeUnknownYear = false), now = true)
        assertFalse("v703" in m.ids("g:thriller"))
        assertTrue("v701" in m.ids("g:thriller"))
    }

    @Test
    fun ratingsFilterOnlyWhenAskedAndUnknownRatingsPlay() = runBlocking {
        val m = mc()
        m.setSmartPrefs(SmartPrefs(minYear = 0, minRating = 6.5), now = true)
        val got = m.ids("g:thriller")
        assertTrue("v701" in got)
        assertTrue("v702" in got)
        assertTrue("unknown rating plays", "v703" in got)
        assertFalse("6.0 is under 6.5", "v704" in got)
        m.setSmartPrefs(SmartPrefs(minYear = 0, minRating = 6.5, includeUnknownRating = false), now = true)
        assertFalse("v703" in m.ids("g:thriller"))
    }

    @Test
    fun notInterestedLeavesFromTomorrowWithItsOtherCopiesAndCanBeRestored() = runBlocking {
        // The suite shares one settings store: start on the main profile whatever ran before.
        prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
        val m = mc()
        val title = m.lineup(m.channel("v:70"), july).first { it.item.id == "v702" }.item
        assertTrue(m.notInterested(title))
        // What's on today stays.
        assertTrue("v702" in m.ids("v:70"))
        // From tomorrow: gone from every automatic channel, its 4K copy too; the 2018 remake stays.
        assertFalse("v702" in m.ids("v:70", july + day))
        assertFalse("v702" in m.ids("g:thriller", july + day))
        assertFalse("v712" in m.ids("v:71", july + day))
        assertTrue("v713" in m.ids("v:71", july + day))
        // Still in the catalog for ordinary search.
        assertNotNull(repository.movieChannelPickMovies("New Thriller", 10).firstOrNull { it.streamId == 702 })
        assertEquals(listOf(702), m.excludedMovies().map { it.streamId })
        // Another profile isn't affected.
        prefs.switchProfilePrefs("smart-test-other-profile", kids = false, removeNames = emptySet()) {}
        assertTrue(m.excludedMovies().isEmpty())
        assertTrue("v702" in m.ids("v:70", july + day))
        prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
        // Undo.
        m.restoreExcluded(702)
        assertTrue("v702" in m.ids("v:70", july + day))
        m.notInterested(title)
        m.clearExcluded()
        assertTrue(m.excludedMovies().isEmpty())
    }

    @Test
    fun aChannelsOwnPreferencesOverrideTheGlobalOnesOnlyThere() = runBlocking {
        val m = mc()
        m.setChannelPrefs("v:70", SmartPrefs(minYear = 0), now = true)
        assertEquals(0, m.channelPrefs("v:70")!!.minYear)
        assertTrue("v701" in m.ids("v:70"))
        assertFalse("v701" in m.ids("g:thriller"))
        // Back to the global preferences.
        m.setChannelPrefs("v:70", null, now = true)
        assertNull(m.channelPrefs("v:70"))
        assertFalse("v701" in m.ids("v:70"))
    }

    @Test
    fun holidayCategoriesKeepTheirClassics() = runBlocking {
        val got = mc().ids("v:80")
        assertEquals(setOf("v801", "v802"), got)
    }

    @Test
    fun myChannelsKeepHandPickedMoviesAndOptInForTheRest() = runBlocking {
        val m = mc()
        val picked = m.saveCustom(CustomChannel(CustomChannel.newId(), "Mine", picks = listOf("v701"), categoryIds = listOf("70"),
            usePrefs = true, createdDay = julyDay))!!
        val got = m.ids(picked.id)
        assertTrue("picked by hand", "v701" in got)
        assertTrue("v702" in got)
        // Not opted in: the category's 1975 film plays too (it's the same film as the pick here, so
        // use a channel without the pick).
        val plain = m.saveCustom(CustomChannel(CustomChannel.newId(), "Plain", categoryIds = listOf("60"), createdDay = julyDay))!!
        assertEquals(setOf("v601", "v602"), m.ids(plain.id))
        val smart = m.saveCustom(plain.copy(usePrefs = true))!!
        assertTrue(m.ids(smart.id).isEmpty())
    }

    @Test
    fun aChannelThePreferencesEmptySaysSoAndRelaxingThemBringsItBack() = runBlocking {
        val m = mc()
        val oldies = m.channel("v:60")
        assertTrue(m.lineup(oldies, july).isEmpty())
        assertTrue(m.emptiedByPreferences(oldies))
        m.setSmartPrefs(SmartPrefs(minYear = 0), now = true)
        val back = m.channel("v:60")
        assertTrue(m.lineup(back, july).isNotEmpty())
        assertFalse(m.emptiedByPreferences(back))
    }

    @Test
    fun decadeChannelsAppearWhenSwitchedOnWithEnoughFilmsAndMoveNothingElse() = runBlocking {
        val m = mc()
        val before = m.channels(july)
        m.setDecadeChannel(1990, true)
        m.setDecadeChannel(1980, true)
        val after = m.channels(july)
        val nineties = after.single { it.kind == MovieChannels.Kind.DECADE }
        assertEquals("d:1990", nineties.key)
        assertEquals("90s Movies", nineties.name)
        assertEquals(CustomChannel.firstNumber(before.size) + 901, nineties.number)
        // Every other channel keeps its key and number; the 80s have too few films for a channel.
        assertEquals(before.map { it.key to it.number }, after.filter { it.kind != MovieChannels.Kind.DECADE }.map { it.key to it.number })
        val ids = m.lineup(nineties, july).map { it.item.id }
        assertTrue(ids.isNotEmpty())
        // Only 1990s films (the Nineties category and "New Thriller (1995)"; its 4K copy is the same film).
        assertTrue(ids.toString(), ids.all { it.removePrefix("v").toInt() in 9001..9100 || it == "v702" || it == "v712" })
        assertEquals(listOf(MovieChannels.DECADES_TAB), MovieChannels.tabs(after).filter { it.id == MovieChannels.DECADES_TAB_ID })
        m.setDecadeChannel(1990, false)
        assertTrue(m.channels(july).none { it.kind == MovieChannels.Kind.DECADE })
    }

    @Test
    fun aFilmDoesntComeBackWithinTheStretchWhenTheChannelHasEnough() = runBlocking {
        // Enough films for a stretch of several days, however short each day's films could be.
        db.vodDao().upsertVod((101..3 * SmartSelection.PER_DAY).map { movie(9000 + it, "90", "Nineties Film $it (${1990 + it % 10})", null) })
        val m = mc()
        val stretch = SmartSelection.stretchDays(3 * SmartSelection.PER_DAY, true)
        assertEquals(3, stretch)
        val first = julyDay / stretch * stretch
        val days = (first until first + stretch).map { d -> m.ids("v:90", noonOf(d)) }
        val all = days.flatMap { it }
        assertEquals(all.size, all.toSet().size)
        // Nothing plays twice back to back inside a day either.
        val slots = m.lineup(m.channel("v:90"), july).map { it.item.id }
        slots.zipWithNext().forEach { (a, b) -> assertTrue(a != b) }
    }

    @Test
    fun theSameInputsGiveTheSameScheduleOnAnotherDevice() = runBlocking {
        val a = mc().lineup(mc().channel("v:90"), july).map { it.item.id }
        val b = mc().lineup(mc().channel("v:90"), july).map { it.item.id }
        assertEquals(a, b)
    }

    @Test
    fun aReleaseDateFromTheProviderCountsOnlyAfterEveryDayAlreadyShown() = runBlocking {
        releaseOf = { if (it == 703) "1970-05-01" else null }
        val m = mc()
        // Today's schedule asks the provider for running times (and so release dates).
        assertTrue("v703" in m.ids("v:70"))
        assertTrue("v703" in m.ids("v:70"))
        // Learned today: no day the guide could already show changes (today, tomorrow, the day after).
        for (d in 1..MovieChannelGuide.DAY_COUNT) assertTrue("v703" in m.ids("v:70", july + d * day))
        // After that it's a 1970 film, so the 1980 minimum leaves it out.
        assertFalse("v703" in m.ids("v:70", july + (MovieChannelGuide.DAY_COUNT + 1) * day))
    }

    // ---- Universal Search 2.0: Movie Channel results come from the channels as they play ----

    private fun searchOver(m: MovieChannels) =
        com.iptvapp.data.search.UniversalSearch(repository, db, prefs, { m })

    @Test
    fun searchFindsTitlesOnTheirActualScheduleAndNeverOnesPreferencesLeaveOut() = runBlocking {
        val m = mc()
        val search = searchOver(m)
        val found = search.movieChannelHits("thriller", july)
        assertEquals(0, found.pending)
        val hits = found.hits.filterIsInstance<com.iptvapp.data.search.SearchHit.MovieChannelHit>()
        // The Thriller channels by name.
        assertTrue(hits.any { it.kind == com.iptvapp.data.search.SearchHit.Kind.MC_CHANNEL && it.channel.key == "g:thriller" })
        // Every title found is on that channel's schedule at that very time.
        val titled = hits.filter { it.item != null && it.kind != com.iptvapp.data.search.SearchHit.Kind.MC_CHANNEL }
        assertTrue(titled.isNotEmpty())
        for (h in titled) {
            val slots = m.lineup(h.channel, h.startMs)
            assertTrue(h.toString(), slots.any { it.startMs == h.startMs && it.item.id == h.item!!.id })
            assertTrue(h.stopMs > july)
        }
        // 1975 is before the default 1980: not on any channel, so not in search.
        assertFalse(titled.any { it.item!!.id == "v701" })
    }

    @Test
    fun notInterestedLeavesSearchWhenItLeavesTheSchedule() = runBlocking {
        prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
        val m = mc()
        val title = m.lineup(m.channel("v:70"), july).first { it.item.id == "v702" }.item
        m.notInterested(title)
        val search = searchOver(m)
        fun ids(r: com.iptvapp.data.search.UniversalSearch.MovieChannelResults, from: Long) =
            r.hits.filterIsInstance<com.iptvapp.data.search.SearchHit.MovieChannelHit>()
                .filter { it.kind != com.iptvapp.data.search.SearchHit.Kind.MC_CHANNEL && it.startMs >= from }.map { it.item!!.id }
        // Tomorrow's schedule no longer has it (today's still does).
        val tomorrowStart = MovieChannelSchedule.nextDayStartMs(MovieChannelSchedule.dayStartMs(july, zone), zone)
        assertFalse("v702" in ids(search.movieChannelHits("new thriller", july + day), tomorrowStart))
        m.clearExcluded()
    }

    @Test
    fun applyNowWorksBeforeAnyScheduleWasEverBuilt() = runBlocking {
        // A fresh install: Smart Movie Channels hasn't recorded its start day yet.
        context.getSharedPreferences(SmartPrefsStore.PREFS, Context.MODE_PRIVATE).edit().remove("smart_from_day").commit()
        val m = mc()
        m.setSmartPrefs(SmartPrefs(minYear = 2000), now = true)
        val got = m.ids("g:thriller")
        assertFalse("1995 is before 2000, applied today", "v702" in got)
        assertTrue("v704" in got)
    }

    @Test
    fun clearingNotInterestedKeepsTodayAndRestoresTomorrow() = runBlocking {
        prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
        val m = mc()
        val title = m.lineup(m.channel("v:70"), july).first { it.item.id == "v702" }.item
        m.notInterested(title)
        m.applySmartNow()
        assertFalse("v702" in m.ids("v:70"))
        m.clearExcluded()
        assertTrue(m.excludedMovies().isEmpty())
        assertFalse("today stays as shown", "v702" in m.ids("v:70"))
        assertTrue("back from tomorrow", "v702" in m.ids("v:70", july + day))
        // Apply now brings it back today too.
        assertTrue(m.smartPending())
        m.applySmartNow()
        assertTrue("v702" in m.ids("v:70"))
    }

    @Test
    fun aSearchOutOfTimeStillFindsChannelsByNameAndSaysSchedulesAreLoading() = runBlocking {
        val m = mc()
        val found = searchOver(m).movieChannelHits("thriller", july, budgetMs = 0)
        assertTrue(found.pending > 0)
        assertTrue(found.hits.any { (it as com.iptvapp.data.search.SearchHit.MovieChannelHit).channel.key == "g:thriller" })
    }

    @Test
    fun preferencesSavedForTomorrowOnAFreshInstallStartTomorrow() = runBlocking {
        context.getSharedPreferences(SmartPrefsStore.PREFS, Context.MODE_PRIVATE).edit().remove("smart_from_day").commit()
        val m = mc()
        m.setSmartPrefs(SmartPrefs(minYear = 2000))
        // Nothing opened until tomorrow: the saved choice applies then.
        m.clock = { july + day }
        assertFalse("v702" in m.ids("g:thriller", july + day))
    }

    @Test
    fun markingAgainAfterARestoreKeepsEarlierDaysAsTheyWere() = runBlocking {
        prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
        val m = mc()
        val title = m.lineup(m.channel("v:70"), july).first { it.item.id == "v702" }.item
        m.notInterested(title)
        m.applySmartNow()
        m.restoreExcluded(702)
        // The next day: back on, then marked again (from the day after).
        m.clock = { july + day }
        assertTrue("v702" in m.ids("v:70", july + day))
        m.notInterested(title)
        assertFalse("the first day keeps it out", "v702" in m.ids("v:70", july))
        assertTrue("v702" in m.ids("v:70", july + day))
        assertFalse("v702" in m.ids("v:70", july + 2 * day))
        assertEquals(listOf(702), m.excludedMovies().map { it.streamId })
        m.clearExcluded()
    }

    @Test
    fun aMyChannelsDayWithNothingLeftIsSkippedWhenCatchingUp() = runBlocking {
        prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
        val m = mc()
        m.clock = { july - 3 * day }
        val c = m.saveCustom(CustomChannel(id = CustomChannel.newId(), name = "Thrillers In Order", categoryIds = listOf("70"),
            order = CustomChannel.Order.IN_ORDER, usePrefs = true, createdDay = julyDay - 3))!!
        // Every film of the channel left out for two days, then back.
        for (id in listOf(701, 702, 703, 704)) {
            m.notInterested(MovieChannels.Title("v$id", "Film $id", null, "mp4", 5400, vodStreamId = id))
        }
        m.applySmartNow()
        m.clock = { july - day }
        for (id in listOf(701, 702, 703, 704)) m.restoreExcluded(id)
        m.clock = { july }
        val channel = m.channels(july).first { it.key == c.id }
        // Catching up over the empty days doesn't fail, and the channel plays again.
        assertTrue(m.lineup(channel, july).isNotEmpty())
        m.clearExcluded()
    }

    @Test
    fun aChangeAppliedNowRebuildsTheMyChannelsDaysAfterIt() = runBlocking {
        prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
        val m = mc()
        val c = m.saveCustom(CustomChannel(id = CustomChannel.newId(), name = "Nineties In Order", categoryIds = listOf("90"),
            order = CustomChannel.Order.IN_ORDER, usePrefs = true, createdDay = julyDay))!!
        suspend fun days(x: MovieChannels): Pair<List<String>, List<String>> {
            val ch = x.channels(july).first { it.key == c.id }
            return x.lineup(ch, july).map { it.item.id } to x.lineup(ch, july + day).map { it.item.id }
        }
        // The early-90s films are short, so leaving them out changes how far a day gets.
        runtimeOf = { id -> if (id in 9001..9100 && (id - 9000) % 10 < 5) 1800 else 5400 }
        // A change saved for tomorrow, both days built and kept, then applied today too: tomorrow's
        // own preferences don't change, but where it starts does.
        m.setSmartPrefs(SmartPrefs(minYear = 1995))
        days(m)
        m.applySmartNow()
        val (today, tomorrow) = days(m)
        // Tomorrow carries on from today as it now plays: the same as a fresh start builds.
        val fresh = mc()
        val (freshToday, freshTomorrow) = days(fresh)
        assertEquals(freshToday, today)
        assertEquals(freshTomorrow, tomorrow)
    }

    @Test
    fun afterApplyNowAndARestartTomorrowIsTheSameWhicheverDayIsOpenedFirst() = runBlocking {
        prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
        runtimeOf = { id -> if (id in 9001..9100 && (id - 9000) % 10 < 5) 1800 else 5400 }
        val m = mc()
        val c = m.saveCustom(CustomChannel(id = CustomChannel.newId(), name = "Nineties In Order", categoryIds = listOf("90"),
            order = CustomChannel.Order.IN_ORDER, usePrefs = true, createdDay = julyDay))!!
        suspend fun ch(x: MovieChannels) = x.channels(july).first { it.key == c.id }
        // Today and tomorrow built (and tomorrow's start saved) before the change.
        m.lineup(ch(m), july); m.lineup(ch(m), july + day)
        m.setSmartPrefs(SmartPrefs(minYear = 1995), now = true)
        // A restart, then tomorrow opened first.
        val first = mc()
        val tomorrowFirst = first.lineup(ch(first), july + day).map { it.item.id }
        // Another restart, today then tomorrow.
        val second = mc()
        second.lineup(ch(second), july)
        assertEquals(second.lineup(ch(second), july + day).map { it.item.id }, tomorrowFirst)
    }
}
