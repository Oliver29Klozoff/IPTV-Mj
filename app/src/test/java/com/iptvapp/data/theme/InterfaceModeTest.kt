package com.iptvapp.data.theme

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.profile.Profile
import com.iptvapp.data.profile.ProfileStore
import com.iptvapp.data.profile.ProfileSwitcher
import com.iptvapp.data.repository.XtreamRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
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

/** Classic or Cinematic: saved with the profile, and nothing else moves when it changes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class InterfaceModeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs = PreferencesManager(context)
    private val look = setOf("interface_mode", "app_base_theme", "accent_color", "accent_color_end")

    // Settings outlive each test in this process.
    private fun clean() = runBlocking { prefs.switchProfilePrefs(Profile.PRIMARY_ID, kids = false, removeNames = look) {} }
    @Before fun before() { clean() }
    @After fun after() { clean() }

    private suspend fun shown() = Triple(prefs.interfaceMode.first(), prefs.baseTheme.first(), prefs.accentColor.first())

    @Test
    fun `Classic until someone changes it, with the colours it always had`() = runBlocking {
        assertEquals(Triple(InterfaceMode.CLASSIC, AppBaseTheme.OLED_BLACK, "#06B6D4"), shown())
    }

    @Test
    fun `there and back again, every other setting is as it was`() = runBlocking {
        prefs.setBaseTheme(AppBaseTheme.MIDNIGHT_NAVY)
        prefs.setAccentGradient("#FF0000", "#00FF00")
        val before = prefs.allPrefs().asMap().filterKeys { it.name != "interface_mode" }
        prefs.setInterfaceMode(InterfaceMode.CINEMATIC)
        // A chosen theme and accent are used in Cinematic too.
        assertEquals(Triple(InterfaceMode.CINEMATIC, AppBaseTheme.MIDNIGHT_NAVY, "#FF0000"), shown())
        prefs.setInterfaceMode(InterfaceMode.CLASSIC)
        assertEquals(before, prefs.allPrefs().asMap().filterKeys { it.name != "interface_mode" })
        assertEquals(Triple(InterfaceMode.CLASSIC, AppBaseTheme.MIDNIGHT_NAVY, "#FF0000"), shown())
    }

    @Test
    fun `Cinematic's own colours show only when none were chosen, and leave with it`() = runBlocking {
        prefs.setInterfaceMode(InterfaceMode.CINEMATIC)
        assertEquals(Triple(InterfaceMode.CINEMATIC, AppBaseTheme.GRAPHITE, "#7CF0C6"), shown())
        prefs.setInterfaceMode(InterfaceMode.CLASSIC)
        assertEquals(Triple(InterfaceMode.CLASSIC, AppBaseTheme.OLED_BLACK, "#06B6D4"), shown())
    }

    @Test
    fun `each profile has its own`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        val client = OkHttpClient()
        val api = Retrofit.Builder().baseUrl("http://localhost/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build().create(XtreamApiService::class.java)
        val switcher = ProfileSwitcher(context, db, prefs, XtreamRepository(api, db, prefs, client))
        val sam = Profile(id = "sam_interface_test", name = "Sam")
        ProfileStore.save(prefs, sam)
        try {
            prefs.setInterfaceMode(InterfaceMode.CINEMATIC)
            assertTrue(switcher.switchTo(sam.id))
            assertEquals(InterfaceMode.CLASSIC, prefs.interfaceMode.first())
            assertTrue(switcher.switchTo(Profile.PRIMARY_ID))
            assertEquals(InterfaceMode.CINEMATIC, prefs.interfaceMode.first())
            prefs.setInterfaceMode(InterfaceMode.CLASSIC)
            assertTrue(switcher.switchTo(sam.id))
            assertEquals(InterfaceMode.CLASSIC, prefs.interfaceMode.first())
        } finally {
            switcher.switchTo(Profile.PRIMARY_ID)
            ProfileStore.remove(prefs, sam.id)
            db.close()
        }
    }

    @Test
    fun `a backup brings Cinematic back without turning its colours into a choice`() = runBlocking {
        prefs.setInterfaceMode(InterfaceMode.CINEMATIC)
        val saved = JSONObject().also { prefs.putLook(it) }
        // What an older MKTV reads: Classic's own.
        assertEquals("#06B6D4", saved.getString("accentColor"))
        assertEquals("oled_black", saved.getString("baseTheme"))
        clean()
        prefs.restoreLook(JSONObject(saved.toString()))
        assertEquals(Triple(InterfaceMode.CINEMATIC, AppBaseTheme.GRAPHITE, "#7CF0C6"), shown())
        prefs.setInterfaceMode(InterfaceMode.CLASSIC)
        assertEquals(Triple(InterfaceMode.CLASSIC, AppBaseTheme.OLED_BLACK, "#06B6D4"), shown())
    }

    @Test
    fun `backups from before Cinematic restore as they always did`() = runBlocking {
        prefs.restoreLook(JSONObject("""{"accentColor":"#112233","accentColorEnd":"#445566","baseTheme":"charcoal_dark","amoledBlack":false}"""))
        assertEquals(Triple(InterfaceMode.CLASSIC, AppBaseTheme.CHARCOAL_DARK, "#112233"), shown())
        assertEquals("#445566", prefs.accentColorEnd.first())
        prefs.restoreLook(JSONObject("""{"amoledBlack":true}"""))
        assertEquals(AppBaseTheme.OLED_BLACK, prefs.baseTheme.first())
    }
}
