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

/**
 * v8.33 Smart Channel Control: Start from beginning and Play now move a channel's schedule so the
 * title starts now; the rest follows, skipped titles come round again, and nothing is saved until
 * the player says the title is playing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MovieChannelPlayNowTest {
    private lateinit var context: Context
    private lateinit var db: IptvDatabase
    private lateinit var repository: XtreamRepository
    private lateinit var prefs: PreferencesManager

    private val zone = ZoneId.systemDefault()
    private val minute = 60_000L
    private val july = java.time.LocalDate.of(2026, 7, 15).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    private val julyDay = MovieChannelSchedule.dayNumber(MovieChannelSchedule.dayStartMs(july, zone), zone)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.filesDir.resolve("movie_channels").deleteRecursively()
        for (p in listOf(CustomChannelStore.PREFS, MovieChannels.PREFS, SmartPrefsStore.PREFS)) {
            context.getSharedPreferences(p, Context.MODE_PRIVATE).edit().clear().commit()
        }
        context.getSharedPreferences(SmartPrefsStore.PREFS, Context.MODE_PRIVATE).edit().putLong("smart_from_day", julyDay - 30).commit()
        db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        // Every movie runs 90 minutes.
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = if (request.url.queryParameter("action") == "get_vod_info") """{"info":{"duration_secs":5400}}""" else "[]"
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val api = Retrofit.Builder().baseUrl("http://localhost/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build()
            .create(XtreamApiService::class.java)
        prefs = PreferencesManager(context)
        runBlocking {
            prefs.saveCredentials("http://provider.test", "u", "p")
            prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
            db.categoryDao().upsertCategories(listOf(CategoryEntity("90", "EN | Nineties", 0, "vod"), CategoryEntity("91", "EN | Others", 0, "vod")))
            db.vodDao().upsertVod(
                (1..40).map { movie(9000 + it, "90", "Nineties Film $it (${1990 + it % 10})") } +
                    (1..40).map { movie(9100 + it, "91", "Other Film $it (${2000 + it % 10})") }
            )
        }
        repository = XtreamRepository(api, db, prefs, client)
    }

    @After
    fun tearDown() {
        db.close()
        context.filesDir.resolve("movie_channels").deleteRecursively()
    }

    private fun movie(id: Int, category: String, name: String) = VodEntity(
        streamId = id, name = name, streamIcon = null, categoryId = category, rating = null,
        containerExtension = "mp4", added = null,
    )

    private fun mc() = MovieChannels(context, repository).also { it.usOnly = false; it.clock = { july } }
    private suspend fun MovieChannels.channel(key: String) = channels(july).first { it.key == key }
    private suspend fun MovieChannels.onAt(key: String, at: Long) = MovieChannelSchedule.playingAt(lineup(channel(key), at), at)!!
    private suspend fun MovieChannels.after(key: String, at: Long, n: Int) =
        lineup(channel(key), at).filter { it.startMs > at }.take(n).map { it.item.id }

    @Test
    fun playNowStartsTheTitleNowAndTheRestFollowsInOrder() = runBlocking {
        val m = mc()
        val key = "v:90"
        val slots = m.lineup(m.channel(key), july).filter { it.endMs > july }
        val (on, skipped, picked) = Triple(slots[0], slots[1], slots[2])
        val following = slots.drop(3).take(3).map { it.item.id }

        val tune = m.planShift(m.channel(key), picked.startMs, { july }, expectId = picked.item.id)!!
        assertEquals(picked.item.id, tune.title.id)
        assertEquals(0L, tune.offsetMs)
        assertEquals(july, tune.slotStartMs)
        // Nothing saved until the player says it's playing: the schedule is as it was.
        assertEquals(on.item.id, m.onAt(key, july).item.id)

        assertTrue(m.commitShift(tune.shift!!))
        val now = m.onAt(key, july)
        assertEquals(picked.item.id, now.item.id)
        assertEquals(july, now.startMs)
        // The rest carries on from it, end to start, in the old order.
        assertEquals(following, m.after(key, july, 3))
        // What it skipped isn't played next (no return to the old schedule).
        assertFalse(skipped.item.id == m.after(key, july, 1).first())
        assertFalse(on.item.id == m.after(key, july, 1).first())
        // Kept: a new screen (MKTV restarted) sees the same.
        assertEquals(picked.item.id, mc().onAt(key, july).item.id)
    }

    @Test
    fun startFromBeginningPlaysTheTitleOnNowFromZero() = runBlocking {
        val m = mc()
        val key = "v:90"
        val on = m.onAt(key, july)
        val next = m.after(key, july, 1).first()
        val at = on.startMs + 40 * minute
        val tune = m.planShift(m.channel(key), on.startMs, { at }, expectId = on.item.id)!!
        assertTrue(m.commitShift(tune.shift!!))
        val again = m.onAt(key, at)
        assertEquals(on.item.id, again.item.id)
        assertEquals(at, again.startMs)
        assertEquals(next, m.after(key, at, 1).first())
    }

    @Test
    fun anOlderChangeNeverReplacesANewerOneAndBackToScheduleWins() = runBlocking {
        val m = mc()
        val key = "v:90"
        val slots = m.lineup(m.channel(key), july).filter { it.endMs > july }
        val first = m.planShift(m.channel(key), slots[1].startMs, { july })!!
        val second = m.planShift(m.channel(key), slots[2].startMs, { july })!!
        assertTrue(m.commitShift(second.shift!!))
        // The slower first one starts playing afterwards: it doesn't undo the newer choice.
        assertFalse(m.commitShift(first.shift!!))
        assertEquals(slots[2].item.id, m.onAt(key, july).item.id)
        // Saved twice (a screen recreated): changes nothing.
        assertFalse(m.commitShift(second.shift!!))

        val third = m.planShift(m.channel(key), m.lineup(m.channel(key), july).first { it.startMs > july }.startMs, { july })!!
        m.backToSchedule(m.channel(key))
        assertFalse(m.commitShift(third.shift!!))
        assertEquals(0L, m.channel(key).delayMs)
        assertEquals(slots[0].item.id, m.onAt(key, july).item.id)
    }

    @Test
    fun aChangedScheduleIsRefusedRatherThanPlayingTheWrongTitle() = runBlocking {
        val m = mc()
        val key = "v:90"
        val later = m.lineup(m.channel(key), july).first { it.startMs > july }
        assertNull(m.planShift(m.channel(key), later.startMs, { july }, expectId = "v-not-this-one"))
        // A title already over can't be started from here.
        val over = m.lineup(m.channel(key), july).first { it.endMs <= july }
        assertNull(m.planShift(m.channel(key), over.startMs, { july }, expectId = over.item.id))
    }

    @Test
    fun oneChannelsChangeLeavesOtherChannelsProfilesAndTheDayBoundaryAlone() = runBlocking {
        val m = mc()
        val other = m.lineup(m.channel("v:91"), july).map { it.item.id to it.startMs }
        val picked = m.lineup(m.channel("v:90"), july).first { it.startMs > july + 60 * minute }
        assertTrue(m.commitShift(m.planShift(m.channel("v:90"), picked.startMs, { july })!!.shift!!))
        assertEquals(other, m.lineup(m.channel("v:91"), july).map { it.item.id to it.startMs })
        assertEquals(0L, m.channel("v:91").delayMs)

        // Through tomorrow's 5 AM and past midnight: no gap, no overlap, no reset.
        val moved = m.channel("v:90")
        val tomorrow = july + 24 * 60 * minute
        for (t in listOf(july + 13 * 60 * minute, july + 17 * 60 * minute, tomorrow)) {
            val slots = m.lineup(moved, t)
            assertNotNull("something on at $t", MovieChannelSchedule.playingAt(slots, t))
            slots.zipWithNext().forEach { (a, b) -> assertEquals(a.endMs, b.startMs) }
        }
        assertEquals(moved.delayMs, m.channel("v:90").delayMs)

        // Another profile keeps the channel's own schedule.
        prefs.switchProfilePrefs("play-now-other-profile", kids = false, removeNames = emptySet()) {}
        assertEquals(0L, m.channel("v:90").delayMs)
        prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
        assertEquals(moved.delayMs, m.channel("v:90").delayMs)
    }

    @Test
    fun aLoopingMyChannelCarriesOnFromThePickedTitleAndWrapsRound() = runBlocking {
        val m = mc()
        val (a, b, c, d) = listOf("v9001", "v9002", "v9003", "v9004")
        val def = CustomChannel(
            CustomChannel.newId(), "Four", picks = listOf(a, b, c, d),
            order = CustomChannel.Order.IN_ORDER, createdDay = julyDay,
        )
        m.saveCustom(def)
        val key = def.id
        val on = m.onAt(key, july)
        val order = listOf(a, b, c, d)
        // Two titles on from the one playing ("C while A plays").
        val pick = m.lineup(m.channel(key), july).first { it.startMs > july && it.item.id == order[(order.indexOf(on.item.id) + 2) % 4] }
        assertTrue(m.commitShift(m.planShift(m.channel(key), pick.startMs, { july }, expectId = pick.item.id)!!.shift!!))
        val i = order.indexOf(pick.item.id)
        val expected = (0 until 4).map { order[(i + it) % 4] }
        assertEquals(expected, listOf(m.onAt(key, july).item.id) + m.after(key, july, 3))
        // The channel's own list is untouched.
        assertEquals(listOf(a, b, c, d), m.customDefinitions().first { it.id == key }.picks)
    }
}
