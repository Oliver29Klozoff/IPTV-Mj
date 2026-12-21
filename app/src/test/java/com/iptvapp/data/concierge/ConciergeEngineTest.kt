package com.iptvapp.data.concierge

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.concierge.ConciergeQuery.ContentType
import com.iptvapp.data.concierge.ConciergeQuery.Goal
import com.iptvapp.data.concierge.ConciergeQuery.TimeWindow
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.CategoryEntity
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.local.entities.EpgEntity
import com.iptvapp.data.local.entities.SeriesEntity
import com.iptvapp.data.local.entities.VodEntity
import com.iptvapp.data.moviechannels.CustomChannelStore
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.data.search.SearchHit
import com.iptvapp.data.search.UniversalSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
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
import java.util.concurrent.atomic.AtomicInteger

/** The Concierge against a real (in-memory) catalog and guide and a fake provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ConciergeEngineTest {
    private lateinit var context: Context
    private lateinit var db: IptvDatabase
    private lateinit var repository: XtreamRepository
    private lateinit var prefs: PreferencesManager
    private lateinit var mc: MovieChannels
    private lateinit var engine: ConciergeEngine
    private val providerCalls = AtomicInteger()

    /** What the fake provider says about each movie: running time (s) and cast. */
    private val info = mutableMapOf(
        1 to (5400 to "Tom Hanks, Meg Ryan"),
        2 to (7200 to "Someone Else"),
        3 to (6000 to "Tom Hanks, Bruce Willis"),
        4 to (5000 to ""),
        5 to (5000 to ""),
        7 to (5400 to "Tom Hanks, Meg Ryan"),
    )

    private val zone = ZoneId.systemDefault()
    // Tomorrow: the sports finder reads the guide from the real clock, a week ahead.
    private val day = java.time.LocalDate.now(zone).plusDays(1)
    private val noon = day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    private fun at(h: Int, m: Int = 0) = day.atTime(h, m).atZone(zone).toEpochSecond()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        com.iptvapp.util.SportsFinder.forgetCandidates()
        context.filesDir.resolve("movie_channels").deleteRecursively()
        context.getSharedPreferences(CustomChannelStore.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(MovieChannels.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.queryParameter("action")) {
                "get_vod_info" -> {
                    providerCalls.incrementAndGet()
                    val (sec, cast) = info[request.url.queryParameter("vod_id")!!.toInt()] ?: (0 to "")
                    """{"info":{"duration_secs":$sec,"actors":"$cast","genre":"Comedy"}}"""
                }
                else -> { providerCalls.incrementAndGet(); "[]" }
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
                CategoryEntity("10", "Comedy", 0, "vod"),
                CategoryEntity("11", "Action", 0, "vod"),
                CategoryEntity("12", "4K Comedy", 0, "vod"),
                CategoryEntity("66", "XXX Adults", 0, "vod"),
                CategoryEntity("20", "Comedy Series", 0, "series"),
                CategoryEntity("21", "Drama Series", 0, "series"),
                CategoryEntity("30", "Sports", 0, "live"),
            ))
            db.vodDao().upsertVod(listOf(
                movie(1, "Funny One (1994)", "10", "7.5").copy(isFavorite = true),
                movie(2, "Funny Two (1996)", "10", "6.0"),
                movie(3, "Action Hero (1988)", "11", "8.0").copy(isFavorite = true),
                movie(4, "Funny Three (1995)", "10", "8.1").copy(watchedMs = 600_000L, lastWatchedAt = 1L),
                movie(5, "Funny Four (1997)", "10", "7.2"),
                movie(7, "Funny One (1994) [4K]", "12", "7.5"),
                movie(66, "Grown-ups only", "66", "9.0"),
            ))
            db.seriesDao().upsertSeries(listOf(
                SeriesEntity(seriesId = 1, name = "Laughs (1994)", cover = null, plot = null, genre = "Comedy", rating = "8", categoryId = "20"),
                SeriesEntity(seriesId = 2, name = "Serious (1995)", cover = null, plot = null, genre = "Drama", rating = "9", categoryId = "21"),
            ))
            db.channelDao().upsertChannels(listOf(
                channel(100, "ESPN", favorite = true),
                channel(101, "Comedy Central", favorite = true),
                channel(103, "Food Network", favorite = false),
                channel(104, "Hidden One", favorite = true).copy(isHidden = true),
            ))
        }
        repository = XtreamRepository(api, db, prefs, client)
        mc = MovieChannels(context, repository).also { it.usOnly = false }
        engine = ConciergeEngine(repository, db, prefs, UniversalSearch(repository, db, prefs) { mc }) { mc }
    }

    @After
    fun tearDown() {
        db.close()
        context.filesDir.resolve("movie_channels").deleteRecursively()
    }

    private fun movie(id: Int, name: String, category: String, rating: String?) =
        VodEntity(streamId = id, name = name, streamIcon = null, categoryId = category, rating = rating, containerExtension = "mp4", added = null)

    private fun channel(id: Int, name: String, favorite: Boolean) = ChannelEntity(
        streamId = id, name = name, streamIcon = null, categoryId = "30", epgChannelId = null, tvArchive = 0, num = id, isFavorite = favorite,
    )

    private fun guide() = runBlocking {
        db.epgDao().upsertEpg(listOf(
            EpgEntity(-1, "g1", 100, "MLB Baseball: Yankees at Red Sox", "", at(19), at(22), 0, 0),
            EpgEntity(-1, "g0", 100, "SportsCenter", "", at(18), at(19), 0, 0),
            EpgEntity(-1, "c1", 101, "The Daily Show", "", at(11, 50), at(12, 20), 1, 0),
            EpgEntity(-1, "c2", 101, "Late Laughs", "", at(20), at(21), 0, 0, isNewEpisode = true),
            EpgEntity(-1, "f1", 103, "Chopped", "", at(21), at(22), 0, 0),
            EpgEntity(-1, "h1", 104, "Hidden Show", "", at(11), at(13), 1, 0),
        ))
    }

    private fun movieTitles(a: ConciergeEngine.Answer) = a.cards.mapNotNull { (it.hit as? SearchHit.Movie)?.title }

    // ── Movies ──

    @Test fun funnyMoviesBestRatedFavoritesFirstOneCopyEach() = runBlocking {
        val a = engine.answer(ConciergeQuery(genres = listOf("comedy"), types = setOf(ContentType.MOVIES)), noon, zone)
        val titles = movieTitles(a)
        assertEquals("favorite first, then by rating", "Funny One (1994)", titles.first())
        assertEquals("the 4K copy of the same film isn't listed again", 1, titles.count { it.startsWith("Funny One") })
        assertTrue(titles.containsAll(listOf("Funny Three (1995)", "Funny Four (1997)", "Funny Two (1996)")))
        assertFalse(titles.contains("Action Hero (1988)"))
        assertTrue(a.cards.first().reasons.contains("In your favorites"))
        assertEquals("nothing asked of the provider", 0, providerCalls.get())
    }

    @Test fun unwatchedAndNotInterestedAreLeftOut() = runBlocking {
        mc.notInterested(MovieChannels.Title("v5", "Funny Four (1997)", null, "mp4", null, vodStreamId = 5))
        val a = engine.answer(ConciergeQuery(genres = listOf("comedy"), types = setOf(ContentType.MOVIES), unwatched = true), noon, zone)
        val titles = movieTitles(a)
        assertFalse("watched", titles.contains("Funny Three (1995)"))
        assertFalse("not interested", titles.contains("Funny Four (1997)"))
        assertTrue(titles.contains("Funny Two (1996)"))
    }

    @Test fun decadesAndRatingFromTheTitleAndList() = runBlocking {
        val q = ConciergeParser.parse("Only from the 90s rated 7 or higher", ConciergeParser.parse("funny movies", null, 2026).query, 2026).query
        val titles = movieTitles(engine.answer(q, noon, zone))
        assertEquals(setOf("Funny One (1994)", "Funny Three (1995)", "Funny Four (1997)"), titles.toSet())
    }

    @Test fun unknownRunningTimesAreCountedThenCheckedOnRequest() = runBlocking {
        val q = ConciergeQuery(genres = listOf("comedy"), types = setOf(ContentType.MOVIES), maxMinutes = 100)
        val before = engine.answer(q, noon, zone)
        assertTrue("nothing passed off as a match", movieTitles(before).isEmpty())
        assertTrue(before.lines.any { it.contains("running time hasn't been checked") })
        val lookUp = before.lookUp
        assertNotNull(lookUp)
        assertEquals(0, providerCalls.get())
        assertTrue(engine.lookUp(lookUp!!) > 0)
        val after = movieTitles(engine.answer(q, noon, zone))
        assertTrue("90 minutes", after.contains("Funny One (1994)"))
        assertFalse("2 hours", after.contains("Funny Two (1996)"))
        assertTrue("83 minutes", after.contains("Funny Three (1995)"))
    }

    @Test fun aKnownCastWithoutARunningTimeIsStillChecked() = runBlocking {
        val q = ConciergeQuery(genres = listOf("comedy"), types = setOf(ContentType.MOVIES), maxMinutes = 100)
        engine.lookUp(engine.answer(q, noon, zone).lookUp!!)
        // The running times are lost (an older save); the cast and genres are still known.
        context.filesDir.resolve("movie_channels").listFiles()!!.filter { it.name.startsWith("runtimes-") }.forEach { it.delete() }
        mc = MovieChannels(context, repository).also { it.usOnly = false }
        engine = ConciergeEngine(repository, db, prefs, UniversalSearch(repository, db, prefs) { mc }) { mc }
        val lost = engine.answer(q, noon, zone)
        assertTrue(movieTitles(lost).isEmpty())
        val before = providerCalls.get()
        assertTrue(engine.lookUp(lost.lookUp!!) > 0)
        assertTrue(providerCalls.get() > before)
        assertTrue(movieTitles(engine.answer(q, noon, zone)).contains("Funny One (1994)"))
    }

    @Test fun aFilmCountsWhenAnyCopyFits() = runBlocking {
        // Two copies of one film: the HD one is too long, the 4K one isn't.
        info[1] = 7800 to "Tom Hanks"
        val q = ConciergeQuery(genres = listOf("comedy"), types = setOf(ContentType.MOVIES), maxMinutes = 100)
        // The first check finds the HD copy too long; the 4K copy is still offered for checking, then fits.
        engine.lookUp(engine.answer(q, noon, zone).lookUp!!)
        val again = engine.answer(q, noon, zone)
        assertFalse(movieTitles(again).any { it.startsWith("Funny One") })
        engine.lookUp(again.lookUp!!)
        assertTrue(movieTitles(engine.answer(q, noon, zone)).contains("Funny One (1994) [4K]"))
        // Starred only as the 4K copy: still a favorite film.
        db.vodDao().upsertVod(listOf(
            movie(1, "Funny One (1994)", "10", "7.5").copy(isFavorite = false),
            movie(7, "Funny One (1994) [4K]", "12", "7.5").copy(isFavorite = true),
            movie(3, "Action Hero (1988)", "11", "8.0").copy(isFavorite = false),
        ))
        val favs = movieTitles(engine.answer(ConciergeQuery(types = setOf(ContentType.MOVIES), favoritesOnly = true, genres = listOf("comedy")), noon, zone))
        assertEquals(listOf("Funny One (1994) [4K]"), favs)
    }

    @Test fun kidsProfileSeesNothingAdult() = runBlocking {
        val q = ConciergeQuery(types = setOf(ContentType.MOVIES), minRating = 8.5)
        assertEquals(listOf("Grown-ups only"), movieTitles(engine.answer(q, noon, zone)))
        prefs.setActiveProfileKids(true)
        assertTrue(movieTitles(engine.answer(q, noon, zone)).isEmpty())
        assertTrue(engine.answer(ConciergeQuery(words = "grown"), noon, zone).cards.isEmpty())
    }

    @Test fun plainWordsAreTheOrdinarySearch() = runBlocking {
        val a = engine.answer(ConciergeQuery(words = "funny one"), noon, zone)
        assertTrue(a.cards.all { it.searchStyle })
        assertTrue(a.cards.any { it.title == "Funny One (1994)" })
        val none = engine.answer(ConciergeQuery(words = "zzzz nothing"), noon, zone)
        assertTrue(none.cards.isEmpty())
        assertNotNull(none.empty)
    }

    // ── Series ──

    @Test fun seriesByGenreAndProfileHistory() = runBlocking {
        val a = engine.answer(ConciergeQuery(types = setOf(ContentType.SERIES), genres = listOf("comedy")), noon, zone)
        assertEquals(listOf("Laughs (1994)"), a.cards.map { it.title })
        val cast = engine.answer(ConciergeQuery(types = setOf(ContentType.SERIES), actors = listOf("Tom Hanks")), noon, zone)
        assertTrue(cast.cards.isEmpty())
        assertTrue(cast.lines.any { it.contains("only known for movies") })
    }

    // ── Live TV ──

    @Test fun favoriteChannelsRightNow() = runBlocking {
        guide()
        val q = ConciergeParser.parse("What's on my favorite channels right now?", null, 2026).query
        val a = engine.answer(q, noon, zone)
        assertEquals(listOf("The Daily Show"), a.cards.map { it.title })
        assertEquals(SearchHit.Kind.ON_NOW, a.cards[0].hit.kind)
    }

    @Test fun worthWatchingTonight() = runBlocking {
        guide()
        val a = engine.answer(ConciergeParser.parse("What's worth watching tonight?", null, 2026).query, noon, zone)
        val titles = a.cards.map { it.title }
        assertTrue(titles.contains("MLB Baseball: Yankees at Red Sox"))
        assertTrue(titles.contains("Late Laughs"))
        assertFalse("not a favorite, not a game", titles.contains("Chopped"))
        assertFalse("hidden channel", titles.contains("Hidden Show"))
        val game = a.cards.first { it.title.startsWith("MLB") }
        assertTrue(game.reasons.any { it.startsWith("Game") })
        assertTrue(a.cards.first { it.title == "Late Laughs" }.reasons.contains("New episode"))
    }

    @Test fun gamesTonightAreOnlyTheGames() = runBlocking {
        guide()
        val a = engine.answer(ConciergeParser.parse("games tonight", null, 2026).query, noon, zone)
        assertEquals("a studio show on the game's channel isn't a game", listOf("MLB Baseball: Yankees at Red Sox"), a.cards.map { it.title })
        assertTrue(a.cards[0].reasons.contains("Game · MLB"))
    }

    @Test fun titleWordsInAnyOrderAndMillisecondGuides() = runBlocking {
        guide()
        // This provider's guide is in milliseconds.
        db.epgDao().upsertEpg(listOf(EpgEntity(-1, "m1", 103, "Red Sox vs Yankees Replay", "", at(20) * 1000, at(21) * 1000, 0, 0)))
        val q = ConciergeQuery(words = "Yankees Red Sox", time = TimeWindow.TONIGHT, types = setOf(ContentType.LIVE))
        val titles = engine.answer(q, noon, zone).cards.map { it.title }
        assertTrue(titles.contains("Red Sox vs Yankees Replay"))
        assertTrue(titles.contains("MLB Baseball: Yankees at Red Sox"))
        val remind = engine.answer(ConciergeQuery(goal = Goal.REMIND, remindAbout = "Yankees Replay"), noon, zone)
        assertEquals(listOf("Red Sox vs Yankees Replay"), remind.cards.map { it.title })
    }

    @Test fun aMatchAfterThousandsOfNearMissesIsStillFound() = runBlocking {
        guide()
        // 2,500 earlier airings with "Yankees" but not "Red Sox" come first in the guide.
        db.epgDao().upsertEpg((1..2500).map { EpgEntity(-1, "n$it", 100, "Yankees Pregame $it", "", at(18), at(19), 0, 0) })
        val q = ConciergeQuery(words = "Yankees Red Sox", time = TimeWindow.TONIGHT, types = setOf(ContentType.LIVE))
        assertTrue(engine.answer(q, noon, zone).cards.map { it.title }.contains("MLB Baseball: Yankees at Red Sox"))
    }

    @Test fun excludedWordsHoldOnFavoritesAndGames() = runBlocking {
        guide()
        val q = ConciergeQuery(time = TimeWindow.TONIGHT, types = setOf(ContentType.LIVE), favoritesOnly = true)
        val all = engine.answer(q, noon, zone).cards.map { it.title }
        assertTrue(all.contains("Late Laughs"))
        val without = engine.answer(q.copy(excludeWords = listOf("laughs")), noon, zone).cards.map { it.title }
        assertFalse(without.contains("Late Laughs"))
        val games = engine.answer(ConciergeQuery(time = TimeWindow.TONIGHT, types = setOf(ContentType.LIVE), sports = true, excludeWords = listOf("yankees")), noon, zone)
        assertTrue(games.cards.none { it.title.contains("Yankees") })
    }

    @Test fun favoritesOnlyHoldsForTitleSearches() = runBlocking {
        guide()
        val q = ConciergeQuery(words = "chopped", favoritesOnly = true, time = TimeWindow.TONIGHT, types = setOf(ContentType.LIVE))
        assertTrue("Food Network isn't a favorite", engine.answer(q, noon, zone).cards.isEmpty())
        assertEquals(listOf("Chopped"), engine.answer(q.copy(favoritesOnly = false), noon, zone).cards.map { it.title })
    }

    @Test fun guideCantAnswerGenres() = runBlocking {
        guide()
        val a = engine.answer(ConciergeQuery(types = setOf(ContentType.LIVE), genres = listOf("comedy"), time = TimeWindow.TONIGHT), noon, zone)
        assertTrue(a.cards.isEmpty())
        assertTrue(a.lines.any { it.contains("doesn't list genres") })
    }

    @Test fun noGuideSaysSo() = runBlocking {
        val a = engine.answer(ConciergeQuery(time = TimeWindow.TONIGHT), noon, zone)
        assertTrue(a.cards.isEmpty())
        assertTrue(a.lines.any { it.contains("hasn't downloaded") })
    }

    // ── Reminders ──

    @Test fun aTeamWithNoGameInTheGuideStillGetsTheTeamAlert() = runBlocking {
        guide()
        val a = engine.answer(ConciergeParser.parse("remind me when the Celtics play", null, 2026).query, noon, zone)
        assertTrue(a.cards.isEmpty())
        assertEquals(ConciergeEngine.AlertKind.TEAM, a.alertOffer?.kind)
    }

    @Test fun aShowOnAHiddenChannelDoesntHideTheSameAiringElsewhere() = runBlocking {
        guide()
        // Same show, same time: first on the hidden channel (104), then on Food Network (103).
        db.epgDao().upsertEpg(listOf(
            EpgEntity(-1, "x1", 104, "Baking Battle", "", at(20), at(21), 0, 0),
            EpgEntity(-1, "x2", 103, "Baking Battle", "", at(20), at(21), 0, 0),
        ))
        val a = engine.answer(ConciergeQuery(goal = Goal.REMIND, remindAbout = "Baking Battle"), noon, zone)
        assertEquals(listOf(103), a.cards.map { it.remind!!.streamId })
    }

    @Test fun aGameOnAHiddenFeedIsOfferedOnAnotherOne() = runBlocking {
        guide()
        // The same game on Food Network too; ESPN (the favorite, ranked first) is then hidden.
        db.epgDao().upsertEpg(listOf(EpgEntity(-1, "g2", 103, "MLB Baseball: Yankees at Red Sox", "", at(19), at(22), 0, 0)))
        db.channelDao().setHidden(100, true)
        val a = engine.answer(ConciergeQuery(goal = Goal.REMIND, remindAbout = "Yankees"), noon, zone)
        assertEquals(listOf("MLB Baseball: Yankees at Red Sox"), a.cards.map { it.title })
        assertEquals(103, a.cards[0].remind!!.streamId)
    }

    @Test fun teamReminderFindsTheGameAndOffersTheTeamAlert() = runBlocking {
        guide()
        val a = engine.answer(ConciergeParser.parse("Remind me when the Yankees play", null, 2026).query, noon, zone)
        assertEquals(listOf("MLB Baseball: Yankees at Red Sox"), a.cards.map { it.title })
        val r = a.cards[0].remind
        assertNotNull(r)
        assertEquals(100, r!!.streamId)
        assertEquals(at(19) * 1000, r.startMs)
        assertEquals(ConciergeEngine.AlertKind.TEAM, a.alertOffer?.kind)
        assertFalse(a.alertOffer!!.alreadyOn)
        // Nothing was set just by asking.
        assertTrue(prefs.getShowAlertKeywords().isEmpty())
    }

    @Test fun showReminderAndMissingShow() = runBlocking {
        guide()
        val a = engine.answer(ConciergeQuery(goal = Goal.REMIND, remindAbout = "Chopped"), noon, zone)
        assertEquals(listOf("Chopped"), a.cards.map { it.title })
        assertEquals(ConciergeEngine.AlertKind.SHOW, a.alertOffer?.kind)
        val none = engine.answer(ConciergeQuery(goal = Goal.REMIND, remindAbout = "Jeopardy"), noon, zone)
        assertTrue(none.cards.isEmpty())
        assertTrue(none.empty!!.contains("isn't in your TV guide"))
    }

    // ── Smart Channel ──

    @Test fun channelWithFavoriteActorsNeedsTheirCastThenSavesNothing() = runBlocking {
        val q = ConciergeParser.parse("Create a channel with my favorite actors", null, 2026).query
        val first = engine.answer(q, noon, zone)
        assertNull("no rules before the cast is known", first.channelRules)
        val lookUp = first.lookUp
        assertNotNull(lookUp)
        engine.lookUp(lookUp!!)
        val second = engine.answer(q, noon, zone)
        assertNotNull(second.channelRules)
        assertTrue(second.channelRules!!.actors.contains("Tom Hanks"))
        assertTrue("nothing saved", mc.customDefinitions().isEmpty())
    }

    @Test fun findingMoviesWithFavoriteActors() = runBlocking {
        val q = ConciergeParser.parse("movies with my favorite actors", null, 2026).query
        assertTrue(q.favoriteActors)
        val first = engine.answer(q, noon, zone)
        assertTrue("no movies rather than every movie", movieTitles(first).isEmpty())
        engine.lookUp(first.lookUp!!)
        val titles = movieTitles(engine.answer(q, noon, zone))
        assertTrue(titles.isNotEmpty())
        assertTrue("only Tom Hanks and Meg Ryan films", titles.all { it.startsWith("Funny One") || it.startsWith("Action Hero") })
    }

    @Test fun aChannelSaysWhatItCantKeep() = runBlocking {
        val q = ConciergeParser.parse("make a channel of comedy movies under 2 hours", null, 2026).query
        val a = engine.answer(q, noon, zone)
        assertNotNull(a.channelRules)
        assertTrue(a.lines.any { it.contains("can't choose by running time") })
        val only = engine.answer(ConciergeQuery(goal = Goal.CREATE_CHANNEL, maxMinutes = 100), noon, zone)
        assertNull(only.channelRules)
        assertTrue(only.empty!!.contains("can't choose by running time"))
    }

    @Test fun aReminderKeepsToTheAskedTime() = runBlocking {
        guide()
        val q = ConciergeParser.parse("remind me when Chopped is on tomorrow", null, 2026).query
        assertEquals(TimeWindow.TOMORROW, q.time)
        val tomorrow = engine.answer(q, noon, zone)
        assertTrue(tomorrow.cards.isEmpty())
        assertTrue(tomorrow.empty!!.contains("tomorrow"))
        assertEquals(listOf("Chopped"), engine.answer(q.copy(time = TimeWindow.TONIGHT), noon, zone).cards.map { it.title })
    }

    @Test fun channelFromWords() = runBlocking {
        val a = engine.answer(ConciergeParser.parse("make a channel of 90s comedy movies", null, 2026).query, noon, zone)
        assertEquals(listOf("comedy"), a.channelRules!!.genres)
        assertEquals(listOf(1990), a.channelRules!!.decades)
        assertTrue(a.cards.isNotEmpty())
        assertTrue(mc.customDefinitions().isEmpty())
    }

    // ── Cancellation ──

    @Test fun aNewRequestCancelsTheOldOne() = runBlocking {
        val job = async { engine.answer(ConciergeQuery(genres = listOf("comedy"), types = setOf(ContentType.MOVIES, ContentType.SERIES)), noon, zone) }
        job.cancel()
        yield()
        assertTrue(job.isCancelled)
        try { job.await(); org.junit.Assert.fail("should be cancelled") } catch (_: CancellationException) {}
    }
}
