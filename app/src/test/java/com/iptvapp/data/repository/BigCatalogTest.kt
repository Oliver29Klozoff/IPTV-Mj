package com.iptvapp.data.repository

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.iptvapp.data.api.CatalogConverterFactory
import com.iptvapp.data.api.CatalogTooBig
import com.iptvapp.data.api.VodStream
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.VodEntity
import com.iptvapp.util.Resource
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/**
 * v8.72: a server that joined six providers listed 1.5 million movies, and reading them closed the
 * app at every start. A list the device can't hold is now a refresh that failed, with a reason.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BigCatalogTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val json = "application/json".toMediaType()
    private lateinit var db: IptvDatabase
    private lateinit var prefs: PreferencesManager
    private val answers = HashMap<String, () -> ResponseBody>()

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        prefs = PreferencesManager(context)
        prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
        prefs.saveCredentials("http://provider.test", "u", "p")
    }

    @After fun tearDown() = db.close()

    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(answers[request.url.queryParameter("action").orEmpty()]?.invoke() ?: "[]".toResponseBody(json)).build()
    }.build()

    private fun repository(factory: CatalogConverterFactory) = XtreamRepository(
        Retrofit.Builder().baseUrl("http://localhost/").client(client).addConverterFactory(factory)
            .addConverterFactory(GsonConverterFactory.create()).build().create(XtreamApiService::class.java),
        db, prefs, client,
    )

    private fun movie(id: Int) =
        """{"num":$id,"name":"Movie $id","stream_type":"movie","stream_id":$id,"stream_icon":null,"rating":7.5,"rating_5based":3.7,"added":"1700000000","category_id":"12","container_extension":"mkv","is_adult":"0"}"""

    private fun some(ids: IntRange) = { ids.joinToString(",", "[", "]", transform = ::movie).toResponseBody(json) }

    /** A list that never ends. [sent] is how much of it was asked for. */
    private class Endless(val row: (Int) -> String) : Source {
        var sent = 0L; var closed = false; private var id = 0
        override fun read(sink: Buffer, byteCount: Long): Long {
            val text = (if (id == 0) "[" else ",") + row(++id)
            sink.writeUtf8(text); sent += text.length
            return text.length.toLong()
        }
        override fun timeout() = Timeout.NONE
        override fun close() { closed = true }
    }

    @Test fun aListThatNeverEndsStopsAndKeepsWhatIsStored() = runBlocking {
        db.vodDao().upsertVod(listOf(VodEntity(7, "Mine", null, "1", null, "mkv", "7", isFavorite = true), VodEntity(8, "Other", null, "1", null, "mkv", "8")))
        val endless = Endless(::movie)
        answers["get_vod_streams"] = { endless.buffer().asResponseBody(json) }
        val r = repository(CatalogConverterFactory(maxTitles = 3_000, memoryLow = { false }))
        val result = r.fetchVodStreams()
        assertTrue("$result", (result as Resource.Error).cause is CatalogTooBig)
        assertTrue(result.keptCatalogMessage(), result.keptCatalogMessage()!!.startsWith("Too many movies for this device (over 3,000)."))
        assertTrue("closed, so nothing more is downloaded", endless.closed)
        assertTrue("${endless.sent}", endless.sent < 1_000_000)
        assertEquals(listOf(true, false), listOf(7, 8).map { db.vodDao().getVodByStreamId(it)!!.isFavorite })
        assertEquals(2, db.vodDao().getCount())

        // Not downloaded again on its own, for this list only, until one loads.
        assertTrue(r.catalogWasTooBig("movie"))
        assertFalse(r.catalogWasTooBig("series"))
        answers["get_vod_streams"] = some(1..20)
        assertTrue(r.fetchVodStreams() is Resource.Success)
        assertFalse(r.catalogWasTooBig("movie"))
        assertEquals(20, db.vodDao().getCount())
    }

    @Test fun lowMemoryStopsItBeforeTheCount() = runBlocking {
        answers["get_vod_streams"] = { Endless(::movie).buffer().asResponseBody(json) }
        val result = repository(CatalogConverterFactory(memoryLow = { true })).fetchVodStreams()
        val why = (result as Resource.Error).cause as CatalogTooBig
        assertEquals(1_999, why.seen)
    }

    @Test fun runningOutOfMemoryIsAFailedRefreshNotACrash() = runBlocking {
        answers["get_series"] = { Endless { """{"num":$it,"name":"Show $it","series_id":$it,"category_id":"1"}""" }.buffer().asResponseBody(json) }
        val result = repository(CatalogConverterFactory(memoryLow = { throw OutOfMemoryError("test") })).fetchSeries()
        assertEquals("series", ((result as Resource.Error).cause as CatalogTooBig).kind)
    }

    /** An extra provider without stored lists is tried every half hour: not one that was too big. */
    @Test fun anExtraProvidersBigListIsNotDownloadedAgainOnItsOwn() = runBlocking {
        prefs.saveExtraServersWithNick(listOf(listOf("http://backup.test", "u2", "p2", "Joined", "", "true", "xtream", "")))
        prefs.setLastExtraCatalogRefresh(0L); prefs.setLastExtraCatalogAttempt(0L)
        var asked = 0; var shows = 0
        answers["get_vod_streams"] = { asked++; Endless(::movie).buffer().asResponseBody(json) }
        answers["get_series"] = { shows++; """[{"num":1,"name":"Columbo","series_id":21,"category_id":"8"}]""".toResponseBody(json) }
        val r = repository(CatalogConverterFactory(maxTitles = 3_000, memoryLow = { false }))
        val first = r.refreshExtraCatalogs(force = false)
        assertEquals(mapOf("Joined" to "movies list too big for this device"), first.failed)
        assertEquals(mapOf("Joined" to 1), first.series)
        // Half an hour later the shows are still kept up, and the movies are left alone.
        prefs.setLastExtraCatalogAttempt(0L)
        val again = r.refreshExtraCatalogs(force = false)
        assertTrue(again.ran && again.failed.isEmpty())
        prefs.setLastExtraCatalogAttempt(0L)
        assertFalse("done for the day", r.refreshExtraCatalogs(force = false).ran)
        assertEquals(1 to 2, asked to shows)
        r.refreshExtraCatalogs(force = true)
        assertEquals("Refresh always tries", 2, asked)
    }

    @Test fun tooManyChannelsSaysToTurnOnUsaOnly() = runBlocking {
        answers["get_live_streams"] = { Endless { """{"num":$it,"name":"C $it","stream_type":"live","stream_id":$it,"category_id":"1","tv_archive":0}""" }.buffer().asResponseBody(json) }
        val result = repository(CatalogConverterFactory(maxChannelsRead = 2_500, memoryLow = { false })).fetchLiveStreams()
        assertTrue("$result", result.keptCatalogMessage()!!.contains("Show USA Channels Only"))
    }

    /** What an ordinary list becomes hasn't changed: the same as Gson, field for field. */
    @Test fun anOrdinaryListReadsAsBefore() {
        val text = "[" + movie(1) + "," + movie(2) +
            """,{"num":"3","name":"Zoë \"3\" & Co","stream_type":true,"stream_id":"3","stream_icon":"http://x.test/a=b","rating":"","added":null,"category_id":12,"container_extension":"mp4","custom_sid":null,"extra":{"a":[1]}}]"""
        val type = object : TypeToken<List<VodStream>>() {}.type
        @Suppress("UNCHECKED_CAST")
        fun read(body: String) = CatalogConverterFactory().responseBodyConverter(type, emptyArray(), Retrofit.Builder().baseUrl("http://localhost/").build())!!
            .convert(body.toResponseBody(json)) as List<VodStream>?
        val list = read(text)!!
        assertEquals(Gson().fromJson<List<VodStream>>(text, type), list)
        assertSame("one copy of what repeats", list[0].categoryId, list[1].categoryId)
        assertEquals(emptyList<VodStream>(), read("[]"))
        assertNull(read("null"))
        for (bad in listOf("""{"user_info":{"auth":0}}""", "[" + movie(1), "<html>")) {
            val mine = runCatching { read(bad) }.exceptionOrNull()
            assertTrue("$bad: $mine", mine is Exception && mine !is CatalogTooBig)
        }
    }
}
