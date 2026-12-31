package com.iptvapp

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.download.DownloadProgressListener
import com.iptvapp.util.LogSanitizer
import com.iptvapp.util.versionCodeCompat
import com.iptvapp.worker.ReminderWorker
import com.google.android.gms.cast.framework.CastContext
import com.google.firebase.crashlytics.FirebaseCrashlytics
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@HiltAndroidApp
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class IptvApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var prefs: PreferencesManager

    @Inject
    lateinit var db: IptvDatabase

    @Inject lateinit var launcherRepository: com.iptvapp.data.repository.XtreamRepository

    @Inject lateinit var profileSwitcher: com.iptvapp.data.profile.ProfileSwitcher

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        // The home and away addresses of a Roost server, before anything connects.
        com.iptvapp.data.roost.ServerRoutes.install(this)
        // What only the player sees, told to a Roost server (frozen pictures, what this device plays).
        com.iptvapp.data.roost.RoostReports.install(this, passthroughOff = { prefs.audioPassthroughFallbackEnabledNow() }) { base, username, password ->
            prefs.groupProviders(com.iptvapp.data.local.ServerCredentials(base, username, password, true), "live").isNotEmpty()
        }
        // Playback handoff between paired devices; listens only once a TV is paired (phones).
        com.iptvapp.handoff.Handoff.init(this)
        // Counts MKTV screens on show from the start, for the car box pairing listener.
        com.iptvapp.remote.CarBoxPairing.install(this)
        // Focus previews stop with the screen that showed them (no hidden second stream).
        com.iptvapp.ui.home.PreviewOwner.install(this)
        // Smart Performance Engine: memory, thermal and stall signals turn optional work down.
        com.iptvapp.perf.AdaptivePerformance.install(this)
        // Tells a local outage from a failing stream (playback, previews, health checks).
        com.iptvapp.util.ConnectionGate.install(this)
        // Family Support trusted helpers: hears help requests while MKTV is open (helper's phone).
        com.iptvapp.support.TrustedHelpers.install(this)
        // Fix My MKTV's automatic repairs: only when the person turned them on (off by default).
        com.iptvapp.support.FixMyMktvRunner.install(this)
        // "Watch here instead" between devices with the same login. Idle until something plays.
        com.iptvapp.takeover.Takeover.init(this)
        // The base theme (Settings → Appearance) on every screen as it comes forward.
        com.iptvapp.util.ThemeEngine.install(this, prefs)
        // Cinematic's finish on screens built as Cinematic (Classic's aren't looked at).
        com.iptvapp.ui.cinematic.CineSkin.install(this)
        // Settings → Accessibility (text size, bold focus, touch targets) on every screen.
        com.iptvapp.util.AccessibilityEngine.install(this, prefs)
        // A profile switch the app was stopped in the middle of: finished before Home reads it.
        CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO).launch {
            runCatching { profileSwitcher.recoverInterruptedSwitch() }
        }
        // The app's theme is DayNight, but every custom screen hardcodes a dark palette
        // regardless of system setting. Left on DayNight, only stock components (AlertDialog,
        // DatePickerDialog, etc.) would follow the system's light/dark setting — on a device
        // in light mode that meant dialogs with a light background and our hardcoded white
        // text became invisible. Force dark everywhere so stock dialogs always match.
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        com.iptvapp.tv.TvHomeIntegration.start(this, db, prefs, launcherRepository)
        setupCrashHandler()
        // A minute up without crashing: starts are normal again (CrashGuard).
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
            { com.iptvapp.util.CrashGuard.markStable(this) }, com.iptvapp.util.CrashGuard.STABLE_AFTER_MS)
        applyCrashReportingPreference()
        createNotificationChannels()
        // Cast and the download listener both touch Play services / Media3. Doing that inside
        // onCreate holds the first frame. Posted so the home screen can draw first.
        val app = this
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            // Its module loads on another thread. Asked for the plain way it loaded on this one, and
            // twice held MKTV's first screen up long enough for Android to call it not responding.
            try { CastContext.getSharedInstance(app, Dispatchers.IO.asExecutor()) } catch (_: Exception) {}
            try { DownloadProgressListener(db).register(app) } catch (_: Exception) {}
        }
        // Marks which build is actually running the current process — an OTA update installs
        // the new APK but a process already alive keeps running the old code until it's fully
        // restarted, which otherwise silently defeats any logging added in the new version.
        // The log rewrite reads the whole crash file; that stays off the main thread.
        // Game alerts follow the favorite teams, the switch and preferred networks wherever they
        // change (Settings, the Sports screen, a restored backup). The first value schedules too.
        // It reads every coming programme of the guide, so it waits for the first screen.
        CoroutineScope(Dispatchers.IO).launch {
            kotlinx.coroutines.delay(com.iptvapp.util.OpenTimes.SETTLED_MS)
            kotlinx.coroutines.flow.combine(
                prefs.favoriteTeams, prefs.gameAlerts, prefs.sportsPreferredNetworks
            ) { teams, on, nets -> Triple(teams, on, nets) }
                .distinctUntilChanged()
                .collect { runCatching { com.iptvapp.util.GameAlerts.schedule(app, db, prefs) } }
        }
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val v = packageManager.getPackageInfo(packageName, 0)
                logPlaybackEvent(app, "APP STARTED: v${v.versionName} (${v.versionCodeCompat})")
            } catch (_: Exception) {}
        }
        // A force-stop clears the app's alarms and no broadcast says so; the next start (this)
        // is the first chance to set scheduled recordings and reminders again. The same recovery
        // the boot receiver runs: repeating it replaces alarms rather than adding them.
        CoroutineScope(Dispatchers.IO).launch {
            db.invalidationTracker.addObserver(object : androidx.room.InvalidationTracker.Observer("epg_entries") {
                override fun onInvalidated(tables: Set<String>) {
                    com.iptvapp.worker.SeriesRecordingWorker.refresh(app)
                }
            })
            runCatching { com.iptvapp.service.RecordingRecovery.run(app, db) }
            runCatching { com.iptvapp.ui.guide.ChannelTimerScheduler.recover(app) }
            // A killed player cannot delete its own timeshift files. The next start sweeps them.
            // A session this process has already opened is left alone. Recordings are not here.
            runCatching {
                com.iptvapp.ui.player.timeshift.TimeshiftStore.sweepStale(
                    File(cacheDir, com.iptvapp.ui.player.timeshift.TimeshiftStore.ROOT_NAME),
                    keep = null,
                )
            }
            // Periodic work (guide refresh, clean-ups) matched to the saved settings, once per
            // process start — re-arms anything an update or force-stop cleared. Idempotent. Nothing
            // on screen needs it, so it comes after the first screen.
            kotlinx.coroutines.delay(com.iptvapp.util.OpenTimes.SETTLED_MS)
            runCatching { com.iptvapp.worker.BackgroundWork.syncAll(app, prefs) }
            // Before the first channel, where there is time for it: other providers aren't asked anything.
            runCatching {
                prefs.credentials.first().takeIf { it.isLoggedIn }?.let { com.iptvapp.data.roost.RoostReports.started(it.serverUrl, it.username, it.password) }
                prefs.getExtraServersWithNick().filter { it.getOrElse(6) { "xtream" } != "m3u" }
                    .forEach { com.iptvapp.data.roost.RoostReports.started(it[0], it[1], it[2]) }
            }
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(
                    ReminderWorker.CHANNEL_ID,
                    "EPG Reminders",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply { description = "Alerts for upcoming TV programs you've bookmarked" }
            )
            nm.createNotificationChannel(
                NotificationChannel(
                    com.iptvapp.download.DownloadUtil.CHANNEL_ID,
                    "Downloads",
                    NotificationManager.IMPORTANCE_LOW
                ).apply { description = "Progress for offline movie/episode downloads" }
            )
        }
    }

    private fun setupCrashHandler() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                // Xtream stream URLs embed the account's plaintext username/password in their
                // path, and network/player exceptions routinely include the failing URL in
                // their message — redact before this ever touches disk, not just at the point
                // where it's later uploaded via "Send Debug Report".
                val stackTrace = LogSanitizer.redactCredentials(sw.toString())
                val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                val logEntry = "=== CRASH $timestamp ===\nThread: ${thread.name}\n$stackTrace\n\n"
                // Synchronous: the process is about to die. Writes any queued playback events first.
                com.iptvapp.util.CrashLog.appendNow(this, logEntry)
            } catch (_: Exception) {}
            // The next start doesn't open a channel full screen by itself (CrashGuard).
            try { com.iptvapp.util.CrashGuard.recordCrash(this) } catch (_: Exception) {}
            // Crashlytics only ever sees the sanitized message, never the raw throwable's own
            // message (which could itself carry an unredacted stream URL) — same
            // credential-safety rule as the local log file above.
            try {
                FirebaseCrashlytics.getInstance().log(LogSanitizer.redactCredentials(throwable.message ?: ""))
                FirebaseCrashlytics.getInstance().recordException(throwable)
            } catch (_: Exception) {}
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    // Crash reporting defaults ON (it's what lets bugs actually get found and fixed without
    // relying on users to manually send a debug report), but stays user-controllable from
    // Settings like every other data-sharing toggle in this app (Sync, Trakt).
    private fun applyCrashReportingPreference() {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val enabled = prefs.crashReportingEnabled.first()
                FirebaseCrashlytics.getInstance().setCrashlyticsCollectionEnabled(enabled)
            } catch (_: Exception) {}
        }
    }

    companion object {
        fun getCrashLog(context: Context): String {
            return try {
                val logFile = File(context.filesDir, "crash_log.txt")
                if (!logFile.exists()) return "No crash logs found"
                val fullText = logFile.readText()
                // Used to be a blind readText().takeLast(3000) — a character-count cut with no
                // regard for where one crash entry ends and the next begins. Confirmed against
                // real debug reports that it slices straight through the middle of an entry: a
                // "SQLiteException" arrived as "QLiteException" three separate times, its own
                // "=== CRASH <timestamp> ===\nThread: ..." header silently discarded along with
                // that missing "S" — every one of those reports was a fragment missing its own
                // start, not the complete picture. Split on entry boundaries instead and keep
                // only whole entries, most recent first, up to a generous budget — a debug
                // report should never hand back a sliced fragment it can't show is complete.
                val entryMarker = "=== CRASH "
                val entryStarts = Regex("(?=${Regex.escape(entryMarker)})").findAll(fullText).map { it.range.first }.toList()
                if (entryStarts.isEmpty()) return fullText.takeLast(3000)
                val entries = entryStarts.mapIndexed { i, start ->
                    fullText.substring(start, entryStarts.getOrElse(i + 1) { fullText.length })
                }
                // Generous — matches the 40KB the log file itself is trimmed to (see
                // setupCrashHandler above), not the small figure this started at when the send
                // path still crammed everything into a size-limited Discord embed. Now sent as a
                // file attachment instead (see SettingsActivity/TvSettingsActivity's
                // sendDebugReport()), so there's no reason to hand back less than what's retained.
                val budget = 40000
                val kept = StringBuilder()
                for (entry in entries.asReversed()) {
                    if (kept.isNotEmpty() && kept.length + entry.length > budget) break
                    kept.insert(0, entry)
                }
                kept.toString().ifBlank { entries.last() }
            } catch (e: Exception) {
                "Could not read crash log: ${e.message}"
            }
        }

        // Non-fatal playback events (player errors, retry attempts) never throw, so the
        // uncaught-exception handler above never sees them — without this, a black-screen
        // retry loop leaves zero trace in "Send Debug Report". Appends to the same log file
        // so a single report captures both crashes and this kind of silent, handled failure.
        fun logPlaybackEvent(context: Context, message: String) {
            try {
                val sanitized = LogSanitizer.redactCredentials(message)
                val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                // Queued, not written here: callers are often on the main thread, and every write
                // rewrites the whole (up to 50 KB) file. See CrashLog.
                com.iptvapp.util.CrashLog.append(context, "[$timestamp] $sanitized\n")
            } catch (_: Exception) {}
        }
    }
}
