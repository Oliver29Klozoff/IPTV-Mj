package com.iptvapp.support

import android.app.Activity
import android.content.Context
import com.iptvapp.data.epg.EpgRepairRepository
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.support.FixMyMktv.Outcome
import com.iptvapp.support.FixMyMktv.Repair
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Fix My MKTV on this device: collects [FixMyMktv.Facts] from Family Support's own report and
 * runs repairs through [AndroidSupportExecutor] (the same unique guide refresh worker, the same
 * channel download, the same player reconnect) and EPG Health's safe matches. One repair at a
 * time, for the screen and the automatic check alike. Everything stays on this device.
 */
object FixMyMktvRunner {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun epgRepair(): EpgRepairRepository
        fun database(): IptvDatabase
    }

    private const val PREFS = "fix_my_mktv"
    private const val KEY_AUTO = "auto"
    private const val KEY_ATTEMPTS = "attempts"
    private const val KEY_LOG = "log"
    private const val KEY_LAST_AUTO = "last_auto"
    /** After MKTV opens: long enough that start-up loading is done and a quick visit costs nothing. */
    private const val AUTO_DELAY_MS = 45_000L
    /** How long a reconnect gets before it's judged. */
    private const val PLAYER_SETTLE_MS = 10_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = Mutex()
    @Volatile private var started = 0

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun deps(c: Context) = EntryPointAccessors.fromApplication(c.applicationContext, Deps::class.java)

    /** Fix problems automatically: off until the person turns it on. */
    fun auto(c: Context) = prefs(c).getBoolean(KEY_AUTO, false)
    fun setAuto(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean(KEY_AUTO, on).apply()
        // Turned on while MKTV is open: this visit gets its check too, not only the next one.
        if (on && started > 0) scheduleAuto(c.applicationContext)
        // Turned off: a check waiting or still looking stops (a repair already under way finishes, see autoRun).
        if (!on) { autoJob?.cancel(); autoJob = null }
    }

    /** This visit's automatic check; cancelled when MKTV closes (a guide download already queued finishes by itself). */
    @Volatile private var autoJob: kotlinx.coroutines.Job? = null

    private fun scheduleAuto(app: Context) {
        autoJob?.cancel()
        autoJob = scope.launch {
            delay(AUTO_DELAY_MS)
            // A TV can keep MKTV open for days: the quiet local check repeats hourly while it's open.
            while (started > 0 && auto(app)) {
                autoRun(app)
                delay(FixMyMktv.AUTO_CHECK_GAP_MS)
            }
        }
    }
    fun autoLog(c: Context) = FixMyMktv.logFromJson(prefs(c).getString(KEY_LOG, null)).reversed()

    /** A repair is running (from the screen or by itself). */
    val busy: Boolean get() = running.isLocked

    /**
     * What's going on now. [probe]: ask the TV service whether it answers (only when the person
     * pressed Check); otherwise providers are judged by what playback here already saw.
     * [guideMatches]: also look for missing listings with a safe match (reads only local data).
     */
    suspend fun facts(c: Context, probe: Boolean, guideMatches: Boolean): FixMyMktv.Facts = withContext(Dispatchers.IO) {
        val app = c.applicationContext
        val ex = AndroidSupportExecutor(app)
        val r = if (probe) ex.report() else ex.healthReport()
        val onScreen = withContext(Dispatchers.Main) { SupportPlayer.control() != null }
        // The app's data and recordings (shared Movies folder) can be on different storage: the smaller counts.
        val free = listOf(android.os.Environment.getDataDirectory(), android.os.Environment.getExternalStorageDirectory()).mapNotNull { dir ->
            try { android.os.StatFs(dir.path).let { it.availableBlocksLong * it.blockSizeLong } } catch (_: Exception) { null }
        }.minOrNull() ?: -1L
        val matches = if (!guideMatches) -1 else safeMatches(app)
        FixMyMktv.Facts(
            nowMs = System.currentTimeMillis(),
            internetOk = r.internetOk, internet = r.internet,
            providers = r.providers.map { FixMyMktv.Provider(it.label, it.ok, it.status) },
            channels = r.channels,
            channelsUpdatedAt = r.providers.firstOrNull()?.channelsUpdatedAt ?: 0L,
            guideRefreshedAt = r.guideRefreshedAt, guideUntil = r.guideUntil,
            playerOnScreen = onScreen, playback = r.playback, playbackOk = r.playbackOk,
            stalls24h = r.stalls24h, retries24h = r.retries24h,
            storageFreeBytes = free,
            safeGuideMatches = matches,
        )
    }

    /** EPG Health's safe suggestions: a fresh local scan (bounded), counted. -1 when it couldn't finish. */
    private suspend fun safeMatches(c: Context): Int {
        val epg = deps(c).epgRepair()
        return try {
            withTimeoutOrNull(60_000L) { epg.scan().join() }
            when (val s = epg.state.value) {
                is EpgRepairRepository.ScanState.Done -> s.report.issues.count {
                    it.kind == com.iptvapp.data.epg.EpgIssueKind.MISSING_FIXABLE && it.safe && it.match?.best != null
                }
                else -> -1
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            -1
        }
    }

    data class Result(val repair: Repair, val outcome: Outcome, val message: String, val after: FixMyMktv.Facts?)

    /**
     * Runs [repair] and checks again to see whether it worked. Null when another repair is
     * already running (nothing is started twice).
     */
    suspend fun fix(c: Context, repair: Repair, probe: Boolean = true): Result? = withContext(Dispatchers.IO) {
        val app = c.applicationContext
        if (!running.tryLock()) return@withContext null
        try {
            val (ok, message, stillRunning) = run(app, repair)
            if (repair == Repair.RECONNECT_STREAM && ok == true) delay(PLAYER_SETTLE_MS)
            val after = try {
                facts(app, probe = probe, guideMatches = repair == Repair.APPLY_GUIDE_MATCHES)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                null
            }
            Result(repair, FixMyMktv.verify(repair, ok, stillRunning, after), message, after)
        } finally {
            running.unlock()
        }
    }

    private suspend fun run(c: Context, repair: Repair): Triple<Boolean?, String, Boolean> {
        val ex = AndroidSupportExecutor(c)
        return try {
            when (repair) {
                Repair.RECONNECT_STREAM -> ex.run(SupportAction.RECONNECT_STREAM).let { Triple(it.first, it.second, false) }
                Repair.REFRESH_CHANNELS -> ex.run(SupportAction.REFRESH_CHANNELS).let { Triple(it.first, it.second, false) }
                Repair.REFRESH_GUIDE -> ex.run(SupportAction.REFRESH_GUIDE).let {
                    Triple(it.first, it.second, it.second == AndroidSupportExecutor.GUIDE_STILL_RUNNING)
                }
                Repair.APPLY_GUIDE_MATCHES -> {
                    val epg = deps(c).epgRepair()
                    // Always a fresh scan: a correction made since the check must not be overwritten.
                    val done = withTimeoutOrNull(60_000L) { epg.scan().join() } != null
                    val report = if (done) epg.report else null
                    if (report == null) Triple(false, "The guide couldn't be checked. Try again.", false)
                    else epg.applySafeMatches(report).let { Triple(it.applied > 0, it.message, false) }
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Triple(false, "That didn't work this time.", false)
        }
    }

    // ── automatic (opt-in) ───────────────────────────────────────────────────

    /** A while after MKTV opens, then hourly while it stays open: at most one bounded repair, if one is clearly needed. */
    fun install(app: android.app.Application) {
        app.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (started++ > 0) return
                if (auto(app)) scheduleAuto(app)
            }
            override fun onActivityStopped(activity: Activity) {
                if (started > 0 && --started == 0) { autoJob?.cancel(); autoJob = null }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /** The automatic check: no requests to the TV service just to look, at most once an hour. */
    suspend fun autoRun(c: Context): Result? {
        val app = c.applicationContext
        if (!auto(app) || running.isLocked) return null
        val p = prefs(app)
        val now = System.currentTimeMillis()
        if (now - p.getLong(KEY_LAST_AUTO, 0L) in 0 until FixMyMktv.AUTO_CHECK_GAP_MS) return null
        p.edit().putLong(KEY_LAST_AUTO, now).apply()
        return try {
            val facts = facts(app, probe = false, guideMatches = false)
            val recording = try { deps(app).database().recordingDao().countRecordingNow() > 0 } catch (_: Exception) { true }
            val attempts = FixMyMktv.attemptsFromJson(p.getString(KEY_ATTEMPTS, null))
            val repair = FixMyMktv.autoRepair(FixMyMktv.diagnose(facts), attempts, now, recording) ?: return null
            // Checked again just before starting: turned off, or a recording begun, while the check ran.
            if (!auto(app)) return null
            if (try { deps(app).database().recordingDao().countRecordingNow() > 0 } catch (_: Exception) { true }) return null
            // Counted before it runs: a repair cut short by MKTV closing still waits its turn.
            p.edit().putString(KEY_ATTEMPTS, FixMyMktv.attemptsToJson(FixMyMktv.record(attempts, repair, now, Outcome.UNKNOWN))).apply()
            // Once started, a repair finishes and its result is saved, even if MKTV closes or the
            // switch is turned off meanwhile (only the waiting and the looking are cancelled).
            withContext(kotlinx.coroutines.NonCancellable) {
                val result = fix(app, repair, probe = false) ?: run {
                    // Another repair held the lock, so this one never ran: no cooldown for it.
                    p.edit().putString(KEY_ATTEMPTS, FixMyMktv.attemptsToJson(attempts)).apply()
                    return@withContext null
                }
                val after = FixMyMktv.attemptsFromJson(p.getString(KEY_ATTEMPTS, null))
                p.edit()
                    .putString(KEY_ATTEMPTS, FixMyMktv.attemptsToJson(FixMyMktv.record(after, repair, now, result.outcome)))
                    .putString(KEY_LOG, FixMyMktv.logToJson(FixMyMktv.logFromJson(p.getString(KEY_LOG, null)) +
                        FixMyMktv.AutoLog(now, repair, result.outcome)))
                    .apply()
                com.iptvapp.IptvApplication.logPlaybackEvent(app, "FIX MY MKTV AUTO: ${repair.wire} -> ${result.outcome.name}")
                result
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        }
    }
}
