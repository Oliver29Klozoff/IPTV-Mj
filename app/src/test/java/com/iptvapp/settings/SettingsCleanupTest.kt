package com.iptvapp.settings

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.R
import com.iptvapp.data.local.ExtraBuffering
import com.iptvapp.data.local.dataStore
import com.iptvapp.ui.settings.SettingsActivity
import com.iptvapp.ui.settings.SettingsSearch
import com.iptvapp.ui.settings.SettingsSupport
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

/** v8.59 Settings: the eight destinations, search, visibility, and nothing changing by just looking. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsCleanupTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun idle() = repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }

    private fun open(intent: Intent? = null): SettingsActivity {
        val c = if (intent == null) Robolectric.buildActivity(SettingsActivity::class.java)
        else Robolectric.buildActivity(SettingsActivity::class.java, intent)
        val a = c.setup().get()
        idle()
        return a
    }

    @Before @After fun clean() = com.iptvapp.testing.offMain {
        context.dataStore.edit { it.clear() }
        ExtraBuffering.sessionBoost = false
        // The screen is built from PrefsSnapshot, which follows DataStore a moment later. Opened
        // before it caught up, Settings would show, and be rebuilt for, the previous test's values.
        com.iptvapp.data.local.PrefsSnapshot.read(context) { it }
        kotlinx.coroutines.withTimeout(5_000) { com.iptvapp.data.local.PrefsSnapshot.awaitForTest { it.asMap().isEmpty() } }
    }

    // Settings reaches the sync and cast services, which need a (local, never contacted) Firebase app.
    @Before fun firebase() {
        if (com.google.firebase.FirebaseApp.getApps(context).isEmpty()) {
            com.google.firebase.FirebaseApp.initializeApp(context, com.google.firebase.FirebaseOptions.Builder()
                .setApplicationId("1:1:android:1").setProjectId("settings-test").setApiKey("test").build())
        }
    }

    // Every name Find in Settings answered to in v8.58. Each must still find something.
    private val legacyTerms = listOf(
        "EPG Refresh", "EPG Health / Fix TV Guide", "Auto Refresh Schedule", "Remind Me Lead Time", "Show Alerts",
        "EPG URL", "Default US Guide", "Stream Format", "Video Player", "Autoplay Next Episode",
        "Use the Most Reliable Copy", "Tunneled Playback", "Dolby Vision Fallback", "Audio Passthrough Fallback",
        "Preferred Audio Language", "Preferred Subtitle Language", "OpenSubtitles", "Subtitle Appearance",
        "Subtitle Size / Color / Outline", "Extra Buffering", "Switch to Backup Stream on Freeze",
        "Automatic Backup Feed", "Combine Duplicate Channels", "Smart Channels", "Automatic Backup",
        "Preferred Source", "Manage Smart Channels", "Timeshift", "Picture", "Sports mode", "Match frame rate",
        "Seek preview pictures", "Pictures on one-stream accounts", "Score overlay", "Favorite teams",
        "Game alerts", "Live scores", "Channel Tuning Engine", "Turbo Tune / Channel Change Speed",
        "Live Reconnect Speed", "Data Saver", "DNS over HTTPS", "Provider Speed Test", "Live Channel Preview",
        "Show USA Channels Only", "Show English Movies & Series Only", "Movie Channel Preferences",
        "Channels & Tabs", "Show Movies Tab", "Show Series Tab", "Show Watching Tab", "Show Providers Tab",
        "Personalize MKTV", "Customize Home", "Viewing Style", "Start Screen", "Hide Home Tab", "Switch Profile",
        "Add Profile", "Auto-Clear Continue Watching", "Refresh Channels, Movies or Series",
        "Hidden Channels", "Clear Favorite Channels", "Accent Color", "Base Theme", "OLED Pure Black", "Midnight Navy",
        "Charcoal Dark", "Force TV Mode", "High-Visibility / Senior Mode", "Accessibility", "Text Size / Large Print",
        "Banner Display Time", "High-Contrast Focus Outline", "Channel Numbers / Numbering (LCN)",
        "Tune by Number / Number Keys", "Auto-Number Favorites", "Mosaic", "Add Provider", "Share login (QR)",
        "Backup", "Restore", "Auto backup", "Manage Backups", "Auto-preview Movies", "Monthly Data Cap",
        "New Episode Notifications", "Cross-Device Sync", "Family Support", "Fix My MKTV", "Device Center",
        "Interactive Screensaver", "Start screensaver now", "Paired MKTV Devices", "Easy Transfer & Setup Profiles",
        "Setup Profiles", "Easy Mode", "Push to Cloud", "Pull from Cloud", "Pairing Code",
        "Join Watch Party", "Diagnostics", "Crash Reporting", "Send Debug Report", "Provider Health", "Data Usage",
        "Watch Stats", "LAN Export", "Receive a Cast", "Connect Trakt", "Sync Watched History from Trakt",
        "Check for Updates", "What's New / Changelog", "Quick Actions", "Sort Channels",
        "Android TV Home Integration", "Feature Tour",
    )

    @Test fun nineDestinationsInTabOrderAndEachTabOpensItsPanel() {
        val a = open()
        val tabs = listOf(R.id.headerPersonalize, R.id.headerPlayback, R.id.headerProviders, R.id.headerRoost, R.id.headerRecordings,
            R.id.headerDevices, R.id.headerBackup, R.id.headerHelpDiag, R.id.headerAdvanced)
        assertEquals(
            listOf("Personalization", "Playback & Performance", "Channels & Guide", "Roost", "Recordings", "Devices & Family",
                "Backup & Updates", "Help & Diagnostics", "Advanced"),
            tabs.map { a.findViewById<TextView>(it).text.toString() })
        val panels = listOf(R.id.sectionPersonalize, R.id.sectionPlayback, R.id.sectionProviders, R.id.sectionRoost, R.id.sectionDevices,
            R.id.sectionBackup, R.id.sectionHelpDiag, R.id.sectionAdvanced)
        val panelTabs = tabs - R.id.headerRecordings
        panelTabs.forEachIndexed { i, tab ->
            a.findViewById<View>(tab).performClick()
            idle()
            panels.forEachIndexed { j, p -> assertEquals("tab $i panel $j", i == j, a.findViewById<View>(p).visibility == View.VISIBLE) }
        }
        a.findViewById<View>(R.id.headerRecordings).performClick()
        assertEquals(com.iptvapp.ui.recordings.RecordingSchedulerActivity::class.java.name,
            shadowOf(a).nextStartedActivity.component?.className)
    }

    /** v8.71: Extra buffering's text once had no width, so it ran down for several screens. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) // Real letters, with real sizes.
    @Test fun everyTextInEverySectionHasRoom() {
        for (screen in listOf("w411dp-h891dp-port", "w891dp-h411dp-land", "w960dp-h540dp-land")) {
            org.robolectric.RuntimeEnvironment.setQualifiers(screen)
            val a = open()
            for (tab in listOf(R.id.headerPersonalize, R.id.headerPlayback, R.id.headerProviders, R.id.headerRoost, R.id.headerDevices,
                R.id.headerBackup, R.id.headerHelpDiag, R.id.headerAdvanced)) {
                a.findViewById<View>(tab).performClick()
                idle()
                val root = a.window.decorView
                root.measure(View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, root.width, root.height)
                val dp = a.resources.displayMetrics.density
                val squeezed = texts(root).filter { it.text.isNotBlank() && (it.width < 8 * dp || it.height > 200 * dp) }
                assertEquals("$screen, ${a.resources.getResourceEntryName(tab)}", emptyList<String>(), squeezed.map { "${it.text} (${(it.width / dp).toInt()} x ${(it.height / dp).toInt()} dp)" })
            }
            a.finish()
        }
    }

    private fun texts(v: View): List<TextView> = when {
        v.visibility != View.VISIBLE -> emptyList()
        v is TextView -> listOf(v)
        v is android.view.ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    @Test fun olderOpenSectionRequestsStillLand() {
        val playback = open(Intent(context, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_OPEN_PANEL, 1))
        assertEquals(View.VISIBLE, playback.findViewById<View>(R.id.sectionPlayback).visibility)
        val providers = open(Intent(context, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_OPEN_PANEL, 2))
        assertEquals(View.VISIBLE, providers.findViewById<View>(R.id.sectionProviders).visibility)
    }

    @Test fun controlsLiveInTheirNewHomes() {
        val a = open()
        val expect = mapOf(
            R.id.rowExtraBuffering to 1, R.id.rowTuningEngine to 1,
            R.id.switchCombineDuplicates to 2, R.id.rowSmartChannels to 2, R.id.rowSmartPreferred to 2,
            R.id.rowManageSmartChannels to 2, R.id.switchAutoBackupStream to 2, R.id.rowSmartBackup to 2,
            R.id.rowDeviceTransferGuide to 3, R.id.rowEasyTransfer to 3, R.id.rowSyncTv to 3, R.id.switchSyncEnabled to 3,
            R.id.rowFixMyMktv to 5, R.id.btnProviderHealth to 5, R.id.btnProviderWeather to 5, R.id.btnSendDebugReport to 5,
            R.id.rgFormat to 6, R.id.rgPlayer to 6, R.id.cbDohEnabled to 6, R.id.switchTunneledPlayback to 6,
            R.id.switchDv7Fallback to 6, R.id.switchAudioPassthroughFallback to 6, R.id.switchSeekPreviewOneStream to 6,
            R.id.btnLanExport to 6, R.id.switchSilentSelfUpdate to 6,
            R.id.btnConnectRoost to 7, R.id.cbRoostByGroup to 7, R.id.cbRoostHeadings to 7,
        )
        for ((id, panel) in expect) assertEquals(a.resources.getResourceEntryName(id), panel, a.panelIndexForTest(id))
        // Provider health and the weather map sit together.
        assertEquals(a.findViewById<View>(R.id.btnProviderHealth).parent, a.findViewById<View>(R.id.btnProviderWeather).parent)
    }

    @Test fun openingSettingsChangesNoSetting() = runBlocking {
        context.dataStore.edit {
            it[booleanPreferencesKey("extra_buffering_enabled")] = false
            it[booleanPreferencesKey("combine_duplicates")] = false
        }
        val before = context.dataStore.data.first().asMap()
        val a = open()
        for (tab in listOf(R.id.headerPlayback, R.id.headerProviders, R.id.headerHelpDiag, R.id.headerAdvanced)) {
            a.findViewById<View>(tab).performClick()
            idle()
        }
        assertEquals(before, context.dataStore.data.first().asMap())
        assertTrue("legacy Off shows as Off", a.findViewById<android.widget.RadioButton>(R.id.rbBufferOff).isChecked)
    }

    @Test fun choosingAutoSavesAutoOnly() = runBlocking {
        val a = open()
        a.findViewById<View>(R.id.rbBufferAuto).performClick()
        val key = androidx.datastore.preferences.core.stringPreferencesKey("extra_buffering_mode")
        // The save runs off the main thread: wait for it (bounded).
        var saved: String? = null
        for (i in 0 until 40) {
            idle()
            saved = context.dataStore.data.first()[key]
            if (saved != null) break
            Thread.sleep(50)
        }
        assertEquals(ExtraBuffering.AUTO, saved)
    }

    @Test fun searchKeepsEveryOldTermFindsEachPlaceOnceAndHasNoDeadLinks() {
        val a = open()
        val index = a.searchIndexForTest()
        assertEquals("one entry per destination (other names are aliases)", emptySet<Int>(), SettingsSearch.duplicateTargets(index))
        for (e in index) {
            assertNotNull("dead link: ${e.label}", a.findViewById<View>(e.targetId))
            e.headerId?.let { assertNotNull("dead header: ${e.label}", a.findViewById<View>(it)) }
        }
        for (term in legacyTerms) assertTrue("nothing for \"$term\"", a.searchForTest(term).isNotEmpty())
        // "Backup" finds several places, each once.
        val backup = a.searchForTest("backup")
        assertEquals(backup.map { it.targetId }.distinct(), backup.map { it.targetId })
        assertTrue(backup.any { it.targetId == R.id.switchAutoBackupStream })
        assertTrue(backup.any { it.targetId == R.id.btnBackupSettings })
    }

    @Test fun searchJumpsToTheVisibleControlOpeningItsTabAndParent() {
        val a = open()
        val doh = a.searchForTest("DNS over HTTPS").single()
        a.jumpForTest(doh)
        idle()
        assertEquals(6, a.currentPanelForTest)
        assertEquals(View.VISIBLE, a.findViewById<View>(R.id.sectionAdvanced).visibility)
        val language = a.searchForTest("Preferred Audio Language").single()
        a.jumpForTest(language)
        idle()
        assertEquals(1, a.currentPanelForTest)
        assertEquals("the disclosure opened", View.VISIBLE, a.findViewById<View>(R.id.bodyLanguage).visibility)
    }

    @Test fun hiddenControlsAreHiddenInSearchToo() {
        val a = open()
        // A phone (Robolectric's default screen) shows picture-in-picture and hides the TV-only sidebar row.
        assertTrue(a.searchForTest("Picture-in-Picture").any { it.targetId == R.id.switchPipEnabled })
        assertTrue(a.searchForTest("Customize Sidebar").isEmpty())
        // API 34: silent self-update is supported and findable.
        assertTrue(a.searchForTest("Silent Self-Update").isNotEmpty())
        assertFalse(SettingsSupport.silentSelfUpdate(30))
        assertFalse(SettingsSupport.pictureInPicture(34, largeScreen = true))
        assertTrue(SettingsSupport.pictureInPicture(34, largeScreen = false))
    }

    @Test fun smartChannelsSayTheyNeedCombinedDuplicates() = runBlocking {
        context.dataStore.edit { it[booleanPreferencesKey("combine_duplicates")] = false }
        val a = open()
        assertEquals(View.VISIBLE, a.findViewById<View>(R.id.tvGroupingNeedsCombine).visibility)
        a.findViewById<View>(R.id.switchCombineDuplicates).performClick()
        idle()
        assertEquals(View.GONE, a.findViewById<View>(R.id.tvGroupingNeedsCombine).visibility)
    }

    @Test fun oneEntryPointExplainsTheThreeWaysToMoveOrSync() {
        val a = open()
        a.findViewById<View>(R.id.rowDeviceTransferGuide).performClick()
        idle()
        val dialog = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        assertTrue(dialog.isShowing)
        assertEquals(3, dialog.listView.adapter.count)
        dialog.listView.performItemClick(null, 0, 0)
        idle()
        assertEquals(com.iptvapp.ui.setup.EasyTransferActivity::class.java.name, shadowOf(a).nextStartedActivity.component?.className)
    }

    @Test fun featureTourStartsFromSettings() {
        val a = open()
        a.findViewById<View>(R.id.btnFeatureTour).performClick()
        idle()
        val started = shadowOf(a).nextStartedActivity
        assertTrue(started.getBooleanExtra(com.iptvapp.ui.onboarding.FeatureTourDialog.EXTRA_START_TOUR, false))
        assertTrue(a.isFinishing)
    }
}
