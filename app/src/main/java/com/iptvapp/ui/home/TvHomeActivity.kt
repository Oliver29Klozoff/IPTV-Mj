package com.iptvapp.ui.home

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.util.focusFirstItemWhenLaidOut
import com.iptvapp.databinding.ActivityTvHomeBinding
import com.iptvapp.data.home.TvSidebar.Entry as SidebarEntry
import com.iptvapp.ui.player.PlayerActivity
import com.iptvapp.ui.recordings.TvRecordingActivity
import com.iptvapp.ui.series.SeriesDetailActivity
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.local.entities.CategoryEntity
import com.iptvapp.ui.guide.ChannelTimerScheduler
import com.iptvapp.ui.guide.ReminderTune
import com.iptvapp.tv.LauncherLink
import com.iptvapp.tv.LauncherLinks
import com.iptvapp.tv.LauncherPending
import com.iptvapp.tv.TvHomeChannelPublisher
import com.iptvapp.ui.onboarding.FeatureTourDialog
import com.iptvapp.update.UpdateChecker
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@AndroidEntryPoint
class TvHomeActivity : com.iptvapp.ui.MktvActivity(), com.iptvapp.remote.RemoteControlHooks.Tuner,
    com.iptvapp.screensaver.ScreensaverGate.Guard, com.iptvapp.ui.guide.GuidePreview.Host {

    /** Interactive Screensaver: never over a mini player that's playing, sound or not. */
    override fun allowsScreensaver(): Boolean = miniPlayer?.isPlaying != true


    // Not private: FeatureTourDialog/SpotlightTourController reads real sidebar button views
    // from this binding to point the spotlight tour at actual on-screen UI.
    lateinit var binding: ActivityTvHomeBinding
    private val viewModel: HomeViewModel by viewModels()

    @javax.inject.Inject lateinit var prefs: com.iptvapp.data.local.PreferencesManager
    @javax.inject.Inject lateinit var movieChannels: com.iptvapp.data.moviechannels.MovieChannels
    @javax.inject.Inject lateinit var db: com.iptvapp.data.local.IptvDatabase
    @javax.inject.Inject lateinit var okHttpClient: okhttp3.OkHttpClient
    @javax.inject.Inject lateinit var playbackHandoffManager: com.iptvapp.sync.PlaybackHandoffManager

    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var channelAdapter: ChannelAdapter
    private lateinit var mergedChannelAdapter: MergedChannelAdapter
    private lateinit var mergedVodAdapter: MergedVodAdapter
    private lateinit var mergedSeriesAdapter: MergedSeriesAdapter
    private lateinit var combinedFavoriteAdapter: CombinedFavoriteAdapter
    private lateinit var vodAdapter: VodAdapter
    private lateinit var tvVodPosterAdapter: TvVodPosterAdapter
    private lateinit var tvSeriesPosterAdapter: TvSeriesPosterAdapter
    private lateinit var seriesAdapter: SeriesAdapter
    private lateinit var epgGuideAdapter: TvEpgGuideAdapter
    // "What's On Now" strip, shown on every section (always sourced from Favorites channels).
    // Tapping a card plays that channel directly, keeping focus on the card itself — unlike the
    // older long-press "What's On Now" ticker (showTvWhatsOnNow) this doesn't replace.
    private val tvWhatsOnNowAdapter: TvWhatsOnNowAdapter by lazy {
        TvWhatsOnNowAdapter(onClick = { entry ->
            currentMiniCombinedFavoriteId = "primary:${entry.channel.streamId}"
            lifecycleScope.launch {
                playInMiniPlayer(entry.channel)
                viewModel.markChannelWatched(entry.channel.streamId)
                viewModel.setCurrentlyPlaying(entry.channel.streamId)
            }
            // Previously also jumped focus down into the Favorites channel list, scrolled/
            // highlighted to the row for whatever was just played (scrollAndFocusCombinedFavorite)
            // — per explicit request, focus now stays on the card just selected in the strip
            // instead of being yanked away from it.
        })
    }

    private var preWarmEnabled = true
    private var preWarmJob: kotlinx.coroutines.Job? = null
    private var channelNumberBuffer = ""
    private var channelJumpJob: kotlinx.coroutines.Job? = null

    private var miniPlayer: ExoPlayer? = null
    private var currentMiniUrl: String = ""
    private var currentMiniTitle: String = ""
    private var currentMiniStreamId: Int = -1
    // -1 = primary server. Set alongside currentMiniStreamId whenever a merged channel loads
    // into the mini player, so the eventual "go fullscreen" openPlayer() call can pass the right
    // server_index/merged_stream_id extras through to PlayerActivity for live EPG refresh.
    private var currentMiniServerIndex: Int = -1
    // The merged channel's real per-server stream id — currentMiniStreamId itself stays -1 for
    // merged channels, so this carries the id PlayerActivity actually needs for get_short_epg.
    private var currentMiniMergedStreamId: Int = -1
    // Merged (Providers) channels always play with currentMiniStreamId == -1 (no DB-backed
    // identity), so that alone can't drive the combined Favorites list's "now playing"
    // highlight — this tracks the actual CombinedFavorite.id ("primary:<id>" or
    // "<serverIndex>:<id>") of whichever item in that list was last clicked, primary or merged.
    private var currentMiniCombinedFavoriteId: String? = null
    // Explicitly tracked instead of regexing currentMiniUrl for "movie|vod" — that regex
    // missed series episode URLs (which contain "series", not "movie"/"vod"), causing the
    // fullscreen button to treat VOD as live and open with no seek bar/resume (same bug
    // fixed on phone in HomeActivity).
    private var currentMiniIsVod: Boolean = false
    private var miniRetryCount: Int = 0
    /** Tells new trouble from the same trouble going on, so its five attempts do run out, and only then. */
    private val miniSteady = com.iptvapp.ui.player.SteadyPlay()

    /** Something else is opened, or the person asked again: all its attempts again. */
    private fun freshMini() {
        miniRetryCount = 0
        miniSteady.reset()
    }
    /** The same outage wait as the full player: nothing scored, resumed once (see OfflineWaiter). */
    private val miniWaiter by lazy {
        com.iptvapp.ui.player.OfflineWaiter(
            scope = { lifecycleScope },
            connectivity = { com.iptvapp.util.ConnectionGate.current(this) },
            show = { still ->
                if (!still && !miniWaitTold) {
                    miniWaitTold = true
                    Toast.makeText(this, com.iptvapp.util.OfflineWait.MINI_WAITING, Toast.LENGTH_LONG).show()
                }
            },
            hide = { miniWaitTold = false },
            probe = { replayMiniAfterOutage() },
            resume = { freshMini(); replayMiniAfterOutage() },
        )
    }
    private var miniWaitTold = false
    private val miniConnectionListener: (com.iptvapp.util.Connectivity) -> Unit = {
        runOnUiThread { miniWaiter.connectionChanged(com.iptvapp.util.ConnectionGate.current(this)) }
    }

    private fun replayMiniAfterOutage() {
        val p = miniPlayer ?: return
        if (currentMiniUrl.isEmpty() || miniHiddenOnHome() || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (currentMiniIsVod && p.mediaItemCount > 0) {
            // A video carries on where it was.
            p.prepare()
            p.play()
        } else startMini(currentMiniUrl)
    }
    // (tuned, requested) when the mini player substituted a more reliable copy, so full screen can
    // zap from where the requested channel sits in the list (see openPlayer).
    private var miniSubstitution: Pair<Int, Int>? = null
    // URL the "account in use" toast was last shown for — once per channel, not once per retry.
    private var miniAccountInUseNoticeUrl = ""
    /** "Your provider is in use on Living Room TV": when another MKTV has the login (the toast when none has). */
    private val takeover by lazy {
        com.iptvapp.takeover.TakeoverPrompt(
            this, small = true,
            hold = { miniPlayJob?.cancel() },
            tryAgain = { supportMini.supportReconnect() },
            say = { Toast.makeText(this, it, Toast.LENGTH_LONG).show() },
            nobody = {
                if (currentMiniUrl.isNotEmpty() && miniAccountInUseNoticeUrl != currentMiniUrl) {
                    miniAccountInUseNoticeUrl = currentMiniUrl
                    Toast.makeText(applicationContext, com.iptvapp.util.StreamErrors.ACCOUNT_IN_USE_MESSAGE, Toast.LENGTH_LONG).show()
                }
            },
        )
    }
    private var miniPlayJob: kotlinx.coroutines.Job? = null
    /** Family Support's Retry/Reconnect for the mini player; a field, since SupportPlayer holds it weakly. */
    private val supportMini = com.iptvapp.support.SupportPlayer.Mini(
        player = { miniPlayer },
        showing = { currentMiniUrl.isNotEmpty() && !miniHiddenOnHome() },
        isVod = { currentMiniIsVod },
        restart = restart@{
            val p = miniPlayer ?: return@restart false
            if (currentMiniUrl.isEmpty() || miniHiddenOnHome()) return@restart false
            miniPlayJob?.cancel()
            miniWaiter.end()
            freshMini()
            // A finished video stays finished: nothing to restart, so say the player couldn't.
            if (currentMiniIsVod && p.playbackState == Player.STATE_ENDED) return@restart false
            if (currentMiniIsVod && p.mediaItemCount > 0) {
                // A video carries on where it was.
                if (p.playbackState == Player.STATE_IDLE) p.prepare()
                p.play()
            } else {
                startMini(currentMiniUrl)
            }
            true
        },
    )
    private var epgRefreshJob: kotlinx.coroutines.Job? = null
    private var searchDebounceJob: kotlinx.coroutines.Job? = null
    private var openPlayerJob: kotlinx.coroutines.Job? = null
    /** When the full screen player was opened for live TV; none on its way since this screen went out of sight. */
    private var playerOpenedAtMs = -com.iptvapp.ui.player.StreamSlot.OPENS_WITHIN_MS
    private var playerOpenedUrl = ""
    private var clockJob: kotlinx.coroutines.Job? = null
    private var autoPreviewJob: kotlinx.coroutines.Job? = null
    private var externalPlayerChoice = "internal"
    private var pendingContentFocus = false
    // Guards onResume()'s "nothing playing yet, resume the primary recent channel" fallback
    // against racing ahead of onCreate's own (async, up to ~3s) cold-boot resume lookup — see
    // that block's comment for the full story.
    private var coldBootResumeInProgress = false
    private var reminderTuneJob: kotlinx.coroutines.Job? = null
    // The cold-start "resume the last channel" lookup, kept so a reminder tap can cancel it: it retries
    // for a few seconds and would otherwise replace the reminded channel when it finally resolves.
    private var startupResumeJob: kotlinx.coroutines.Job? = null
    private var reminderTuneGen = 0
    // Bumped to publish the TV home-screen row again even when favorites haven't changed
    // (a stale card, or one made by v7.23 or older, was tapped).
    private val launcherRepublish = kotlinx.coroutines.flow.MutableStateFlow(0)

    // Left-panel drill-down state
    private enum class NavState { SIDEBAR, CATEGORIES, CHANNELS }
    private var navState = NavState.SIDEBAR
    private var navHasCategoryStep = false
    private var lastBackPressTime = 0L
    private val DPAD_KEYS = setOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER
    )

    // What the guide grid picked: a primary channel, a merged (other-provider) channel, or a catch-up
    // replay — same contract as HomeActivity.timelineLauncher (see EpgTimelineActivity.playChannel).
    // ── Voice tune (v7.14): VOICE in the sidebar, or the remote's search key (util/VoiceTuner) ──

    private val voiceLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val heard = result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
        if (result.resultCode != Activity.RESULT_OK || heard.isNullOrEmpty()) return@registerForActivityResult
        lifecycleScope.launch {
            val target = viewModel.resolveVoice(heard)
            if (target == null) {
                Toast.makeText(this@TvHomeActivity, "Couldn't find a channel or show for \"${heard.first()}\"", Toast.LENGTH_LONG).show()
                return@launch
            }
            Toast.makeText(
                this@TvHomeActivity,
                target.showTitle?.let { "$it — on ${target.channelName}" } ?: "Tuning ${target.channelName}",
                Toast.LENGTH_SHORT
            ).show()
            tuneTarget(target)
        }
    }

    /** Plays a voice-tune / phone-remote match in the mini player; false when it's gone. */
    private suspend fun tuneTarget(target: com.iptvapp.util.VoiceTuner.Target): Boolean {
        val main = if (target.serverIndex == -1) viewModel.getChannelById(target.streamId) else null
        if (target.serverIndex == -1 && main == null) {
            // A main-provider channel only in the Providers browser's list (merged_channels, slot -1).
            val ch = viewModel.getMergedChannelByIndexAndId(-1, target.streamId) ?: return false
            playMergedChannel(ch)
        } else if (main != null) {
            val ch = main
            playInMiniPlayer(ch)
            viewModel.markChannelWatched(ch.streamId)
            viewModel.setCurrentlyPlaying(ch.streamId)
        } else {
            val ch = viewModel.getMergedChannelByIndexAndId(target.serverIndex, target.streamId) ?: return false
            playMergedChannel(ch)
        }
        return true
    }

    /** A channel picked on the phone remote: this TV's own copy of it (found by name, as the phone
     * may use another provider), straight to full screen. */
    override suspend fun remoteTune(name: String, exact: com.iptvapp.util.VoiceTuner.Target?): Boolean {
        val target = exact ?: viewModel.resolveVoice(listOf(name))
        if (target == null || !tuneTarget(target)) {
            Toast.makeText(this, "Couldn't find \"$name\" on this TV", Toast.LENGTH_LONG).show()
            return true
        }
        miniPlayJob?.join()
        if (currentMiniUrl.isEmpty() || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return true
        // A Providers-browser row, main provider's (slot -1, no main-list id) included: opened as one.
        if (currentMiniServerIndex != -1 || currentMiniStreamId <= 0) {
            binding.tvMiniPlayerContainer.performClick()
            return true
        }
        // CH +/- in the player walks the list it's given: the list on screen if the channel is in
        // it, otherwise the channel's own category — never a list it isn't in, where CH +/- would
        // do nothing.
        val requestedId = miniSubstitution?.takeIf { it.first == currentMiniStreamId }?.second ?: currentMiniStreamId
        val browsed = viewModel.channels.value
        val zapIds = if (browsed.any { it.streamId == requestedId }) browsed.map { it.streamId } else {
            viewModel.getChannelById(requestedId)?.categoryId
                ?.let { viewModel.getChannelsByCategorySnapshot(it) }
                ?.filter { !it.isHidden }?.map { it.streamId }
                ?.takeIf { requestedId in it }
                ?: listOf(requestedId)
        }
        openPlayer(currentMiniUrl, currentMiniTitle, currentMiniStreamId, streamIds = zapIds.toIntArray())
        return true
    }

    private fun startVoiceTune() {
        val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Say a channel or a show")
            putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        }
        try {
            voiceLauncher.launch(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(this, "Voice input isn't available on this device", Toast.LENGTH_LONG).show()
        }
    }

    private val guideLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val wasOver = guideOver
        endGuideOver()
        // It never stopped: onResume, which comes next, has nothing to start again.
        miniKeptPlaying = wasOver && miniPlayer?.playbackState.let { it != null && it != Player.STATE_IDLE }
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        val streamId = data.getIntExtra("stream_id", -1)
        val serverIndex = data.getIntExtra("server_index", -1)
        val mergedStreamId = data.getIntExtra("merged_stream_id", -1)
        // The channel that never stopped playing: it is only bigger again, not tuned again.
        if (wasOver && !data.hasExtra("timeshift_url") && miniPlayer?.playbackState != Player.STATE_IDLE &&
            previewChannel == (serverIndex to if (serverIndex == -1) streamId else mergedStreamId)) return@registerForActivityResult
        if (streamId == -1 && (serverIndex == -1 || mergedStreamId == -1)) return@registerForActivityResult
        lifecycleScope.launch {
            if (streamId == -1) {
                val merged = viewModel.getMergedChannelByIndexAndId(serverIndex, mergedStreamId) ?: return@launch
                val replayUrl = data.getStringExtra("timeshift_url")
                val replayTitle = data.getStringExtra("timeshift_title")
                if (replayUrl != null && replayTitle != null) {
                    // A replay on another provider: full screen in catch-up mode, like the main one.
                    openPlayer(
                        replayUrl, replayTitle, -1,
                        serverIndex = serverIndex, mergedStreamId = mergedStreamId,
                        catchupStartSec = data.getLongExtra("catchup_start_sec", 0L),
                        catchupDurationMin = data.getIntExtra("catchup_duration_min", 0),
                        catchupChannelName = merged.name
                    )
                } else if (data.getBooleanExtra("full_screen", false)) {
                    // Sports Now's Full screen: it already previewed the game in its own player.
                    openPlayer(viewModel.getMergedLiveStreamUrl(serverIndex, mergedStreamId), merged.name, -1,
                        serverIndex = serverIndex, mergedStreamId = mergedStreamId)
                } else {
                    playMergedChannel(merged)
                }
                return@launch
            }
            val channel = viewModel.getChannelById(streamId) ?: return@launch
            val timeshiftUrl = data.getStringExtra("timeshift_url")
            val timeshiftTitle = data.getStringExtra("timeshift_title")
            if (timeshiftUrl != null && timeshiftTitle != null) {
                // Replays open full screen in catch-up mode (seek bar, pause, skip) — the mini
                // player can only play them like a live channel.
                openPlayer(
                    timeshiftUrl, timeshiftTitle, streamId,
                    catchupStartSec = data.getLongExtra("catchup_start_sec", 0L),
                    catchupDurationMin = data.getIntExtra("catchup_duration_min", 0),
                    catchupChannelName = channel.name
                )
            } else {
                if (data.getBooleanExtra("full_screen", false)) openPlayer(viewModel.getLiveStreamUrl(streamId), channel.name, streamId)
                else playInMiniPlayer(channel)
                // Same bookkeeping as the old guide panel: highlights + recent / cold-boot resume.
                viewModel.markChannelWatched(channel.streamId)
                viewModel.setCurrentlyPlaying(channel.streamId)
            }
        }
    }

    /** The movie in the small player was paused when this screen was left, or came back so from full screen: it stays so. */
    private var miniMoviePaused = false

    private val playerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        playerOpenedAtMs = -com.iptvapp.ui.player.StreamSlot.OPENS_WITHIN_MS
        if (result.resultCode == Activity.RESULT_OK) {
            val sid = result.data?.getIntExtra("stream_id", -1) ?: -1
            val url = result.data?.getStringExtra("stream_url") ?: return@registerForActivityResult
            val title = result.data?.getStringExtra("stream_title") ?: return@registerForActivityResult
            if (sid != -1 && url.isNotEmpty()) {
                currentMiniStreamId = sid
                currentMiniServerIndex = -1
                currentMiniUrl = url
                currentMiniTitle = title
                val movie = result.data?.getBooleanExtra("is_vod", false) == true
                currentMiniIsVod = movie
                freshMini()
                binding.tvTvChannelName.text = title
                com.iptvapp.remote.RemoteControlServer.nowPlaying = title
                if (movie) {
                    // On where it was left, and still paused if it was. It has no guide.
                    epgRefreshJob?.cancel()
                    binding.tvTvEpg.text = ""
                    binding.tvEpgProgress.visibility = View.GONE
                    miniMoviePaused = result.data?.getBooleanExtra("paused", false) == true
                    startMini(url, result.data?.getLongExtra("position_ms", 0L) ?: 0L, play = !miniMoviePaused)
                } else {
                    startMini(url)
                    lifecycleScope.launch { refreshMiniEpg(sid) }
                    startEpgRefreshLoop(sid)
                }
            }
        }
    }

    private enum class Section { LIVE, CATEGORIES, MOVIES, SERIES, FAVORITES, GUIDE, PROVIDERS }
    private var currentSection = Section.FAVORITES

    // Providers' own Channels/Movies/Series mode, independent of the top-level Section enum
    // above (which primary Live/Movies/Series tabs use) — mirrors phone's ProvidersMode in
    // HomeActivity. Resets to CHANNELS whenever Providers is freshly entered from the sidebar,
    // same "fresh visit" reasoning as phone's providersTabVisitedSinceTabSwitch.
    private enum class ProvidersMode { CHANNELS, MOVIES, SERIES }
    private var providersMode = ProvidersMode.CHANNELS

    private fun setProvidersModeButtonHighlight() {
        paintSectionLabel(binding.tvBtnProvidersModeChannels, providersMode == ProvidersMode.CHANNELS)
        paintSectionLabel(binding.tvBtnProvidersModeMovies, providersMode == ProvidersMode.MOVIES)
        paintSectionLabel(binding.tvBtnProvidersModeSeries, providersMode == ProvidersMode.SERIES)
    }

    // Bulk-select-to-favorites, Hide Channel, and Channels Like This were phone-only
    // (HomeActivity's showChannelActionsMenuDialog) — the D-pad long-press here only ever
    // opened the reminder flow. Same fields/Handler-based idle-commit pattern as phone.
    private val bulkSelectedIds = mutableSetOf<Int>()
    private var bulkSelectMode = false
    private val bulkSelectHandler = Handler(Looper.getMainLooper())
    private val bulkSelectIdleRunnable = Runnable {
        if (bulkSelectMode && bulkSelectedIds.isNotEmpty()) {
            viewModel.bulkAddFavorites(bulkSelectedIds.toList())
            Toast.makeText(this, "Added ${bulkSelectedIds.size} channels to favorites", Toast.LENGTH_SHORT).show()
            clearTvBulkSelection()
        }
    }

    private fun clearTvBulkSelection() {
        bulkSelectedIds.clear()
        bulkSelectMode = false
        bulkSelectHandler.removeCallbacks(bulkSelectIdleRunnable)
        channelAdapter.submitBulkSelection(emptySet())
        updateTvBulkSelectUi()
    }

    // Merged-channel equivalent of the bulk-select state above — same shape as phone's
    // bulkSelectedMergedKeys/bulkSelectMergedMode in HomeActivity.kt.
    private val bulkSelectedMergedKeys = mutableSetOf<String>()
    private var bulkSelectMergedMode = false
    private val bulkSelectMergedIdleRunnable = Runnable {
        if (bulkSelectMergedMode && bulkSelectedMergedKeys.isNotEmpty()) {
            viewModel.bulkAddMergedFavorites(bulkSelectedMergedKeys.toSet())
            Toast.makeText(this, "Added ${bulkSelectedMergedKeys.size} channels to favorites", Toast.LENGTH_SHORT).show()
            clearTvBulkSelectionMerged()
        }
    }

    private fun clearTvBulkSelectionMerged() {
        bulkSelectedMergedKeys.clear()
        bulkSelectMergedMode = false
        bulkSelectHandler.removeCallbacks(bulkSelectMergedIdleRunnable)
        mergedChannelAdapter.submitBulkSelection(emptySet())
        updateTvBulkSelectUi()
    }

    // Merged VOD/Series bulk-select is bulk-HIDE, not bulk-favorite (matches phone — see
    // HomeActivity's bulkSelectedMergedVodKeys/bulkSelectedMergedSeriesKeys). No idle-timeout
    // auto-commit dialog on TV, unlike phone — the persistent bulk-select bar's explicit "Done"
    // button covers that same "commit the selection" step instead.
    private val bulkSelectedMergedVodKeys = mutableSetOf<String>()
    private var bulkSelectMergedVodMode = false

    private fun clearTvBulkSelectionMergedVod() {
        bulkSelectedMergedVodKeys.clear()
        bulkSelectMergedVodMode = false
        mergedVodAdapter.submitBulkSelection(emptySet())
        updateTvBulkSelectUi()
    }

    private val bulkSelectedMergedSeriesKeys = mutableSetOf<String>()
    private var bulkSelectMergedSeriesMode = false

    private fun clearTvBulkSelectionMergedSeries() {
        bulkSelectedMergedSeriesKeys.clear()
        bulkSelectMergedSeriesMode = false
        mergedSeriesAdapter.submitBulkSelection(emptySet())
        updateTvBulkSelectUi()
    }

    private data class TvBulkState(
        val count: Int,
        val doneLabel: String = "Done",
        val selectAll: () -> Unit,
        val done: () -> Unit,
        // Only channel modes (primary/merged) set this — VOD/Series modes leave it null since
        // Done already means Hide for those (no separate Favorite concept to disambiguate from).
        val hide: (() -> Unit)? = null,
        val cancel: () -> Unit
    )

    // Central bar updater for TV bulk-select — mirrors phone's updateBulkSelectUi in
    // HomeActivity.kt. Checks each mode's flag in priority order, same "only one active at a
    // time in practice" assumption phone's version makes. Extend this `when` as merged
    // movies/series and primary series get their own bulk-select state added.
    private fun updateTvBulkSelectUi() {
        val state: TvBulkState? = when {
            bulkSelectMode && bulkSelectedIds.isNotEmpty() -> TvBulkState(
                bulkSelectedIds.size,
                selectAll = {
                    bulkSelectedIds.addAll(viewModel.channels.value.map { it.streamId })
                    channelAdapter.submitBulkSelection(bulkSelectedIds.toSet())
                    bulkSelectHandler.removeCallbacks(bulkSelectIdleRunnable)
                    bulkSelectHandler.postDelayed(bulkSelectIdleRunnable, 3000)
                },
                done = {
                    viewModel.bulkAddFavorites(bulkSelectedIds.toList())
                    Toast.makeText(this, "Added ${bulkSelectedIds.size} channels to favorites", Toast.LENGTH_SHORT).show()
                    clearTvBulkSelection()
                },
                hide = {
                    val count = bulkSelectedIds.size
                    viewModel.bulkHideChannels(bulkSelectedIds.toList())
                    Toast.makeText(this, "$count channels hidden", Toast.LENGTH_SHORT).show()
                    clearTvBulkSelection()
                },
                cancel = { clearTvBulkSelection() }
            )
            bulkSelectMergedMode && bulkSelectedMergedKeys.isNotEmpty() -> TvBulkState(
                bulkSelectedMergedKeys.size,
                selectAll = {
                    bulkSelectedMergedKeys.addAll(viewModel.mergedChannels.value.map { "${it.serverIndex}:${it.streamId}" })
                    mergedChannelAdapter.submitBulkSelection(bulkSelectedMergedKeys.toSet())
                    bulkSelectHandler.removeCallbacks(bulkSelectMergedIdleRunnable)
                    bulkSelectHandler.postDelayed(bulkSelectMergedIdleRunnable, 3000)
                },
                done = {
                    viewModel.bulkAddMergedFavorites(bulkSelectedMergedKeys.toSet())
                    Toast.makeText(this, "Added ${bulkSelectedMergedKeys.size} channels to favorites", Toast.LENGTH_SHORT).show()
                    clearTvBulkSelectionMerged()
                },
                hide = {
                    val count = bulkSelectedMergedKeys.size
                    val items = bulkSelectedMergedKeys.mapNotNull { key ->
                        val (serverIndex, streamId) = key.split(":", limit = 2)
                        viewModel.mergedChannels.value.firstOrNull { it.serverIndex == serverIndex.toInt() && it.streamId == streamId.toInt() }
                    }
                    viewModel.bulkHideMergedChannels(items)
                    Toast.makeText(this, "$count channels hidden", Toast.LENGTH_SHORT).show()
                    clearTvBulkSelectionMerged()
                },
                cancel = { clearTvBulkSelectionMerged() }
            )
            bulkSelectMergedVodMode && bulkSelectedMergedVodKeys.isNotEmpty() -> TvBulkState(
                bulkSelectedMergedVodKeys.size,
                doneLabel = "Hide Selected",
                selectAll = {
                    bulkSelectedMergedVodKeys.addAll(viewModel.mergedVod.value.map { "${it.serverIndex}:${it.streamId}" })
                    mergedVodAdapter.submitBulkSelection(bulkSelectedMergedVodKeys.toSet())
                },
                done = {
                    val items = bulkSelectedMergedVodKeys.mapNotNull { key ->
                        val (serverIndex, streamId) = key.split(":", limit = 2)
                        viewModel.mergedVod.value.firstOrNull { it.serverIndex == serverIndex.toInt() && it.streamId == streamId.toInt() }
                    }
                    viewModel.bulkHideMergedVod(items)
                    Toast.makeText(this, "${bulkSelectedMergedVodKeys.size} movies hidden", Toast.LENGTH_SHORT).show()
                    clearTvBulkSelectionMergedVod()
                },
                cancel = { clearTvBulkSelectionMergedVod() }
            )
            bulkSelectMergedSeriesMode && bulkSelectedMergedSeriesKeys.isNotEmpty() -> TvBulkState(
                bulkSelectedMergedSeriesKeys.size,
                doneLabel = "Hide Selected",
                selectAll = {
                    bulkSelectedMergedSeriesKeys.addAll(viewModel.mergedSeries.value.map { "${it.serverIndex}:${it.seriesId}" })
                    mergedSeriesAdapter.submitBulkSelection(bulkSelectedMergedSeriesKeys.toSet())
                },
                done = {
                    val items = bulkSelectedMergedSeriesKeys.mapNotNull { key ->
                        val (serverIndex, seriesId) = key.split(":", limit = 2)
                        viewModel.mergedSeries.value.firstOrNull { it.serverIndex == serverIndex.toInt() && it.seriesId == seriesId.toInt() }
                    }
                    viewModel.bulkHideMergedSeries(items)
                    Toast.makeText(this, "${bulkSelectedMergedSeriesKeys.size} shows hidden", Toast.LENGTH_SHORT).show()
                    clearTvBulkSelectionMergedSeries()
                },
                cancel = { clearTvBulkSelectionMergedSeries() }
            )
            else -> null
        }
        if (state == null) {
            binding.tvBulkSelectBar.visibility = View.GONE
            return
        }
        binding.tvBulkSelectBar.visibility = View.VISIBLE
        binding.tvBulkSelectCount.text = "${state.count} selected"
        binding.tvBtnBulkSelectDone.text = state.doneLabel
        binding.tvBtnBulkSelectAll.setOnClickListener {
            state.selectAll()
            Toast.makeText(this, "Selected all", Toast.LENGTH_SHORT).show()
            updateTvBulkSelectUi()
        }
        binding.tvBtnBulkSelectDone.setOnClickListener { state.done() }
        if (state.hide != null) {
            binding.tvBtnBulkSelectHide.visibility = View.VISIBLE
            binding.tvBtnBulkSelectHide.setOnClickListener { state.hide.invoke() }
            binding.tvBtnBulkSelectDone.nextFocusRightId = com.iptvapp.R.id.tvBtnBulkSelectHide
            binding.tvBtnBulkSelectCancel.nextFocusLeftId = com.iptvapp.R.id.tvBtnBulkSelectHide
        } else {
            binding.tvBtnBulkSelectHide.visibility = View.GONE
            binding.tvBtnBulkSelectDone.nextFocusRightId = com.iptvapp.R.id.tvBtnBulkSelectCancel
            binding.tvBtnBulkSelectCancel.nextFocusLeftId = com.iptvapp.R.id.tvBtnBulkSelectDone
        }
        binding.tvBtnBulkSelectCancel.setOnClickListener { state.cancel() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTvHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // This screen's mini player is playing live TV essentially the entire time it's on
        // screen, same as the fullscreen PlayerActivity — without this, Fire TV's screensaver
        // kicks in on its own idle timer regardless of active playback, since nothing here was
        // telling Android the screen should stay awake (PlayerActivity/MultiViewActivity already
        // had this; this screen didn't).
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setupAdapters()
        // Settings → Channel Numbers: the numbers on the channel rows follow the chosen numbering.
        lifecycleScope.launch {
            prefs.lcnMode.collect { mode ->
                channelAdapter.lcnMode = mode
                combinedFavoriteAdapter.lcnMode = mode
            }
        }
        com.iptvapp.ui.profile.ProfileUi.askAtStartIfWanted(this, prefs, profileSwitcher)
        setupSidebar()
        setupSearch()
        setupMoviesFullScreen()
        setupSeriesFullScreen()
        setupMiniPlayer()
        observeViewModel()
        // Phone as remote (v7.18): the phone finds this screen on the home network and drives it.
        com.iptvapp.remote.RemoteControlServer.start(this)
        topUpGuideLater()
        observeSidebarVisibility()
        setupHome()
        // A reminder notification names a channel: play that, and don't let the resume below
        // replace it a moment later. take() also reads the id the tap activity saved, because
        // the intent extras are dropped when this screen is already the task root.
        val tune = ReminderTune.take(this, intent)
        // A home-screen card. Taken (and cleared) even on a restore, but only acted on for a
        // fresh start — a screen recreated after Android closed the app must not replay it.
        val launcherCard = LauncherPending.take(this, intent)?.takeIf { savedInstanceState == null }
        // Where Customize Home says to open, read now so the first frame is already that screen
        // (no Home flashing first). Only an ordinary fresh launch: a recreation, a reminder or a
        // home-screen card opens on Home (or Favorites, with Home's tab hidden).
        val tvLayout = com.iptvapp.data.home.HomeLayout.parse(prefs.homeLayoutJsonNow(tv = true))
        // Customize Sidebar's order and hidden entries, also before the first frame.
        sidebarItems = prefs.tvSidebarConfigNow()
        applyHomeTab(tvLayout.showHomeTab)
        val freshLaunch = savedInstanceState == null && intent?.action == Intent.ACTION_MAIN && tune == null && launcherCard == null
        openStartScreen(if (freshLaunch) tvLayout.opensOn else com.iptvapp.data.home.HomeLayout.StartScreen.HOME)
        // An Easy Mode button (EasyMode) names the section it opens: pressed as its sidebar entry would be.
        if (savedInstanceState == null) intent?.getStringExtra(com.iptvapp.data.easy.EasyMode.EXTRA_TV_SECTION)?.let { id ->
            if (id != SidebarEntry.HOME.id) sidebarButtonsById[id]?.let { button -> binding.root.post { button.performClick() } }
        }
        viewModel.loadAll()
        // Same cold-start auto-refresh as the phone: the merged "All Providers" cache used to
        // sit empty until the user manually hit Refresh, even on a device with providers
        // already configured. Gated on staleness (>6h since the last successful refresh) same
        // as HomeActivity's identical block — this was previously missing here entirely, meaning
        // every single cold launch on TV re-fetched and re-parsed every configured provider's
        // full channel/VOD/series list from the network regardless of how recently it last
        // succeeded, which is exactly what made "always slow to load channels" Shield-specific
        // (the phone was already gated, TV never was).
        lifecycleScope.launch {
            val staleMs = 6 * 60 * 60 * 1000L
            val sinceLastRefresh = System.currentTimeMillis() - prefs.lastMergedChannelsRefresh.first()
            // See HomeActivity's identical block for why this checks for an ENABLED extra
            // server now, not just a non-empty list — a disabled-but-not-removed provider was
            // still enough to fire this on every cold start with nothing to actually merge.
            val hasEnabledExtraServer = prefs.getExtraServersWithNick().any { it.getOrElse(5) { "true" }.toBoolean() }
            // Or the lists were downloaded under a different USA Only setting (e.g. before v7.17).
            if (hasEnabledExtraServer && (sinceLastRefresh >= staleMs || viewModel.mergedListsUsaOnlyChanged() || viewModel.mergedChannelsMissing())) {
                viewModel.refreshMergedChannels()
            }
            // Their movies and series too, which Movie Channels and My Channels play from: only
            // when missing or a day old, and after start-up has settled.
            if (hasEnabledExtraServer) movieChannels.refreshExtrasIfNeeded(delayMs = 20_000)
        }
        // Same LAST_PLAYED_* cold-boot resume phone's HomeActivity does — TV previously always
        // cold-booted straight to an empty sidebar with nothing auto-playing at all, unlike
        // phone which restores whatever was last playing (primary or merged) and stays on Home.
        // Opening Providers from the sidebar is what jumps that list to the channel.
        // coldBootResumeInProgress guards onResume()'s own separate "nothing playing yet,
        // resume something" fallback, which
        // otherwise fires immediately (synchronously ahead of this async retry loop) and wins
        // the race with a primary channel every time, even when this block is about to resolve
        // to the actual last-played merged channel a moment later.
        // The reminder and home-screen card were taken above.
        if (tune != null) {
            launchReminderTune(tune.streamId, tune.serverIndex, fallBackToLastPlayed = true)
        } else if (launcherCard != null) {
            launchLauncherCard(launcherCard, fallBackToLastPlayed = true)
        } else {
            coldBootResumeInProgress = true
            startupResumeJob = lifecycleScope.launch {
                try {
                    resumeLastPlayedChannel()
                    finishFullScreenStart()
                } finally {
                    // Cancelled by a reminder or card that took over: show the screen it tunes on.
                    if (fullScreenStartPending) { fullScreenStartPending = false; endStartCover() }
                    // A reminder that took over owns this flag now (see launchReminderTune).
                    if (reminderTuneGen == 0) coldBootResumeInProgress = false
                }
            }
        }
        handleDeepLink(intent)
        FeatureTourDialog.handleLaunch(this, intent, savedInstanceState)
        UpdateChecker(this).check(lifecycleScope)
        lifecycleScope.launch { applyAccent(com.iptvapp.util.RackAccent.load(prefs)) }
        // Cross-device live-TV handoff (see PlaybackHandoffManager kdoc) — only a prompt, never
        // auto-plays, so it doesn't fight with the cold-boot resume block above (which already
        // may have started this device's own last-played channel by the time this dialog shows;
        // the user explicitly opts in via "Watch Here" if they want the OTHER device's channel
        // instead). Same savedInstanceState == null guard as phone's HomeActivity — only a true
        // cold launch, never an orientation/config-change recreate.
        if (savedInstanceState == null) checkPlaybackHandoff()
    }

    /** TV equivalent of HomeActivity.checkPlaybackHandoff — see its kdoc. */
    private fun checkPlaybackHandoff() {
        lifecycleScope.launch {
            val session = playbackHandoffManager.checkPartnerSession() ?: return@launch
            androidx.appcompat.app.AlertDialog.Builder(this@TvHomeActivity)
                .setTitle("Continue Watching?")
                .setMessage("\"${session.title}\" is playing on ${session.deviceName}")
                .setPositiveButton("Watch Here") { _, _ ->
                    lifecycleScope.launch {
                        if (session.serverIndex != -1) {
                            val channel = viewModel.getMergedChannelByIndexAndId(session.serverIndex, session.streamId)
                            // Play it and leave Home up. Providers still opens from the sidebar.
                            if (channel != null) {
                                playMergedChannel(channel)
                                openHiddenMiniFullScreen { currentMiniServerIndex == channel.serverIndex && currentMiniMergedStreamId == channel.streamId }
                            }
                        } else {
                            val channel = viewModel.getChannelById(session.streamId)
                            if (channel != null) {
                                playInMiniPlayer(channel)
                                openHiddenMiniFullScreen()
                            }
                        }
                    }
                }
                .setNegativeButton("Dismiss", null)
                .show()
        }
    }


    // Selecting a sidebar section re-colors the active button (selectSection() below) using
    // this field rather than a hardcoded blue, so the accent survives navigation instead of
    // only showing briefly at launch before the first tap reverts it to the default color.
    private var currentAccent: Int = 0xFF06B6D4.toInt()
    private var currentAccentEnd: Int? = null

    /** Studio Rack labels (v6.87, same as the phone sidebar): the active one in the accent — a
     * gradient across the text for a gradient preset — the rest in the muted grey. */
    private fun paintSectionLabel(button: android.widget.TextView, active: Boolean) {
        if (active) com.iptvapp.util.AccentText.apply(button, currentAccent, currentAccentEnd)
        else com.iptvapp.util.AccentText.plain(button, getColor(com.iptvapp.R.color.rack_text_muted))
    }

    /** Recolors the sidebar, header buttons, and progress bars to the accent chosen in
     * Settings → Display, including a matching focus-ring color (not just the hardcoded blue). */
    private fun applyAccent(rack: com.iptvapp.util.RackAccent.Accent) {
        val accent = rack.start
        currentAccent = accent
        currentAccentEnd = rack.end
        listOf(
            binding.btnTvHome, binding.btnTvFavorites, binding.btnTvLive, binding.btnTvCategories,
            binding.btnTvMovies, binding.btnTvSeries, binding.btnTvGuide,
            binding.btnTvProviders
        ).forEach { com.iptvapp.util.TvAccentHelper.applyToButton(it, accent, rack.end) }
        // The currently active section's button should stay accent-colored and keep its
        // left-accent-bar marker (isSelected — see TvAccentHelper.buildFocusDrawable), not fall
        // back to the dim grey/unselected state applyToButton's fresh drawable would otherwise
        // leave every button in. While Home shows, that's Home's button (no section is open).
        sectionButtons.forEach { paintSectionLabel(it, false); it.isSelected = false }
        val active = if (homeShowing) binding.btnTvHome else activeSidebarButton()
        paintSectionLabel(active, true)
        active.isSelected = true
        updateProvidersHealthBadge(lastProvidersDownCount)

        styleCinematic(rack)
        com.iptvapp.util.AccentText.apply(binding.tvMktvWordmark, accent, rack.end)
        com.iptvapp.util.AccentText.apply(binding.tvTvEpg, accent, rack.end)
        com.iptvapp.util.RackAccent.paintProgress(binding.tvEpgProgress, rack)
        setProvidersModeButtonHighlight()
        binding.tvMiniPlayerProgress.indeterminateTintList = android.content.res.ColorStateList.valueOf(accent)
        binding.tvProgressBar.indeterminateTintList = android.content.res.ColorStateList.valueOf(accent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
        // Settings → Feature Tour comes back to this Home (single top): the tour starts here.
        FeatureTourDialog.handleLaunch(this, intent, null)
        if (intent.getBooleanExtra(EXTRA_REMOTE_HOME, false)) {
            intent.removeExtra(EXTRA_REMOTE_HOME)
            remoteHome()
        }
        LauncherPending.take(this, intent)?.let { card ->
            // onResume, which follows this, finds nothing left to take.
            launchLauncherCard(card)
            return
        }
        val tune = ReminderTune.take(this, intent) ?: return
        // onResume, which follows this, would otherwise re-prepare whatever is already on.
        launchReminderTune(tune.streamId, tune.serverIndex)
    }

    // Cancels an older lookup so it cannot start playback after a newer tap has resolved.
    private fun launchReminderTune(streamId: Int, serverIndex: Int, fallBackToLastPlayed: Boolean = false) {
        val generation = ++reminderTuneGen
        coldBootResumeInProgress = true
        startupResumeJob?.cancel()
        reminderTuneJob?.cancel()
        // A newer tune owns the screen: an older one's player launch still waiting out its delay
        // must not open over it.
        openPlayerJob?.cancel()
        reminderTuneJob = lifecycleScope.launch {
            try {
                val played = tuneToReminder(streamId, serverIndex, generation)
                if (!played && fallBackToLastPlayed && generation == reminderTuneGen) resumeLastPlayedChannel()
            } finally {
                if (generation == reminderTuneGen) coldBootResumeInProgress = false
            }
        }
    }

    private suspend fun resumeLastPlayedChannel() {
        val lastServerIndex = prefs.lastPlayedServerIndex.first()
        val lastStreamId = prefs.lastPlayedStreamId.first()
        if (lastServerIndex != -1 && lastStreamId != -1) {
            var channel: com.iptvapp.data.local.entities.MergedChannelEntity? = null
            for (attempt in 1..10) {
                channel = viewModel.getMergedChannelByIndexAndId(lastServerIndex, lastStreamId)
                if (channel != null) break
                delay(300)
            }
            if (channel != null) {
                // Stay on Home. Selecting Providers here hides the rows; that screen
                // still jumps to this channel when the user opens it.
                playMergedChannel(channel)
                return
            }
        }
        val recent = viewModel.getRecentChannel()
        if (recent != null) playInMiniPlayer(recent)
        // A start screen already opened a section's list: leave it open.
        if (navState == NavState.SIDEBAR) showSidebar()
    }

    // Plays the reminded channel and leaves the sidebar on the player. Returns false when the
    // channel isn't in the database, so cold boot can still resume the last one.
    private suspend fun tuneToReminder(streamId: Int, serverIndex: Int, generation: Int): Boolean {
        val target = try {
            viewModel.resolveReminderChannel(streamId, serverIndex)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            Toast.makeText(this, "Couldn't open that channel", Toast.LENGTH_SHORT).show()
            return false
        }
        if (generation != reminderTuneGen) return false
        kotlin.coroutines.coroutineContext.ensureActive()
        try {
            when (target) {
                is ReminderTarget.Primary -> {
                    playInMiniPlayer(target.channel)
                    miniPlayJob?.join()
                    // The mini player may have tuned a more reliable copy instead (reliableCopyOrSelf).
                    val playing = currentMiniStreamId.takeIf { it >= 0 } ?: target.channel.streamId
                    viewModel.setCurrentlyPlaying(playing)
                    prefs.setLastPlayedChannel(-1, playing)
                }
                is ReminderTarget.Merged -> {
                    playMergedChannel(target.channel)
                    miniPlayJob?.join()
                    prefs.setLastPlayedChannel(target.channel.serverIndex, target.channel.streamId)
                }
                null -> {
                    Toast.makeText(this, "Couldn't open that channel", Toast.LENGTH_SHORT).show()
                    return false
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            Toast.makeText(this, "Couldn't open that channel", Toast.LENGTH_SHORT).show()
            return false
        }
        if (binding.tvMoviesFullScreen.visibility == View.VISIBLE) {
            binding.tvMoviesFullScreen.visibility = View.GONE
            binding.tvMainContent.visibility = View.VISIBLE
        }
        if (binding.tvSeriesFullScreen.visibility == View.VISIBLE) {
            binding.tvSeriesFullScreen.visibility = View.GONE
            binding.tvMainContent.visibility = View.VISIBLE
        }
        showSidebar()
        // Home with the player off only loaded it: the reminded channel opens full screen.
        if (miniHiddenOnHome()) binding.tvMiniPlayerContainer.performClick()
        return true
    }

    // mktv://play (home-screen cards) is read by LauncherPending.take in onCreate / onNewIntent /
    // onResume, not here.
    private fun handleDeepLink(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme != "mktv") return
        when (uri.host) {
            "home" -> showSidebar()
        }
    }

    // A tapped card on the TV home screen. Same ownership rules as launchReminderTune: a newer
    // tap or reminder cancels this one, and cold-boot / onResume resume stay out of the way.
    private fun launchLauncherCard(link: String, fallBackToLastPlayed: Boolean = false) {
        val generation = ++reminderTuneGen
        coldBootResumeInProgress = true
        startupResumeJob?.cancel()
        reminderTuneJob?.cancel()
        openPlayerJob?.cancel() // see launchReminderTune
        reminderTuneJob = lifecycleScope.launch {
            try {
                val played = playLauncherCard(link, generation)
                if (!played && fallBackToLastPlayed && generation == reminderTuneGen) resumeLastPlayedChannel()
            } finally {
                if (generation == reminderTuneGen) coldBootResumeInProgress = false
            }
        }
    }

    // Opens the card's channel full screen, as before. The URL comes from the same place every
    // other primary-channel play gets it (getLiveStreamUrl: an M3U channel's own URL, or one built
    // from the saved login for Xtream) — never from the card. Returns false if nothing played.
    private suspend fun playLauncherCard(link: String, generation: Int): Boolean {
        when (val parsed = LauncherLink.parse(Intent.ACTION_VIEW, link)) {
            is LauncherLink.Parsed.Current -> {
                // The URL comes back from the same check as the channel, built from the same reading
                // of the login, so a provider switch part-way can't swap in another account's channel.
                val resolved = try {
                    LauncherLinks.resolve(this, prefs, parsed) { viewModel.getChannelById(it) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (generation != reminderTuneGen) return false
                if (resolved == null) {
                    Toast.makeText(
                        this,
                        "That channel isn't available any more. MKTV's home screen favorites have been refreshed.",
                        Toast.LENGTH_LONG
                    ).show()
                    launcherRepublish.value++
                    return false
                }
                kotlin.coroutines.coroutineContext.ensureActive()
                openPlayer(resolved.url, resolved.channel.name, resolved.channel.streamId)
                return true
            }
            is LauncherLink.Parsed.Legacy -> {
                // Made by v7.23 or older: says nothing about which provider it was for, so it isn't
                // guessed at. The row is published again in the new format.
                Toast.makeText(
                    this,
                    "MKTV's home screen favorites were updated — please pick the channel again.",
                    Toast.LENGTH_LONG
                ).show()
                launcherRepublish.value++
                return false
            }
            is LauncherLink.Parsed.Movie, is LauncherLink.Parsed.Episode -> {
                // A Watch Next card: open the title where Continue Watching would, if it still exists
                // and the card was made for the provider account signed in now.
                val hit = try {
                    watchNextTitle(parsed)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (generation != reminderTuneGen) return false
                if (hit == null) {
                    Toast.makeText(this, "That title isn't available any more.", Toast.LENGTH_LONG).show()
                    publishWatchNext()
                    return false
                }
                kotlin.coroutines.coroutineContext.ensureActive()
                homeHitUi.open(hit, link)
                return true
            }
            is LauncherLink.Parsed.Recording -> {
                val recording = db.recordingDao().getById(parsed.id)
                val key = com.iptvapp.tv.LauncherLinkKey.get(this)
                if (recording == null || !LauncherLink.verifyIdentity(key, LauncherLink.recordingIdentity(recording.id, recording.outputPath, recording.scheduledStartMs), parsed.token) ||
                    !com.iptvapp.tv.TvHomeIntegration.available(this, recording)) {
                    Toast.makeText(this, "That recording is no longer available.", Toast.LENGTH_LONG).show()
                    com.iptvapp.tv.TvHomeIntegration.request()
                    return false
                }
                if (generation != reminderTuneGen) return false
                com.iptvapp.util.RecordingFileUtils.playInApp(this, recording)
                return true
            }
            LauncherLink.Parsed.Invalid -> return false
        }
    }

    /** The movie or episode a Watch Next card names, checked against this install's key and login. */
    private suspend fun watchNextTitle(parsed: LauncherLink.Parsed): com.iptvapp.data.search.SearchHit? {
        val creds = prefs.credentials.first()
        val key = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.iptvapp.tv.LauncherLinkKey.get(this@TvHomeActivity) }
        val label = prefs.serverNickname.first().ifBlank { "Primary" }
        return when (parsed) {
            is LauncherLink.Parsed.Movie -> {
                val identity = LauncherLink.movieIdentity(creds.serverUrl, creds.username, parsed.vodId)
                if (!LauncherLink.verifyIdentity(key, identity, parsed.token)) return null
                if (parsed.vodId in prefs.launcherUnavailable(creds, "movie")) return null
                val vod = db.vodDao().getVodByStreamId(parsed.vodId) ?: return null
                com.iptvapp.data.search.SearchHit.Movie(vod, null, label)
            }
            is LauncherLink.Parsed.Episode -> {
                val identity = LauncherLink.episodeIdentity(creds.serverUrl, creds.username, parsed.seriesId, parsed.season, parsed.episode)
                if (!LauncherLink.verifyIdentity(key, identity, parsed.token)) return null
                if (parsed.seriesId in prefs.launcherUnavailable(creds, "series")) return null
                val series = db.seriesDao().getSeriesById(parsed.seriesId) ?: return null
                val hit = com.iptvapp.data.search.SearchHit.Series(series, null, label)
                com.iptvapp.data.search.SearchHit.Episode(hit, parsed.season, parsed.episode, "")
            }
            else -> null
        }
    }

    /** Matches the Watch Next row to what is in progress now. Off the main thread; never throws. */
    private fun publishWatchNext() {
        val app = applicationContext
        lifecycleScope.launch {
            try {
                com.iptvapp.tv.TvHomeIntegration.request()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    override fun onStart() {
        super.onStart()
        com.iptvapp.support.SupportPlayer.register(supportMini)
        com.iptvapp.util.ConnectionGate.addListener(miniConnectionListener)
        // Runs before a returning player result restarts the mini player: an audio-only session
        // still playing would be a second stream on a one-stream account.
        com.iptvapp.service.AudioOnlyService.stop(this)
        // Back in front: guide loads onStop cut short carry on (the clock tick only covers channel lists).
        viewModel.refreshEpgDisplay()
        // Back in MKTV with the guide still open over this screen: onStop stopped its picture, and
        // onResume (which starts it again) only comes once the guide closes.
        if (guideOver && currentMiniUrl.isNotEmpty() && miniPlayer?.playbackState == Player.STATE_IDLE) resumeMini()
        // Back from a movie or episode: its new position goes to the TV home screen's Watch Next row.
        publishWatchNext()
    }

    override fun onResume() {
        super.onResume()
        // Channel menus label Add/Remove Top Favorites from this copy of the list.
        lifecycleScope.launch { runCatching { com.iptvapp.data.home.TopFavoritesStore.load(prefs) } }
        // Here rather than onNewIntent: a phone Guide press that had to recreate this screen
        // arrives through onCreate instead.
        if (intent.getBooleanExtra(EXTRA_REMOTE_GUIDE, false)) {
            intent.removeExtra(EXTRA_REMOTE_GUIDE)
            remoteGuide()
        }
        // Search results are a snapshot: back from a movie's page (favorited, watched), they're
        // looked up again. Main-provider changes also arrive through the catalog; other
        // providers' don't.
        if (binding.tvMoviesFullScreen.visibility == View.VISIBLE && moviesFsSearchQuery.isNotBlank()) {
            submitFilteredMoviesFs(viewModel.vod.value)
        }
        // Back from Customize Home (from Home's rows or Settings): the Home tab may have been switched.
        val showTab = com.iptvapp.data.home.HomeLayout.parse(prefs.homeLayoutJsonNow(tv = true)).showHomeTab
        // Back from Customize Sidebar: the sidebar's order or hidden entries may have changed.
        val sidebar = prefs.tvSidebarConfigNow()
        if (showTab != homeTabShown || sidebar != sidebarItems) {
            sidebarItems = sidebar
            applyHomeTab(showTab)
            leaveHiddenSection()
        }
        // Back from watching something: Continue Watching and Recently Watched have moved on.
        if (homeShowing) refreshHome()
        com.iptvapp.update.UpdateChecker(this).resumeCheck(lifecycleScope)
        lifecycleScope.launch { applyAccent(com.iptvapp.util.RackAccent.load(prefs)) }
        // Cheap, always-visible reminder of which server/account is currently active.
        lifecycleScope.launch {
            val nickname = prefs.serverNickname.first()
            binding.tvEtSearch.hint = if (nickname.isNotBlank()) "Search ($nickname)…" else "Search…"
        }
        // A tap can resume this screen without onNewIntent. The channel id was saved at tap time.
        val tune = ReminderTune.take(this, intent)
        // Same for a home-screen card tapped while this screen was already open.
        val launcherCard = LauncherPending.take(this, intent)
        // A channel the phone picked on a screen that couldn't play it (a movie, Settings…), which
        // brought this one back for it. Ahead of the resume branches below, which would otherwise
        // restart the old channel over it.
        val remotePending = com.iptvapp.remote.RemoteControlServer.pendingTune
        com.iptvapp.remote.RemoteControlServer.pendingTune = null
        val remotePendingTarget = com.iptvapp.remote.RemoteControlServer.pendingTuneTarget
        com.iptvapp.remote.RemoteControlServer.pendingTuneTarget = null
        if (tune != null) {
            launchReminderTune(tune.streamId, tune.serverIndex)
        } else if (launcherCard != null) {
            launchLauncherCard(launcherCard)
        } else if (remotePending != null) {
            lifecycleScope.launch { remoteTune(remotePending, remotePendingTarget) }
        } else if (coldBootResumeInProgress) {
            // The tune, or cold-boot resume, owns the player until it finishes. Falling through
            // used to call play() on the paused channel and undo the switch.
        } else if (currentMiniUrl.isEmpty()) {
            lifecycleScope.launch {
                val recent = viewModel.getRecentChannel()
                if (recent != null) playInMiniPlayer(recent)
            }
        } else if (miniHiddenOnHome()) {
            // Home has the player off: the channel stays loaded but stopped until it's back.
            miniHeldForHome = true
        } else if (miniKeptPlaying) {
            // Back from the guide over this screen (Cinematic): the same stream, still running.
        } else if (!currentMiniIsVod && currentMiniUrl.isNotEmpty()) {
            // Re-prepare so ExoPlayer re-fetches the manifest and starts at the real live
            // edge, instead of resuming from whatever position was buffered before pausing.
            miniPlayer?.setMediaItem(MediaItem.fromUri(currentMiniUrl))
            miniPlayer?.prepare()
            miniPlayer?.playWhenReady = true
        } else if (miniPlayer?.isPlaying == false) {
            // A movie, where it was (it used to start over after every other screen).
            if (!miniMoviePaused) resumeMini()
        }
        miniKeptPlaying = false
        val clockFmt = SimpleDateFormat("h:mm a", Locale.getDefault())
        clockJob = lifecycleScope.launch {
            while (true) {
                val now = Date()
                binding.tvClock.text = clockFmt.format(now)
                cineBar?.clock(binding.tvClock.text)
                // Redraws times and progress from the stored guide; the provider is asked only for
                // channels whose guide has run out (see HomeViewModel.startEpgLoad).
                if (navState == NavState.CHANNELS) viewModel.refreshEpgDisplay()
                delay(30_000)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        clockJob?.cancel()
        autoPreviewJob?.cancel()
    }

    override fun onStop() {
        super.onStop()
        com.iptvapp.support.SupportPlayer.unregister(supportMini)
        takeover.clear()
        com.iptvapp.util.ConnectionGate.removeListener(miniConnectionListener)
        miniWaiter.end()
        playerOpenedAtMs = -com.iptvapp.ui.player.StreamSlot.OPENS_WITHIN_MS
        // A Full-Screen Live TV start: the player is over this screen now, so it can show again.
        if (binding.root.alpha < 1f) endStartCover()
        // No Home refreshes while hidden; onResume starts them again while Home shows.
        homeRefreshJob?.cancel()
        if (!isChangingConfigurations) {
            // Same as the phone home screen: a live channel is stopped (decoder and provider
            // connection released; onResume re-prepares it at the live edge), VOD pauses in place.
            miniMoviePaused = currentMiniIsVod && miniPlayer?.playWhenReady == false
            if (currentMiniIsVod) {
                miniPlayer?.pause()
            } else {
                miniPlayJob?.cancel() // a pending retry would restart it in the background
                miniPlayer?.stop()
            }
            // Guide requests belong to this screen being in front; the clock tick restarts them.
            viewModel.cancelEpgLoads()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        com.iptvapp.ui.guide.GuidePreview.closed(this)
        com.iptvapp.remote.RemoteControlServer.stop()
        com.iptvapp.ui.player.StreamSlot.release(miniPlayer)
        miniPlayer = null
    }

    // ── Mini player ──────────────────────────────────────────────────────────

    private fun setupMiniPlayer() {
        // See HomeActivity.initMiniPlayer's kdoc — ExoPlayer's default User-Agent gets
        // blocked by some Cloudflare-fronted IPTV CDNs on the stream endpoint specifically;
        // mirror fullscreen playback's custom OkHttpDataSource.Factory here too.
        val upstreamDataSourceFactory = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(okHttpClient)
            .setUserAgent("MKTV/${com.iptvapp.BuildConfig.VERSION_NAME} (Linux;Android ${android.os.Build.VERSION.RELEASE}) ExoPlayerLib/1.4.1")
        val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this)
            .setDataSourceFactory(upstreamDataSourceFactory)
        miniPlayer = ExoPlayer.Builder(this).setMediaSourceFactory(mediaSourceFactory).build().also { player ->
            com.iptvapp.ui.player.StreamSlot.watch(player)
            binding.tvMiniPlayerView.player = player
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    binding.tvMiniPlayerProgress.visibility =
                        if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                    val clock = android.os.SystemClock.elapsedRealtime()
                    if (state == Player.STATE_READY) { miniSteady.onReady(clock); miniWaiter.end(); miniAccountInUseNoticeUrl = ""; takeover.clear() }
                    else miniSteady.onNotReady(clock)
                    // The provider closed a live stream without an error: the picture just stood still.
                    if (state == Player.STATE_ENDED && !currentMiniIsVod) retryMini()
                }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    com.iptvapp.IptvApplication.logPlaybackEvent(
                        applicationContext,
                        "TV MINI PLAYER ERROR: isVod=$currentMiniIsVod streamId=$currentMiniStreamId " +
                            "errorCode=${error.errorCodeName} cause=${error.cause?.javaClass?.simpleName} " +
                            "message=${error.message} retryCount=$miniRetryCount url=$currentMiniUrl"
                    )
                    if (com.iptvapp.util.StreamErrors.isAccountInUse(error)) takeover.refused(currentMiniUrl, certain = true)
                    // A local outage spends none of the five retries.
                    com.iptvapp.util.ConnectionGate.suspect(this@TvHomeActivity)
                    if (com.iptvapp.util.ConnectionGate.isOffline(this@TvHomeActivity)) {
                        if (currentMiniUrl.isEmpty()) return
                        miniPlayJob?.cancel()
                        miniWaiter.enter()
                        return
                    }
                    retryMini()
                }

                private fun retryMini() {
                    if (currentMiniUrl.isEmpty() || takeover.asking) return
                    if (miniSteady.onTrouble(android.os.SystemClock.elapsedRealtime()) || takeover.freeing) miniRetryCount = 0
                    if (miniRetryCount >= 5) return
                    miniRetryCount++
                    miniPlayJob?.cancel()
                    miniPlayJob = lifecycleScope.launch {
                        delay(3000L)
                        reopenMini()
                    }
                }
            })
        }
        // Reachable via D-pad (Right from sidebar/content lists) since the FULL SCREEN
        // button was removed — focusing this and pressing OK now does what that button did.
        binding.tvMiniPlayerContainer.setOnClickListener {
            if (currentMiniUrl.isNotEmpty()) {
                val pos = miniPlayer?.currentPosition ?: 0L
                openPlayer(
                    currentMiniUrl, currentMiniTitle, currentMiniStreamId, isVod = currentMiniIsVod, resumeMs = pos,
                    serverIndex = currentMiniServerIndex, mergedStreamId = currentMiniMergedStreamId
                )
            }
        }
        // Cold-boot resume (primary or merged) is now handled once, centrally, in onCreate —
        // this used to unconditionally resume the primary "recent channel" here too, racing
        // ahead of onCreate's merged-channel lookup (which needs a retry loop and so can take
        // up to ~3s) since setupMiniPlayer() runs synchronously before that async resume even
        // starts. It won that race essentially every time, which is why cold-booting into a
        // merged channel kept showing a primary channel instead.
    }

    // "5 · CBS Miami" when the channel has a user-assigned custom number (see
    // ChannelEntity.customNum's kdoc — auto-assigned on favoriting a US channel), otherwise just
    // the plain name. Deliberately customNum only, not the provider's raw num — those are often
    // huge/meaningless internal IDs on non-US channels too, not something worth surfacing.
    // Shared by the mini player's now-playing footer and its scroll-preview so the number shows
    // whether you're actively watching or just browsing past a numbered favorite.
    private fun miniPlayerTitleFor(channel: ChannelEntity): String =
        channel.customNum?.let { "$it · ${channel.name}" } ?: channel.name

    /** [channel], or — when it keeps failing and another copy of the same channel has been
     * playing fine — that copy, with a toast saying so (Settings: Use the most reliable copy).
     * Every primary live tune path goes through this, full screen included, so opening the
     * player directly can't bring back the failing original. */
    private suspend fun reliableCopyOrSelf(channel: ChannelEntity): ChannelEntity {
        if (!prefs.preferReliableCopy.first()) return channel
        val better = viewModel.findMoreReliableCopy(channel.streamId) ?: return channel
        Toast.makeText(this@TvHomeActivity, "Playing \"${better.name}\" — \"${channel.name}\" has been failing lately", Toast.LENGTH_LONG).show()
        return better
    }

    private fun playInMiniPlayer(channel: ChannelEntity) {
        miniPlayJob?.cancel()
        miniWaiter.end()
        freshMini()
        miniPlayJob = lifecycleScope.launch {
            // Substituted inside this job, so whoever awaits miniPlayJob (reminder tunes) waits for
            // the channel that actually plays.
            val requested = channel
            val channel = reliableCopyOrSelf(requested)
            miniSubstitution = if (channel.streamId != requested.streamId) channel.streamId to requested.streamId else null
            if (channel.streamId != requested.streamId) {
                // The click handler marked the original as playing; the list should show this one.
                viewModel.setCurrentlyPlaying(channel.streamId)
            }
            val url = viewModel.getLiveStreamUrl(channel.streamId)
            currentMiniUrl = url
            currentMiniTitle = miniPlayerTitleFor(channel)
            currentMiniStreamId = channel.streamId
            currentMiniServerIndex = -1
            currentMiniIsVod = false
            binding.tvTvChannelName.text = currentMiniTitle
            com.iptvapp.remote.RemoteControlServer.nowPlaying = currentMiniTitle
            startMini(url)
            // Beside the job, not in it: whoever waits for the channel (reminder and phone tunes)
            // shouldn't also wait on a guide request.
            val id = channel.streamId
            lifecycleScope.launch { if (currentMiniStreamId == id) refreshMiniEpg(id) }
            startEpgRefreshLoop(id)
        }
    }

    // Prefer the same shared channelEpgText/channelEpgProgress source the guide and the
    // channel-focus preview use, so the mini player never disagrees with what the guide
    // shows for "now playing". Only fall back to a fresh single-stream fetch if this
    // channel isn't in that batch (e.g. played from outside the currently browsed list).
    private suspend fun refreshMiniEpg(streamId: Int) {
        val sharedText = viewModel.channelEpgText.value[streamId]
        val sharedProgress = viewModel.channelEpgProgress.value[streamId]
        val epg = sharedText ?: viewModel.getEpgText(streamId)
        val progress = sharedProgress ?: viewModel.getMiniEpgProgress(streamId)
        // The lookups above can take a while; if another channel was tuned meanwhile, its own refresh
        // owns the line — don't write this (older) channel's guide over it.
        if (currentMiniStreamId != streamId) return

        binding.tvTvEpg.text = epg
        if (progress > 0) {
            binding.tvEpgProgress.progress = progress
            binding.tvEpgProgress.visibility = View.VISIBLE
        } else {
            binding.tvEpgProgress.visibility = View.GONE
        }
    }

    private fun startEpgRefreshLoop(streamId: Int) {
        epgRefreshJob?.cancel()
        epgRefreshJob = lifecycleScope.launch {
            while (true) {
                delay(60_000)
                if (currentMiniStreamId == streamId) refreshMiniEpg(streamId)
                else break
            }
        }
    }

    private fun preWarmChannel(channel: ChannelEntity) {
        preWarmJob?.cancel()
        preWarmJob = lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val url = viewModel.getLiveStreamUrl(channel.streamId)
                val conn = java.net.URL(com.iptvapp.data.roost.ServerRoutes.resolve(url)).openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "HEAD"
                conn.connectTimeout = 3000
                conn.readTimeout = 2000
                conn.instanceFollowRedirects = true
                conn.connect()
                conn.disconnect()
            } catch (_: Exception) {}
        }
    }

    // ── Adapters ─────────────────────────────────────────────────────────────

    private fun setupAdapters() {
        categoryAdapter = CategoryAdapter(
            openServer = { kind ->
                when (kind) {
                    "vod" -> viewModel.selectedMergedVodServerIndex
                    "series" -> viewModel.selectedMergedSeriesServerIndex
                    else -> viewModel.selectedMergedServerIndex
                }
            },
            onCategoryClick = { cat ->
                var showChannels = true
                when (currentSection) {
                    Section.FAVORITES -> {
                        showFavoriteGenreChannels(cat.categoryId, "FAVORITES")
                        // showFavoriteGenreChannels already handles panel/list state itself.
                        showChannels = false
                    }
                    Section.LIVE -> {
                        setContentAdapter(channelAdapter, isGrid = false)
                        viewModel.selectLiveCategory(cat.categoryId)
                    }
                    Section.CATEGORIES -> {
                        setContentAdapter(channelAdapter, isGrid = false)
                        viewModel.selectFavCategory(cat.categoryId)
                    }
                    Section.MOVIES -> {
                        setContentAdapter(vodAdapter, isGrid = false)
                        viewModel.selectVodCategory(cat.categoryId)
                    }
                    Section.PROVIDERS -> when (providersMode) {
                        ProvidersMode.CHANNELS -> {
                            // 3-level drill (server -> category -> channels): the first tap picks
                            // a server and should show ITS categories next, not channels yet.
                            // Merged favorites are now viewed from the main Favorites tab (combined
                            // with primary favorites, auto genre-classified) instead of a dedicated
                            // "★ Favorites" tile here — favoriting/folder-assignment per channel
                            // still works via each row's star and long-press menu.
                            if (viewModel.selectedMergedServerIndex == null) {
                                viewModel.selectMergedServer(cat.categoryId.toInt())
                                categoryAdapter.submitList(emptyList())
                                followFolders(viewModel.mergedCategories, ProvidersMode.CHANNELS, { viewModel.selectedMergedServerIndex != null }, ::mergedCategoriesToSynthetic)
                                showCategoryPanel("PROVIDERS")
                                showChannels = false
                            } else {
                                val categoryId = if (cat.categoryId == NO_CATEGORY_ID) null else cat.categoryId
                                viewModel.selectMergedCategory(categoryId)
                                setContentAdapter(mergedChannelAdapter, isGrid = false)
                            }
                        }
                        ProvidersMode.MOVIES -> {
                            if (viewModel.selectedMergedVodServerIndex == null) {
                                viewModel.selectMergedVodServer(cat.categoryId.toInt())
                                categoryAdapter.submitList(emptyList())
                                followFolders(viewModel.mergedVodCategories, ProvidersMode.MOVIES, { viewModel.selectedMergedVodServerIndex != null }, ::mergedVodCategoriesToSynthetic)
                                showCategoryPanel("MOVIES")
                                showChannels = false
                            } else {
                                val categoryId = if (cat.categoryId == NO_CATEGORY_ID) null else cat.categoryId
                                viewModel.selectMergedVodCategory(categoryId)
                                setContentAdapter(mergedVodAdapter, isGrid = false)
                            }
                        }
                        ProvidersMode.SERIES -> {
                            if (viewModel.selectedMergedSeriesServerIndex == null) {
                                viewModel.selectMergedSeriesServer(cat.categoryId.toInt())
                                categoryAdapter.submitList(emptyList())
                                followFolders(viewModel.mergedSeriesCategories, ProvidersMode.SERIES, { viewModel.selectedMergedSeriesServerIndex != null }, ::mergedSeriesCategoriesToSynthetic)
                                showCategoryPanel("SERIES")
                                showChannels = false
                            } else {
                                val categoryId = if (cat.categoryId == NO_CATEGORY_ID) null else cat.categoryId
                                viewModel.selectMergedSeriesCategory(categoryId)
                                setContentAdapter(mergedSeriesAdapter, isGrid = false)
                            }
                        }
                    }
                    else -> {}
                }
                if (showChannels) showChannelPanel(cat.categoryName)
            },
            onCategoryLongClick = { cat ->
                if (currentSection == Section.LIVE) {
                    viewModel.toggleLiveCategoryFavorite(cat.categoryId)
                    Toast.makeText(this, "Category favorite updated", Toast.LENGTH_SHORT).show()
                }
                // No rename/delete for Favorites' auto-derived genre tiles.
            }
        )

        channelAdapter = ChannelAdapter(
            onChannelClick = { channel ->
                if (bulkSelectMode) {
                    if (!bulkSelectedIds.add(channel.streamId)) bulkSelectedIds.remove(channel.streamId)
                    channelAdapter.submitBulkSelection(bulkSelectedIds.toSet())
                    Toast.makeText(this, "${bulkSelectedIds.size} selected", Toast.LENGTH_SHORT).show()
                    bulkSelectHandler.removeCallbacks(bulkSelectIdleRunnable)
                    if (bulkSelectedIds.isEmpty()) bulkSelectMode = false
                    else bulkSelectHandler.postDelayed(bulkSelectIdleRunnable, 3000)
                    updateTvBulkSelectUi()
                    return@ChannelAdapter
                }
                lifecycleScope.launch {
                    playInMiniPlayer(channel)
                    viewModel.markChannelWatched(channel.streamId)
                    viewModel.setCurrentlyPlaying(channel.streamId)
                }
                scrollGuideToChannel(channel.streamId)
                scheduleTvAutoCollapse()
            },
            onChannelDoubleClick = { channel ->
                val ids = viewModel.channels.value.map { it.streamId }.toIntArray()
                lifecycleScope.launch {
                    val ch = reliableCopyOrSelf(channel)
                    val url = viewModel.getLiveStreamUrl(ch.streamId)
                    openPlayer(url, ch.name, ch.streamId, ids, zapFromStreamId = channel.streamId)
                }
            },
            onFavoriteClick = { channel ->
                viewModel.toggleChannelFavorite(channel.streamId)
                val msg = if (channel.isFavorite) "Removed from favorites" else "Added to favorites"
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            },
            onChannelLongClick = { channel -> showTvChannelActionsMenu(channel) },
            // Opt-in only (default off) — see PreferencesManager.liveChannelPreviewEnabled's
            // kdoc. Independent of preWarmChannel below (a HEAD-only DNS/TCP warm, no video) —
            // this actually decodes and shows a muted preview once focus settles.
            // Never in Cinematic: going through channels there opens no stream of its own.
            livePreviewUrlProvider = { channel -> if (cinematic) null else viewModel.getLiveChannelPreviewUrl(channel) }
        )
        // "+N" only for the exact category list it was counted for (Combine duplicate channels).
        channelAdapter.duplicateCountsFor = viewModel::duplicateCountsFor
        lifecycleScope.launch { viewModel.duplicateCountsChanged.collect { channelAdapter.refreshDuplicateCopies() } }
        channelAdapter.isTvMode = true
        channelAdapter.onChannelFocused = { channel ->
            binding.tvTvChannelName.text = miniPlayerTitleFor(channel)
            val epgText = viewModel.channelEpgText.value[channel.streamId]
            binding.tvTvEpg.text = epgText ?: ""
            val progress = viewModel.channelEpgProgress.value[channel.streamId] ?: 0
            if (progress > 0) {
                binding.tvEpgProgress.progress = progress
                binding.tvEpgProgress.visibility = View.VISIBLE
            } else {
                binding.tvEpgProgress.visibility = View.GONE
            }
            if (preWarmEnabled) preWarmChannel(channel)
        }

        mergedChannelAdapter = MergedChannelAdapter(
            onChannelClick = onChannelClick@{ channel ->
                if (bulkSelectMergedMode) {
                    val key = "${channel.serverIndex}:${channel.streamId}"
                    if (!bulkSelectedMergedKeys.add(key)) bulkSelectedMergedKeys.remove(key)
                    mergedChannelAdapter.submitBulkSelection(bulkSelectedMergedKeys.toSet())
                    Toast.makeText(this, "${bulkSelectedMergedKeys.size} selected", Toast.LENGTH_SHORT).show()
                    bulkSelectHandler.removeCallbacks(bulkSelectMergedIdleRunnable)
                    if (bulkSelectedMergedKeys.isEmpty()) bulkSelectMergedMode = false
                    else bulkSelectHandler.postDelayed(bulkSelectMergedIdleRunnable, 3000)
                    updateTvBulkSelectUi()
                    return@onChannelClick
                }
                playMergedChannel(channel)
            },
            onFavoriteClick = { channel ->
                viewModel.setMergedChannelFavorite(channel, !channel.isFavorite)
                Toast.makeText(this, if (channel.isFavorite) "Removed from favorites" else "Added to favorites", Toast.LENGTH_SHORT).show()
            },
            // Star is now D-pad-reachable (see isTvMode below) — long-press still works too,
            // as an alternate path into the fuller actions menu (Play Fullscreen/Move to
            // Folder/bulk-select), same shape as phone's showMergedChannelActionsMenu.
            onChannelLongClick = { channel ->
                val key = "${channel.serverIndex}:${channel.streamId}"
                val options = mutableListOf(
                    "Play Fullscreen",
                    if (channel.isFavorite) "Remove from Favorites" else "Add to Favorites",
                    TopFavoritesMenu.label(channel.serverIndex, channel.streamId),
                    if (bulkSelectedMergedKeys.contains(key)) "Deselect (bulk)" else "Select (bulk add to favorites)"
                )
                if (channel.isFavorite) options.add("Move to Folder")
                options.add(HomeActivity.ALL_SOURCES)
                if (bulkSelectMergedMode && bulkSelectedMergedKeys.isNotEmpty()) {
                    options.add(0, "✓ Hide ${bulkSelectedMergedKeys.size} selected")
                    options.add(0, "✓ Add ${bulkSelectedMergedKeys.size} selected to favorites")
                }
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("${channel.name} · ${channel.serverNickname}")
                    .setItems(options.toTypedArray()) { _, which ->
                        when (options[which]) {
                            HomeActivity.ALL_SOURCES ->
                                com.iptvapp.ui.player.ChannelSourcesDialog.show(this, homeRepository, channel.name, smartChannels, currentFocus, channel.serverIndex, channel.streamId) { u, t, s, si, m -> openPlayer(u, t, s, serverIndex = si, mergedStreamId = m) }
                            "Play Fullscreen" -> lifecycleScope.launch {
                                try {
                                    val url = viewModel.getMergedLiveStreamUrl(channel.serverIndex, channel.streamId)
                                    openPlayer(url, "${channel.name} · ${channel.serverNickname}", -1, serverIndex = channel.serverIndex, mergedStreamId = channel.streamId)
                                } catch (_: Exception) {
                                    Toast.makeText(this@TvHomeActivity, "Couldn't load this channel", Toast.LENGTH_SHORT).show()
                                }
                            }
                            TopFavoritesMenu.ADD, TopFavoritesMenu.REMOVE -> TopFavoritesMenu.toggle(this, prefs, channel.serverIndex, channel.streamId, channel.name)
                            "Add to Favorites", "Remove from Favorites" -> {
                                viewModel.setMergedChannelFavorite(channel, !channel.isFavorite)
                                Toast.makeText(this, if (channel.isFavorite) "Removed from favorites" else "Added to favorites", Toast.LENGTH_SHORT).show()
                            }
                            "Select (bulk add to favorites)" -> {
                                bulkSelectMergedMode = true
                                bulkSelectedMergedKeys.add(key)
                                mergedChannelAdapter.submitBulkSelection(bulkSelectedMergedKeys.toSet())
                                updateTvBulkSelectUi()
                                Toast.makeText(this, "${bulkSelectedMergedKeys.size} selected — select more, or wait to add them", Toast.LENGTH_SHORT).show()
                                bulkSelectHandler.removeCallbacks(bulkSelectMergedIdleRunnable)
                                bulkSelectHandler.postDelayed(bulkSelectMergedIdleRunnable, 3000)
                            }
                            "Deselect (bulk)" -> {
                                bulkSelectedMergedKeys.remove(key)
                                mergedChannelAdapter.submitBulkSelection(bulkSelectedMergedKeys.toSet())
                                if (bulkSelectedMergedKeys.isEmpty()) {
                                    bulkSelectMergedMode = false
                                    bulkSelectHandler.removeCallbacks(bulkSelectMergedIdleRunnable)
                                }
                                updateTvBulkSelectUi()
                            }
                            "Move to Folder" -> showMoveToFolderDialog(channel)
                            else -> if (options[which].startsWith("✓ Add")) {
                                bulkSelectHandler.removeCallbacks(bulkSelectMergedIdleRunnable)
                                viewModel.bulkAddMergedFavorites(bulkSelectedMergedKeys.toSet())
                                Toast.makeText(this, "Added ${bulkSelectedMergedKeys.size} channels to favorites", Toast.LENGTH_SHORT).show()
                                clearTvBulkSelectionMerged()
                            } else if (options[which].startsWith("✓ Hide")) {
                                bulkSelectHandler.removeCallbacks(bulkSelectMergedIdleRunnable)
                                val count = bulkSelectedMergedKeys.size
                                val items = bulkSelectedMergedKeys.mapNotNull { k ->
                                    val (serverIndex, streamId) = k.split(":", limit = 2)
                                    viewModel.mergedChannels.value.firstOrNull { it.serverIndex == serverIndex.toInt() && it.streamId == streamId.toInt() }
                                }
                                viewModel.bulkHideMergedChannels(items)
                                Toast.makeText(this, "$count channels hidden", Toast.LENGTH_SHORT).show()
                                clearTvBulkSelectionMerged()
                            }
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        )
        // "+N" only for the exact category list it was counted for (Combine duplicate channels).
        mergedChannelAdapter.duplicateCountsFor = viewModel::duplicateCountsFor
        lifecycleScope.launch { viewModel.duplicateCountsChanged.collect { mergedChannelAdapter.refreshDuplicateCopies() } }
        mergedChannelAdapter.isTvMode = true

        // Providers' Movies mode — same shape as mergedChannelAdapter above, but plays directly
        // via MergedVodDetailActivity instead of the mini player (a movie is a single stream,
        // not something to zap through). Favorite/long-press menu ported from the phone's
        // equivalent (HomeActivity's Providers Movies long-press).
        mergedVodAdapter = MergedVodAdapter(
            onItemClick = onItemClick@{ vod ->
                if (bulkSelectMergedVodMode) {
                    val key = "${vod.serverIndex}:${vod.streamId}"
                    if (!bulkSelectedMergedVodKeys.add(key)) bulkSelectedMergedVodKeys.remove(key)
                    mergedVodAdapter.submitBulkSelection(bulkSelectedMergedVodKeys.toSet())
                    Toast.makeText(this, "${bulkSelectedMergedVodKeys.size} selected", Toast.LENGTH_SHORT).show()
                    if (bulkSelectedMergedVodKeys.isEmpty()) bulkSelectMergedVodMode = false
                    updateTvBulkSelectUi()
                    return@onItemClick
                }
                openMergedVodDetail(vod)
            },
            onFavoriteClick = { vod ->
                viewModel.setMergedVodFavorite(vod, !vod.isFavorite)
                Toast.makeText(this, if (vod.isFavorite) "Removed from favorites" else "Added to favorites", Toast.LENGTH_SHORT).show()
            },
            // Second long-press while already selecting offers Select All/Deselect All, same
            // "nowhere else in a tap-to-toggle flow to reach select-everything" reasoning as
            // phone's showBulkSelectAllMenu.
            onItemLongClick = { vod ->
                if (bulkSelectMergedVodMode) {
                    androidx.appcompat.app.AlertDialog.Builder(this)
                        .setItems(arrayOf("Select All movies", "Deselect All", "Cancel")) { _, which ->
                            when (which) {
                                0 -> {
                                    bulkSelectedMergedVodKeys.addAll(viewModel.mergedVod.value.map { "${it.serverIndex}:${it.streamId}" })
                                    mergedVodAdapter.submitBulkSelection(bulkSelectedMergedVodKeys.toSet())
                                    Toast.makeText(this, "${bulkSelectedMergedVodKeys.size} selected", Toast.LENGTH_SHORT).show()
                                    updateTvBulkSelectUi()
                                }
                                1 -> clearTvBulkSelectionMergedVod()
                            }
                        }
                        .show()
                    return@MergedVodAdapter
                }
                val options = mutableListOf(
                    if (vod.isFavorite) "Remove from Favorites" else "Add to Favorites",
                    "Select (bulk hide)"
                )
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("${vod.name} · ${vod.serverNickname}")
                    .setItems(options.toTypedArray()) { _, which ->
                        when (options[which]) {
                            "Add to Favorites", "Remove from Favorites" -> {
                                viewModel.setMergedVodFavorite(vod, !vod.isFavorite)
                                Toast.makeText(this, if (vod.isFavorite) "Removed from favorites" else "Added to favorites", Toast.LENGTH_SHORT).show()
                            }
                            "Select (bulk hide)" -> {
                                bulkSelectMergedVodMode = true
                                bulkSelectedMergedVodKeys.add("${vod.serverIndex}:${vod.streamId}")
                                mergedVodAdapter.submitBulkSelection(bulkSelectedMergedVodKeys.toSet())
                                updateTvBulkSelectUi()
                                Toast.makeText(this, "${bulkSelectedMergedVodKeys.size} selected — select more to hide", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            },
            // Feature A — see HomeViewModel.getMergedVodPreviewUrl kdoc for the Settings-toggle +
            // Feature C budget-check gating (null return = skip preview, static poster stays).
            vodPreviewUrlProvider = { vod ->
                try { viewModel.getMergedVodPreviewUrl(vod) } catch (_: Exception) { null }
            }
        )
        mergedVodAdapter.isTvMode = true

        // Providers' Series mode — opens SeriesDetailActivity per tap, same as the phone's
        // equivalent (a series is never itself a single playable stream).
        mergedSeriesAdapter = MergedSeriesAdapter(
            onItemClick = onItemClick@{ series ->
                if (bulkSelectMergedSeriesMode) {
                    val key = "${series.serverIndex}:${series.seriesId}"
                    if (!bulkSelectedMergedSeriesKeys.add(key)) bulkSelectedMergedSeriesKeys.remove(key)
                    mergedSeriesAdapter.submitBulkSelection(bulkSelectedMergedSeriesKeys.toSet())
                    Toast.makeText(this, "${bulkSelectedMergedSeriesKeys.size} selected", Toast.LENGTH_SHORT).show()
                    if (bulkSelectedMergedSeriesKeys.isEmpty()) bulkSelectMergedSeriesMode = false
                    updateTvBulkSelectUi()
                    return@onItemClick
                }
                startActivity(Intent(this, SeriesDetailActivity::class.java).apply {
                    putExtra("series_id", series.seriesId)
                    putExtra("series_name", series.name)
                    putExtra("series_cover", series.cover)
                    putExtra("series_genre", series.genre)
                    putExtra("series_rating", series.rating)
                    putExtra("series_plot", series.plot)
                    putExtra("server_index", series.serverIndex)
                })
            },
            onFavoriteClick = { series ->
                viewModel.setMergedSeriesFavorite(series, !series.isFavorite)
                Toast.makeText(this, if (series.isFavorite) "Removed from favorites" else "Added to favorites", Toast.LENGTH_SHORT).show()
            },
            onItemLongClick = { series ->
                if (bulkSelectMergedSeriesMode) {
                    androidx.appcompat.app.AlertDialog.Builder(this)
                        .setItems(arrayOf("Select All shows", "Deselect All", "Cancel")) { _, which ->
                            when (which) {
                                0 -> {
                                    bulkSelectedMergedSeriesKeys.addAll(viewModel.mergedSeries.value.map { "${it.serverIndex}:${it.seriesId}" })
                                    mergedSeriesAdapter.submitBulkSelection(bulkSelectedMergedSeriesKeys.toSet())
                                    Toast.makeText(this, "${bulkSelectedMergedSeriesKeys.size} selected", Toast.LENGTH_SHORT).show()
                                    updateTvBulkSelectUi()
                                }
                                1 -> clearTvBulkSelectionMergedSeries()
                            }
                        }
                        .show()
                    return@MergedSeriesAdapter
                }
                val options = mutableListOf(
                    if (series.isFavorite) "Remove from Favorites" else "Add to Favorites",
                    "Select (bulk hide)"
                )
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("${series.name} · ${series.serverNickname}")
                    .setItems(options.toTypedArray()) { _, which ->
                        when (options[which]) {
                            "Add to Favorites", "Remove from Favorites" -> {
                                viewModel.setMergedSeriesFavorite(series, !series.isFavorite)
                                Toast.makeText(this, if (series.isFavorite) "Removed from favorites" else "Added to favorites", Toast.LENGTH_SHORT).show()
                            }
                            "Select (bulk hide)" -> {
                                bulkSelectMergedSeriesMode = true
                                bulkSelectedMergedSeriesKeys.add("${series.serverIndex}:${series.seriesId}")
                                mergedSeriesAdapter.submitBulkSelection(bulkSelectedMergedSeriesKeys.toSet())
                                updateTvBulkSelectUi()
                                Toast.makeText(this, "${bulkSelectedMergedSeriesKeys.size} selected — select more to hide", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        )
        mergedSeriesAdapter.isTvMode = true

        combinedFavoriteAdapter = CombinedFavoriteAdapter(
            onChannelClick = ::onCombinedFavoriteClick,
            onFavoriteClick = ::onCombinedFavoriteStarClick,
            onChannelLongClick = ::onCombinedFavoriteLongClick,
            livePreviewUrlProvider = { item ->
                if (cinematic) null else when (item) {
                    is CombinedFavorite.Primary -> viewModel.getLiveChannelPreviewUrl(item.channel)
                    is CombinedFavorite.Merged -> viewModel.getMergedLiveChannelPreviewUrl(item.channel)
                }
            }
        )
        combinedFavoriteAdapter.isTvMode = true
        combinedFavoriteAdapter.onChannelFocused = ::onCombinedFavoriteFocused

        vodAdapter = VodAdapter(
            onVodClick = { vod ->
                lifecycleScope.launch {
                    val url = viewModel.getVodStreamUrl(vod.streamId, vod.containerExtension)
                    currentMiniUrl = url
                    currentMiniTitle = vod.name
                    currentMiniStreamId = vod.streamId
                    currentMiniServerIndex = -1
                    currentMiniIsVod = true
                    miniPlayJob?.cancel()
                    freshMini()
                    binding.tvTvChannelName.text = vod.name
                    startMini(url)
                }
            },
            onFavoriteClick = {},
            onVodLongClick = { vod ->
                startActivity(Intent(this, com.iptvapp.ui.vod.VodDetailActivity::class.java).apply {
                    putExtra("vod_stream_id", vod.streamId)
                    putExtra("vod_name", vod.name)
                    putExtra("vod_container_extension", vod.containerExtension)
                    putExtra("vod_cover", vod.streamIcon)
                    putExtra("vod_rating", vod.rating)
                })
            },
            vodPreviewUrlProvider = { vod ->
                try { viewModel.getVodPreviewUrl(vod) } catch (_: Exception) { null }
            }
        )

        // Full-screen Movies browse grid (see showMoviesFullScreen) — unlike vodAdapter above
        // (which plays into the mini player, since it lives alongside one), this view has no
        // mini player visible at all, so a tap plays straight into fullscreen PlayerActivity
        // instead — the Netflix-style "tap a poster, it plays" pattern this screen is going for.
        // Long-press still opens the same detail screen; short-press on the star still favorites
        // without opening/playing anything.
        tvVodPosterAdapter = TvVodPosterAdapter(
            onVodClick = onVodClick@{ vod ->
                // Cinematic: OK opens the movie's page (Play or Resume, trailer, favorites).
                if (cinematic) { openMovieTile(vod); return@onVodClick }
                moviesFsOtherProviders[vod.streamId]?.let { playMergedVod(it); return@onVodClick }
                lifecycleScope.launch {
                    try {
                        val url = viewModel.getVodStreamUrl(vod.streamId, vod.containerExtension)
                        startActivity(Intent(this@TvHomeActivity, com.iptvapp.ui.player.PlayerActivity::class.java).apply {
                            putExtra("stream_url", url)
                            putExtra("stream_title", vod.name)
                            putExtra("stream_id", vod.streamId)
                            putExtra("is_vod", true)
                            putExtra("resume_ms", vod.watchedMs)
                        })
                    } catch (_: Exception) {
                        Toast.makeText(this@TvHomeActivity, "Couldn't load this title", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onVodLongClick = ::openMovieTile,
            providerLabel = { vod -> moviesFsOtherProviders[vod.streamId]?.serverNickname },
            // Feature A: Auto-Generated VOD Trailers — focus-preview wiring. Reuses the SAME
            // stream-URL builder onVodClick above uses (HomeViewModel.getVodStreamUrl ->
            // XtreamRepository.getVodStreamUrl -> XtreamUrlBuilder.vodStreamUrl), never a separate
            // URL construction. Returns null (skip preview, static poster stays) when the Settings
            // toggle is off or Feature C's warn-only budget check says the monthly cap is at/over
            // 80% — BandwidthBudgetManager.isNearOrOverBudget is checked for real here, not stubbed.
            vodPreviewUrlProvider = { vod ->
                val other = moviesFsOtherProviders[vod.streamId]
                try {
                    // Cinematic shows the title's picture above the posters instead; trailers are on its page.
                    if (cinematic) null
                    else if (other != null) viewModel.getMergedVodPreviewUrl(other) else viewModel.getVodPreviewUrl(vod)
                } catch (_: Exception) { null }
            }
        )

        seriesAdapter = SeriesAdapter(
            onSeriesClick = { series ->
                startActivity(Intent(this, SeriesDetailActivity::class.java).apply {
                    putExtra("series_id", series.seriesId)
                    putExtra("series_name", series.name)
                    putExtra("series_cover", series.cover)
                    putExtra("series_genre", series.genre)
                    putExtra("series_rating", series.rating)
                    putExtra("series_plot", series.plot)
                })
            }
        )

        // Full-screen Series browse grid (see showSeriesFullScreen) — unlike seriesAdapter above,
        // a series has no direct "play" the way a movie does (season/episode selection always
        // comes first), so both a short click AND long-press here open the same detail screen —
        // there's no separate destination to distinguish between, unlike Movies' click-plays/
        // long-press-opens-detail split.
        tvSeriesPosterAdapter = TvSeriesPosterAdapter(
            onSeriesClick = { series ->
                startActivity(Intent(this, SeriesDetailActivity::class.java).apply {
                    putExtra("series_id", series.seriesId)
                    putExtra("series_name", series.name)
                    putExtra("series_cover", series.cover)
                    putExtra("series_genre", series.genre)
                    putExtra("series_rating", series.rating)
                    putExtra("series_plot", series.plot)
                })
            },
            onSeriesLongClick = { series ->
                startActivity(Intent(this, SeriesDetailActivity::class.java).apply {
                    putExtra("series_id", series.seriesId)
                    putExtra("series_name", series.name)
                    putExtra("series_cover", series.cover)
                    putExtra("series_genre", series.genre)
                    putExtra("series_rating", series.rating)
                    putExtra("series_plot", series.plot)
                })
            }
        )

        epgGuideAdapter = TvEpgGuideAdapter(
            onChannelClick = { row ->
                val primaryChannel = row.channel
                if (primaryChannel != null) {
                    lifecycleScope.launch {
                        playInMiniPlayer(primaryChannel)
                        viewModel.markChannelWatched(primaryChannel.streamId)
                        viewModel.setCurrentlyPlaying(primaryChannel.streamId)
                    }
                } else {
                    row.mergedChannel?.let { playMergedChannel(it) }
                }
                scheduleTvAutoCollapse()
            },
            onChannelLongClick = { row -> showTvReminderDialogForRow(row) }
        )
        binding.btnGuideRefresh.setOnClickListener {
            Toast.makeText(this, "Refreshing guide…", Toast.LENGTH_SHORT).show()
            viewModel.loadGuide(forceRefresh = true)
        }

        binding.tvRvCategories.layoutManager = LinearLayoutManager(this)
        binding.tvRvCategories.adapter = categoryAdapter
        com.iptvapp.util.RackAccent.now(prefs).start.let { color ->
            GroupHeadingDecoration.attach(binding.tvRvCategories, color)
            GroupHeadingDecoration.attach(binding.tvRvContent, color)
        }
        setContentAdapter(channelAdapter, isGrid = false)
        binding.tvRvEpgGuide.layoutManager = LinearLayoutManager(this)
        binding.tvRvEpgGuide.adapter = epgGuideAdapter

        // Five columns at Standard; Customize Home's Card Density & Size changes them (applyCardDensity).
        binding.tvRvMoviesFsGrid.layoutManager = GridLayoutManager(this, gridSpanNow())
        binding.tvRvMoviesFsGrid.adapter = tvVodPosterAdapter

        binding.tvRvSeriesFsGrid.layoutManager = GridLayoutManager(this, gridSpanNow())
        applyGridPosterHeight()
        binding.tvRvSeriesFsGrid.adapter = tvSeriesPosterAdapter

        binding.tvRvWhatsOnNow.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.tvRvWhatsOnNow.adapter = tvWhatsOnNowAdapter
    }

    // tvRvContent is shared across every TV section (Live, Providers channels/movies/series,
    // Categories, Favorites) — every section swaps in its own adapter here. A grid layout was
    // tried for Favorites and rejected (too small/cramped either way tiles were sized, and the
    // user just wanted a list with genre chips like the phone has) — plain LinearLayoutManager
    // for every section, no per-section branching needed.
    private fun setContentAdapter(adapter: RecyclerView.Adapter<*>, isGrid: Boolean = false) {
        binding.tvRvContent.layoutManager = LinearLayoutManager(this)
        binding.tvRvContent.adapter = adapter
    }

    // ── Left panel drill-down ────────────────────────────────────────────────

    // Measured once from the sidebar's own button labels — the left panel used to be a
    // fixed 280dp regardless of how short "GUIDE" or "LIVE" actually are, wasting width the
    // drilled-in category/channel/guide lists could use instead.
    private var sidebarContentWidthPx: Int = 0

    private fun computeSidebarContentWidth(): Int {
        if (sidebarContentWidthPx > 0) return sidebarContentWidthPx
        val buttons = listOf(
            binding.btnTvHome, binding.btnTvFavorites, binding.btnTvLive, binding.btnTvCategories, binding.btnTvMovies,
            binding.btnTvSeries, binding.btnTvGuide, binding.btnTvSports, binding.btnTvMovieChannels, binding.btnTvSearch, binding.btnTvConcierge, binding.btnTvVoice, binding.btnTvRecordings, binding.btnTvSettings
        )
        val density = resources.displayMetrics.density
        val paint = android.graphics.Paint().apply {
            textSize = 13f * resources.displayMetrics.scaledDensity
        }
        val maxWidth = buttons.maxOf { btn ->
            paint.measureText(btn.text.toString()) + btn.paddingStart + btn.paddingEnd
        }
        sidebarContentWidthPx = (maxWidth + 16 * density).toInt().coerceIn((160 * density).toInt(), (280 * density).toInt())
        return sidebarContentWidthPx
    }

    // Narrow (content-fit) while the sidebar itself is showing; wider once drilled into a
    // category/channel/guide list so that list gets the freed-up space instead of staying
    // pinned to the sidebar's own narrow width.
    private fun resizeLeftPanel(expanded: Boolean) {
        val params = binding.tvLeftPanel.layoutParams
        params.width = if (expanded) ((if (cinematic) CINE_LIST_DP else 420) * resources.displayMetrics.density).toInt() else computeSidebarContentWidth()
        binding.tvLeftPanel.layoutParams = params
        // Cinematic has the bar instead of the sidebar: this side only shows with a list in it.
        if (cinematic) binding.tvLeftPanel.visibility = if (expanded) View.VISIBLE else View.GONE
    }

    private val tvAutoCollapseHandler = Handler(Looper.getMainLooper())
    private val tvAutoCollapseRunnable = Runnable { showSidebar() }

    // Mirrors the phone's landscape behavior: after picking a channel to play, the
    // list/category panel auto-collapses back to the sidebar a few seconds later, handing
    // the full right side back to the mini player instead of leaving the list parked open.
    private fun scheduleTvAutoCollapse() {
        tvAutoCollapseHandler.removeCallbacks(tvAutoCollapseRunnable)
        // Cinematic has no sidebar to go back to: a section stays until Back.
        if (cineLands()) return
        tvAutoCollapseHandler.postDelayed(tvAutoCollapseRunnable, 10_000L)
    }

    private fun cancelTvAutoCollapse() {
        tvAutoCollapseHandler.removeCallbacks(tvAutoCollapseRunnable)
    }

    // Screensaver-style idle expand: 1 minute with no D-pad input while at rest on the sidebar
    // (navState == SIDEBAR — never fires mid-browse in a category/channel/guide list, only
    // resetIdleExpandTimer's own gate below cares about that) hides the sidebar entirely and
    // lets the mini player's column fill the whole screen, no controls/footer, just video —
    // explicitly asked for as a "less TV chrome sitting on screen while just watching" mode. Any
    // D-pad press (see dispatchKeyEvent) restores the sidebar and re-arms this same timer.
    private val idleExpandHandler = Handler(Looper.getMainLooper())
    private val idleExpandRunnable = Runnable { expandMiniPlayerFullScreen() }
    private var miniPlayerExpanded = false

    private fun resetIdleExpandTimer() {
        idleExpandHandler.removeCallbacks(idleExpandRunnable)
        if (miniPlayerExpanded) {
            collapseMiniPlayerFromFullScreen()
        }
        // Home with the player off has no picture to expand into.
        if (navState == NavState.SIDEBAR && !miniHiddenOnHome()) {
            idleExpandHandler.postDelayed(idleExpandRunnable, 60_000L)
        }
    }

    private fun expandMiniPlayerFullScreen() {
        if (navState != NavState.SIDEBAR || miniHiddenOnHome()) return
        miniPlayerExpanded = true
        binding.tvLeftPanel.visibility = View.GONE
        binding.tvMiniPlayerFooter.visibility = View.GONE
        binding.tvEpgProgress.visibility = View.GONE
        // tvWhatsOnNowContainer now lives in the right-hand column (above the mini player, not
        // inside tvLeftPanel), so it no longer gets hidden for free by the tvLeftPanel.GONE above
        // — needs its own explicit hide/restore here, same as the other chrome on this screen.
        binding.tvWhatsOnNowContainer.visibility = View.GONE
        binding.tvRvHome.visibility = View.GONE
        cineBar?.visible = false
        cineSections?.expand(true)
        // tvMiniPlayerContainer's tv_mini_player_focus drawable only ever draws while it's the
        // D-pad-focused view — normally correct (it's the same accent-color ring every other
        // focusable element on this screen uses), but with the sidebar/footer gone there's
        // nothing else on screen to show it's focused relative to, so the ring just reads as an
        // unwanted border around the whole fullscreen video. clearFocus() alone doesn't actually
        // work here: with android:focusable="true" still set and nothing else focusable on
        // screen, the framework just re-grants focus back to this same view as the fallback
        // focused descendant, so the ring never actually goes away — confirmed still showing
        // after that fix on real hardware. Actually disabling focusability (not just nudging
        // focus off it) is what prevents that fallback re-grant.
        binding.tvMiniPlayerContainer.isFocusable = false
        binding.tvMiniPlayerContainer.clearFocus()
    }

    private fun collapseMiniPlayerFromFullScreen() {
        miniPlayerExpanded = false
        cineBar?.visible = true
        cineSections?.expand(false)
        if (!cinematic) binding.tvLeftPanel.visibility = View.VISIBLE
        binding.tvMiniPlayerFooter.visibility = View.VISIBLE
        // Mirrors the same has-entries gate viewModel.whatsOnNow's own collector applies (no
        // longer Favorites-only — the strip now shows on every section whenever the sidebar is
        // showing, per updated request).
        if (tvWhatsOnNowAdapter.itemCount > 0 && !homeShowing && !cinematic) {
            binding.tvWhatsOnNowContainer.visibility = View.VISIBLE
        }
        if (homeShowing && !cinematic) binding.tvRvHome.visibility = View.VISIBLE
        resetMiniPreviewToNowPlaying()
        // Restore normal D-pad navigation now that the sidebar/footer are back — re-enable
        // focusability (see expandMiniPlayerFullScreen's kdoc for why it was turned off) before
        // requesting focus, or requestFocus() below would silently no-op.
        binding.tvMiniPlayerContainer.isFocusable = true
        binding.tvMiniPlayerContainer.requestFocus()
    }

    companion object {
        /** The Movies and Series grid posters' height at Standard (item_tv_vod_poster, item_tv_series_poster). */
        private const val GRID_POSTER_HEIGHT_DP = 280f
        /** Set by the phone remote's Home from another screen, so this one comes back to its sidebar. */
        const val EXTRA_REMOTE_HOME = "remote_home"
        /** Set by the phone remote's Guide from another screen, so this one opens the guide. */
        const val EXTRA_REMOTE_GUIDE = "remote_guide"
        /** More's own entries on Cinematic's bar; the rest are sidebar entries (TvSidebar). */
        private const val CINE_PROFILE = "profile"
        private const val CINE_SETTINGS = "settings"
        /** The list beside the picture in Cinematic, its side margin included. */
        private const val CINE_LIST_DP = 440
    }

    /** The phone remote's Guide (and the TV remote's): the guide grid, as the sidebar's Guide opens it. */
    fun remoteGuide() {
        if (binding.tvMoviesFullScreen.visibility == View.VISIBLE) hideMoviesFullScreen()
        if (binding.tvSeriesFullScreen.visibility == View.VISIBLE) hideSeriesFullScreen()
        binding.btnTvGuide.performClick()
    }

    /** The phone remote's Home: closes Movies or Series browsing if open, then shows Home. */
    fun remoteHome() {
        if (binding.tvMoviesFullScreen.visibility == View.VISIBLE) hideMoviesFullScreen()
        if (binding.tvSeriesFullScreen.visibility == View.VISIBLE) hideSeriesFullScreen()
        showHome()
    }

    // ── Smart Home ──────────────────────────────────────────────────────────
    // Home isn't a Section: it's this screen with no section open — the sidebar, the live
    // channel, and the rows (tvRvHome) under it. Picking any section hides it (selectSection).

    @javax.inject.Inject lateinit var smartHome: com.iptvapp.data.home.SmartHome
    @javax.inject.Inject lateinit var homeRepository: com.iptvapp.data.repository.XtreamRepository
    @javax.inject.Inject lateinit var profileSwitcher: com.iptvapp.data.profile.ProfileSwitcher
    @javax.inject.Inject lateinit var smartChannels: com.iptvapp.data.smart.SmartChannelStore
    private var homeShowing = false
    // Customize Home → Home Mini Player Display. Read before the first showHome (setupHome), so a
    // cold start in Off never shows or plays the picture first.
    private var homeMiniMode = com.iptvapp.data.home.TvHomeMiniMode.HERO
    // Set while Home's Off mode keeps the mini player stopped (or only loaded): it starts again
    // when the picture comes back (syncMiniPlayback).
    private var miniHeldForHome = false
    private var homeRefreshJob: kotlinx.coroutines.Job? = null

    /** Home is showing with its mini player turned off: no picture, and nothing plays behind it. */
    private fun miniHiddenOnHome() = homeShowing && shownMiniMode() == com.iptvapp.data.home.TvHomeMiniMode.OFF

    /** Cinematic's Home never has a player on it; Classic's is what Customize Home says. */
    private fun shownMiniMode() = if (cinematic) com.iptvapp.data.home.TvHomeMiniMode.OFF else homeMiniMode

    // ── Cinematic ───────────────────────────────────────────────────────────
    // Personalize MKTV → Interface. Cinematic puts its own Home (CineHome) over this screen and
    // fills it from the same rows; Classic never makes one, and works as it always did.
    // As this screen was built: a switch rebuilds it when it comes back (AccessibilityEngine).
    private val cinematic by lazy { com.iptvapp.util.AccessibilityContextWrapper.isCinematic(this) }
    private var cineHome: com.iptvapp.ui.cinematic.CineHome? = null
    private var cineBar: com.iptvapp.ui.cinematic.CineBar? = null
    private var cineSections: com.iptvapp.ui.cinematic.CineSections? = null
    private var cineMovies: com.iptvapp.ui.cinematic.CineBrowse? = null
    private var cineSeries: com.iptvapp.ui.cinematic.CineBrowse? = null

    private fun cineMovieAt(position: Int): com.iptvapp.ui.cinematic.CineBrowse.Title? =
        tvVodPosterAdapter.currentList.getOrNull(position)?.let { v ->
            // Another provider's tile has an id of its own (negative): only its name is known here.
            val rating = v.rating?.takeIf { it.isNotBlank() && it != "0" }?.let { "★ $it" }.orEmpty()
            com.iptvapp.ui.cinematic.CineBrowse.Title("m${v.streamId}", v.name, rating, null,
                com.iptvapp.data.search.SearchHit.Movie(v.takeIf { it.streamId >= 0 }, null, null))
        }

    private fun cineSeriesAt(position: Int): com.iptvapp.ui.cinematic.CineBrowse.Title? =
        tvSeriesPosterAdapter.currentList.getOrNull(position)?.let { s ->
            val rating = s.rating?.takeIf { it.isNotBlank() && it != "0" }?.let { "★ $it" }.orEmpty()
            com.iptvapp.ui.cinematic.CineBrowse.Title("s${s.seriesId}", s.name, rating, s.plot,
                com.iptvapp.data.search.SearchHit.Series(s, null, null))
        }

    /** Leaving a section lands on Cinematic's Home (there is no sidebar to land on), unless Home's tab is hidden. */
    private fun cineLands() = cinematic && homeTabShown

    private fun setupCinematic() {
        if (!cinematic) return
        cineBar = com.iptvapp.ui.cinematic.CineBar(binding.cineBar, ::openCinePlace, ::showCineMore).also { it.clock(binding.tvClock.text); it.visible = true }
        cineSections = com.iptvapp.ui.cinematic.CineSections(binding)
        val asked: suspend (com.iptvapp.ui.cinematic.CineBrowse.Title) -> com.iptvapp.ui.cinematic.CineArt.Details? = { title ->
            try { com.iptvapp.ui.cinematic.CineArt.details(homeRepository, title.hit) } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                null
            }
        }
        cineMovies = com.iptvapp.ui.cinematic.CineBrowse(binding.tvMoviesFullScreen, binding.tvEtMoviesFsSearch.parent as View, binding.tvGenreChipScrollFs,
            binding.tvRvMoviesFsGrid, lifecycleScope, ::cineMovieAt, asked)
        cineSeries = com.iptvapp.ui.cinematic.CineBrowse(binding.tvSeriesFullScreen, binding.tvEtSeriesFsSearch.parent as View, binding.tvGenreChipScrollFsSeries,
            binding.tvRvSeriesFsGrid, lifecycleScope, ::cineSeriesAt, asked)
        // Asked for by name, a button in a hidden sidebar would still take the remote.
        binding.tvSidebar.descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        (binding.tvGlobalSyncProgressContainer.layoutParams as FrameLayout.LayoutParams).topMargin = resources.getDimensionPixelSize(com.iptvapp.R.dimen.cine_bar_height)
        // Typed channel numbers show on Home too, where the picture they were on isn't.
        binding.tvChannelNumberEntry.let { number ->
            (number.parent as android.view.ViewGroup).removeView(number)
            binding.root.addView(number, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.TOP or android.view.Gravity.END).apply { setMargins(0, (76 * resources.displayMetrics.density).toInt(), (48 * resources.displayMetrics.density).toInt(), 0) })
        }
        cineHome = com.iptvapp.ui.cinematic.CineHome(binding.cineHome, cineBar!!, cineHost)
        styleCinematic(com.iptvapp.util.RackAccent.now(prefs))
        applyCineNav()
        // Profile avatar and Settings (hidden for Kids) are at the end of the bar's More.
        lifecycleScope.launch { prefs.kidsSafeMode.collect { applyCineNav() } }
        lifecycleScope.launch { com.iptvapp.data.profile.ProfileStore.profiles(prefs).collect { applyCineNav() } }
    }

    private fun styleCinematic(rack: com.iptvapp.util.RackAccent.Accent) {
        if (!cinematic) return
        val style = com.iptvapp.ui.cinematic.CineStyle(this, prefs.baseThemeNow(), rack)
        cineBar?.style(style)
        cineSections?.style(style)
        cineMovies?.style(style)
        cineSeries?.style(style)
        cineHome?.style(style, cardDensity)
    }

    private fun openCinePlace(id: String) {
        when (id) {
            CINE_PROFILE -> binding.btnTvProfile.performClick()
            CINE_SETTINGS -> binding.btnTvSettings.performClick()
            else -> {
                // Another section from Movies or Series, which lie over the rest.
                binding.tvMoviesFullScreen.visibility = View.GONE
                binding.tvSeriesFullScreen.visibility = View.GONE
                binding.tvMainContent.visibility = View.VISIBLE
                sidebarButtonsById[id]?.performClick()
            }
        }
    }

    private var sectionFocusJob: kotlinx.coroutines.Job? = null

    /**
     * The remote goes into a section picked on the bar as soon as its list has something in it.
     * Classic's own focusing starts from its sidebar; here that isn't on screen. Any key stops the wait.
     */
    private fun focusSectionSoon() {
        sectionFocusJob?.cancel()
        sectionFocusJob = lifecycleScope.launch {
            repeat(40) {
                delay(100)
                if (homeShowing) return@launch
                // Already in there (Classic's own focusing got to it first). The picture and the
                // panels' back buttons only have it because what had it was put away.
                val now = currentFocus
                if (now != null && cineBar?.hasFocus == false && now !== binding.tvMiniPlayerContainer &&
                    now !== binding.tvBtnChanBack && now !== binding.tvBtnCatBack) return@launch
                val list = openSectionList() ?: return@launch
                if (list.childCount > 0) { focusOpenSection(); return@launch }
            }
        }
    }

    private fun showCineMore(items: List<com.iptvapp.ui.cinematic.CineHomeModel.NavItem>) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setItems(items.map { it.label }.toTypedArray()) { _, i -> openCinePlace(items[i].id) }
            .show()
    }

    /** The bar while a section is open: Down goes into it, Back to Home (or out of MKTV, with Home hidden). */
    private fun handleCineBarKey(event: KeyEvent): Boolean? {
        val bar = cineBar ?: return null
        if (homeShowing || !bar.hasFocus) return null
        val down = event.action == KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> return true
            KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) focusOpenSection(); return true }
            KeyEvent.KEYCODE_DPAD_LEFT -> return if (bar.atEnd(right = false)) true else super.dispatchKeyEvent(event)
            KeyEvent.KEYCODE_DPAD_RIGHT -> return if (bar.atEnd(right = true)) true else super.dispatchKeyEvent(event)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> return super.dispatchKeyEvent(event)
            KeyEvent.KEYCODE_BACK -> {
                if (down) when {
                    com.iptvapp.data.easy.EasyMode.isOn(this) -> finish()
                    binding.tvMoviesFullScreen.visibility == View.VISIBLE -> hideMoviesFullScreen()
                    binding.tvSeriesFullScreen.visibility == View.VISIBLE -> hideSeriesFullScreen()
                    cineLands() -> showHome()
                    else -> backOutOfApp()
                }
                return true
            }
        }
        return null
    }

    private fun openSectionList(): androidx.recyclerview.widget.RecyclerView? = when {
        binding.tvMoviesFullScreen.visibility == View.VISIBLE -> binding.tvRvMoviesFsGrid
        binding.tvSeriesFullScreen.visibility == View.VISIBLE -> binding.tvRvSeriesFsGrid
        binding.tvChanPanel.visibility == View.VISIBLE -> binding.tvRvContent
        binding.tvCatPanel.visibility == View.VISIBLE -> binding.tvRvCategories
        binding.tvGuidePanel.visibility == View.VISIBLE -> binding.tvRvEpgGuide
        else -> null
    }

    private fun focusOpenSection() {
        // Home hidden and nothing open: the section that was.
        val list = openSectionList() ?: run { activeSidebarButton().performClick(); return }
        // The row that was left, else the first one showing, else what is above the list.
        if (list.childCount == 0 || list.getChildAt(0)?.requestFocus() != true) {
            currentFocus?.focusSearch(View.FOCUS_DOWN)?.requestFocus(View.FOCUS_DOWN)
        }
    }

    // ── The guide over a section: the channel keeps playing in a corner of it (GuidePreview) ──

    private var guideOver = false
    private var miniKeptPlaying = false

    override val previewChannel: Pair<Int, Int>
        get() = currentMiniServerIndex to if (currentMiniServerIndex == -1) currentMiniStreamId else currentMiniMergedStreamId

    override fun placePreview(bounds: android.graphics.Rect?) {
        if (bounds != null && binding.root.width == 0) {
            binding.root.post { com.iptvapp.ui.guide.GuidePreview.reapply(this) }
            return
        }
        val at = IntArray(2)
        binding.root.getLocationOnScreen(at)
        val starting = bounds != null && !previewPlaced
        previewPlaced = bounds != null
        // The remote's place here is kept for when the guide closes. The bar is only made clear, so
        // it keeps its focus; the picture can't take the focus of a list that is put away.
        if (starting) previewFocus = currentFocus
        binding.tvMiniPlayerContainer.isFocusable = bounds == null && !miniPlayerExpanded
        binding.cineBar.root.alpha = if (bounds == null) 1f else 0f
        binding.tvLeftPanel.visibility = if (bounds != null || navState == NavState.SIDEBAR) View.GONE else View.VISIBLE
        cineSections?.preview(bounds?.let { android.graphics.Rect(it).apply { offset(-at[0], -at[1]) } })
        if (bounds == null) {
            previewFocus?.takeIf { it.isShown && !it.isFocused }?.requestFocus()
            previewFocus = null
        }
    }

    private var previewPlaced = false
    private var previewFocus: View? = null

    private fun openGuide() {
        guideOver = cinematic && !homeShowing && currentMiniUrl.isNotEmpty() && !currentMiniIsVod && miniPlayer?.playbackState.let { it != null && it != Player.STATE_IDLE } &&
            binding.tvMoviesFullScreen.visibility != View.VISIBLE && binding.tvSeriesFullScreen.visibility != View.VISIBLE
        if (guideOver) com.iptvapp.ui.guide.GuidePreview.start(this)
        guideLauncher.launch(Intent(this, if (guideOver) com.iptvapp.ui.guide.EpgTimelineOverActivity::class.java else com.iptvapp.ui.guide.EpgTimelineActivity::class.java))
    }

    private fun endGuideOver() {
        if (!guideOver) return
        guideOver = false
        com.iptvapp.ui.guide.GuidePreview.end(this)
    }

    /** The bar across the top: what the sidebar shows, in Cinematic's order, with the rest under More. */
    private fun applyCineNav() {
        val bar = cineBar ?: return
        val shown = TvSidebarLayout.shown(binding.tvSidebarButtons)
        val ids = sidebarButtonsById.entries.filter { it.value in shown }.sortedBy { shown.indexOf(it.value) }.map { it.key }
        val extra = ArrayList<com.iptvapp.ui.cinematic.CineHomeModel.NavItem>()
        // As the sidebar decides them, but from the settings: its own buttons may not be told yet.
        val household = com.iptvapp.data.profile.ProfileStore.profilesNow(prefs).size
        if (com.iptvapp.data.profile.ProfileStore.showsWhoIsWatching(household)) extra += com.iptvapp.ui.cinematic.CineHomeModel.NavItem(CINE_PROFILE, getString(com.iptvapp.R.string.cine_profiles))
        if (!prefs.kidsSafeModeNow()) extra += com.iptvapp.ui.cinematic.CineHomeModel.NavItem(CINE_SETTINGS, getString(com.iptvapp.R.string.cine_settings))
        bar.places(ids, extra)
    }

    private val cineHost = object : com.iptvapp.ui.cinematic.CineRows.Host {
        private var resumeJob: kotlinx.coroutines.Job? = null

        override fun resume(card: com.iptvapp.data.home.HomeCard) {
            if (resumeJob?.isActive == true) return
            resumeJob = lifecycleScope.launch {
                val intent = try {
                    kotlinx.coroutines.withTimeoutOrNull(15_000L) { com.iptvapp.ui.cinematic.ResumeLaunch.intent(this@TvHomeActivity, homeRepository, card) }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    null
                }
                cineHome?.resumeReady()
                // Left Home or MKTV while the provider was answering: nothing opens over what they went to.
                if (!homeShowing || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                // Its own page can say what is wrong, and start it from there.
                if (intent != null) startActivity(intent) else homeHitUi.open(card.hit)
            }
        }

        override fun open(card: com.iptvapp.data.home.HomeCard) { homeHitUi.open(card.hit) }

        override fun cardMenu(row: com.iptvapp.data.home.HomeRow, card: com.iptvapp.data.home.HomeCard) {
            TopFavoritesMenu.showForCard(this@TvHomeActivity, prefs, tv = true, row, card) { if (homeShowing) refreshHome() }
        }

        override fun guide() { binding.btnTvGuide.performClick() }

        override fun customize() { HomeCustomizeActivity.open(this@TvHomeActivity, tv = true) }

        override fun backdrop(card: com.iptvapp.data.home.HomeCard, ready: (String) -> Unit) {
            lifecycleScope.launch {
                try {
                    com.iptvapp.ui.cinematic.CineArt.backdrop(homeRepository, card.hit)?.let(ready)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
            }
        }
    }

    /**
     * Loads [url] into the mini player and plays it, or, while Home hides the player, only loads
     * it (no decoder, no provider connection) until the picture comes back.
     */
    /** [atMs]: where a movie goes on from. */
    private fun startMini(url: String, atMs: Long = 0L, play: Boolean = true) {
        val player = miniPlayer ?: return
        cineSections?.playing(true)
        fun load() = MediaItem.fromUri(url).let { if (atMs > 0L) player.setMediaItem(it, atMs) else player.setMediaItem(it) }
        if (miniHiddenOnHome() || fullScreenStartPending) {
            player.stop()
            load()
            // A Full-Screen Live TV start opens it in the player instead (finishFullScreenStart).
            if (miniHiddenOnHome()) miniHeldForHome = true
            return
        }
        load()
        player.prepare()
        player.playWhenReady = play
    }

    /** After trouble: a movie carries on where it was, a channel from its live edge. */
    private fun reopenMini() {
        val player = miniPlayer ?: return
        if (currentMiniIsVod && player.mediaItemCount > 0 && !miniHiddenOnHome() && !fullScreenStartPending) player.prepare()
        else startMini(currentMiniUrl)
    }

    /** Plays what the mini player holds again: a stopped live channel from its live edge, a video where it was. */
    private fun resumeMini() {
        val player = miniPlayer ?: return
        if (currentMiniUrl.isEmpty() || miniHiddenOnHome()) return
        if (player.playbackState == Player.STATE_IDLE) {
            if (!currentMiniIsVod || player.mediaItemCount == 0) player.setMediaItem(MediaItem.fromUri(currentMiniUrl))
            player.prepare()
        }
        player.play()
    }

    /** Stops the mini player while Home hides it; starts it again once the picture is back. */
    private fun syncMiniPlayback() {
        if (miniHiddenOnHome()) {
            miniPlayer?.let { if (it.playbackState != Player.STATE_IDLE) it.stop() }
            miniHeldForHome = true
            return
        }
        if (!miniHeldForHome) return
        miniHeldForHome = false
        // Not in front: onResume restarts it. Posted, so a section opened from Home lays out
        // first: Movies and Series keep it paused, and their Back plays it (resumeMini).
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        binding.root.post {
            if (binding.tvMoviesFullScreen.visibility != View.VISIBLE && binding.tvSeriesFullScreen.visibility != View.VISIBLE) resumeMini()
        }
    }

    /** Sizes the player and the rows for [homeMiniMode] (TvHomeMiniLayout), and keeps focus and the idle timer off a hidden player. */
    private fun applyHomeMiniMode() {
        if (miniHiddenOnHome() && miniPlayerExpanded) collapseMiniPlayerFromFullScreen()
        val playerHadFocus = binding.tvMiniPlayerContainer.isFocused
        com.iptvapp.ui.home.TvHomeMiniLayout.apply(
            shownMiniMode(), homeShowing, binding.tvMiniPlayerSection, binding.tvRvHome,
            resources.getDimensionPixelSize(SmartHomeAdapter.tvRowSlotRes(cardDensity)),
            player = binding.tvMiniPlayerContainer, expanded = miniPlayerExpanded,
        )
        // Hero's rows fill the slot (set by the rows' layout listener); the others size themselves.
        if (::homeAdapter.isInitialized && !com.iptvapp.ui.home.TvHomeMiniLayout.rowsFillSlot(homeMiniMode)) homeAdapter.rowHeightPx = 0
        if (miniHiddenOnHome()) {
            idleExpandHandler.removeCallbacks(idleExpandRunnable)
            // The hidden picture lost focus (it can't take it now): HOME has it instead.
            if ((playerHadFocus || currentFocus == null) && !cinematic) binding.btnTvHome.requestFocus()
        }
    }

    /**
     * A channel picked while Home hides the mini player: it was only loaded there, so it opens full
     * screen instead. [loaded] says the mini player holds the picked channel (not an older one).
     */
    private suspend fun openHiddenMiniFullScreen(loaded: () -> Boolean = { true }) {
        miniPlayJob?.join()
        if (miniHiddenOnHome() && currentMiniUrl.isNotEmpty() && loaded()) binding.tvMiniPlayerContainer.performClick()
    }
    /** Customize Home's Card Density & Size, read once at start (the snapshot is loaded by then), then followed. */
    private var cardDensitySeen: com.iptvapp.data.home.CardDensity? = null
    private var cardDensity: com.iptvapp.data.home.CardDensity
        get() = cardDensitySeen ?: prefs.cardDensityNow().also { cardDensitySeen = it }
        set(value) { cardDensitySeen = value }

    /** Applies [cardDensity]: Home's cards, the Hero row slot under the player, and the full-screen grids. */
    private fun applyCardDensity() {
        if (::homeAdapter.isInitialized) homeAdapter.density = cardDensity
        val span = gridSpanNow()
        (binding.tvRvMoviesFsGrid.layoutManager as? GridLayoutManager)?.let { if (it.spanCount != span) it.spanCount = span }
        (binding.tvRvSeriesFsGrid.layoutManager as? GridLayoutManager)?.let { if (it.spanCount != span) it.spanCount = span }
        applyGridPosterHeight()
        applyHomeMiniMode()
        if (cineHome != null) styleCinematic(com.iptvapp.util.RackAccent.now(prefs))
    }

    /** Cinematic's posters are smaller: the title they belong to is shown large above them. */
    private fun gridSpanNow() = cardDensity.gridSpan() + if (cinematic) 2 else 0

    /** Grid posters keep their shape: as the columns narrow or widen, their height follows. */
    private fun applyGridPosterHeight() {
        if (cinematic) {
            val d = resources.displayMetrics
            // The grid's side padding, then each tile's own margin and padding (item_tv_*_poster).
            val cell = (d.widthPixels - 80 * d.density) / gridSpanNow() - 20 * d.density
            val tall = (cell * 1.5f).toInt()
            if (::tvVodPosterAdapter.isInitialized) tvVodPosterAdapter.posterHeightPx = tall
            if (::tvSeriesPosterAdapter.isInitialized) tvSeriesPosterAdapter.posterHeightPx = tall
            return
        }
        val px = (GRID_POSTER_HEIGHT_DP * cardDensity.scaleMultiplier * resources.displayMetrics.density).toInt()
        if (::tvVodPosterAdapter.isInitialized) tvVodPosterAdapter.posterHeightPx = px
        if (::tvSeriesPosterAdapter.isInitialized) tvSeriesPosterAdapter.posterHeightPx = px
    }

    private lateinit var homeAdapter: SmartHomeAdapter
    private val homeHitUi by lazy {
        com.iptvapp.ui.search.SearchHitUi(this, homeRepository,
            playChannel = { channel, merged ->
                if (channel != null) {
                    lifecycleScope.launch {
                        playInMiniPlayer(channel)
                        viewModel.markChannelWatched(channel.streamId)
                        viewModel.setCurrentlyPlaying(channel.streamId)
                        openHiddenMiniFullScreen()
                    }
                } else if (merged != null) {
                    playMergedChannel(merged)
                    lifecycleScope.launch {
                        // A merged channel that failed to load leaves the older one in the player.
                        openHiddenMiniFullScreen { currentMiniServerIndex == merged.serverIndex && currentMiniMergedStreamId == merged.streamId }
                    }
                }
            },
            playReplay = { replay ->
                if (replay.serverIndex == -1) {
                    openPlayer(
                        replay.url, replay.title, replay.streamId,
                        catchupStartSec = replay.startSec,
                        catchupDurationMin = replay.durationMin,
                        catchupChannelName = replay.channelName
                    )
                } else {
                    openPlayer(
                        replay.url, replay.title, -1,
                        serverIndex = replay.serverIndex, mergedStreamId = replay.streamId,
                        catchupStartSec = replay.startSec,
                        catchupDurationMin = replay.durationMin,
                        catchupChannelName = replay.channelName
                    )
                }
            })
    }

    private fun setupHome() {
        homeAdapter = SmartHomeAdapter(onClick = { card -> homeHitUi.open(card.hit) }, cardScale = SmartHomeAdapter.TV_CARD_SCALE, posterScale = SmartHomeAdapter.TV_POSTER_SCALE, hidePosterText = true, initialDensity = cardDensity, onLongClick = { row, card ->
            TopFavoritesMenu.showForCard(this, prefs, tv = true, row, card) { if (homeShowing) refreshHome() }
        }, onCustomize = {
            refocusCustomize = true
            HomeCustomizeActivity.open(this, tv = true)
        })
        val rv = binding.tvRvHome
        // One row at a time: the row above and below are laid out too (off screen), so Up / Down
        // can focus them straight away and the list slides to them.
        rv.layoutManager = object : androidx.recyclerview.widget.LinearLayoutManager(this) {
            override fun calculateExtraLayoutSpace(state: androidx.recyclerview.widget.RecyclerView.State, extra: IntArray) {
                extra[0] = rv.height
                extra[1] = rv.height
            }
        }
        rv.adapter = homeAdapter
        rv.itemAnimator = null
        // Hero: each row fills the slot exactly (activity_tv_home's tv_home_row_slot). Compact and
        // Off show several rows, each its own height.
        rv.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val slot = bottom - top - rv.paddingTop - rv.paddingBottom
            if (slot <= 0) return@addOnLayoutChangeListener
            rv.post {
                val wanted = if (com.iptvapp.ui.home.TvHomeMiniLayout.rowsFillSlot(homeMiniMode)) slot else 0
                if (homeAdapter.rowHeightPx != wanted) homeAdapter.rowHeightPx = wanted
            }
        }
        // Card Density & Size: the cards, the row slot and the Movies and Series grids follow a change.
        lifecycleScope.launch {
            prefs.cardDensity.collect { density ->
                if (density == cardDensity) return@collect
                cardDensity = density
                applyCardDensity()
            }
        }
        // The saved mode now (the snapshot is loaded at app start), then any change Customize Home makes.
        homeMiniMode = com.iptvapp.data.home.TvHomeMiniMode.of(prefs.tvHomeMiniPlayerModeNow())
        setupCinematic()
        lifecycleScope.launch {
            prefs.tvHomeMiniPlayerMode.collect { key ->
                val mode = com.iptvapp.data.home.TvHomeMiniMode.of(key)
                if (mode == homeMiniMode) return@collect
                homeMiniMode = mode
                applyHomeMiniMode()
                syncMiniPlayback()
            }
        }
        // Whichever row takes focus slides to the top of the slot, whole.
        rv.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            if (now == null || !homeShowing || rv.visibility != View.VISIBLE) return@addOnGlobalFocusChangeListener
            val row = rv.findContainingItemView(now) ?: return@addOnGlobalFocusChangeListener
            val position = rv.getChildAdapterPosition(row)
            if (position != androidx.recyclerview.widget.RecyclerView.NO_POSITION) snapHomeRow(position)
        }
        binding.btnTvHome.setOnClickListener { showHome() }
    }

    /** Slides row [position] to the top of the single-row slot, unless it is already there. */
    private fun snapHomeRow(position: Int) {
        val rv = binding.tvRvHome
        val lm = rv.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager ?: return
        val view = lm.findViewByPosition(position)
        if (view != null && lm.getDecoratedTop(view) == rv.paddingTop) return
        val scroller = object : androidx.recyclerview.widget.LinearSmoothScroller(this) {
            override fun getVerticalSnapPreference() = SNAP_TO_START
        }
        scroller.targetPosition = position
        lm.startSmoothScroll(scroller)
    }

    /** The row showing in the slot now (0 when there is none). */
    private fun shownHomeRow(): Int {
        val lm = binding.tvRvHome.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager ?: return 0
        val whole = lm.findFirstCompletelyVisibleItemPosition()
        if (whole != androidx.recyclerview.widget.RecyclerView.NO_POSITION) return whole
        return lm.findFirstVisibleItemPosition().coerceAtLeast(0)
    }

    /**
     * Focuses row [position]: the card nearest [nearX] (screen x) so Up / Down keep their place
     * across rows, else an empty row's hint, else Customize Home. False when it isn't laid out.
     */
    private fun focusHomeRow(position: Int, nearX: Int? = null): Boolean {
        val rowView = binding.tvRvHome.findViewHolderForAdapterPosition(position)?.itemView ?: return false
        val cards = rowView.findViewById<androidx.recyclerview.widget.RecyclerView>(com.iptvapp.R.id.rvHomeRowCards)
        if (cards != null && cards.visibility == View.VISIBLE && cards.childCount > 0) {
            val children = (0 until cards.childCount).map { cards.getChildAt(it) }
            val pick = if (nearX == null) {
                children.minByOrNull { cards.getChildAdapterPosition(it).let { p -> if (p < 0) Int.MAX_VALUE else p } }
            } else {
                val loc = IntArray(2)
                children.minByOrNull { child ->
                    child.getLocationOnScreen(loc)
                    kotlin.math.abs(loc[0] + child.width / 2 - nearX)
                }
            }
            if (pick?.requestFocus() == true) return true
        }
        rowView.findViewById<View>(com.iptvapp.R.id.tvHomeRowEmpty)?.takeIf { it.visibility == View.VISIBLE }
            ?.let { if (it.requestFocus()) return true }
        return rowView.findViewById<View>(com.iptvapp.R.id.btnHomeCustomize)?.requestFocus() == true
    }

    /** Up / Down in the rows: one row at a time; Up from the first goes to the live channel. */
    private fun moveHomeRow(down: Boolean): Boolean {
        val rv = binding.tvRvHome
        val focused = currentFocus ?: return false
        val rowView = rv.findContainingItemView(focused) ?: return false
        val from = rv.getChildAdapterPosition(rowView)
        if (from == androidx.recyclerview.widget.RecyclerView.NO_POSITION) return false
        val to = if (down) from + 1 else from - 1
        if (to < 0) {
            // With the player off there is nothing above the first row: stay on it.
            if (!miniHiddenOnHome()) binding.tvMiniPlayerContainer.requestFocus()
            return true
        }
        // Past the last row (Customize Home): stay put.
        if (to >= homeAdapter.itemCount) return true
        val loc = IntArray(2)
        focused.getLocationOnScreen(loc)
        val centerX = loc[0] + focused.width / 2
        if (focusHomeRow(to, centerX)) return true
        // Not laid out yet: bring it into the slot, then focus it.
        (rv.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager)?.scrollToPositionWithOffset(to, 0)
        rv.post { if (homeShowing && !focusHomeRow(to, centerX)) focused.requestFocus() }
        return true
    }

    // Customize Home → HOME TAB. Hidden, Home is out of the sidebar and Favorites stands in for it.
    private var homeTabShown = true

    /**
     * Shows or hides the sidebar's Home (and lays the rest of the sidebar out again); hiding it
     * while Home is up moves to Favorites, or the first section still in the sidebar.
     */
    private fun applyHomeTab(show: Boolean) {
        homeTabShown = show
        applySidebar()
        if (!show && homeShowing) {
            refocusCustomize = false
            openStandIn(binding.btnTvFavorites)
        }
    }

    // ── Customize Sidebar ───────────────────────────────────────────────────
    // The order and hidden entries saved by Customize Sidebar. Home's Shown/Hidden is homeTabShown.
    private var sidebarItems: List<com.iptvapp.data.home.TvSidebar.SidebarItem> = com.iptvapp.data.home.TvSidebar.default()
    // Settings → Display switches, which hide an entry whatever Customize Sidebar says.
    private var sidebarMoviesOn = true
    private var sidebarSeriesOn = true
    private var sidebarProvidersOn = true

    private val sidebarButtonsById: Map<String, View> get() {
        return mapOf(
            SidebarEntry.HOME.id to binding.btnTvHome,
            SidebarEntry.FAVORITES.id to binding.btnTvFavorites,
            SidebarEntry.PROVIDERS.id to binding.btnTvProviders,
            SidebarEntry.LIVE.id to binding.btnTvLive,
            SidebarEntry.CATEGORIES.id to binding.btnTvCategories,
            SidebarEntry.MOVIES.id to binding.btnTvMovies,
            SidebarEntry.SERIES.id to binding.btnTvSeries,
            SidebarEntry.GUIDE.id to binding.btnTvGuide,
            SidebarEntry.SPORTS.id to binding.btnTvSports,
            SidebarEntry.MOVIE_CHANNELS.id to binding.btnTvMovieChannels,
            SidebarEntry.SEARCH.id to binding.btnTvSearch,
            SidebarEntry.CONCIERGE.id to binding.btnTvConcierge,
            SidebarEntry.VOICE.id to binding.btnTvVoice,
            SidebarEntry.RECORDINGS.id to binding.btnTvRecordings,
        )
    }

    /** Puts the sidebar in the saved order, showing only entries that are shown and available. */
    private fun applySidebar() {
        TvSidebarLayout.apply(
            binding.tvSidebarButtons,
            sidebarButtonsById,
            com.iptvapp.data.home.TvSidebar.withHome(sidebarItems, homeTabShown),
        ) { id ->
            when (id) {
                SidebarEntry.MOVIES.id -> sidebarMoviesOn
                SidebarEntry.SERIES.id -> sidebarSeriesOn
                SidebarEntry.PROVIDERS.id -> sidebarProvidersOn
                // Made from Movies and Series: gone when both of those are switched off.
                SidebarEntry.MOVIE_CHANNELS.id -> sidebarMoviesOn || sidebarSeriesOn
                else -> true
            }
        }
        applyCineNav()
    }

    /**
     * [preferred] while it is in the sidebar; else the first section (Favorites, Live, Categories,
     * Providers, Movies or Series) the sidebar still shows, in its order; else Home. With none, [preferred]:
     * its screen still opens, and Back focuses the nearest shown entry.
     */
    private fun standInButton(preferred: View): View {
        if (preferred.visibility == View.VISIBLE) return preferred
        // Not Guide: it opens the guide grid on top rather than a section here.
        val sections = sectionButtons.toSet() - binding.btnTvGuide
        return TvSidebarLayout.shown(binding.tvSidebarButtons).firstOrNull { it in sections }
            // No section left but Home: Home (its click is showHome, which only comes here with Home hidden).
            ?: binding.btnTvHome.takeIf { homeTabShown && it.visibility == View.VISIBLE }
            ?: preferred
    }

    /**
     * Back from Customize Sidebar with the open section's entry hidden: open the first section
     * still in the sidebar instead, as switching Movies off in Settings does. With only the
     * sidebar showing, nothing opens; focus has already moved to the nearest entry.
     */
    private fun leaveHiddenSection() {
        if (homeShowing) return
        val active = activeSidebarButton()
        if (active.visibility == View.VISIBLE) return
        val sectionOpen = navState != NavState.SIDEBAR ||
            binding.tvMoviesFullScreen.visibility == View.VISIBLE ||
            binding.tvSeriesFullScreen.visibility == View.VISIBLE
        if (!sectionOpen) return
        openStandIn(active)
    }

    /**
     * Opens [standInButton]'s pick. When even that is hidden (only Guide and the like are left in
     * the sidebar) nothing hidden is opened: the bare sidebar shows, focused on its nearest entry.
     */
    private fun openStandIn(preferred: View) {
        val pick = standInButton(preferred)
        // Movies and Series are overlays: close one first, or it stays over the section picked here.
        val closedOverlay = when {
            binding.tvMoviesFullScreen.visibility == View.VISIBLE -> { hideMoviesFullScreen(); true }
            binding.tvSeriesFullScreen.visibility == View.VISIBLE -> { hideSeriesFullScreen(); true }
            else -> false
        }
        if (pick.visibility == View.VISIBLE) { pick.performClick(); return }
        hideHome()
        if (!closedOverlay) showBareSidebar()
    }

    /** Focuses [button], or the nearest shown sidebar entry when Customize Sidebar hid it. */
    private fun focusSidebarButton(button: View) {
        if (cinematic) { cineBar?.focus(); return }
        val target = TvSidebarLayout.nearestShown(binding.tvSidebarButtons, button) ?: binding.btnTvSettings
        target.requestFocus()
    }

    /**
     * Opens [start] (Customize Home → START ON) on a cold launch, in place of Home. The Guide and
     * the full-screen channel open over Home (or Favorites), which is where Back lands.
     */
    private fun openStartScreen(start: com.iptvapp.data.home.HomeLayout.StartScreen) {
        when (start) {
            com.iptvapp.data.home.HomeLayout.StartScreen.HOME -> showHome()
            // A start whose entry Customize Sidebar hid opens the first section still shown.
            com.iptvapp.data.home.HomeLayout.StartScreen.FAVORITES -> openStandIn(binding.btnTvFavorites)
            com.iptvapp.data.home.HomeLayout.StartScreen.LIVE -> openStandIn(binding.btnTvLive)
            com.iptvapp.data.home.HomeLayout.StartScreen.MOVIES -> openStandIn(binding.btnTvMovies)
            com.iptvapp.data.home.HomeLayout.StartScreen.SERIES -> openStandIn(binding.btnTvSeries)
            com.iptvapp.data.home.HomeLayout.StartScreen.GUIDE -> {
                showHome()
                // Guide hidden in Customize Sidebar: Home (or what stands in for it) is the start.
                if (binding.btnTvGuide.visibility == View.VISIBLE) binding.btnTvGuide.performClick()
            }
            com.iptvapp.data.home.HomeLayout.StartScreen.FULLSCREEN_LIVE -> {
                showHome()
                // The cold-boot resume finds the last channel; finishFullScreenStart opens it.
                // Until then the screen stays blank, so Home doesn't flash up first.
                fullScreenStartPending = true
                binding.root.alpha = 0f
                binding.root.postDelayed(endStartCoverRunnable, 8_000L)
            }
        }
    }

    // Set from a Full-Screen Live TV start until the last channel opens in the player (or there is none).
    private var fullScreenStartPending = false
    private val endStartCoverRunnable = Runnable { endStartCover() }

    /** Shows the screen again after a Full-Screen Live TV start (or its 8 s safety limit). */
    private fun endStartCover() {
        binding.root.removeCallbacks(endStartCoverRunnable)
        binding.root.alpha = 1f
    }

    /**
     * After the cold-boot resume, a Full-Screen Live TV start opens what it tuned in the full
     * player; with nothing ever played, Live TV opens instead.
     */
    private suspend fun finishFullScreenStart() {
        if (!fullScreenStartPending) return
        miniPlayJob?.join()
        fullScreenStartPending = false
        // MKTV crashed last time: stay on this screen rather than risk the same crash again on
        // every start (CrashGuard). The next normal start opens full screen as usual.
        if (com.iptvapp.util.CrashGuard.safeStart(this)) {
            endStartCover()
            Toast.makeText(this, "MKTV closed unexpectedly last time, so it opened here instead of full screen.", Toast.LENGTH_LONG).show()
            return
        }
        if (currentMiniUrl.isNotEmpty()) {
            // The cover lifts in onStop, once the player is over this screen.
            binding.tvMiniPlayerContainer.performClick()
        } else {
            endStartCover()
            openStandIn(binding.btnTvLive)
        }
    }

    private fun showHome() {
        // Home's tab is hidden: Favorites (or the first section still in the sidebar) stands in for it.
        if (!homeTabShown) {
            openStandIn(binding.btnTvFavorites)
            return
        }
        showBareSidebar()
        homeShowing = true
        applyHomeMiniMode()
        syncMiniPlayback()
        if (cinematic) {
            // Nothing under Cinematic's Home is drawn or can take the remote.
            binding.tvRvHome.visibility = View.GONE
            binding.tvWhatsOnNowContainer.visibility = View.GONE
            binding.tvMainContent.descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
            binding.tvMainContent.visibility = View.INVISIBLE
            cineBar?.current(com.iptvapp.ui.cinematic.CineBar.HOME)
            cineHome?.show()
            refreshHome()
            return
        }
        closeCineHome()
        binding.tvRvHome.visibility = if (miniPlayerExpanded) View.GONE else View.VISIBLE
        // On Now is a row here; the strip above the player would repeat it.
        binding.tvWhatsOnNowContainer.visibility = View.GONE
        paintSectionLabel(binding.btnTvHome, true)
        binding.btnTvHome.isSelected = true
        binding.btnTvHome.requestFocus()
        refreshHome()
    }

    private fun hideHome() {
        if (!homeShowing) return
        homeShowing = false
        closeCineHome()
        homeRefreshJob?.cancel()
        binding.tvRvHome.visibility = View.GONE
        // The section opened in Home's place has the player back (and plays it again).
        applyHomeMiniMode()
        syncMiniPlayback()
        if (tvWhatsOnNowAdapter.itemCount > 0 && !miniPlayerExpanded && !cinematic) binding.tvWhatsOnNowContainer.visibility = View.VISIBLE
        paintSectionLabel(binding.btnTvHome, false)
        binding.btnTvHome.isSelected = false
    }

    /** Takes Cinematic's Home away and gives the screen under it back. */
    private fun closeCineHome() {
        val cine = cineHome?.takeIf { it.showing } ?: return
        cine.hide()
        cineBar?.solid(0f)
        binding.tvMainContent.descendantFocusability = android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS
        binding.tvMainContent.visibility = View.VISIBLE
    }

    /** Cinematic has its own list; Classic's stays empty then, so no picture is loaded for it. */
    private fun submitHomeRows(rows: List<com.iptvapp.data.home.HomeRow>) {
        if (rows.isNotEmpty()) com.iptvapp.util.OpenTimes.homeShown(this)
        if (cinematic) cineHome?.submit(rows)
        else homeAdapter.submitList(rows) { if (refocusCustomize) restoreCustomizeFocus() }
    }

    /** Fills the rows now, then again every minute while Home shows (On Now moves on). */
    private fun refreshHome() {
        homeRefreshJob?.cancel()
        homeRefreshJob = lifecycleScope.launch {
            while (homeShowing) {
                // Same bounded guide top-up as the phone. Stored rows show on this pass; a
                // fetch that was missing lands on the next minute.
                try {
                    val (primary, others) = smartHome.guideChannels()
                    viewModel.loadEpgForChannels(primary)
                    viewModel.loadEpgForMergedChannels(others)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
                val layout = try { smartHome.layout(tv = true) } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    com.iptvapp.data.home.HomeLayout.default()
                }
                val rows = try { smartHome.rows(layout = layout) } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    emptyList()
                }
                submitHomeRows(rows)
                // New Episodes asks providers: it joins the rows when it has an answer.
                val fresh = try { smartHome.newEpisodes(layout = layout) } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    null
                }
                // A later list supersedes the first one's commit callback, so it restores focus too.
                if (fresh != null) submitHomeRows(smartHome.withRow(rows, fresh))
                delay(60_000L)
            }
        }
    }

    /** Set when Customize Home opens: the rows rebuilt on return replace the focused button. */
    private var refocusCustomize = false

    /**
     * Back from Customize Home: focus its button again (the last row), else the first row, else
     * the HOME item, so the remote is never left with nothing focused.
     */
    private fun restoreCustomizeFocus() {
        refocusCustomize = false
        val rv = binding.tvRvHome
        val last = homeAdapter.itemCount - 1
        if (last < 0 || rv.visibility != View.VISIBLE) { binding.btnTvHome.requestFocus(); return }
        rv.scrollToPosition(last)
        rv.post {
            val button = rv.findViewHolderForAdapterPosition(last)?.itemView
                ?.findViewById<View>(com.iptvapp.R.id.btnHomeCustomize)
            if (button?.requestFocus() != true && !focusHomeRows()) binding.btnTvHome.requestFocus()
        }
    }

    /**
     * The first card of the first row, from the sidebar; or, for a row kept while empty, its hint;
     * or Customize Home when every row is hidden. False when there is nothing yet.
     */
    private fun focusHomeRows(): Boolean {
        // The row in the slot now (rows above and below are laid out off screen too).
        if (homeAdapter.itemCount == 0) return false
        return focusHomeRow(shownHomeRow())
    }

    /**
     * D-pad on Home. In the rows, default focus search moves between cards and rows (the
     * sidebar's own Up/Down handling would otherwise take over), Left from a row's first card or
     * Back returns to the sidebar. From the sidebar, Right goes into the rows.
     * Returns true when the key was handled.
     */
    private fun handleHomeKey(event: KeyEvent): Boolean? {
        if (!homeShowing || miniPlayerExpanded) return null
        if (cinematic) {
            val cine = cineHome ?: return null
            if (event.keyCode == KeyEvent.KEYCODE_BACK && com.iptvapp.data.easy.EasyMode.isOn(this)) {
                // Easy Mode (Continue Watching opens this screen): back to the Easy home.
                if (event.action == KeyEvent.ACTION_DOWN) finish()
                return true
            }
            return when (cine.key(event)) {
                true -> true
                false -> super.dispatchKeyEvent(event)
                // Numbers, Menu, Guide, and Back out of MKTV work as they do on Classic's Home.
                null -> null
            }
        }
        val inRows = binding.tvRvHome.hasFocus()
        if (inRows) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                resetIdleExpandTimer()
                when (event.keyCode) {
                    KeyEvent.KEYCODE_BACK -> {
                        // Easy Mode (Continue Watching opens these rows): back to the Easy home.
                        if (com.iptvapp.data.easy.EasyMode.isOn(this)) finish() else binding.btnTvHome.requestFocus()
                        return true
                    }
                    // One row at a time through the slot; Up from the first row: the live channel.
                    KeyEvent.KEYCODE_DPAD_UP -> if (moveHomeRow(down = false)) return true
                    KeyEvent.KEYCODE_DPAD_DOWN -> if (moveHomeRow(down = true)) return true
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        val focused = currentFocus
                        val cards = focused?.parent as? androidx.recyclerview.widget.RecyclerView
                        // The first card, an empty row's hint, or Customize Home: back to the sidebar.
                        val edge = focused?.id == com.iptvapp.R.id.tvHomeRowEmpty || focused?.id == com.iptvapp.R.id.btnHomeCustomize
                        if (edge || (cards != null && cards.getChildAdapterPosition(focused) == 0)) {
                            binding.btnTvHome.requestFocus()
                            return true
                        }
                    }
                }
            } else if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                return true
            }
            // Only D-pad and the confirm key stay here. The sidebar's own Up/Down would
            // otherwise steal them. Channel numbers, Guide, and Menu fall through so they
            // still work while a card has focus.
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                    return super.dispatchKeyEvent(event)
            }
            return null
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
            binding.tvSidebar.hasFocus() && navState == NavState.SIDEBAR
        ) {
            if (focusHomeRows()) return true
            // No rows yet and no player to land on: Right stays on the sidebar.
            if (miniHiddenOnHome()) return true
        }
        // Down from the live channel: the rows under it (the player's own Down goes to the sidebar).
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN &&
            currentFocus === binding.tvMiniPlayerContainer
        ) {
            if (focusHomeRows()) return true
        }
        return null
    }

    /** The phone remote's Full screen: the video fills the TV, with the sidebar and footer hidden. */
    fun remoteFullscreen() {
        if (binding.tvMoviesFullScreen.visibility == View.VISIBLE) hideMoviesFullScreen()
        if (binding.tvSeriesFullScreen.visibility == View.VISIBLE) hideSeriesFullScreen()
        if (navState != NavState.SIDEBAR) showSidebar()
        // Home with the player off: the channel it holds opens in the full player instead.
        if (miniHiddenOnHome()) {
            if (currentMiniUrl.isNotEmpty()) binding.tvMiniPlayerContainer.performClick()
            return
        }
        expandMiniPlayerFullScreen()
    }

    private fun showSidebar() {
        if (cineLands() && !homeShowing) { showHome(); return }
        cancelTvAutoCollapse()
        navState = NavState.SIDEBAR
        navHasCategoryStep = false
        resizeLeftPanel(expanded = false)
        binding.tvSidebar.visibility = View.VISIBLE
        binding.tvCatPanel.visibility = View.GONE
        binding.tvChanPanel.visibility = View.GONE
        binding.tvGuidePanel.visibility = View.GONE
        // What's On Now is no longer hidden here — per updated request, it should keep showing
        // through the 10s sidebar auto-collapse (this function), only disappearing once the mini
        // player goes fullscreen on idle (see observeViewModel's whatsOnNow collector, gated on
        // miniPlayerExpanded now instead of navState/currentSection).
        // Home has no section open: its own button. A section Customize Sidebar hid: the nearest entry.
        focusSidebarButton(if (homeShowing) binding.btnTvHome else activeSidebarButton())
        resetMiniPreviewToNowPlaying()
        resetIdleExpandTimer()
    }

    // Genuinely idle sidebar — no section highlighted, no content panel shown, just the nav list
    // and the mini player. Deliberately does NOT touch currentSection (every other codepath here
    // assumes it always names a real, currently-loaded section) — this is a purely visual "at
    // rest" state that only ever gets left by the user picking a real section, at which point
    // the normal selectSection(...) click handlers take over exactly as they always have. Used
    // by hideMoviesFullScreen/hideSeriesFullScreen: Back from Movies/Series lands here instead of
    // auto-selecting whichever section was active before, so the app doesn't presume what the
    // user wants next.
    private fun showBareSidebar() {
        cancelTvAutoCollapse()
        navState = NavState.SIDEBAR
        navHasCategoryStep = false
        resizeLeftPanel(expanded = false)
        binding.tvSidebar.visibility = View.VISIBLE
        binding.tvCatPanel.visibility = View.GONE
        binding.tvChanPanel.visibility = View.GONE
        binding.tvGuidePanel.visibility = View.GONE
        sectionButtons.forEach { paintSectionLabel(it, false); it.isSelected = false }
        focusSidebarButton(binding.btnTvFavorites)
        resetMiniPreviewToNowPlaying()
        resetIdleExpandTimer()
    }

    /** Undoes the scroll-preview text left behind by channelAdapter.onChannelFocused, so the
     * mini-player's name/EPG match what's actually playing once the user leaves the channel list. */
    private fun resetMiniPreviewToNowPlaying() {
        if (currentMiniStreamId == -1) return
        binding.tvTvChannelName.text = currentMiniTitle
        val epgText = viewModel.channelEpgText.value[currentMiniStreamId]
        binding.tvTvEpg.text = epgText ?: ""
        val progress = viewModel.channelEpgProgress.value[currentMiniStreamId] ?: 0
        if (progress > 0) {
            binding.tvEpgProgress.progress = progress
            binding.tvEpgProgress.visibility = View.VISIBLE
        } else {
            binding.tvEpgProgress.visibility = View.GONE
        }
    }

    private fun showCategoryPanel(title: String) {
        // Arm (not just cancel) the auto-collapse here too — previously it only got scheduled
        // once a channel was actually picked, so just browsing categories/channels without
        // ever selecting one left the panel open indefinitely instead of returning to the
        // sidebar after the same 10s of inactivity.
        scheduleTvAutoCollapse()
        navState = NavState.CATEGORIES
        navHasCategoryStep = true
        resizeLeftPanel(expanded = true)
        binding.tvSidebar.visibility = View.GONE
        binding.tvCatPanel.visibility = View.VISIBLE
        binding.tvChanPanel.visibility = View.GONE
        binding.tvGuidePanel.visibility = View.GONE
        binding.tvCatTitle.text = title
        // tvProvidersModeRow lives inside this shared panel (every section's server/category
        // picker routes through showCategoryPanel) — it was only ever set VISIBLE once, in
        // showMergedChannelsPanel(), and never set back to GONE for any other section, so once
        // Providers had been opened even once, the row stayed visible on every other sidebar tab
        // too (Live, Categories, Movies, Series, Favorites all share this same panel).
        binding.tvProvidersModeRow.visibility = if (currentSection == Section.PROVIDERS) View.VISIBLE else View.GONE
        focusAdapterPositionRetrying(binding.tvRvCategories, 0)
        resetMiniPreviewToNowPlaying()
    }

    private fun showChannelPanel(title: String) {
        scheduleTvAutoCollapse()
        navState = NavState.CHANNELS
        resizeLeftPanel(expanded = true)
        binding.tvSidebar.visibility = View.GONE
        binding.tvCatPanel.visibility = View.GONE
        binding.tvChanPanel.visibility = View.VISIBLE
        binding.tvGuidePanel.visibility = View.GONE
        binding.tvChanTitle.text = title
        pendingContentFocus = true
        // Movies' channel-list title is the picked CATEGORY's name (e.g. "Action"), not
        // "MOVIES" — currentSection is the only reliable signal for which content type is
        // actually showing, same reasoning the search-dispatch when(currentSection) block uses.
        binding.tvBtnChanSort.visibility =
            if (title == "LIVE" || currentSection == Section.MOVIES || currentSection == Section.SERIES) View.VISIBLE else View.GONE
        when {
            title == "LIVE" -> updateTvSortButtonLabel()
            currentSection == Section.MOVIES || currentSection == Section.SERIES -> binding.tvBtnChanSort.text = "⇅ Sort"
        }
        binding.tvBtnChanRefresh.visibility = if (title == "PROVIDERS") View.VISIBLE else View.GONE
        // The list just picked from is put away, and one that already has these channels in it
        // says nothing new for the focusing above to act on.
        if (cinematic) focusSectionSoon()
    }

    private fun updateTvSortButtonLabel() {
        binding.tvBtnChanSort.text = when (viewModel.channelSort.value) {
            HomeViewModel.ChannelSort.DEFAULT -> "⇅ Default"
            HomeViewModel.ChannelSort.NAME_AZ -> "⇅ A-Z"
            HomeViewModel.ChannelSort.MOST_WATCHED -> "⇅ Popular"
            HomeViewModel.ChannelSort.RECENTLY_WATCHED -> "⇅ Recent"
            HomeViewModel.ChannelSort.MOST_RELIABLE -> "⇅ Reliable"
        }
    }

    // Phone's Movies/Series tabs have a dedicated sort button (HomeActivity.showVodSortDialog/
    // showSeriesSortDialog) with no TV equivalent — tvBtnChanSort only ever drove Live's
    // cycleSort(). Reusing the same two dialogs here (they're plain AlertDialogs over
    // viewModel state, portable as-is) rather than duplicating the option lists.
    private fun showTvVodSortDialog() {
        val options = listOf(
            HomeViewModel.VodSort.DEFAULT to "Default",
            HomeViewModel.VodSort.RATING_DESC to "Rating (High to Low)",
            HomeViewModel.VodSort.YEAR_NEWEST to "Year (Newest First)",
            HomeViewModel.VodSort.YEAR_OLDEST to "Year (Oldest First)",
            HomeViewModel.VodSort.RECENTLY_ADDED to "Recently Added"
        )
        val labels = options.map { it.second }.toTypedArray()
        val current = options.indexOfFirst { it.first == viewModel.vodSort.value }.coerceAtLeast(0)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Sort Movies")
            .setSingleChoiceItems(labels, current) { dialog, which ->
                viewModel.setVodSort(options[which].first)
                // setVodSort only updates the StateFlow — nothing observes it reactively on TV
                // (unlike phone, which re-collects viewModel.vod), so the currently-visible grid
                // needs an explicit re-submit or the picked sort has no visible effect.
                submitFilteredMoviesFs(viewModel.vod.value)
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showTvSeriesSortDialog() {
        val options = listOf(
            HomeViewModel.SeriesSort.DEFAULT to "Default",
            HomeViewModel.SeriesSort.RATING_DESC to "Rating (High to Low)",
            HomeViewModel.SeriesSort.YEAR_NEWEST to "Year (Newest First)",
            HomeViewModel.SeriesSort.YEAR_OLDEST to "Year (Oldest First)",
            HomeViewModel.SeriesSort.RECENTLY_ADDED to "Recently Added"
        )
        val labels = options.map { it.second }.toTypedArray()
        val current = options.indexOfFirst { it.first == viewModel.seriesSort.value }.coerceAtLeast(0)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Sort Series")
            .setSingleChoiceItems(labels, current) { dialog, which ->
                viewModel.setSeriesSort(options[which].first)
                // Same reasoning as showTvVodSortDialog — nothing observes seriesSort
                // reactively on TV, so an explicit re-submit is needed for the pick to show.
                submitFilteredSeriesFs(viewModel.series.value)
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // The EPG guide used to live permanently under the mini player, always reachable via
    // D-pad Right from the channel list; it's its own sidebar section now instead, shown
    // full-panel the same way the category/channel panels are.
    private fun showGuidePanel() {
        scheduleTvAutoCollapse()
        navState = NavState.CHANNELS
        navHasCategoryStep = false
        resizeLeftPanel(expanded = true)
        binding.tvSidebar.visibility = View.GONE
        binding.tvCatPanel.visibility = View.GONE
        binding.tvChanPanel.visibility = View.GONE
        binding.tvGuidePanel.visibility = View.VISIBLE
        focusAdapterPositionRetrying(binding.tvRvEpgGuide, 0)
        resetMiniPreviewToNowPlaying()
    }

    private fun moveSidebarFocus(up: Boolean) {
        if (cinematic) { cineBar?.focus(); return }
        // The sidebar's shown entries as they are laid out now (Customize Sidebar's order), then
        // Settings, pinned under them. Up from the top and Down from Settings stay put.
        // The profile avatar sits above them all (Up from the first entry reaches it).
        val entries = TvSidebarLayout.shown(binding.tvSidebarButtons)
        val buttons = listOf(binding.btnTvProfile).filter { it.visibility == View.VISIBLE } + entries +
            listOf(binding.btnTvSettings).filter { it.visibility == View.VISIBLE }
        val idx = buttons.indexOfFirst { it == currentFocus }
        if (idx < 0) { (entries.firstOrNull() ?: buttons.firstOrNull())?.requestFocus(); return }
        // The avatar takes focus only when Up reaches it (it isn't focusable otherwise, so the
        // sidebar still opens on its first entry); it stops being focusable once focus leaves.
        val next = buttons.getOrNull(if (up) idx - 1 else idx + 1)
        if (next === binding.btnTvProfile) {
            binding.btnTvProfile.isFocusable = true
            binding.btnTvProfile.requestFocus()
            return
        }
        buttons.getOrNull(if (up) idx - 1 else idx + 1)?.requestFocus()
    }


    // ── Sidebar navigation ───────────────────────────────────────────────────

    private val sectionButtons get() = listOf(
        binding.btnTvFavorites,
        binding.btnTvProviders,
        binding.btnTvLive,
        binding.btnTvCategories,
        binding.btnTvMovies,
        binding.btnTvSeries,
        binding.btnTvGuide
    )

    private fun setupSidebar() {
        binding.btnTvLive.setOnClickListener { selectSection(Section.LIVE) }
        binding.btnTvCategories.setOnClickListener { selectSection(Section.CATEGORIES) }
        binding.btnTvMovies.setOnClickListener { selectSection(Section.MOVIES) }
        binding.btnTvSeries.setOnClickListener { selectSection(Section.SERIES) }
        binding.btnTvFavorites.setOnClickListener { selectSection(Section.FAVORITES) }
        // v6.92: opens the guide grid (EpgTimelineActivity) on top without changing the home section, so
        // the panel, search target and observers are exactly as they were when you come back.
        binding.btnTvGuide.setOnClickListener {
            openGuide()
        }
        // Sports Now hands back the same result as the guide grid, so guideLauncher tunes the pick.
        binding.btnTvSports.setOnClickListener {
            guideLauncher.launch(Intent(this, com.iptvapp.ui.guide.SportsActivity::class.java))
        }
        // Movie Channels plays its pick itself, so it opens like any other screen.
        binding.btnTvMovieChannels.setOnClickListener {
            startActivity(com.iptvapp.ui.moviechannels.MovieChannelsActivity.openIntent(this))
        }
        // Search also hands a channel or replay back like the guide grid does.
        binding.btnTvSearch.setOnClickListener {
            guideLauncher.launch(Intent(this, com.iptvapp.ui.search.SearchActivity::class.java))
        }
        // The Concierge hands a channel or replay back like Search.
        binding.btnTvConcierge.setOnClickListener {
            guideLauncher.launch(com.iptvapp.ui.concierge.ConciergeActivity.intent(this))
        }
        binding.btnTvVoice.setOnClickListener { startVoiceTune() }
        binding.btnTvProviders.setOnClickListener { selectSection(Section.PROVIDERS) }
        // Phone reaches these via a dedicated What's On button's click/long-click — TV has no
        // such button (Guide is a sidebar entry, not a tab), so both live behind one long-press
        // here instead, picked via a chooser rather than trying to split them across gestures.
        binding.btnTvGuide.setOnLongClickListener {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setItems(arrayOf("What's On Now", "Up Next — Favorites")) { _, which ->
                    if (which == 0) showTvWhatsOnNow() else showTvUpNextTicker()
                }
                .show()
            true
        }
        binding.btnTvSeries.setOnLongClickListener { showTvContinueSeriesTicker(); true }
        binding.tvBtnChanRefresh.setOnClickListener { refreshCurrentProvidersMode() }
        // Same refresh, reachable right in the mode row (server-picker level) — tvBtnChanRefresh
        // above only ever appears after drilling into a category's leaf list, which for Movies/
        // Series (and, it turns out, Channels too — a pre-existing gap) never actually showed
        // since its visibility check only matched the literal title "PROVIDERS", not the real
        // category name passed to showChannelPanel. This one is always reachable instead.
        binding.tvBtnProvidersModeRefresh.setOnClickListener { refreshCurrentProvidersMode() }
        // Providers' own Channels/Movies/Series mode row — see ProvidersMode kdoc. Switching
        // always resets to that mode's top level (server picker), same as phone.
        binding.tvBtnProvidersModeChannels.setOnClickListener {
            providersMode = ProvidersMode.CHANNELS
            setProvidersModeButtonHighlight()
            viewModel.resetMergedSelection()
            setContentAdapter(categoryAdapter, isGrid = false)
            categoryAdapter.submitList(mergedServersToSynthetic(viewModel.mergedServers.value))
            showCategoryPanel("PROVIDERS")
        }
        binding.tvBtnProvidersModeMovies.setOnClickListener {
            providersMode = ProvidersMode.MOVIES
            setProvidersModeButtonHighlight()
            viewModel.startObservingMergedVodServers()
            showMergedVodPanel()
        }
        binding.tvBtnProvidersModeSeries.setOnClickListener {
            providersMode = ProvidersMode.SERIES
            setProvidersModeButtonHighlight()
            viewModel.startObservingMergedSeriesServers()
            showMergedSeriesPanel()
        }
        binding.btnTvRecordings.setOnClickListener {
            startActivity(Intent(this, TvRecordingActivity::class.java))
        }
        binding.btnTvSettings.setOnClickListener {
            startActivity(Intent(this, com.iptvapp.ui.settings.SettingsActivity::class.java))
        }
        // Viewing profiles: the avatar at the top opens "Who's watching?"; Kids has no Settings.
        binding.btnTvProfile.setOnClickListener { com.iptvapp.ui.profile.ProfileUi.showSwitcher(this, prefs, profileSwitcher) }
        binding.btnTvProfile.setOnFocusChangeListener { v, focused -> if (!focused) v.isFocusable = false }
        lifecycleScope.launch {
            com.iptvapp.data.profile.ProfileStore.active(prefs).collect { com.iptvapp.ui.profile.ProfileUi.bindAvatar(binding.btnTvProfile, it) }
        }
        // Only a household with a second profile (added in Settings) sees the avatar.
        lifecycleScope.launch {
            com.iptvapp.data.profile.ProfileStore.profiles(prefs).collect {
                binding.btnTvProfile.visibility =
                    if (com.iptvapp.data.profile.ProfileStore.showsWhoIsWatching(it.size)) View.VISIBLE else View.GONE
            }
        }
        lifecycleScope.launch {
            prefs.kidsSafeMode.collect { kids -> binding.btnTvSettings.visibility = if (kids) View.GONE else View.VISIBLE }
        }
        binding.tvBtnCatBack.setOnClickListener { showSidebar() }
        binding.tvBtnChanBack.setOnClickListener {
            if (navHasCategoryStep) showCategoryPanel(binding.tvCatTitle.text.toString())
            else showSidebar()
        }
        binding.tvBtnGuideBack.setOnClickListener { showSidebar() }
        binding.tvBtnChanSort.setOnClickListener {
            when (currentSection) {
                Section.MOVIES -> showTvVodSortDialog()
                Section.SERIES -> showTvSeriesSortDialog()
                else -> {
                    viewModel.cycleSort()
                    updateTvSortButtonLabel()
                }
            }
        }
    }

    // Appends a count to a sidebar button's label (e.g. "FAVORITES · 12") so the sidebar is
    // scannable without opening each section — omitted entirely at 0 rather than showing "· 0",
    // since an empty section reads more clearly from a bare label than a zero count.
    private fun updateSidebarLabel(button: Button, baseLabel: String, count: Int) {
        val newText = if (count > 0) "$baseLabel ($count)" else baseLabel
        if (button.text == newText) return
        button.text = newText
        // computeSidebarContentWidth() measures button labels once and caches the result — a
        // count arriving after that first measurement (favorites/categories load shortly after
        // the sidebar itself) would otherwise leave the panel too narrow for the longer label.
        sidebarContentWidthPx = 0
        if (navState == NavState.SIDEBAR) resizeLeftPanel(expanded = false)
    }

    // Distinct from updateSidebarLabel's neutral "(count)" — a down provider is a warning, not
    // just information, so it gets a "⚠" prefix and a red tint instead of the section's normal
    // accent color, and clears back to the plain label + accent color once every provider is up
    // again (see HomeViewModel.providersDownCount's kdoc for what "0" means here). Stored so
    // selectSection()/applyAccent() — which otherwise unconditionally recolor every sidebar
    // button, including this one — can re-run this instead of stomping the warning color with
    // their own plain grey/accent when the active section or accent theme changes.
    private var lastProvidersDownCount: Int = 0

    private fun updateProvidersHealthBadge(downCount: Int) {
        lastProvidersDownCount = downCount
        val button = binding.btnTvProviders
        val newText = if (downCount > 0) "⚠ PROVIDERS ($downCount)" else "PROVIDERS"
        if (button.text != newText) {
            button.text = newText
            sidebarContentWidthPx = 0
            if (navState == NavState.SIDEBAR) resizeLeftPanel(expanded = false)
        }
        if (downCount > 0) com.iptvapp.util.AccentText.plain(button, 0xFFFF5252.toInt())
        else paintSectionLabel(button, currentSection == Section.PROVIDERS)
    }

    private fun selectSection(section: Section) {
        hideHome()
        currentSection = section
        cineBar?.current(sidebarButtonsById.entries.firstOrNull { it.value === activeSidebarButton() }?.key.orEmpty())
        cineSections?.playing(currentMiniUrl.isNotEmpty())
        if (cinematic) focusSectionSoon()
        sectionButtons.forEach { paintSectionLabel(it, false); it.isSelected = false }
        paintSectionLabel(activeSidebarButton(), true)
        activeSidebarButton().isSelected = true
        updateProvidersHealthBadge(lastProvidersDownCount)
        binding.tvGenreChipScroll.visibility = View.GONE
        ensureTvWhatsOnNowRefreshLoop()

        when (section) {
            // Used to jump straight into whatever category the currently-playing channel
            // belonged to (openLiveOnCurrentChannel/openFavCategoriesOnCurrentChannel) — handy
            // in theory, but in practice it meant tapping Live/Categories from the sidebar
            // rarely showed the actual category list, since something was almost always
            // already playing. Always show the category list first now; picking a category
            // still lands you in that category's channel list same as before.
            Section.LIVE -> { showLive(); showCategoryPanel("LIVE") }
            Section.CATEGORIES -> { showFavCategories(); showCategoryPanel("CATEGORIES") }
            Section.MOVIES -> showMoviesFullScreen()
            Section.SERIES -> showSeriesFullScreen()
            // Goes straight to every favorited channel, no genre-picker step — explicitly asked
            // for over the previous "always show genre tiles first" behavior, which added an
            // extra screen the user didn't want between the sidebar and their actual favorites.
            Section.FAVORITES -> showFavoriteGenreChannels(FAV_GENRE_ALL_ID, "FAVORITES")
            Section.GUIDE -> showGuidePanel()
            Section.PROVIDERS -> showMergedChannelsPanel()
        }
    }

    private fun activeSidebarButton() = when (currentSection) {
        Section.LIVE       -> binding.btnTvLive
        Section.CATEGORIES -> binding.btnTvCategories
        Section.MOVIES     -> binding.btnTvMovies
        Section.SERIES     -> binding.btnTvSeries
        Section.FAVORITES  -> binding.btnTvFavorites
        Section.GUIDE      -> binding.btnTvGuide
        Section.PROVIDERS  -> binding.btnTvProviders
    }

    // Browse-and-play merged view across every configured server (Settings > Providers).
    // 3-level drill-down (server -> category -> channels), same shape as Live, since a single
    // provider can itself have tens of thousands of channels. Merged favorites are viewed from
    // the main Favorites section now (combined with primary favorites, auto genre-classified)
    // instead of a dedicated "★ Favorites" tile here — favoriting/folder-assignment per channel
    // still works via each row's star and long-press menu.
    // Previously only jumped once per fresh visit to Providers, then fell back to the plain
    // top-level browse on every re-entry — this broke the common flow of playing a channel from
    // Providers (which never leaves the PROVIDERS section, so the guard was already tripped) and
    // then going back into Providers to pick another: it never landed on what was actually
    // playing. Now jumps every time, unconditionally.
    private fun showMergedChannelsPanel() {
        // Entering PROVIDERS fresh from the sidebar always resets to Channels mode, same as
        // phone's Providers tab resetting to Live on a fresh tab switch — avoids landing back
        // on whatever mode was last used with no way to tell without re-checking the buttons.
        providersMode = ProvidersMode.CHANNELS
        setProvidersModeButtonHighlight()
        val playingServerIndex = currentMiniServerIndex
        val playingStreamId = currentMiniMergedStreamId
        if (playingServerIndex != -1 && playingStreamId != -1) {
            lifecycleScope.launch {
                // Same cold-start-refresh race as phone's showAllProviders()/
                // loadLastWatchedChannel() — the merged-channel auto-refresh can still be
                // clearing/re-inserting this exact server's rows when Providers is opened right
                // after a cold boot, so a single-shot lookup can land in that gap and miss a
                // channel that's genuinely there moments later. Same short retry window.
                var channel: com.iptvapp.data.local.entities.MergedChannelEntity? = null
                for (attempt in 1..10) {
                    channel = viewModel.getMergedChannelByIndexAndId(playingServerIndex, playingStreamId)
                    if (channel != null) break
                    delay(300)
                }
                if (channel != null) {
                    jumpToPlayingMergedChannelInProviders(channel)
                } else {
                    showMergedChannelsPanelFromTop()
                }
            }
        } else {
            showMergedChannelsPanelFromTop()
        }
    }

    private fun showMergedChannelsPanelFromTop() {
        viewModel.resetMergedSelection()
        setContentAdapter(categoryAdapter, isGrid = false)
        categoryAdapter.submitList(mergedServersToSynthetic(viewModel.mergedServers.value))
        showCategoryPanel("PROVIDERS")
    }

    // Shared click/favorite/long-click/focus handlers for Favorites.
    private fun onCombinedFavoriteClick(item: CombinedFavorite) {
        currentMiniCombinedFavoriteId = item.id
        combinedFavoriteAdapter.setCurrentlyPlayingId(item.id)
        when (item) {
            is CombinedFavorite.Primary -> {
                lifecycleScope.launch {
                    playInMiniPlayer(item.channel)
                    viewModel.markChannelWatched(item.channel.streamId)
                    viewModel.setCurrentlyPlaying(item.channel.streamId)
                }
                scheduleTvAutoCollapse()
            }
            is CombinedFavorite.Merged -> playMergedChannel(item.channel)
        }
    }

    private fun onCombinedFavoriteStarClick(item: CombinedFavorite) {
        viewModel.toggleCombinedFavorite(item)
        val wasFavorite = when (item) {
            is CombinedFavorite.Primary -> item.channel.isFavorite
            is CombinedFavorite.Merged -> item.channel.isFavorite
        }
        Toast.makeText(this, if (wasFavorite) "Removed from favorites" else "Added to favorites", Toast.LENGTH_SHORT).show()
    }

    private fun onCombinedFavoriteLongClick(item: CombinedFavorite) {
        when (item) {
            is CombinedFavorite.Primary -> showTvChannelActionsMenu(item.channel)
            is CombinedFavorite.Merged -> {
                val channel = item.channel
                val options = mutableListOf(
                    "Play Fullscreen",
                    if (channel.isFavorite) "Remove from Favorites" else "Add to Favorites",
                    TopFavoritesMenu.label(channel.serverIndex, channel.streamId)
                )
                if (channel.isFavorite) options.add("Move to Folder")
                options.add(HomeActivity.ALL_SOURCES)
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("${channel.name} · ${channel.serverNickname}")
                    .setItems(options.toTypedArray()) { _, which ->
                        when (options[which]) {
                            HomeActivity.ALL_SOURCES ->
                                com.iptvapp.ui.player.ChannelSourcesDialog.show(this, homeRepository, channel.name, smartChannels, currentFocus, channel.serverIndex, channel.streamId) { u, t, s, si, m -> openPlayer(u, t, s, serverIndex = si, mergedStreamId = m) }
                            "Play Fullscreen" -> lifecycleScope.launch {
                                try {
                                    val url = viewModel.getMergedLiveStreamUrl(channel.serverIndex, channel.streamId)
                                    openPlayer(url, "${channel.name} · ${channel.serverNickname}", -1, serverIndex = channel.serverIndex, mergedStreamId = channel.streamId)
                                } catch (_: Exception) {
                                    Toast.makeText(this@TvHomeActivity, "Couldn't load this channel", Toast.LENGTH_SHORT).show()
                                }
                            }
                            "Add to Favorites", "Remove from Favorites" -> viewModel.toggleCombinedFavorite(item)
                            TopFavoritesMenu.ADD, TopFavoritesMenu.REMOVE -> TopFavoritesMenu.toggle(this, prefs, channel.serverIndex, channel.streamId, channel.name)
                            "Move to Folder" -> showMoveToFolderDialog(channel)
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    private fun onCombinedFavoriteFocused(item: CombinedFavorite) {
        if (item is CombinedFavorite.Primary) {
            if (preWarmEnabled) preWarmChannel(item.channel)
        }
    }

    /** Waits for the playing channel to be in its list, goes to it, and is done. */
    private var jumpJob: kotlinx.coroutines.Job? = null

    private fun jumpToPlayingMergedChannelInProviders(channel: com.iptvapp.data.local.entities.MergedChannelEntity) {
        setContentAdapter(mergedChannelAdapter, isGrid = false)
        viewModel.selectMergedServer(channel.serverIndex)
        viewModel.selectMergedCategory(channel.categoryId)
        showChannelPanel("PROVIDERS")
        // showChannelPanel() alone doesn't imply a category step was ever shown — normally that's
        // only set by actually visiting showCategoryPanel() first, but this jump skips straight
        // to the channel list. A Providers channel list is always one level below the provider's
        // category list by construction, so Left/Back from here must go there next, not straight
        // to the sidebar (which is what a stale/false navHasCategoryStep would otherwise do).
        // tvCatTitle is set explicitly too — goBackOneLevel()/Back re-show whatever title is
        // already sitting in it, which without this line would still be whatever the last REAL
        // category visit left there (a different section entirely, or blank on a cold jump).
        navHasCategoryStep = true
        binding.tvCatTitle.text = "PROVIDERS"
        // categoryAdapter's underlying list is shared across every section's picker (Movies
        // categories, Series categories, the provider list, etc.) — normally set once when the
        // user actually clicks into that picker, which this jump skips entirely. Without
        // resubmitting the provider list here, a later Left/Back into the category panel would
        // show whatever unrelated list happened to be loaded last, not the provider picker.
        binding.tvRvCategories.adapter = categoryAdapter
        foldersJob?.cancel()
        categoryAdapter.submitList(mergedServersToSynthetic(viewModel.mergedServers.value))
        jumpJob?.cancel()
        jumpJob = lifecycleScope.launch {
            viewModel.mergedChannels.takeWhile { list ->
                if (viewModel.selectedMergedServerIndex != channel.serverIndex) return@takeWhile true
                mergedChannelAdapter.submitList(list)
                val pos = list.indexOfFirst { it.streamId == channel.streamId }
                if (pos >= 0) focusAdapterPositionRetrying(binding.tvRvContent, pos)
                pos < 0
            }.collect()
        }
    }

    /** Fills the shared folder list from [folders] for as long as it shows [mode]. One at a time: each
     * visit to a provider used to leave its own listener behind, all of them filling the same list. */
    private var foldersJob: kotlinx.coroutines.Job? = null
    private fun <T> followFolders(folders: kotlinx.coroutines.flow.Flow<List<T>>, mode: ProvidersMode, showing: () -> Boolean, rows: (List<T>) -> List<CategoryEntity>) {
        foldersJob?.cancel()
        foldersJob = lifecycleScope.launch {
            folders.collect { if (currentSection == Section.PROVIDERS && providersMode == mode && showing()) categoryAdapter.submitList(rows(it)) }
        }
    }

    private fun showMergedVodPanel() {
        viewModel.resetMergedVodSelection()
        setContentAdapter(categoryAdapter, isGrid = false)
        // startObservingMergedVodServers() (called right before this) only just started an
        // async collector — reading viewModel.mergedVodServers.value synchronously here was
        // still the pre-refresh snapshot (empty on a fresh app session), so the very first tap
        // on Movies submitted an empty list. focusAdapterPositionRetrying then couldn't find a
        // view holder at position 0, exhausted its retries, and fell back to focusing the
        // RecyclerView itself — which isn't focusable when empty, so default focus search
        // landed on the nearest focusable view instead (the ← back button), which is exactly
        // the "jumps to the back button" bug. Collecting the flow (like showMergedChannelsPanel
        // effectively gets for free from loadAll()'s always-running collector) instead of a
        // one-shot snapshot fixes it at the source.
        followFolders(viewModel.mergedVodServers, ProvidersMode.MOVIES, { viewModel.selectedMergedVodServerIndex == null }, ::mergedVodServersToSynthetic)
        showCategoryPanel("MOVIES")
    }

    private fun showMergedSeriesPanel() {
        viewModel.resetMergedSeriesSelection()
        setContentAdapter(categoryAdapter, isGrid = false)
        followFolders(viewModel.mergedSeriesServers, ProvidersMode.SERIES, { viewModel.selectedMergedSeriesServerIndex == null }, ::mergedSeriesServersToSynthetic)
        showCategoryPanel("SERIES")
    }

    private val NO_CATEGORY_ID = "__uncategorized__"
    private val FAV_GENRE_ALL_ID = "All"

    private fun genreFilterFavorites(genre: String, favorites: List<CombinedFavorite>): List<CombinedFavorite> {
        if (genre == FAV_GENRE_ALL_ID) return favorites
        return favorites.filter { GenreClassifier.matches(genre, it.categoryName) }
    }

    // Read by the shared viewModel.combinedFavorites collector too, so a later re-emission of
    // the underlying favorites Flow (e.g. a background sync) keeps applying the same filter
    // instead of the collector's normal unfiltered submission silently overwriting it.
    private var activeFavoriteGenre = FAV_GENRE_ALL_ID

    private fun showFavoriteGenreChannels(genre: String, title: String) {
        activeFavoriteGenre = genre
        setContentAdapter(combinedFavoriteAdapter)
        viewModel.selectFavoriteFolderView(null)
        viewModel.showFavoriteLights()
        showChannelPanel(title)
        // showChannelPanel() just set pendingContentFocus true, expecting the shared
        // viewModel.combinedFavorites collector to focus position 0 on an unfiltered list —
        // that collector now applies activeFavoriteGenre itself (see observeViewModel), but its
        // focus-position-0 default still isn't what we want here: if the current channel is
        // actually in this genre, scroll/focus straight to it instead of always landing at
        // the top after a background re-emission or first entry.
        pendingContentFocus = false
        lifecycleScope.launch {
            val allFavorites = viewModel.getCombinedFavoritesSnapshot()
            updateFavoriteGenreChips(allFavorites)
            val favorites = genreFilterFavorites(genre, allFavorites)
            val match = favorites.firstOrNull { it.id == currentMiniCombinedFavoriteId }
            if (!currentMiniIsVod && match != null) {
                scrollAndFocusCombinedFavorite(favorites, match.id)
            } else if (favorites.isNotEmpty()) {
                scrollAndFocusCombinedFavorite(favorites, favorites.first().id)
            } else {
                combinedFavoriteAdapter.submitList(favorites)
            }
        }
        ensureTvWhatsOnNowRefreshLoop()
    }

    private var tvWhatsOnNowRefreshJob: kotlinx.coroutines.Job? = null

    // "What's On Now" strip, shown above the mini player on every section (not just Favorites —
    // always sourced from the user's Favorites channels regardless of which section is active,
    // per explicit request). Auto-refreshes every 60s for as long as the Activity is alive, so a
    // card moves on once its show ends. Started once (idempotent — cancels/replaces any prior
    // job) rather than tied to a specific section, since the strip is no longer Favorites-only.
    private fun ensureTvWhatsOnNowRefreshLoop() {
        if (tvWhatsOnNowRefreshJob?.isActive == true) return
        lifecycleScope.launch { refreshTvWhatsOnNow() }
        tvWhatsOnNowRefreshJob = lifecycleScope.launch {
            while (true) {
                delay(60_000)
                refreshTvWhatsOnNow()
            }
        }
    }
    // Suspends for a real snapshot rather than reading combinedFavorites.value directly — on a
    // true cold boot into Favorites that StateFlow hasn't received its first real emission yet,
    // so a synchronous read here populated the strip with nothing and it stayed empty until some
    // other tab switch happened to call this again (same bug/fix as phone's refreshFavoritesEpg).
    private suspend fun refreshTvWhatsOnNow() {
        val favorites = viewModel.getCombinedFavoritesSnapshot()
        viewModel.loadWhatsOnNow(favorites.filterIsInstance<CombinedFavorite.Primary>().map { it.channel })
    }

    // Genre chips above the Favorites list — same GenreClassifier keyword bucketing the phone's
    // Favorites tab uses, reusing the existing tvGenreChipContainer row (built for Series/Movies
    // genre folders) instead of a separate picker screen the user explicitly didn't want.
    private fun updateFavoriteGenreChips(favorites: List<CombinedFavorite>) {
        val favCategoryNames = favorites.mapNotNull { it.categoryName }
        val detected = GenreClassifier.detectGenres(favCategoryNames)
        if (detected.size <= 1) { binding.tvGenreChipScroll.visibility = View.GONE; return }
        binding.tvGenreChipScroll.visibility = View.VISIBLE
        val container = binding.tvGenreChipContainer
        container.removeAllViews()
        for (genre in detected) {
            container.addView(buildTvGenreChip(genre, genre == activeFavoriteGenre) {
                showFavoriteGenreChannels(genre, binding.tvCatTitle.text.toString().ifBlank { "FAVORITES" })
            })
        }
    }

    private fun scrollAndFocusCombinedFavorite(favorites: List<CombinedFavorite>, id: String) {
        combinedFavoriteAdapter.submitList(favorites) {
            val pos = favorites.indexOfFirst { it.id == id }
            if (pos < 0) {
                binding.tvRvContent.requestFocus()
                return@submitList
            }
            (binding.tvRvContent.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(pos, 0)
            focusAdapterPositionRetrying(binding.tvRvContent, pos)
        }
    }

    private fun mergedServersToSynthetic(list: List<com.iptvapp.data.local.entities.MergedServerSummary>): List<CategoryEntity> {
        // serverIndex == -1 is always whichever provider is currently primary/active — its
        // channels are already fully browsable via the normal Live section, so listing it
        // again here was redundant and confusing next to the actually-"extra" providers.
        return list.filter { it.serverIndex != -1 }.map {
            CategoryEntity(
                categoryId = it.serverIndex.toString(),
                categoryName = "${it.serverNickname} (${it.channelCount})",
                parentId = 0,
                type = "merged_server"
            )
        }
    }

    private fun mergedCategoriesToSynthetic(list: List<com.iptvapp.data.local.entities.MergedCategorySummary>): List<CategoryEntity> =
        list.map {
            CategoryEntity(
                categoryId = it.categoryId ?: NO_CATEGORY_ID,
                categoryName = "${it.categoryName ?: "Uncategorized"} (${it.channelCount})",
                parentId = 0,
                type = "merged_category"
            )
        }

    // Movies/Series equivalents of the two functions above, for tvProvidersModeRow's Movies/
    // Series buttons — same simple shape (no server-prefix scoping on categoryId, since TV's
    // categoryAdapter is only ever showing one server's categories at a time here, unlike
    // phone's shared cross-mode adapter). Hidden-categories show/hide toggle intentionally not
    // ported yet — a category hidden on phone just doesn't show here either, matching how
    // primary Movies/Series already behave on TV (no hidden-category toggle there either).
    private fun mergedVodServersToSynthetic(list: List<com.iptvapp.data.local.entities.MergedVodServerSummary>): List<CategoryEntity> =
        list.filter { it.serverIndex != -1 }.map {
            CategoryEntity(
                categoryId = it.serverIndex.toString(),
                categoryName = "${it.serverNickname}${LibraryGroups.count(it.vodCount)}",
                parentId = 0,
                type = "merged_vod_server"
            )
        }

    private fun mergedVodCategoriesToSynthetic(list: List<com.iptvapp.data.local.entities.MergedVodCategorySummary>): List<CategoryEntity> =
        list.map {
            CategoryEntity(
                categoryId = it.categoryId ?: NO_CATEGORY_ID,
                categoryName = "${it.categoryName ?: "Uncategorized"}${LibraryGroups.count(it.vodCount)}",
                parentId = 0,
                type = "merged_vod_category"
            )
        }

    private fun mergedSeriesServersToSynthetic(list: List<com.iptvapp.data.local.entities.MergedSeriesServerSummary>): List<CategoryEntity> =
        list.filter { it.serverIndex != -1 }.map {
            CategoryEntity(
                categoryId = it.serverIndex.toString(),
                categoryName = "${it.serverNickname}${LibraryGroups.count(it.seriesCount)}",
                parentId = 0,
                type = "merged_series_server"
            )
        }

    private fun mergedSeriesCategoriesToSynthetic(list: List<com.iptvapp.data.local.entities.MergedSeriesCategorySummary>): List<CategoryEntity> =
        list.map {
            CategoryEntity(
                categoryId = it.categoryId ?: NO_CATEGORY_ID,
                categoryName = "${it.categoryName ?: "Uncategorized"}${LibraryGroups.count(it.seriesCount)}",
                parentId = 0,
                type = "merged_series_category"
            )
        }

    // Tapping a merged channel now behaves like every other channel list: starts in the mini
    // player first, and only goes fullscreen if the mini preview itself is pressed next —
    // currentMiniUrl/Title/StreamId/IsVod are plain generic fields already read by
    // tvMiniPlayerContainer's click listener, so setting them here is all that's needed.
    private fun playMergedChannel(channel: com.iptvapp.data.local.entities.MergedChannelEntity) {
        miniPlayJob?.cancel()
        miniWaiter.end()
        freshMini()
        miniPlayJob = lifecycleScope.launch {
            try {
                val url = viewModel.getMergedLiveStreamUrl(channel.serverIndex, channel.streamId)
                val title = "${channel.name} · ${channel.serverNickname}"
                // streamId = -1: no DB-backed identity for this channel (it lives only in the
                // merged_channels cache, not the primary server's channels table).
                currentMiniUrl = url
                currentMiniTitle = title
                currentMiniStreamId = -1
                currentMiniServerIndex = channel.serverIndex
                currentMiniMergedStreamId = channel.streamId
                currentMiniIsVod = false
                binding.tvTvChannelName.text = title
                com.iptvapp.remote.RemoteControlServer.nowPlaying = title
                startMini(url)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(this@TvHomeActivity, "Couldn't load this channel — tap Refresh and try again", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // The feature tour sits on top of everything: its two buttons get the keys, not the
        // sidebar/panel handling below (which moved focus behind it and out of reach). Back closes
        // the tour, whatever has focus — in touch mode its buttons can't, and Back would otherwise
        // leave the app with the tour still unseen.
        if (com.iptvapp.ui.onboarding.SpotlightTourController.isShowing(this)) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP) com.iptvapp.ui.onboarding.SpotlightTourController.dismiss(this)
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        // The remote's search / mic key, where the box passes it to the app: voice tune.
        if (event.keyCode == KeyEvent.KEYCODE_SEARCH) {
            if (event.action == KeyEvent.ACTION_UP) startVoiceTune()
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) sectionFocusJob?.cancel()
        handleHomeKey(event)?.let { return it }
        handleCineBarKey(event)?.let { return it }
        // Movies full-screen browse (tvMoviesFullScreen) is a separate, simpler screen that
        // doesn't participate in navState/tvLeftPanel/tvChanPanel at all — it's just a search
        // bar, a chip row, and a grid, all of which default Android focus search already handles
        // correctly (confirmed live: Up/Down/Left/Right between the grid's cells and up into the
        // chips/search bar all work with zero custom handling). Only Back needs an explicit
        // override here, to close the overlay instead of falling through to every other branch
        // below (which all assume navState/tvChanPanel state this screen never sets).
        if (binding.tvMoviesFullScreen.visibility == View.VISIBLE) {
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
                // Opened from Easy Mode (EasyMode): Back goes straight back to the Easy home.
                if (com.iptvapp.data.easy.EasyMode.isOn(this)) finish() else hideMoviesFullScreen()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        // Series full-screen browse (tvSeriesFullScreen) — exact mirror of the Movies guard above.
        if (binding.tvSeriesFullScreen.visibility == View.VISIBLE) {
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
                // Opened from Easy Mode (EasyMode): Back goes straight back to the Easy home.
                if (com.iptvapp.data.easy.EasyMode.isOn(this)) finish() else hideSeriesFullScreen()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            // Any key activity while a panel is open resets the auto-collapse idle timer — this
            // used to only reset on D-pad navigation keys specifically, so typing into a search
            // box (letter/number keys, none of which are D-pad keys) never reset it at all,
            // collapsing back to the sidebar 10s after the last D-pad press even while actively
            // still typing a query.
            if (navState != NavState.SIDEBAR) {
                scheduleTvAutoCollapse()
            }
            // Screensaver-style idle expand — see resetIdleExpandTimer's own kdoc. Resets (and
            // re-collapses an already-expanded mini player) on every key, same "any activity
            // counts" reasoning as scheduleTvAutoCollapse above; the function itself only
            // actually arms a new timer when at rest on the sidebar.
            resetIdleExpandTimer()
            // Numeric channel jump (only in channel panel showing live/fav channels)
            val digit = when (event.keyCode) {
                KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> "0"
                KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> "1"
                KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> "2"
                KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> "3"
                KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> "4"
                KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> "5"
                KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> "6"
                KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> "7"
                KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> "8"
                KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> "9"
                else -> null
            }
            // Classic remote-control channel entry: works from anywhere (sidebar, browsing a
            // list, watching fullscreen-in-mini-player) except while actually typing into the
            // search box. Looks up the provider's real channel number (ChannelEntity.num),
            // not a position within whatever list happens to be on screen right now — typing
            // "105" should always mean channel 105, regardless of what's currently filtered/
            // sorted/displayed.
            // (Settings → Channel Numbers → Sequential: the number is a place in the channel list
            // on screen, as its rows show it, when one is showing.)
            if (digit != null && currentFocus !== binding.tvEtSearch && currentFocus !is android.widget.EditText) {
                // 5 digits, not 4 — this provider's US channels are numbered 34783-46555 (well
                // past 9999), so a 4-digit cap made them entirely unreachable by number entry.
                if (channelNumberBuffer.length < 5) channelNumberBuffer += digit
                channelJumpJob?.cancel()
                binding.tvChannelNumberEntry.text = channelNumberBuffer
                binding.tvChannelNumberEntry.visibility = View.VISIBLE
                channelJumpJob = lifecycleScope.launch {
                    delay(1500)
                    val num = channelNumberBuffer.toIntOrNull()
                    channelNumberBuffer = ""
                    binding.tvChannelNumberEntry.visibility = View.GONE
                    if (num == null) return@launch
                    val mode = prefs.lcnModeNow()
                    val sequential = mode == com.iptvapp.data.channel.LcnMode.SEQUENTIAL
                    // Favorites on screen: the number is that place in Favorites, whichever provider it's on.
                    val favorites = combinedFavoriteAdapter.currentList.takeIf { binding.tvRvContent.adapter === combinedFavoriteAdapter }.orEmpty()
                    if (sequential && favorites.isNotEmpty()) {
                        val favorite = com.iptvapp.data.channel.ChannelNumbering.sequentialPick(favorites, num)
                        if (favorite == null) {
                            Toast.makeText(this@TvHomeActivity, getString(com.iptvapp.R.string.channel_not_found, num), Toast.LENGTH_SHORT).show()
                            return@launch
                        }
                        if (favorite is CombinedFavorite.Primary) {
                            // As a click on it, but waiting for the tune before going full screen.
                            currentMiniCombinedFavoriteId = favorite.id
                            combinedFavoriteAdapter.setCurrentlyPlayingId(favorite.id)
                            playInMiniPlayer(favorite.channel)
                            viewModel.markChannelWatched(favorite.channel.streamId)
                            viewModel.setCurrentlyPlaying(favorite.channel.streamId)
                        } else {
                            onCombinedFavoriteClick(favorite)
                            // Full screen only once that channel is the one loaded (a failed tune stays on Home).
                            val m = (favorite as CombinedFavorite.Merged).channel
                            openHiddenMiniFullScreen { currentMiniServerIndex == m.serverIndex && currentMiniMergedStreamId == m.streamId }
                            return@launch
                        }
                        openHiddenMiniFullScreen()
                        return@launch
                    }
                    val shown = channelAdapter.currentList.takeIf { binding.tvRvContent.adapter === channelAdapter }.orEmpty()
                    val channel = if (sequential && shown.isNotEmpty()) {
                        com.iptvapp.data.channel.ChannelNumbering.sequentialPick(shown, num)
                    } else homeRepository.findChannelByNumber(num, mode)
                    if (channel == null) {
                        Toast.makeText(this@TvHomeActivity, getString(com.iptvapp.R.string.channel_not_found, num), Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    playInMiniPlayer(channel)
                    viewModel.markChannelWatched(channel.streamId)
                    viewModel.setCurrentlyPlaying(channel.streamId)
                    openHiddenMiniFullScreen()
                }
                return true
            }

            when (event.keyCode) {
                // Sidebar: up/down stays within sidebar buttons only
                KeyEvent.KEYCODE_DPAD_UP -> if (navState == NavState.SIDEBAR) {
                    moveSidebarFocus(up = true); return true
                } else if (binding.tvRvContent.hasFocus()) {
                    if (moveChannelListFocus(up = true)) return true
                    // Reached the top row — explicitly hand focus to the header instead of
                    // trusting default focus search to climb out of the RecyclerView, which
                    // was unreliable and could leave Up simply doing nothing.
                    focusTopOfPanel(); return true
                } else if (currentFocus === binding.tvMiniPlayerContainer &&
                    binding.tvWhatsOnNowContainer.visibility == View.VISIBLE && binding.tvRvWhatsOnNow.childCount > 0
                ) {
                    // Same explicit-handoff reasoning as the channel-list case above — the strip
                    // sits directly above the mini player now, Up climbs into it instead of
                    // trusting default focus search to find it.
                    binding.tvRvWhatsOnNow.getChildAt(0).requestFocus(); return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> if (navState == NavState.SIDEBAR) {
                    moveSidebarFocus(up = false); return true
                } else if (binding.tvRvWhatsOnNow.hasFocus()) {
                    // Explicit hand-off out of the strip instead of trusting default focus
                    // search — the strip now sits directly above the mini player (right column),
                    // so Down from it goes straight there, same as Up from the mini player
                    // (below) comes back up into the strip.
                    binding.tvMiniPlayerContainer.requestFocus()
                    return true
                } else if (binding.tvRvContent.hasFocus()) {
                    if (moveChannelListFocus(up = false)) return true
                }
                // Right reaches the mini player (FULL SCREEN button removed — focusing the
                // mini player itself and pressing OK does what that button did instead) from
                // wherever the cursor currently is: sidebar, a category/channel list, or the
                // guide list.
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (binding.tvGenreChipContainer.hasFocus() || isProvidersModeRowFocused() || isTvBulkSelectBarFocused() || binding.tvRvWhatsOnNow.hasFocus()) {
                    // Let default focus search move between sibling genre chips / Providers
                    // Channels-Movies-Series buttons / bulk-select bar buttons / What's On Now
                    // cards instead of jumping straight to the mini player or being swallowed by
                    // the CATEGORIES catch-all below — these rows previously had every Left/Right
                    // press unconditionally intercepted before it could reach their own buttons.
                } else when (navState) {
                    NavState.SIDEBAR -> {
                        navState = NavState.CHANNELS
                        binding.tvMiniPlayerContainer.requestFocus()
                        return true
                    }
                    NavState.CATEGORIES -> return true
                    NavState.CHANNELS -> {
                        // A channel row's own star sits to its right via nextFocusRightId (see
                        // ChannelAdapter/MergedChannelAdapter's isTvMode wiring) — RIGHT used to
                        // skip straight past it to the mini player unconditionally, so the star
                        // was only reachable via a second, separate RIGHT press from a state that
                        // was never actually reachable first. Try the row's own focus search
                        // first; only fall through to the mini-player shortcut once that's
                        // exhausted (i.e. focus is already on the star, or not on a row at all).
                        val focused = currentFocus
                        val rightTarget = focused?.focusSearch(View.FOCUS_RIGHT)
                        if (focused != null && rightTarget != null && rightTarget !== focused &&
                            binding.tvRvContent.let { it.hasFocus() || focused === it } &&
                            rightTarget !== binding.tvMiniPlayerContainer
                        ) {
                            rightTarget.requestFocus()
                            return true
                        }
                        if (currentFocus !== binding.tvMiniPlayerContainer) {
                            binding.tvMiniPlayerContainer.requestFocus()
                            return true
                        }
                    }
                }
                // Left returns from the mini player to whichever list it was reached from; it
                // does not drill back a level — that ended up conflicting with too many other
                // uses of Left across different screens. Use BACK for drilling back a level.
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (currentFocus === binding.tvMiniPlayerContainer) {
                        when {
                            binding.tvGuidePanel.visibility == View.VISIBLE -> binding.tvRvEpgGuide.requestFocus()
                            binding.tvChanPanel.visibility == View.VISIBLE -> binding.tvRvContent.requestFocus()
                            else -> showSidebar()
                        }
                        return true
                    } else if (isProvidersModeRowFocused() || isTvBulkSelectBarFocused() || binding.tvRvWhatsOnNow.hasFocus()) {
                        // See the RIGHT-key comment above — let default focus search move
                        // between Channels/Movies/Series (or the bulk-select bar's own buttons,
                        // or What's On Now's own cards) instead of any of the branches below.
                    } else if (binding.tvRvContent.hasFocus() || binding.tvRvCategories.hasFocus()) {
                        // Deep in a long list, climbing back up to search/refresh/Back one Up
                        // press at a time was slow and unreliable — Left jumps straight there.
                        focusTopOfPanel(); return true
                    } else if (binding.tvGenreChipContainer.hasFocus()) {
                        // Let default focus search move between sibling genre chips instead of
                        // being swallowed by the CATEGORIES/CHANNELS catch-all below.
                    } else if (navState == NavState.CATEGORIES || navState == NavState.CHANNELS) {
                        return true
                    } else if (navState == NavState.SIDEBAR && binding.tvSidebar.hasFocus()) {
                        // Focus is already on a sidebar button (e.g. right after tapping
                        // Providers/Live/etc., before drilling into anything) — there is nothing
                        // further left to move to, so this must be swallowed here. Previously it
                        // fell through to super.dispatchKeyEvent(), whose default focus search
                        // found nothing further left within the activity and escaped to the
                        // launcher/Home screen instead of just doing nothing, which read as "Left
                        // takes me back a whole screen" instead of "Left does nothing, I'm
                        // already at the leftmost column."
                        return true
                    }
                }
                // Back goes up one drill level. From the guide panel or a channel/movie/
                // series list it returns to the sidebar (or the category panel it drilled
                // from). At the top level (sidebar), require a second Back press within 2s
                // to exit.
                KeyEvent.KEYCODE_BACK -> {
                    when (navState) {
                        NavState.CHANNELS, NavState.CATEGORIES -> {
                            goBackOneLevel()
                            // Easy Mode: a step that would land on the sidebar lands on the Easy
                            // home instead; steps inside a drill (channels to categories) stay.
                            if (navState == NavState.SIDEBAR && com.iptvapp.data.easy.EasyMode.isOn(this)) finish()
                            return true
                        }
                        NavState.SIDEBAR -> {
                            // Opened from Easy Mode's home: Back goes straight back there.
                            if (com.iptvapp.data.easy.EasyMode.isOn(this)) {
                                finish()
                                return true
                            }
                            backOutOfApp()
                            return true
                        }
                    }
                }
                KeyEvent.KEYCODE_GUIDE -> { remoteGuide(); return true }
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_Y -> {
                    if (currentMiniUrl.isNotEmpty()) {
                        val pos = miniPlayer?.currentPosition ?: 0L
                        openPlayer(
                    currentMiniUrl, currentMiniTitle, currentMiniStreamId, isVod = currentMiniIsVod, resumeMs = pos,
                    serverIndex = currentMiniServerIndex, mergedStreamId = currentMiniMergedStreamId
                )
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** Leaves MKTV on the second Back within two seconds. */
    private fun backOutOfApp() {
        val now = System.currentTimeMillis()
        if (now - lastBackPressTime < 2000L) {
            finishAffinity()
        } else {
            lastBackPressTime = now
            Toast.makeText(this, "Press back again to exit", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showLive() {
        binding.tvRvCategories.adapter = categoryAdapter
        setContentAdapter(channelAdapter, isGrid = false)
        val cats = viewModel.liveCategories.value
        categoryAdapter.resetSelection()
        categoryAdapter.submitList(cats)
        if (cats.isNotEmpty()) viewModel.selectLiveCategory(cats.first().categoryId)
        else viewModel.reloadCurrentLiveCategory()
    }

    // submitList's DiffUtil calculation runs off-thread, and even the commit callback + a
    // couple of post{} frames aren't reliably enough time for a large list's layout pass to
    // actually bind the target position's ViewHolder — findViewHolderForAdapterPosition kept
    // returning null, the fallback requestFocus() on the (still effectively empty) RecyclerView
    // was a no-op, and focus silently stayed on the back arrow button instead of the channel.
    // Retrying across several frames instead of a fixed handful of nested posts makes this
    // reliable regardless of list size or how long that layout pass actually takes.
    private fun scrollAndFocusChannel(list: List<ChannelEntity>, streamId: Int) {
        channelAdapter.submitList(list) {
            val pos = list.indexOfFirst { it.streamId == streamId }
            if (pos < 0) {
                binding.tvRvContent.requestFocus()
                return@submitList
            }
            (binding.tvRvContent.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(pos, 0)
            focusAdapterPositionRetrying(binding.tvRvContent, pos)
        }
    }

    // Generalizes the fix above to every list on this screen — several other spots
    // (category/EPG-guide panel entry, VOD/series first-item focus) used a single-shot
    // findViewHolderForAdapterPosition()?.requestFocus() ?: rv.requestFocus() that was
    // susceptible to the exact same "ViewHolder isn't laid out yet" race this was built to
    // fix for the channel list specifically; consolidating means the next list added to this
    // screen gets the robust version by default instead of needing its own one-off patch.
    private fun focusAdapterPositionRetrying(rv: RecyclerView, pos: Int, attemptsLeft: Int = 15) {
        rv.post {
            val holder = rv.findViewHolderForAdapterPosition(pos)
            if (holder != null) {
                holder.itemView.requestFocus()
            } else if (attemptsLeft > 0) {
                focusAdapterPositionRetrying(rv, pos, attemptsLeft - 1)
            } else {
                rv.requestFocus()
            }
        }
    }

    private fun showFavCategories() {
        binding.tvRvCategories.adapter = categoryAdapter
        setContentAdapter(channelAdapter, isGrid = false)
        val favCats = viewModel.favoriteLiveCategories.value
        categoryAdapter.submitList(favCats)
        if (favCats.isNotEmpty()) viewModel.selectFavCategory(favCats.first().categoryId)
        else channelAdapter.submitList(emptyList())
    }

    // ── Movies: full-screen Netflix-style browse (tvMoviesFullScreen) ─────────
    //
    // Replaces the old sidebar-drilldown Movies section (categories -> pick one -> flat list)
    // with a single screen: search bar, genre filter chips, and one big poster grid across every
    // movie at once — viewModel.vod (repository.getAllVod(), already English-only filtered by
    // HomeViewModel) rather than category-by-category browsing via vodAdapter/tvChanPanel.
    // Genre filtering here works directly off each VodEntity's own categoryId instead of
    // GenreBuckets.bucketsFor(categoryName) + a separate "selected category" step, since there's
    // no per-category drill-in left to select — see moviesFsGenreBucketFor.
    private var activeMoviesFsGenre: String? = null
    // "Favorites" chip — a separate axis from genre (mutually exclusive with it, like a second
    // "folder" next to All/Comedy/Drama/... rather than a filter that combines with them), so
    // picking Favorites clears any active genre and vice versa.
    private var moviesFsFavoritesOnly: Boolean = false
    // "Watched" chip — same mutually-exclusive axis as Favorites above (see its kdoc), backed by
    // viewModel.watchHistoryVod (movies >=95% watched) instead of favorited movies. Mirrors the
    // phone Movies tab's "★ Watched" pinned category row (HomeActivity.VOD_WATCHED_SENTINEL).
    private var moviesFsWatchedOnly: Boolean = false
    // "Because You Watched" chip — same mutually-exclusive axis as Favorites/Watched above,
    // filters to unwatched movies sharing a provider categoryId with watch history (see
    // HomeViewModel.computeBecauseYouWatchedVod). Matches the phone Movies tab's own
    // "Because You Watched" pinned category row (HomeActivity.VOD_BECAUSE_YOU_WATCHED_SENTINEL).
    private var moviesFsBecauseYouWatched: Boolean = false
    private var moviesFsSearchQuery: String = ""
    private var moviesFsSearchDebounceJob: kotlinx.coroutines.Job? = null
    // Search results from other providers, by the stand-in id their tile carries in the grid:
    // negative, so it never meets a main-provider streamId, and the same for a given movie for as
    // long as this screen lives. Never cleared — a tile from an earlier search can still be on
    // screen while the grid catches up, and must still open its own movie. (Only search hits are
    // kept, so this stays small.)
    private val moviesFsOtherProviders = java.util.concurrent.ConcurrentHashMap<Int, com.iptvapp.data.local.entities.MergedVodEntity>()
    private val moviesFsOtherIds = java.util.concurrent.ConcurrentHashMap<Pair<Int, Int>, Int>()
    private val moviesFsNextOtherId = java.util.concurrent.atomic.AtomicInteger(-1)

    /** The page of a movie in the grid, whichever provider it is from. */
    private fun openMovieTile(vod: com.iptvapp.data.local.entities.VodEntity) {
        moviesFsOtherProviders[vod.streamId]?.let { openMergedVodDetail(it); return }
        startActivity(Intent(this, com.iptvapp.ui.vod.VodDetailActivity::class.java).apply {
            putExtra("vod_stream_id", vod.streamId)
            putExtra("vod_name", vod.name)
            putExtra("vod_container_extension", vod.containerExtension)
            putExtra("vod_cover", vod.streamIcon)
            putExtra("vod_rating", vod.rating)
        })
    }

    /** [vod]'s stand-in id in the Movies grid; its entry is refreshed so a tile opens it as it is now. */
    private fun moviesFsOtherId(vod: com.iptvapp.data.local.entities.MergedVodEntity): Int {
        val id = moviesFsOtherIds.getOrPut(vod.serverIndex to vod.streamId) { moviesFsNextOtherId.getAndDecrement() }
        moviesFsOtherProviders[id] = vod
        return id
    }

    private fun openMergedVodDetail(vod: com.iptvapp.data.local.entities.MergedVodEntity) {
        startActivity(Intent(this, com.iptvapp.ui.vod.MergedVodDetailActivity::class.java).apply {
            putExtra("server_index", vod.serverIndex)
            putExtra("vod_stream_id", vod.streamId)
            putExtra("vod_name", vod.name)
            putExtra("vod_container_extension", vod.containerExtension)
            putExtra("vod_cover", vod.streamIcon)
            putExtra("vod_rating", vod.rating)
            putExtra("vod_is_favorite", vod.isFavorite)
            putExtra("server_nickname", vod.serverNickname)
        })
    }

    /** Another provider's movie straight into the player, as MergedVodDetailActivity's Play does. */
    private fun playMergedVod(vod: com.iptvapp.data.local.entities.MergedVodEntity) {
        lifecycleScope.launch {
            try {
                val url = viewModel.getMergedVodStreamUrl(vod.serverIndex, vod.streamId, vod.containerExtension)
                startActivity(Intent(this@TvHomeActivity, com.iptvapp.ui.player.PlayerActivity::class.java).apply {
                    putExtra("stream_url", url)
                    putExtra("stream_title", vod.name)
                    putExtra("stream_id", -1)
                    putExtra("is_vod", true)
                    putExtra("server_index", vod.serverIndex)
                    putExtra("merged_stream_id", vod.streamId)
                    if (vod.watchedMs > 0) putExtra("resume_ms", vod.watchedMs)
                })
            } catch (_: Exception) {
                Toast.makeText(this@TvHomeActivity, "Couldn't load this title", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupMoviesFullScreen() {
        binding.tvBtnMoviesFsBack.setOnClickListener { hideMoviesFullScreen() }
        binding.tvBtnMoviesFsRefresh.setOnClickListener {
            binding.tvBtnMoviesFsRefresh.isEnabled = false
            binding.tvBtnMoviesFsRefresh.text = "…"
            viewModel.refreshMovies { message ->
                binding.tvBtnMoviesFsRefresh.isEnabled = true
                binding.tvBtnMoviesFsRefresh.text = "⟳"
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
        binding.tvBtnMoviesFsClearSearch.setOnClickListener {
            binding.tvEtMoviesFsSearch.setText("")
        }
        // Search already filters live as you type — this button/action just skips the debounce
        // and confirms "yes, searching" for remotes whose Next/search key doesn't reliably send
        // the EditText's own actionSearch IME action (see tvBtnMoviesFsSearch's own kdoc).
        binding.tvBtnMoviesFsSearch.setOnClickListener { commitMoviesFsSearchNow() }
        binding.tvBtnMoviesFsSort.setOnClickListener { showTvVodSortDialog() }
        binding.tvEtMoviesFsSearch.setOnEditorActionListener { _, _, _ ->
            submitFromKeyboard(binding.tvEtMoviesFsSearch)
            commitMoviesFsSearchNow(); true
        }
        binding.tvEtMoviesFsSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = s.toString()
                binding.tvBtnMoviesFsClearSearch.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                // Same "wait for 2+ characters, or clearing back to empty" gate as the drilled-in
                // search (setupSearch) — a single typed letter against ~176k titles matches too
                // broadly to be useful and just churns the grid; skip filtering (and the debounce
                // delay below) until there's enough to actually narrow results, but still react
                // immediately to clearing the box back to empty (q.isEmpty()) so search doesn't
                // stay stuck on a stale filter after a full delete.
                //
                // Backspacing a multi-character query down to exactly 1 character used to hit
                // this same early-return WITHOUT clearing moviesFsSearchQuery or resubmitting —
                // the grid stayed frozen on the previous (longer) query's filtered results with
                // no way to clear it short of deleting that last character too (confirmed live:
                // "hunger" backspaced to "h" left the Hunger Games results on screen
                // indefinitely). Below 2 characters the search should behave exactly like empty:
                // no active filter, full grid restored.
                if (q.length < 2) {
                    moviesFsSearchDebounceJob?.cancel()
                    moviesFsSearchQuery = ""
                    submitFilteredMoviesFs(viewModel.vod.value)
                    return
                }
                // Same debounce shape as the drilled-in search (setupSearch) — filtering the
                // full movie list on every keystroke is cheap enough not to strictly need this,
                // but debouncing avoids re-filtering+re-diffing a few hundred items per
                // keystroke while the user is still mid-word.
                moviesFsSearchDebounceJob?.cancel()
                moviesFsSearchDebounceJob = lifecycleScope.launch {
                    kotlinx.coroutines.delay(200)
                    moviesFsSearchQuery = q
                    submitFilteredMoviesFs(viewModel.vod.value)
                }
            }
        })
    }

    /**
     * Set by a Movies/Series keyboard Search key: the first poster takes the remote once the
     * filtered grid is shown (the filter runs in the background, so it isn't there yet).
     */
    private var focusFirstPoster = false

    /**
     * The keyboard's Search key in the Movies/Series search box. Fire TV's keyboard covers the
     * whole screen and stays up after a search unless it is closed, so close it here and send
     * the remote to the first poster once the results are in.
     */
    private fun submitFromKeyboard(box: View) {
        getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(box.windowToken, 0)
        focusFirstPoster = true
    }

    private fun focusFirstPosterIfAsked(grid: RecyclerView) {
        if (!focusFirstPoster || grid.visibility != View.VISIBLE) return
        focusFirstPoster = false
        grid.focusFirstItemWhenLaidOut()
    }

    // Bypasses the debounce and applies whatever's currently typed immediately — used by both
    // the explicit Search button and the keyboard's Next/search action.
    private fun commitMoviesFsSearchNow() {
        moviesFsSearchDebounceJob?.cancel()
        moviesFsSearchQuery = binding.tvEtMoviesFsSearch.text.toString()
        submitFilteredMoviesFs(viewModel.vod.value)
    }

    private fun showMoviesFullScreen() {
        viewModel.ensureVodCatalog()
        binding.tvMainContent.visibility = View.GONE
        binding.tvMoviesFullScreen.visibility = View.VISIBLE
        // Movies is a full-screen takeover with no mini player visible at all — pausing here
        // (not stop/clearMediaItems, which would lose the resume position and the "jump back to
        // what's playing" state Favorites/Live's own auto-focus relies on) avoids audio from a
        // channel still playing behind a screen that gives no indication it's still going.
        miniPlayer?.pause()
        // viewModel.vod.value can still be empty this early on a large catalog (loading the full
        // list takes real time — see VodDao.getVodFirstPage's kdoc) — fall back to the fast first
        // page so the grid isn't blank on first open. The vod.collect observer (observeViewModel)
        // submits over this the moment the full list actually arrives; harmless no-op if vod is
        // already populated (first page is a subset, diffs to the same visible top rows).
        val initial = viewModel.vod.value.ifEmpty { viewModel.vodFirstPage.value }
        updateMoviesFsGenreChips(initial)
        // Cinematic opens on the posters, with the first one's title above them.
        if (cinematic) { focusFirstPoster = true; cineBar?.focus() }
        submitFilteredMoviesFs(initial)
        if (!cinematic) binding.tvEtMoviesFsSearch.requestFocus()
    }

    private fun hideMoviesFullScreen() {
        binding.tvMoviesFullScreen.visibility = View.GONE
        binding.tvMainContent.visibility = View.VISIBLE
        binding.tvEtMoviesFsSearch.setText("")
        moviesFsSearchQuery = ""
        // Undo showMoviesFullScreen's pause() — Movies/Series are views inside this same
        // Activity, not separate Activities, so onResume() (which already handles this exact
        // "resume the mini player" job on a real app foreground) never fires just from hiding
        // this overlay; has to be done explicitly here instead.
        if (cineLands()) { showHome(); return }
        resumeMini()
        // Back from Movies lands on the bare sidebar now — no section auto-selected/no content
        // panel shown, just the nav list itself. Explicitly asked for over re-selecting whatever
        // was active before: picking a real section (e.g. tapping Favorites) still jumps to and
        // focuses the currently-playing channel exactly as it always has, this just means Back
        // itself doesn't force that jump or any other section's content to load first.
        showBareSidebar()
    }

    // categoryId -> genre bucket, built fresh from the current vodCategories snapshot each time
    // rather than cached — vodCategories is small (tens of rows) and can change (provider
    // refresh, USA/English-only toggle), so a stale cache would silently mis-bucket movies whose
    // category got renamed or removed since the last build.
    private fun moviesFsCategoryGenreMap(): Map<String, String?> {
        LibraryGroups.idOf(activeMoviesFsGenre)?.let { return mapOf(it to activeMoviesFsGenre) }
        val cats = viewModel.vodCategories.value
        return cats.associate { cat ->
            val buckets = com.iptvapp.util.GenreBuckets.bucketsFor(listOf(cat.categoryName))
            cat.categoryId to buckets.firstOrNull()
        }
    }

    // Guards against two overlapping filter passes racing (e.g. a genre chip clicked mid-search-
    // debounce) — each call cancels whatever filter pass is still running before starting its
    // own, so only the most recent filter state ever reaches submitList.
    private var moviesFsFilterJob: kotlinx.coroutines.Job? = null

    private fun submitFilteredMoviesFs(list: List<com.iptvapp.data.local.entities.VodEntity>) {
        // Filtering/sorting a ~176k-row catalog (a large merged-provider account, observed
        // during testing) on the main thread was the actual cause of "picking a genre/typing a
        // search takes forever to render" — four sequential full-list passes (language/
        // favorites/genre/search) plus applyVodSort's partition+sort, all synchronous, blocking
        // the UI thread for every keystroke and every chip tap. Moved to Dispatchers.Default so
        // the heavy work happens off the main thread; only the final submitList (cheap) touches
        // UI. moviesFsFilterJob cancellation keeps a stale in-flight pass (from the previous
        // keystroke/chip) from clobbering a newer one once both finish.
        moviesFsFilterJob?.cancel()
        moviesFsFilterJob = lifecycleScope.launch {
            val genre = activeMoviesFsGenre
            val favoritesOnly = moviesFsFavoritesOnly
            val watchedOnly = moviesFsWatchedOnly
            val query = moviesFsSearchQuery
            val allowedCategoryIds = viewModel.vodCategories.value.map { it.categoryId }.toSet()
            val genreMap = if (genre != null) moviesFsCategoryGenreMap() else null
            val watchedIds = if (watchedOnly) viewModel.watchHistoryVod.value.map { it.streamId }.toSet() else null
            val becauseYouWatched = moviesFsBecauseYouWatched
            val recommendedIds = if (becauseYouWatched)
                viewModel.computeBecauseYouWatchedVod(viewModel.watchHistoryVod.value, list).map { it.streamId }.toSet()
            else null
            if (query.isNotBlank()) {
                // Search goes to the title indexes of every provider, not this list: the full
                // catalog can take a while to load, and other providers' movies aren't in it.
                // Results keep their best-match-first order; the chips still narrow them.
                // The filters go to the database with the search, so its cap never hides a match
                // they'd keep. Other providers are left out under Watched and Because You Watched
                // (the main provider's history) and a genre (the chips are the main provider's).
                val genreCategoryIds = if (genre != null) genreMap.orEmpty().filterValues { it == genre }.keys else null
                val categoryIds = when {
                    genreCategoryIds == null -> allowedCategoryIds.takeIf { it.isNotEmpty() }
                    allowedCategoryIds.isEmpty() -> genreCategoryIds
                    else -> genreCategoryIds intersect allowedCategoryIds
                }
                val filter = com.iptvapp.data.repository.XtreamRepository.MovieSearchFilter(
                    favoritesOnly = favoritesOnly,
                    categoryIds = categoryIds,
                    streamIds = when {
                        watchedOnly -> watchedIds.orEmpty()
                        becauseYouWatched -> recommendedIds.orEmpty()
                        else -> null
                    },
                    includeOtherProviders = !watchedOnly && !becauseYouWatched && genre == null
                )
                suspend fun list() {
                val hits = viewModel.searchMoviesEverywhere(query, filter)
                val tiles = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    val tiles = ArrayList<com.iptvapp.data.local.entities.VodEntity>()
                    for (hit in hits) when (hit) {
                        is GlobalSearchResult.Vod -> tiles += hit.entity
                        is GlobalSearchResult.MergedVod -> {
                            val m = hit.entity
                            tiles += com.iptvapp.data.local.entities.VodEntity(
                                streamId = moviesFsOtherId(m), name = m.name, streamIcon = m.streamIcon, categoryId = m.categoryId,
                                rating = m.rating, containerExtension = m.containerExtension, added = m.added,
                                isFavorite = m.isFavorite, watchedMs = m.watchedMs, durationMs = m.durationMs
                            )
                        }
                        else -> {}
                    }
                    tiles
                }
                tvVodPosterAdapter.submitList(tiles) { focusFirstPosterIfAsked(binding.tvRvMoviesFsGrid) }
                }
                list()
                if (!favoritesOnly && !watchedOnly && !becauseYouWatched && !viewModel.findOnRoost(query, movies = true).isEmpty) list()
                return@launch
            }
            val sorted = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                // viewModel.vod (list here) is every movie across every provider/category
                // unfiltered — viewModel.vodCategories, by contrast, already respects the
                // English-only-movies Settings toggle (see HomeViewModel.isEnglishCategory/
                // loadAll's englishOnlyMovies combine). Movies whose categoryId isn't in that
                // already-filtered set are foreign-language categories (e.g. "FR - ...",
                // "GR - ...") that were slipping through here even with the toggle on, since
                // this grid reads from the flat vod list instead of category-by-category like
                // the old sidebar Movies section did. "NF" (Netflix, a source label, not a
                // language) is unaffected since it's not one of isEnglishCategory's language
                // tokens to begin with.
                val languageFiltered = if (allowedCategoryIds.isEmpty()) list
                    else list.filter { it.categoryId in allowedCategoryIds }
                // Favorites/Watched/Because You Watched/genre are mutually exclusive (see
                // moviesFsFavoritesOnly's kdoc) — only one of these filters is ever active at a time.
                val favoritesFiltered = if (favoritesOnly) languageFiltered.filter { it.isFavorite } else languageFiltered
                val watchedFiltered = if (watchedOnly) favoritesFiltered.filter { it.streamId in (watchedIds ?: emptySet()) } else favoritesFiltered
                val recommendedFiltered = if (becauseYouWatched) watchedFiltered.filter { it.streamId in (recommendedIds ?: emptySet()) } else watchedFiltered
                val genreFiltered = if (genre == null) recommendedFiltered
                    else recommendedFiltered.filter { genreMap?.get(it.categoryId) == genre }
                if (becauseYouWatched) genreFiltered else viewModel.applyVodSort(genreFiltered)
            }
            tvVodPosterAdapter.submitList(sorted) { focusFirstPosterIfAsked(binding.tvRvMoviesFsGrid) }
        }
    }

    private fun updateMoviesFsGenreChips(list: List<com.iptvapp.data.local.entities.VodEntity>) {
        val cats = viewModel.vodCategories.value
        val genres = com.iptvapp.util.GenreBuckets.presentBuckets(cats.map { listOf(it.categoryName) })
        val byGroup = viewModel.loadsByGroup.value && cats.isNotEmpty()
        val openGroup = LibraryGroups.idOf(activeMoviesFsGenre)
        if (activeMoviesFsGenre != null && genres.none { it.equals(activeMoviesFsGenre, ignoreCase = true) } && !(byGroup && cats.any { it.categoryId == openGroup })) activeMoviesFsGenre = null
        // A click rebuilds every chip from scratch below (removeAllViews + fresh addView calls),
        // which destroys the View the user just clicked/focused — if nothing re-focuses the new
        // one afterward, Android's focus system falls back to the nearest other focusable (the
        // Back button, confirmed live), reading as "selecting a genre kicks focus away from the
        // chip row entirely." Remember whether the row itself had focus before the rebuild so it
        // can be restored after.
        val hadFocus = binding.tvGenreChipContainerFs.hasFocus()
        val container = binding.tvGenreChipContainerFs
        container.removeAllViews()
        var activeChip: View? = null
        val noSpecialFilter = !moviesFsFavoritesOnly && !moviesFsWatchedOnly && !moviesFsBecauseYouWatched && activeMoviesFsGenre == null
        val allChip = buildTvGenreChip("All", noSpecialFilter) {
            activeMoviesFsGenre = null
            moviesFsFavoritesOnly = false
            moviesFsWatchedOnly = false
            moviesFsBecauseYouWatched = false
            updateMoviesFsGenreChips(viewModel.vod.value)
            submitFilteredMoviesFs(viewModel.vod.value)
        }
        container.addView(allChip)
        if (noSpecialFilter) activeChip = allChip
        binding.tvMoviesGroupsNote.visibility = if (byGroup && noSpecialFilter) View.VISIBLE else View.GONE
        if (byGroup) {
            binding.tvMoviesGroupsNote.text = LibraryGroups.note(movies = true)
            // Roost's movies load by group: here one is chosen.
            val open = LibraryGroups.idOf(activeMoviesFsGenre) != null
            val groupsChip = buildTvGenreChip(LibraryGroups.chipLabel(activeMoviesFsGenre, cats), open) {
                LibraryGroups.pick(this, prefs, "vod", cats, viewModel.groupHeadings.value, activeMoviesFsGenre, viewModel.groupTitles.value["vod"].orEmpty()) { genre ->
                    activeMoviesFsGenre = genre
                    moviesFsFavoritesOnly = false
                    moviesFsWatchedOnly = false
                    moviesFsBecauseYouWatched = false
                    LibraryGroups.idOf(genre)?.let { viewModel.openGroup("vod", it) }
                    updateMoviesFsGenreChips(viewModel.vod.value)
                    submitFilteredMoviesFs(viewModel.vod.value)
                }
            }
            container.addView(groupsChip)
            if (open) activeChip = groupsChip
        }
        val favoritesChip = buildTvGenreChip("★ Favorites", moviesFsFavoritesOnly) {
            moviesFsFavoritesOnly = true
            moviesFsWatchedOnly = false
            moviesFsBecauseYouWatched = false
            activeMoviesFsGenre = null
            updateMoviesFsGenreChips(viewModel.vod.value)
            submitFilteredMoviesFs(viewModel.vod.value)
        }
        container.addView(favoritesChip)
        if (moviesFsFavoritesOnly) activeChip = favoritesChip
        if (viewModel.watchHistoryVod.value.isNotEmpty()) {
            val watchedChip = buildTvGenreChip("★ Watched", moviesFsWatchedOnly) {
                moviesFsWatchedOnly = true
                moviesFsFavoritesOnly = false
                moviesFsBecauseYouWatched = false
                activeMoviesFsGenre = null
                updateMoviesFsGenreChips(viewModel.vod.value)
                submitFilteredMoviesFs(viewModel.vod.value)
            }
            container.addView(watchedChip)
            if (moviesFsWatchedOnly) activeChip = watchedChip
            val recommended = viewModel.computeBecauseYouWatchedVod(viewModel.watchHistoryVod.value, viewModel.vod.value)
            if (recommended.isNotEmpty()) {
                val becauseYouWatchedChip = buildTvGenreChip("Because You Watched", moviesFsBecauseYouWatched) {
                    moviesFsBecauseYouWatched = true
                    moviesFsWatchedOnly = false
                    moviesFsFavoritesOnly = false
                    activeMoviesFsGenre = null
                    updateMoviesFsGenreChips(viewModel.vod.value)
                    submitFilteredMoviesFs(viewModel.vod.value)
                }
                container.addView(becauseYouWatchedChip)
                if (moviesFsBecauseYouWatched) activeChip = becauseYouWatchedChip
            } else {
                moviesFsBecauseYouWatched = false
            }
        } else {
            moviesFsWatchedOnly = false
            moviesFsBecauseYouWatched = false
        }
        for (genre in genres) {
            val selected = !moviesFsFavoritesOnly && !moviesFsWatchedOnly && !moviesFsBecauseYouWatched && activeMoviesFsGenre?.equals(genre, ignoreCase = true) == true
            val chip = buildTvGenreChip(genre, selected) {
                activeMoviesFsGenre = genre
                moviesFsFavoritesOnly = false
                moviesFsWatchedOnly = false
                moviesFsBecauseYouWatched = false
                updateMoviesFsGenreChips(viewModel.vod.value)
                submitFilteredMoviesFs(viewModel.vod.value)
            }
            container.addView(chip)
            if (selected) activeChip = chip
        }
        // XML's android:nextFocusDown can't target a dynamically-built child of
        // tvGenreChipContainerFs (only real, statically-declared view IDs work there) — wired
        // here instead, once the "All" chip (container.getChildAt(0)) actually exists. Without
        // this, Down from the search bar fell through to default focus search, which picked an
        // unrelated target (confirmed live: it jumped back up to the Back button) instead of
        // dropping into the chip row right below.
        allChip.id.let { firstChipId -> binding.tvEtMoviesFsSearch.nextFocusDownId = firstChipId }
        if (hadFocus) activeChip?.requestFocus()
    }

    // ── Series: full-screen Netflix-style browse (tvSeriesFullScreen) ─────────
    //
    // Exact mirror of the Movies full-screen block above — see its own kdoc for the full
    // rationale. One simplification: unlike Movies, viewModel.series is ALREADY English-only
    // filtered at the source (see HomeViewModel.loadAll's series-filtering combine, which
    // filters directly against getSeriesCategories() rather than needing a separate
    // categoryId cross-reference here), and genre bucketing works off each SeriesEntity's own
    // genre string field (comma-separated tags) instead of a category-name lookup — so there's
    // no seriesFsCategoryGenreMap equivalent to moviesFsCategoryGenreMap needed.
    private var activeSeriesFsGenre: String? = null
    private var seriesFsFavoritesOnly: Boolean = false
    // "Watched" chip — mirrors moviesFsWatchedOnly, backed by viewModel.watchHistoryEpisodes
    // (series with any episode >=95% watched) instead of favorited series. Same mutually
    // exclusive axis as Favorites/genre. Matches the phone Series tab's "Watched" filter chip
    // (HomeActivity.showWatchedSeriesOnly).
    private var seriesFsWatchedOnly: Boolean = false
    // "Because You Watched" chip — mirrors moviesFsBecauseYouWatched (see its kdoc), backed by
    // HomeViewModel.computeBecauseYouWatchedSeries (genre-bucket match against watch history).
    private var seriesFsBecauseYouWatched: Boolean = false
    private var seriesFsSearchQuery: String = ""
    private var seriesFsSearchDebounceJob: kotlinx.coroutines.Job? = null

    private fun setupSeriesFullScreen() {
        binding.tvBtnSeriesFsBack.setOnClickListener { hideSeriesFullScreen() }
        binding.tvBtnSeriesFsRefresh.setOnClickListener {
            binding.tvBtnSeriesFsRefresh.isEnabled = false
            binding.tvBtnSeriesFsRefresh.text = "…"
            viewModel.refreshSeries { message ->
                binding.tvBtnSeriesFsRefresh.isEnabled = true
                binding.tvBtnSeriesFsRefresh.text = "⟳"
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
        binding.tvBtnSeriesFsClearSearch.setOnClickListener {
            binding.tvEtSeriesFsSearch.setText("")
        }
        binding.tvBtnSeriesFsSearch.setOnClickListener { commitSeriesFsSearchNow() }
        binding.tvBtnSeriesFsSort.setOnClickListener { showTvSeriesSortDialog() }
        binding.tvEtSeriesFsSearch.setOnEditorActionListener { _, _, _ ->
            submitFromKeyboard(binding.tvEtSeriesFsSearch)
            commitSeriesFsSearchNow(); true
        }
        binding.tvEtSeriesFsSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = s.toString()
                binding.tvBtnSeriesFsClearSearch.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                if (q.length < 2) {
                    seriesFsSearchDebounceJob?.cancel()
                    seriesFsSearchQuery = ""
                    submitFilteredSeriesFs(viewModel.series.value)
                    return
                }
                seriesFsSearchDebounceJob?.cancel()
                seriesFsSearchDebounceJob = lifecycleScope.launch {
                    kotlinx.coroutines.delay(200)
                    seriesFsSearchQuery = q
                    submitFilteredSeriesFs(viewModel.series.value)
                }
            }
        })
    }

    private fun commitSeriesFsSearchNow() {
        seriesFsSearchDebounceJob?.cancel()
        seriesFsSearchQuery = binding.tvEtSeriesFsSearch.text.toString()
        submitFilteredSeriesFs(viewModel.series.value)
    }

    private fun showSeriesFullScreen() {
        viewModel.ensureSeriesCatalog()
        binding.tvMainContent.visibility = View.GONE
        binding.tvSeriesFullScreen.visibility = View.VISIBLE
        // See showMoviesFullScreen's identical call for why.
        miniPlayer?.pause()
        val initial = viewModel.series.value
        updateSeriesFsGenreChips(initial)
        if (cinematic) { focusFirstPoster = true; cineBar?.focus() }
        submitFilteredSeriesFs(initial)
        if (!cinematic) binding.tvEtSeriesFsSearch.requestFocus()
    }

    private fun hideSeriesFullScreen() {
        binding.tvSeriesFullScreen.visibility = View.GONE
        binding.tvMainContent.visibility = View.VISIBLE
        binding.tvEtSeriesFsSearch.setText("")
        seriesFsSearchQuery = ""
        // See hideMoviesFullScreen's identical logic for both of these.
        if (cineLands()) { showHome(); return }
        resumeMini()
        showBareSidebar()
    }

    private var seriesFsFilterJob: kotlinx.coroutines.Job? = null

    private fun submitFilteredSeriesFs(list: List<com.iptvapp.data.local.entities.SeriesEntity>) {
        seriesFsFilterJob?.cancel()
        seriesFsFilterJob = lifecycleScope.launch {
            val genre = activeSeriesFsGenre
            val favoritesOnly = seriesFsFavoritesOnly
            val watchedOnly = seriesFsWatchedOnly
            val query = seriesFsSearchQuery
            val watchedIds = if (watchedOnly) viewModel.watchHistoryEpisodes.value.map { it.seriesId }.toSet() else null
            val becauseYouWatched = seriesFsBecauseYouWatched
            val recommendedIds = if (becauseYouWatched) viewModel.computeBecauseYouWatchedSeries().map { it.seriesId }.toSet() else null
            suspend fun submit(list: List<com.iptvapp.data.local.entities.SeriesEntity>, onRoost: Set<Int>) {
            val sorted = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val favoritesFiltered = if (favoritesOnly) list.filter { it.isFavorite } else list
                val watchedFiltered = if (watchedOnly) favoritesFiltered.filter { it.seriesId in (watchedIds ?: emptySet()) } else favoritesFiltered
                val recommendedFiltered = if (becauseYouWatched) watchedFiltered.filter { it.seriesId in (recommendedIds ?: emptySet()) } else watchedFiltered
                val genreFiltered = if (genre == null) recommendedFiltered
                    else LibraryGroups.idOf(genre)?.let { id -> recommendedFiltered.filter { it.categoryId == id } }
                        ?: recommendedFiltered.filter { genre in com.iptvapp.util.GenreBuckets.bucketsFor(it.genre?.split(",").orEmpty()) }
                val searchFiltered = if (query.isBlank()) genreFiltered
                    else genreFiltered.filter { it.name.contains(query, ignoreCase = true) || it.seriesId in onRoost }
                if (becauseYouWatched) searchFiltered else viewModel.applySeriesSort(searchFiltered)
            }
            tvSeriesPosterAdapter.submitList(sorted) { focusFirstPosterIfAsked(binding.tvRvSeriesFsGrid) }
            }
            submit(list, emptySet())
            if (query.isBlank() || favoritesOnly || watchedOnly || becauseYouWatched) return@launch
            // What Roost finds is stored, and the list that comes with it is filtered here again.
            val found = viewModel.findOnRoost(query, series = true).series[-1].orEmpty()
            if (found.isNotEmpty()) submit(viewModel.series.value, found.toSet())
        }
    }

    private fun updateSeriesFsGenreChips(list: List<com.iptvapp.data.local.entities.SeriesEntity>) {
        val genres = com.iptvapp.util.GenreBuckets.presentBuckets(list.map { it.genre?.split(",").orEmpty() })
        val groups = if (viewModel.loadsByGroup.value) viewModel.seriesGroups.value else emptyList()
        val openGroup = LibraryGroups.idOf(activeSeriesFsGenre)
        if (activeSeriesFsGenre != null && genres.none { it.equals(activeSeriesFsGenre, ignoreCase = true) } && groups.none { it.categoryId == openGroup }) activeSeriesFsGenre = null
        val hadFocus = binding.tvGenreChipContainerFsSeries.hasFocus()
        val container = binding.tvGenreChipContainerFsSeries
        container.removeAllViews()
        var activeChip: View? = null
        val noSpecialFilter = !seriesFsFavoritesOnly && !seriesFsWatchedOnly && !seriesFsBecauseYouWatched && activeSeriesFsGenre == null
        val allChip = buildTvGenreChip("All", noSpecialFilter) {
            activeSeriesFsGenre = null
            seriesFsFavoritesOnly = false
            seriesFsWatchedOnly = false
            seriesFsBecauseYouWatched = false
            updateSeriesFsGenreChips(viewModel.series.value)
            submitFilteredSeriesFs(viewModel.series.value)
        }
        container.addView(allChip)
        if (noSpecialFilter) activeChip = allChip
        binding.tvSeriesGroupsNote.visibility = if (groups.isNotEmpty() && noSpecialFilter) View.VISIBLE else View.GONE
        if (groups.isNotEmpty()) {
            binding.tvSeriesGroupsNote.text = LibraryGroups.note(movies = false)
            val open = LibraryGroups.idOf(activeSeriesFsGenre) != null
            val groupsChip = buildTvGenreChip(LibraryGroups.chipLabel(activeSeriesFsGenre, groups), open) {
                LibraryGroups.pick(this, prefs, "series", groups, viewModel.groupHeadings.value, activeSeriesFsGenre, viewModel.groupTitles.value["series"].orEmpty()) { genre ->
                    activeSeriesFsGenre = genre
                    seriesFsFavoritesOnly = false
                    seriesFsWatchedOnly = false
                    seriesFsBecauseYouWatched = false
                    LibraryGroups.idOf(genre)?.let { viewModel.openGroup("series", it) }
                    updateSeriesFsGenreChips(viewModel.series.value)
                    submitFilteredSeriesFs(viewModel.series.value)
                }
            }
            container.addView(groupsChip)
            if (open) activeChip = groupsChip
        }
        val favoritesChip = buildTvGenreChip("★ Favorites", seriesFsFavoritesOnly) {
            seriesFsFavoritesOnly = true
            seriesFsWatchedOnly = false
            seriesFsBecauseYouWatched = false
            activeSeriesFsGenre = null
            updateSeriesFsGenreChips(viewModel.series.value)
            submitFilteredSeriesFs(viewModel.series.value)
        }
        container.addView(favoritesChip)
        if (seriesFsFavoritesOnly) activeChip = favoritesChip
        if (viewModel.watchHistoryEpisodes.value.isNotEmpty()) {
            val watchedChip = buildTvGenreChip("Watched", seriesFsWatchedOnly) {
                seriesFsWatchedOnly = true
                seriesFsFavoritesOnly = false
                seriesFsBecauseYouWatched = false
                activeSeriesFsGenre = null
                updateSeriesFsGenreChips(viewModel.series.value)
                submitFilteredSeriesFs(viewModel.series.value)
            }
            container.addView(watchedChip)
            if (seriesFsWatchedOnly) activeChip = watchedChip
            if (viewModel.computeBecauseYouWatchedSeries().isNotEmpty()) {
                val becauseYouWatchedChip = buildTvGenreChip("Because You Watched", seriesFsBecauseYouWatched) {
                    seriesFsBecauseYouWatched = true
                    seriesFsWatchedOnly = false
                    seriesFsFavoritesOnly = false
                    activeSeriesFsGenre = null
                    updateSeriesFsGenreChips(viewModel.series.value)
                    submitFilteredSeriesFs(viewModel.series.value)
                }
                container.addView(becauseYouWatchedChip)
                if (seriesFsBecauseYouWatched) activeChip = becauseYouWatchedChip
            } else {
                seriesFsBecauseYouWatched = false
            }
        } else {
            seriesFsWatchedOnly = false
            seriesFsBecauseYouWatched = false
        }
        for (genre in genres) {
            val selected = !seriesFsFavoritesOnly && !seriesFsWatchedOnly && !seriesFsBecauseYouWatched && activeSeriesFsGenre?.equals(genre, ignoreCase = true) == true
            val chip = buildTvGenreChip(genre, selected) {
                activeSeriesFsGenre = genre
                seriesFsFavoritesOnly = false
                seriesFsWatchedOnly = false
                seriesFsBecauseYouWatched = false
                updateSeriesFsGenreChips(viewModel.series.value)
                submitFilteredSeriesFs(viewModel.series.value)
            }
            container.addView(chip)
            if (selected) activeChip = chip
        }
        allChip.id.let { firstChipId -> binding.tvEtSeriesFsSearch.nextFocusDownId = firstChipId }
        if (hadFocus) activeChip?.requestFocus()
    }

    private fun showSeries() {
        setContentAdapter(seriesAdapter, isGrid = false)
        updateTvSeriesGenreChips(viewModel.series.value)
        submitFilteredTvSeries(viewModel.series.value)
    }

    private fun submitFilteredTvSeries(list: List<com.iptvapp.data.local.entities.SeriesEntity>) {
        val genre = activeTvSeriesGenre
        val filtered = if (genre == null) list
            else list.filter { genre in com.iptvapp.util.GenreBuckets.bucketsFor(it.genre?.split(",").orEmpty()) }
        seriesAdapter.submitPlainList(viewModel.applySeriesSort(filtered))
    }

    // ── Genre folder chips (Series/Movies) — same bucketing GenreBuckets provides on phone ──

    private var activeTvSeriesGenre: String? = null
    private var activeTvVodGenre: String? = null

    private fun submitFilteredTvVodCategories(cats: List<com.iptvapp.data.local.entities.CategoryEntity>) {
        val genre = activeTvVodGenre
        val filtered = if (genre == null) cats
            else cats.filter { genre in com.iptvapp.util.GenreBuckets.bucketsFor(listOf(it.categoryName)) }
        categoryAdapter.submitList(filtered)
        if (filtered.isNotEmpty()) viewModel.selectVodCategory(filtered.first().categoryId)
    }

    private fun updateTvSeriesGenreChips(list: List<com.iptvapp.data.local.entities.SeriesEntity>) {
        val genres = com.iptvapp.util.GenreBuckets.presentBuckets(list.map { it.genre?.split(",").orEmpty() })
        if (genres.isEmpty()) { binding.tvGenreChipScroll.visibility = View.GONE; return }
        if (activeTvSeriesGenre != null && genres.none { it.equals(activeTvSeriesGenre, ignoreCase = true) }) activeTvSeriesGenre = null
        binding.tvGenreChipScroll.visibility = View.VISIBLE
        val container = binding.tvGenreChipContainer
        container.removeAllViews()
        container.addView(buildTvGenreChip("All", activeTvSeriesGenre == null) {
            activeTvSeriesGenre = null
            updateTvSeriesGenreChips(viewModel.series.value)
            submitFilteredTvSeries(viewModel.series.value)
        })
        for (genre in genres) {
            container.addView(buildTvGenreChip(genre, activeTvSeriesGenre?.equals(genre, ignoreCase = true) == true) {
                activeTvSeriesGenre = genre
                updateTvSeriesGenreChips(viewModel.series.value)
                submitFilteredTvSeries(viewModel.series.value)
            })
        }
    }

    private fun updateTvVodGenreChips(cats: List<com.iptvapp.data.local.entities.CategoryEntity>) {
        val genres = com.iptvapp.util.GenreBuckets.presentBuckets(cats.map { listOf(it.categoryName) })
        if (genres.isEmpty()) { binding.tvGenreChipScroll.visibility = View.GONE; return }
        if (activeTvVodGenre != null && genres.none { it.equals(activeTvVodGenre, ignoreCase = true) }) activeTvVodGenre = null
        binding.tvGenreChipScroll.visibility = View.VISIBLE
        val container = binding.tvGenreChipContainer
        container.removeAllViews()
        container.addView(buildTvGenreChip("All", activeTvVodGenre == null) {
            activeTvVodGenre = null
            updateTvVodGenreChips(viewModel.vodCategories.value)
            submitFilteredTvVodCategories(viewModel.vodCategories.value)
        })
        for (genre in genres) {
            container.addView(buildTvGenreChip(genre, activeTvVodGenre?.equals(genre, ignoreCase = true) == true) {
                activeTvVodGenre = genre
                updateTvVodGenreChips(viewModel.vodCategories.value)
                submitFilteredTvVodCategories(viewModel.vodCategories.value)
            })
        }
    }

    private fun buildTvGenreChip(label: String, selected: Boolean, onClick: () -> Unit): View {
        return android.widget.Button(this).apply {
            // Generated IDs let code elsewhere (see updateMoviesFsGenreChips's nextFocusDownId
            // wiring) target a specific dynamically-built chip — these buttons have no static
            // XML id to reference otherwise.
            id = View.generateViewId()
            text = label
            textSize = 12f
            isAllCaps = false
            // isSelected drives the drawable's state_selected branch — the same persistent
            // left-accent-bar + tint treatment the sidebar's active section uses
            // (TvHomeActivity.selectSection), so a chosen genre reads as clearly "on" even once
            // D-pad focus moves elsewhere, not just a slightly brighter text color. Built via
            // TvAccentHelper (not the static tv_sidebar_focus drawable resource) so the accent
            // bar/tint actually matches the user's chosen accent color from Settings, same as
            // every sidebar button already does — sharing the static resource would leave every
            // genre chip hardcoded blue regardless of theme.
            isSelected = selected
            paintSectionLabel(this, selected)
            background = com.iptvapp.util.TvAccentHelper.buildFocusDrawable(this@TvHomeActivity, currentAccent, currentAccentEnd)
            if (cinematic) {
                textSize = 14f
                com.iptvapp.ui.cinematic.CineStyle(this@TvHomeActivity, prefs.baseThemeNow(), com.iptvapp.util.RackAccent.Accent(currentAccent, currentAccentEnd)).chip(this, selected)
            }
            setPadding(28, 0, 28, 0)
            layoutParams = android.view.ViewGroup.MarginLayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                (36 * resources.displayMetrics.density).toInt()
            ).also { it.marginEnd = (8 * resources.displayMetrics.density).toInt() }
            setOnClickListener { onClick() }
        }
    }

    // ── Search ───────────────────────────────────────────────────────────────

    private fun setupSearch() {
        binding.tvEtSearch.setOnEditorActionListener { _, _, _ ->
            // Close the (full-screen, on Fire TV) keyboard so the results can be reached.
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(binding.tvEtSearch.windowToken, 0)
            dispatchSearch(binding.tvEtSearch.text.toString()); true
        }
        binding.tvEtSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                // Many TV soft keyboards commit typed characters straight through the
                // InputConnection without ever generating a KeyEvent, so dispatchKeyEvent's
                // idle-timer reset (which only sees real key events) never fires while typing
                // that way — the panel could still collapse mid-search. TextWatcher fires
                // regardless of how the text got there, so reset the timer here too.
                if (navState != NavState.SIDEBAR) scheduleTvAutoCollapse()
                val q = s.toString()
                binding.tvBtnClearSearch.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                if (q.length >= 2 || q.isEmpty()) {
                    searchDebounceJob?.cancel()
                    searchDebounceJob = lifecycleScope.launch {
                        delay(300)
                        dispatchSearch(q)
                    }
                }
            }
        })
        binding.tvBtnClearSearch.setOnClickListener {
            binding.tvEtSearch.setText("")
            binding.tvEtSearch.clearFocus()
        }
    }

    private fun dispatchSearch(query: String) {
        when (currentSection) {
            Section.MOVIES -> viewModel.searchVod(query)
            Section.SERIES -> viewModel.searchSeries(query)
            Section.PROVIDERS -> {
                if (query.isBlank()) {
                    showMergedChannelsPanel()
                } else {
                    viewModel.searchMergedChannels(query)
                    setContentAdapter(mergedChannelAdapter, isGrid = false)
                    showChannelPanel("SEARCH RESULTS")
                }
            }
            else -> viewModel.searchChannels(query)
        }
    }

    // ── ViewModel observers ──────────────────────────────────────────────────

    private fun observeViewModel() {
        lifecycleScope.launch {
            viewModel.whatsOnNow.collect { entries ->
                tvWhatsOnNowAdapter.submitList(entries)
                // Per explicit request: show on every section (not just Favorites) whenever the
                // normal sidebar/panel view is showing, hide only once the mini player goes
                // fullscreen on idle. miniPlayerExpanded (the true idle-fullscreen flag) is the
                // right gate here — NavState.SIDEBAR/CATEGORIES/CHANNELS are all "sidebar shown"
                // states (SIDEBAR just means "at rest on the bare nav list", not hidden), so
                // navState itself was the wrong signal for this and got fixed in v6.28 for the
                // narrower Favorites-only behavior that request predates.
                // Home shows On Now as a row instead. Cinematic gives the room to the picture; the
                // list is still behind a long press on Guide.
                if (miniPlayerExpanded || homeShowing || cinematic) {
                    binding.tvWhatsOnNowContainer.visibility = View.GONE
                    return@collect
                }
                binding.tvWhatsOnNowContainer.visibility = if (entries.isNotEmpty()) View.VISIBLE else View.GONE
            }
        }
        lifecycleScope.launch {
            viewModel.channelLoadError.collect { msg -> Toast.makeText(this@TvHomeActivity, msg, Toast.LENGTH_LONG).show() }
        }
        lifecycleScope.launch {
            viewModel.loading.collect { isLoading ->
                binding.tvProgressBar.visibility = if (isLoading) View.VISIBLE else View.GONE
                if (!isLoading) binding.tvRvContent.visibility = View.VISIBLE
            }
        }
        lifecycleScope.launch {
            viewModel.providersDownCount.collect { downCount -> updateProvidersHealthBadge(downCount) }
        }
        lifecycleScope.launch {
            viewModel.groupHeadings.collect { categoryAdapter.submitHeadings(it) }
        }
        lifecycleScope.launch {
            viewModel.liveCategories.collect { cats ->
                if (currentSection == Section.LIVE) categoryAdapter.submitList(cats)
            }
        }
        lifecycleScope.launch {
            viewModel.favoriteLiveCategories.collect { favs ->
                categoryAdapter.submitFavoriteCategoryIds(favs.map { it.categoryId }.toSet())
                if (currentSection == Section.CATEGORIES) {
                    categoryAdapter.submitList(favs)
                    if (favs.isNotEmpty()) viewModel.selectFavCategory(favs.first().categoryId)
                    else channelAdapter.submitList(emptyList())
                }
                updateSidebarLabel(binding.btnTvCategories, "CATEGORIES", favs.size)
            }
        }
        // Sidebar item counts (Favorites/Categories) — independent of currentSection so the
        // count stays current even while looking at a different section, unlike the two
        // collectors above whose submitList()/adapter work is gated on being the active section.
        lifecycleScope.launch {
            viewModel.combinedFavorites.collect { favs ->
                updateSidebarLabel(binding.btnTvFavorites, "FAVORITES", favs.size)
            }
        }
        lifecycleScope.launch {
            viewModel.channels.collect { channels ->
                if (currentSection == Section.MOVIES || currentSection == Section.SERIES) return@collect
                if (binding.tvRvContent.adapter !== channelAdapter) return@collect

                val focusedChild = binding.tvRvContent.focusedChild
                val focusedPos = if (focusedChild != null)
                    binding.tvRvContent.getChildAdapterPosition(focusedChild) else -1
                val wantFocus = pendingContentFocus
                if (wantFocus) pendingContentFocus = false

                channelAdapter.submitList(channels) {
                    if (focusedPos >= 0) focusAdapterPositionRetrying(binding.tvRvContent, focusedPos)
                    else if (wantFocus) focusAdapterPositionRetrying(binding.tvRvContent, 0)
                }
                // Home tops up its own channels. This list is the open live category.
                if (!homeShowing) viewModel.loadEpgForChannels(channels)
            }
        }
        lifecycleScope.launch {
            viewModel.combinedFavorites.collect { favoritesRaw ->
                if (currentSection != Section.FAVORITES) return@collect
                if (binding.tvRvContent.adapter !== combinedFavoriteAdapter) return@collect
                // Underlying Flow always emits every favorite unfiltered; apply the active
                // genre filter here too so a later re-emission (background sync, health check)
                // doesn't silently overwrite showFavoriteGenreChannels()'s filtered submission.
                updateFavoriteGenreChips(favoritesRaw)
                val favorites = genreFilterFavorites(activeFavoriteGenre, favoritesRaw)

                val focusedChild = binding.tvRvContent.focusedChild
                val focusedPos = if (focusedChild != null)
                    binding.tvRvContent.getChildAdapterPosition(focusedChild) else -1
                val wantFocus = pendingContentFocus
                if (wantFocus) pendingContentFocus = false

                combinedFavoriteAdapter.submitList(favorites) {
                    if (focusedPos >= 0) focusAdapterPositionRetrying(binding.tvRvContent, focusedPos)
                    else if (wantFocus) focusAdapterPositionRetrying(binding.tvRvContent, 0)
                }
                viewModel.loadEpgForChannels(favorites.mapNotNull { (it as? CombinedFavorite.Primary)?.channel })
                viewModel.loadEpgForMergedChannels(favorites.mapNotNull { (it as? CombinedFavorite.Merged)?.channel })
            }
        }
        lifecycleScope.launch {
            viewModel.vod.collect {
                // Movies is the full-screen browse grid now (tvMoviesFullScreen, see
                // showMoviesFullScreen) — re-filter+resubmit on every emission the same way
                // submitFilteredMoviesFs already does for genre/search changes, so a background
                // catalog refresh or a favorite/watch-progress change updates the grid live.
                if (currentSection == Section.MOVIES) submitFilteredMoviesFs(it)
            }
        }
        lifecycleScope.launch {
            viewModel.vodCategories.collect {
                if (currentSection == Section.MOVIES) updateMoviesFsGenreChips(viewModel.vod.value)
            }
        }
        // The Groups chip of a server that loads by group, once it's known to be one.
        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(viewModel.loadsByGroup, viewModel.seriesGroups) { on, _ -> on }.collect {
                if (currentSection == Section.MOVIES) updateMoviesFsGenreChips(viewModel.vod.value)
                if (currentSection == Section.SERIES) updateSeriesFsGenreChips(viewModel.series.value)
            }
        }
        lifecycleScope.launch {
            viewModel.series.collect {
                // Series is the full-screen browse grid now (tvSeriesFullScreen, see
                // showSeriesFullScreen) — the old sidebar-list branch below is unreachable via
                // selectSection anymore (Section.SERIES always routes to showSeriesFullScreen)
                // but left in place since nothing else references currentSection == SERIES in a
                // way that would make it actively wrong to keep.
                //
                // updateSeriesFsGenreChips was previously only ever called from
                // showSeriesFullScreen's own initial call and from inside the chip click
                // handlers — if viewModel.series was still empty at that exact moment (cold-boot
                // load race, same shape as Movies' vod/vodCategories race), presentBuckets on an
                // empty list found no genres and the chip row was left permanently stuck on just
                // All/Favorites, with nothing ever rebuilding it once the real data arrived
                // (confirmed live: only All and Favorites showed, no Comedy/Drama/etc.). Movies
                // has an equivalent vodCategories.collect{} observer for exactly this reason —
                // Series never got one.
                if (currentSection == Section.SERIES) {
                    updateSeriesFsGenreChips(it)
                    submitFilteredSeriesFs(it)
                }
            }
        }
        // Watched History — keeps the "★ Watched"/"Watched" chip (and its filtered results, if
        // currently selected) live as movies/episodes cross the 95% completion threshold during
        // playback, same "re-derive on every emission" shape as vodCategories/series above.
        lifecycleScope.launch {
            viewModel.watchHistoryVod.collect {
                if (currentSection == Section.MOVIES) {
                    updateMoviesFsGenreChips(viewModel.vod.value)
                    submitFilteredMoviesFs(viewModel.vod.value)
                }
            }
        }
        lifecycleScope.launch {
            viewModel.watchHistoryEpisodes.collect {
                if (currentSection == Section.SERIES) {
                    updateSeriesFsGenreChips(viewModel.series.value)
                    submitFilteredSeriesFs(viewModel.series.value)
                }
            }
        }
        // combinedFavoriteAdapter's EPG/health maps are string-keyed ("primary:<id>" or
        // "<serverIndex>:<id>") to cover both sources at once — each collector below only owns
        // its half of the key space, so re-derive the union from both StateFlows' latest values
        // rather than trying to patch just the changed half in isolation.
        fun republishCombinedEpgText() {
            val merged = viewModel.channelEpgText.value.mapKeys { (id, _) -> "primary:$id" } + viewModel.mergedEpgText.value
            combinedFavoriteAdapter.submitEpgText(merged)
        }
        fun republishCombinedEpgNextText() {
            combinedFavoriteAdapter.submitEpgNextText(viewModel.channelEpgNextText.value.mapKeys { (id, _) -> "primary:$id" })
        }
        fun republishCombinedHealth() {
            val merged = viewModel.channelHealth.value.mapKeys { (id, _) -> "primary:$id" } + viewModel.mergedHealth.value
            combinedFavoriteAdapter.submitHealth(merged)
        }
        lifecycleScope.launch {
            viewModel.currentlyPlayingStreamId.collect {
                channelAdapter.setCurrentlyPlayingStreamId(it)
                // A live primary channel takes over the combined highlight; streamId == -1 just
                // means "not a primary channel right now" — don't clobber a merged channel's
                // highlight in that case (see currentMiniCombinedFavoriteId kdoc).
                if (it >= 0) {
                    currentMiniCombinedFavoriteId = "primary:$it"
                    combinedFavoriteAdapter.setCurrentlyPlayingId(currentMiniCombinedFavoriteId)
                }
            }
        }
        lifecycleScope.launch {
            viewModel.channelEpgText.collect { channelAdapter.submitEpgText(it); republishCombinedEpgText() }
        }
        lifecycleScope.launch {
            viewModel.channelEpgNextText.collect { channelAdapter.submitEpgNextText(it); republishCombinedEpgNextText() }
        }
        lifecycleScope.launch {
            viewModel.channelEpgProgress.collect { channelAdapter.submitEpgProgress(it) }
        }
        lifecycleScope.launch {
            viewModel.channelHealth.collect { channelAdapter.submitHealth(it); republishCombinedHealth() }
        }
        lifecycleScope.launch {
            viewModel.syncProgress.collect { progress ->
                if (currentSection != Section.PROVIDERS || progress == null) {
                    binding.tvProvidersSyncProgressContainer.visibility = View.GONE
                    return@collect
                }
                binding.tvProvidersSyncProgressContainer.visibility = View.VISIBLE
                binding.tvProvidersSyncStatus.text = progress.first
                binding.tvProvidersSyncProgressBar.progress = progress.second
            }
        }
        // Same syncProgress source, but NOT section-gated — HomeViewModel.loadAll()'s cold-start
        // VOD/series sync (and any stale-cache background refresh) fires regardless of which
        // section the user is on, so this overlay stays visible from Live/Movies/Series/etc, not
        // just Providers. See tvGlobalSyncProgressContainer's layout kdoc for the full reasoning.
        lifecycleScope.launch {
            viewModel.syncProgress.collect { progress ->
                if (progress == null) {
                    binding.tvGlobalSyncProgressContainer.visibility = View.GONE
                    return@collect
                }
                binding.tvGlobalSyncProgressContainer.visibility = View.VISIBLE
                binding.tvGlobalSyncStatus.text = progress.first
                binding.tvGlobalSyncProgressBar.progress = progress.second
            }
        }
        lifecycleScope.launch {
            viewModel.mergedChannels.collect {
                if (currentSection == Section.PROVIDERS && providersMode == ProvidersMode.CHANNELS) {
                    // Previously a plain submitList with no focus preservation at all — favoriting
                    // a channel (or any other re-emission of this Flow, e.g. the periodic health
                    // check) re-diffs the list and RecyclerView doesn't keep D-pad focus pinned
                    // to the same row across that swap on its own, so the cursor visibly jumped
                    // (usually to wherever default focus search happened to land) on every tap.
                    // Same capture-before/restore-after pattern the primary channel/favorites
                    // collectors above already use.
                    val focusedChild = binding.tvRvContent.focusedChild
                    val focusedPos = if (focusedChild != null)
                        binding.tvRvContent.getChildAdapterPosition(focusedChild) else -1
                    mergedChannelAdapter.submitList(it) {
                        if (focusedPos >= 0) focusAdapterPositionRetrying(binding.tvRvContent, focusedPos)
                    }
                    viewModel.loadEpgForMergedChannels(it)
                }
            }
        }
        lifecycleScope.launch {
            viewModel.mergedVod.collect {
                if (currentSection == Section.PROVIDERS && providersMode == ProvidersMode.MOVIES) {
                    val focusedChild = binding.tvRvContent.focusedChild
                    val focusedPos = if (focusedChild != null)
                        binding.tvRvContent.getChildAdapterPosition(focusedChild) else -1
                    mergedVodAdapter.submitPlainList(it) {
                        if (focusedPos >= 0) focusAdapterPositionRetrying(binding.tvRvContent, focusedPos)
                    }
                }
            }
        }
        lifecycleScope.launch {
            viewModel.mergedSeries.collect {
                if (currentSection == Section.PROVIDERS && providersMode == ProvidersMode.SERIES) {
                    val focusedChild = binding.tvRvContent.focusedChild
                    val focusedPos = if (focusedChild != null)
                        binding.tvRvContent.getChildAdapterPosition(focusedChild) else -1
                    mergedSeriesAdapter.submitPlainList(it) {
                        if (focusedPos >= 0) focusAdapterPositionRetrying(binding.tvRvContent, focusedPos)
                    }
                }
            }
        }
        lifecycleScope.launch {
            viewModel.mergedEpgText.collect { mergedChannelAdapter.submitEpgText(it); republishCombinedEpgText() }
        }
        lifecycleScope.launch {
            viewModel.mergedHealth.collect { mergedChannelAdapter.submitHealth(it); republishCombinedHealth() }
        }
        lifecycleScope.launch {
            viewModel.vodCategories.collect {
                if (currentSection == Section.MOVIES) {
                    updateTvVodGenreChips(it)
                    submitFilteredTvVodCategories(it)
                }
            }
        }
        lifecycleScope.launch {
            viewModel.externalPlayer.collect { externalPlayerChoice = it }
        }
        lifecycleScope.launch {
            viewModel.preWarmOnFocus.collect { preWarmEnabled = it }
        }
        // TV home-screen row. Built from every primary favorite in the database — it used to read
        // whatever list was on screen (one category, search results), which dropped favorites
        // from other categories off the row — and published again whenever a favorite is added,
        // removed, renamed or re-iconned, the login changes, or a stale card asks for it. An
        // empty list clears the row. Not while a refresh is running, same as before.
        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(
                viewModel.launcherFavorites(),
                prefs.credentials,
                viewModel.loading,
                launcherRepublish
            ) { _, _, isLoading, tick ->
                if (isLoading) null
                else {
                    // The two flows above only say when to publish. What is published comes from
                    // one reading of favorites + login taken together, so mid-switch the old
                    // provider's favorites are never signed with the new provider's login.
                    val (favorites, creds) = viewModel.launcherFavoritesWithLogin()
                    LauncherLinks.entriesFor(
                        applicationContext, favorites.take(TvHomeChannelPublisher.MAX_PROGRAMS), creds
                    ) to tick
                }
            }
                .filterNotNull()
                .distinctUntilChanged()
                .collect { (entries, _) ->
                    com.iptvapp.tv.TvHomeIntegration.request()
                }
        }
    }

    /** The guide opens as its own screen (EpgTimelineActivity), which reads it for itself. Reading all of it
     * here as well was the biggest piece of work at every start. What is left is topping a guide that
     * has run out up from the provider, for Sports, search and alerts, once the first screen is up. */
    private fun topUpGuideLater() {
        lifecycleScope.launch {
            delay(45_000)
            viewModel.loadGuide()
        }
    }


    /** Android's default focus search can fail to find the next/previous item while fast
     * D-pad scrolling outruns RecyclerView's layout of not-yet-created views — the same
     * failure mode already fixed for the EPG guide. When that happens it doesn't just stop;
     * it escapes the RecyclerView entirely and lands on the nearest focusable view outside
     * it (the back button above the list), which then requires scrolling back down into the
     * list to recover — repeating every time the same layout race reoccurs. Moving focus by
     * adapter position explicitly, the same fix used for the guide, sidesteps the race
     * entirely instead of depending on whichever views happen to be attached at that instant. */
    /** Returns true if it moved focus within the list — false means the caller should let the
     * key event fall through to default focus search instead of swallowing it. Previously this
     * always consumed the key even at the top row, which meant Up could never escape the list
     * to reach the genre chips, search box, or Back button above it. */
    private fun moveChannelListFocus(up: Boolean): Boolean {
        val rv = binding.tvRvContent
        val focusedDescendant = rv.findFocus() ?: return false
        // getChildAdapterPosition requires a direct child of the RecyclerView — findFocus()
        // can return a nested view inside the row (e.g. a favorite-star button), which throws
        // IllegalArgumentException instead of just failing gracefully. Walk up to the actual
        // item view first.
        var itemView: View? = focusedDescendant
        while (itemView != null && itemView.parent !== rv) {
            itemView = itemView.parent as? View
        }
        val focused = itemView ?: return false
        val pos = rv.getChildAdapterPosition(focused)
        if (pos == RecyclerView.NO_POSITION) return false
        val itemCount = rv.adapter?.itemCount ?: 0
        val target = if (up) pos - 1 else pos + 1
        if (target < 0 || target >= itemCount) return false
        val holder = rv.findViewHolderForAdapterPosition(target)
        if (holder != null) {
            holder.itemView.requestFocus()
        } else {
            rv.scrollToPosition(target)
            rv.post { rv.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus() }
        }
        return true
    }

    /** Explicit escape hatch to the header row above whichever panel is open (genre chips if
     * visible, else the search box, else that panel's own Back button) — deep in a long
     * channel list, relying on Android's default focus search to climb all the way back up
     * there via Up presses was unreliable, and there was no faster way to reach search/refresh/
     * Back than repeatedly pressing Up. Bound to D-pad Left as a direct shortcut, and also used
     * to make Up reliably escape the list instead of just being swallowed at the top row. */
    private fun refreshCurrentProvidersMode() {
        when (providersMode) {
            ProvidersMode.CHANNELS -> {
                viewModel.refreshMergedChannels()
                Toast.makeText(this, "Refreshing all providers…", Toast.LENGTH_SHORT).show()
            }
            ProvidersMode.MOVIES -> {
                viewModel.refreshMergedVod()
                Toast.makeText(this, "Refreshing all providers' movies…", Toast.LENGTH_SHORT).show()
            }
            ProvidersMode.SERIES -> {
                viewModel.refreshMergedSeries()
                Toast.makeText(this, "Refreshing all providers' series…", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun isProvidersModeRowFocused(): Boolean =
        binding.tvBtnProvidersModeChannels.hasFocus() ||
        binding.tvBtnProvidersModeMovies.hasFocus() ||
        binding.tvBtnProvidersModeSeries.hasFocus() ||
        binding.tvBtnProvidersModeRefresh.hasFocus()

    private fun isTvBulkSelectBarFocused(): Boolean =
        binding.tvBtnBulkSelectAll.hasFocus() ||
        binding.tvBtnBulkSelectDone.hasFocus() ||
        binding.tvBtnBulkSelectHide.hasFocus() ||
        binding.tvBtnBulkSelectCancel.hasFocus()

    // Shared by both the Left key (pressed from within a category/channel list) and the Back key
    // — drills up one level: a channel list returns to the sidebar if it came from the Guide
    // panel, or to the category list it was drilled from (Providers' 3-level server->category->
    // channels drill, or Favorites/Movies/Series' 2-level equivalents), otherwise to the sidebar;
    // a category list (top of a drill, e.g. the Providers server picker) always returns to the
    // sidebar.
    private fun goBackOneLevel() {
        when (navState) {
            NavState.CHANNELS -> {
                if (binding.tvGuidePanel.visibility == View.VISIBLE) {
                    showSidebar()
                } else if (navHasCategoryStep) {
                    showCategoryPanel(binding.tvCatTitle.text.toString())
                } else {
                    showSidebar()
                }
            }
            // Providers > Channels is a genuine 3-level drill (provider picker -> that provider's
            // categories -> channels), but both the provider picker AND a specific provider's
            // category list render through the same showCategoryPanel("PROVIDERS")/CATEGORIES
            // state — the only signal telling them apart is whether a server is still selected.
            // Without this check, going back from a provider's own category list skipped straight
            // past the provider picker to the sidebar, silently collapsing what should be 3 steps
            // into 2. Movies/Series' own 3-level drills have the identical shape.
            NavState.CATEGORIES -> {
                if (currentSection != Section.PROVIDERS) {
                    showSidebar()
                } else when (providersMode) {
                    ProvidersMode.CHANNELS -> if (viewModel.selectedMergedServerIndex != null) showMergedChannelsPanelFromTop() else showSidebar()
                    ProvidersMode.MOVIES -> if (viewModel.selectedMergedVodServerIndex != null) showMergedVodPanel() else showSidebar()
                    ProvidersMode.SERIES -> if (viewModel.selectedMergedSeriesServerIndex != null) showMergedSeriesPanel() else showSidebar()
                }
            }
            NavState.SIDEBAR -> {}
        }
    }

    private fun focusTopOfPanel() {
        when {
            binding.tvGuidePanel.visibility == View.VISIBLE -> binding.tvBtnGuideBack.requestFocus()
            binding.tvChanPanel.visibility == View.VISIBLE -> {
                if (binding.tvGenreChipScroll.visibility == View.VISIBLE && binding.tvGenreChipContainer.childCount > 0) {
                    binding.tvGenreChipContainer.getChildAt(0).requestFocus()
                } else {
                    binding.tvEtSearch.requestFocus()
                }
            }
            binding.tvCatPanel.visibility == View.VISIBLE -> binding.tvBtnCatBack.requestFocus()
        }
    }

    /** Brings the just-selected channel's row into view in the EPG guide, so you can see
     * what it's playing without having to manually scroll the right panel to find it. */
    private fun scrollGuideToChannel(streamId: Int) {
        val idx = epgGuideAdapter.currentList.indexOfFirst { it.streamId == streamId }
        if (idx >= 0) {
            binding.tvRvEpgGuide.smoothScrollToPosition(idx)
        }
    }


    private fun observeSidebarVisibility() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Each switch also has to agree with Customize Sidebar (applySidebar). An open
                // section switched off moves to Live, or the first section still in the sidebar.
                launch {
                    viewModel.showMovies.collect { show ->
                        sidebarMoviesOn = show
                        applySidebar()
                        if (!show && currentSection == Section.MOVIES) openStandIn(binding.btnTvLive)
                    }
                }
                launch {
                    viewModel.showSeries.collect { show ->
                        sidebarSeriesOn = show
                        applySidebar()
                        if (!show && currentSection == Section.SERIES) openStandIn(binding.btnTvLive)
                    }
                }
                launch {
                    // Settings, off by default: the merged Providers screen is for more than one provider.
                    viewModel.showProviders.collect { show ->
                        sidebarProvidersOn = show
                        applySidebar()
                        if (!show && currentSection == Section.PROVIDERS) openStandIn(binding.btnTvLive)
                    }
                }
            }
        }
    }

    // ── Player launcher ──────────────────────────────────────────────────────

    private fun openPlayer(
        url: String,
        title: String,
        streamId: Int,
        streamIds: IntArray = viewModel.channels.value.map { it.streamId }.toIntArray(),
        isVod: Boolean = false,
        resumeMs: Long = 0L,
        serverIndex: Int = -1,
        mergedStreamId: Int = -1,
        catchupStartSec: Long = 0L,
        catchupDurationMin: Int = 0,
        catchupChannelName: String = "",
        zapFromStreamId: Int = -1
    ) {
        if (externalPlayerChoice != "internal") {
            launchExternalPlayer(url, title, externalPlayerChoice)
            return
        }
        // Pressed again before the player is on screen: it is on its way. Another channel: that one instead.
        val now = android.os.SystemClock.elapsedRealtime()
        val live = !isVod && catchupDurationMin == 0
        if (live && now - playerOpenedAtMs < com.iptvapp.ui.player.StreamSlot.OPENS_WITHIN_MS) {
            if (url == playerOpenedUrl) return
            PlayerActivity.overtake(playerOpenedAtMs)
        }
        miniPlayer?.stop()
        miniPlayer?.clearMediaItems()
        openPlayerJob?.cancel()
        openPlayerJob = lifecycleScope.launch {
            // Live TV opens now, and waits there for the small player's stream to be gone (StreamSlot).
            if (live) { playerOpenedAtMs = now; playerOpenedUrl = url } else delay(1200)
            playerLauncher.launch(Intent(this@TvHomeActivity, PlayerActivity::class.java).apply {
                if (live) putExtra(com.iptvapp.ui.player.EXTRA_PRESSED_AT, now)
                putExtra("stream_url", url)
                putExtra("stream_title", title)
                putExtra("stream_id", streamId)
                putExtra("stream_ids", streamIds)
                com.iptvapp.ui.channel.ChannelNumberBadge.keysOf(binding.tvRvContent.adapter, prefs.lcnModeNow())?.let {
                    putExtra(com.iptvapp.ui.channel.ChannelNumberBadge.EXTRA_SEQUENTIAL_TOKEN, com.iptvapp.ui.channel.ChannelNumberBadge.remember(it))
                }
                putExtra("is_vod", isVod)
                putExtra("resume_ms", resumeMs)
                putExtra("server_index", serverIndex)
                putExtra("merged_stream_id", mergedStreamId)
                putExtra(
                    "zap_from_stream_id",
                    if (zapFromStreamId != -1) zapFromStreamId
                    else miniSubstitution?.takeIf { it.first == streamId }?.second ?: -1
                )
                if (catchupDurationMin > 0) {
                    putExtra("catchup_start_sec", catchupStartSec)
                    putExtra("catchup_duration_min", catchupDurationMin)
                    putExtra("catchup_channel_name", catchupChannelName)
                }
            })
        }
    }

    // TV equivalent of HomeActivity.showMoveToFolderDialog — TV's merged-channel long-press
    // dialog never offered this, unlike phone's showMergedChannelActionsMenu.
    private fun showMoveToFolderDialog(channel: com.iptvapp.data.local.entities.MergedChannelEntity) {
        showMoveToFolderDialog("Move \"${channel.name}\" to", onCancel = {}) { folderId ->
            viewModel.setMergedChannelFolder(channel, folderId)
            Toast.makeText(this, "Moved", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showMoveToFolderDialog(title: String, onCancel: () -> Unit, onPicked: (Int?) -> Unit) {
        val folders = viewModel.favoriteFolders.value
        val labels = mutableListOf("Unsorted") + folders.map { it.name } + "+ New Folder"
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(labels.toTypedArray()) { _, i ->
                when (i) {
                    0 -> onPicked(null)
                    labels.size - 1 -> {
                        val et = android.widget.EditText(this).apply { hint = "Folder name" }
                        androidx.appcompat.app.AlertDialog.Builder(this)
                            .setTitle("New Folder")
                            .setView(et)
                            .setPositiveButton("Create") { _, _ ->
                                val name = et.text.toString().trim()
                                if (name.isNotEmpty()) {
                                    lifecycleScope.launch {
                                        val newId = viewModel.createFavoriteFolderAndGetId(name)
                                        onPicked(newId)
                                    }
                                }
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    else -> onPicked(folders[i - 1].id)
                }
            }
            .setNegativeButton("Cancel") { _, _ -> onCancel() }
            .show()
    }

    // TV equivalent of HomeActivity.showChannelActionsMenuDialog — the long-press menu used to
    // jump straight to the reminder flow (showTvReminderDialog), with no way to bulk-select
    // favorites, hide a channel, or see similar channels on TV at all.
    private fun showTvChannelActionsMenu(channel: ChannelEntity) {
        // Any main-provider channel can be given its own number (Settings → Channel Numbers).
        val editNumber = channel.customNum?.let { getString(com.iptvapp.R.string.lcn_edit_action_with, it) }
            ?: getString(com.iptvapp.R.string.lcn_edit_action)
        val options = mutableListOf(
            "Set Reminder",
            TopFavoritesMenu.label(-1, channel.streamId),
            if (bulkSelectedIds.contains(channel.streamId)) "Deselect (bulk)" else "Select (bulk add to favorites)",
            "Hide Channel",
            "Channels Like This",
            HomeActivity.ALL_SOURCES
        )
        options.add(editNumber)
        if (bulkSelectMode && bulkSelectedIds.isNotEmpty()) {
            options.add(0, "✓ Hide ${bulkSelectedIds.size} selected")
            options.add(0, "✓ Add ${bulkSelectedIds.size} selected to favorites")
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(channel.name)
            .setItems(options.toTypedArray()) { _, i ->
                when {
                    options[i] == HomeActivity.ALL_SOURCES ->
                        com.iptvapp.ui.player.ChannelSourcesDialog.show(this, homeRepository, channel.name, smartChannels, currentFocus, -1, channel.streamId) { u, t, s, si, m -> openPlayer(u, t, s, serverIndex = si, mergedStreamId = m) }
                    options[i] == "Set Reminder" -> showTvReminderDialog(channel)
                    options[i] == TopFavoritesMenu.ADD || options[i] == TopFavoritesMenu.REMOVE ->
                        TopFavoritesMenu.toggle(this, prefs, -1, channel.streamId, channel.name)
                    options[i] == editNumber ->
                        com.iptvapp.ui.channel.ChannelNumberDialog.show(this, channel, homeRepository)
                    options[i] == "Select (bulk add to favorites)" -> {
                        bulkSelectMode = true
                        bulkSelectedIds.add(channel.streamId)
                        channelAdapter.submitBulkSelection(bulkSelectedIds.toSet())
                        Toast.makeText(this, "${bulkSelectedIds.size} selected — select more, or wait to add them", Toast.LENGTH_SHORT).show()
                        bulkSelectHandler.removeCallbacks(bulkSelectIdleRunnable)
                        bulkSelectHandler.postDelayed(bulkSelectIdleRunnable, 3000)
                        updateTvBulkSelectUi()
                    }
                    options[i] == "Deselect (bulk)" -> {
                        bulkSelectedIds.remove(channel.streamId)
                        channelAdapter.submitBulkSelection(bulkSelectedIds.toSet())
                        if (bulkSelectedIds.isEmpty()) {
                            bulkSelectMode = false
                            bulkSelectHandler.removeCallbacks(bulkSelectIdleRunnable)
                        }
                        updateTvBulkSelectUi()
                    }
                    options[i] == "Hide Channel" -> {
                        viewModel.hideChannel(channel.streamId)
                        Toast.makeText(this, "${channel.name} hidden. Unhide in Settings → Channels & Guide.", Toast.LENGTH_SHORT).show()
                    }
                    options[i] == "Channels Like This" -> showTvSimilarChannelsSheet(channel)
                    else -> if (options[i].startsWith("✓ Add")) {
                        bulkSelectHandler.removeCallbacks(bulkSelectIdleRunnable)
                        viewModel.bulkAddFavorites(bulkSelectedIds.toList())
                        Toast.makeText(this, "Added ${bulkSelectedIds.size} channels to favorites", Toast.LENGTH_SHORT).show()
                        clearTvBulkSelection()
                    } else if (options[i].startsWith("✓ Hide")) {
                        bulkSelectHandler.removeCallbacks(bulkSelectIdleRunnable)
                        val count = bulkSelectedIds.size
                        viewModel.bulkHideChannels(bulkSelectedIds.toList())
                        Toast.makeText(this, "$count channels hidden", Toast.LENGTH_SHORT).show()
                        clearTvBulkSelection()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showTvSimilarChannelsSheet(channel: ChannelEntity) {
        viewModel.loadSimilarChannels(channel)
        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@TvHomeActivity)
        }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Channels like ${channel.name}")
            .setView(rv)
            .setNegativeButton("Close") { _, _ -> viewModel.clearSimilarChannels() }
            .create()
        val similarAdapter = ChannelAdapter(
            onChannelClick = { similar ->
                dialog.dismiss()
                viewModel.clearSimilarChannels()
                lifecycleScope.launch { playInMiniPlayer(similar) }
            },
            onFavoriteClick = { similar -> viewModel.toggleChannelFavorite(similar.streamId) }
        )
        rv.adapter = similarAdapter
        val list = lifecycleScope.launch { viewModel.similarChannels.collect { similarAdapter.submitList(it) } }
        dialog.setOnDismissListener { list.cancel() }
        dialog.show()
    }

    // TV equivalents of HomeActivity's showWhatsOnNow/showUpNextTicker/showContinueSeriesTicker —
    // phone-only long-press tickers with no TV trigger at all. Triggered by long-pressing the
    // Guide/Series sidebar buttons instead of a tab (TV has no tabs) — see setupSidebar.
    private fun showTvWhatsOnNow() {
        val channels = viewModel.channels.value.ifEmpty { return }
        val epgTextMap = viewModel.channelEpgText.value
        val epgProgressMap = viewModel.channelEpgProgress.value
        val withProgram = channels.filter { epgTextMap[it.streamId]?.isNotBlank() == true }.ifEmpty { channels }
        val inflater = layoutInflater
        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@TvHomeActivity)
            setPadding(0, 8, 0, 8)
        }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("What's On Now")
            .setView(rv)
            .setNegativeButton("Close", null)
            .create()
        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            inner class VH(val v: View) : RecyclerView.ViewHolder(v)
            override fun getItemCount() = withProgram.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
                VH(inflater.inflate(com.iptvapp.R.layout.item_whats_on, parent, false))
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val ch = withProgram[position]
                val v = holder.itemView
                v.findViewById<android.widget.TextView>(com.iptvapp.R.id.tvWonChannel).text = ch.name
                v.findViewById<android.widget.TextView>(com.iptvapp.R.id.tvWonProgram).text = epgTextMap[ch.streamId] ?: ""
                val progress = epgProgressMap[ch.streamId] ?: 0
                val pb = v.findViewById<android.widget.ProgressBar>(com.iptvapp.R.id.pbWonProgress)
                pb.progress = progress
                pb.visibility = if (progress > 0) View.VISIBLE else View.INVISIBLE
                com.bumptech.glide.Glide.with(v)
                    .load(ch.streamIcon)
                    .placeholder(com.iptvapp.R.drawable.ph_channel)
                    .into(v.findViewById(com.iptvapp.R.id.ivWonLogo))
                v.setOnClickListener {
                    dialog.dismiss()
                    // Was just playInMiniPlayer + dismiss — matches phone's What's On Now fix:
                    // also jump the sidebar to Favorites and scroll/focus the picked channel
                    // there, instead of leaving you on whatever section you were on with no way
                    // to see it land anywhere. currentMiniCombinedFavoriteId set first since
                    // showFavoriteGenreChannels' scroll-to-current-channel logic reads it.
                    currentMiniCombinedFavoriteId = "primary:${ch.streamId}"
                    lifecycleScope.launch {
                        playInMiniPlayer(ch)
                        viewModel.markChannelWatched(ch.streamId)
                        viewModel.setCurrentlyPlaying(ch.streamId)
                    }
                    selectSection(Section.FAVORITES)
                }
            }
        }
        rv.adapter = adapter
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            (resources.displayMetrics.heightPixels * 0.75).toInt()
        )
    }

    private fun showTvUpNextTicker() {
        lifecycleScope.launch {
            val entries = viewModel.getUpNextTicker()
            if (entries.isEmpty()) {
                Toast.makeText(this@TvHomeActivity, "No upcoming EPG data for your favorites", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())
            val inflater = layoutInflater
            val rv = RecyclerView(this@TvHomeActivity).apply {
                layoutManager = LinearLayoutManager(this@TvHomeActivity)
                setPadding(0, 8, 0, 8)
            }
            val dialog = androidx.appcompat.app.AlertDialog.Builder(this@TvHomeActivity)
                .setTitle("Up Next — Favorites")
                .setView(rv)
                .setNegativeButton("Close", null)
                .create()
            val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                inner class VH(val v: View) : RecyclerView.ViewHolder(v)
                override fun getItemCount() = entries.size
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
                    VH(inflater.inflate(com.iptvapp.R.layout.item_whats_on, parent, false))
                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                    val entry = entries[position]
                    val v = holder.itemView
                    v.findViewById<android.widget.TextView>(com.iptvapp.R.id.tvWonChannel).text = entry.channel.name
                    v.findViewById<android.widget.TextView>(com.iptvapp.R.id.tvWonProgram).text =
                        "${timeFmt.format(Date(entry.startTimestamp))} · ${entry.title}"
                    v.findViewById<android.widget.ProgressBar>(com.iptvapp.R.id.pbWonProgress).visibility = View.INVISIBLE
                    com.bumptech.glide.Glide.with(v)
                        .load(entry.channel.streamIcon)
                        .placeholder(com.iptvapp.R.drawable.ph_channel)
                        .into(v.findViewById(com.iptvapp.R.id.ivWonLogo))
                    v.setOnClickListener {
                        dialog.dismiss()
                        lifecycleScope.launch {
                            playInMiniPlayer(entry.channel)
                            viewModel.markChannelWatched(entry.channel.streamId)
                            viewModel.setCurrentlyPlaying(entry.channel.streamId)
                        }
                    }
                }
            }
            rv.adapter = adapter
            dialog.show()
            dialog.window?.setLayout(
                (resources.displayMetrics.widthPixels * 0.92).toInt(),
                (resources.displayMetrics.heightPixels * 0.75).toInt()
            )
        }
    }

    private fun showTvContinueSeriesTicker() {
        lifecycleScope.launch {
            val entries = viewModel.getContinueSeriesTicker()
            if (entries.isEmpty()) {
                Toast.makeText(this@TvHomeActivity, "No in-progress series yet", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val inflater = layoutInflater
            val rv = RecyclerView(this@TvHomeActivity).apply {
                layoutManager = LinearLayoutManager(this@TvHomeActivity)
                setPadding(0, 8, 0, 8)
            }
            val dialog = androidx.appcompat.app.AlertDialog.Builder(this@TvHomeActivity)
                .setTitle("Continue Watching")
                .setView(rv)
                .setNegativeButton("Close", null)
                .create()
            val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                inner class VH(val v: View) : RecyclerView.ViewHolder(v)
                override fun getItemCount() = entries.size
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
                    VH(inflater.inflate(com.iptvapp.R.layout.item_whats_on, parent, false))
                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                    val entry = entries[position]
                    val v = holder.itemView
                    v.findViewById<android.widget.TextView>(com.iptvapp.R.id.tvWonChannel).text = entry.series.name
                    v.findViewById<android.widget.TextView>(com.iptvapp.R.id.tvWonProgram).text =
                        "S${entry.nextSeason}E${entry.nextEpisode} — ${entry.nextEpisodeTitle}"
                    v.findViewById<android.widget.ProgressBar>(com.iptvapp.R.id.pbWonProgress).visibility = View.INVISIBLE
                    com.bumptech.glide.Glide.with(v)
                        .load(entry.series.cover)
                        .placeholder(com.iptvapp.R.drawable.ph_channel)
                        .into(v.findViewById(com.iptvapp.R.id.ivWonLogo))
                    v.setOnClickListener {
                        dialog.dismiss()
                        lifecycleScope.launch {
                            val url = viewModel.getSeriesEpisodeUrl(entry.episodeId, entry.containerExtension)
                            startActivity(Intent(this@TvHomeActivity, PlayerActivity::class.java).apply {
                                putExtra("stream_url", url)
                                putExtra("stream_title", "S${entry.nextSeason}E${entry.nextEpisode} ${entry.nextEpisodeTitle}")
                                putExtra("stream_id", entry.episodeId.hashCode())
                                putExtra("is_vod", true)
                                putExtra("series_id", entry.series.seriesId)
                                putExtra("series_name", entry.series.name)
                                putExtra("season_num", entry.nextSeason)
                                putExtra("episode_num", entry.nextEpisode)
                                putExtra("sync_episode_id", entry.episodeId)
                                putExtra("resume_ms", entry.resumeMs)
                            })
                        }
                    }
                }
            }
            rv.adapter = adapter
            dialog.show()
            dialog.window?.setLayout(
                (resources.displayMetrics.widthPixels * 0.92).toInt(),
                (resources.displayMetrics.heightPixels * 0.75).toInt()
            )
        }
    }

    // Reminders/recording scheduling only exist for primary-provider channels today
    // (ChannelTimerScheduler/RecordingSchedulerActivity have no serverIndex concept, same
    // reasoning as the phone Guide's GuideAdapter.showTimerDialog) — a merged/secondary-provider
    // row just gets the Remind Me option via row.programs directly (no getUpcomingEpg() call,
    // since that DAO query is primary-channels-only; GuideRow already carries the programs).
    private fun showTvReminderDialogForRow(row: com.iptvapp.ui.guide.GuideRow) {
        val primaryChannel = row.channel
        if (primaryChannel != null) {
            showTvReminderDialog(primaryChannel)
            return
        }
        val nowMs = System.currentTimeMillis()
        fun toMs(ts: Long) = if (ts < 100_000_000_000L) ts * 1000L else ts
        val upcoming = row.programs.filter { toMs(it.startTimestamp) > nowMs }.sortedBy { it.startTimestamp }
        if (upcoming.isEmpty()) {
            Toast.makeText(this, "No upcoming guide data for ${row.name}", Toast.LENGTH_SHORT).show()
            return
        }
        val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
        val labels = upcoming.map { epg ->
            val startMs = toMs(epg.startTimestamp)
            val minUntil = ((startMs - nowMs) / 60000).coerceAtLeast(0)
            val timeStr = if (minUntil == 0L) "Now" else "in ${minUntil}min"
            "${epg.title} (${fmt.format(Date(startMs))} — $timeStr)"
        }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Remind me — ${row.name}")
            .setItems(labels) { _, i ->
                val epg = upcoming[i]
                val startMs = toMs(epg.startTimestamp)
                ChannelTimerScheduler.schedule(this, row.streamId, row.name, epg.title, startMs, row.serverIndex)
                Toast.makeText(this, "Reminder set for ${fmt.format(Date(startMs))}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun showTvReminderDialog(channel: ChannelEntity) {
        lifecycleScope.launch {
            val epgList = try {
                viewModel.getUpcomingEpg(channel.streamId)
            } catch (e: Exception) { com.iptvapp.util.rethrowIfCancelled(e); emptyList() }

            if (epgList.isEmpty()) {
                val options = arrayOf("In 15 minutes", "In 30 minutes", "In 1 hour", "In 2 hours")
                val deltas = longArrayOf(15 * 60 * 1000L, 30 * 60 * 1000L, 60 * 60 * 1000L, 120 * 60 * 1000L)
                androidx.appcompat.app.AlertDialog.Builder(this@TvHomeActivity)
                    .setTitle("Remind me about ${channel.name}")
                    .setItems(options) { _, i ->
                        val startMs = System.currentTimeMillis() + deltas[i]
                        showTvReminderOrRecordChoice(channel, channel.name, startMs, 60 * 60_000L, options[i])
                    }
                    .setNegativeButton("Cancel", null).show()
                return@launch
            }

            val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
            val labels = epgList.map { epg ->
                val startMs = if (epg.startTimestamp > 1_000_000_000_000L) epg.startTimestamp else epg.startTimestamp * 1000L
                val minUntil = ((startMs - System.currentTimeMillis()) / 60000).coerceAtLeast(0)
                val timeStr = if (minUntil == 0L) "Now" else "in ${minUntil}min"
                "${epg.title} (${fmt.format(Date(startMs))} — $timeStr)"
            }.toTypedArray()

            androidx.appcompat.app.AlertDialog.Builder(this@TvHomeActivity)
                .setTitle("Remind me — ${channel.name}")
                .setItems(labels) { _, i ->
                    val epg = epgList[i]
                    val startMs = if (epg.startTimestamp > 1_000_000_000_000L) epg.startTimestamp else epg.startTimestamp * 1000L
                    val stopMs = if (epg.stopTimestamp > 1_000_000_000_000L) epg.stopTimestamp else epg.stopTimestamp * 1000L
                    val durationMs = (stopMs - startMs).takeIf { it > 0 } ?: 60 * 60_000L
                    showTvReminderOrRecordChoice(channel, epg.title, startMs, durationMs, epg.title)
                }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private fun showTvReminderOrRecordChoice(
        channel: ChannelEntity, programTitle: String, startMs: Long, durationMs: Long, label: String
    ) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(programTitle)
            .setItems(arrayOf("Remind Me", "Record This")) { _, which ->
                when (which) {
                    0 -> {
                        ChannelTimerScheduler.schedule(this, channel.streamId, channel.name, programTitle, startMs)
                        Toast.makeText(this, "Reminder set for $label", Toast.LENGTH_SHORT).show()
                    }
                    1 -> startActivity(Intent(this, com.iptvapp.ui.recordings.RecordingSchedulerActivity::class.java).apply {
                        putExtra(com.iptvapp.ui.recordings.RecordingSchedulerActivity.EXTRA_PREFILL_STREAM_ID, channel.streamId)
                        putExtra(com.iptvapp.ui.recordings.RecordingSchedulerActivity.EXTRA_PREFILL_START_MS, startMs)
                        putExtra(com.iptvapp.ui.recordings.RecordingSchedulerActivity.EXTRA_PREFILL_DURATION_MS, durationMs)
                    })
                }
            }
            .show()
    }

    private fun launchExternalPlayer(url: String, title: String, player: String) {
        val base = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(android.net.Uri.parse(url), "video/*")
            putExtra("title", title)
        }
        val pkg = when (player) {
            "vlc"      -> "org.videolan.vlc"
            "mxplayer" -> "com.mxtech.videoplayer.ad"
            else       -> null
        }
        try {
            startActivity(if (pkg != null) Intent(base).setPackage(pkg) else base)
        } catch (e: android.content.ActivityNotFoundException) {
            try { startActivity(base) } catch (_: android.content.ActivityNotFoundException) {
                Toast.makeText(this, "No video player found", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
