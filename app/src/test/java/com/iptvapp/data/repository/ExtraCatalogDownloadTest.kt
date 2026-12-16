package com.iptvapp.data.repository

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.moviechannels.MovieChannels
import kotlinx.coroutines.flow.first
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
import java.util.concurrent.ConcurrentLinkedQueue

/** The extra providers' movies and series download on their own for Movie Channels and My Channels. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExtraCatalogDownloadTest {
    private lateinit var context: Context
    private lateinit var db: IptvDatabase
    private lateinit var prefs: PreferencesManager
    private lateinit var repository: XtreamRepository
    /** "host action" for every catalog request. */
    private val asked = ConcurrentLinkedQueue<String>()
    @Volatile private var extraCode = 200

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val host = request.url.host
            val action = request.url.queryParameter("action")
            asked += "$host $action"
            val code = if (host == "backup.test") extraCode else 200
            val body = when {
                code != 200 -> "{}"
                host != "backup.test" -> "[]"
                action == "get_vod_categories" -> """[{"category_id":"7","category_name":"Movies","parent_id":0}]"""
                action == "get_vod_streams" -> """[
                    {"num":1,"name":"Alien (1979)","stream_type":"movie","stream_id":11,"category_id":"7","container_extension":"mkv"},
                    {"num":2,"name":"Heat (1995)","stream_type":"movie","stream_id":12,"category_id":"7","container_extension":"mkv"}]"""
                action == "get_series_categories" -> """[{"category_id":"8","category_name":"Shows","parent_id":0}]"""
                action == "get_series" -> """[{"num":1,"name":"Columbo","series_id":21,"category_id":"8"}]"""
                else -> "[]"
            }
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(code)
                .message(if (code == 200) "OK" else "Blocked")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val api = Retrofit.Builder().baseUrl("http://localhost/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build()
            .create(XtreamApiService::class.java)
        prefs = PreferencesManager(context)
        runBlocking {
            prefs.saveCredentials("http://provider.test", "u", "p")
            prefs.saveExtraServersWithNick(listOf(listOf("http://backup.test", "u2", "p2", "Trex", "", "true", "xtream", "")))
            prefs.setLastExtraCatalogRefresh(0L)
            prefs.setLastExtraCatalogAttempt(0L)
        }
        repository = XtreamRepository(api, db, prefs, client)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun missingCatalogsDownloadOnceAndOnlyFromTheExtraProvider() = runBlocking {
        var started = false
        val first = repository.refreshExtraCatalogs(force = false) { started = true }
        assertTrue(first.ran)
        assertTrue(started)
        assertEquals(mapOf("Trex" to 2), first.movies)
        assertEquals(mapOf("Trex" to 1), first.series)
        assertTrue(first.failed.isEmpty())
        assertEquals(setOf(0), db.mergedVodDao().serverIndexesStored().toSet())
        assertEquals(setOf(0), db.mergedSeriesDao().serverIndexesStored().toSet())
        // The main provider's own catalog isn't fetched a second time into the extras' table.
        assertFalse(asked.toString(), asked.any { it.startsWith("provider.test") })
        assertTrue(prefs.lastExtraCatalogRefresh.first() > 0)

        // Stored and fresh: nothing to do.
        asked.clear()
        assertFalse(repository.refreshExtraCatalogs(force = false).ran)
        assertTrue(asked.isEmpty())
        // The Refresh button always downloads.
        assertTrue(repository.refreshExtraCatalogs(force = true).ran)
        assertTrue(asked.contains("backup.test get_vod_streams"))
        assertEquals("Trex: 2 movies · 1 series",
            MovieChannels.extrasMessage(repository.refreshExtraCatalogs(force = true)))
    }

    @Test
    fun aBlockedProviderSaysWhyWithoutStampingSuccess() = runBlocking {
        extraCode = 451
        val r = repository.refreshExtraCatalogs(force = false)
        assertTrue(r.ran)
        assertFalse(r.stored)
        assertEquals(mapOf("Trex" to "movies server returned 451, series server returned 451"), r.failed)
        assertEquals("Trex: movies server returned 451, series server returned 451", MovieChannels.extrasMessage(r))
        assertEquals(0L, prefs.lastExtraCatalogRefresh.first())
        // Not tried again straight away; the half-hour wait applies.
        assertFalse(repository.refreshExtraCatalogs(force = false).ran)
    }

    @Test
    fun noExtraProviderDoesNothing() = runBlocking {
        prefs.saveExtraServersWithNick(emptyList())
        assertFalse(repository.refreshExtraCatalogs(force = true).ran)
        assertEquals("", MovieChannels.extrasMessage(XtreamRepository.ExtraCatalogResult(ran = false)))
    }

    @Test
    fun whenItIsDue() {
        val now = 10L * 24 * 60 * 60 * 1000
        val hour = 60 * 60 * 1000L
        // Fresh and complete.
        assertFalse(XtreamRepository.extraCatalogDue(now, now - hour, now - hour, missing = false))
        // A day old.
        assertTrue(XtreamRepository.extraCatalogDue(now, now - 25 * hour, now - 25 * hour, missing = false))
        // Missing, but tried a few minutes ago.
        assertFalse(XtreamRepository.extraCatalogDue(now, now - hour, now - 60_000, missing = true))
        assertTrue(XtreamRepository.extraCatalogDue(now, now - hour, now - hour, missing = true))
        // Never downloaded.
        assertTrue(XtreamRepository.extraCatalogDue(now, 0, 0, missing = true))
        // Clock set back.
        assertTrue(XtreamRepository.extraCatalogDue(now, now + hour, now + hour, missing = false))
    }

    @Test
    fun reasonsNeverCarryAddresses() {
        assertEquals("timed out", XtreamRepository.shortReason("Timed out"))
        assertEquals("server returned 451", XtreamRepository.shortReason("Server returned 451"))
        assertEquals("didn't download", XtreamRepository.shortReason("Failed to connect to backup.test/1.2.3.4:80"))
    }
}
