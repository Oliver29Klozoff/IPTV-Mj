package com.iptvapp.util

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.CatalogConverterFactory
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.dataStore
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.data.roost.FakeRoost
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/** v8.84: what a refresh says while it runs, on a real database and a stand-in provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RefreshProgressTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val provider = FakeRoost(front = null, full = false)
    private lateinit var db: IptvDatabase
    private lateinit var repository: XtreamRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        val client = OkHttpClient.Builder().addInterceptor(CatalogConverterFactory.interceptor).build()
        val api = Retrofit.Builder().baseUrl("http://localhost/").client(client).addConverterFactory(CatalogConverterFactory())
            .addConverterFactory(GsonConverterFactory.create()).build().create(XtreamApiService::class.java)
        val prefs = PreferencesManager(context)
        runBlocking { context.dataStore.edit { it.clear() }; prefs.saveCredentials(provider.address, "someone", "secret") }
        repository = XtreamRepository(api, db, prefs, client)
    }

    @After fun tearDown() { provider.stop(); runBlocking { context.dataStore.edit { it.clear() } }; db.close() }

    @Test fun `the main provider counts what came in and what is saved`() = runBlocking {
        provider.live = (1..4_500).joinToString(",", "[", "]") { FakeRoost.channel(it, "Channel $it") }
        val progress = RefreshProgress()
        assertTrue(progress.showing({}) { repository.fetchLiveStreams(progress) } is Resource.Success)
        assertEquals(RefreshProgress.Step("Saving channels… 4,500 of 4,500", 100), progress.now)
        assertEquals(4_500, progress.count.read.value)
        assertEquals(4_500, db.channelDao().getCount())
        // A shorter list afterwards, from a download nobody is watching: what is gone goes, and the count isn't touched.
        provider.live = (1..10).joinToString(",", "[", "]") { FakeRoost.channel(it, "Channel $it") }
        assertTrue(repository.fetchLiveStreams() is Resource.Success)
        assertEquals(10, db.channelDao().getCount())
        assertEquals(4_500, progress.count.read.value)
    }

    @Test fun `the steps in words`() = runBlocking {
        val said = mutableListOf<RefreshProgress.Step>()
        val progress = RefreshProgress()
        val done = progress.showing({ said += it }) {
            suspend fun next() { repeat(5) { kotlinx.coroutines.yield() } }
            progress.downloading(); next()
            progress.count.read.value = 12_400; next()
            progress.saved(6_000, 24_000); next()
            progress.loading("movie groups"); next()
            "done"
        }
        assertEquals("done", done)
        assertEquals(
            listOf("Downloading channels…" to null, "Downloading channels… 12,400 so far" to null, "Saving channels… 6,000 of 24,000" to 25, "Loading movie groups…" to null),
            said.map { it.text to it.percent }.distinct(),
        )
    }
}
