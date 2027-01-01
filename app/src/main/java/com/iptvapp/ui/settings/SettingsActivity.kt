package com.iptvapp.ui.settings
import com.iptvapp.data.repository.keptCatalogMessage
import com.iptvapp.data.repository.wasSuperseded
import com.iptvapp.BuildConfig
import com.iptvapp.util.Resource

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.view.doOnPreDraw
import androidx.activity.result.contract.ActivityResultContracts
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.doOnNextLayout
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.iptvapp.AppConstants
import com.iptvapp.IptvApplication
import com.iptvapp.util.LogSanitizer
import com.iptvapp.util.DebugInfoCollector
import com.iptvapp.util.LanExportServer
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import android.graphics.Bitmap
import com.iptvapp.util.isForceTvModeEnabled
import com.iptvapp.util.isLargeScreenDevice
import com.iptvapp.util.setForceTvModeEnabled
import com.iptvapp.util.versionCodeCompat
import com.iptvapp.R
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.databinding.ActivitySettingsBinding
import com.iptvapp.ui.onboarding.FeatureTourDialog
import com.iptvapp.worker.AutoBackupWorker
import com.iptvapp.worker.EpgRefreshWorker
import com.iptvapp.worker.NewEpisodeCheckWorker
import androidx.work.Constraints
import androidx.work.NetworkType
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import androidx.room.withTransaction
import java.io.File
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@AndroidEntryPoint
class SettingsActivity : com.iptvapp.ui.MktvActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var workManager: WorkManager
    private var currentEpgWorkId: UUID? = null
    private var isLoadingSettings = false
    private var currentPanelIndex = 0

    // The eight panels, in tab order but for Roost, whose tab follows Channels & Guide (Recordings, before
    // Devices & Family, opens its own screen). Indexes 0–4 are unchanged since v8.58 (EXTRA_OPEN_PANEL callers).
    private val panelViews get() = listOf(
        binding.sectionPersonalize, binding.sectionPlayback, binding.sectionProviders,
        binding.sectionDevices, binding.sectionBackup, binding.sectionHelpDiag, binding.sectionAdvanced,
        binding.sectionRoost
    )
    private val navButtonViews get() = listOf(
        binding.headerPersonalize, binding.headerPlayback, binding.headerProviders,
        binding.headerDevices, binding.headerBackup, binding.headerHelpDiag, binding.headerAdvanced,
        binding.headerRoost
    )

    // Explains what each control in the currently-open section actually does, in tab order
    // (panelViews). Many of these are meaningful but not self-explanatory.
    private val sectionHelp = listOf(
        // 0: Personalization
        "Personalize MKTV: viewing styles and Home's rows, theme, accent and card size with a live "
            + "preview, channel numbers, and accessibility. Open the studio, or jump straight to one of "
            + "its tabs. Switch profile changes who's watching.\n\n"
            + "Easy Mode and High-Visibility (Senior) Mode are different things and can be used "
            + "together:\n"
            + "• Easy Mode replaces the home screen with six big buttons (Live TV, Movies, Series, "
            + "Favorites, Continue Watching, Get Help) and hides advanced player buttons. Turn it off "
            + "for Full MKTV; nothing is lost either way.\n"
            + "• High-Visibility Mode keeps every screen of Full MKTV and makes it easier to see: "
            + "bigger text and cards, longer on-screen controls, a bold focus outline.\n\n"
            + "Show USA Channels Only / English Movies & Series Only: filters by your provider's own "
            + "country and language tags, so it may not work for every provider.\n\n"
            + "Groups in Provider Order: keeps the groups of Live, Movies and Providers in the order your "
            + "provider sends them instead of A to Z. With a Roost server, each of its providers gets a "
            + "heading, in the order of Roost's Providers page. Turn on provider names in Roost to see "
            + "them here instead of Provider 1, Provider 2. After a change in Roost, refresh.\n\n"
            + "Show Movies/Series/Watching Tab: hides tabs you don't use; the content isn't deleted.\n\n"
            + "Auto-Clear Continue Watching: removes an in-progress title untouched for the chosen "
            + "number of days. It comes back if you resume it. Off by default.\n\n"
            + "Force TV Mode: the TV interface and D-pad navigation on a device not detected as a TV "
            + "(car box, unusual screen). Restarts the app.\n\n"
            + "Quick actions: Android TV Home integration and the Feature Tour, which goes back to the "
            + "home screen and walks you through its tabs and buttons.",
        // 1: Playback & Performance
        "Performance: the Channel Tuning Engine sets how fast channels change and how a dropped "
            + "channel reconnects (Standard, Turbo, Low bandwidth).\n\n"
            + "Extra buffering: Auto, On or Off. On always builds a bigger buffer (slower start, fewer "
            + "stalls). Off never does. Auto uses the bigger buffer only after channels keep stalling, "
            + "for the rest of that session; your choice itself never changes. MKTV also eases off "
            + "extras such as previews when the device is struggling (Adaptive Performance).\n\n"
            + "Data Saver: caps video near 480p for slow connections, on channels offered in more "
            + "than one quality.\n\n"
            + "Autoplay Next Episode: a 10-second Up Next prompt between episodes. On by default.\n\n"
            + "Audio & subtitles: preferred languages (only when the provider tags its tracks), "
            + "OpenSubtitles, and subtitle size, position and colours.\n\n"
            + "Timeshift, Picture, Sports mode and Match frame rate: pause and rewind live TV, picture "
            + "profiles, a low-latency buffer for games, and switching the TV to the video's own "
            + "frame rate.\n\n"
            + "Allow Picture-in-Picture (phones): keeps live TV in a small window when you leave the app.\n\n"
            + "Live preview on press-and-hold and movie auto-preview: small muted previews. Each uses a "
            + "real provider connection, so they only start when your account has a stream to spare.\n\n"
            + "Stream format, external players, DNS over HTTPS and the hardware fallbacks are in Advanced.",
        // 2: Channels & Guide
        "Providers & sources: add, edit or switch between provider logins.\n\n"
            + "Guide (EPG): refresh now, an automatic schedule, Fix TV Guide, reminders and show "
            + "alerts, and your own guide link.\n\n"
            + "Catalog: re-download live channels, movies or series now; bring back hidden channels.\n\n"
            + "Move favorites: finds your favorite channels on another provider, such as a Roost server, "
            + "and moves them there with their folders and order. You check any it isn't sure about, and "
            + "can undo it before leaving the screen.\n\n"
            + "Duplicate channels & backup streams:\n"
            + "• Combine duplicate channels shows one row per channel in a category.\n"
            + "• Smart Channels group copies that share a guide identity. They need Combine duplicate "
            + "channels on; choosing Smart Channels turns it on.\n"
            + "• Preferred source: your pick stays ahead of a copy that only advertises a higher "
            + "resolution. Manage Smart Channels reviews matches and pins sources.\n"
            + "• Freeze recovery (any live channel) switches to the best other copy when one keeps "
            + "failing. Verified-group backup does the same only inside verified Smart Channels groups, "
            + "and never moves a pinned source until you allow it.\n"
            + "These switch the stream you're watching. Recording copies are in Recordings; backups of "
            + "your settings are in Backup & Updates.",
        // 3: Devices & Family
        "Family Support: someone you trust checks MKTV and asks to fix things. Nothing happens "
            + "unless you say yes.\n\n"
            + "Move & sync between devices (\"Which one do I need?\" explains them):\n"
            + "• Easy Transfer copies once, from this device to another, or applies a Setup Profile. "
            + "You choose what goes; your provider login never does.\n"
            + "• Sync with a TV over Wi-Fi pushes this device's favorites and settings to a paired TV, "
            + "or pulls the TV's favorites here.\n"
            + "• Cloud sync keeps favorites and watch history in step every day across devices that "
            + "use the same pairing code. Push and Pull send now, in one direction.\n\n"
            + "Paired MKTV devices: TVs and phones on your home network that pass what's playing to "
            + "each other.\n\n"
            + "Trakt: tracks the movies and episodes you watch full screen on trakt.tv.",
        // 4: Backup & Updates
        "Back up / Restore: your provider login, favorites and settings in a file you pick "
            + "(Downloads, Drive, USB). Nothing is uploaded automatically.\n\n"
            + "Auto backup (weekly): the same, once a week, to the same place.\n\n"
            + "Clear favorite channels: your primary provider only. Asks twice; can't be undone.\n\n"
            + "Check for updates and What's new. Silent self-update is in Advanced.",
        // 5: Help & Diagnostics
        "Fix My MKTV: checks the internet, your TV service, channels, guide, playback and storage, "
            + "and fixes what it safely can.\n\n"
            + "Provider health: the report lists each provider's recent starts, failures and stalls; "
            + "the weather map shows the same at a glance, channel by channel.\n\n"
            + "Automatic crash reporting and anonymous stream health sharing (off by default): no "
            + "account info is ever included.\n\n"
            + "Send debug report: device info and recent playback errors, without your login.\n\n"
            + "Provider speed test, Watch stats and Data usage.",
        // 6: Advanced
        "Controls most people never need. Each keeps the value you set.\n\n"
            + "Stream format (TS/M3U8): how live channels are requested. Video player: the built-in "
            + "player, VLC, MX Player, or ask each time.\n\n"
            + "DNS over HTTPS: encrypts DNS lookups so an ISP can't throttle by streaming domain.\n\n"
            + "Tunneled playback: hardware audio/video sync; smoother on some devices, glitchy on "
            + "others. Dolby Vision fallback: plays the HDR10/SDR picture under Dolby Vision on every "
            + "screen. Audio passthrough fallback: stereo for boxes that go silent on Dolby/DTS. All "
            + "off by default.\n\n"
            + "Pictures on one-stream accounts (experimental): seek pictures over a brief second "
            + "connection; some providers drop the movie for it.\n\n"
            + "LAN export: download MKTV data to another device on your network by QR code.\n\n"
            + "Silent self-update (Android 12+): skips the install confirmation when Android allows "
            + "it. Off by default, since it bypasses a normal Android prompt.",
        // 7: Roost
        "Roost is a program on a computer in your home that joins all your providers into one.\n\n"
            + "Connect to Roost: its address at home, one for away if you have it, and your username and "
            + "password from Roost. MKTV uses whichever address works where you are.\n\n"
            + "Share Roost with another device: a code with both addresses and your login. There, open Connect to "
            + "Roost and scan it, or choose Use your phone on a TV or car box.\n\n"
            + "Now shows which address is in use and how many streams your login has open. What your Roost can "
            + "do lists what works with your Roost and what needs a newer one.\n\n"
            + "Check connection tries the addresses you saved. Refresh gets Roost's channels again, and its "
            + "movie and series groups while they load one group at a time.\n\n"
            + "One group at a time: Roost can list over a million titles. On, a group's titles load when you "
            + "open it, and search asks Roost for the rest if it's new enough. Off, everything is "
            + "downloaded.\n\n"
            + "Movie Channels from Roost: when Roost isn't your main provider, Movie Channels can still play "
            + "from its whole library. Turn it off to go back to your main provider.\n\n"
            + "Headings: turn on provider names in Roost to see them here instead of Provider 1, Provider 2. "
            + "After a change in Roost, refresh.\n\n"
            + "Move favorites: moves your favorite channels to Roost with their folders and order. You can "
            + "undo it before leaving the screen."
    )

    // ─── Search ─────────────────────────────────────────────────────────────
    // Hand-mapped rather than parsed from the layout. Each entry: the name shown, the disclosure
    // row to open first if the setting sits inside one (null otherwise), the view to scroll to and
    // highlight, and older or other names that find it too (v8.59 kept every pre-cleanup search
    // term as an alias). The tab is the one whose panel holds the target (panelOf), so moving a
    // group needs no change here. Results show each place once (SettingsSearch.matches).
    private val settingSearchIndex: List<SettingsSearch.Entry> by lazy {
        fun e(label: String, target: Int, vararg aliases: String, header: Int? = null) =
            SettingsSearch.Entry(label, header, target, aliases.toList())
        listOf(
            // Personalization
            e("Personalize MKTV", R.id.cardPersonalizeStudio, "Customize Home", "Viewing Style", "Start Screen", "Hide Home Tab"),
            e("Switch Profile", R.id.btnSettingsSwitchProfile, "Add Profile"),
            e("Easy Mode (simple home, big buttons)", R.id.rowEasyMode),
            e("Show USA Channels Only", R.id.cbUsaOnlyChannels, "Channels & Tabs"),
            e("Show English Movies & Series Only", R.id.cbEnglishOnlyMovies),
            e("Groups in provider order", R.id.cbProviderGroupOrder, "Group Order", "Provider headings", "Roost", "Sort groups by provider", "Category order"),
            e("Movie Channel Preferences", R.id.btnMovieChannelPrefs),
            e("Show Movies Tab", R.id.cbShowMovies),
            e("Show Series Tab", R.id.cbShowSeries),
            e("Show Watching Tab", R.id.cbShowWatching),
            e("Show Providers Tab", R.id.cbShowProviders),
            e("Customize Sidebar Sections", R.id.rowCustomizeSidebar),
            e("Auto-Clear Continue Watching", R.id.rowAutoClearContinueWatching),
            e("Interactive Screensaver (screen saver, dashboard, clock, weather)", R.id.rowScreensaver),
            e("Start screensaver now", R.id.rowScreensaverStart),
            e("Accent Color", R.id.accentColorRow),
            e("Base Theme", R.id.baseThemeRow, "OLED Pure Black", "Midnight Navy", "Charcoal Dark"),
            e("Force TV Mode", R.id.switchForceTvMode),
            e("High-Visibility / Senior Mode", R.id.switchSeniorMode, "Accessibility"),
            e("Text Size / Large Print", R.id.rgTextSize),
            e("Banner Display Time", R.id.rgBannerTime),
            e("High-Contrast Focus Outline", R.id.switchHighContrastFocus),
            e("Channel Numbers / Numbering (LCN)", R.id.rowLcnMode),
            e("Tune by Number / Number Keys", R.id.switchDirectNumberTuning),
            e("Auto-Number Favorites", R.id.btnAutoNumberFavorites),
            e("Mosaic", R.id.btnOpenMosaic, "Multi-view"),
            e("Android TV Home Integration", R.id.btnTvHomeIntegration, "Quick Actions"),
            // Channel order lives in Personalize MKTV → Remote & Navigation.
            e("Sort Channels", R.id.btnJumpRemote),
            e("Feature Tour", R.id.btnFeatureTour),
            // Playback & Performance
            e("Channel Tuning Engine", R.id.rowTuningEngine, "Turbo Tune / Channel Change Speed", "Live Reconnect Speed"),
            e("Extra Buffering (Auto / On / Off)", R.id.rowExtraBuffering, "Extra Buffering", "Buffer"),
            e("Data Saver", R.id.switchDataSaver),
            e("Autoplay Next Episode", R.id.switchAutoplayNextEpisode),
            e("Preferred Audio Language", R.id.spinnerAudioLanguage, header = R.id.hdrLanguage),
            e("Preferred Subtitle Language", R.id.spinnerSubtitleLanguage, header = R.id.hdrLanguage),
            e("OpenSubtitles", R.id.rowOpenSubtitles, header = R.id.hdrLanguage),
            e("Subtitle Appearance", R.id.rowSubtitleAppearance, "Subtitle Size / Color / Outline", header = R.id.hdrLanguage),
            e("Timeshift", R.id.rowTimeshift, "Pause live TV"),
            e("Picture", R.id.rowPictureMode, "Picture mode"),
            e("Sports mode", R.id.rowSportsMode),
            e("Match frame rate", R.id.rowFrameRateMatch),
            e("Seek preview pictures", R.id.switchSeekPreview),
            e("Score overlay", R.id.switchSportsScore),
            e("Favorite teams", R.id.rowFavoriteTeams),
            e("Game alerts", R.id.switchGameAlerts),
            e("Live scores", R.id.switchLiveScores),
            e("Picture-in-Picture", R.id.switchPipEnabled),
            e("Live Channel Preview", R.id.switchLiveChannelPreview),
            e("Auto-preview Movies", R.id.switchVodAutoPreview),
            e("Monthly Data Cap", R.id.btnBandwidthBudget),
            e("New Episode Notifications", R.id.switchNewEpisodeNotifications),
            // Channels & Guide
            e("Add Provider", R.id.btnAddServer),
            e("Connect to Roost", R.id.btnConnectRoost, "Home server", "Away address", "Outside address"),
            e("Share login (QR)", R.id.btnShareLogin),
            e("EPG Refresh", R.id.btnRefreshEpg, "Refresh guide"),
            e("EPG Health / Fix TV Guide", R.id.rowEpgHealth),
            e("Auto Refresh Schedule", R.id.rgAutoEpgRefresh),
            e("Remind Me Lead Time", R.id.rowReminderLeadTime),
            e("Show Alerts", R.id.rowShowAlerts),
            e("EPG URL", R.id.hdrEpgUrl, header = R.id.hdrEpgUrl),
            e("Default US Guide", R.id.cbUseDefaultUsEpg, header = R.id.hdrEpgUrl),
            e("Refresh Channels, Movies or Series", R.id.btnRefreshChannels),
            e("Hidden Channels", R.id.rowHiddenChannels),
            e("Move Favorites to Another Provider", R.id.rowMoveFavorites, "Copy favorites", "Roost favorites"),
            e("Combine Duplicate Channels", R.id.switchCombineDuplicates),
            e("Smart Channels", R.id.rowSmartChannels),
            e("Preferred Source", R.id.rowSmartPreferred),
            e("Manage Smart Channels", R.id.rowManageSmartChannels),
            e("Freeze recovery: switch to a backup copy", R.id.switchAutoBackupStream,
                "Use the Most Reliable Copy", "Switch to Backup Stream on Freeze", "Automatic Backup Feed", "Backup stream"),
            e("Verified-group backup (Smart Channels)", R.id.rowSmartBackup, "Automatic Backup"),
            // Roost
            e("Load Roost movies and series one group at a time", R.id.cbRoostByGroup, "Whole library"),
            e("Movie Channels from Roost", R.id.cbRoostMovieChannels, "Roost Movie Channels", "Roost library"),
            e("Headings for Roost's providers", R.id.cbRoostHeadings),
            e("Share Roost with another device", R.id.rowRoostShare, "Roost QR code", "Copy Roost login", "Set up Roost on another device"),
            e("Check Roost connection", R.id.btnRoostCheck),
            e("What your Roost can do", R.id.rowRoostFeatures, "Roost status", "Roost version", "Roost features", "Streams in use"),
            e("Refresh Roost channels and groups", R.id.btnRoostRefresh),
            e("Move Favorites to Roost", R.id.rowRoostMoveFavorites),
            // Devices & Family
            e("Family Support (get help / help someone)", R.id.rowFamilySupport, "Device Center (trusted devices, health, help requests)"),
            e("Move & sync between devices (which one do I need?)", R.id.rowDeviceTransferGuide, "Transfer"),
            e("Paired MKTV Devices (Send to TV / phone)", R.id.rowPairedDevices),
            e("Easy Transfer & Setup Profiles (copy to a new device, undo an import)", R.id.rowEasyTransfer,
                "Setup Profiles (Simple TV, Movie Lover, Sports Fan)"),
            e("Sync with a TV over Wi-Fi", R.id.rowSyncTv, "Sync with TV (Wi-Fi)", "Wi-Fi sync"),
            e("Receive a Cast", R.id.btnReceiveCast),
            e("Let my phone pair with this device (car box, tablet)", R.id.rowCarBoxPairing),
            e("Cross-Device Sync", R.id.switchSyncEnabled, "Cloud sync", "Auto sync to cloud"),
            e("Push to Cloud", R.id.btnSyncUp),
            e("Pull from Cloud", R.id.btnSyncDown),
            e("Pairing Code", R.id.etPairingCode),
            e("Join Watch Party", R.id.btnJoinWatchParty),
            // tvTraktStatus rather than the Trakt buttons: which of those is visible depends on
            // whether Trakt is connected, and a hidden view has no position to scroll to.
            e("Connect Trakt", R.id.tvTraktStatus, "Sync Watched History from Trakt"),
            // Backup & Updates
            e("Backup", R.id.btnBackupSettings),
            e("Restore", R.id.btnRestoreSettings),
            e("Auto backup", R.id.switchAutoBackup),
            e("Manage Backups", R.id.btnManageBackups),
            e("Clear Favorite Channels", R.id.btnClearFavoriteChannels),
            e("Check for Updates", R.id.btnCheckUpdate),
            e("What's New / Changelog", R.id.btnWhatsNew),
            // Help & Diagnostics
            e("Fix My MKTV (check and repair problems)", R.id.rowFixMyMktv),
            e("Provider Health report", R.id.btnProviderHealth, "Provider Health"),
            e("Provider health weather map", R.id.btnProviderWeather, "Weather map"),
            e("Crash Reporting", R.id.switchCrashReporting, "Diagnostics"),
            e("Share anonymous stream health data", R.id.switchCommunityHealthSharing),
            e("Send Debug Report", R.id.btnSendDebugReport),
            e("Provider Speed Test", R.id.btnSpeedTest),
            e("Watch Stats", R.id.btnWatchStats),
            e("Data Usage", R.id.btnDataUsage),
            // Advanced
            e("Stream Format", R.id.rgFormat, "TS", "M3U8"),
            e("Video Player", R.id.rgPlayer, "External player", "VLC", "MX Player"),
            e("DNS over HTTPS", R.id.cbDohEnabled, "DoH"),
            e("Tunneled Playback", R.id.switchTunneledPlayback),
            e("Dolby Vision Fallback", R.id.switchDv7Fallback),
            e("Audio Passthrough Fallback", R.id.switchAudioPassthroughFallback),
            e("Pictures on one-stream accounts (experimental)", R.id.switchSeekPreviewOneStream),
            e("LAN Export", R.id.btnLanExport),
            e("Silent Self-Update", R.id.switchSilentSelfUpdate),
        )
    }

    /** Views a search target may sit inside while GONE: the jump opens them (disclosure bodies) or they hide only while empty. */
    private val searchHiddenOk: Set<Int> get() = setOf(R.id.bodyEpgUrl, R.id.bodyLanguage, R.id.tvTraktStatus)

    /**
     * True when [targetId] is on screen on this device once its tab is open: no hidden row or
     * group above it (unsupported controls are hidden, so search hides them the same way).
     */
    private fun isSearchable(targetId: Int): Boolean {
        val panels = panelViews
        var v: View? = findViewById(targetId) ?: return false
        while (v != null && v !in panels) {
            if (v.visibility == View.GONE && v.id !in searchHiddenOk) return false
            v = v.parent as? View
        }
        return v != null
    }

    /** The tab name a result lives under, shown after it so moved settings are easy to find. */
    private fun sectionNameOf(targetId: Int): String =
        findViewById<View>(targetId)?.let { navButtonViews.getOrNull(panelOf(it))?.text?.toString() }.orEmpty()

    private fun showSettingsSearchDialog() {
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
        }
        val input = android.widget.EditText(this).apply {
            hint = "Search settings…"
            setPadding(32, 16, 32, 16)
        }
        val resultsList = android.widget.ListView(this)
        container.addView(input)
        container.addView(resultsList, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT, (400 * resources.displayMetrics.density).toInt()
        ))

        val dialog = AlertDialog.Builder(this)
            .setTitle("Find in Settings")
            .setView(container)
            .setNegativeButton("Cancel", null)
            .create()

        var currentMatches: List<SettingsSearch.Entry> = emptyList()
        fun renderMatches(query: String) {
            // One result per place, never a control this device hides (TV-only rows on a phone,
            // car box pairing on a TV, unsupported controls).
            currentMatches = SettingsSearch.matches(settingSearchIndex, query, ::isSearchable)
            resultsList.adapter = android.widget.ArrayAdapter(
                this, android.R.layout.simple_list_item_1,
                currentMatches.map { m -> sectionNameOf(m.targetId).let { if (it.isEmpty()) m.label else "${m.label}  ·  $it" } }
            )
        }
        resultsList.setOnItemClickListener { _, _, position, _ ->
            val match = currentMatches.getOrNull(position) ?: return@setOnItemClickListener
            dialog.dismiss()
            jumpToSettingSearchResult(match)
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { renderMatches(s?.toString().orEmpty()) }
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
        })
        dialog.show()
    }

    /** The tab whose panel holds [view] (the first one when it is in none). */
    private fun panelOf(view: View): Int {
        val panels = panelViews
        var v: View? = view
        while (v != null) {
            val i = panels.indexOf(v)
            if (i >= 0) return i
            v = v.parent as? View
        }
        return 0
    }

    private fun jumpToSettingSearchResult(match: SettingsSearch.Entry) {
        // Same path as tapping the tab, so the active tab's accent styling stays consistent.
        val found = findViewById<View>(match.targetId) ?: return
        val index = panelOf(found)
        navButtonViews.getOrNull(index)?.performClick()
        val panel = panelViews.getOrNull(index) as? android.widget.ScrollView ?: return
        // The two disclosure rows are the only things left that can hide a setting.
        if (match.headerId != null) {
            val bodyId = when (match.headerId) {
                R.id.hdrEpgUrl -> R.id.bodyEpgUrl
                R.id.hdrLanguage -> R.id.bodyLanguage
                else -> null
            }
            val body = bodyId?.let { findViewById<View>(it) }
            if (body != null && body.visibility == View.GONE) findViewById<View>(match.headerId)?.performClick()
        }
        // A toggle isn't a focus / touch target of its own any more — its row is.
        val target = (found.parent as? View)?.takeIf { it.tag == TAG_TOGGLE_ROW } ?: found
        // Scroll once the layout pass that the tab switch / disclosure above just queued has run,
        // by the target's position within the whole panel. (target.top alone is relative to its
        // own parent, which in these nested groups is nowhere near the panel's scroll offset —
        // the old jump scrolled to roughly the top of the panel whatever the target was.)
        panel.doOnNextLayout {
            val rect = android.graphics.Rect()
            target.getDrawingRect(rect)
            panel.offsetDescendantRectToMyCoords(target, rect)
            panel.smoothScrollTo(0, (rect.top - (16 * resources.displayMetrics.density).toInt()).coerceAtLeast(0))
            // With a remote, land focus on it too, so OK acts on the setting straight away.
            if (!panel.isInTouchMode) (if (target.isFocusable) target else firstFocusableIn(target))?.requestFocus()
            val original = target.background
            val accent = accentColorInt()
            target.setBackgroundColor(Color.argb(46, Color.red(accent), Color.green(accent), Color.blue(accent)))
            target.postDelayed({ target.background = original }, 900)
        }
        panel.requestLayout()
    }

    // Tests: the real search index, search and jump, and the open tab.
    internal fun searchIndexForTest(): List<SettingsSearch.Entry> = settingSearchIndex
    internal fun searchForTest(query: String): List<SettingsSearch.Entry> = SettingsSearch.matches(settingSearchIndex, query, ::isSearchable)
    internal fun jumpForTest(entry: SettingsSearch.Entry) = jumpToSettingSearchResult(entry)
    internal val currentPanelForTest: Int get() = currentPanelIndex
    internal fun panelIndexForTest(targetId: Int): Int = findViewById<View>(targetId)?.let { panelOf(it) } ?: -1

    private fun showSettingsHelp() {
        val idx = currentPanelIndex.coerceIn(sectionHelp.indices)
        val sectionName = navButtonViews.getOrNull(idx)?.text?.toString() ?: "Settings"
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("$sectionName — What do these do?")
            .setMessage(sectionHelp[idx])
            .setPositiveButton("Got it", null)
            .show()
    }

    @Inject lateinit var prefs: PreferencesManager
    @Inject lateinit var db: IptvDatabase
    @Inject lateinit var repository: com.iptvapp.data.repository.XtreamRepository
    @Inject lateinit var smartChannels: com.iptvapp.data.smart.SmartChannelStore
    @Inject lateinit var syncManager: com.iptvapp.sync.SyncManager
    @Inject lateinit var watchPartyManager: com.iptvapp.sync.WatchPartyManager
    @Inject lateinit var castRelay: com.iptvapp.sync.CastRelayManager
    private var castListenerRegistration: com.google.firebase.firestore.ListenerRegistration? = null
    @Inject lateinit var traktManager: com.iptvapp.trakt.TraktManager
    private var traktAuthJob: kotlinx.coroutines.Job? = null

    // The backup file contains the account's plaintext username/password. Rather than
    // auto-writing it to a fixed public location any app with storage/media permissions
    // could read, the user explicitly picks the destination/source via the system file
    // picker — still fully portable (Downloads, Drive, USB, wherever they choose), just not
    // silently exposed to every other app on the device by default.
    private val createBackupLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) lifecycleScope.launch { writeBackupToUri(uri) }
    }
    private val openBackupLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lifecycleScope.launch { restoreBackupFromUri(uri) }
    }
    // "Add Source > M3U Playlist > Choose file" — same OpenDocument/read-as-text pattern
    // LoginActivity's m3uFileLauncher uses for the separate replace-primary M3U import.
    // pendingM3uSourceNickname carries the nickname collected before the picker launched, since
    // the launcher callback has no way to receive extra arguments.
    private var pendingM3uSourceNickname: String = ""
    private val m3uSourceFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val text = try {
                    contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                } catch (e: Exception) { null }
                if (text.isNullOrBlank()) {
                    Toast.makeText(this@SettingsActivity, "Couldn't read that file", Toast.LENGTH_SHORT).show()
                } else {
                    importM3uSource(pendingM3uSourceNickname, sourceUrl = null, content = text)
                }
            }
        }
    }
    // Requested when the New Episode Notifications switch is turned on (Android 13+ requires
    // this at request time, not just declared in the manifest) — same
    // ActivityResultContracts.RequestPermission() shape HomeActivity's notifPermLauncher already
    // uses for EPG reminders, just scoped to this one toggle instead of fired unconditionally on
    // every launch.
    private val newEpisodeNotifPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}


    // #06B6D4 (cyan) leads the list because it's the default accent since v6.77 — before this it
    // wasn't a swatch at all, so anyone who tried another color could only get back to the
    // default through the custom hue picker. #F5A524 (amber) is the Studio Rack Settings
    // design's own highlight (v6.80), one tap away for anyone who wants that exact look.
    private val accentPalette = listOf(
        "#06B6D4", "#F5A524", "#008CFF", "#FF3B30", "#34C759", "#AF52DE", "#FF9500", "#FF2D55", "#5AC8FA"
    )
    // Spoken names for the swatches (TalkBack), instead of reading out hex codes.
    private val accentSwatchNames = mapOf(
        "#06B6D4" to "cyan", "#F5A524" to "amber", "#008CFF" to "blue", "#FF3B30" to "red",
        "#34C759" to "green", "#AF52DE" to "purple", "#FF9500" to "orange", "#FF2D55" to "pink",
        "#5AC8FA" to "light blue"
    )
    // Named two-stop gradients — selectable alongside the flat swatches above. Drawn as a real
    // gradient wherever a surface can hold one (see applyRackAccent here and
    // HomeActivity.applyAccent); single-tint things like progress spinners use the start color.
    // Neon (cyan → purple) was asked for by name in v6.82 and leads the list.
    private val accentGradients = listOf(
        Triple("Neon", "#06B6D4", "#AF52DE"),
        Triple("Sunset", "#FF9500", "#FF2D55"),
        Triple("Ocean", "#008CFF", "#34C759"),
        Triple("Berry", "#AF52DE", "#FF3B30"),
        Triple("Aurora", "#34C759", "#5AC8FA")
    )
    // Default only — the swatches/gradients above and prefs.accentColor's own DataStore
    // fallback (PreferencesManager.kt) are the real source of truth for anyone who's actually
    // picked something; this is just what a fresh install / never-customized account starts on,
    // now matching the rest of the OLED/cyan reskin instead of the old blue.
    private var currentAccentColor = "#06B6D4"
    private var currentAccentColorEnd = ""
    private var currentBaseTheme = com.iptvapp.data.theme.AppBaseTheme.DEFAULT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A Kids profile has no Settings (Home hides the button; this covers any other way in).
        if (prefs.kidsSafeModeNow()) {
            Toast.makeText(this, R.string.profile_kids_manage_hidden, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Default accent until loadSettings reads the real one — the Rack drawables are drawn
        // white where the accent goes, so they need a tint before the first frame.
        applyRackAccent()
        wireToggleRows(binding.root)
        hideUnsupportedControls()
        hideWhileEmpty(
            binding.tvEpgRefreshStatus, binding.tvSpeedTestResult, binding.tvUpdateStatus,
            binding.tvBackupStatus, binding.tvAutoBackupPath, binding.tvReportStatus,
            binding.tvSyncStatus, binding.tvTraktStatus, binding.tvTraktSyncStatus
        )
        // The saved base theme before the first frame (Customize Home can change it too; see onResume).
        currentBaseTheme = prefs.baseThemeNow()
        com.iptvapp.util.ThemeEngine.apply(this, binding.root, currentBaseTheme)
        setupBaseThemePicker()
        setupAccessibility()
        setupChannelNumbers()
        workManager = WorkManager.getInstance(this)


        binding.btnTvHomeIntegration.setOnClickListener {
            val supported = com.iptvapp.tv.TvHomeIntegration.supported(this)
            val on = com.iptvapp.tv.TvHomeIntegration.enabled(this)
            AlertDialog.Builder(this).setTitle("Android TV Home Integration")
                .setMessage(if (!supported) "This device does not provide Android TV home rows. MKTV's internal home remains available."
                    else "${if (on) "Enabled" else "Disabled"}. Continue Watching, next episodes, Favorites, recently watched channels and completed recordings. Google TV visibility requires Google approval; availability depends on your launcher.")
                .setPositiveButton(if (!supported) "OK" else if (on) "Disable" else "Enable") { _, _ ->
                    if (supported) com.iptvapp.tv.TvHomeIntegration.setEnabled(this, !on)
                }
                .setNeutralButton("Show launcher rows") { _, _ -> if (supported && on) com.iptvapp.tv.TvHomeChannelPublisher.requestApproval(this) }
                .setNegativeButton("Cancel", null).show()
        }
        binding.btnBack.setOnClickListener { finish() }
        binding.btnSettingsHelp.setOnClickListener { showSettingsHelp() }
        binding.btnSettingsSearch.setOnClickListener { showSettingsSearchDialog() }

        binding.btnLogout.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Logout")
                .setMessage("This will clear all data and return to the login screen. Continue?")
                .setPositiveButton("Logout") { _, _ ->
                    lifecycleScope.launch {
                        try { repository.logout() } catch (_: Exception) {}
                        // The TV home screen's Watch Next row is viewing history too; it goes with the account.
                        try { com.iptvapp.tv.WatchNextPublisher.clearAll(applicationContext) } catch (_: Exception) {}
                        val intent = Intent(this@SettingsActivity, com.iptvapp.ui.login.LoginActivity::class.java)
                        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                        startActivity(intent)
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        binding.btnNavRefreshEpg.setOnClickListener { startEpgRefresh() }
        binding.btnNavCheckUpdate.setOnClickListener { checkForUpdate() }
        binding.btnNavFamilySupport.setOnClickListener { com.iptvapp.support.FamilySupport.open(this) }
        binding.rowFamilySupport.setOnClickListener { com.iptvapp.support.FamilySupport.open(this) }
        binding.rowFixMyMktv.setOnClickListener {
            startActivity(android.content.Intent(this, com.iptvapp.ui.support.FixMyMktvActivity::class.java))
        }
        binding.rowScreensaver.setOnClickListener {
            startActivity(android.content.Intent(this, com.iptvapp.ui.screensaver.ScreensaverSettingsActivity::class.java))
        }
        binding.rowScreensaverStart.setOnClickListener { com.iptvapp.screensaver.ScreensaverLauncher.start(this) }

        binding.btnWhatsNew.setOnClickListener { showChangelog() }
        binding.btnCheckUpdate.setOnClickListener { checkForUpdate() }

        binding.btnFeatureTour.setOnClickListener {
            FeatureTourDialog.startFromSettings(this)
        }

        binding.btnSaveEpg.setOnClickListener {
            lifecycleScope.launch {
                val url = binding.etEpgUrl.text.toString().trim()
                prefs.setEpgUrl(url)
                Toast.makeText(this@SettingsActivity, "EPG URL saved", Toast.LENGTH_SHORT).show()
                binding.cbUseDefaultUsEpg.isChecked = (com.iptvapp.AppConstants.currentEpgUrl(url) == com.iptvapp.AppConstants.DEFAULT_US_EPG_URL)
            }
        }
        binding.btnEpgScanQr.setOnClickListener { showEpgImportDialog() }
        binding.cbUseDefaultUsEpg.setOnCheckedChangeListener { _, checked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            val url = if (checked) com.iptvapp.AppConstants.DEFAULT_US_EPG_URL else ""
            binding.etEpgUrl.setText(url)
            lifecycleScope.launch {
                prefs.setEpgUrl(url)
                Toast.makeText(
                    this@SettingsActivity,
                    if (checked) "Default US guide set — tap Refresh EPG to load it" else "EPG URL cleared",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        binding.btnSpeedTest.setOnClickListener { lifecycleScope.launch { runSpeedTest() } }

        binding.cbDohEnabled.setOnCheckedChangeListener { _, checked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setDohEnabled(checked) }
            binding.rgDohProvider.visibility = if (checked) android.view.View.VISIBLE else android.view.View.GONE
        }
        binding.rgDohProvider.setOnCheckedChangeListener { _, checkedId ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            val provider = when (checkedId) {
                R.id.rbDohGoogle -> "google"
                R.id.rbDohNextDns -> "nextdns"
                else -> "cloudflare"
            }
            lifecycleScope.launch { prefs.setDohProvider(provider) }
        }

        binding.btnRefreshEpg.setOnClickListener { startEpgRefresh() }

        binding.btnCancelEpgRefresh.setOnClickListener {
            workManager.cancelUniqueWork(EpgRefreshWorker.UNIQUE_WORK_NAME)
            binding.tvEpgRefreshStatus.text = "Cancelled"
            binding.btnRefreshEpg.isEnabled = true
            binding.btnCancelEpgRefresh.visibility = View.GONE
        }

        binding.cbUsaOnlyChannels.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            // USA Only now decides what's downloaded, not just what's shown, so the channel lists
            // are reloaded under the new setting — in the background, finishing even if you leave.
            lifecycleScope.launch {
                prefs.setUsaOnlyChannels(isChecked)
                Toast.makeText(this@SettingsActivity, "Reloading channel lists…", Toast.LENGTH_SHORT).show()
                val app = applicationContext
                @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
                kotlinx.coroutines.GlobalScope.launch {
                    val primaryOk = repository.fetchLiveStreams() is com.iptvapp.util.Resource.Success
                    val mergedErrors = repository.refreshMergedChannels()
                    if (prefs.smartChannelDisplayNow() == com.iptvapp.util.SmartChannels.DISPLAY_GROUP ||
                        prefs.smartAutoBackupNow() == com.iptvapp.util.SmartChannels.BACKUP_ON
                    ) {
                        smartChannels.scheduleRebuild(this)
                    }
                    if (mergedErrors.isEmpty()) prefs.setLastMergedChannelsRefresh(System.currentTimeMillis())
                    // A list that didn't reload keeps its old "downloaded with" mark, so the next start
                    // retries it on its own.
                    val msg = if (primaryOk && mergedErrors.isEmpty()) "Channel lists updated"
                        else "Couldn't reload every channel list — it'll try again next time MKTV starts"
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        binding.btnMovieChannelPrefs.setOnClickListener {
            startActivity(com.iptvapp.ui.moviechannels.MovieChannelPrefsActivity.intent(this))
        }
        binding.cbEnglishOnlyMovies.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setEnglishOnlyMovies(isChecked) }
        }

        // One setting with a switch in two places: here and under Roost.
        fun groupOrderSwitch(it: android.widget.CompoundButton, other: android.widget.CompoundButton) = it.setOnCheckedChangeListener { _, isChecked ->
            // The other one follows; it finds this one already there, so this is saved once.
            if (isLoadingSettings || other.isChecked == isChecked) return@setOnCheckedChangeListener
            other.isChecked = isChecked
            lifecycleScope.launch {
                prefs.setProviderGroupOrder(isChecked)
                if (isChecked && !repository.loadGroupOrder())
                    Toast.makeText(this@SettingsActivity, "A provider didn't answer. Its groups stay A to Z until its next refresh.", Toast.LENGTH_LONG).show()
            }
        }
        groupOrderSwitch(binding.cbProviderGroupOrder, binding.cbRoostHeadings)
        groupOrderSwitch(binding.cbRoostHeadings, binding.cbProviderGroupOrder)
        setupRoost()

        // Every phone-vs-TV routing decision (Splash's home-screen pick, Settings' own class
        // pick, PlayerActivity's fullscreen-return target, the Feature Tour) reads
        // isLargeScreenDevice() fresh each time it's needed — restarting into SplashActivity is
        // the simplest way to make every one of those decisions re-evaluate under the new
        // override immediately, rather than patching each call site's already-cached state.
        binding.switchForceTvMode.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            setForceTvModeEnabled(isChecked)
            val intent = Intent(this, com.iptvapp.ui.SplashActivity::class.java)
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            startActivity(intent)
        }

        binding.switchSilentSelfUpdate.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setSilentSelfUpdateEnabled(isChecked) }
        }

        binding.cbShowMovies.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setShowMovies(isChecked) }
        }

        binding.cbShowSeries.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setShowSeries(isChecked) }
        }

        binding.cbShowWatching.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setShowWatching(isChecked) }
        }

        binding.cbShowProviders.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setShowProviders(isChecked) }
        }

        setupPersonalizeCard()
        // The sidebar is the TV home screen's; phones have tabs instead.
        binding.rowCustomizeSidebar.visibility = if (isLargeScreenDevice()) View.VISIBLE else View.GONE
        binding.rowCustomizeSidebar.setOnClickListener { com.iptvapp.ui.home.TvSidebarCustomizeActivity.open(this) }
        binding.rowAutoClearContinueWatching.setOnClickListener { showAutoClearContinueWatchingDialog() }

        binding.btnRefreshMovies.setOnClickListener {
            binding.btnRefreshMovies.isEnabled = false
            binding.btnRefreshMovies.text = "Loading…"
            lifecycleScope.launch {
                // Replaced by a newer refresh or a provider switch: not a failure, and the titles
                // download it led to is now someone else's job.
                val result = repository.fetchVodCategories().takeIf { it.wasSuperseded() }
                    ?: repository.fetchVodStreams()
                binding.btnRefreshMovies.isEnabled = true
                binding.btnRefreshMovies.text = "Refresh"
                val msg = if (result is com.iptvapp.util.Resource.Success)
                    "Movies refreshed (${result.data?.size ?: 0} titles)"
                else if (result.wasSuperseded())
                    "Movies refresh replaced by a newer one"
                else
                    result.keptCatalogMessage() ?: "Failed — server timeout or no content"
                Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_LONG).show()
            }
        }

        binding.btnRefreshSeries.setOnClickListener {
            binding.btnRefreshSeries.isEnabled = false
            binding.btnRefreshSeries.text = "Loading…"
            lifecycleScope.launch {
                val result = repository.fetchSeries()
                binding.btnRefreshSeries.isEnabled = true
                binding.btnRefreshSeries.text = "Refresh"
                val msg = if (result is com.iptvapp.util.Resource.Success)
                    "Series refreshed (${result.data?.size ?: 0} titles)"
                else if (result.wasSuperseded())
                    "Series refresh replaced by a newer one"
                else
                    result.keptCatalogMessage() ?: "Failed — server timeout or no content"
                Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_LONG).show()
            }
        }

        // TV Settings got this in v6.32, but phone had no way at all to force a primary-provider
        // live-channel resync — it only ever ran automatically, gated behind a 4-hour
        // cache-staleness check (HomeViewModel.init). That meant a channel added/removed on the
        // provider's end (or a stale row left behind by a primary-provider swap, see
        // XtreamRepository.fetchLiveStreams's stale-channel sweep) could sit wrong for hours with
        // no way to force it sooner.
        binding.btnRefreshChannels.setOnClickListener {
            binding.btnRefreshChannels.isEnabled = false
            binding.btnRefreshChannels.text = "Loading…"
            lifecycleScope.launch {
                val progress = com.iptvapp.util.RefreshProgress()
                val said = binding.tvRefreshChannelsProgress
                said.visibility = View.VISIBLE
                val msg = try { progress.showing({ said.text = it.text }) { refreshMainChannels(progress) } } finally { said.visibility = View.GONE }
                binding.btnRefreshChannels.isEnabled = true
                binding.btnRefreshChannels.text = "Refresh"
                Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_LONG).show()
            }
        }

        // Explicit escape hatch requested after the automatic stale-channel sweep (v6.31) and
        // the manual refresh button above (v6.33) still weren't enough to clear out a user's
        // leftover favorites from an earlier provider switch — rather than debug further, just
        // let them wipe every primary-provider favorite and re-pick manually. Scoped to
        // channelDao.clearAllFavorites() only — never touches merged/secondary-provider
        // favorites, folders, or VOD/series favorites, since those aren't part of this bug.
        binding.btnClearFavoriteChannels.setOnClickListener { confirmClearFavoriteChannels() }

        binding.rgAutoEpgRefresh.setOnCheckedChangeListener { _, checkedId ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch {
                val hours = when (checkedId) {
                    binding.rbAuto6.id -> 6
                    binding.rbAuto12.id -> 12
                    binding.rbAuto24.id -> 24
                    else -> 0
                }
                prefs.setEpgAutoRefreshHours(hours)
                scheduleAutoEpgRefresh(hours)
                val msg = if (hours == 0) "Auto EPG refresh off" else "Auto EPG refresh every $hours hours"
                Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_SHORT).show()
            }
        }

        binding.rgFormat.setOnCheckedChangeListener { _, checkedId ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch {
                val format = when (checkedId) {
                    binding.rbTs.id -> "ts"
                    else -> "m3u8"
                }
                prefs.setPreferredFormat(format)
                binding.tvStatusFormat.text = format.uppercase(Locale.US)
                Toast.makeText(this@SettingsActivity, "Format set to $format", Toast.LENGTH_SHORT).show()
            }
        }

        setupLanguageSpinners()

        binding.rgPlayer.setOnCheckedChangeListener { _, checkedId ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch {
                val player = when (checkedId) {
                    binding.rbPlayerVlc.id    -> "vlc"
                    binding.rbPlayerMx.id     -> "mxplayer"
                    binding.rbPlayerSystem.id -> "system"
                    else                      -> "internal"
                }
                prefs.setExternalPlayer(player)
                val label = when (player) {
                    "vlc"      -> "VLC"
                    "mxplayer" -> "MX Player"
                    "system"   -> "System chooser"
                    else       -> "Built-in player"
                }
                Toast.makeText(this@SettingsActivity, "Player: $label", Toast.LENGTH_SHORT).show()
            }
        }

        setupSectionToggles()
        // Family Support asked to open a section (the person said yes to their helper).
        intent.getIntExtra(EXTRA_OPEN_PANEL, -1).takeIf { it in navButtonViews.indices }?.let { navButtonViews[it].performClick() }
        // Rebuilt for a new text size: back on the setting that was changed.
        intent.getIntExtra(EXTRA_A11Y_RETURN_TO, 0).takeIf { it != 0 }?.let { id ->
            intent.removeExtra(EXTRA_A11Y_RETURN_TO)
            jumpToSettingSearchResult(SettingsSearch.Entry("", null, id))
        }
        setupBackupRestore()
        setupServers()
        setupSyncSection()
        setupTraktSection()
        binding.btnOpenMosaic.setOnClickListener {
            startActivity(Intent(this, com.iptvapp.ui.mosaic.MosaicActivity::class.java))
        }
        observeEpgRefreshWork()
        loadSettings()
    }

    // (label, ISO 639-2 code) — "No preference" maps to "" (empty = auto/default track
    // selection, see PlayerActivity's DefaultTrackSelector setup). Covers the languages most
    // Xtream providers actually tag; anything untagged falls back to the stream's default.
    private val languageOptions = listOf(
        "No preference" to "",
        "English" to "eng",
        "Spanish" to "spa",
        "French" to "fra",
        "German" to "deu",
        "Italian" to "ita",
        "Portuguese" to "por",
        "Arabic" to "ara",
        "Russian" to "rus",
        "Hindi" to "hin",
        "Mandarin" to "zho"
    )

    private fun setupLanguageSpinners() {
        val labels = languageOptions.map { it.first }
        val adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerAudioLanguage.adapter = adapter
        binding.spinnerSubtitleLanguage.adapter = adapter

        binding.spinnerAudioLanguage.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (isLoadingSettings) return
                lifecycleScope.launch { prefs.setPreferredAudioLanguage(languageOptions[position].second) }
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        binding.spinnerSubtitleLanguage.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (isLoadingSettings) return
                lifecycleScope.launch { prefs.setPreferredSubtitleLanguage(languageOptions[position].second) }
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
    }

    private fun setupSectionToggles() {
        fun selectPanel(index: Int) {
            currentPanelIndex = index
            panelViews.forEachIndexed { i, panel ->
                panel.visibility = if (i == index) View.VISIBLE else View.GONE
            }
            navButtonViews.forEachIndexed { i, btn -> styleNavTab(btn, active = i == index) }
            // Its provider may have been edited in another tab.
            if (panelViews[index] === binding.sectionRoost) showRoost()
        }
        navButtonViews.forEachIndexed { i, btn -> btn.setOnClickListener { selectPanel(i) } }
        binding.headerRecordings.setOnClickListener {
            startActivity(Intent(this, com.iptvapp.ui.recordings.RecordingSchedulerActivity::class.java))
        }
        selectPanel(0)
        setupCollapsibleCards()
    }

    // Accent picker, in the Studio Rack look: SOLID square-cornered swatches, then the named
    // GRADIENTS as labeled chips, then the custom-hue picker as its own chip. Both rows wrap
    // (FlowLayout). What counts as "selected" and what each tap saves are unchanged. Every tile
    // and chip is D-pad focusable with the same light focus outline as the rest of the screen.
    private fun setupAccentPicker() {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density + 0.5f).toInt()
        val container = binding.accentColorRow
        container.removeAllViews()

        fun sectionLabel(text: String, topMarginDp: Int) = android.widget.TextView(this).apply {
            this.text = text
            setTextColor(getColor(R.color.rack_text_muted))
            textSize = 12f
            typeface = rackFont(R.font.barlow_condensed_semibold)
            letterSpacing = 0.16f
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(topMarginDp); bottomMargin = dp(6) }
        }

        // Foreground outline that only shows under D-pad focus.
        fun focusRing(cornerDp: Int) = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(cornerDp).toFloat()
                setStroke(dp(2), getColor(R.color.rack_focus_ring))
                setColor(Color.TRANSPARENT)
            })
        }

        fun pickSolid(hex: String) {
            currentAccentColor = hex
            currentAccentColorEnd = ""
            lifecycleScope.launch { prefs.setAccentColor(hex) }
            applyAccentToSettings()
            setupAccentPicker()
        }

        fun pickGradient(gradient: Triple<String, String, String>) {
            currentAccentColor = gradient.second
            currentAccentColorEnd = gradient.third
            lifecycleScope.launch { prefs.setAccentGradient(gradient.second, gradient.third) }
            applyAccentToSettings()
            setupAccentPicker()
        }

        // SOLID — one swatch per color; the selected one gets a frame in its own color.
        container.addView(sectionLabel("SOLID", 12))
        val solids = FlowLayout(this).apply {
            spacingPx = dp(4)
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        accentPalette.forEach { hex ->
            val color = Color.parseColor(hex)
            val isSelected = hex == currentAccentColor && currentAccentColorEnd.isEmpty()
            val tile = android.widget.FrameLayout(this).apply {
                layoutParams = ViewGroup.MarginLayoutParams(dp(44), dp(44))
                isFocusable = true
                foreground = focusRing(cornerDp = 6)
                contentDescription = "Accent color " + (accentSwatchNames[hex] ?: hex) + if (hex == "#06B6D4") " (default)" else ""
                setOnClickListener { pickSolid(hex) }
            }
            tile.addView(View(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(4).toFloat()
                    setColor(color)
                }
                tag = hex
                layoutParams = android.widget.FrameLayout.LayoutParams(dp(28), dp(28), android.view.Gravity.CENTER)
            })
            if (isSelected) tile.addView(View(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setStroke(dp(2), color)
                    setColor(Color.TRANSPARENT)
                }
                layoutParams = android.widget.FrameLayout.LayoutParams(dp(38), dp(38), android.view.Gravity.CENTER)
            })
            solids.addView(tile)
        }
        container.addView(solids)

        // GRADIENTS + Custom — chips with a color swatch and the preset's name. The selected chip
        // gets an outline in its own colors (a gradient ring for a gradient); Custom is dashed
        // until it's the active choice.
        container.addView(sectionLabel("GRADIENTS", 12))
        val chips = FlowLayout(this).apply {
            spacingPx = dp(8)
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        fun chip(label: String, dot: android.graphics.drawable.Drawable, selected: IntArray?, dashed: Boolean, onClick: () -> Unit) =
            android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
                setPadding(dp(10), 0, dp(14), 0)
                background = if (selected != null) {
                    // A stroke can only be one color, so the ring is a gradient-filled shape with
                    // the group's own surface color laid 2dp inside it.
                    android.graphics.drawable.LayerDrawable(arrayOf(
                        android.graphics.drawable.GradientDrawable(
                            android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, selected
                        ).apply { cornerRadius = dp(5).toFloat() },
                        android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius = dp(3).toFloat()
                            setColor(getColor(R.color.rack_surface))
                        }
                    )).apply { setLayerInset(1, dp(2), dp(2), dp(2), dp(2)) }
                } else android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(5).toFloat()
                    setColor(Color.TRANSPARENT)
                    if (dashed) setStroke(dp(1), getColor(R.color.rack_control_edge), dp(4).toFloat(), dp(3).toFloat())
                    else setStroke(dp(1), getColor(R.color.rack_control_edge))
                }
                isFocusable = true
                foreground = focusRing(cornerDp = 5)
                setOnClickListener { onClick() }
                addView(View(this@SettingsActivity).apply {
                    background = dot
                    layoutParams = android.widget.LinearLayout.LayoutParams(dp(20), dp(20))
                })
                addView(android.widget.TextView(this@SettingsActivity).apply {
                    text = label
                    textSize = 15f
                    typeface = rackFont(R.font.barlow_medium)
                    setTextColor(getColor(if (dashed) R.color.rack_text_secondary else R.color.rack_text))
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(8) }
                })
            }
        accentGradients.forEach { gradient ->
            val isSelected = currentAccentColorEnd.equals(gradient.third, ignoreCase = true) && currentAccentColor.equals(gradient.second, ignoreCase = true)
            val dot = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor(gradient.second), Color.parseColor(gradient.third))
            ).apply { cornerRadius = dp(3).toFloat() }
            chips.addView(chip(
                gradient.first, dot,
                if (isSelected) intArrayOf(Color.parseColor(gradient.second), Color.parseColor(gradient.third)) else null,
                dashed = false
            ) { pickGradient(gradient) })
        }
        val customSelected = accentPalette.none { it == currentAccentColor } && accentGradients.none { it.second == currentAccentColor && it.third == currentAccentColorEnd } && currentAccentColorEnd.isEmpty() &&
            com.iptvapp.data.theme.ThemePalette.presetFor(currentAccentColor, currentAccentColorEnd) == null
        val customDot = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(3).toFloat()
            if (customSelected) {
                setColor(Color.parseColor(currentAccentColor))
            } else {
                // Conic hint that this chip opens a picker, not one fixed color — a plain solid
                // dot here would look like just another preset.
                colors = intArrayOf(Color.RED, Color.MAGENTA, Color.BLUE, Color.CYAN, Color.GREEN, Color.YELLOW, Color.RED)
                gradientType = android.graphics.drawable.GradientDrawable.SWEEP_GRADIENT
            }
        }
        chips.addView(chip(
            "Custom", customDot,
            if (customSelected) Color.parseColor(currentAccentColor).let { intArrayOf(it, it) } else null,
            dashed = !customSelected
        ) { showCustomColorPickerDialog() })
        container.addView(chips)

        // CURATED (first): the named presets, solid or gradient, saved like any other pick.
        container.addView(sectionLabel(getString(R.string.theme_curated_heading), 0), 0)
        container.addView(com.iptvapp.ui.theme.ThemePicker.buildCuratedAccents(this, currentAccentColor, currentAccentColorEnd) { preset ->
            val end = preset.end
            if (end != null) pickGradient(Triple(preset.name, preset.start, end)) else pickSolid(preset.start)
        }, 1)
        // The chosen theme card is framed in the accent, and the preview shows it.
        setupBaseThemePicker()
    }

    // Base theme (Settings → Appearance): three cards, then the preview under the accent picker.
    // A pick is saved and painted onto this screen at once; Home and TV Home repaint on their
    // next resume, so nothing restarts.
    private fun setupBaseThemePicker() {
        com.iptvapp.ui.theme.ThemePicker.buildBaseThemes(
            binding.baseThemeRow, currentBaseTheme,
            com.iptvapp.ui.theme.ThemePicker.accentOf(currentAccentColor, currentAccentColorEnd),
            com.iptvapp.data.theme.AppBaseTheme.offered(prefs.interfaceModeNow())
        ) { theme ->
            if (theme == currentBaseTheme) return@buildBaseThemes
            currentBaseTheme = theme
            lifecycleScope.launch { prefs.setBaseTheme(theme) }
            com.iptvapp.util.ThemeEngine.apply(this, binding.root, theme)
            setupBaseThemePicker()
            // The rebuilt cards replace the focused one: keep the remote on the new choice.
            binding.baseThemeRow.getChildAt(com.iptvapp.data.theme.AppBaseTheme.offered(prefs.interfaceModeNow()).indexOf(theme))?.requestFocus()
        }
        paintThemePreview()
    }

    private fun paintThemePreview() {
        com.iptvapp.ui.theme.ThemePicker.paintPreview(
            binding.themePreviewSettings.root, currentBaseTheme,
            com.iptvapp.ui.theme.ThemePicker.accentOf(currentAccentColor, currentAccentColorEnd),
            com.iptvapp.ui.theme.ThemePicker.accentName(this, currentAccentColor, currentAccentColorEnd)
        )
    }

    override fun onResume() {
        super.onResume()
        // Back from Personalize MKTV: the base theme may have changed there.
        val saved = prefs.baseThemeNow()
        if (saved != currentBaseTheme) {
            currentBaseTheme = saved
            com.iptvapp.util.ThemeEngine.apply(this, binding.root, saved)
            setupBaseThemePicker()
        }
        // ...and the accent, the viewing style or the profile.
        lifecycleScope.launch {
            val start = com.iptvapp.util.AccentColors.validOr(prefs.accentColor.first(), com.iptvapp.util.AccentColors.DEFAULT_HEX)
            val end = com.iptvapp.util.AccentColors.validOr(prefs.accentColorEnd.first(), "")
            if (start != currentAccentColor || end != currentAccentColorEnd) {
                currentAccentColor = start
                currentAccentColorEnd = end
                setupAccentPicker()
                applyAccentToSettings()
            }
            renderPersonalizeCard()
        }
    }

    // ─── Personalize MKTV card ──────────────────────────────────────────────
    @Inject lateinit var profileSwitcher: com.iptvapp.data.profile.ProfileSwitcher

    /** How many profiles the card last showed: Add profile with one, Switch profile with more. */
    private var profileCountShown = 1

    /** The studio card: Open studio, a jump to each of its tabs, and Switch profile. */
    private fun setupPersonalizeCard() {
        val tv = isLargeScreenDevice()
        binding.btnOpenStudio.setOnClickListener { com.iptvapp.ui.home.HomeCustomizeActivity.open(this, tv) }
        listOf(binding.btnJumpLayout, binding.btnJumpAppearance, binding.btnJumpRemote, binding.btnJumpAccessibility)
            .forEachIndexed { tab, btn -> btn.setOnClickListener { com.iptvapp.ui.home.HomeCustomizeActivity.open(this, tv, tab) } }
        // One profile: the button adds the second (then "Who's watching" appears everywhere).
        binding.btnSettingsSwitchProfile.setOnClickListener {
            if (com.iptvapp.data.profile.ProfileStore.showsWhoIsWatching(profileCountShown)) {
                com.iptvapp.ui.profile.ProfileUi.showSwitcher(this, prefs, profileSwitcher)
            } else {
                com.iptvapp.ui.profile.ProfileUi.showEditor(this, prefs, profileSwitcher, null)
            }
        }
        renderPersonalizeCard()
        lifecycleScope.launch { com.iptvapp.data.profile.ProfileStore.profiles(prefs).collect { renderPersonalizeCard(it.size) } }
    }

    /** "Viewing style: Classic Cable · Theme: OLED Black · Profile: Emjay", and the profile in use. */
    private fun renderPersonalizeCard(profileCount: Int = com.iptvapp.data.profile.ProfileStore.profilesNow(prefs).size) {
        val persona = getString(prefs.viewingPersonaNow(isLargeScreenDevice()).titleRes)
        val theme = getString(prefs.baseThemeNow().titleRes)
        val profile = runCatching { com.iptvapp.data.profile.ProfileStore.activeNow(prefs) }.getOrNull()
        profileCountShown = profileCount
        val household = com.iptvapp.data.profile.ProfileStore.showsWhoIsWatching(profileCount)
        if (!household) {
            binding.tvStudioSummary.text = getString(R.string.settings_studio_summary_single, persona, theme)
            binding.tvSettingsProfilesLabel.setText(R.string.settings_studio_profiles_label)
            binding.tvSettingsProfileName.setText(R.string.settings_studio_add_profile_help)
            binding.btnSettingsSwitchProfile.setText(R.string.profile_add)
            return
        }
        binding.tvStudioSummary.text = getString(R.string.settings_studio_summary, persona, theme, profile?.name ?: "—")
        binding.tvSettingsProfilesLabel.setText(R.string.studio_profiles_heading)
        binding.btnSettingsSwitchProfile.setText(R.string.settings_studio_switch_profile)
        binding.tvSettingsProfileName.text = profile?.let {
            if (it.isKids) getString(R.string.settings_studio_profile_kids, it.name) else it.name
        } ?: "—"
    }

    // Accessibility (High-Visibility / Senior Mode): the master switch sets the other three; each
    // can then be changed alone. Saved at once. A new text size rebuilds this screen (other
    // screens rebuild as they come back) and lands back on the setting that changed.
    private var renderingAccessibility = false
    private var lastAccessibilityControl = R.id.switchSeniorMode

    private fun setupAccessibility() {
        renderAccessibility(prefs.accessibilityNow())
        binding.switchSeniorMode.setOnCheckedChangeListener { _, on ->
            if (renderingAccessibility) return@setOnCheckedChangeListener
            lastAccessibilityControl = R.id.switchSeniorMode
            lifecycleScope.launch { prefs.setSeniorMode(on) }
            Toast.makeText(this, if (on) R.string.a11y_senior_on else R.string.a11y_senior_off, Toast.LENGTH_SHORT).show()
        }
        binding.rgTextSize.setOnCheckedChangeListener { _, id ->
            if (renderingAccessibility) return@setOnCheckedChangeListener
            val level = when (id) {
                R.id.rbTextLarge -> com.iptvapp.data.accessibility.TextSizeLevel.LARGE
                R.id.rbTextExtraLarge -> com.iptvapp.data.accessibility.TextSizeLevel.EXTRA_LARGE
                else -> com.iptvapp.data.accessibility.TextSizeLevel.STANDARD
            }
            lastAccessibilityControl = R.id.rgTextSize
            lifecycleScope.launch { prefs.setUiFontScale(level) }
        }
        binding.rgBannerTime.setOnCheckedChangeListener { _, id ->
            if (renderingAccessibility) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setExtendedOsdTimeout(id == R.id.rbBannerExtended) }
        }
        binding.switchHighContrastFocus.setOnCheckedChangeListener { _, on ->
            if (renderingAccessibility) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setHighContrastFocus(on) }
        }
        // Also follows a restore, which writes these settings from a backup.
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                kotlinx.coroutines.flow.combine(prefs.accessibility, restoringBackup) { s, restoring -> s to restoring }.collect { (settings, restoring) ->
                    renderAccessibility(settings)
                    com.iptvapp.util.AccessibilityEngine.refreshFocus(this@SettingsActivity, settings.highContrastFocus)
                    if (!restoring && builtWith != null && prefs.screenSignature(settings) != builtWith) {
                        // Screens are built from the in-memory copy of the settings: let it catch up first.
                        kotlinx.coroutines.withTimeoutOrNull(1_000) {
                            while (prefs.accessibilityNow() != settings) kotlinx.coroutines.delay(16)
                        }
                        intent.putExtra(EXTRA_A11Y_RETURN_TO, lastAccessibilityControl)
                        recreate()
                    }
                }
            }
        }
    }

    /** Settings → Channel Numbers: the numbering, number entry in the player, Auto-Number Favorites. */
    private fun setupChannelNumbers() {
        fun render(mode: com.iptvapp.data.channel.LcnMode) {
            binding.tvLcnModeValue.text = "${getString(mode.titleResId)} · ${getString(mode.descResId)}"
        }
        render(prefs.lcnModeNow())
        binding.switchDirectNumberTuning.isChecked = prefs.directNumberTuningEnabledNow()
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                launch { prefs.lcnMode.collect { render(it) } }
                launch {
                    prefs.directNumberTuning.collect {
                        if (binding.switchDirectNumberTuning.isChecked != it) binding.switchDirectNumberTuning.isChecked = it
                    }
                }
            }
        }
        binding.rowLcnMode.setOnClickListener {
            val modes = com.iptvapp.data.channel.LcnMode.entries
            val current = modes.indexOf(prefs.lcnModeNow())
            val labels = modes.map { "${getString(it.titleResId)}\n${getString(it.descResId)}" }.toTypedArray()
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(R.string.lcn_mode_title)
                .setSingleChoiceItems(labels, current) { d, i ->
                    d.dismiss()
                    val mode = modes[i]
                    lifecycleScope.launch { prefs.setLcnMode(mode) }
                    Toast.makeText(this, getString(R.string.lcn_mode_set, getString(mode.titleResId)), Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        binding.switchDirectNumberTuning.setOnCheckedChangeListener { _, on ->
            if (on == prefs.directNumberTuningEnabledNow()) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setDirectNumberTuning(on) }
        }
        binding.btnAutoNumberFavorites.setOnClickListener {
            lifecycleScope.launch {
                val count = repository.getFavoriteChannels().first().size
                if (count == 0) {
                    Toast.makeText(this@SettingsActivity, R.string.lcn_auto_number_none, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle(getString(R.string.lcn_auto_number_confirm_title, count))
                    .setMessage(getString(R.string.lcn_auto_number_confirm_msg, count))
                    .setPositiveButton(R.string.lcn_auto_number_go) { _, _ ->
                        val app = applicationContext
                        lifecycleScope.launch {
                            // Finishes even if Settings closes: half a renumbering would leave clashing numbers.
                            val n = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { repository.backfillSequentialFavoriteNumbers() }
                            Toast.makeText(
                                app,
                                if (n == 0) app.getString(R.string.lcn_auto_number_none) else app.getString(R.string.lcn_auto_number_done, n),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun renderAccessibility(s: com.iptvapp.data.accessibility.AccessibilitySettings) {
        renderingAccessibility = true
        binding.switchSeniorMode.isChecked = s.seniorMode
        binding.rgTextSize.check(when (s.textSize) {
            com.iptvapp.data.accessibility.TextSizeLevel.STANDARD -> R.id.rbTextStandard
            com.iptvapp.data.accessibility.TextSizeLevel.LARGE -> R.id.rbTextLarge
            com.iptvapp.data.accessibility.TextSizeLevel.EXTRA_LARGE -> R.id.rbTextExtraLarge
        })
        binding.rgBannerTime.check(if (s.extendedOsd) R.id.rbBannerExtended else R.id.rbBannerStandard)
        binding.switchHighContrastFocus.isChecked = s.highContrastFocus
        renderingAccessibility = false
    }

    private fun showCustomColorPickerDialog() {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density + 0.5f).toInt()
        val startHsv = FloatArray(3)
        Color.colorToHSV(Color.parseColor(currentAccentColor), startHsv)
        // Custom colors are locked to full saturation/value (a clean, vivid hue) — this app's
        // accent is used as a small highlight color (buttons, focus rings, chips), where a
        // muddy/desaturated pick would look like a bug rather than a deliberate choice. Only
        // hue is actually adjustable; that alone spans the full color wheel.
        var hue = if (startHsv[1] > 0.3f) startHsv[0] else 210f

        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(8))
        }
        val preview = View(this).apply {
            val gd = android.graphics.drawable.GradientDrawable()
            gd.shape = android.graphics.drawable.GradientDrawable.OVAL
            gd.setColor(Color.HSVToColor(floatArrayOf(hue, 1f, 1f)))
            background = gd
            layoutParams = android.widget.LinearLayout.LayoutParams(dp(56), dp(56)).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(20)
            }
        }
        container.addView(preview)

        val hueBar = android.widget.SeekBar(this).apply {
            max = 360
            progress = hue.toInt()
            val hueColors = IntArray(37) { i -> Color.HSVToColor(floatArrayOf(i * 10f, 1f, 1f)) }
            progressDrawable = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, hueColors
            ).apply { cornerRadius = dp(4).toFloat() }
        }
        container.addView(hueBar)

        hueBar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                hue = progress.toFloat()
                (preview.background as android.graphics.drawable.GradientDrawable)
                    .setColor(Color.HSVToColor(floatArrayOf(hue, 1f, 1f)))
            }
            override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}
            override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
        })

        AlertDialog.Builder(this)
            .setTitle("Custom Accent Color")
            .setView(container)
            .setPositiveButton("Apply") { _, _ ->
                val hex = String.format("#%06X", 0xFFFFFF and Color.HSVToColor(floatArrayOf(hue, 1f, 1f)))
                currentAccentColor = hex
                currentAccentColorEnd = ""
                lifecycleScope.launch { prefs.setAccentColor(hex) }
                applyAccentToSettings()
                setupAccentPicker()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // Picking a new accent changes what "the active color" is without switching tabs, so
    // everything accent-colored — the active tab included — gets repainted here, or it would stay
    // on the previous accent until something else happened to refresh it. Reads the new pick from
    // currentAccentColor / currentAccentColorEnd, which every caller sets first.
    private fun applyAccentToSettings() {
        applyRackAccent()
    }

    // One tab of the tab row. Idle tabs keep their XML look (Rack.Tab: grey label; a lifted fill
    // and light outline under D-pad focus). The active tab's label and a 2dp underline are the
    // user's accent — a left-to-right sweep when it's a gradient. The underline is the button's
    // foreground, so it never fights the focus fill and outline, which are its background —
    // focus stays visible on the active tab too. The font stays the same either way, so switching
    // tabs never shifts their widths.
    private fun styleNavTab(btn: android.widget.Button, active: Boolean) {
        val tab = btn as? com.google.android.material.button.MaterialButton ?: return
        if (active) {
            val start = accentColorInt()
            val end = accentEndColorInt()
            com.iptvapp.util.AccentText.apply(tab, start, end)
            tab.foreground = android.graphics.drawable.LayerDrawable(arrayOf(
                android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(start, end ?: start)
                )
            )).apply {
                setLayerGravity(0, android.view.Gravity.BOTTOM or android.view.Gravity.FILL_HORIZONTAL)
                setLayerHeight(0, px(2))
            }
        } else {
            com.iptvapp.util.AccentText.plain(tab, getColorStateList(R.color.rack_tab_text))
            tab.foreground = null
        }
    }

    // currentAccentColor as a color int, falling back to the default cyan if it's ever unparseable.
    private fun accentColorInt(): Int =
        try { Color.parseColor(currentAccentColor) } catch (_: Exception) { getColor(R.color.oled_cyan_primary) }

    // The gradient's second color when the accent is a gradient preset, null for a solid accent.
    private fun accentEndColorInt(): Int? =
        currentAccentColorEnd.takeIf { it.isNotEmpty() }?.let { try { Color.parseColor(it) } catch (_: Exception) { null } }

    // ─── Studio Rack styling (v6.80) ───────────────────────────────────────────

    private fun rackFont(res: Int): android.graphics.Typeface? =
        try { androidx.core.content.res.ResourcesCompat.getFont(this, res) } catch (_: Exception) { null }

    private fun px(dp: Int) = (dp * resources.displayMetrics.density + 0.5f).toInt()

    // Black or white, whichever reads better on the accent — over both ends of a gradient, so it
    // holds up across the whole sweep. Black for every swatch and preset; white only for a dark
    // custom hue (a pure blue, say), where black would fall under ~4.5:1.
    private fun onAccentColor(start: Int, end: Int?): Int {
        val stops = listOfNotNull(start, end)
        val black = stops.minOf { androidx.core.graphics.ColorUtils.calculateContrast(Color.BLACK, it) }
        val white = stops.minOf { androidx.core.graphics.ColorUtils.calculateContrast(Color.WHITE, it) }
        return if (black >= white) Color.BLACK else Color.WHITE
    }

    // Paints the user's accent onto everything accent-colored under [root]. A gradient accent is
    // drawn as a real left-to-right gradient on every surface that can hold one — main buttons,
    // "on" toggles, chosen segments, the active tab, values, dots, the progress bar — instead of
    // falling back to its first color (which made Sunset look exactly like the orange swatch,
    // Ocean like the blue one, and so on). Outlined buttons and icons stay on the first color.
    // Views are found by the android:tag their Rack style gives them (styles_settings.xml lists
    // the tags), Switches and ProgressBars by type. Runs on open (with the default, then the
    // saved accent), on every accent pick, and on each batch of rebuilt provider cards;
    // repainting a view is harmless.
    private fun applyRackAccent(root: View = binding.root) {
        val start = accentColorInt()
        val end = accentEndColorInt()
        val fill = intArrayOf(start, end ?: start)
        val onAccent = onAccentColor(start, end)
        val disabled = intArrayOf(-android.R.attr.state_enabled)
        val focused = intArrayOf(android.R.attr.state_focused)
        val checked = intArrayOf(android.R.attr.state_checked)
        val otherwise = intArrayOf()
        fun csl(vararg entries: Pair<IntArray, Int>) = android.content.res.ColorStateList(
            entries.map { it.first }.toTypedArray(), entries.map { it.second }.toIntArray()
        )
        val fillText = csl(disabled to getColor(R.color.rack_disabled_text), otherwise to onAccent)
        val outlineStroke = csl(
            disabled to getColor(R.color.rack_control_edge),
            focused to getColor(R.color.rack_focus_ring),
            otherwise to start
        )
        val outlineText = csl(disabled to getColor(R.color.rack_disabled_text), otherwise to start)
        val segmentText = csl(
            checked to onAccent,
            disabled to getColor(R.color.rack_disabled_text),
            focused to getColor(R.color.rack_text),
            otherwise to getColor(R.color.rack_text_muted)
        )

        fun paint(v: View) {
            when (v.tag) {
                TAG_ACCENT_FILL -> (v as? com.google.android.material.button.MaterialButton)?.apply {
                    // A MaterialButton's own background can only take one tint color, so it
                    // gets a drawn one (fill, focus outline, disabled grey, ripple) instead.
                    background = rackFillBackground(fill, px(4).toFloat())
                    setTag(R.id.cine_filled, true)
                    backgroundTintList = null
                    setTextColor(fillText); iconTint = fillText
                }
                TAG_ACCENT_OUTLINE -> (v as? com.google.android.material.button.MaterialButton)?.apply {
                    strokeColor = outlineStroke; setTextColor(outlineText); iconTint = outlineText
                }
                TAG_ACCENT_ICON -> (v as? com.google.android.material.button.MaterialButton)?.iconTint = outlineText
                TAG_ACCENT_TEXT -> (v as? android.widget.TextView)?.let { com.iptvapp.util.AccentText.apply(it, start, end) }
                TAG_ACCENT_DOT -> v.background = accentDot(start, end)
                TAG_TOGGLE -> (v as? android.widget.CompoundButton)?.let { toggle ->
                    androidx.core.widget.CompoundButtonCompat.setButtonTintList(toggle, null)
                    toggle.buttonDrawable = rackToggleDrawable(fill, onAccent)
                }
                TAG_SEGMENT -> (v as? android.widget.RadioButton)?.let { segment ->
                    androidx.core.view.ViewCompat.setBackgroundTintList(segment, null)
                    segment.background = rackSegmentBackground(fill)
                    segment.setTextColor(segmentText)
                }
            }
            when (v) {
                is androidx.appcompat.widget.SwitchCompat -> {
                    v.trackDrawable = rackTrackDrawable(fill); v.trackTintList = null
                    v.thumbDrawable = rackThumbDrawable(onAccent); v.thumbTintList = null
                }
                is android.widget.Switch -> {
                    v.trackDrawable = rackTrackDrawable(fill); v.trackTintList = null
                    v.thumbDrawable = rackThumbDrawable(onAccent); v.thumbTintList = null
                }
                is android.widget.ProgressBar -> if (!v.isIndeterminate) {
                    v.progressDrawable = rackProgressDrawable(fill)
                    v.progressTintList = null
                    v.progressBackgroundTintList = null
                }
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) paint(v.getChildAt(i))
        }
        paint(root)
        if (root === binding.root) {
            navButtonViews.forEachIndexed { i, btn -> styleNavTab(btn, active = i == currentPanelIndex) }
        }
    }

    // The drawn background of a solid accent button: the accent (or gradient) fill, a light
    // outline under D-pad focus, grey while disabled (e.g. Refresh mid-refresh), and a ripple.
    private fun rackFillBackground(fill: IntArray, radius: Float): android.graphics.drawable.Drawable {
        fun shape(colors: IntArray?, solid: Int, stroke: Int?) = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = radius
            if (colors != null) {
                orientation = android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT
                this.colors = colors
            } else {
                setColor(solid)
            }
            if (stroke != null) setStroke(px(2), stroke)
        }
        val states = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), shape(null, getColor(R.color.rack_control_off), null))
            addState(intArrayOf(android.R.attr.state_focused), shape(fill, 0, getColor(R.color.rack_focus_ring)))
            addState(intArrayOf(), shape(fill, 0, null))
        }
        return android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33000000), states, shape(null, Color.WHITE, null)
        )
    }

    // A Switch's track: the accent (or gradient) when on, the grey square well when off. Same
    // shape and size as rack_switch_track.xml, which is only the first frame.
    private fun rackTrackDrawable(fill: IntArray) = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_checked), android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, fill
        ).apply { cornerRadius = px(5).toFloat(); setSize(px(56), px(30)) })
        addState(intArrayOf(), android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = px(5).toFloat()
            setColor(getColor(R.color.rack_control_off))
            setStroke(px(1), getColor(R.color.rack_control_edge))
            setSize(px(56), px(30))
        })
    }

    // A Switch's knob: black or white on the accent when on, grey when off. 22dp with 3dp / 4dp of
    // transparent inset, so the Switch's own width math (2 x thumb width) lands on the 56dp track —
    // same as rack_switch_thumb.xml.
    private fun rackThumbDrawable(onAccent: Int): android.graphics.drawable.Drawable {
        fun knob(color: Int) = android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = px(3).toFloat()
                setColor(color)
                setSize(px(22), px(22))
            }
        )).apply { setLayerInset(0, px(3), px(4), px(3), px(4)) }
        return android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), knob(onAccent))
            addState(intArrayOf(), knob(getColor(R.color.rack_knob_off)))
        }
    }

    // The same toggle for CheckBox-backed settings, as one drawable (track and knob together).
    private fun rackToggleDrawable(fill: IntArray, onAccent: Int): android.graphics.drawable.Drawable {
        fun toggle(track: IntArray, edge: Int?, knob: Int, knobAtEnd: Boolean) = android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, track
            ).apply {
                cornerRadius = px(5).toFloat()
                if (edge != null) setStroke(px(1), edge)
                setSize(px(56), px(30))
            },
            android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = px(3).toFloat()
                setColor(knob)
            }
        )).apply {
            setLayerGravity(1, (if (knobAtEnd) android.view.Gravity.END else android.view.Gravity.START) or android.view.Gravity.CENTER_VERTICAL)
            setLayerInset(1, px(4), 0, px(4), 0)
            setLayerSize(1, px(22), px(22))
        }
        val off = getColor(R.color.rack_control_off)
        return android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), toggle(fill, null, onAccent, knobAtEnd = true))
            addState(intArrayOf(), toggle(
                intArrayOf(off, off), getColor(R.color.rack_control_edge),
                getColor(R.color.rack_knob_off), knobAtEnd = false
            ))
        }
    }

    // One segment's background: the accent (or gradient) when chosen, a lifted fill under D-pad
    // focus or a press, nothing otherwise. The focus outline is the segment's foreground
    // (rack_segment_focus.xml), so swapping this never touches it.
    private fun rackSegmentBackground(fill: IntArray) = android.graphics.drawable.StateListDrawable().apply {
        val radius = px(4).toFloat()
        addState(intArrayOf(android.R.attr.state_checked), android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, fill
        ).apply { cornerRadius = radius })
        addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = radius; setColor(getColor(R.color.rack_focus_fill))
        })
        addState(intArrayOf(android.R.attr.state_pressed), android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = radius; setColor(getColor(R.color.rack_pressed))
        })
    }

    // The EPG refresh bar: a grey track with the accent (or gradient) revealed as it fills.
    private fun rackProgressDrawable(fill: IntArray): android.graphics.drawable.Drawable {
        val radius = px(2).toFloat()
        return android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = radius; setColor(getColor(R.color.rack_control_off))
            },
            android.graphics.drawable.ClipDrawable(
                android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, fill
                ).apply { cornerRadius = radius },
                android.view.Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL
            )
        )).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }
    }

    // The status strip's (and a provider card's) ACTIVE dot: the accent — or the gradient, on a
    // diagonal — with a soft halo standing in for a glow.
    private fun accentDot(start: Int, end: Int?): android.graphics.drawable.Drawable {
        val inset = px(2)
        val stops = intArrayOf(start, end ?: start)
        return android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                stops.map { Color.argb(70, Color.red(it), Color.green(it), Color.blue(it)) }.toIntArray()
            ).apply { shape = android.graphics.drawable.GradientDrawable.OVAL },
            android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR, stops
            ).apply { shape = android.graphics.drawable.GradientDrawable.OVAL }
        )).apply { setLayerInset(1, inset, inset, inset, inset) }
    }

    // Toggle rows (tag toggleRow) are one D-pad / touch target: a click anywhere on the row flips
    // the Switch or toggle CheckBox inside it, which fires the same OnCheckedChangeListener that
    // tapping the toggle itself always did. The row also tells TalkBack it's a switch and whether
    // it's on, since the toggle inside is no longer focusable on its own.
    /**
     * "Let my phone pair with this device" (CarBoxPairing): only on the phone layout, since a TV
     * already accepts pairing. With it on, the helper line shows the address to type on the phone.
     */
    private fun setupCarBoxPairing() {
        if (isLargeScreenDevice() && !com.iptvapp.remote.CarBoxPairing.isEnabled(this)) {
            binding.rowCarBoxPairing.visibility = View.GONE
            return
        }
        fun describe(on: Boolean) {
            binding.textCarBoxPairing.text = if (!on) {
                "For a car box or tablet. While MKTV is open here, your phone pairs from its Remote screen (PICK TV). Leave off on your own phone."
            } else {
                val address = com.iptvapp.remote.CarBoxPairing.localAddress()
                "On. Open MKTV's home screen here, then on your phone tap the remote icon › PICK TV." +
                    (address?.let { " If this device isn't listed, choose \"Type the TV's address\" and enter $it." }
                        ?: " Connect this device to Wi-Fi or your phone's hotspot first.")
            }
        }
        val on = com.iptvapp.remote.CarBoxPairing.isEnabled(this)
        binding.switchCarBoxPairing.isChecked = on
        describe(on)
        binding.switchCarBoxPairing.setOnCheckedChangeListener { _, enabled ->
            com.iptvapp.remote.CarBoxPairing.setEnabled(this, enabled)
            describe(enabled)
        }
    }

    /**
     * Easy Mode (EasyMode): on opens the Easy home in place of everything open; off opens Full
     * MKTV's home. Only the presentation changes, so there is nothing to undo either way.
     */
    /**
     * Smart Channels show only while duplicates are combined: say so, and dim the rows that depend
     * on it, without changing either setting (choosing Smart Channels turns Combine on itself).
     */
    private fun updateGroupingDependency(combine: Boolean) {
        binding.tvGroupingNeedsCombine.visibility = if (combine) View.GONE else View.VISIBLE
        listOf(binding.rowSmartPreferred, binding.rowManageSmartChannels, binding.rowSmartBackup)
            .forEach { it.alpha = if (combine) 1f else 0.55f }
    }

    /** One entry point for the three ways to move or sync MKTV between devices, and which way each goes. */
    private fun showDeviceTransferGuide() {
        val options = arrayOf(
            "Easy Transfer: copy once, from this device to another, or apply a Setup Profile. You choose what goes; your provider login never does. The other device shows what will change and asks first.",
            "Sync with a TV over Wi-Fi: push this device's favorites and settings to a paired TV, or pull the TV's favorites here. Both on the same Wi-Fi.",
            "Cloud sync: favorites and watch history kept in step every day on devices with the same pairing code. Push or Pull sends now, one way."
        )
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Move or sync between devices")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> binding.rowEasyTransfer.performClick()
                    1 -> showSyncTvDialog()
                    else -> jumpToSettingSearchResult(SettingsSearch.Entry("", null, R.id.switchSyncEnabled))
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    /**
     * Controls that do nothing on this device are hidden, so the tabs and search agree: silent
     * self-update needs Android 12, and picture-in-picture is never entered on a TV or large screen.
     */
    private fun hideUnsupportedControls() {
        if (!SettingsSupport.silentSelfUpdate(android.os.Build.VERSION.SDK_INT)) {
            (binding.switchSilentSelfUpdate.parent as? View)?.visibility = View.GONE
        }
        if (!SettingsSupport.pictureInPicture(android.os.Build.VERSION.SDK_INT, isLargeScreenDevice())) {
            (binding.switchPipEnabled.parent as? View)?.visibility = View.GONE
        }
    }

    private fun setupEasyMode() {
        binding.switchEasyMode.isChecked = com.iptvapp.data.easy.EasyMode.isOn(this)
        binding.switchEasyMode.setOnCheckedChangeListener { _, on ->
            if (on == com.iptvapp.data.easy.EasyMode.isOn(this)) return@setOnCheckedChangeListener
            if (on) com.iptvapp.ui.easy.EasyHomeActivity.switchToEasy(this)
            else com.iptvapp.ui.easy.EasyHomeActivity.switchToFull(this)
            finish()
        }
    }

    private fun wireToggleRows(root: View) {
        if (root.tag == TAG_TOGGLE_ROW && root is ViewGroup) {
            val toggle = findCompoundButton(root) ?: return
            root.setOnClickListener { if (toggle.isEnabled) toggle.toggle() }
            androidx.core.view.ViewCompat.setAccessibilityDelegate(root, object : androidx.core.view.AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.isCheckable = true
                    info.isChecked = toggle.isChecked
                    info.className = android.widget.Switch::class.java.name
                }
            })
            return
        }
        if (root is ViewGroup) for (i in 0 until root.childCount) wireToggleRows(root.getChildAt(i))
    }

    private fun findCompoundButton(group: ViewGroup): android.widget.CompoundButton? {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is android.widget.CompoundButton) return child
            if (child is ViewGroup) findCompoundButton(child)?.let { return it }
        }
        return null
    }

    // Status lines that are empty most of the time (refresh status, speed-test result …) take no
    // room until they have something to say, instead of leaving a blank line in their row.
    private fun hideWhileEmpty(vararg views: android.widget.TextView) {
        views.forEach { tv ->
            tv.visibility = if (tv.text.isNullOrEmpty()) View.GONE else View.VISIBLE
            tv.addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) {
                    tv.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                }
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            })
        }
    }

    private fun openSubtitlesLabel(apiKey: String, username: String) = when {
        apiKey.isBlank() -> "Off"
        username.isBlank() -> "Key saved"
        else -> username
    }

    /** A free key from opensubtitles.com/consumers. The password stays on this device. */
    private fun showOpenSubtitlesDialog() {
        lifecycleScope.launch {
            val keyInput = android.widget.EditText(this@SettingsActivity).apply {
                hint = "API key"
                setText(prefs.opensubtitlesApiKey.first())
                isSingleLine = true
            }
            val userInput = android.widget.EditText(this@SettingsActivity).apply {
                hint = "Username, optional"
                setText(prefs.opensubtitlesUsername.first())
                isSingleLine = true
            }
            val passInput = android.widget.EditText(this@SettingsActivity).apply {
                hint = "Password, optional"
                setText(prefs.opensubtitlesPassword.first())
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                isSingleLine = true
            }
            val form = android.widget.LinearLayout(this@SettingsActivity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                val pad = (20 * resources.displayMetrics.density).toInt()
                setPadding(pad, 0, pad, 0)
                val field = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                )
                addView(keyInput, field)
                addView(userInput, android.widget.LinearLayout.LayoutParams(field))
                addView(passInput, android.widget.LinearLayout.LayoutParams(field))
            }
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("OpenSubtitles")
                .setMessage("A free key from opensubtitles.com/consumers. The key can search and download a few subtitles a day. A username uses your own allowance. A subtitle file on this device needs neither.")
                .setView(form)
                .setPositiveButton("Save") { _, _ ->
                    lifecycleScope.launch {
                        prefs.setOpenSubtitlesAccount(
                            keyInput.text.toString(),
                            userInput.text.toString(),
                            passInput.text.toString()
                        )
                        binding.tvOpenSubtitlesValue.text = openSubtitlesLabel(
                            prefs.opensubtitlesApiKey.first(),
                            prefs.opensubtitlesUsername.first()
                        )
                    }
                }
                .setNeutralButton("Clear") { _, _ ->
                    lifecycleScope.launch {
                        prefs.setOpenSubtitlesAccount("", "", "")
                        binding.tvOpenSubtitlesValue.text = "Off"
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    // Subtitle styling (size/offset/bold/colors/outline) previously only existed on TV
    // Settings — the phone had no way to customize subtitle appearance at all, even though
    // playback already reads/applies these same PreferencesManager fields.
    private fun setupSubtitleSettings() {
        lifecycleScope.launch {
            binding.tvSubtitleAppearanceValue.text = SubtitleAppearance.summary(prefs.subtitleStyle.first())
        }
        binding.rowSubtitleAppearance.setOnClickListener {
            SubtitleAppearance.show(this, prefs) { binding.tvSubtitleAppearanceValue.text = SubtitleAppearance.summary(it) }
        }
        binding.rowOpenSubtitles.setOnClickListener { showOpenSubtitlesDialog() }
    }

    /** Channel Tuning Engine: one choice that sets the player's four tuning knobs (TuningProfile). */
    private fun showTuningEngineDialog() {
        lifecycleScope.launch {
            val profiles = com.iptvapp.data.local.TuningProfile.entries
            val current = prefs.tuningProfile.first()
            val labels = profiles.map { p ->
                android.text.SpannableStringBuilder(p.title).apply {
                    append("\n")
                    val from = length
                    append(p.description)
                    setSpan(android.text.style.RelativeSizeSpan(0.8f), from, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(android.text.style.ForegroundColorSpan(androidx.core.content.ContextCompat.getColor(this@SettingsActivity, R.color.rack_text_secondary)), from, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }.toTypedArray<CharSequence>()
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle(if (current == null) "Channel tuning engine (now: Custom)" else "Channel tuning engine")
                .setSingleChoiceItems(labels, current?.let { profiles.indexOf(it) } ?: -1) { dialog, which ->
                    val chosen = profiles[which]
                    lifecycleScope.launch(kotlinx.coroutines.NonCancellable) {
                        prefs.setTuningProfile(chosen)
                        binding.tvTuningEngineValue.text = com.iptvapp.data.local.TuningProfile.label(chosen)
                    }
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    /** Two steps, so a stray OK on the remote can't wipe every favorite. */
    private fun confirmClearFavoriteChannels() {
        lifecycleScope.launch {
            val count = db.channelDao().countAllFavorites() // same rows clearAllFavorites() clears, hidden ones too
            if (count == 0) {
                Toast.makeText(this@SettingsActivity, "You have no favorite channels on your primary provider", Toast.LENGTH_SHORT).show()
                return@launch
            }
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Clear favorite channels?")
                .setMessage("This removes all $count favorite channels on your primary provider. Favorites on other providers, folders, and movie and series favorites stay.\n\nTip: back up first, under Backup & restore.")
                .setPositiveButton("Continue") { _, _ ->
                    AlertDialog.Builder(this@SettingsActivity)
                        .setTitle("Are you sure?")
                        .setMessage("$count favorite channels will be removed. This can't be undone.")
                        .setPositiveButton("Clear $count favorites") { _, _ ->
                            lifecycleScope.launch {
                                db.channelDao().clearAllFavorites()
                                Toast.makeText(this@SettingsActivity, "Favorites cleared", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setNegativeButton("Keep them", null)
                        .show()
                        .getButton(android.content.DialogInterface.BUTTON_NEGATIVE)?.requestFocus()
                }
                .setNegativeButton("Cancel", null)
                .show()
                .getButton(android.content.DialogInterface.BUTTON_NEGATIVE)?.requestFocus()
        }
    }

    // A disclosure row: clicking it shows / hides the rows under it, and its chevron turns to
    // point up while they're showing.
    private fun wireCollapsible(headerId: Int, bodyId: Int, chevronId: Int) {
        val header  = findViewById<View>(headerId)   ?: return
        val body    = findViewById<View>(bodyId)     ?: return
        val chevron = findViewById<View>(chevronId)  ?: return
        chevron.rotation = if (body.visibility == View.VISIBLE) 180f else 0f
        header.setOnClickListener {
            val expanding = body.visibility == View.GONE
            body.visibility = if (expanding) View.VISIBLE else View.GONE
            chevron.animate().rotation(if (expanding) 180f else 0f).setDuration(150).start()
        }
    }

    // Only two things still open and close in the Rack layout; everything else is always shown.
    private fun setupCollapsibleCards() {
        wireCollapsible(R.id.hdrEpgUrl,   R.id.bodyEpgUrl,   R.id.chevEpgUrl)
        wireCollapsible(R.id.hdrLanguage, R.id.bodyLanguage, R.id.chevLanguage)
    }

    // D-pad with the tabs across the top: Down from a tab goes to the first setting of its panel
    // (not whatever happens to sit geometrically below the tab), and Back from inside a panel
    // returns to its tab. Everything else — Left / Right between the two columns on a wide
    // screen, Up from the top of a panel back to the tabs — is plain focus search.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val inContent = panelViews[currentPanelIndex].hasFocus()
            val inNav = binding.settingsNavRail.hasFocus()
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN -> if (inNav) {
                    focusFirstInCurrentPanel()
                    return true
                }
                KeyEvent.KEYCODE_BACK -> if (inContent) {
                    navButtonViews[currentPanelIndex].requestFocus()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    // ─── Swipe between tabs ─────────────────────────────────────────────────
    // A sideways swipe anywhere over the panels moves to the next / previous tab (Recordings is
    // skipped — it opens its own screen, it isn't a panel). Watched at the Activity level so it
    // works over any row; once a drag is clearly sideways the rows under the finger get a CANCEL,
    // so a swipe never also taps a toggle or button. Vertical drags are left to the ScrollView,
    // and the tab row and Quick bar (which scroll sideways themselves) aren't swipe areas.
    private var swipeDownX = 0f
    private var swipeDownY = 0f
    private var swipeTracking = false
    private var swiping = false

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                swipeDownX = ev.rawX
                swipeDownY = ev.rawY
                swiping = false
                val panels = binding.sectionPlayback.parent as View
                val loc = IntArray(2).also { panels.getLocationOnScreen(it) }
                swipeTracking = ev.rawX >= loc[0] && ev.rawX < loc[0] + panels.width &&
                    ev.rawY >= loc[1] && ev.rawY < loc[1] + panels.height
            }
            android.view.MotionEvent.ACTION_MOVE -> if (swipeTracking && !swiping) {
                val dx = Math.abs(ev.rawX - swipeDownX)
                val dy = Math.abs(ev.rawY - swipeDownY)
                if (dx > slop * 2 && dx > dy * 1.5f) {
                    swiping = true
                    val cancel = android.view.MotionEvent.obtain(ev).apply { action = android.view.MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                } else if (dy > slop) {
                    swipeTracking = false
                }
            }
            android.view.MotionEvent.ACTION_UP -> if (swiping) {
                swiping = false
                swipeTracking = false
                val dx = ev.rawX - swipeDownX
                if (Math.abs(dx) > px(64)) swipeToNextTab(fromRight = dx < 0)
                return true
            }
            android.view.MotionEvent.ACTION_CANCEL -> { swiping = false; swipeTracking = false }
        }
        if (swiping) return true
        return super.dispatchTouchEvent(ev)
    }

    private fun swipeToNextTab(fromRight: Boolean) {
        // As the tabs stand on screen, which isn't the panels' own order (see panelViews).
        val rail = binding.headerRoost.parent as ViewGroup
        val order = navButtonViews.indices.sortedBy { rail.indexOfChild(navButtonViews[it]) }
        val index = order.getOrNull(order.indexOf(currentPanelIndex) + if (fromRight) 1 else -1) ?: return
        navButtonViews[index].performClick()
        val tab = navButtonViews[index]
        binding.settingsNavRail.smoothScrollTo((tab.left - px(48)).coerceAtLeast(0), 0)
        // The new panel slides in a little from the side it came from.
        val panel = panelViews[index]
        panel.translationX = (if (fromRight) 1 else -1) * px(48).toFloat()
        panel.alpha = 0f
        panel.animate().translationX(0f).alpha(1f).setDuration(180).start()
    }

    private fun focusFirstInCurrentPanel() {
        val panel = panelViews[currentPanelIndex]
        val first = firstFocusableIn(panel)
        if (first != null) first.requestFocus() else panel.requestFocus()
    }

    // First focusable view under [view] in layout order, skipping anything hidden (a view inside a
    // GONE parent reports itself VISIBLE, so a closed disclosure row's contents have to be skipped
    // at the parent). Rows count too — a toggle row is itself the focus target.
    private fun firstFocusableIn(view: View): View? {
        if (view !is ViewGroup) return null
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            if (child.isFocusable && child.isEnabled) return child
            firstFocusableIn(child)?.let { return it }
        }
        return null
    }

    private fun setupBackupRestore() {
        binding.btnBackupSettings.setOnClickListener { backupSettings() }
        binding.btnRestoreSettings.setOnClickListener { showRestoreDialog() }
        binding.btnSyncTvSettings.setOnClickListener { showSyncTvDialog() }
        binding.btnSendDebugReport.setOnClickListener { sendDebugReport() }
        binding.btnProviderHealth.setOnClickListener { showProviderHealthDialog() }
        binding.btnDataUsage.setOnClickListener { showDataUsageDialog() }
        binding.btnWatchStats.setOnClickListener { startActivity(android.content.Intent(this, com.iptvapp.ui.stats.WatchStatsActivity::class.java)) }
        binding.btnBandwidthBudget.setOnClickListener { showBandwidthBudgetDialog() }
        binding.btnProviderWeather.setOnClickListener { showProviderWeatherDialog() }
        binding.btnLanExport.setOnClickListener { showLanExportDialog() }
        binding.btnReceiveCast.setOnClickListener { showReceiveCastDialog() }
        binding.btnManageBackups.setOnClickListener { showManageBackupsDialog() }

        lifecycleScope.launch {
            binding.switchCrashReporting.isChecked = prefs.crashReportingEnabled.first()
        }
        binding.switchCrashReporting.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch {
                prefs.setCrashReportingEnabled(isChecked)
                com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().setCrashlyticsCollectionEnabled(isChecked)
            }
        }

        lifecycleScope.launch {
            binding.switchCommunityHealthSharing.isChecked = prefs.communityHealthSharingEnabled.first()
        }
        binding.switchCommunityHealthSharing.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch { prefs.setCommunityHealthSharingEnabled(isChecked) }
        }

        lifecycleScope.launch {
            val enabled = prefs.autoBackupEnabled.first()
            binding.switchAutoBackup.isChecked = enabled
            updateAutoBackupPathLabel(enabled)
        }
        binding.switchAutoBackup.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch {
                prefs.setAutoBackupEnabled(isChecked)
                if (isChecked) scheduleAutoBackup() else cancelAutoBackup()
                updateAutoBackupPathLabel(isChecked)
            }
        }

        lifecycleScope.launch {
            binding.switchVodAutoPreview.isChecked = prefs.vodAutoPreviewEnabled.first()
        }
        binding.switchVodAutoPreview.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch { prefs.setVodAutoPreviewEnabled(isChecked) }
        }

        lifecycleScope.launch {
            binding.switchLiveChannelPreview.isChecked = prefs.liveChannelPreviewEnabled.first()
        }
        binding.switchLiveChannelPreview.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch { prefs.setLiveChannelPreviewEnabled(isChecked) }
        }
        lifecycleScope.launch {
            binding.switchDataSaver.isChecked = prefs.dataSaverEnabled.first()
        }
        binding.switchDataSaver.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch { prefs.setDataSaverEnabled(isChecked) }
        }

        lifecycleScope.launch {
            binding.switchNewEpisodeNotifications.isChecked = prefs.newEpisodeNotificationsEnabled.first()
        }
        binding.switchNewEpisodeNotifications.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch {
                prefs.setNewEpisodeNotificationsEnabled(isChecked)
                if (isChecked) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        androidx.core.content.ContextCompat.checkSelfPermission(this@SettingsActivity, android.Manifest.permission.POST_NOTIFICATIONS)
                            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        newEpisodeNotifPermLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    }
                    scheduleNewEpisodeCheck()
                } else {
                    cancelNewEpisodeCheck()
                }
            }
        }
    }

    private fun scheduleNewEpisodeCheck() {
        val request = PeriodicWorkRequestBuilder<NewEpisodeCheckWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build())
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            NewEpisodeCheckWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
        Toast.makeText(this, "New episode notifications scheduled daily", Toast.LENGTH_SHORT).show()
    }

    private fun cancelNewEpisodeCheck() {
        WorkManager.getInstance(this).cancelUniqueWork(NewEpisodeCheckWorker.WORK_NAME)
        Toast.makeText(this, "New episode notifications disabled", Toast.LENGTH_SHORT).show()
    }

    private fun updateAutoBackupPathLabel(enabled: Boolean) {
        binding.tvAutoBackupPath.text = if (enabled) "Saved privately to app storage (weekly)" else ""
    }

    private fun scheduleAutoBackup() {
        val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(7, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder()
                .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                .build())
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            AutoBackupWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
        Toast.makeText(this, "Auto backup scheduled weekly", Toast.LENGTH_SHORT).show()
    }

    private fun cancelAutoBackup() {
        WorkManager.getInstance(this).cancelUniqueWork(AutoBackupWorker.WORK_NAME)
        Toast.makeText(this, "Auto backup disabled", Toast.LENGTH_SHORT).show()
    }

    private fun scheduleAutoSync() {
        val request = PeriodicWorkRequestBuilder<com.iptvapp.worker.SyncWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build())
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            com.iptvapp.worker.SyncWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
        Toast.makeText(this, "Auto sync scheduled daily", Toast.LENGTH_SHORT).show()
    }

    private fun cancelAutoSync() {
        WorkManager.getInstance(this).cancelUniqueWork(com.iptvapp.worker.SyncWorker.WORK_NAME)
    }

    // Login credentials, EPG/playback settings, and show/hide tab toggles are always included —
    // a backup missing the login is useless, and these are tiny/never worth excluding. Everything
    // else is optional so a user who only wants a lightweight settings-only backup (or wants to
    // deliberately leave watch history off a file they're about to share) can skip it — the
    // restore side already treats every one of these fields as independently optional (see
    // applyBackupJson), so any combination here restores safely.
    private data class BackupScope(
        val favorites: Boolean = true,
        val watchHistory: Boolean = true,
        val extraProviders: Boolean = true,
        val subtitleStyle: Boolean = true
    ) {
        val isFullBackup get() = favorites && watchHistory && extraProviders && subtitleStyle
    }

    private fun showBackupScopeDialog(onScopeChosen: (BackupScope) -> Unit) {
        val labels = arrayOf(
            "Favorites & folders",
            "Watch history & resume progress",
            "Extra providers & their favorites",
            "Subtitle style"
        )
        val checked = booleanArrayOf(true, true, true, true)
        AlertDialog.Builder(this)
            .setTitle("What to include")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("Continue") { _, _ ->
                onScopeChosen(BackupScope(
                    favorites = checked[0],
                    watchHistory = checked[1],
                    extraProviders = checked[2],
                    subtitleStyle = checked[3]
                ))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun backupSettings() {
        showBackupScopeDialog { scope ->
            pendingBackupScope = scope
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            com.iptvapp.util.FilePicker.open(this, createBackupLauncher, "MKTV_backup_$timestamp.json", "Quick Backup saves it inside MKTV instead.")
        }
    }

    // Stashed between showBackupScopeDialog's callback and createBackupLauncher's own callback
    // (writeBackupToUri) — the SAF file-create flow is itself async/callback-based, so the scope
    // can't just be a local variable passed straight through.
    private var pendingBackupScope = BackupScope()

    /** Same private, app-only folder AutoBackupWorker writes weekly snapshots into —
     * keeping manual quick-backups alongside them means one list shows the full history. */
    private fun privateBackupsDir(): File =
        File(getExternalFilesDir(null), "backups").apply { mkdirs() }

    // "Quick Backup Now" (from the Manage Backups list) always takes a full snapshot rather than
    // asking scope questions first — it's meant to be a fast, no-decisions safety net, unlike the
    // primary Backup button which explicitly asks what to include.
    //
    // Filename prefix is deliberately "MKTV_manual_", NOT "MKTV_backup_" (what AutoBackupWorker
    // uses) — they used to share the same prefix, which meant AutoBackupWorker's own 5-newest
    // retention prune (keeps only the 5 most recent MKTV_backup_*.json files, deleting the rest)
    // couldn't tell a manual snapshot apart from its own weekly ones. Any time the account had
    // built up more than 5 total backups across both, the next scheduled auto-backup run would
    // silently delete a manual backup the user had deliberately kept, with no warning. Separate
    // prefixes give each its own independent retention scope.
    private suspend fun quickBackupNow() {
        try {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val file = File(privateBackupsDir(), "MKTV_manual_$timestamp.json")
            val body = buildBackupJson(BackupScope()).toString(2)
            withContext(Dispatchers.IO) { file.writeText(body) }
            Toast.makeText(this, "Backup saved on this device", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Backup failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun showManageBackupsDialog() {
        val files = privateBackupsDir().listFiles { f -> f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
        val dateFmt = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
        val totalSizeLabel = formatBackupBytes(files.sumOf { it.length() })
        val labels = arrayOf("+ Quick Backup Now") +
            files.map { f ->
                val kind = if (f.name.startsWith("MKTV_manual_")) "Manual" else "Auto"
                "${dateFmt.format(Date(f.lastModified()))}  •  $kind  •  ${formatBackupBytes(f.length())}"
            }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Backups on This Device (${files.size}, $totalSizeLabel)")
            .setItems(labels) { _, which ->
                if (which == 0) {
                    lifecycleScope.launch { quickBackupNow(); showManageBackupsDialog() }
                } else {
                    showBackupFileActionDialog(files[which - 1])
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun formatBackupBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return "%.1f KB".format(kb)
        return "%.1f MB".format(kb / 1024.0)
    }

    // Parses just enough of the file to answer "what's actually in this?" without going
    // through the full applyBackupJson restore path — restoring previously required blindly
    // trusting a generic "this will overwrite your login, favorites, and settings" message with
    // no indication of what the file actually contained (how many favorites, whether extra
    // providers were included, etc.) until after committing to the restore.
    private fun backupContentSummary(file: File): String = try {
        val json = org.json.JSONObject(file.readText())
        val parts = mutableListOf<String>()
        json.optString("serverUrl", "").takeIf { it.isNotBlank() }?.let { parts.add("Login: $it") }
        json.optJSONArray("favoriteChannelIds")?.length()?.takeIf { it > 0 }?.let { parts.add("$it favorite channel${if (it == 1) "" else "s"}") }
        json.optJSONArray("extraServers")?.length()?.takeIf { it > 0 }?.let { parts.add("$it extra provider${if (it == 1) "" else "s"}") }
        json.optJSONArray("mergedFavorites")?.length()?.takeIf { it > 0 }?.let { parts.add("$it other-provider favorites") }
        json.optJSONObject("vodProgress")?.length()?.takeIf { it > 0 }?.let { parts.add("$it movie${if (it == 1) "" else "s"} in progress") }
        json.optJSONObject("seriesProgress")?.length()?.takeIf { it > 0 }?.let { parts.add("$it show${if (it == 1) "" else "s"} in progress") }
        if (parts.isEmpty()) "Settings only (no favorites/providers/progress in this file)" else parts.joinToString("\n") { "• $it" }
    } catch (e: Exception) {
        "Couldn't read this backup's contents: ${e.message}"
    }

    private fun showBackupFileActionDialog(file: File) {
        val dateFmt = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
        AlertDialog.Builder(this)
            .setTitle(dateFmt.format(Date(file.lastModified())))
            .setItems(arrayOf("Restore this backup", "Share / export a copy", "Delete")) { _, which ->
                when (which) {
                    0 -> AlertDialog.Builder(this)
                        .setTitle("Restore this backup?")
                        .setMessage("This will overwrite your current login, favorites, and settings with:\n\n${backupContentSummary(file)}")
                        .setPositiveButton("Restore") { _, _ -> lifecycleScope.launch { restoreBackupFromFile(file) } }
                        .setNegativeButton("Cancel", null)
                        .show()
                    1 -> shareBackupFile(file)
                    2 -> {
                        file.delete()
                        Toast.makeText(this, "Backup deleted", Toast.LENGTH_SHORT).show()
                        showManageBackupsDialog()
                    }
                }
            }
            .show()
    }

    private fun shareBackupFile(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.provider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share backup"))
    }

    private suspend fun writeBackupToUri(uri: Uri) {
        try {
            val body = buildBackupJson(pendingBackupScope).toString(2)
            withContext(Dispatchers.IO) {
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(body.toByteArray()) }
                    ?: throw IllegalStateException("Could not open output stream")
                // Some DocumentsProvider implementations (certain file managers/Downloads
                // providers) have silently left behind a 0-byte file on write failure in the
                // past with no exception thrown — read it back so "Backup saved" is never shown
                // for a file that would fail to restore.
                val written = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (written == null || written.isEmpty()) {
                    throw IllegalStateException("file wrote empty, try a different save location")
                }
            }
            val suffix = if (pendingBackupScope.isFullBackup) "" else " (partial — some categories skipped)"
            binding.tvBackupStatus.text = "✓ Backup saved$suffix"
            Toast.makeText(this, "Backup saved$suffix", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Backup failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun showProviderHealthDialog() {
        Toast.makeText(this, "Checking providers…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val report = com.iptvapp.util.ProviderHealth.build(this@SettingsActivity, db, prefs)

            // Every provider: answering now, plus its channels' history from feed scores (starts,
            // tune time, stalls, recent failures), when its list was synced and how far its guide runs.
            val now = System.currentTimeMillis()
            val providers = try { repository.providerDashboard() } catch (e: Exception) { com.iptvapp.util.rethrowIfCancelled(e); emptyList() }
            val providersText = providers.joinToString("\n\n") { p ->
                com.iptvapp.util.ProviderDashboard.providerBlock(
                    name = p.nickname,
                    isPrimary = p.serverIndex == -1,
                    reachable = p.reachable,
                    responseMs = p.responseMs,
                    error = p.error,
                    feeds = p.feeds,
                    catalogRefreshedAt = p.catalogRefreshedAt,
                    guideEnd = p.guideEndsAt,
                    nowMs = now,
                )
            }

            val message = providersText +
                "\n\n— This device, last 24 h —\n" +
                "Playback errors: ${report.stallsLast24h} · automatic retries: ${report.retriesLast24h}"

            val builder = AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Provider Health")
                .setMessage(message)
                .setPositiveButton("Close", null)
            if (report.worstChannels.isNotEmpty()) {
                builder.setNeutralButton("Least Reliable Channels") { _, _ ->
                    showWorstChannelsDialog(report.worstChannels)
                }
            }
            builder.show()
        }
    }

    /** Shows this calendar month's network usage per provider — see BandwidthUsageEntity kdoc
     * for how it's recorded. Only providers with an actual recorded row are listed (a provider
     * never played this month has nothing to show, rather than a misleading "0 B" row). */
    private fun showDataUsageDialog() {
        lifecycleScope.launch {
            val yearMonth = java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US).format(java.util.Date())
            val usage = db.bandwidthUsageDao().getUsageForMonth(yearMonth)
            if (usage.isEmpty()) {
                AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("Data Usage — This Month")
                    .setMessage("No playback recorded yet this month.")
                    .setPositiveButton("Close", null)
                    .show()
                return@launch
            }
            val primaryNick = prefs.serverNickname.first().ifBlank { "Primary" }
            val extraNicks = prefs.getExtraServersWithNick().map { it.getOrElse(3) { "" } }
            val message = usage.joinToString("\n") { row ->
                val nick = if (row.serverIndex == -1) primaryNick
                    else extraNicks.getOrNull(row.serverIndex).takeUnless { it.isNullOrBlank() } ?: "Provider ${row.serverIndex + 1}"
                "$nick: ${com.iptvapp.util.RecordingFileUtils.formatBytes(row.bytesTransferred)}"
            }
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Data Usage — This Month")
                .setMessage(message)
                .setPositiveButton("Close", null)
                .show()
        }
    }

    /** Feature C: Bandwidth Budget Mode — set (or clear) a single global monthly data cap in GB
     * across every provider combined. Warn-only: see BandwidthBudgetManager kdoc, no bitrate/
     * quality changes are ever made from this. 0/blank clears the cap. */
    /** Feature C: per-provider monthly data cap (GB) — presents one provider at a time via a
     * picker, then an EditText for that provider's cap, mirroring showDataUsageDialog's
     * per-provider granularity (primaryNick/extraNicks lookup). Caps are stored under
     * PreferencesManager's bandwidth_cap_gb_<serverIndex> key scheme; 0/blank disables the cap
     * for that provider. WARN-ONLY — see BandwidthBudgetManager, never touches playback quality. */
    private fun showBandwidthBudgetDialog() {
        lifecycleScope.launch {
            val primaryNick = prefs.serverNickname.first().ifBlank { "Primary" }
            val extraNicks = prefs.getExtraServersWithNick().map { it.getOrElse(3) { "" } }
            val providers = buildList {
                add(-1 to primaryNick)
                extraNicks.forEachIndexed { i, nick ->
                    add(i to (nick.takeUnless { it.isBlank() } ?: "Provider ${i + 1}"))
                }
            }
            val labels = providers.map { it.second }.toTypedArray()
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Monthly Data Cap — Choose Provider")
                .setItems(labels) { _, which ->
                    val (serverIndex, nick) = providers[which]
                    showBandwidthCapEditDialog(serverIndex, nick)
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun showBandwidthCapEditDialog(serverIndex: Int, nickname: String) {
        lifecycleScope.launch {
            val current = prefs.getBandwidthCapGb(serverIndex)
            val input = android.widget.EditText(this@SettingsActivity).apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setText(if (current > 0) current.toString() else "")
                hint = "e.g. 500"
            }
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("$nickname — Monthly Data Cap (GB)")
                .setMessage("Get warned at 80% and 100% of this cap for this provider only. This only shows a warning — video quality is never changed. Leave blank to disable.")
                .setView(input)
                .setPositiveButton("Save") { _, _ ->
                    val gb = input.text.toString().trim().toIntOrNull() ?: 0
                    lifecycleScope.launch { prefs.setBandwidthCapGb(serverIndex, gb) }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    /** Provider Health Weather Map — rolling hour-of-day view of playback error/rebuffer rate
     * per provider, built from ProviderHourlyStatsEntity (fed by the same PlayerActivity hook
     * that feeds Ghost Channel Radar's per-channel reliability). 100% local/Room, no Firestore. */
    private fun showProviderWeatherDialog() {
        lifecycleScope.launch {
            val providers = com.iptvapp.util.ProviderHealth.buildWeatherMap(db, prefs)
            if (providers.isEmpty()) {
                AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("Provider Health Weather Map")
                    .setMessage("No playback recorded yet — this fills in as you watch live TV.")
                    .setPositiveButton("Close", null)
                    .show()
                return@launch
            }
            val scroll = android.widget.ScrollView(this@SettingsActivity).apply {
                addView(com.iptvapp.util.ProviderHealth.buildWeatherMapView(this@SettingsActivity, providers))
            }
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Provider Health Weather Map")
                .setView(scroll)
                .setPositiveButton("Close", null)
                .show()
        }
    }

    private fun showWorstChannelsDialog(channels: List<com.iptvapp.util.ProviderHealth.ChannelScore>) {
        val labels = channels.map { "${it.name} — ${it.reliabilityPercent}%" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Least Reliable Channels")
            .setItems(labels) { _, which -> showChannelHealthActionDialog(channels[which]) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showChannelHealthActionDialog(channel: com.iptvapp.util.ProviderHealth.ChannelScore) {
        AlertDialog.Builder(this)
            .setTitle("${channel.name} — ${channel.reliabilityPercent}%")
            .setItems(arrayOf("Play This Channel", "Hide This Channel")) { _, which ->
                when (which) {
                    0 -> if (isLargeScreenDevice()) {
                        // The Shield (same Settings screen since v6.87) plays it full screen through
                        // the same signed link a TV home-screen card uses (TvHomeActivity checks it
                        // and builds the URL itself), not the phone home.
                        lifecycleScope.launch {
                            val entity = db.channelDao().getChannelById(channel.streamId)
                            if (entity == null) {
                                Toast.makeText(this@SettingsActivity, "That channel isn't available any more", Toast.LENGTH_SHORT).show()
                                return@launch
                            }
                            val link = com.iptvapp.tv.LauncherLinks.forChannel(this@SettingsActivity, prefs, entity)
                            startActivity(Intent(this@SettingsActivity, com.iptvapp.tv.LauncherPlayActivity::class.java).apply {
                                action = Intent.ACTION_VIEW
                                data = android.net.Uri.parse(link)
                            })
                            finish()
                        }
                    } else {
                        startActivity(Intent(this, com.iptvapp.ui.home.HomeActivity::class.java).apply {
                            putExtra(com.iptvapp.ui.home.HomeActivity.EXTRA_JUMP_TO_STREAM_ID, channel.streamId)
                        })
                        finish()
                    }
                    1 -> lifecycleScope.launch {
                        db.channelDao().setHidden(channel.streamId, true)
                        Toast.makeText(this@SettingsActivity, "${channel.name} hidden", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    /** Shows the LAN Export dialog: starts a local HTTP server serving the same debug bundle
     * sendDebugReport() sends to Discord, and displays a QR code + raw URL for another device on
     * the same WiFi to scan/type and download it in a browser. Server lifecycle is tied to the
     * dialog — starts when the dialog opens, stops on dismiss (covers both the user tapping away
     * and the Activity going down), whichever comes first. No timeout beyond that is needed since
     * dismiss already guarantees cleanup. */
    private fun showLanExportDialog() {
        val server = LanExportServer()
        val url = server.localUrl(this)
        if (url == null) {
            Toast.makeText(this, "No local network connection found — connect to WiFi and try again", Toast.LENGTH_LONG).show()
            return
        }
        server.start {
            // bundleProvider runs on the server's accept thread, not the UI thread — DebugInfoCollector
            // itself needs a coroutine scope for its Flow.first() calls, so block here with runBlocking
            // since this is already off the main thread.
            kotlinx.coroutines.runBlocking { DebugInfoCollector.collect(this@SettingsActivity, db, prefs) }
        }

        val size = 500
        val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, size, size)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        for (x in 0 until size) for (y in 0 until size)
            bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)

        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
        }
        container.addView(android.widget.ImageView(this).apply { setImageBitmap(bitmap) })
        container.addView(android.widget.TextView(this).apply {
            text = url
            setPadding(0, 24, 0, 0)
            gravity = android.view.Gravity.CENTER
            setTextIsSelectable(true)
        })

        AlertDialog.Builder(this)
            .setTitle("LAN Export")
            .setMessage("Scan this code on another device connected to the same WiFi network to download a diagnostics bundle (no credentials included).")
            .setView(container)
            .setPositiveButton("Done", null)
            .setOnDismissListener { server.stop() }
            .show()
    }

    /**
     * "Send a link from your phone": a QR code opens a page on this device where a phone pastes
     * the guide link. Saved and refreshed exactly like typing it and pressing Save; the server
     * lives only while this dialog is open.
     */
    private fun showEpgImportDialog() {
        val server = com.iptvapp.util.EpgImportServer()
        var dialog: AlertDialog? = null
        val url = server.start(this) { received ->
            runOnUiThread {
                // Cancelled while the link was on its way: keep what was saved.
                if (isFinishing || isDestroyed || !server.isRunning) return@runOnUiThread
                binding.etEpgUrl.setText(received)
                lifecycleScope.launch {
                    prefs.setEpgUrl(received)
                    isLoadingSettings = true
                    binding.cbUseDefaultUsEpg.isChecked =
                        com.iptvapp.AppConstants.currentEpgUrl(received) == com.iptvapp.AppConstants.DEFAULT_US_EPG_URL
                    isLoadingSettings = false
                    Toast.makeText(this@SettingsActivity, "Guide link received. Downloading the guide…", Toast.LENGTH_LONG).show()
                    dialog?.dismiss()
                    startEpgRefresh()
                }
            }
        }
        if (url == null) {
            Toast.makeText(this, "Connect this device to Wi-Fi or Ethernet, then try again", Toast.LENGTH_LONG).show()
            return
        }
        val d = resources.displayMetrics.density
        val qrPx = (220 * d).toInt()
        val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, qrPx, qrPx)
        val bitmap = Bitmap.createBitmap(qrPx, qrPx, Bitmap.Config.ARGB_8888)
        for (x in 0 until qrPx) for (y in 0 until qrPx)
            bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)

        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            val pad = (20 * d).toInt()
            setPadding(pad, (8 * d).toInt(), pad, 0)
        }
        container.addView(android.widget.ImageView(this).apply {
            setImageBitmap(bitmap)
            contentDescription = "QR code to send a guide link from your phone"
            layoutParams = android.widget.LinearLayout.LayoutParams(qrPx, qrPx)
        })
        container.addView(android.widget.TextView(this).apply {
            text = listOf(
                "1. Point your phone's camera at the code",
                "2. Paste the guide link your provider sent you",
                "3. Tap Send to TV",
            ).joinToString(System.lineSeparator())
            textSize = 16f
            setLineSpacing(0f, 1.25f)
            setPadding(0, (16 * d).toInt(), 0, 0)
        })
        container.addView(android.widget.TextView(this).apply {
            text = "Your phone must be on the same Wi-Fi as this device."
            textSize = 13f
            alpha = 0.7f
            setPadding(0, (10 * d).toInt(), 0, 0)
        })

        // Settings closing with the dialog up (rotation, Home then killed): close the socket too.
        val closer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) { server.stop(); dialog?.dismiss() }
        }
        lifecycle.addObserver(closer)
        dialog = AlertDialog.Builder(this)
            .setTitle("Send a guide link from your phone")
            .setView(container)
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { server.stop(); lifecycle.removeObserver(closer) }
            .show()
    }

    /** Same "Receive a Cast" flow LoginActivity offers before login (see CastRelayManager kdoc)
     * — reachable here too since an already-logged-in device never sees that pre-login screen
     * again, and there's no reason your OWN second device (or anyone else's already-set-up
     * install) couldn't also be a cast receiver. castConsumed distinguishes "dialog dismissed
     * because playback started" from "dismissed by backing out", so the abandon-cleanup in
     * setOnDismissListener doesn't delete a session that's already mid-use. */
    private fun showReceiveCastDialog() {
        var castConsumed = false
        var sessionCode: String? = null
        lifecycleScope.launch {
            val code = try {
                castRelay.createSession()
            } catch (e: Exception) {
                Toast.makeText(this@SettingsActivity, "Couldn't start: ${e.message}", Toast.LENGTH_LONG).show()
                return@launch
            }
            sessionCode = code

            val size = 480
            val matrix = QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, size, size)
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            for (x in 0 until size) for (y in 0 until size)
                bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)

            val container = android.widget.LinearLayout(this@SettingsActivity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(48, 24, 48, 24)
            }
            container.addView(android.widget.ImageView(this@SettingsActivity).apply { setImageBitmap(bitmap) })
            container.addView(android.widget.TextView(this@SettingsActivity).apply {
                text = "Waiting for a stream to be cast here..."
                setPadding(0, 24, 0, 0)
                gravity = android.view.Gravity.CENTER
            })

            val dialog = AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Receive a Cast")
                .setView(container)
                .setNegativeButton("Cancel", null)
                .setOnDismissListener {
                    castListenerRegistration?.remove()
                    castListenerRegistration = null
                    if (!castConsumed) {
                        val abandonedCode = sessionCode
                        sessionCode = null
                        if (abandonedCode != null) lifecycleScope.launch { castRelay.endSession(abandonedCode) }
                    }
                }
                .show()

            castListenerRegistration = castRelay.listen(code) { payload ->
                castConsumed = true
                startActivity(Intent(this@SettingsActivity, com.iptvapp.ui.player.PlayerActivity::class.java).apply {
                    putExtra("stream_url", payload.url)
                    putExtra("stream_title", payload.title)
                    // Session stays open — PlayerActivity attaches its own listener (see
                    // attachCastSessionListener) so casting a different channel later doesn't
                    // require a brand new QR code, and owns ending the session on its own exit.
                    putExtra("cast_session_code", code)
                    // Carry the channel pack so the receiver can change channel on its own.
                    putExtra("cast_channels", com.iptvapp.sync.CastRelayManager.encodePack(payload.channels))
                })
                dialog.dismiss()
            }
        }
    }

    private fun sendDebugReport() {
        binding.btnSendDebugReport.isEnabled = false
        binding.btnSendDebugReport.text = "Collecting..."
        binding.tvReportStatus.text = "Collecting device info..."
        lifecycleScope.launch {
            try {
                val pInfo = packageManager.getPackageInfo(packageName, 0)
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val caps = cm.getNetworkCapabilities(cm.activeNetwork)
                val netType = when {
                    caps == null -> "No network"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WiFi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                    else -> "Unknown"
                }
                val channelCount = try { db.channelDao().getCount() } catch (_: Exception) { -1 }
                val favCount = try { db.channelDao().getFavoriteCount() } catch (_: Exception) { -1 }
                val vodCount = try { db.vodDao().getCount() } catch (_: Exception) { -1 }
                val seriesCount = try { db.seriesDao().getCount() } catch (_: Exception) { -1 }
                val epgCount = try { db.epgDao().getEpgCount() } catch (_: Exception) { -1 }
                val format = prefs.preferredFormat.first()
                val usaOnly = prefs.usaOnlyChannels.first()
                val serverUrl = try {
                    prefs.credentials.first().serverUrl.let { url ->
                        java.net.URI(url).let { "${it.host}:${it.port}" }
                    }
                } catch (_: Exception) { "unknown" }
                val lastRefresh = prefs.lastEpgRefreshTime.first().let { t ->
                    if (t == 0L) "Never"
                    else SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(t))
                }
                val autoRefreshHours = prefs.epgAutoRefreshHours.first()
                val autoRefreshStr = if (autoRefreshHours == 0) "Off" else "Every ${autoRefreshHours}h"
                val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                val memInfo = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
                val ramFree = "%.1f GB".format(memInfo.availMem / 1e9)
                val ramTotal = "%.1f GB".format(memInfo.totalMem / 1e9)
                val stat = android.os.StatFs(android.os.Environment.getDataDirectory().path)
                val storageFree = "%.1f GB".format(stat.availableBlocksLong * stat.blockSizeLong / 1e9)
                val dm = resources.displayMetrics
                val screen = "${dm.widthPixels}x${dm.heightPixels} (${dm.densityDpi}dpi)"
                val epgWorkState = try {
                    WorkManager.getInstance(this@SettingsActivity)
                        .getWorkInfosForUniqueWork(EpgRefreshWorker.UNIQUE_WORK_NAME).get()
                        .firstOrNull()?.state?.name ?: "None"
                } catch (_: Exception) { "Unknown" }
                binding.tvReportStatus.text = "Reading crash log & sending..."
                // Defense in depth: the crash handler already redacts before writing to disk,
                // but redact again here too in case anything else ever lands in this log.
                val crashLog = LogSanitizer.redactCredentials(IptvApplication.getCrashLog(this@SettingsActivity))
                val debugText = """
                    App: v${pInfo.versionName} (${pInfo.versionCodeCompat})
                    Device: ${Build.MANUFACTURER} ${Build.MODEL}
                    Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})
                    Screen: $screen
                    Network: $netType
                    RAM: $ramFree free / $ramTotal total
                    Storage: $storageFree free
                    Server: $serverUrl
                    Channels: $channelCount | Favorites: $favCount
                    VOD: $vodCount | Series: $seriesCount | EPG: $epgCount
                    Format: $format | USA Only: $usaOnly
                    Last EPG Refresh: $lastRefresh
                    Auto-refresh: $autoRefreshStr (missing guide only) | Manual: full
                    EPG Worker: $epgWorkState
                """.trimIndent()
                val fullDebug = debugText + "\n\n=== CRASH LOG ===\n" + crashLog
                val reportTitle = "Debug Report — v${pInfo.versionName} — ${Build.MODEL}"
                // Sent to our proxy, which holds the Discord webhook and posts the report there as
                // a text attachment (untruncated). The webhook used to be compiled into the APK,
                // where anyone who unpacked it could post to, edit or delete it.
                val reportUrl = AppConstants.REPORT_URL
                if (reportUrl == null) {
                    binding.tvReportStatus.text = "Reports aren't set up in this build"
                    return@launch
                }
                val payload = JSONObject()
                    .put("title", reportTitle)
                    .put("report", fullDebug)
                    .toString()
                    .toRequestBody("application/json".toMediaType())
                binding.tvReportStatus.text = "Sending report..."
                val code = withContext(Dispatchers.IO) {
                    OkHttpClient().newCall(Request.Builder().url(reportUrl).post(payload).build())
                        .execute().use { it.code }
                }
                binding.tvReportStatus.text = if (code in 200..299) "✓ Report sent" else "Send failed (HTTP $code)"
            } catch (e: Exception) {
                binding.tvReportStatus.text = "Error: ${e.message}"
            } finally {
                binding.btnSendDebugReport.text = "Send"
                binding.btnSendDebugReport.isEnabled = true
            }
        }
    }

    private fun refreshHiddenChannelsCount() {
        lifecycleScope.launch {
            val n = repository.getHiddenChannels().first().size + repository.getHiddenMergedChannels().first().size
            binding.tvHiddenChannelsValue.text = if (n == 0) "None" else "$n hidden"
        }
    }

    /** Every hidden channel (primary + other providers), ticked to unhide. Nothing else in the app
     * could unhide one, though the "hidden" toast has always said to come here. */
    private fun showHiddenChannelsDialog() {
        lifecycleScope.launch {
            val primary = repository.getHiddenChannels().first()
            val merged = repository.getHiddenMergedChannels().first()
            if (primary.isEmpty() && merged.isEmpty()) {
                Toast.makeText(this@SettingsActivity, "No hidden channels", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val primaryNick = prefs.serverNickname.first().ifBlank { "Primary" }
            val labels = (primary.map { "${it.name}  ·  $primaryNick" } +
                merged.map { "${it.name}  ·  ${it.serverNickname}" }).toTypedArray()
            val checked = BooleanArray(labels.size)
            suspend fun unhide(indices: List<Int>) {
                indices.forEach { idx ->
                    if (idx < primary.size) db.channelDao().setHidden(primary[idx].streamId, false)
                    else merged[idx - primary.size].let { repository.unhideMergedChannel(it.serverIndex, it.streamId) }
                }
                Toast.makeText(this@SettingsActivity, "${indices.size} channel${if (indices.size == 1) "" else "s"} unhidden", Toast.LENGTH_SHORT).show()
                refreshHiddenChannelsCount()
            }
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Hidden channels")
                .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
                .setPositiveButton("Unhide selected") { _, _ ->
                    val picked = checked.indices.filter { checked[it] }
                    if (picked.isNotEmpty()) lifecycleScope.launch { unhide(picked) }
                }
                .setNeutralButton("Unhide all") { _, _ -> lifecycleScope.launch { unhide(labels.indices.toList()) } }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun timeshiftMinutesLabel(minutes: Int) = when (minutes) {
        0 -> "Off"
        15 -> "15 minutes"
        60 -> "60 minutes"
        else -> "30 minutes"
    }

    private fun showFrameRateMatchDialog() {
        lifecycleScope.launch {
            val current = prefs.frameRateMatch.first()
            val values = intArrayOf(
                com.iptvapp.util.FrameRateMatch.OFF,
                com.iptvapp.util.FrameRateMatch.ON_DEMAND,
                com.iptvapp.util.FrameRateMatch.EVERYTHING,
            )
            val options = arrayOf(
                "Off",
                "Movies & series (recommended)",
                "Everything, including live TV",
            )
            val selIdx = values.indexOf(current).coerceAtLeast(0)
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Match frame rate")
                .setSingleChoiceItems(options, selIdx) { dialog, which ->
                    val mode = values[which]
                    lifecycleScope.launch {
                        prefs.setFrameRateMatch(mode)
                        binding.tvFrameRateMatchValue.text = com.iptvapp.util.FrameRateMatch.label(mode)
                    }
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun showPictureModeDialog() {
        lifecycleScope.launch {
            val current = prefs.pictureMode.first()
            val options = arrayOf("Auto", "Sports", "Movie", "Standard")
            val values = intArrayOf(
                com.iptvapp.util.PictureMode.AUTO,
                com.iptvapp.util.PictureMode.SPORTS,
                com.iptvapp.util.PictureMode.MOVIE,
                com.iptvapp.util.PictureMode.STANDARD
            )
            val selIdx = values.indexOf(current).coerceAtLeast(0)
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Picture")
                .setSingleChoiceItems(options, selIdx) { dialog, which ->
                    val mode = values[which]
                    lifecycleScope.launch {
                        prefs.setPictureMode(mode)
                        binding.tvPictureModeValue.text = com.iptvapp.util.PictureMode.label(mode)
                    }
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun showSportsModeDialog() {
        lifecycleScope.launch {
            val current = prefs.sportsMode.first()
            val options = arrayOf("Off", "Games", "All live TV")
            val values = intArrayOf(0, 1, 2)
            val selIdx = values.indexOf(current).coerceAtLeast(0)
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Sports mode")
                .setSingleChoiceItems(options, selIdx) { dialog, which ->
                    val mode = values[which]
                    lifecycleScope.launch {
                        prefs.setSportsMode(mode)
                        binding.tvSportsModeValue.text = com.iptvapp.util.SportsMode.settingLabel(mode)
                    }
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun favoriteTeamsLabel(stored: String): String {
        val teams = com.iptvapp.util.SportsMode.parseTeams(stored)
        return when (teams.size) {
            0 -> "None"
            1 -> teams[0]
            else -> "${teams.size} teams"
        }
    }

    private fun showFavoriteTeamsDialog() {
        lifecycleScope.launch {
            val stored = prefs.favoriteTeams.first()
            val teams = com.iptvapp.util.SportsMode.parseTeams(stored)
            if (teams.isEmpty()) {
                AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("Favorite teams")
                    .setMessage("None yet. On a game, pin the teams from the player. They show up here and as shortcuts on Sports.")
                    .setPositiveButton("OK", null)
                    .show()
                return@launch
            }
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Favorite teams")
                .setItems(teams.toTypedArray()) { _, which ->
                    val name = teams[which]
                    lifecycleScope.launch {
                        prefs.setFavoriteTeams(com.iptvapp.util.SportsMode.removeFavorite(stored, name))
                        binding.tvFavoriteTeamsValue.text = favoriteTeamsLabel(prefs.favoriteTeams.first())
                    }
                }
                .setNeutralButton("Clear all") { _, _ ->
                    lifecycleScope.launch {
                        prefs.setFavoriteTeams("")
                        binding.tvFavoriteTeamsValue.text = "None"
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun showSmartChoice(title: String, labels: List<String>, onPick: (Int) -> Unit) {
        val anchor = currentFocus
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(labels.toTypedArray()) { _, which -> onPick(which) }
            .setNegativeButton("Close", null)
            .setOnDismissListener { com.iptvapp.ui.smart.DialogFocus.restore(anchor) }
            .show()
    }

    private fun showTimeshiftDialog() {
        lifecycleScope.launch {
            val current = prefs.timeshiftMinutes.first()
            val options = arrayOf("Off", "15 minutes", "30 minutes", "60 minutes")
            val values = intArrayOf(0, 15, 30, 60)
            val selIdx = values.indexOf(current).coerceAtLeast(0)
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Timeshift")
                .setSingleChoiceItems(options, selIdx) { dialog, which ->
                    val minutes = values[which]
                    lifecycleScope.launch {
                        prefs.setTimeshiftMinutes(minutes)
                        binding.tvTimeshiftValue.text = timeshiftMinutesLabel(minutes)
                    }
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun reminderLeadTimeLabel(minutes: Int) = if (minutes <= 0) "At start time" else "$minutes min before"

    private suspend fun refreshShowAlertsValue() {
        val n = prefs.getShowAlertKeywords().size
        binding.tvShowAlertsValue.text = when (n) { 0 -> "Off"; 1 -> "1 word"; else -> "$n words" }
    }

    /** Show alerts (util/ShowAlerts): the words list — tap one to remove it, or add another. */
    private fun showShowAlertsDialog() {
        lifecycleScope.launch {
            val keywords = prefs.getShowAlertKeywords().toMutableList()
            val labels = (listOf("＋ Add a word or show") + keywords.map { "✕  $it" }).toTypedArray()
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle(if (keywords.isEmpty()) "Show alerts" else "Show alerts — tap a word to remove it")
                .setItems(labels) { _, which ->
                    if (which == 0) {
                        promptAddShowAlert(keywords)
                    } else {
                        lifecycleScope.launch {
                            keywords.removeAt(which - 1)
                            prefs.setShowAlertKeywords(keywords)
                            refreshShowAlertsValue()
                            showShowAlertsDialog()
                        }
                    }
                }
                .setNegativeButton("Done", null)
                .show()
        }
    }

    // Show alerts asked for notification permission (promptAddShowAlert): once allowed, run the
    // check the new word was promised.
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 4711 || grantResults.firstOrNull() != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        lifecycleScope.launch {
            val found = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.iptvapp.util.ShowAlerts.scan(applicationContext, db, prefs)
            }
            if (found > 0) Toast.makeText(this@SettingsActivity, "$found matching show(s) in the guide now", Toast.LENGTH_LONG).show()
        }
    }

    private fun promptAddShowAlert(current: List<String>) {
        val input = android.widget.EditText(this).apply {
            hint = "e.g. Yankees, Chicago P.D."
            isSingleLine = true
        }
        AlertDialog.Builder(this)
            .setTitle("Alert me about")
            .setMessage("You'll get a notification when a show with this in its title is in the guide in the next two days.")
            .setView(android.widget.FrameLayout(this).apply {
                val pad = (20 * resources.displayMetrics.density).toInt()
                setPadding(pad, 0, pad, 0)
                addView(input)
            })
            .setPositiveButton("Add") { _, _ ->
                val word = input.text.toString().trim()
                if (word.length < 3) {
                    Toast.makeText(this, "Use at least 3 letters", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    prefs.setShowAlertKeywords(current + word)
                    refreshShowAlertsValue()
                    if (!com.iptvapp.util.ShowAlerts.canNotify(this@SettingsActivity)) {
                        Toast.makeText(
                            this@SettingsActivity,
                            "Added — turn on notifications for MKTV to get show alerts",
                            Toast.LENGTH_LONG
                        ).show()
                        if (android.os.Build.VERSION.SDK_INT >= 33) {
                            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4711)
                        }
                        showShowAlertsDialog()
                        return@launch
                    }
                    // Check the guide that's already loaded right away, not at the next refresh.
                    val found = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.iptvapp.util.ShowAlerts.scan(applicationContext, db, prefs)
                    }
                    Toast.makeText(
                        this@SettingsActivity,
                        if (found > 0) "Added — $found matching show(s) in the guide now" else "Added — you'll be notified when it shows up",
                        Toast.LENGTH_LONG
                    ).show()
                    showShowAlertsDialog()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showReminderLeadTimeDialog() {
        lifecycleScope.launch {
            val current = prefs.reminderLeadMinutes.first()
            val options = arrayOf("At start time", "1 min before", "5 min before", "10 min before", "15 min before")
            val values = intArrayOf(0, 1, 5, 10, 15)
            val selIdx = values.indexOf(current).coerceAtLeast(0)
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Remind Me Lead Time")
                .setSingleChoiceItems(options, selIdx) { dialog, which ->
                    val minutes = values[which]
                    lifecycleScope.launch {
                        prefs.setReminderLeadMinutes(minutes)
                        binding.tvReminderLeadTimeValue.text = reminderLeadTimeLabel(minutes)
                    }
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun autoClearContinueWatchingLabel(days: Int) = if (days <= 0) "Never" else "After $days days"

    private fun showAutoClearContinueWatchingDialog() {
        lifecycleScope.launch {
            val current = prefs.autoClearContinueWatchingDays.first()
            val options = arrayOf("Never", "After 7 days", "After 30 days", "After 90 days")
            val values = intArrayOf(0, 7, 30, 90)
            val selIdx = values.indexOf(current).coerceAtLeast(0)
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Auto-Clear Continue Watching")
                .setSingleChoiceItems(options, selIdx) { dialog, which ->
                    val days = values[which]
                    lifecycleScope.launch {
                        prefs.setAutoClearContinueWatchingDays(days)
                        binding.tvAutoClearContinueWatchingValue.text = autoClearContinueWatchingLabel(days)
                        com.iptvapp.worker.BackgroundWork.applyContinueWatchingCleanup(this@SettingsActivity, days)
                    }
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun checkForUpdate() {
        binding.tvUpdateStatus.text = "Checking..."
        binding.btnCheckUpdate.isEnabled = false
        lifecycleScope.launch {
            try {
                val json = withContext(Dispatchers.IO) {
                    URL("https://raw.githubusercontent.com/Oliver29Klozoff/IPTV-Mj/main/version.json").readText()
                }
                val obj = JSONObject(json)
                val latestCode = obj.getInt("versionCode")
                val latestName = obj.getString("versionName")
                val apkUrl = obj.getString("apkUrl")
                val apkSha256 = obj.optString("apkSha256", "").takeIf { it.isNotBlank() }
                val installedCode = packageManager.getPackageInfo(packageName, 0).versionCodeCompat
                if (latestCode > installedCode) {
                    // version.json's "changelog" has always been published as a plain string,
                    // never a JSON array — optJSONArray() silently returns null for a string
                    // field, which meant this dialog always showed an empty "What's new" body.
                    // UpdateChecker.buildChangelog already has the correct array-or-string
                    // fallback (used by the automatic update popup) — reuse it here instead of
                    // re-duplicating (and re-breaking) the same logic.
                    val changelog = com.iptvapp.update.UpdateChecker(this@SettingsActivity).buildChangelog(obj)
                    binding.tvUpdateStatus.text = "v$latestName available"
                    AlertDialog.Builder(this@SettingsActivity)
                        .setTitle("MKTV $latestName Available")
                        .setMessage("What's new:\n\n$changelog")
                        .setPositiveButton("Update now") { _, _ -> downloadAndInstall(apkUrl, latestName, apkSha256) }
                        .setNegativeButton("Later", null)
                        .show()
                } else {
                    binding.tvUpdateStatus.text = "✓ Up to date (v$latestName)"
                }
            } catch (e: Exception) {
                binding.tvUpdateStatus.text = "Check failed — ${e.message}"
            } finally {
                binding.btnCheckUpdate.isEnabled = true
            }
        }
    }

    // Manual updates now go through the exact same UpdateChecker flow the automatic popup
    // uses: OkHttp download to app cache with a progress dialog, sha256 verification, install,
    // and deletion afterwards. The old DownloadManager-based path this replaces saved a
    // per-version APK into the app's external Downloads dir that nothing ever deleted, put a
    // download notification in the system tray, and choked on GitHub's S3 redirect chains
    // ("Download failed").
    private fun downloadAndInstall(apkUrl: String, versionName: String, expectedSha256: String?) {
        binding.tvUpdateStatus.text = "Downloading v$versionName..."
        com.iptvapp.update.UpdateChecker(this).downloadAndInstall(apkUrl, expectedSha256)
    }

    private fun showChangelog() {
        val installed = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
        if (!WhatsNew.show(this, installed)) Toast.makeText(this, "Changelog not available.", Toast.LENGTH_SHORT).show()
    }

    private fun loadSettings() {
        lifecycleScope.launch {
            isLoadingSettings = true
            try {
                val savedEpgUrl = com.iptvapp.AppConstants.currentEpgUrl(prefs.epgUrl.first())
                binding.etEpgUrl.setText(savedEpgUrl)
                binding.cbUseDefaultUsEpg.isChecked = (savedEpgUrl == com.iptvapp.AppConstants.DEFAULT_US_EPG_URL)
                when (prefs.preferredFormat.first()) {
                    "ts" -> binding.rbTs.isChecked = true
                    else -> binding.rbM3u8.isChecked = true
                }
                val savedAudioLang = prefs.preferredAudioLanguage.first()
                binding.spinnerAudioLanguage.setSelection(
                    languageOptions.indexOfFirst { it.second == savedAudioLang }.coerceAtLeast(0)
                )
                val savedSubLang = prefs.preferredSubtitleLanguage.first()
                binding.spinnerSubtitleLanguage.setSelection(
                    languageOptions.indexOfFirst { it.second == savedSubLang }.coerceAtLeast(0)
                )
                binding.tvOpenSubtitlesValue.text = openSubtitlesLabel(
                    prefs.opensubtitlesApiKey.first(),
                    prefs.opensubtitlesUsername.first()
                )
                binding.cbUsaOnlyChannels.isChecked = prefs.usaOnlyChannels.first()
                binding.cbEnglishOnlyMovies.isChecked = prefs.englishOnlyMovies.first()
                binding.cbProviderGroupOrder.isChecked = prefs.providerGroupOrder.first()
                binding.cbRoostHeadings.isChecked = binding.cbProviderGroupOrder.isChecked
                binding.switchForceTvMode.isChecked = isForceTvModeEnabled()
                binding.switchSilentSelfUpdate.isChecked = prefs.silentSelfUpdateEnabled.first()
                binding.cbShowMovies.isChecked = prefs.showMovies.first()
                binding.cbShowSeries.isChecked = prefs.showSeries.first()
                binding.cbShowWatching.isChecked = prefs.showWatching.first()
                binding.cbShowProviders.isChecked = prefs.showProviders.first()
                binding.tvAutoClearContinueWatchingValue.text = autoClearContinueWatchingLabel(prefs.autoClearContinueWatchingDays.first())
                when (prefs.externalPlayer.first()) {
                    "vlc"      -> binding.rbPlayerVlc.isChecked = true
                    "mxplayer" -> binding.rbPlayerMx.isChecked = true
                    "system"   -> binding.rbPlayerSystem.isChecked = true
                    else       -> binding.rbPlayerInternal.isChecked = true
                }
                when (prefs.epgAutoRefreshHours.first()) {
                    6    -> binding.rbAuto6.isChecked = true
                    12   -> binding.rbAuto12.isChecked = true
                    24   -> binding.rbAuto24.isChecked = true
                    else -> binding.rbAutoOff.isChecked = true
                }
                binding.switchSyncEnabled.isChecked = prefs.syncEnabled.first()
                binding.switchTunneledPlayback.isChecked = prefs.tunneledPlaybackEnabled.first()
                binding.switchDv7Fallback.isChecked = prefs.dv7FallbackEnabled.first()
                binding.switchAudioPassthroughFallback.isChecked = prefs.audioPassthroughFallbackEnabled.first()
                binding.switchAutoplayNextEpisode.isChecked = prefs.autoplayNextEpisodeEnabled.first()
                when (prefs.extraBufferingMode.first()) {
                    com.iptvapp.data.local.ExtraBuffering.AUTO -> binding.rbBufferAuto.isChecked = true
                    com.iptvapp.data.local.ExtraBuffering.OFF -> binding.rbBufferOff.isChecked = true
                    else -> binding.rbBufferOn.isChecked = true
                }
                binding.switchAutoBackupStream.isChecked = prefs.autoBackupStreamOnFreeze.first()
                binding.switchCombineDuplicates.isChecked = prefs.combineDuplicates.first()
                updateGroupingDependency(binding.switchCombineDuplicates.isChecked)
                binding.tvSmartChannelsValue.text = com.iptvapp.util.SmartChannels.displayLabel(prefs.smartChannelDisplay.first())
                binding.tvSmartBackupValue.text = com.iptvapp.util.SmartChannels.backupLabel(prefs.smartAutoBackup.first())
                binding.tvSmartPreferredValue.text = com.iptvapp.util.SmartChannels.preferLabel(prefs.smartPreferHealthy.first())
                binding.tvTimeshiftValue.text = timeshiftMinutesLabel(prefs.timeshiftMinutes.first())
                binding.tvPictureModeValue.text = com.iptvapp.util.PictureMode.label(prefs.pictureMode.first())
                binding.tvSportsModeValue.text = com.iptvapp.util.SportsMode.settingLabel(prefs.sportsMode.first())
                binding.tvFrameRateMatchValue.text = com.iptvapp.util.FrameRateMatch.label(prefs.frameRateMatch.first())
                binding.switchSeekPreview.isChecked = prefs.seekPreviewPictures.first()
                binding.switchSeekPreviewOneStream.isChecked = prefs.seekPreviewOneStream.first()
                // How the last provider picture went (this session), so a failure can be described.
                com.iptvapp.ui.player.ThumbnailPreviewManager.lastReport?.let {
                    binding.tvSeekPreviewReport.text = "Last try: $it"
                    binding.tvSeekPreviewReport.visibility = android.view.View.VISIBLE
                }
                binding.switchSportsScore.isChecked = prefs.sportsScoreOverlay.first()
                binding.tvFavoriteTeamsValue.text = favoriteTeamsLabel(prefs.favoriteTeams.first())
                binding.switchGameAlerts.isChecked = prefs.gameAlerts.first()
                binding.switchLiveScores.isChecked = prefs.liveScores.first()
                binding.tvTuningEngineValue.text = com.iptvapp.data.local.TuningProfile.label(prefs.tuningProfile.first())
                binding.tvReminderLeadTimeValue.text = reminderLeadTimeLabel(prefs.reminderLeadMinutes.first())
                refreshShowAlertsValue()
                binding.switchPipEnabled.isChecked = prefs.pipEnabled.first()
                val dohEnabled = prefs.dohEnabled.first()
                binding.cbDohEnabled.isChecked = dohEnabled
                binding.rgDohProvider.visibility = if (dohEnabled) android.view.View.VISIBLE else android.view.View.GONE
                when (prefs.dohProvider.first()) {
                    "google"  -> binding.rbDohGoogle.isChecked = true
                    "nextdns" -> binding.rbDohNextDns.isChecked = true
                    else      -> binding.rbDohCloudflare.isChecked = true
                }
                // Checked here: every swatch and picker below parses these. A bad saved value (old
                // build, restored backup) shows the default instead of crashing Settings.
                currentAccentColor = com.iptvapp.util.AccentColors.validOr(prefs.accentColor.first(), com.iptvapp.util.AccentColors.DEFAULT_HEX)
                currentAccentColorEnd = com.iptvapp.util.AccentColors.validOr(prefs.accentColorEnd.first(), "")
                // Also after a backup restore, which can bring a different base theme.
                prefs.baseTheme.first().let { saved ->
                    if (saved != currentBaseTheme) {
                        currentBaseTheme = saved
                        com.iptvapp.util.ThemeEngine.apply(this@SettingsActivity, binding.root, saved)
                    }
                }
                setupAccentPicker()
                // Also sets the Sort channels label, with its value in the accent.
                applyAccentToSettings()
                setupSubtitleSettings()
                updateLastRefreshText()
                updateCacheAgeText()
                binding.tvStatusFormat.text = prefs.preferredFormat.first().uppercase(Locale.US)
                binding.tvVersion.text = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
            } finally {
                isLoadingSettings = false
            }
        }
    }

    private fun startEpgRefresh() {
        lifecycleScope.launch {
            // A refresh you ask for is always the full one; the automatic one fills gaps.
            val request = OneTimeWorkRequestBuilder<EpgRefreshWorker>()
                .setInputData(workDataOf(EpgRefreshWorker.KEY_MISSING_ONLY to false))
                .build()
            currentEpgWorkId = request.id
            binding.progressEpgRefresh.visibility = View.VISIBLE
            binding.progressEpgRefresh.progress = 0
            binding.tvEpgRefreshStatus.text = "Starting EPG refresh..."
            binding.btnRefreshEpg.isEnabled = false
            binding.btnCancelEpgRefresh.visibility = View.VISIBLE
            workManager.enqueueUniqueWork(EpgRefreshWorker.UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
            observeCurrentEpgWork(request.id)
        }
    }

    private fun observeCurrentEpgWork(workId: UUID) {
        workManager.getWorkInfoByIdLiveData(workId).observe(this) { info ->
            if (info == null) return@observe
            val progress = info.progress.getInt(EpgRefreshWorker.KEY_PROGRESS, 0)
            val status = info.progress.getString(EpgRefreshWorker.KEY_STATUS)
                ?: info.outputData.getString(EpgRefreshWorker.KEY_STATUS)
                ?: "EPG refresh: ${info.state}"
            binding.progressEpgRefresh.visibility = View.VISIBLE
            binding.progressEpgRefresh.progress = progress
            binding.tvEpgRefreshStatus.text = status
            val running = info.state == WorkInfo.State.RUNNING || info.state == WorkInfo.State.ENQUEUED
            binding.btnRefreshEpg.isEnabled = !running
            binding.btnCancelEpgRefresh.visibility = if (running) View.VISIBLE else View.GONE
            if (info.state.isFinished) {
                lifecycleScope.launch { updateLastRefreshText(); updateCacheAgeText() }
            }
        }
    }

    private fun observeEpgRefreshWork() {
        workManager.getWorkInfosForUniqueWorkLiveData(EpgRefreshWorker.UNIQUE_WORK_NAME)
            .observe(this) { infos ->
                val info = infos.firstOrNull {
                    it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
                } ?: return@observe
                val progress = info.progress.getInt(EpgRefreshWorker.KEY_PROGRESS, 0)
                val status = info.progress.getString(EpgRefreshWorker.KEY_STATUS) ?: "EPG refreshing..."
                binding.progressEpgRefresh.visibility = View.VISIBLE
                binding.progressEpgRefresh.progress = progress
                binding.tvEpgRefreshStatus.text = status
                binding.btnRefreshEpg.isEnabled = false
                binding.btnCancelEpgRefresh.visibility = View.VISIBLE
            }
    }

    private fun scheduleAutoEpgRefresh(hours: Int) = com.iptvapp.worker.BackgroundWork.applyAutoEpgRefresh(this, hours)

    // Also feeds the status strip's GUIDE readout: the time for a refresh today, otherwise the date.
    private suspend fun updateLastRefreshText() {
        val time = prefs.lastEpgRefreshTime.first()
        if (time == 0L) {
            binding.tvLastEpgRefresh.text = "Not refreshed yet"
            binding.tvStatusGuide.text = "Never"
            return
        }
        val date = Date(time)
        binding.tvLastEpgRefresh.text = "Last refreshed " + SimpleDateFormat("MMM d · h:mm a", Locale.getDefault()).format(date)
        binding.tvStatusGuide.text = if (android.text.format.DateUtils.isToday(time))
            SimpleDateFormat("h:mm a", Locale.getDefault()).format(date)
        else
            SimpleDateFormat("MMM d", Locale.getDefault()).format(date)
    }

    private suspend fun updateCacheAgeText() {
        val newest = db.epgDao().getNewestEpgStopTimestamp()
        val nowSeconds = System.currentTimeMillis() / 1000
        binding.tvEpgCacheAge.text = when {
            newest == null -> "Guide data: unknown"
            newest < nowSeconds -> "Guide data has run out"
            else -> "Guide data covers the next ~${(newest - nowSeconds) / 3600} h"
        }
    }

    private val extraServers = mutableListOf<List<String>>()

    private val roostLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        val d = result.data?.takeIf { result.resultCode == RESULT_OK } ?: return@registerForActivityResult
        val index = d.getIntExtra(com.iptvapp.ui.roost.ConnectRoostActivity.INDEX, -1)
        lifecycleScope.launch {
            // The list this screen saves from: it must have the new one before anything else is changed.
            val fresh = prefs.getExtraServersWithNick()
            extraServers.clear()
            extraServers.addAll(fresh)
            val name = fresh.getOrNull(index)?.get(3)?.ifBlank { null } ?: "Roost"
            val isNew = d.getBooleanExtra(com.iptvapp.ui.roost.ConnectRoostActivity.IS_NEW, false)
            Toast.makeText(this@SettingsActivity, if (isNew) "$name added. Downloading its channels…" else "$name saved. Checking its channels…", Toast.LENGTH_LONG).show()
            updateServerList()
            showRoost()
            if (index == -1) reloadListsInBackground(d.getBooleanExtra(com.iptvapp.ui.roost.ConnectRoostActivity.RELOAD_MAIN, false))
            else loadAddedProviderInBackground(index, name)
        }
    }

    private fun setupServers() {
        lifecycleScope.launch {
            extraServers.clear()
            extraServers.addAll(prefs.getExtraServersWithNick())
            updateServerList()
        }
        binding.btnAddServer.setOnClickListener { showAddSourceTypeDialog() }
        binding.btnShareLogin.setOnClickListener { showShareLoginDialog() }
    }

    // ─── Roost ──────────────────────────────────────────────────────────────
    @Inject lateinit var roostConnector: com.iptvapp.data.roost.RoostConnector

    private fun setupRoost() {
        binding.btnConnectRoost.setOnClickListener { roostLauncher.launch(com.iptvapp.ui.roost.ConnectRoostActivity.intent(this)) }
        binding.rowRoostShare.setOnClickListener { showShareRoostDialog() }
        binding.rowRoostMoveFavorites.setOnClickListener { startActivity(com.iptvapp.ui.favorites.MoveFavoritesActivity.intent(this)) }
        binding.cbRoostByGroup.isChecked = prefs.roostByGroup
        binding.cbRoostByGroup.setOnCheckedChangeListener { _, on -> prefs.roostByGroup = on }
        binding.cbRoostMovieChannels.isChecked = prefs.movieChannelsFromRoost
        binding.cbRoostMovieChannels.setOnCheckedChangeListener { _, on -> prefs.movieChannelsFromRoost = on }
        hideWhileEmpty(binding.tvRoostResult)
        hideWhileEmpty(binding.tvRoostNow)
        binding.rowRoostFeatures.setOnClickListener {
            val status = roostStatus ?: return@setOnClickListener
            androidx.appcompat.app.AlertDialog.Builder(this).setTitle("What your Roost can do")
                .setMessage(status.details()).setPositiveButton("Close", null).show()
        }
        binding.btnRoostCheck.setOnClickListener { withRoost("Checking…", ::checkRoost) }
        binding.btnRoostRefresh.setOnClickListener {
            withRoost("Downloading channels…") { roost ->
                val progress = com.iptvapp.util.RefreshProgress()
                progress.showing(::showRoostProgress) { refreshRoost(roost, progress) }.also { updateServerList() }
            }
        }
        lifecycleScope.launch { renderRoost() }
    }

    /** Runs one of the tab's two buttons on the Roost saved here, and says above them how it went. */
    private fun withRoost(busy: String, work: suspend (com.iptvapp.data.roost.RoostConnector.Existing) -> String) {
        val buttons = listOf(binding.btnRoostCheck, binding.btnRoostRefresh)
        buttons.forEach { it.isEnabled = false }
        binding.tvRoostResult.text = busy
        showRoostResult()
        lifecycleScope.launch {
            binding.tvRoostResult.text = try {
                roostConnector.existing()?.let { work(it) } ?: "Connect to Roost first."
            } catch (e: Exception) {
                com.iptvapp.util.rethrowIfCancelled(e)
                // Never its message: that can hold the address with the login.
                android.util.Log.w("RoostSettings", "failed: ${e.javaClass.simpleName}")
                "That didn't work. Try again."
            } finally {
                buttons.forEach { it.isEnabled = true }
                binding.progressRoostRefresh.visibility = View.GONE
                binding.tvRoostResult.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            showRoostResult()
            showRoost(again = true)
        }
    }

    /** How it goes is above the buttons, which may have scrolled it off a small screen. */
    private fun showRoostResult() {
        // Before drawing, so its new height is known.
        binding.tvRoostResult.doOnPreDraw { it.requestRectangleOnScreen(android.graphics.Rect(0, 0, it.width, it.height), true) }
        binding.tvRoostResult.invalidate()
    }

    private fun showRoostProgress(step: com.iptvapp.util.RefreshProgress.Step) {
        // A screen reader says how it ended, not every number on the way.
        binding.tvRoostResult.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
        binding.tvRoostResult.text = step.text
        binding.progressRoostRefresh.apply {
            val accent = android.content.res.ColorStateList.valueOf(accentColorInt())
            progressTintList = accent
            indeterminateTintList = accent
            isIndeterminate = step.percent == null
            progress = step.percent ?: 0
            visibility = View.VISIBLE
        }
    }

    private var roostStatus: com.iptvapp.data.roost.RoostStatus? = null
    private var roostStatusJob: kotlinx.coroutines.Job? = null

    /** The tab as it is saved, and then what Roost itself says. Only asked while someone looks at the tab. */
    private fun showRoost(again: Boolean = false) {
        roostStatusJob?.cancel()
        roostStatusJob = lifecycleScope.launch {
            renderRoost()
            val roost = roostConnector.existing()
            if (roost == null) { roostStatus = null; binding.tvRoostNow.text = ""; binding.rowRoostFeatures.visibility = View.GONE; return@launch }
            if (!again) binding.tvRoostNow.text = "Now: checking…"
            val status = roostConnector.status(roost)
            roostStatus = status
            binding.tvRoostNow.text = status.now()
            binding.tvRoostFeatures.text = status.summary()
            binding.rowRoostFeatures.visibility = if (status.features.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private suspend fun checkRoost(roost: com.iptvapp.data.roost.RoostConnector.Existing): String {
        // With one address, that one may be the one for away: asked as any provider is.
        if (roost.away.isBlank()) return repository.testProviderConnection(roost.home, roost.username, roost.password)
            .let { if (it.reachable) "✓ Connected (${it.responseMs} ms)" else "✗ Failed: ${it.error}" }
        val t = roostConnector.test(roost.home, roost.away, roost.username, roost.password)
        return "At home: ${com.iptvapp.ui.roost.ConnectRoostViewModel.words(t.home.answer, atHome = true)}\n" +
            "Away: ${t.away?.let { com.iptvapp.ui.roost.ConnectRoostViewModel.words(it.answer, atHome = false) }}"
    }

    private suspend fun refreshRoost(roost: com.iptvapp.data.roost.RoostConnector.Existing, progress: com.iptvapp.util.RefreshProgress): String {
        val i = roost.index
        val channels = if (i == -1) refreshMainChannels(progress) else refreshExtraChannels(i, progress)
        // Only their groups: a whole library is downloaded where Movies and Series are refreshed.
        if (!prefs.loadsByGroup(com.iptvapp.data.local.ServerCredentials(roost.home, roost.username, roost.password, true))) return channels
        progress.loading("movie groups")
        val movies = if (i == -1) repository.fetchVodCategories() is com.iptvapp.util.Resource.Success else repository.refreshMergedVod(i).isEmpty()
        progress.loading("series groups")
        val series = if (i == -1) repository.fetchSeriesCategories() is com.iptvapp.util.Resource.Success else repository.refreshMergedSeries(i).isEmpty()
        val ok = movies && series
        return channels + if (ok) "\nMovie and series groups refreshed" else "\nIts movie and series groups didn't load. Try again."
    }

    private suspend fun renderRoost() {
        val roost = roostConnector.existing()
        val nick = roost?.takeIf { it.index >= 0 }?.let { prefs.getExtraServersWithNick().getOrNull(it.index)?.getOrNull(3) }?.ifBlank { null }
        binding.tvRoostName.text = when {
            roost == null -> "Not connected"
            roost.index == -1 -> "Your main provider"
            else -> nick ?: "Provider ${roost.index + 2}"
        }
        binding.tvRoostHome.text = when {
            roost == null -> "Roost joins all your providers on a computer in your home. Connect once, and MKTV uses it at home and away."
            roost.away.isBlank() -> "Address: ${roost.home}"
            else -> "At home: ${roost.home}"
        }
        binding.tvRoostAway.text = if (roost?.away.isNullOrBlank()) "Away: no second address saved" else "Away: ${roost?.away}"
        val here = if (roost == null) View.GONE else View.VISIBLE
        listOf(binding.tvRoostAway, binding.btnRoostCheck, binding.btnRoostRefresh, binding.rowRoostShare, binding.rowRoostMoveFavorites.parent.parent as View).forEach { it.visibility = here }
        // As the main provider it is what they play from already.
        binding.rowRoostMovieChannels.visibility = if (roost != null && roost.index >= 0) View.VISIBLE else View.GONE
        binding.btnConnectRoost.text = if (roost == null) "Connect to Roost" else "Change addresses or login"
    }

    private suspend fun refreshExtraChannels(index: Int, progress: com.iptvapp.util.RefreshProgress): String {
        progress.downloading()
        val errors = repository.refreshMergedChannels(index, progress = progress)
        // This call went straight to the repository, bypassing
        // HomeViewModel.refreshMergedChannels() entirely — which was the only
        // place stamping lastMergedChannelsRefresh, so a refresh triggered from
        // here never used to count toward that timestamp at all. Stamped here
        // too now, same as HomeViewModel does: unconditionally, attempt or not,
        // since that's this field's existing meaning everywhere else it's
        // read (see PreferencesManager.lastMergedChannelsRefresh's callers) —
        // not changing that meaning here, just making this entry point
        // contribute to it like the other one already does.
        prefs.setLastMergedChannelsRefresh(System.currentTimeMillis())
        return errors[index]?.let { err -> "Failed: $err" } ?: "Channels refreshed"
    }

    /**
     * This device's main login as a QR code, for "Scan a login QR from another device" on a new
     * phone or tablet's login screen: it signs straight in. The code is the login itself, so the
     * dialog says not to show it to anyone outside the household.
     */
    private fun showShareLoginDialog() {
        lifecycleScope.launch {
            val creds = prefs.credentials.first()
            if (creds.serverUrl.isBlank() || creds.username.isBlank()) {
                Toast.makeText(this@SettingsActivity, "This device uses a playlist, not a login, so there's nothing to share", Toast.LENGTH_LONG).show()
                return@launch
            }
            val route = com.iptvapp.data.roost.ServerRoutes.routeFor(creds.serverUrl)
            val code = com.iptvapp.util.LoginShareCode.encode(creds.serverUrl, creds.username, creds.password, route?.away.orEmpty(), route?.full == true)
            com.iptvapp.ui.QrCodeDialog.show(
                this@SettingsActivity,
                title = "Share login",
                qrText = code,
                description = "QR code holding this device's login",
                steps = listOf(
                    "Open MKTV on the new phone or tablet",
                    "On the login screen tap Scan a login QR code from another MKTV device",
                    "Point it at this code: it signs in by itself",
                ),
                note = "This code is your login" + (if (route != null) ", with both addresses of your Roost" else "") +
                    ". Anyone who scans it can sign in with your account, so only show it to your own devices.",
                onClose = {},
                extra = shareLoginByCopy(
                    "No camera on the other device, like a car box or TV? Tap Copy login here. On its login screen " +
                        "choose Set up with your phone, scan its code with this phone, and paste on the page that opens.", code),
            )
        }
    }

    /** The Roost saved here, main provider or not, for the Connect to Roost or login screen of another device. */
    private fun showShareRoostDialog() {
        lifecycleScope.launch {
            val roost = roostConnector.existing() ?: return@launch
            val code = com.iptvapp.util.LoginShareCode.encode(roost.home, roost.username, roost.password, roost.away,
                com.iptvapp.data.roost.ServerRoutes.routeFor(roost.home)?.full == true)
            com.iptvapp.ui.QrCodeDialog.show(
                this@SettingsActivity,
                title = "Share Roost",
                qrText = code,
                description = "QR code holding your Roost's addresses and login",
                steps = listOf(
                    "On the other phone or tablet open MKTV, Settings, Roost, Connect to Roost",
                    "Tap Scan a code, and point it at this one",
                    "New to MKTV there? On its login screen tap Scan a login QR code from another MKTV device",
                ),
                note = "This code is your Roost login" + (if (roost.away.isNotBlank()) ", with both addresses" else "") +
                    ". Anyone who scans it can watch with your account, so only show it to your own devices.",
                onClose = {},
                extra = shareLoginByCopy(
                    "No camera on the other device, like a car box or TV? Tap Copy login here. On that device open Connect to Roost, " +
                        "choose Use your phone, scan its code with this phone, and paste on the page that opens.", code),
            )
        }
    }

    /** For a car box or TV without a camera: it shows the code, and the login is pasted on the page that opens here. */
    private fun shareLoginByCopy(how: String, code: String): View {
        val d = resources.displayMetrics.density
        return android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(android.widget.TextView(this@SettingsActivity).apply {
                text = how
                textSize = 16f
                setLineSpacing(0f, 1.25f)
                setPadding(0, (18 * d).toInt(), 0, (8 * d).toInt())
            })
            addView(com.google.android.material.button.MaterialButton(this@SettingsActivity).apply {
                id = R.id.btnCopyLogin
                text = "Copy login"
                minHeight = (48 * d).toInt()
                setOnClickListener {
                    copyLogin(code)
                    text = "Copied"
                }
            }, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    /** Marked sensitive, so Android and the keyboard don't show it or keep it in their history. */
    private fun copyLogin(code: String) {
        val clip = android.content.ClipData.newPlainText("MKTV login", code)
        clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(clip)
        Toast.makeText(this, "Login copied. Paste it only on your own device's setup page.", Toast.LENGTH_LONG).show()
    }

    // Counting each provider's channels / movies / series takes a few seconds on a big catalog (57k
    // channels on the Shield), and the list used to sit empty meanwhile — it looked like there were
    // no providers, only "Add provider". Now: "Loading providers…" on first open, the old cards stay
    // up during a refresh, and a newer refresh cancels an older one so cards never double up.
    private var serverListJob: kotlinx.coroutines.Job? = null

    private fun updateServerList() {
        val ll = binding.llServers
        if (ll.childCount == 0) ll.addView(android.widget.TextView(this).apply {
            text = "Loading providers…"
            setTextColor(getColor(R.color.rack_text_muted))
            textSize = 15f
            setPadding(0, (12 * resources.displayMetrics.density).toInt(), 0, (12 * resources.displayMetrics.density).toInt())
        })
        // The cards left up during a rebuild hold provider indices from before it (a removal shifts
        // them), so they're greyed out and every control on them is switched off until replaced.
        fun disableTree(v: View) {
            v.isEnabled = false
            v.isFocusable = false
            if (v is ViewGroup) for (c in 0 until v.childCount) disableTree(v.getChildAt(c))
        }
        if (ll.childCount > 0) { disableTree(ll); ll.alpha = 0.5f }
        serverListJob?.cancel()
        serverListJob = lifecycleScope.launch {
            val creds = prefs.credentials.first()
            val activeIndex = prefs.activeServerIndex.first()
            val primaryNick = prefs.serverNickname.first().ifEmpty { creds.username }

            // Real per-provider counts and sync status — part of the same OLED/cyan reskin as
            // the channel list (v6.69) and player (v6.70), continued here. Primary's counts come
            // straight from its own tables (channels/vod_streams/series are primary-only —
            // secondary/merged providers live in the separate merged_* tables, see
            // MergedChannelEntity's own kdoc), so no per-server filtering is needed for it.
            val primaryChannelCount = try { db.channelDao().getCount() } catch (_: Exception) { 0 }
            val primaryVodCount = try { db.vodDao().getCount() } catch (_: Exception) { 0 }
            val primarySeriesCount = try { db.seriesDao().getCount() } catch (_: Exception) { 0 }
            val primaryLastSync = prefs.lastChannelsFetchTime.first()
            // Merged tables' own getServerSummaries() DAOs return (serverIndex, nickname, count)
            // for every configured secondary provider in one query each — exactly what each
            // provider's own stat row needs, keyed for O(1) lookup instead of a query per card.
            val mergedChannelCounts = db.mergedChannelDao().getServerSummaries().first().associate { it.serverIndex to it.channelCount }
            val mergedVodCounts = db.mergedVodDao().getServerSummaries().first().associate { it.serverIndex to it.vodCount }
            val mergedSeriesCounts = db.mergedSeriesDao().getServerSummaries().first().associate { it.serverIndex to it.seriesCount }
            // One shared timestamp for every secondary provider — refreshMergedChannels() stamps
            // it on completion whether it refreshed one targeted provider or all of them (see its
            // own kdoc), so this is genuinely accurate for "last time this provider's data was
            // written," not an approximation, even though it isn't tracked separately per index.
            val mergedLastSync = prefs.lastMergedChannelsRefresh.first()
            // "Synced Xm ago" / "Not yet synced" — same wording and 0L-means-never handling as
            // the Compose preview's SyncStatusBar, so the two don't drift into different phrasing
            // for the same underlying concept. Only accurate for a timestamp that's genuinely
            // success-gated (primary's lastChannelsFetchTime is — set inside fetchLiveStreams()
            // after its upsert succeeds, never reached if the fetch itself failed).
            fun syncLabel(lastSyncMs: Long): String {
                if (lastSyncMs <= 0L) return "Not yet synced"
                val elapsedMin = (System.currentTimeMillis() - lastSyncMs) / 60_000
                return if (elapsedMin < 1) "Synced just now" else "Synced ${elapsedMin}m ago"
            }
            // Separate wording for lastMergedChannelsRefresh: unlike lastChannelsFetchTime above,
            // HomeViewModel.refreshMergedChannels() stamps this unconditionally whether the
            // refresh succeeded or every provider failed (see its own code) — "Synced" would
            // claim success a failed attempt doesn't actually have. "Refresh attempted" is
            // accurate either way; if it failed, the per-provider error is already surfaced
            // elsewhere (the Refresh Channels button's own failure toast, providersDownCount).
            fun attemptLabel(lastAttemptMs: Long): String {
                if (lastAttemptMs <= 0L) return "Not yet refreshed"
                val elapsedMin = (System.currentTimeMillis() - lastAttemptMs) / 60_000
                return if (elapsedMin < 1) "Refresh attempted just now" else "Refresh attempted ${elapsedMin}m ago"
            }

            // ── Provider cards, in the Studio Rack look (v6.80): view construction only. The data
            // above and every button's click handler below are unchanged by the restyle. ──
            val density = resources.displayMetrics.density
            fun dp(v: Int) = (v * density + 0.5f).toInt()
            val counts = java.text.NumberFormat.getIntegerInstance()
            val accent = accentColorInt()
            val condensed = rackFont(R.font.barlow_condensed_semibold)

            // Small condensed caps label (PRIMARY PROVIDER, LIVE …), same as the Rack.Eyebrow style.
            fun eyebrow(value: String) = android.widget.TextView(this@SettingsActivity).apply {
                text = value
                setTextColor(getColor(R.color.rack_text_muted))
                textSize = 12f
                typeface = condensed
                letterSpacing = 0.16f
                isAllCaps = true
                setSingleLine(true)
            }

            // One provider = one module, in the same box as the other panels' groups (edge to edge
            // on a phone, bordered on a wide screen, where RackColumns puts two side by side).
            fun providerCard(dimmed: Boolean) = android.widget.LinearLayout(this@SettingsActivity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.rack_group_bg)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).also { it.bottomMargin = dp(12) }
                // Dimmed while disabled — same "muted" visual language the app already uses rather
                // than inventing a new convention. Everything stays readable, just de-emphasized.
                alpha = if (dimmed) 0.45f else 1f
            }

            // "PROVIDER 2" + nickname on the left; ● ACTIVE (in the user's accent) or INACTIVE on
            // the right, like the status strip's PROVIDER readout.
            fun cardHeader(label: String, nickname: String, active: Boolean) = android.widget.LinearLayout(this@SettingsActivity).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.TOP
                addView(android.widget.LinearLayout(this@SettingsActivity).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    addView(eyebrow(label))
                    addView(android.widget.TextView(this@SettingsActivity).apply {
                        text = nickname
                        setTextColor(getColor(R.color.rack_text))
                        textSize = 18f
                        typeface = rackFont(R.font.barlow_semibold)
                        setSingleLine(true)
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                })
                addView(android.widget.LinearLayout(this@SettingsActivity).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                    ).also { it.marginStart = dp(12) }
                    if (active) addView(View(this@SettingsActivity).apply {
                        tag = TAG_ACCENT_DOT
                        background = accentDot(accent, accentEndColorInt())
                        layoutParams = android.widget.LinearLayout.LayoutParams(dp(12), dp(12)).also { it.marginEnd = dp(6) }
                    })
                    addView(android.widget.TextView(this@SettingsActivity).apply {
                        text = if (active) "ACTIVE" else "INACTIVE"
                        if (active) tag = TAG_ACCENT_TEXT
                        setTextColor(if (active) accent else getColor(R.color.rack_text_muted))
                        textSize = 13f
                        typeface = rackFont(R.font.barlow_condensed_bold)
                        letterSpacing = 0.12f
                    })
                })
            }

            // Server URL / playlist source — one line, middle-ellipsized so both the host and the
            // port/path stay visible.
            fun detailLine(value: String) = android.widget.TextView(this@SettingsActivity).apply {
                text = value
                setTextColor(getColor(R.color.rack_text_muted))
                textSize = 13f
                typeface = rackFont(R.font.barlow_regular)
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).also { it.topMargin = dp(6) }
            }

            // LIVE / MOVIES / SERIES as readouts between hairlines, like the status strip. null =
            // a kind of content this source type never has (M3U is live-only): that readout is
            // left out instead of showing a permanent 0 that would read like missing data.
            fun statsRow(live: Int, movies: Int?, series: Int?) = android.widget.LinearLayout(this@SettingsActivity).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                setBackgroundResource(R.drawable.rack_strip_bg)
                dividerDrawable = androidx.appcompat.content.res.AppCompatResources.getDrawable(this@SettingsActivity, R.drawable.rack_cell_divider)
                showDividers = android.widget.LinearLayout.SHOW_DIVIDER_MIDDLE
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).also { it.topMargin = dp(12) }
                listOfNotNull("LIVE" to live, movies?.let { "MOVIES" to it }, series?.let { "SERIES" to it })
                    .forEachIndexed { idx, (label, value) ->
                        addView(android.widget.LinearLayout(this@SettingsActivity).apply {
                            orientation = android.widget.LinearLayout.VERTICAL
                            setPadding(if (idx == 0) 0 else dp(12), dp(9), dp(8), dp(9))
                            layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                            addView(eyebrow(label))
                            addView(android.widget.TextView(this@SettingsActivity).apply {
                                text = counts.format(value.toLong())
                                setTextColor(getColor(R.color.rack_text))
                                textSize = 17f
                                typeface = rackFont(R.font.barlow_semibold)
                                fontFeatureSettings = "tnum"
                                setSingleLine(true)
                            })
                        })
                    }
            }

            fun statusLine(value: String) = android.widget.TextView(this@SettingsActivity).apply {
                text = value
                setTextColor(getColor(R.color.rack_text_secondary))
                textSize = 13f
                typeface = rackFont(R.font.barlow_regular)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).also { it.topMargin = dp(10) }
            }

            // Card buttons come from small layout files so they share activity_settings.xml's exact
            // button styles (D-pad focus and disabled states included) instead of re-creating them
            // by hand here.
            fun cardButton(layoutRes: Int, parent: ViewGroup, label: String) =
                (layoutInflater.inflate(layoutRes, parent, false) as com.google.android.material.button.MaterialButton)
                    .apply { text = label }

            // Refresh Channels and Test, side by side, and under them how the test went.
            fun refreshAndTest(card: ViewGroup, url: String, user: String, pass: String, refresh: suspend (com.iptvapp.util.RefreshProgress) -> String) {
                val buttons = android.widget.LinearLayout(this@SettingsActivity).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                    ).also { it.topMargin = dp(8) }
                }
                val said = statusLine("").apply {
                    visibility = View.GONE
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
                cardButton(R.layout.settings_provider_btn_secondary, buttons, "Refresh Channels").apply {
                    icon = androidx.appcompat.content.res.AppCompatResources.getDrawable(this@SettingsActivity, R.drawable.ic_settings_refresh)
                    iconSize = dp(16)
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, dp(44), 2f).also { it.marginEnd = dp(8) }
                    setOnClickListener {
                        isEnabled = false
                        val originalText = text
                        text = "Refreshing…"
                        lifecycleScope.launch {
                            val progress = com.iptvapp.util.RefreshProgress()
                            said.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
                            said.visibility = View.VISIBLE
                            val msg = progress.showing({ said.text = it.text }) { refresh(progress) }
                            said.visibility = View.GONE
                            said.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                            isEnabled = true
                            text = originalText
                            Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_SHORT).show()
                            // The count/sync-status lines added in this same pass were fetched
                            // once via first() when the screen first loaded — without this, a
                            // successful refresh changed the real data but the card kept showing
                            // the old numbers until the screen was left and reopened.
                            updateServerList()
                        }
                    }
                    buttons.addView(this)
                }
                cardButton(R.layout.settings_provider_btn_secondary, buttons, "Test").apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, dp(44), 1f)
                    setOnClickListener {
                        isEnabled = false
                        said.visibility = View.VISIBLE
                        said.text = "Testing…"
                        lifecycleScope.launch {
                            val result = repository.testProviderConnection(url, user, pass)
                            isEnabled = true
                            said.text = if (result.reachable) "✓ Connected (${result.responseMs} ms)" else "✗ Failed: ${result.error}"
                        }
                    }
                    buttons.addView(this)
                }
                card.addView(buttons)
                card.addView(said)
            }

            // Cards are collected with a rank and added at the end, so the active provider comes
            // first, then the other enabled ones, then disabled ones (each group in its usual order).
            // Only the on-screen order changes: every card's buttons still act on its own index.
            val cards = mutableListOf<Pair<Int, View>>()
            fun rank(active: Boolean, enabled: Boolean) = when { active -> 0; enabled -> 1; else -> 2 }
            val primaryRow = providerCard(dimmed = false).apply {
                addView(cardHeader("PRIMARY PROVIDER", primaryNick, active = activeIndex == -1))
                // Extra providers already show their URL directly (added earlier so a stray
                // space/typo could be spotted) — the primary row never did, making it impossible
                // to verify the nickname you see actually matches the credentials really in use.
                addView(detailLine(creds.serverUrl))
                addView(statsRow(primaryChannelCount, primaryVodCount, primarySeriesCount))
                addView(statusLine(syncLabel(primaryLastSync)))
            }
            cardButton(R.layout.settings_provider_btn_secondary, primaryRow, "Edit").apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT, dp(44)
                ).also { it.topMargin = dp(12) }
                setOnClickListener { showEditPrimaryDialog(creds, primaryNick) }
                primaryRow.addView(this)
            }
            if (creds.serverUrl.isNotBlank()) refreshAndTest(primaryRow, creds.serverUrl, creds.username, creds.password) { refreshMainChannels(it) }
            cards.add(rank(active = activeIndex == -1, enabled = true) to primaryRow)

            extraServers.forEachIndexed { i, server ->
                val url = server[0]; val user = server[1]
                val nick = server.getOrElse(3) { "" }.ifEmpty { user }
                val enabled = server.getOrElse(5) { "true" }.toBoolean()
                val isM3u = server.getOrElse(6) { "xtream" } == "m3u"
                val row = providerCard(dimmed = !enabled)
                row.addView(cardHeader("PROVIDER ${i + 2}", nick, active = activeIndex == i))
                // An m3u-type row's url/user/pass slots are blank placeholders (see
                // importM3uAsSecondarySource) — there's no Xtream credential URL to show, so
                // show what this source actually is instead: PLAYLIST FILE for a pasted-text
                // import (index 7, m3uUrl, is blank), or the URL it was imported from.
                row.addView(detailLine(
                    if (isM3u) {
                        val m3uUrl = server.getOrElse(7) { "" }
                        if (m3uUrl.isBlank()) "M3U PLAYLIST · FILE" else "M3U PLAYLIST · $m3uUrl"
                    } else url
                ))
                // M3U sources never have VOD/series (M3uParser is live-channels-only — see its own
                // kdoc), so their stats only ever show what's actually real for them (see statsRow).
                row.addView(
                    if (isM3u) statsRow(mergedChannelCounts[i] ?: 0, null, null)
                    else statsRow(mergedChannelCounts[i] ?: 0, mergedVodCounts[i] ?: 0, mergedSeriesCounts[i] ?: 0)
                )
                // M3U sources are explicitly excluded from refreshMergedChannels() (see its
                // own kdoc) — mergedLastSync wouldn't reflect anything real for one, so this
                // says what's actually true instead of borrowing a timestamp that isn't theirs.
                // attemptLabel, not syncLabel: see its own kdoc for why "Synced" would
                // overclaim here in a way it doesn't for the primary card.
                row.addView(
                    if (isM3u) statusLine("Not auto-refreshed (M3U)")
                    else statusLine(attemptLabel(mergedLastSync))
                )
                android.widget.Switch(this@SettingsActivity).apply {
                    text = if (enabled) "Enabled" else "Disabled"
                    isChecked = enabled
                    setTextColor(getColor(R.color.rack_text))
                    textSize = 16f
                    typeface = rackFont(R.font.barlow_medium)
                    // Same square thumb/track as every other Settings toggle (styles_settings.xml);
                    // applyRackAccent below tints it. Unlike those, this one is its own focus stop
                    // (it isn't inside a toggle row), so it carries the row focus background.
                    setThumbResource(R.drawable.rack_switch_thumb)
                    setTrackResource(R.drawable.rack_switch_track)
                    setBackgroundResource(R.drawable.rack_row_bg)
                    setPadding(dp(8), 0, dp(8), 0)
                    minHeight = dp(48)
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                    ).also { it.topMargin = dp(6); it.marginStart = -dp(8); it.marginEnd = -dp(8) }
                    setOnCheckedChangeListener { _, checked ->
                        val updated = extraServers[i].toMutableList()
                        while (updated.size < 6) updated.add("true")
                        updated[5] = checked.toString()
                        extraServers[i] = updated
                        lifecycleScope.launch {
                            prefs.saveExtraServersWithNick(extraServers)
                            // Previously called clearAll() here unconditionally (every toggle of
                            // ANY provider wiped EVERY configured provider's merged favorites/
                            // folders — channels, VOD, and series alike). That not only affected
                            // unrelated providers, it also destroyed the exact isFavorite/
                            // favoriteFolderId state that refreshMergedChannels()'s "prev" lookup
                            // needs to restore favorites on the next refresh — so re-enabling a
                            // disabled provider could never get its favorites back either.
                            // Disabled providers are already excluded from every browsing/refresh
                            // path via allConfiguredServers() — the aggregate Favorites view is
                            // the one place that reads merged_channels directly without going
                            // through that filter, so it's fixed to filter by enabled servers
                            // instead (see HomeViewModel.startCombinedLiveCategories). Nothing
                            // needs to be cleared here at all: the data just sits untouched until
                            // the provider is re-enabled and refreshed again.
                        }
                        updateServerList()
                    }
                    row.addView(this)
                }
                val btnRow = android.widget.LinearLayout(this@SettingsActivity).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                    ).also { it.topMargin = dp(8) }
                }
                cardButton(R.layout.settings_provider_btn_secondary, btnRow, "Edit").apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, dp(44), 1f)
                        .also { it.marginEnd = dp(8) }
                    // An m3u row has no credentials to edit (its url/user/pass slots are blank
                    // placeholders — see importM3uAsSecondarySource), just a nickname.
                    setOnClickListener { if (isM3u) showRenameM3uSourceDialog(i, nick) else showEditServerDialog(i) }
                    btnRow.addView(this)
                }
                // Switch (promote to primary) assumes Xtream credentials to promote — an m3u
                // source has none, and "become the primary login" isn't something this source
                // type supports. Skipped entirely rather than shown disabled/confusing.
                if (!isM3u) cardButton(R.layout.settings_provider_btn_primary, btnRow, "Switch").apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, dp(44), 1f)
                        .also { it.marginEnd = dp(8) }
                    setOnClickListener {
                        lifecycleScope.launch {
                            // A provider-edit reload still running would save lists under the old slots.
                            repository.stopProviderEditReload()
                            val primary = prefs.credentials.first()
                            val newPass = extraServers[i][2]
                            // The nickname you gave this extra server was never carried over
                            // to prefs.serverNickname (the single global "current primary's
                            // nickname" field) — switching kept showing whatever nickname the
                            // OLD primary had, making a freshly-edited nickname look like it
                            // had vanished.
                            val newNick = extraServers[i].getOrElse(3) { "" }
                            val updated = extraServers.toMutableList()
                            // Guide URLs swap with the logins: the promoted provider's own XMLTV URL becomes
                            // the primary's, and the old primary keeps its URL in the slot it moves into
                            // (both used to be dropped — the old primary's guide kept feeding the new one).
                            val promotedEpgUrl = extraServers[i].getOrElse(4) { "" }
                            updated[i] = listOf(primary.serverUrl, primary.username, primary.password,
                                prefs.serverNickname.first(), prefs.epgUrl.first(), "true", "xtream", "")
                            // The provider becoming primary may already have favorites recorded
                            // from when it was a secondary provider — those don't automatically
                            // carry over just because its role changed, so capture them now
                            // (before its old merged-provider identity/index is repurposed) and
                            // they'll reapply once its channels are fetched as the new primary.
                            repository.capturePendingPrimaryFavoritesFrom(i)
                            prefs.saveExtraServersWithNick(updated)
                            // Scoped to just the OLD primary's data — merged/other-provider
                            // favorites, folders, and pinned categories must survive a primary
                            // switch (clearAllTables() used to wipe those too).
                            repository.clearPrimaryProviderData {
                                prefs.saveCredentials(url, user, newPass)
                            }
                            repository.clearMergedProviderData(i)
                            // The old primary now lives in that slot with nothing cached — mark merged data stale so
                            // the restarted home screen reloads it instead of waiting out the 6-hour window.
                            prefs.setLastMergedChannelsRefresh(0L)
                            prefs.setServerNickname(newNick)
                            prefs.setEpgUrl(promotedEpgUrl)
                            prefs.setActiveServerIndex(-1)
                            // The Shield uses this Settings screen too (v6.87), so restart into its own home.
                            val home = if (isLargeScreenDevice()) com.iptvapp.ui.home.TvHomeActivity::class.java
                                else com.iptvapp.ui.home.HomeActivity::class.java
                            val intent = Intent(this@SettingsActivity, home)
                            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                            startActivity(intent)
                        }
                    }
                    btnRow.addView(this)
                }
                // Same "danger" treatment as Logout / Clear / Trakt Disconnect: a dark red fill
                // with red text, not a solid red block.
                cardButton(R.layout.settings_provider_btn_danger, btnRow, "Remove").apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, dp(44), 1f)
                    setOnClickListener {
                        extraServers.removeAt(i)
                        lifecycleScope.launch {
                            // A provider-edit reload still running would save lists under the old slots.
                            repository.stopProviderEditReload()
                            prefs.saveExtraServersWithNick(extraServers, removedIndex = i)
                            // NonCancellable — lifecycleScope cancels on exactly the things a
                            // user does in the middle of tapping a button and moving on
                            // (navigating away, backgrounding, rotating). Letting this land
                            // mid-way through the clear-then-reindex sequence below produced a
                            // real, reported SQLiteException("SQL logic error") from
                            // clearForServer on a real device — see XtreamRepository.
                            // refreshMergedChannels' matching comment for the full reasoning.
                            withContext(NonCancellable) {
                                // merged_channels: delete just this server's own rows, then shift
                                // every later server's rows down one index in place, instead of the
                                // old clearAll() + rely-on-next-refresh-to-repopulate-everyone. That
                                // was always a little wasteful for Xtream providers (refetches
                                // everyone on the next refresh instead of just re-indexing), but for
                                // an m3u-type source it was real data loss — refreshMergedChannels()
                                // never repopulates those (see its kdoc), so removing ANY provider
                                // silently emptied every M3U source in the list, not just the one
                                // actually being removed. See decrementServerIndicesAfter's own kdoc.
                                db.mergedChannelDao().clearForServer(i)
                                db.mergedChannelDao().decrementServerIndicesAfter(i)
                                // Feed scores are keyed the same way and move with the catalog.
                                db.feedStatsDao().removeServer(i)
                                db.watchLogDao().removeServer(i)
                                // Saved Mosaic layouts point at providers by index the same way.
                                prefs.setMosaicLayouts(com.iptvapp.ui.mosaic.MosaicLayouts.encode(com.iptvapp.ui.mosaic.MosaicLayouts.afterProviderRemoved(com.iptvapp.ui.mosaic.MosaicLayouts.decode(prefs.mosaicLayouts.first()), i)))
                                // VOD/series are always Xtream-sourced (M3U import only ever carries
                                // live channels — see M3uParser), so the old wipe-and-let-the-next-
                                // refresh-repopulate approach doesn't lose anything permanently here,
                                // just costs a re-fetch. Left as-is rather than widening this fix.
                                db.mergedVodDao().clearAll()
                                db.mergedSeriesDao().clearAll()
                            }
                        }
                        updateServerList()
                    }
                    btnRow.addView(this)
                }
                row.addView(btnRow)
                // Per-provider live-channel refresh — deliberately separate from the Movies/
                // Series refresh buttons in the Display section, and from Home's "Refresh All
                // Providers" (which touches every configured server at once). This only
                // re-fetches THIS provider's live channels/categories. Hidden for m3u rows:
                // refreshMergedChannels() intentionally skips them (see its own kdoc) — there's
                // no Xtream API to re-fetch from, and showing a button that always silently does
                // nothing is worse than not showing it.
                if (!isM3u) refreshAndTest(row, url, user, server[2]) { refreshExtraChannels(i, it) }
                cards.add(rank(active = activeIndex == i, enabled = enabled) to row)
            }
            ll.removeAllViews()
            cards.sortedBy { it.first }.forEach { ll.addView(it.second) }
            ll.isEnabled = true
            ll.alpha = 1f

            // The status strip's PROVIDER / CHANNELS readouts follow whichever provider is active.
            val activeServer = extraServers.getOrNull(activeIndex)
            binding.tvStatusProvider.text = (activeServer?.let { s -> s.getOrElse(3) { "" }.ifEmpty { s.getOrElse(1) { "" } } } ?: primaryNick)
                .ifEmpty { "—" }
            binding.tvStatusChannels.text = counts.format(
                (if (activeServer == null) primaryChannelCount else mergedChannelCounts[activeIndex] ?: 0).toLong()
            )
            // The cards were built with the accent as it was a moment ago; if loadSettings has
            // read a different saved one since, this brings them in line.
            applyRackAccent(ll)
            // Built after the screen was themed: give the new cards the base theme too.
            com.iptvapp.util.ThemeEngine.applySurfaceTheme(ll, currentBaseTheme, isScreen = false)
        }
    }

    /** Downloads the main provider's channels and groups again, and says how it went. */
    private suspend fun refreshMainChannels(progress: com.iptvapp.util.RefreshProgress): String {
        progress.downloading()
        // A brief WiFi/router DNS blip at the exact moment of a manual refresh — real,
        // observed case — showed as an outright "Failed" even though the provider itself
        // was fine seconds later. One quiet retry (no extra toast/UI state) absorbs a
        // transient blip without asking the user to notice the failure and tap Refresh
        // again themselves.
        var result = repository.fetchLiveStreams(progress)
        if (result !is com.iptvapp.util.Resource.Success && result.keptCatalogMessage() == null) {
            progress.downloading()
            result = repository.fetchLiveStreams(progress)
        }
        progress.loading("channel groups")
        repository.fetchLiveCategories()
        if (result is com.iptvapp.util.Resource.Success &&
            (prefs.smartChannelDisplayNow() == com.iptvapp.util.SmartChannels.DISPLAY_GROUP ||
                prefs.smartAutoBackupNow() == com.iptvapp.util.SmartChannels.BACKUP_ON)
        ) {
            smartChannels.scheduleRebuild(lifecycleScope)
        }
        return if (result is com.iptvapp.util.Resource.Success)
            "Channels refreshed (${result.data?.size ?: 0} channels)"
        else
            result.keptCatalogMessage() ?: "Failed — server timeout or no content"
    }

    private fun showEditPrimaryDialog(creds: com.iptvapp.data.local.ServerCredentials, currentNick: String) {
        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
        }
        fun android.widget.EditText.disableAutofill() {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                setAutofillHints(null)
            }
        }
        val etNick = android.widget.EditText(this).apply {
            hint = "Nickname (optional)"; setText(currentNick); disableAutofill()
        }
        val etUrl = android.widget.EditText(this).apply {
            hint = "Provider URL (http://...)"; setText(creds.serverUrl); disableAutofill()
        }
        val etUser = android.widget.EditText(this).apply {
            hint = "Username"; setText(creds.username); disableAutofill()
        }
        val etPass = android.widget.EditText(this).apply {
            hint = "Password"
            setText(creds.password)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            disableAutofill()
        }
        val cbShowPass = android.widget.CheckBox(this).apply {
            text = "Show password"
            setOnCheckedChangeListener { _, checked ->
                etPass.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    if (checked) android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    else android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                etPass.setSelection(etPass.text.length)
            }
        }
        layout.addView(etNick); layout.addView(etUrl); layout.addView(etUser); layout.addView(etPass); layout.addView(cbShowPass)
        AlertDialog.Builder(this)
            .setTitle("Edit Primary Provider")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                val url = etUrl.text.toString().replace(" ", "").trim()
                val user = etUser.text.toString().trim()
                val pass = etPass.text.toString().trim()
                val nick = etNick.text.toString().trim()
                if (url.isNotEmpty() && user.isNotEmpty()) {
                    lifecycleScope.launch {
                        // A different account clears the old one's lists, which can take a moment.
                        if (user != creds.username) {
                            Toast.makeText(this@SettingsActivity, "Saving the new provider…", Toast.LENGTH_SHORT).show()
                        }
                        // Favorites and history stay unless the username changed (see the kdoc).
                        val primaryChanged = repository.applyPrimaryProviderEdit(url, user, pass)
                        prefs.setServerNickname(nick)
                        Toast.makeText(this@SettingsActivity, "Primary provider updated. Reloading channel lists…", Toast.LENGTH_LONG).show()
                        updateServerList()
                        reloadListsInBackground(primaryChanged = primaryChanged)
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** A provider edit cleared lists: download them again now, finishing even if Settings closes. */
    private fun reloadListsInBackground(primaryChanged: Boolean) {
        @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        kotlinx.coroutines.GlobalScope.launch {
            try {
                repository.reloadAfterProviderEdit(primaryChanged)
                if (prefs.smartChannelDisplayNow() == com.iptvapp.util.SmartChannels.DISPLAY_GROUP ||
                    prefs.smartAutoBackupNow() == com.iptvapp.util.SmartChannels.BACKUP_ON
                ) {
                    smartChannels.scheduleRebuild(this)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }
    }

    /**
     * A provider just added: download its channels now. Adding used to only save the login, so the
     * new provider stayed empty until Refresh Channels was tapped (or, past the first extra
     * provider, up to 6 hours). Finishes even if Settings closes; the result is a toast.
     */
    private fun loadAddedProviderInBackground(index: Int, name: String) {
        val app = applicationContext
        @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        kotlinx.coroutines.GlobalScope.launch {
            val error = try {
                repository.refreshMergedChannels(index)[index]
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                e.javaClass.simpleName
            }
            if (error == null && (prefs.smartChannelDisplayNow() == com.iptvapp.util.SmartChannels.DISPLAY_GROUP ||
                    prefs.smartAutoBackupNow() == com.iptvapp.util.SmartChannels.BACKUP_ON)
            ) {
                smartChannels.scheduleRebuild(this)
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                val msg = if (error == null) "$name: channels ready" else if (error.startsWith("You're away")) "$name: $error" else "$name: couldn't download channels ($error). Try Refresh Channels on its card."
                Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
                if (!isFinishing && !isDestroyed) updateServerList()
            }
        }
    }

    private fun showEditServerDialog(index: Int) {
        val server = extraServers.getOrNull(index) ?: return
        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
        }
        fun android.widget.EditText.disableAutofill() {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                setAutofillHints(null)
            }
        }
        val etNick = android.widget.EditText(this).apply {
            hint = "Nickname (optional)"; setText(server.getOrElse(3) { "" }); disableAutofill()
        }
        val etUrl = android.widget.EditText(this).apply {
            hint = "Provider URL (http://...)"; setText(server.getOrElse(0) { "" }); disableAutofill()
        }
        val etUser = android.widget.EditText(this).apply {
            hint = "Username"; setText(server.getOrElse(1) { "" }); disableAutofill()
        }
        val etPass = android.widget.EditText(this).apply {
            hint = "Password"
            setText(server.getOrElse(2) { "" })
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            disableAutofill()
        }
        val cbShowPass = android.widget.CheckBox(this).apply {
            text = "Show password"
            setOnCheckedChangeListener { _, checked ->
                etPass.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    if (checked) android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    else android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                etPass.setSelection(etPass.text.length)
            }
        }
        val etEpg = android.widget.EditText(this).apply {
            hint = "EPG URL (optional, http://...)"
            setText(server.getOrElse(4) { "" })
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            disableAutofill()
        }
        val tvTestResult = android.widget.TextView(this).apply {
            textSize = 12f
            setPadding(0, 12, 0, 0)
            visibility = View.GONE
        }
        val btnTest = android.widget.Button(this).apply {
            text = "Test Connection"
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#333333"))
            setOnClickListener {
                val url = etUrl.text.toString().replace(" ", "").trim()
                val user = etUser.text.toString().trim()
                val pass = etPass.text.toString().trim()
                if (url.isBlank() || user.isBlank()) {
                    Toast.makeText(this@SettingsActivity, "Enter a URL and username first", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                isEnabled = false
                tvTestResult.visibility = View.VISIBLE
                tvTestResult.text = "Testing…"
                tvTestResult.setTextColor(Color.parseColor("#888888"))
                lifecycleScope.launch {
                    val result = repository.testProviderConnection(url, user, pass)
                    isEnabled = true
                    if (result.reachable) {
                        tvTestResult.text = "✓ Connected (${result.responseMs}ms)"
                        tvTestResult.setTextColor(Color.parseColor("#4CD964"))
                    } else {
                        tvTestResult.text = "✗ Failed — ${result.error}"
                        tvTestResult.setTextColor(Color.parseColor("#FF6B6B"))
                    }
                }
            }
        }
        layout.addView(etNick); layout.addView(etUrl); layout.addView(etUser); layout.addView(etPass); layout.addView(cbShowPass); layout.addView(etEpg)
        layout.addView(btnTest); layout.addView(tvTestResult)
        AlertDialog.Builder(this)
            .setTitle("Edit Provider")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                // A URL should never legitimately contain whitespace — strip it all, not just
                // leading/trailing, since a stray space pasted mid-string (e.g. from a wrapped
                // line) silently breaks every request to that server with no visible error.
                val url = etUrl.text.toString().replace(" ", "").trim()
                val user = etUser.text.toString().trim()
                val pass = etPass.text.toString().trim()
                val epgUrl = etEpg.text.toString().replace(" ", "").trim()
                if (url.isNotEmpty() && user.isNotEmpty()) {
                    lifecycleScope.launch {
                        // Keeps every provider's favorites unless this one's username changed.
                        repository.applyExtraProviderEdit(index, url, user, pass, etNick.text.toString().trim(), epgUrl)
                        extraServers.clear(); extraServers.addAll(prefs.getExtraServersWithNick())
                        Toast.makeText(this@SettingsActivity, "Provider updated. Reloading channel lists…", Toast.LENGTH_LONG).show()
                        updateServerList()
                        reloadListsInBackground(primaryChanged = false)
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // "Add Source" used to always mean "Add Provider" (Xtream). Now offers a second, genuinely
    // different kind of source — an M3U playlist that coexists as its own toggleable entry
    // (Settings > Providers) rather than replacing your primary login the way LoginActivity's
    // M3U import does — see XtreamRepository.importM3uAsSecondarySource kdoc.
    private fun showAddSourceTypeDialog() {
        val options = arrayOf("Xtream Provider", "M3U Playlist")
        AlertDialog.Builder(this)
            .setTitle("Add Source")
            .setItems(options) { _, which ->
                if (which == 0) showAddServerDialog() else showAddM3uSourceDialog()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAddM3uSourceDialog() {
        val etNick = android.widget.EditText(this).apply {
            hint = "Nickname (e.g. UK Sports)"
            setPadding(48, 24, 48, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("M3U Playlist")
            .setView(etNick)
            .setPositiveButton("Next") { _, _ ->
                val nick = etNick.text.toString().trim().ifBlank { "M3U Playlist" }
                val options = arrayOf("Enter M3U URL", "Choose file")
                AlertDialog.Builder(this)
                    .setTitle(nick)
                    .setItems(options) { _, which ->
                        if (which == 0) {
                            showM3uSourceUrlDialog(nick)
                        } else {
                            pendingM3uSourceNickname = nick
                            com.iptvapp.util.FilePicker.open(this, m3uSourceFileLauncher, arrayOf("*/*", "text/*", "audio/x-mpegurl"), "Use the playlist's web address instead.")
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showM3uSourceUrlDialog(nickname: String) {
        val input = android.widget.EditText(this).apply {
            hint = "http://example.com/playlist.m3u"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setPadding(48, 24, 48, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("M3U URL")
            .setView(input)
            .setPositiveButton("Import") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isEmpty()) return@setPositiveButton
                lifecycleScope.launch {
                    val result = repository.importM3uAsSecondarySourceFromUrl(nickname, url)
                    handleM3uSourceImportResult(nickname, result)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // m3u rows have no credentials for the normal Edit flow (showEditServerDialog) to edit —
    // just a nickname, so this is deliberately a smaller dialog rather than reusing that one.
    private fun showRenameM3uSourceDialog(index: Int, currentNick: String) {
        val input = android.widget.EditText(this).apply {
            setText(currentNick)
            setPadding(48, 24, 48, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("Rename Source")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val newNick = input.text.toString().trim().ifBlank { currentNick }
                val updated = extraServers[index].toMutableList()
                while (updated.size < 4) updated.add("")
                updated[3] = newNick
                extraServers[index] = updated
                lifecycleScope.launch {
                    prefs.saveExtraServersWithNick(extraServers)
                    updateServerList()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private suspend fun importM3uSource(nickname: String, sourceUrl: String?, content: String) {
        handleM3uSourceImportResult(nickname, repository.importM3uAsSecondarySource(nickname, sourceUrl, content))
    }

    private fun handleM3uSourceImportResult(nickname: String, result: Resource<Int>) {
        when (result) {
            is Resource.Success -> {
                lifecycleScope.launch {
                    extraServers.clear()
                    extraServers.addAll(prefs.getExtraServersWithNick())
                    updateServerList()
                }
                Toast.makeText(this@SettingsActivity, "Imported ${result.data} channels as \"$nickname\"", Toast.LENGTH_SHORT).show()
            }
            is Resource.Error -> Toast.makeText(this@SettingsActivity, "Import failed: ${result.message}", Toast.LENGTH_SHORT).show()
            else -> {}
        }
    }

    private fun showAddServerDialog() {
        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
        }
        // Android's autofill service treats these as a generic login form and will silently
        // suggest/inject the already-saved primary account's credentials into them — which
        // looked exactly like "I typed a different provider's login but it reverted to mine"
        // since the overwrite happens before the fields are ever read. Opting every field out
        // of autofill (importantForAutofill + a no-op autofillHints) stops that substitution.
        fun android.widget.EditText.disableAutofill() {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                setAutofillHints(null)
            }
        }
        val etNick = android.widget.EditText(this).apply { hint = "Nickname (optional)"; disableAutofill() }
        val etUrl  = android.widget.EditText(this).apply { hint = "Provider URL (http://...)"; disableAutofill() }
        val etUser = android.widget.EditText(this).apply { hint = "Username"; disableAutofill() }
        val etPass = android.widget.EditText(this).apply {
            hint = "Password"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            disableAutofill()
        }
        val cbShowPass = android.widget.CheckBox(this).apply {
            text = "Show password"
            setOnCheckedChangeListener { _, checked ->
                etPass.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    if (checked) android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    else android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                etPass.setSelection(etPass.text.length)
            }
        }
        val etEpg = android.widget.EditText(this).apply {
            hint = "EPG URL (optional, http://...)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            disableAutofill()
        }
        val tvTestResult = android.widget.TextView(this).apply {
            textSize = 12f
            setPadding(0, 12, 0, 0)
            visibility = View.GONE
        }
        // Nothing validated a provider's credentials before saving it — a typo'd URL or wrong
        // password just got saved silently and only surfaced later (or never) as an unrelated
        // failure elsewhere. This tests the actual connection right here, before Add is tapped.
        val btnTest = android.widget.Button(this).apply {
            text = "Test Connection"
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#333333"))
            setOnClickListener {
                val url = etUrl.text.toString().replace(" ", "").trim()
                val user = etUser.text.toString().trim()
                val pass = etPass.text.toString().trim()
                if (url.isBlank() || user.isBlank()) {
                    Toast.makeText(this@SettingsActivity, "Enter a URL and username first", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                isEnabled = false
                tvTestResult.visibility = View.VISIBLE
                tvTestResult.text = "Testing…"
                tvTestResult.setTextColor(Color.parseColor("#888888"))
                lifecycleScope.launch {
                    val result = repository.testProviderConnection(url, user, pass)
                    isEnabled = true
                    if (result.reachable) {
                        tvTestResult.text = "✓ Connected (${result.responseMs}ms)"
                        tvTestResult.setTextColor(Color.parseColor("#4CD964"))
                    } else {
                        tvTestResult.text = "✗ Failed — ${result.error}"
                        tvTestResult.setTextColor(Color.parseColor("#FF6B6B"))
                    }
                }
            }
        }
        layout.addView(etNick); layout.addView(etUrl); layout.addView(etUser); layout.addView(etPass); layout.addView(cbShowPass); layout.addView(etEpg)
        layout.addView(btnTest); layout.addView(tvTestResult)
        AlertDialog.Builder(this)
            .setTitle("Add Provider")
            .setView(layout)
            .setPositiveButton("Add") { _, _ ->
                val url  = etUrl.text.toString().replace(" ", "").trim()
                val user = etUser.text.toString().trim()
                val pass = etPass.text.toString().trim()
                val epgUrl = etEpg.text.toString().replace(" ", "").trim()
                if (url.isNotEmpty() && user.isNotEmpty()) {
                    lifecycleScope.launch {
                        val fresh = prefs.getExtraServersWithNick().toMutableList()
                        fresh.add(listOf(url, user, pass, etNick.text.toString().trim(), epgUrl))
                        extraServers.clear()
                        extraServers.addAll(fresh)
                        prefs.saveExtraServersWithNick(extraServers)
                        Toast.makeText(this@SettingsActivity, "Provider added. Downloading its channels…", Toast.LENGTH_LONG).show()
                        updateServerList()
                        loadAddedProviderInBackground(fresh.size - 1, etNick.text.toString().trim().ifEmpty { user })
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun setupTraktSection() {
        refreshTraktStatus()
        binding.btnTraktConnect.setOnClickListener { showTraktConnectDialog() }
        binding.btnTraktDisconnect.setOnClickListener {
            lifecycleScope.launch {
                traktManager.disconnect()
                refreshTraktStatus()
                Toast.makeText(this@SettingsActivity, "Disconnected from Trakt", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnTraktSyncHistory.setOnClickListener {
            binding.btnTraktSyncHistory.isEnabled = false
            binding.tvTraktSyncStatus.text = "Syncing watched history from Trakt…"
            lifecycleScope.launch {
                val result = traktManager.syncWatchedHistoryBack()
                binding.btnTraktSyncHistory.isEnabled = true
                val unmatchedCount = result.unmatchedMovies.size + result.unmatchedShows.size
                binding.tvTraktSyncStatus.text =
                    "Matched ${result.moviesMatched} movies, ${result.showsMatched} shows " +
                        "(${result.episodesMarked} episodes marked watched) — tap to view"
                binding.tvTraktSyncStatus.setOnClickListener {
                    showTraktSyncResultDialog(result)
                }
            }
        }
    }

    // One combined dialog: matched shows are real list rows you can tap straight into
    // SeriesDetailActivity (same extras Home's own primary-series list passes); unmatched
    // titles/movies are shown as plain reference text below since they have no local series to
    // open. Movies aren't listed as tappable rows since there's no per-title movie detail deep
    // link as useful as jumping into a show's episode list.
    private fun showTraktSyncResultDialog(result: com.iptvapp.trakt.TraktManager.SyncBackResult) {
        val container = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density + 0.5f).toInt()
        container.setPadding(dp(8), dp(8), dp(8), dp(8))

        val dialog = AlertDialog.Builder(this)
            .setTitle("Trakt Watched History")
            .setView(android.widget.ScrollView(this).apply { addView(container) })
            .setPositiveButton("Close", null)
            .show()

        if (result.matchedShows.isNotEmpty()) {
            container.addView(android.widget.TextView(this).apply {
                text = "Shows (tap to open):"
                setPadding(dp(8), dp(8), dp(8), dp(4))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            result.matchedShows.forEach { show ->
                container.addView(android.widget.TextView(this).apply {
                    text = show.name
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    isClickable = true
                    isFocusable = true
                    val outValue = android.util.TypedValue()
                    theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
                    setBackgroundResource(outValue.resourceId)
                    setOnClickListener {
                        dialog.dismiss()
                        startActivity(Intent(this@SettingsActivity, com.iptvapp.ui.series.SeriesDetailActivity::class.java).apply {
                            putExtra("series_id", show.seriesId)
                            putExtra("series_name", show.name)
                            putExtra("series_cover", show.cover)
                            putExtra("series_genre", show.genre)
                            putExtra("series_rating", show.rating)
                            putExtra("series_plot", show.plot)
                        })
                    }
                })
            }
        }

        if (result.unmatchedMovies.isNotEmpty() || result.unmatchedShows.isNotEmpty()) {
            container.addView(android.widget.TextView(this).apply {
                text = "Not found in your library:"
                setPadding(dp(8), dp(16), dp(8), dp(4))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            (result.unmatchedMovies + result.unmatchedShows).forEach { title ->
                container.addView(android.widget.TextView(this).apply {
                    text = "•  $title"
                    setPadding(dp(16), dp(4), dp(16), dp(4))
                })
            }
        }

        if (result.matchedShows.isEmpty() && result.unmatchedMovies.isEmpty() && result.unmatchedShows.isEmpty()) {
            container.addView(android.widget.TextView(this).apply {
                text = "No watched movies or shows found on Trakt."
                setPadding(dp(16), dp(16), dp(16), dp(16))
            })
        }
    }

    private fun refreshTraktStatus() {
        lifecycleScope.launch {
            if (!traktManager.isConfigured) {
                binding.tvTraktStatus.text = "Trakt is not configured for this build"
                binding.btnTraktConnect.visibility = View.GONE
                binding.btnTraktDisconnect.visibility = View.GONE
                binding.btnTraktSyncHistory.visibility = View.GONE
                return@launch
            }
            val connected = traktManager.isConnected.first()
            if (connected) {
                val lastError = traktManager.lastScrobbleError.value
                val lastSent = traktManager.lastScrobbleSent.value
                binding.tvTraktStatus.text = when {
                    lastError != null -> "✓ Connected — last scrobble failed: $lastError"
                    // A scrobble that "succeeded" but never crossed Trakt's own ~80% watched
                    // threshold produces zero watched-history entries with no error anywhere —
                    // showing what was actually sent makes that silent case diagnosable.
                    lastSent != null -> "✓ Connected — last sent to Trakt: $lastSent"
                    else -> "✓ Connected — scrobbling your watch activity"
                }
                binding.btnTraktConnect.visibility = View.GONE
                binding.btnTraktDisconnect.visibility = View.VISIBLE
                binding.btnTraktSyncHistory.visibility = View.VISIBLE
            } else {
                binding.tvTraktStatus.text = "Not connected"
                binding.btnTraktConnect.visibility = View.VISIBLE
                binding.btnTraktDisconnect.visibility = View.GONE
                binding.btnTraktSyncHistory.visibility = View.GONE
            }
        }
    }

    private fun showTraktConnectDialog() {
        val messageView = android.widget.TextView(this).apply {
            text = "Contacting Trakt…"
            setPadding(48, 24, 48, 24)
            textSize = 16f
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Connect to Trakt")
            .setView(messageView)
            .setNegativeButton("Cancel", null)
            .setCancelable(false)
            .create()
        dialog.show()

        traktAuthJob?.cancel()
        traktAuthJob = lifecycleScope.launch {
            traktManager.startDeviceAuth { result ->
                runOnUiThread {
                    when (result) {
                        is com.iptvapp.trakt.TraktDeviceAuthResult.Pending -> {
                            messageView.text = "1. On any device, go to:\n${result.verificationUrl}\n\n" +
                                "2. Enter this code:\n\n${result.userCode}\n\n" +
                                "Waiting for you to authorize…"
                        }
                        is com.iptvapp.trakt.TraktDeviceAuthResult.Success -> {
                            dialog.dismiss()
                            Toast.makeText(this@SettingsActivity, "Connected to Trakt", Toast.LENGTH_SHORT).show()
                            refreshTraktStatus()
                        }
                        is com.iptvapp.trakt.TraktDeviceAuthResult.Expired -> {
                            dialog.dismiss()
                            Toast.makeText(this@SettingsActivity, "Trakt code expired — try again", Toast.LENGTH_SHORT).show()
                        }
                        is com.iptvapp.trakt.TraktDeviceAuthResult.Denied -> {
                            dialog.dismiss()
                            Toast.makeText(this@SettingsActivity, "Trakt authorization denied", Toast.LENGTH_SHORT).show()
                        }
                        is com.iptvapp.trakt.TraktDeviceAuthResult.Error -> {
                            dialog.dismiss()
                            Toast.makeText(this@SettingsActivity, "Trakt error: ${result.message}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    private fun setupSyncSection() {
        binding.tvSyncStatus.text = ""
        lifecycleScope.launch {
            val ownCode = syncManager.getOwnSyncCode().take(8).uppercase()
            val summary = syncManager.getLastSyncSummary()
            binding.tvSyncStatus.text = if (ownCode.isNotEmpty()) "Your sync code: $ownCode\n$summary" else summary
            // Pre-fill pairing code field if one is saved
            val existing = prefs.getSyncGistId()
            if (existing.isNotBlank()) binding.etPairingCode.setText(existing.take(8).uppercase())
        }
        binding.btnSavePairingCode.setOnClickListener {
            val code = binding.etPairingCode.text.toString().trim()
            lifecycleScope.launch {
                syncManager.setPairingCode(code)
                if (code.isNotBlank()) prefs.addSavedPairingCode(code.uppercase())
                Toast.makeText(this@SettingsActivity, if (code.isBlank()) "Pairing code cleared" else "Paired ✓ — tap Pull from Cloud", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnSavedPairingCodes.setOnClickListener { showSavedPairingCodesDialog() }
        binding.btnJoinWatchParty.setOnClickListener { showJoinWatchPartyDialog() }
        binding.switchSyncEnabled.setOnCheckedChangeListener { _, enabled ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setSyncEnabled(enabled) }
            if (enabled) scheduleAutoSync() else cancelAutoSync()
        }
        binding.switchTunneledPlayback.setOnCheckedChangeListener { _, enabled ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setTunneledPlaybackEnabled(enabled) }
        }
        binding.switchDv7Fallback.setOnCheckedChangeListener { _, enabled ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setDv7FallbackEnabled(enabled) }
        }
        binding.switchAudioPassthroughFallback.setOnCheckedChangeListener { _, enabled ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setAudioPassthroughFallbackEnabled(enabled) }
        }
        binding.switchAutoplayNextEpisode.setOnCheckedChangeListener { _, enabled ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setAutoplayNextEpisodeEnabled(enabled) }
        }
        binding.rgExtraBuffering.setOnCheckedChangeListener { _, checkedId ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            val mode = when (checkedId) {
                R.id.rbBufferAuto -> com.iptvapp.data.local.ExtraBuffering.AUTO
                R.id.rbBufferOff -> com.iptvapp.data.local.ExtraBuffering.OFF
                else -> com.iptvapp.data.local.ExtraBuffering.ON
            }
            lifecycleScope.launch { prefs.setExtraBufferingMode(mode) }
        }
        binding.switchAutoBackupStream.setOnCheckedChangeListener { _, enabled ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setAutoBackupStreamOnFreeze(enabled) }
        }
        binding.switchCombineDuplicates.setOnCheckedChangeListener { _, enabled ->
            updateGroupingDependency(enabled)
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setCombineDuplicates(enabled) }
        }
        binding.rowSmartChannels.setOnClickListener { showSmartChoice("Smart Channels", listOf("Off", "Group verified duplicates")) { which ->
            lifecycleScope.launch {
                prefs.setSmartChannelDisplay(if (which == 1) com.iptvapp.util.SmartChannels.DISPLAY_GROUP else com.iptvapp.util.SmartChannels.DISPLAY_OFF)
                // Grouping duplicates only shows when duplicates are combined, so turn that on with it.
                if (which == 1 && !prefs.combineDuplicates.first()) {
                    prefs.setCombineDuplicates(true)
                    isLoadingSettings = true
                    binding.switchCombineDuplicates.isChecked = true
                    isLoadingSettings = false
                }
                binding.tvSmartChannelsValue.text = com.iptvapp.util.SmartChannels.displayLabel(prefs.smartChannelDisplay.first())
            }
        } }
        binding.rowSmartBackup.setOnClickListener { showSmartChoice("Automatic backup", listOf("Off", "On for verified groups")) { which ->
            lifecycleScope.launch {
                prefs.setSmartAutoBackup(if (which == 1) com.iptvapp.util.SmartChannels.BACKUP_ON else com.iptvapp.util.SmartChannels.BACKUP_OFF)
                binding.tvSmartBackupValue.text = com.iptvapp.util.SmartChannels.backupLabel(prefs.smartAutoBackup.first())
            }
        } }
        binding.rowSmartPreferred.setOnClickListener { showSmartChoice("Preferred source", listOf("Prefer my selected source", "Automatically choose a healthy source")) { which ->
            lifecycleScope.launch {
                prefs.setSmartPreferHealthy(if (which == 1) com.iptvapp.util.SmartChannels.PREFER_HEALTHY else com.iptvapp.util.SmartChannels.PREFER_SELECTED)
                binding.tvSmartPreferredValue.text = com.iptvapp.util.SmartChannels.preferLabel(prefs.smartPreferHealthy.first())
            }
        } }
        binding.rowManageSmartChannels.setOnClickListener {
            startActivity(com.iptvapp.ui.smart.SmartChannelManageActivity.intent(this))
        }
        binding.rowTimeshift.setOnClickListener { showTimeshiftDialog() }
        binding.rowPictureMode.setOnClickListener { showPictureModeDialog() }
        binding.rowSportsMode.setOnClickListener { showSportsModeDialog() }
        binding.rowFrameRateMatch.setOnClickListener { showFrameRateMatchDialog() }
        binding.switchSportsScore.setOnCheckedChangeListener { _, enabled ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setSportsScoreOverlay(enabled) }
        }
        binding.rowFavoriteTeams.setOnClickListener { showFavoriteTeamsDialog() }
        binding.rowEpgHealth.setOnClickListener { startActivity(com.iptvapp.ui.epg.EpgHealthActivity.intent(this)) }
        binding.rowPairedDevices.setOnClickListener { com.iptvapp.ui.handoff.PairedDevicesUi.show(this) }
        binding.rowEasyTransfer.setOnClickListener { startActivity(com.iptvapp.ui.setup.EasyTransferActivity.intent(this)) }
        binding.rowDeviceTransferGuide.setOnClickListener { showDeviceTransferGuide() }
        setupCarBoxPairing()
        setupEasyMode()
        binding.switchSeekPreview.setOnCheckedChangeListener { _, enabled ->
            // Loading the saved value must not save it (before v8.59 opening Settings wrote this key).
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setSeekPreviewPictures(enabled) }
        }
        binding.switchSeekPreviewOneStream.setOnCheckedChangeListener { _, enabled ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setSeekPreviewOneStream(enabled) }
        }
        binding.switchGameAlerts.setOnCheckedChangeListener { _, enabled ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setGameAlerts(enabled) }
        }
        binding.switchLiveScores.setOnCheckedChangeListener { _, enabled ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setLiveScores(enabled) }
        }
        binding.rowTuningEngine.setOnClickListener { showTuningEngineDialog() }
        binding.rowHiddenChannels.setOnClickListener { showHiddenChannelsDialog() }
        binding.rowMoveFavorites.setOnClickListener { startActivity(com.iptvapp.ui.favorites.MoveFavoritesActivity.intent(this)) }
        refreshHiddenChannelsCount()
        binding.rowReminderLeadTime.setOnClickListener { showReminderLeadTimeDialog() }
        binding.rowShowAlerts.setOnClickListener { showShowAlertsDialog() }
        binding.switchPipEnabled.setOnCheckedChangeListener { _, enabled ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            lifecycleScope.launch { prefs.setPipEnabled(enabled) }
        }
        binding.btnSyncUp.setOnClickListener {
            binding.tvSyncStatus.text = "Pushing to cloud..."
            binding.btnSyncUp.isEnabled = false
            binding.btnSyncDown.isEnabled = false
            lifecycleScope.launch {
                val result = syncManager.syncUp()
                binding.tvSyncStatus.text = result
                binding.btnSyncUp.isEnabled = true
                binding.btnSyncDown.isEnabled = true
                Toast.makeText(this@SettingsActivity, result, Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnSyncDown.setOnClickListener {
            binding.tvSyncStatus.text = "Pulling from cloud..."
            binding.btnSyncUp.isEnabled = false
            binding.btnSyncDown.isEnabled = false
            lifecycleScope.launch {
                val result = syncManager.syncDown()
                binding.tvSyncStatus.text = result
                binding.btnSyncUp.isEnabled = true
                binding.btnSyncDown.isEnabled = true
                Toast.makeText(this@SettingsActivity, result, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showSavedPairingCodesDialog() {
        lifecycleScope.launch {
            val codes = prefs.getSavedPairingCodes()
            if (codes.isEmpty()) {
                Toast.makeText(this@SettingsActivity, "No saved codes yet — pair with one first", Toast.LENGTH_SHORT).show()
                return@launch
            }
            // Long-press an entry to remove it — same convention as favorite folders' "hold to
            // manage" pattern elsewhere in this screen, rather than a separate edit mode.
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Saved Pairing Codes")
                .setItems(codes.toTypedArray()) { _, i ->
                    val code = codes[i]
                    binding.etPairingCode.setText(code)
                    lifecycleScope.launch {
                        syncManager.setPairingCode(code)
                        prefs.addSavedPairingCode(code)
                        Toast.makeText(this@SettingsActivity, "Paired with $code ✓ — tap Pull from Cloud", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("Manage") { _, _ -> showManagePairingCodesDialog(codes) }
                .show()
        }
    }

    /** Resolves an entered watch-party code and launches PlayerActivity with the party doc's
     * content extras plus watch_party_code, so PlayerActivity attaches the member listener in
     * onCreate instead of starting a fresh unsynced playback. */
    private fun showJoinWatchPartyDialog() {
        val input = android.widget.EditText(this).apply {
            hint = "e.g. ab12cd34"
            setPadding(48, 32, 48, 32)
        }
        AlertDialog.Builder(this)
            .setTitle("Join Watch Party")
            .setMessage("Enter the code shown on the host's screen.")
            .setView(input)
            .setPositiveButton("Join") { _, _ ->
                val code = input.text.toString().trim()
                if (code.isBlank()) return@setPositiveButton
                lifecycleScope.launch {
                    // No internet, or the party service didn't answer: said here, as the player does.
                    val state = try {
                        watchPartyManager.joinParty(code)
                    } catch (e: Exception) {
                        com.iptvapp.util.rethrowIfCancelled(e)
                        Toast.makeText(this@SettingsActivity, "Couldn't reach the Watch Party. Check the internet connection and try again.", Toast.LENGTH_LONG).show()
                        return@launch
                    }
                    if (state == null) {
                        Toast.makeText(this@SettingsActivity, "Party not found", Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    launchPlayerForWatchParty(state)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private suspend fun launchPlayerForWatchParty(state: com.iptvapp.sync.WatchPartyState) {
        val content = state.content
        val intent = Intent(this@SettingsActivity, com.iptvapp.ui.player.PlayerActivity::class.java)
        intent.putExtra("watch_party_code", state.code)
        intent.putExtra("stream_title", content.title)
        // A party can be created paused, waiting for people to join before the host presses play
        // (see WatchPartyManager.startParty) — join at the party's actual current position/state
        // instead of always auto-playing from wherever this device's own catalog happens to start.
        if (content.contentType != "LIVE") {
            intent.putExtra("resume_ms", state.positionMs)
            intent.putExtra("watch_party_start_paused", !state.isPlaying)
        }
        when (content.contentType) {
            "LIVE" -> {
                intent.putExtra("is_vod", false)
                intent.putExtra("stream_id", content.streamId)
                intent.putExtra("server_index", content.serverIndex)
                intent.putExtra("merged_stream_id", content.mergedStreamId)
                val url = try {
                    if (content.serverIndex != -1) repository.getMergedLiveStreamUrl(content.serverIndex, content.mergedStreamId)
                    else repository.getLiveStreamUrl(content.streamId)
                } catch (e: Exception) {
                    Toast.makeText(this@SettingsActivity, "Couldn't load party's channel", Toast.LENGTH_SHORT).show()
                    return
                }
                // Building a URL never fails for a catalog id that simply doesn't exist on this
                // device's own provider (XtreamUrlBuilder is pure string construction, no upfront
                // validation) -- launching PlayerActivity on a URL like that used to just sit in
                // its generic buffering/retry loop with zero Watch-Party-specific error, since a
                // request that keeps returning SOME response (even a provider error page) never
                // hits a hard connection exception the retry ladder would treat as a give-up.
                // checkStreamHealth actually probes the URL first so this is caught immediately,
                // before ever launching a player that would otherwise just hang.
                if (!repository.checkStreamHealth(url)) {
                    Toast.makeText(this@SettingsActivity, "Couldn't join Watch Party — this channel isn't available on your provider", Toast.LENGTH_LONG).show()
                    return
                }
                intent.putExtra("stream_url", url)
            }
            "EPISODE" -> {
                val url = if (content.episodeId.isBlank()) null else try {
                    repository.getSeriesEpisodeUrl(content.episodeId, content.containerExtension)
                } catch (e: Exception) { null }
                val healthy = url != null && repository.checkStreamHealth(url)
                if (!healthy) {
                    // Same reasoning as the VOD branch below — the host's exact episodeId/
                    // seriesId doesn't exist on this device's own provider, so fall back to
                    // searching this device's own series catalog by name before giving up.
                    offerWatchPartyEpisodeTitleFallback(state)
                    return
                }
                intent.putExtra("is_vod", true)
                intent.putExtra("stream_url", url)
                intent.putExtra("series_id", content.seriesId)
                intent.putExtra("season_num", content.seasonNum)
                intent.putExtra("episode_num", content.episodeNum)
                intent.putExtra("sync_episode_id", content.episodeId)
            }
            else -> { // VOD
                val url = try {
                    if (content.serverIndex != -1) repository.getMergedVodStreamUrl(content.serverIndex, content.mergedStreamId, content.containerExtension)
                    else repository.getVodStreamUrl(content.streamId, content.containerExtension)
                } catch (e: Exception) { null }
                val healthy = url != null && repository.checkStreamHealth(url)
                if (!healthy) {
                    // The host's exact catalog id doesn't exist on this device's own provider —
                    // common when both accounts carry the same movie under a different id (e.g.
                    // one provider prefixes titles with a language code the other doesn't, or one
                    // has extra text appended). Fall back to searching this device's own catalogs
                    // by title before giving up entirely.
                    offerWatchPartyVodTitleFallback(state)
                    return
                }
                intent.putExtra("is_vod", true)
                intent.putExtra("stream_id", content.streamId)
                intent.putExtra("server_index", content.serverIndex)
                intent.putExtra("merged_stream_id", content.mergedStreamId)
                intent.putExtra("stream_url", url)
            }
        }
        startActivity(intent)
    }

    /** Watch Party VOD fallback: the host's exact catalog id isn't on this device's own provider,
     * so search this device's own catalogs by (normalized) title instead. Shows a picker when more
     * than one match comes back — e.g. the same movie exists on both a primary and a merged
     * provider, or under a couple of near-duplicate listings — rather than guessing which to play. */
    private suspend fun offerWatchPartyVodTitleFallback(state: com.iptvapp.sync.WatchPartyState) {
        val hostTitle = state.content.title
        val matches = try {
            repository.findWatchPartyVodMatches(hostTitle)
        } catch (e: Exception) {
            com.iptvapp.util.rethrowIfCancelled(e)
            emptyList()
        }
        if (matches.isEmpty()) {
            Toast.makeText(this@SettingsActivity, "Couldn't join Watch Party — \"$hostTitle\" isn't available on your provider", Toast.LENGTH_LONG).show()
            return
        }
        if (matches.size == 1) {
            launchWatchPartyVodMatch(state, matches[0])
            return
        }
        // setMessage + setItems on the same AlertDialog.Builder are mutually exclusive — Android
        // silently drops the items list and shows only the message text when both are set, which
        // is exactly why the picker never appeared (the "N close matches" text showed with no
        // actual choices). The match count goes in the title instead so setItems alone renders.
        val labels = matches.map { it.title }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Which \"$hostTitle\"? (${matches.size} matches)")
            .setItems(labels) { _, which -> launchWatchPartyVodMatch(state, matches[which]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun launchWatchPartyVodMatch(state: com.iptvapp.sync.WatchPartyState, match: com.iptvapp.data.repository.XtreamRepository.WatchPartyVodMatch) {
        lifecycleScope.launch {
            val url = try {
                if (match.serverIndex != -1) repository.getMergedVodStreamUrl(match.serverIndex, match.streamId, match.containerExtension)
                else repository.getVodStreamUrl(match.streamId, match.containerExtension)
            } catch (e: Exception) { null }
            if (url == null || !repository.checkStreamHealth(url)) {
                Toast.makeText(this@SettingsActivity, "Couldn't load \"${match.title}\"", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val intent = Intent(this@SettingsActivity, com.iptvapp.ui.player.PlayerActivity::class.java)
            intent.putExtra("watch_party_code", state.code)
            intent.putExtra("watch_party_content_substituted", true)
            intent.putExtra("stream_title", state.content.title)
            intent.putExtra("resume_ms", state.positionMs)
            intent.putExtra("watch_party_start_paused", !state.isPlaying)
            intent.putExtra("is_vod", true)
            intent.putExtra("stream_id", match.streamId)
            intent.putExtra("server_index", match.serverIndex)
            intent.putExtra("merged_stream_id", if (match.serverIndex != -1) match.streamId else -1)
            intent.putExtra("stream_url", url)
            startActivity(intent)
        }
    }

    /** Episode equivalent of offerWatchPartyVodTitleFallback — the host's exact seriesId/
     * episodeId isn't on this device's own provider, so search this device's own series catalog
     * by name, then look up the matching season/episode within each series match. */
    private suspend fun offerWatchPartyEpisodeTitleFallback(state: com.iptvapp.sync.WatchPartyState) {
        val content = state.content
        val seriesName = content.seriesName.ifBlank { content.title }
        val matches = try {
            repository.findWatchPartyEpisodeMatch(seriesName, content.seasonNum, content.episodeNum)
        } catch (e: Exception) {
            com.iptvapp.util.rethrowIfCancelled(e)
            emptyList()
        }
        if (matches.isEmpty()) {
            Toast.makeText(this@SettingsActivity, "Couldn't join Watch Party — \"$seriesName\" S${content.seasonNum}E${content.episodeNum} isn't available on your provider", Toast.LENGTH_LONG).show()
            return
        }
        if (matches.size == 1) {
            launchWatchPartyEpisodeMatch(state, matches[0])
            return
        }
        val labels = matches.map { it.seriesTitle }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Which \"$seriesName\"? (${matches.size} matches)")
            .setItems(labels) { _, which -> launchWatchPartyEpisodeMatch(state, matches[which]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun launchWatchPartyEpisodeMatch(state: com.iptvapp.sync.WatchPartyState, match: com.iptvapp.data.repository.XtreamRepository.WatchPartyEpisodeMatch) {
        lifecycleScope.launch {
            val url = try {
                if (match.serverIndex != -1) repository.getMergedSeriesEpisodeUrl(match.serverIndex, match.episodeId, match.containerExtension)
                else repository.getSeriesEpisodeUrl(match.episodeId, match.containerExtension)
            } catch (e: Exception) { null }
            if (url == null || !repository.checkStreamHealth(url)) {
                Toast.makeText(this@SettingsActivity, "Couldn't load \"${match.seriesTitle}\"", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val intent = Intent(this@SettingsActivity, com.iptvapp.ui.player.PlayerActivity::class.java)
            intent.putExtra("watch_party_code", state.code)
            intent.putExtra("watch_party_content_substituted", true)
            intent.putExtra("stream_title", state.content.title)
            intent.putExtra("resume_ms", state.positionMs)
            intent.putExtra("watch_party_start_paused", !state.isPlaying)
            intent.putExtra("is_vod", true)
            intent.putExtra("series_id", match.seriesId)
            intent.putExtra("season_num", state.content.seasonNum)
            intent.putExtra("episode_num", state.content.episodeNum)
            intent.putExtra("sync_episode_id", match.episodeId)
            intent.putExtra("sync_server_index", match.serverIndex)
            intent.putExtra("handoff_series_id", match.seriesId)
            intent.putExtra("stream_url", url)
            startActivity(intent)
        }
    }

    private fun showManagePairingCodesDialog(codes: List<String>) {
        val checked = BooleanArray(codes.size)
        AlertDialog.Builder(this)
            .setTitle("Remove Saved Codes")
            .setMultiChoiceItems(codes.toTypedArray(), checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("Remove Selected") { _, _ ->
                lifecycleScope.launch {
                    codes.forEachIndexed { i, code -> if (checked[i]) prefs.removeSavedPairingCode(code) }
                    Toast.makeText(this@SettingsActivity, "Removed", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // Was hardcoded to the primary server only (a single prefs.credentials read) — now tests
    // every currently-active provider (primary + enabled merged/secondary ones), same list
    // Provider Health already covers, since "test all the active providers" should mean exactly
    // that rather than just the one account this screen happens to be logged in as.
    private suspend fun runSpeedTest() {
        binding.btnSpeedTest.isEnabled = false
        binding.tvSpeedTestResult.text = "Testing all active providers…"
        try {
            val results = repository.runSpeedTestForAllProviders()
            binding.tvSpeedTestResult.text = results.joinToString("\n\n") { r ->
                val tcpStr = if (r.tcpAvgMs != null) "TCP Ping: ${r.tcpAvgMs}ms avg (${r.tcpSuccessCount}/3)" else "TCP Ping: failed"
                val httpStr = if (r.httpMs != null) "HTTP Response: ${r.httpMs}ms" else "HTTP Response: failed"
                // TCP/HTTP only prove the server itself answers — neither ever requests a real
                // stream, so a provider can "ping" fine here while actual playback is broken
                // (rate-limited account, blocked subscription, misconfigured stream endpoint).
                // This line is the only one that actually tries to play something.
                val streamStr = when (r.streamPlayable) {
                    true -> "Stream Test: ✓ playable"
                    false -> "Stream Test: ✗ NOT playable — server responds but streams don't work"
                    null -> "Stream Test: no channel to test (catalog empty)"
                }
                // Only present when streamPlayable was true (see measureStreamThroughputMbps's
                // call site kdoc) — a real download-speed measurement in addition to the above
                // "does it respond at all" checks, which say nothing about whether it's fast
                // enough to actually stream without buffering.
                val speedStr = r.throughputMbps?.let { "\nDownload Speed: ${"%.1f".format(it)} Mbps" } ?: ""
                val errorLine = r.error?.let { "\n$it" } ?: ""
                "${r.nickname}\n$tcpStr\n$httpStr\n$streamStr$speedStr\nServer: ${r.host}$errorLine"
            }
        } catch (e: Exception) {
            binding.tvSpeedTestResult.text = "Error: ${e.message}"
        } finally {
            binding.btnSpeedTest.isEnabled = true
        }
    }

    companion object {
        /** Opens this section index (panel order) when set: Family Support uses it. */
        const val EXTRA_OPEN_PANEL = "open_panel"

        // android:tag values the Rack styles put on views (styles_settings.xml has the full list),
        // read by applyRackAccent / wireToggleRows.
        private const val TAG_TOGGLE_ROW = "toggleRow"
        private const val EXTRA_A11Y_RETURN_TO = "a11y_return_to"
        private const val TAG_TOGGLE = "toggle"
        private const val TAG_SEGMENT = "segment"
        private const val TAG_ACCENT_FILL = "accentFill"
        private const val TAG_ACCENT_OUTLINE = "accentOutline"
        private const val TAG_ACCENT_ICON = "accentIcon"
        private const val TAG_ACCENT_TEXT = "accentText"
        private const val TAG_ACCENT_DOT = "accentDot"
    }

    private suspend fun buildBackupJson(scope: BackupScope = BackupScope()): JSONObject = withContext(Dispatchers.IO) {
        val creds = prefs.credentials.first()
        JSONObject().apply {
            // Login + core playback/EPG settings + tab visibility are always included — a
            // backup missing the login is useless, and these are small enough to never be
            // worth excluding (see BackupScope kdoc).
            put("serverUrl", creds.serverUrl)
            put("username", creds.username)
            put("password", creds.password)
            put("epgUrl", prefs.epgUrl.first())
            put("preferredFormat", prefs.preferredFormat.first())
            put("preferredAudioLanguage", prefs.preferredAudioLanguage.first())
            put("preferredSubtitleLanguage", prefs.preferredSubtitleLanguage.first())
            put("epgAutoRefreshHours", prefs.epgAutoRefreshHours.first())
            put("epgRefreshMissingOnly", prefs.epgRefreshMissingOnly.first())
            put("usaOnlyChannels", prefs.usaOnlyChannels.first())
            put("showMovies", prefs.showMovies.first())
            put("showSeries", prefs.showSeries.first())
            put("showWatching", prefs.showWatching.first())
            put("showProviders", prefs.showProviders.first())
            // Display/playback/misc toggles — previously missing from every backup entirely,
            // so restoring onto a new device silently reset all of these to defaults instead of
            // "get back to exactly how I had it." No security reason to exclude any of these
            // (unlike Trakt/GitHub tokens below, which are live credentials).
            prefs.putLook(this)
            put("cardDensity", prefs.cardDensity.first().id)
            prefs.accessibility.first().let { a ->
                put("seniorMode", a.seniorMode)
                put("uiFontScale", a.textSize.scale.toDouble())
                put("extendedOsdTimeout", a.extendedOsd)
                put("highContrastFocus", a.highContrastFocus)
                prefs.seniorPrevCardDensityId()?.let { put("seniorPrevCardDensity", it) }
            }
            put("lcnMode", prefs.lcnMode.first().id)
            put("directNumberTuning", prefs.directNumberTuning.first())
            put("externalPlayer", prefs.externalPlayer.first())
            put("tunneledPlaybackEnabled", prefs.tunneledPlaybackEnabled.first())
            put("dv7FallbackEnabled", prefs.dv7FallbackEnabled.first())
            put("audioPassthroughFallbackEnabled", prefs.audioPassthroughFallbackEnabled.first())
            put("autoplayNextEpisodeEnabled", prefs.autoplayNextEpisodeEnabled.first())
            put("preferReliableCopy", prefs.preferReliableCopy.first())
            put("showAlertKeywords", org.json.JSONArray(prefs.getShowAlertKeywords()))
            // The saved choice, not the session's effective value (Auto may be boosted right now).
            // The old boolean stays for MKTV before v8.59.
            prefs.extraBufferingMode.first().let { mode ->
                put("extraBufferingEnabled", com.iptvapp.data.local.ExtraBuffering.legacyFor(mode))
                put("extraBufferingMode", mode)
            }
            put("autoBackupFeed", prefs.autoBackupFeed.first())
            put("combineDuplicates", prefs.combineDuplicates.first())
            put("smartChannelDisplay", prefs.smartChannelDisplay.first())
            put("smartAutoBackup", prefs.smartAutoBackup.first())
            put("smartPreferHealthy", prefs.smartPreferHealthy.first())
            put("sportsPreferredNetworks", prefs.sportsPreferredNetworks.first())
            put("gameAlerts", prefs.gameAlerts.first())
            put("liveScores", prefs.liveScores.first())
            put("mosaicLayouts", prefs.mosaicLayouts.first())
            put("timeshiftMinutes", prefs.timeshiftMinutes.first())
            put("sportsMode", prefs.sportsMode.first())
            put("frameRateMatch", prefs.frameRateMatch.first())
            put("pictureMode", prefs.pictureMode.first())
            put("sportsScoreOverlay", prefs.sportsScoreOverlay.first())
            put("favoriteTeams", prefs.favoriteTeams.first())
            put("silentSelfUpdateEnabled", prefs.silentSelfUpdateEnabled.first())
            put("crashReportingEnabled", prefs.crashReportingEnabled.first())
            put("recordingFolderName", prefs.recordingFolderName.first())
            put("autoDeleteRecordingsDays", prefs.autoDeleteRecordingsDays.first())

            val folders = db.favoriteFolderDao().getAll().first()
            val folderNameById = folders.associate { it.id to it.name }

            if (scope.favorites) {
                put("favoriteCategoryIds", JSONArray(prefs.favoriteLiveCategoryIds.first().toList()))
                put("favoriteChannelIds", JSONArray(db.channelDao().getFavoriteChannelIds()))
                // Your own channel numbers (Edit Channel Number, Auto-Number Favorites), by streamId.
                put("customChannelNumbers", JSONObject().apply {
                    db.channelDao().getCustomNumbered().forEach { ch -> ch.customNum?.let { put(ch.streamId.toString(), it) } }
                })
                // Folder ids are local autoincrement values (not portable across a restore onto
                // a different/reset device), so folders are saved by NAME — same approach
                // SyncManager already uses. Previously omitted entirely, so restoring a backup
                // brought favorites back but dumped every one into Unsorted.
                val channelFolders = db.channelDao().getFavoriteChannelsBlocking()
                    .mapNotNull { ch -> ch.favoriteFolderId?.let { fid -> folderNameById[fid]?.let { name -> ch.streamId.toString() to name } } }
                    .toMap()
                put("favoriteFolders", JSONArray(folders.map { it.name }))
                put("channelFolders", JSONObject(channelFolders))
            }

            if (scope.watchHistory) {
                put("watchHistory", JSONArray(db.channelDao().getWatchHistoryForBackup().map {
                    JSONObject().apply {
                        put("streamId", it.streamId)
                        put("lastWatched", it.lastWatched)
                        put("viewCount", it.viewCount)
                    }
                }))
                // Movie and episode progress, and what was removed from Continue Watching.
                com.iptvapp.data.watch.WatchWire(repository.watch).toBackup(this)
                put("seriesProgress", JSONObject(db.seriesDao().getUserData()
                    .filter { it.watchedMs > 0 }
                    .associate { it.seriesId.toString() to JSONObject().apply {
                        put("watchedMs", it.watchedMs); put("durationMs", it.durationMs)
                    } }))
            }

            if (scope.extraProviders) {
                // Extra providers (the "Providers" merged-browse feature) were never included in
                // any backup — restoring one silently dropped every non-primary provider. Trakt's
                // OAuth tokens are deliberately NOT included here: unlike the rest of this file,
                // that's a live credential, and this JSON can end up shared/exported (QR backup,
                // emailed file) — reconnecting Trakt after a restore is a small one-time action,
                // copying a bearer token into a plaintext file users might hand to someone else is not.
                put("extraServers", JSONArray(prefs.getExtraServersWithNick().map { s ->
                    JSONObject().apply {
                        put("url", s[0]); put("user", s[1]); put("pass", s[2])
                        put("nick", s.getOrElse(3) { "" }); put("epg", s.getOrElse(4) { "" })
                        // Previously omitted — restoring a backup silently re-enabled every
                        // provider that had been disabled, since getOrElse(5) { "true" } defaults
                        // to enabled when this field is missing from the restored row.
                        put("enabled", s.getOrElse(5) { "true" })
                        // Previously omitted too — an m3u-type source (see ConfiguredServer.type)
                        // restored without these silently became an Xtream provider with blank
                        // credentials, since applyBackupJson's own getOrElse defaults type to
                        // "xtream" when the field is missing. See applyBackupJson for how a
                        // restored m3u entry actually gets its channels back (re-imported from
                        // m3uUrl, not written directly — there's nothing else here to restore
                        // MergedChannelEntity rows from, this JSON was never a full DB dump).
                        put("type", s.getOrElse(6) { "xtream" }); put("m3uUrl", s.getOrElse(7) { "" })
                    }
                }))

                // Merged/other-provider favorites, folder assignments, and pinned categories —
                // keyed by server URL (not serverIndex, which is meaningless across devices/
                // restores) so this matches a restore onto a device with providers configured in
                // a different order. Previously omitted entirely — restoring a backup brought the
                // provider list back but dropped every other-provider favorite silently.
                val mergedUrlByIndex = repository.getMergedServerUrls()
                val mergedFavorites = db.mergedChannelDao().getAllFavorites().first()
                val mergedFolderNameById = folderNameById
                put("mergedFavorites", JSONArray(mergedFavorites.mapNotNull { ch ->
                    val url = mergedUrlByIndex[ch.serverIndex] ?: return@mapNotNull null
                    JSONObject().apply {
                        put("serverUrl", url)
                        put("streamId", ch.streamId)
                        ch.favoriteFolderId?.let { fid -> mergedFolderNameById[fid]?.let { put("folderName", it) } }
                    }
                }))
                val favoriteMergedCategoryKeys = prefs.favoriteMergedCategoryIds.first()
                put("mergedFavoriteCategories", JSONArray(favoriteMergedCategoryKeys.mapNotNull { key ->
                    val serverIndex = key.substringBefore(':', "").toIntOrNull() ?: return@mapNotNull null
                    val categoryId = key.substringAfter(':', "")
                    val url = mergedUrlByIndex[serverIndex] ?: return@mapNotNull null
                    JSONObject().apply { put("serverUrl", url); put("categoryId", categoryId) }
                }))

                // Merged VOD/Series favorites — same URL-keyed shape as mergedFavorites above, no
                // category equivalent (neither DAO has a per-category favorite concept). Previously
                // omitted entirely — restoring a backup brought merged live-channel favorites back
                // but silently dropped every merged movie/show favorite.
                val mergedVodFavorites = db.mergedVodDao().getAllFavorites().first()
                put("mergedVodFavorites", JSONArray(mergedVodFavorites.mapNotNull { v ->
                    val url = mergedUrlByIndex[v.serverIndex] ?: return@mapNotNull null
                    JSONObject().apply {
                        put("serverUrl", url)
                        put("streamId", v.streamId)
                        v.favoriteFolderId?.let { fid -> mergedFolderNameById[fid]?.let { put("folderName", it) } }
                    }
                }))
                val mergedSeriesFavorites = db.mergedSeriesDao().getAllFavorites().first()
                put("mergedSeriesFavorites", JSONArray(mergedSeriesFavorites.mapNotNull { s ->
                    val url = mergedUrlByIndex[s.serverIndex] ?: return@mapNotNull null
                    JSONObject().apply {
                        put("serverUrl", url)
                        put("seriesId", s.seriesId)
                        s.favoriteFolderId?.let { fid -> mergedFolderNameById[fid]?.let { put("folderName", it) } }
                    }
                }))

                // Hidden categories in Providers > Movies/Series — same URL-keyed shape as the
                // favorites above, separate concept (see PreferencesManager.HIDDEN_MERGED_VOD_
                // CATEGORY_IDS kdoc).
                val hiddenVodKeys = prefs.hiddenMergedVodCategoryIds.first()
                put("hiddenMergedVodCategories", JSONArray(hiddenVodKeys.mapNotNull { key ->
                    val serverIndex = key.substringBefore(':', "").toIntOrNull() ?: return@mapNotNull null
                    val categoryId = key.substringAfter(':', "")
                    val url = mergedUrlByIndex[serverIndex] ?: return@mapNotNull null
                    JSONObject().apply { put("serverUrl", url); put("categoryId", categoryId) }
                }))
                val hiddenSeriesKeys = prefs.hiddenMergedSeriesCategoryIds.first()
                put("hiddenMergedSeriesCategories", JSONArray(hiddenSeriesKeys.mapNotNull { key ->
                    val serverIndex = key.substringBefore(':', "").toIntOrNull() ?: return@mapNotNull null
                    val categoryId = key.substringAfter(':', "")
                    val url = mergedUrlByIndex[serverIndex] ?: return@mapNotNull null
                    JSONObject().apply { put("serverUrl", url); put("categoryId", categoryId) }
                }))
            }

            if (scope.subtitleStyle) {
                val style = prefs.subtitleStyle.first()
                put("subtitleStyle", JSONObject().apply {
                    put("sizeScale", style.sizeScale)
                    put("verticalOffsetDp", style.verticalOffsetDp)
                    put("bold", style.bold)
                    put("textColor", style.textColor)
                    put("backgroundColor", style.backgroundColor)
                    put("outlineEnabled", style.outlineEnabled)
                    put("outlineColor", style.outlineColor)
                })
            }
        }
    }



    private fun showRestoreDialog() {
        com.iptvapp.util.FilePicker.open(this, openBackupLauncher, arrayOf("application/json"))
    }

    /** [chosen] is the TV picked when more than one is paired. */
    private fun showSyncTvDialog(chosen: com.iptvapp.handoff.Peer? = null) {
        val peers = com.iptvapp.handoff.Handoff.registry(this).all().filter { it.isTv }
        if (chosen == null && peers.size > 1) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Sync with which TV?")
                .setItems(peers.map { it.label }.toTypedArray()) { _, i -> showSyncTvDialog(peers[i]) }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        if (chosen == null && peers.isEmpty()) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Sync with TV")
                .setMessage("No paired TV found.\n\nTo sync over Wi-Fi, open MKTV on your TV, then open Remote on this phone to pair.")
                .setPositiveButton("Open Remote") { _, _ ->
                    startActivity(Intent(this, com.iptvapp.ui.remote.RemoteActivity::class.java))
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        val options = arrayOf(
            "Push Favorites & Settings to TV",
            "Pull Favorites from TV"
        )

        val pickedTv = chosen ?: peers.first()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Sync with ${pickedTv.label} (Wi-Fi)")
            .setItems(options) { _, which -> lifecycleScope.launch {
                // A TV may have a new address since (router restart): look on the network first, as Send to TV does.
                kotlinx.coroutines.withTimeoutOrNull(3_500L) { com.iptvapp.handoff.HandoffDiscovery.refresh(this@SettingsActivity, 2_500L) }
                val targetTv = com.iptvapp.handoff.Handoff.registry(this@SettingsActivity).bySecret(pickedTv.secret) ?: pickedTv
                val host = targetTv.lastHost
                if (host.isNullOrBlank()) {
                    Toast.makeText(this@SettingsActivity, "TV address unknown - open Remote first to reconnect", Toast.LENGTH_LONG).show()
                    return@launch
                }
                val port = if (targetTv.lastPort > 0) targetTv.lastPort else com.iptvapp.remote.RemoteControlServer.PORT
                if (which == 0) {
                    val progress = androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                        .setTitle("Syncing to ${targetTv.label}")
                        .setMessage("Sending favorites and settings over your home network...")
                        .setCancelable(false)
                        .show()
                    lifecycleScope.launch {
                        val res = com.iptvapp.sync.LocalSyncManager.get(this@SettingsActivity)
                            .pushToTv(host = host, port = port, token = targetTv.secret)
                        progress.dismiss()
                        binding.tvBackupStatus.text = if (res.success) "✓ ${res.message}" else "✗ ${res.message}"
                        Toast.makeText(this@SettingsActivity, res.message, Toast.LENGTH_LONG).show()
                    }
                } else {
                    val progress = androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                        .setTitle("Pulling from ${targetTv.label}")
                        .setMessage("Pulling favorites over your home network...")
                        .setCancelable(false)
                        .show()
                    lifecycleScope.launch {
                        val res = com.iptvapp.sync.LocalSyncManager.get(this@SettingsActivity)
                            .pullFromTv(host = host, port = port, token = targetTv.secret)
                        progress.dismiss()
                        binding.tvBackupStatus.text = if (res.success) "✓ ${res.message}" else "✗ ${res.message}"
                        Toast.makeText(this@SettingsActivity, res.message, Toast.LENGTH_LONG).show()
                        if (res.success) loadSettings()
                    }
                }
            } }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private suspend fun restoreBackupFromUri(uri: Uri) {
        try {
            val jsonText = withContext(Dispatchers.IO) {
                contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            } ?: return
            applyBackupJson(JSONObject(jsonText))
        } catch (e: Exception) {
            Toast.makeText(this, "Restore failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private suspend fun restoreBackupFromFile(file: File) {
        try {
            val jsonText = withContext(Dispatchers.IO) { file.readText() }
            applyBackupJson(JSONObject(jsonText))
        } catch (e: Exception) {
            Toast.makeText(this, "Restore failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // A restore that changes the text size rebuilds this screen only once everything is restored:
    // a rebuild part way through would cancel the rest of the restore.
    private val restoringBackup = kotlinx.coroutines.flow.MutableStateFlow(false)
    override val rebuildsForTextSize: Boolean get() = !restoringBackup.value

    private suspend fun applyBackupJson(json: JSONObject) {
        restoringBackup.value = true
        try {
            applyBackupJsonNow(json)
        } finally {
            restoringBackup.value = false
        }
    }

    private suspend fun applyBackupJsonNow(json: JSONObject) {
        val serverUrl = json.optString("serverUrl", "")
        val username  = json.optString("username", "")
        val password  = json.optString("password", "")
        // Whose channel list is loaded: the login before this restore (custom numbers below).
        val loginBefore = prefs.credentials.first().let { "${it.serverUrl}|${it.username}" }
        if (serverUrl.isNotEmpty() && username.isNotEmpty() && password.isNotEmpty()) {
            prefs.saveCredentials(serverUrl, username, password)
        }
        val catalogIsThisLogin = prefs.credentials.first().let { "${it.serverUrl}|${it.username}" } == loginBefore

        json.optString("epgUrl", "").takeIf { it.isNotEmpty() }?.let { prefs.setEpgUrl(it) }
        json.optString("preferredFormat", "").takeIf { it.isNotEmpty() }?.let { prefs.setPreferredFormat(it) }
        if (json.has("preferredAudioLanguage")) prefs.setPreferredAudioLanguage(json.optString("preferredAudioLanguage", ""))
        if (json.has("preferredSubtitleLanguage")) prefs.setPreferredSubtitleLanguage(json.optString("preferredSubtitleLanguage", ""))
        if (json.has("epgAutoRefreshHours")) prefs.setEpgAutoRefreshHours(json.optInt("epgAutoRefreshHours", 0))
        if (json.has("epgRefreshMissingOnly")) prefs.setEpgRefreshMissingOnly(json.optBoolean("epgRefreshMissingOnly", false))
        if (json.has("usaOnlyChannels")) prefs.setUsaOnlyChannels(json.optBoolean("usaOnlyChannels", true))
        if (json.has("showMovies")) prefs.setShowMovies(json.optBoolean("showMovies", true))
        if (json.has("showSeries")) prefs.setShowSeries(json.optBoolean("showSeries", true))
        if (json.has("showWatching")) prefs.setShowWatching(json.optBoolean("showWatching", true))
        if (json.has("showProviders")) prefs.setShowProviders(json.optBoolean("showProviders", false))
        // Interface, accent and base theme.
        prefs.restoreLook(json)
        // Card size (Customize Home, or Senior Mode's Expanded), then the four accessibility settings
        // and the size Senior Mode puts back when it goes off.
        json.optString("cardDensity", "").takeIf { it.isNotEmpty() }?.let {
            prefs.setCardDensity(com.iptvapp.data.home.CardDensity.fromId(it))
        }
        if (json.has("seniorMode")) {
            prefs.setAccessibility(com.iptvapp.data.accessibility.AccessibilitySettings(
                seniorMode = json.optBoolean("seniorMode", false),
                textSize = com.iptvapp.data.accessibility.TextSizeLevel.fromScale(json.optDouble("uiFontScale", 1.0).toFloat()),
                extendedOsd = json.optBoolean("extendedOsdTimeout", false),
                highContrastFocus = json.optBoolean("highContrastFocus", false),
            ), json.optString("seniorPrevCardDensity", "").ifEmpty { null })
        }
        // Settings → Channel Numbers.
        json.optString("lcnMode", "").takeIf { it.isNotEmpty() }?.let {
            prefs.setLcnMode(com.iptvapp.data.channel.LcnMode.fromId(it))
        }
        if (json.has("directNumberTuning")) prefs.setDirectNumberTuning(json.optBoolean("directNumberTuning", true))
        json.optString("externalPlayer", "").takeIf { it.isNotEmpty() }?.let { prefs.setExternalPlayer(it) }
        if (json.has("tunneledPlaybackEnabled")) prefs.setTunneledPlaybackEnabled(json.optBoolean("tunneledPlaybackEnabled", false))
        if (json.has("dv7FallbackEnabled")) prefs.setDv7FallbackEnabled(json.optBoolean("dv7FallbackEnabled", false))
        if (json.has("audioPassthroughFallbackEnabled")) prefs.setAudioPassthroughFallbackEnabled(json.optBoolean("audioPassthroughFallbackEnabled", false))
        if (json.has("autoplayNextEpisodeEnabled")) prefs.setAutoplayNextEpisodeEnabled(json.optBoolean("autoplayNextEpisodeEnabled", true))
        if (json.has("preferReliableCopy")) prefs.setPreferReliableCopy(json.optBoolean("preferReliableCopy", true))
        json.optJSONArray("showAlertKeywords")?.let { arr -> prefs.setShowAlertKeywords((0 until arr.length()).map { arr.optString(it) }) }
        com.iptvapp.data.local.ExtraBuffering.fromBackup(
            json.optString("extraBufferingMode").takeIf { json.has("extraBufferingMode") },
            if (json.has("extraBufferingEnabled")) json.optBoolean("extraBufferingEnabled", true) else null
        )?.let { prefs.setExtraBufferingMode(it) }
        if (json.has("autoBackupFeed")) prefs.setAutoBackupFeed(json.optBoolean("autoBackupFeed", true))
        if (json.has("combineDuplicates")) prefs.setCombineDuplicates(json.optBoolean("combineDuplicates", true))
        if (json.has("smartChannelDisplay")) prefs.setSmartChannelDisplay(json.optInt("smartChannelDisplay", com.iptvapp.util.SmartChannels.DISPLAY_OFF))
        if (json.has("smartAutoBackup")) prefs.setSmartAutoBackup(json.optInt("smartAutoBackup", com.iptvapp.util.SmartChannels.BACKUP_OFF))
        if (json.has("smartPreferHealthy")) prefs.setSmartPreferHealthy(json.optInt("smartPreferHealthy", com.iptvapp.util.SmartChannels.PREFER_SELECTED))
        if (json.has("sportsPreferredNetworks")) prefs.setSportsPreferredNetworks(json.optString("sportsPreferredNetworks", ""))
        if (json.has("gameAlerts")) prefs.setGameAlerts(json.optBoolean("gameAlerts", true))
        if (json.has("liveScores")) prefs.setLiveScores(json.optBoolean("liveScores", true))
        if (json.has("mosaicLayouts")) prefs.setMosaicLayouts(json.optString("mosaicLayouts", ""))
        if (json.has("timeshiftMinutes")) prefs.setTimeshiftMinutes(json.optInt("timeshiftMinutes", 30))
        if (json.has("sportsMode")) prefs.setSportsMode(json.optInt("sportsMode", 0))
        if (json.has("frameRateMatch")) prefs.setFrameRateMatch(json.optInt("frameRateMatch", com.iptvapp.util.FrameRateMatch.DEFAULT))
        if (json.has("pictureMode")) prefs.setPictureMode(json.optInt("pictureMode", 0))
        if (json.has("sportsScoreOverlay")) prefs.setSportsScoreOverlay(json.optBoolean("sportsScoreOverlay", true))
        if (json.has("favoriteTeams")) prefs.setFavoriteTeams(json.optString("favoriteTeams", ""))
        if (json.has("silentSelfUpdateEnabled")) prefs.setSilentSelfUpdateEnabled(json.optBoolean("silentSelfUpdateEnabled", false))
        if (json.has("crashReportingEnabled")) prefs.setCrashReportingEnabled(json.optBoolean("crashReportingEnabled", true))
        json.optString("recordingFolderName", "").takeIf { it.isNotEmpty() }?.let { prefs.setRecordingFolderName(it) }
        if (json.has("autoDeleteRecordingsDays")) prefs.setAutoDeleteRecordingsDays(json.optInt("autoDeleteRecordingsDays", 0))

        val favCatArray = json.optJSONArray("favoriteCategoryIds")
        if (favCatArray != null) {
            val ids = (0 until favCatArray.length()).map { favCatArray.getString(it) }.toSet()
            prefs.setFavoriteLiveCategoryIds(ids)
        }
        val favChanArray = json.optJSONArray("favoriteChannelIds")
        if (favChanArray != null) {
            val ids = (0 until favChanArray.length()).map { favChanArray.getInt(it) }
            val existingIds = db.channelDao().getAllChannelIds().toSet()
            db.channelDao().clearAllFavorites()
            ids.filter { it in existingIds }.forEach { db.channelDao().setFavorite(it, true) }
            val missingIds = ids.filter { it !in existingIds }.toSet()
            if (missingIds.isNotEmpty()) prefs.setPendingFavoriteChannelIds(missingIds)
        }
        // Your own channel numbers: on the channels loaded now, and the rest once this provider's
        // channels load (a fresh install restores before its first channel list arrives). A
        // restore that changed the login numbers nothing in the loaded list (another provider's
        // channels, whose streamIds mean other channels): it clears that list's numbers, which a
        // refresh would otherwise keep by streamId, and waits for the restored login's list.
        if (!catalogIsThisLogin) db.channelDao().clearAllCustomNums()
        json.optJSONObject("customChannelNumbers")?.let { obj ->
            val existingIds = if (catalogIsThisLogin) db.channelDao().getAllChannelIds().toSet() else emptySet()
            val numbers = obj.keys().asSequence().mapNotNull { key: String ->
                val id = key.toIntOrNull() ?: return@mapNotNull null
                val n = obj.optInt(key, 0)
                if (n > 0) id to n else null
            }.toList()
            val (ready, waiting) = numbers.partition { it.first in existingIds }
            db.withTransaction {
                // Another login's numbers never carry over (a refresh keeps numbers by streamId).
                db.channelDao().clearAllCustomNums()
                if (catalogIsThisLogin) ready.forEach { (id, n) -> db.channelDao().setCustomNum(id, n) }
            }
            repository.setPendingCustomChannelNumbers(waiting)
        }

        // Folders matched/created by NAME, same approach syncDown() uses — ids are local
        // autoincrement values, not portable across a restore onto a different/reset device.
        val remoteFolderNames = json.optJSONArray("favoriteFolders")
            ?.let { arr -> (0 until arr.length()).map { arr.getString(it) } } ?: emptyList()
        val remoteChannelFolders = json.optJSONObject("channelFolders")
            ?.let { obj -> obj.keys().asSequence().mapNotNull { key -> key.toIntOrNull()?.let { it to obj.getString(key) } }.toList() }
            ?: emptyList()
        if (remoteFolderNames.isNotEmpty() || remoteChannelFolders.isNotEmpty()) {
            val existingFolders = db.favoriteFolderDao().getAll().first()
            val idByName = existingFolders.associate { it.name to it.id }.toMutableMap()
            var nextOrder = existingFolders.size
            for (name in remoteFolderNames) {
                if (name !in idByName) {
                    val newId = db.favoriteFolderDao().insert(
                        com.iptvapp.data.local.entities.FavoriteFolderEntity(name = name, sortOrder = nextOrder++)
                    ).toInt()
                    idByName[name] = newId
                }
            }
            val existingIds = db.channelDao().getAllChannelIds().toSet()
            remoteChannelFolders.forEach { (streamId, folderName) ->
                if (streamId in existingIds) {
                    idByName[folderName]?.let { folderId -> db.channelDao().setFavoriteFolder(streamId, folderId) }
                }
            }
        }

        val watchHistoryArray = json.optJSONArray("watchHistory")
        if (watchHistoryArray != null) {
            val existingIds = db.channelDao().getAllChannelIds().toSet()
            for (i in 0 until watchHistoryArray.length()) {
                val entry = watchHistoryArray.getJSONObject(i)
                val streamId = entry.optInt("streamId", -1)
                if (streamId in existingIds) {
                    db.channelDao().restoreWatchHistory(
                        streamId,
                        entry.optLong("lastWatched", 0L),
                        entry.optInt("viewCount", 0)
                    )
                }
            }
        }

        val extraServersArray = json.optJSONArray("extraServers")
        if (extraServersArray != null) {
            val entries = (0 until extraServersArray.length()).map { extraServersArray.getJSONObject(it) }
            // Xtream entries restore directly, same as before — their credentials are all this
            // JSON ever needed to fully recover them (channels come back from the next refresh).
            val xtreamRestored = entries.filter { it.optString("type", "xtream") != "m3u" }.map { obj ->
                listOf(
                    obj.optString("url", ""), obj.optString("user", ""), obj.optString("pass", ""),
                    obj.optString("nick", ""), obj.optString("epg", ""),
                    // Previously missing — a restore always defaulted every provider back to
                    // enabled regardless of what it actually was at backup time, since
                    // getOrElse(5) { "true" } reads a missing index as enabled.
                    obj.optString("enabled", "true")
                )
            }
            prefs.saveExtraServersWithNick(xtreamRestored)
            extraServers.clear(); extraServers.addAll(xtreamRestored)
            db.mergedChannelDao().clearAll()
            db.mergedVodDao().clearAll()
            db.mergedSeriesDao().clearAll()

            // m3u entries can't be restored the same way this JSON restores everything else —
            // it was never a full DB dump, so there's no stored copy of their channels here to
            // write back. One imported from a URL can genuinely recover by re-fetching that URL
            // right now (importM3uAsSecondarySourceFromUrl appends it fresh, after the xtream
            // entries just restored above, so it gets a correct new index same as adding one
            // normally would). One imported by pasting text has nothing left to recover from and
            // is skipped — restoring it as a permanently-empty toggle would be worse than not
            // restoring it at all, since there'd be no way to ever populate it short of removing
            // and re-adding it anyway.
            val m3uEntries = entries.filter { it.optString("type", "xtream") == "m3u" }
            if (m3uEntries.isNotEmpty()) {
                var recovered = 0; var failed = 0; var skipped = 0
                m3uEntries.forEach { obj ->
                    val nick = obj.optString("nick", "").ifBlank { "M3U Playlist" }
                    val m3uUrl = obj.optString("m3uUrl", "")
                    val wasEnabled = obj.optString("enabled", "true")
                    if (m3uUrl.isBlank()) {
                        skipped++
                    } else when (repository.importM3uAsSecondarySourceFromUrl(nick, m3uUrl)) {
                        is Resource.Success -> {
                            recovered++
                            // importM3uAsSecondarySourceInternal always appends a freshly-
                            // imported source as enabled — a playlist that was deliberately
                            // disabled at backup time needs that state re-applied here, or every
                            // restore silently re-enables it. Always appended last (see that
                            // function's own kdoc on index allocation), so it's the last entry
                            // right after this call, before any other m3u entry is processed.
                            if (wasEnabled != "true") {
                                val fresh = prefs.getExtraServersWithNick().toMutableList()
                                val lastIndex = fresh.size - 1
                                val updated = fresh[lastIndex].toMutableList()
                                while (updated.size < 6) updated.add("true")
                                updated[5] = wasEnabled
                                fresh[lastIndex] = updated
                                prefs.saveExtraServersWithNick(fresh)
                            }
                        }
                        else -> failed++
                    }
                }
                extraServers.clear(); extraServers.addAll(prefs.getExtraServersWithNick())
                val parts = mutableListOf<String>()
                if (recovered > 0) parts.add("$recovered M3U playlist${if (recovered == 1) "" else "s"} re-imported")
                if (failed > 0) parts.add("$failed failed to re-fetch")
                if (skipped > 0) parts.add("$skipped need re-adding manually (not imported from a URL)")
                if (parts.isNotEmpty()) {
                    Toast.makeText(this@SettingsActivity, parts.joinToString(", "), Toast.LENGTH_LONG).show()
                }
            }
        }

        // Merged/other-provider favorites can't be applied yet — that provider's channels
        // haven't been fetched into merged_channels at restore time (only channel IDs from the
        // backup, no local rows to mark isFavorite=1 on exist). Stored as pending, keyed by
        // server URL, and applied automatically the next time that server's channels are
        // refreshed (see XtreamRepository.refreshMergedChannels).
        json.optJSONArray("mergedFavorites")?.let { arr ->
            val keys = (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                "${obj.optString("serverUrl")}|${obj.optInt("streamId")}"
            }.toSet()
            lifecycleScope.launch { prefs.setPendingMergedFavorites(keys) }
            val folderKeys = (0 until arr.length()).mapNotNull { i ->
                val obj = arr.getJSONObject(i)
                val folderName = obj.optString("folderName", "")
                if (folderName.isBlank()) null
                else "${obj.optString("serverUrl")}|${obj.optInt("streamId")}|$folderName"
            }.toSet()
            if (folderKeys.isNotEmpty()) lifecycleScope.launch { prefs.setPendingMergedChannelFolders(folderKeys) }
        }
        json.optJSONArray("mergedFavoriteCategories")?.let { arr ->
            val keys = (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                "${obj.optString("serverUrl")}|${obj.optString("categoryId")}"
            }.toSet()
            lifecycleScope.launch { prefs.setPendingMergedFavoriteCategories(keys) }
        }
        // Merged VOD/Series favorites — same pending-apply mechanism as mergedFavorites above,
        // consumed by XtreamRepository.refreshMergedVod/refreshMergedSeries once that server's
        // catalog is actually fetched.
        json.optJSONArray("mergedVodFavorites")?.let { arr ->
            val keys = (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                "${obj.optString("serverUrl")}|${obj.optInt("streamId")}"
            }.toSet()
            lifecycleScope.launch { prefs.setPendingMergedVodFavorites(keys) }
            val folderKeys = (0 until arr.length()).mapNotNull { i ->
                val obj = arr.getJSONObject(i)
                val folderName = obj.optString("folderName", "")
                if (folderName.isBlank()) null
                else "${obj.optString("serverUrl")}|${obj.optInt("streamId")}|$folderName"
            }.toSet()
            if (folderKeys.isNotEmpty()) lifecycleScope.launch { prefs.setPendingMergedVodFolders(folderKeys) }
        }
        json.optJSONArray("mergedSeriesFavorites")?.let { arr ->
            val keys = (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                "${obj.optString("serverUrl")}|${obj.optInt("seriesId")}"
            }.toSet()
            lifecycleScope.launch { prefs.setPendingMergedSeriesFavorites(keys) }
            val folderKeys = (0 until arr.length()).mapNotNull { i ->
                val obj = arr.getJSONObject(i)
                val folderName = obj.optString("folderName", "")
                if (folderName.isBlank()) null
                else "${obj.optString("serverUrl")}|${obj.optInt("seriesId")}|$folderName"
            }.toSet()
            if (folderKeys.isNotEmpty()) lifecycleScope.launch { prefs.setPendingMergedSeriesFolders(folderKeys) }
        }
        json.optJSONArray("hiddenMergedVodCategories")?.let { arr ->
            val keys = (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                "${obj.optString("serverUrl")}|${obj.optString("categoryId")}"
            }.toSet()
            lifecycleScope.launch { prefs.setPendingHiddenMergedVodCategories(keys) }
        }
        json.optJSONArray("hiddenMergedSeriesCategories")?.let { arr ->
            val keys = (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                "${obj.optString("serverUrl")}|${obj.optString("categoryId")}"
            }.toSet()
            lifecycleScope.launch { prefs.setPendingHiddenMergedSeriesCategories(keys) }
        }

        // Movie and episode progress. Restore is a deliberate "put me back to this exact state", so the
        // backup's places win over the ones here. A choice made since on a linked device is newer than
        // the backup, and comes back with the next sync (WatchWire.fromBackup).
        com.iptvapp.data.watch.WatchWire(repository.watch).fromBackup(json)
        json.optJSONObject("seriesProgress")?.let { obj ->
            obj.keys().forEach { key ->
                val seriesId = key.toIntOrNull() ?: return@forEach
                val p = obj.getJSONObject(key)
                db.seriesDao().updateWatchProgress(seriesId, p.optLong("watchedMs", 0L), p.optLong("durationMs", 0L))
            }
        }
        json.optJSONObject("subtitleStyle")?.let { s ->
            prefs.setSubtitleSizeScale(s.optDouble("sizeScale", 1.0).toFloat())
            prefs.setSubtitleVerticalOffsetDp(s.optInt("verticalOffsetDp", 0))
            prefs.setSubtitleBold(s.optBoolean("bold", false))
            prefs.setSubtitleTextColor(s.optInt("textColor", 0xFFFFFFFF.toInt()))
            prefs.setSubtitleBackgroundColor(s.optInt("backgroundColor", 0x00000000))
            prefs.setSubtitleOutlineEnabled(s.optBoolean("outlineEnabled", true))
            prefs.setSubtitleOutlineColor(s.optInt("outlineColor", 0xFF000000.toInt()))
        }

        // Guide refresh and the clean-ups run on the schedule saved here, not the one from before.
        com.iptvapp.worker.BackgroundWork.syncAll(applicationContext, prefs)

        // Reload UI after all prefs are set
        loadSettings()
        binding.tvBackupStatus.text = "✓ Restored successfully"
        Toast.makeText(this, "Restore complete", Toast.LENGTH_SHORT).show()
    }
}
