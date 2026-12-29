package com.iptvapp.ui.login

import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.button.MaterialButton
import com.iptvapp.R
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.dataStore
import com.iptvapp.ui.settings.SettingsActivity
import com.iptvapp.util.CredentialParser
import com.iptvapp.util.LoginShareCode
import com.iptvapp.util.PhoneLoginServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** v8.72: "Set up with your phone" on a car box (phone layout, no camera), and Copy login to paste there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land")
class PhoneSetupEverywhereTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun idle() = repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }

    @Before @After fun clean() = com.iptvapp.testing.offMain { context.dataStore.edit { it.clear() } }

    // Settings reaches the sync and cast services, which need a (local, never contacted) Firebase app.
    @Before fun firebase() {
        if (com.google.firebase.FirebaseApp.getApps(context).isEmpty()) {
            com.google.firebase.FirebaseApp.initializeApp(context, com.google.firebase.FirebaseOptions.Builder()
                .setApplicationId("1:1:android:1").setProjectId("settings-test").setApiKey("test").build())
        }
    }

    private fun login(camera: Boolean): LoginActivity {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, camera)
        return Robolectric.buildActivity(LoginActivity::class.java).setup().get().also { idle() }
    }

    private fun LoginActivity.shown(id: Int) = findViewById<View>(id).isShown

    @Test fun aCarBoxWithoutACameraOffersPhoneSetupUpFront() {
        val a = login(camera = false)
        assertTrue(a.shown(R.id.btnLoginFromPhone))
        assertTrue(a.shown(R.id.btnEnterDetails))
        assertFalse(a.shown(R.id.btnScanQr))
        val text = a.findViewById<MaterialButton>(R.id.btnLoginFromPhone).text.toString()
        assertTrue(text, text.startsWith(context.getString(R.string.login_set_up_with_phone)) && !text.contains("remote"))
        a.findViewById<View>(R.id.btnOtherOptions).performClick()
        assertFalse("offered once", a.shown(R.id.btnPhoneSetupOption))
    }

    @Test fun aPhoneKeepsItUnderOtherOptions() {
        val a = login(camera = true)
        assertFalse(a.shown(R.id.btnLoginFromPhone))
        assertFalse(a.shown(R.id.btnPhoneSetupOption))
        assertTrue(a.shown(R.id.btnScanQr))
        a.findViewById<View>(R.id.btnOtherOptions).performClick()
        assertTrue(a.shown(R.id.btnPhoneSetupOption))
    }

    @Test fun aLoginCopiedFromSharePastesOnThePage() {
        com.iptvapp.testing.offMain { PreferencesManager(context).saveCredentials("http://provider.test:8080", "jan", "p+/=ä s") }
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        idle()
        a.findViewById<View>(R.id.btnShareLogin).performClick()
        idle()
        val copy = (ShadowDialog.getLatestDialog() as AlertDialog).findViewById<MaterialButton>(R.id.btnCopyLogin)
        assertNotNull(copy)
        copy!!.performClick()
        val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!
        assertTrue(clip.description.extras.getBoolean("android.content.extra.IS_SENSITIVE"))

        val server = PhoneLoginServer(isTv = false, decodeShare = { raw ->
            LoginShareCode.decode(raw)?.let { CredentialParser.ShareLogin(it.serverUrl, it.username, it.password) }
        })
        val pasted = java.net.URLEncoder.encode(clip.getItemAt(0).text.toString(), "UTF-8")
        val json = org.json.JSONObject(String(server.respond("POST", server.path, "a=parse&js=1&t=$pasted").body, Charsets.UTF_8))
        assertTrue(json.getBoolean("found"))
        assertEquals("http://provider.test:8080", json.getString("server"))
        assertEquals("jan", json.getString("username"))
        assertEquals("p+/=ä s", json.getString("password"))
        assertEquals(0, json.getJSONArray("missing").length())
        assertFalse(json.getString("message"), json.getString("message").contains("TV"))
    }

    @Test fun thePageForACarBoxDoesNotTalkAboutATv() {
        fun page(isTv: Boolean) = PhoneLoginServer(isTv = isTv).let { String(it.respond("GET", it.path, null).body, Charsets.UTF_8) }
        val box = page(false)
        assertFalse(box.contains("your TV") || box.contains("Send to TV") || box.contains("__"))
        assertTrue(box.contains("Send login") && box.contains("your other device") && box.contains("Copy login"))
        val tv = page(true)
        assertTrue(tv.contains("Send to TV") && tv.contains("Set up MKTV on your TV"))
        assertFalse(tv.contains("__"))
    }
}
