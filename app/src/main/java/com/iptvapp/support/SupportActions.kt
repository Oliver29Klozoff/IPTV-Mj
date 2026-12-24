package com.iptvapp.support

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.iptvapp.BuildConfig
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.handoff.Handoff
import com.iptvapp.util.Resource
import com.iptvapp.worker.EpgRefreshWorker
import kotlinx.coroutines.Dispatchers
import androidx.work.await
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference

/**
 * The player screen, for Family Support. PlayerActivity registers itself while it's in front;
 * nothing here can change the channel, only report and restart what's already playing.
 */
object SupportPlayer {
    interface Control {
        /** A few words on what the player is doing, and whether that's fine. No channel names. */
        fun supportStatus(): Pair<String, Boolean>
        fun supportRetry(): Boolean
        fun supportReconnect(): Boolean
        /** The provider stream it shows, when the player itself reads something else (the rewind buffer). For Takeover only. */
        fun streamAddress(): String? = null
    }

    @Volatile private var current: WeakReference<Control>? = null

    fun register(control: Control) { current = WeakReference(control) }
    fun unregister(control: Control) { if (current?.get() === control) current = null }
    fun control(): Control? = current?.get()

    /**
     * A home screen's mini player (phone Home, TV Home). The screen keeps one of these as a field
     * (registration is weak) and registers it between onStart and onStop. [restart] loads the
     * same channel or video again and says whether it could.
     */
    class Mini(
        private val player: () -> androidx.media3.common.Player?,
        private val showing: () -> Boolean,
        private val isVod: () -> Boolean,
        private val restart: () -> Boolean,
    ) : Control {
        override fun supportStatus(): Pair<String, Boolean> {
            val p = player()
            if (p == null || !showing()) return "Nothing playing" to true
            return when {
                p.playerError != null -> "Stopped: playback error (home screen player)" to false
                p.playbackState == androidx.media3.common.Player.STATE_BUFFERING -> "Loading (home screen player)" to true
                p.isPlaying -> (if (isVod()) "Playing a movie or episode" else "Playing a live channel") + " on the home screen" to true
                p.playbackState == androidx.media3.common.Player.STATE_ENDED -> "Finished" to true
                p.playbackState == androidx.media3.common.Player.STATE_IDLE -> "Stopped (home screen player)" to true
                else -> "Paused (home screen player)" to true
            }
        }

        override fun supportRetry(): Boolean {
            val p = player() ?: return false
            if (!showing()) return false
            // Only paused: carry on. Otherwise load it again.
            if (p.playbackState == androidx.media3.common.Player.STATE_READY && !p.isPlaying && p.playerError == null) {
                p.play()
                return true
            }
            return restart()
        }

        override fun supportReconnect(): Boolean = player() != null && showing() && restart()
    }
}

/**
 * What the person being helped's MKTV does once they say yes, and the report it sends. Only the
 * eight [SupportAction]s exist; each is something the person could do from their own Settings.
 */
class AndroidSupportExecutor(context: Context) : SupportExecutor {
    private val app = context.applicationContext
    private val deps get() = Handoff.deps(app)

    override suspend fun report(): SupportReport = build(probe = true)

    /**
     * Device Center health sharing: the same report, but nothing is tested. Providers are judged
     * only by what playback here recorded (feed scores), so a summary never sends requests to
     * the provider just to fill in a dashboard.
     */
    suspend fun healthReport(): SupportReport = build(probe = false)

    private suspend fun build(probe: Boolean): SupportReport = withContext(Dispatchers.IO) {
        val repo = deps.repository()
        val db = deps.database()
        val prefs = deps.preferences()
        val now = System.currentTimeMillis()
        val (internet, internetOk) = internetStatus()
        // Labels by position only: a provider's nickname can be its login or server name.
        loadPrivateWords()
        val providers = if (!internetOk) emptyList() else try {
            withTimeoutOrNull(25_000L) { repo.providerDashboard(probe) }.orEmpty()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyList()
        }
        var extra = 0
        val providerRows = providers.take(SupportReport.MAX_PROVIDERS).map { p ->
            val label = if (p.serverIndex == -1) "Main provider" else "Extra provider ${++extra}"
            if (probe) SupportReport.Provider(label, providerStatus(p.reachable, p.responseMs, p.error), p.reachable,
                p.catalogRefreshedAt, epochMs(p.guideEndsAt ?: 0L))
            else SupportReport.Provider(label, observedStatus(p.feeds), observedOk(p.feeds), p.catalogRefreshedAt, epochMs(p.guideEndsAt ?: 0L))
        }
        val channels = try { db.channelDao().getCount() } catch (_: Exception) { -1 }
        // Panels store guide times in seconds or milliseconds; the report is always milliseconds.
        // -1: the guide couldn't be read (not the same as no listings, which is 0).
        val guideUntil = try { epochMs(db.epgDao().guideEndsAt(-1) ?: 0L) } catch (_: Exception) { -1L }
        val autoHours = try { prefs.epgAutoRefreshHours.first() } catch (_: Exception) { 0 }
        val health = try {
            com.iptvapp.util.ProviderHealth.build(app, db, prefs)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        }
        val (playback, playbackOk) = withContext(Dispatchers.Main) {
            SupportPlayer.control()?.supportStatus() ?: ("Nothing playing" to true)
        }
        val storage = try {
            val stat = android.os.StatFs(android.os.Environment.getDataDirectory().path)
            "%.1f GB".format(java.util.Locale.US, stat.availableBlocksLong * stat.blockSizeLong / 1e9)
        } catch (_: Exception) { "unknown" }
        SupportReport(
            app = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            device = deviceName(),
            android = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            internet = internet, internetOk = internetOk,
            providers = providerRows,
            channels = channels,
            guideRefreshedAt = try { prefs.lastEpgRefreshTime.first() } catch (_: Exception) { 0L },
            guideAutoRefresh = if (autoHours <= 0) "Off" else "Every $autoHours h",
            guideUntil = guideUntil,
            playback = playback, playbackOk = playbackOk,
            stalls24h = health?.stallsLast24h ?: 0, retries24h = health?.retriesLast24h ?: 0,
            storageFree = storage,
            collectedAt = now,
        ).cleaned()
    }

    /** The words to hide, read again; if that fails nothing of the screen is shared (null). */
    private suspend fun loadPrivateWords() {
        SupportRemoteAndroid.privateWords = try {
            deps.repository().privateWords()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        }
    }

    /** Keeps the words to hide current while the screen is shared: a login changed mid-session is hidden too. */
    private fun watchPrivateWords() = synchronized(Companion) {
        if (wordsWatch?.isActive == true) return
        wordsWatch = wordsScope.launch {
            try {
                deps.repository().privateWordsUpdates().collect { SupportRemoteAndroid.privateWords = it }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            } finally {
                SupportRemoteAndroid.privateWords = null
            }
        }
    }

    override fun screen(): SupportScreen {
        watchPrivateWords()
        return SupportRemoteAndroid.screen()
    }
    override suspend fun picture(screen: SupportScreen): ByteArray? = SupportRemoteAndroid.picture(screen)
    override fun press(key: SupportKey): PressResult = SupportRemoteAndroid.press(key)
    override fun tap(screenId: Int, index: Int): PressResult = SupportRemoteAndroid.tap(screenId, index)
    override fun confirm(token: String): String? = SupportRemoteAndroid.confirm(token)

    override suspend fun run(action: SupportAction): Pair<Boolean, String> = when (action) {
        SupportAction.REFRESH_GUIDE -> refreshGuide()
        SupportAction.REFRESH_CHANNELS -> refreshChannels()
        SupportAction.RETRY_PLAYBACK -> onPlayer("Playback is starting again.") { it.supportRetry() }
        SupportAction.RECONNECT_STREAM -> onPlayer("The channel is reconnecting.") { it.supportReconnect() }
        SupportAction.CONNECTION_TEST -> connectionTest()
        SupportAction.OPEN_GUIDE_HELP -> open(Intent(app, com.iptvapp.ui.epg.EpgHealthActivity::class.java), "Guide Health is open on their screen.")
        SupportAction.OPEN_PROVIDER_SETTINGS -> open(settings(PANEL_PROVIDERS), "Their provider settings are open.")
        SupportAction.OPEN_PLAYBACK_SETTINGS -> open(settings(PANEL_PLAYBACK), "Their playback settings are open.")
        // Handled by SupportSession itself; never reach here.
        SupportAction.REMOTE_CONTROL, SupportAction.REMEMBER_HELPER -> false to ""
    }

    private suspend fun refreshGuide(): Pair<Boolean, String> {
        val wm = WorkManager.getInstance(app)
        val request = OneTimeWorkRequestBuilder<EpgRefreshWorker>()
            .setInputData(workDataOf(EpgRefreshWorker.KEY_MISSING_ONLY to false))
            .build()
        // KEEP: a refresh already running is the one to wait for.
        wm.enqueueUniqueWork(EpgRefreshWorker.UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request).await()
        // The run to wait for: one already running (KEEP kept it) or this one, never an older
        // finished run the same name still lists.
        var tracked: java.util.UUID? = null
        val finished = withTimeoutOrNull(GUIDE_WAIT_MS) {
            wm.getWorkInfosForUniqueWorkFlow(EpgRefreshWorker.UNIQUE_WORK_NAME)
                .mapNotNull { list ->
                    if (tracked == null) {
                        tracked = list.firstOrNull { !it.state.isFinished }?.id ?: list.firstOrNull { it.id == request.id }?.id
                    }
                    list.firstOrNull { it.id == tracked }
                }
                .first { it.state.isFinished }
        }
        return when {
            finished == null -> true to GUIDE_STILL_RUNNING
            finished.state == androidx.work.WorkInfo.State.SUCCEEDED -> true to "The TV guide was refreshed."
            else -> false to "The guide refresh didn't finish. Their TV service may not be answering."
        }
    }

    private suspend fun refreshChannels(): Pair<Boolean, String> {
        val repo = deps.repository()
        repo.fetchLiveCategories()
        return when (val r = repo.fetchLiveStreams()) {
            is Resource.Success -> true to "The channel list was refreshed: ${r.data.size} channels."
            is Resource.Error -> false to "The channel list didn't refresh (${XtreamRepository.shortReason(r.message)})."
            else -> false to "The channel list didn't refresh."
        }
    }

    private suspend fun onPlayer(done: String, block: (SupportPlayer.Control) -> Boolean): Pair<Boolean, String> =
        withContext(Dispatchers.Main) {
            val control = SupportPlayer.control() ?: return@withContext false to "Nothing is playing on their screen right now."
            if (block(control)) true to done else false to "The player couldn't do that right now."
        }

    private suspend fun connectionTest(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val (internet, ok) = internetStatus()
        if (!ok) return@withContext false to "Internet: $internet. Their device isn't online."
        val statuses = try {
            withTimeoutOrNull(25_000L) { deps.repository().checkAllProviderHealth() }.orEmpty()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyList()
        }
        var extra = 0
        val lines = statuses.sortedBy { if (it.serverIndex == -1) Int.MIN_VALUE else it.serverIndex }.map { s ->
            val label = if (s.serverIndex == -1) "Main provider" else "Extra provider ${++extra}"
            "$label: ${providerStatus(s.reachable, s.responseMs, s.error).lowercase()}"
        }
        val allOk = statuses.isNotEmpty() && statuses.all { it.reachable }
        allOk to (listOf("Internet: $internet") + lines.ifEmpty { listOf("No TV service answered the check.") }).joinToString(". ") + "."
    }

    private suspend fun open(intent: Intent, done: String): Pair<Boolean, String> = withContext(Dispatchers.Main) {
        val front = FamilySupport.frontActivity()
            ?: return@withContext false to "MKTV isn't on their screen right now."
        front.startActivity(intent)
        true to done
    }

    private fun settings(panel: Int) = Intent(app, com.iptvapp.ui.settings.SettingsActivity::class.java)
        .putExtra(com.iptvapp.ui.settings.SettingsActivity.EXTRA_OPEN_PANEL, panel)

    private fun internetStatus(): Pair<String, Boolean> {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return "unknown" to true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "No connection" to false
        val type = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
            else -> "Connected"
        }
        val online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return (if (online) "$type, online" else "$type, but no internet") to online
    }

    companion object {
        /** A provider as playback here saw it, in numbers only (no channel names). */
        internal fun observedStatus(f: com.iptvapp.util.ProviderDashboard.FeedSummary): String = when (val pct = f.startSuccessPercent) {
            null -> "Not watched recently"
            else -> "$pct% of channel starts played" + if (f.failuresLast24h > 0) ", ${f.failuresLast24h} channels failed in 24 h" else ""
        }

        /** False only when playback here kept failing; null when there's too little to say. */
        internal fun observedOk(f: com.iptvapp.util.ProviderDashboard.FeedSummary): Boolean? {
            val pct = f.startSuccessPercent ?: return null
            return if (pct < 50 && f.failuresLast24h >= 3) false else true
        }

        /** A guide time in milliseconds, whether it was stored in seconds or milliseconds. */
        internal fun epochMs(t: Long): Long = if (t in 1 until 100_000_000_000L) t * 1000 else t

        private val wordsScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
        @Volatile private var wordsWatch: kotlinx.coroutines.Job? = null

        const val GUIDE_WAIT_MS = 4 * 60_000L
        const val GUIDE_STILL_RUNNING = "The guide is still refreshing. It will finish by itself."
        /** SettingsActivity panel order: Personalize, Playback, Providers, Devices, Backup. */
        const val PANEL_PLAYBACK = 1
        const val PANEL_PROVIDERS = 2

        fun providerStatus(reachable: Boolean?, responseMs: Long?, error: String?): String {
            val e = error.orEmpty()
            return when {
                reachable == null -> "Playlist (no login to check)"
                e.startsWith(XtreamRepository.MAX_CONNECTIONS_PREFIX) ->
                    "Answering, all its connections in use (a channel playing here or on another device)"
                reachable -> if (responseMs != null) "Answering ($responseMs ms)" else "Answering"
                // The provider answered, but the account isn't active: never shown as "not answering".
                e.startsWith("Account status:") -> "Answering, but the account is " + accountWord(e.removePrefix("Account status:").trim())
                else -> "Not answering (${probeReason(e)})"
            }
        }

        /** The provider's account status as one of a few fixed words; anything else is "not active". */
        fun accountWord(status: String): String {
            val w = status.substringBefore(' ').lowercase()
            return when {
                w.startsWith("expired") -> "expired"
                w.startsWith("disabled") -> "disabled"
                w.startsWith("banned") -> "banned"
                w.startsWith("suspended") -> "suspended"
                w.startsWith("trial") -> "a trial that has ended"
                else -> "not active"
            }
        }

        /** Why the provider check failed, in fixed words: never a URL, host or login. */
        fun probeReason(error: String): String = when {
            error == "Timed out" -> "timed out"
            Regex("""^Server returned \d{3}$""").matches(error) -> error.replaceFirst("Server", "server")
            error.startsWith("HTTP 401") -> "server returned 401"
            error == "Empty response from server" -> "empty reply"
            error.contains("Unable to resolve host", ignoreCase = true) -> "server address not found"
            error.contains("Failed to connect", ignoreCase = true) || error.contains("Connection refused", ignoreCase = true) -> "couldn't connect"
            error.contains("SSL", ignoreCase = false) || error.contains("certificate", ignoreCase = true) -> "secure connection failed"
            else -> "unexpected reply"
        }

        fun deviceName(): String {
            val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }
            val model = Build.MODEL.orEmpty()
            return if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model".trim()
        }
    }
}
