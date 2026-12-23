package com.iptvapp.ui.series

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.appcompat.app.AlertDialog
import com.bumptech.glide.Glide
import com.google.android.material.tabs.TabLayout
import com.iptvapp.R
import com.iptvapp.data.api.Episode
import com.iptvapp.data.local.entities.DownloadStatus
import com.iptvapp.data.local.entities.DownloadType
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.databinding.ActivitySeriesDetailBinding
import com.iptvapp.databinding.ItemEpisodeBinding
import com.iptvapp.download.DownloadRepository
import com.iptvapp.ui.player.PlayerActivity
import com.iptvapp.util.Resource
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import javax.inject.Inject

@AndroidEntryPoint
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class SeriesDetailActivity : com.iptvapp.ui.MktvActivity() {

    companion object {
        /** Optional: the season and episode number to open on (an episode picked in search). */
        const val EXTRA_FOCUS_SEASON = "focus_season"
        const val EXTRA_FOCUS_EPISODE = "focus_episode"
    }

    private lateinit var binding: ActivitySeriesDetailBinding
    private lateinit var episodeAdapter: EpisodeAdapter

    @Inject lateinit var repository: XtreamRepository
    @Inject lateinit var prefs: com.iptvapp.data.local.PreferencesManager
    @Inject lateinit var db: com.iptvapp.data.local.IptvDatabase
    @Inject lateinit var downloadRepository: DownloadRepository

    private var allEpisodes: Map<String, List<Episode>> = emptyMap()
    private var currentSeasonEpisodes: List<Episode> = emptyList()
    private var seriesNameField: String = ""
    private var seriesIdField: Int = -1
    // Set only when opened from the Providers tab's Series-mode browse (a merged/secondary
    // provider's series, see MergedSeriesEntity) — null means "primary provider", matching the
    // same sentinel convention MergedChannelEntity/MergedVodEntity call sites use elsewhere.
    // Episode data is fetched from THIS server instead of the primary one when set, and watched/
    // resume tracking is skipped entirely (episode_watched has no serverIndex column — same
    // scope decision already made for merged VOD's resume progress).
    private var serverIndexField: Int? = null
    // (season, episode) pairs marked watched — currently only ever populated by a Trakt
    // history sync-back, since the app has no other way yet to know about episodes watched
    // outside itself (or before this device's own play history began).
    private var watchedEpisodes: Set<Pair<Int, Int>> = emptySet()
    // Cinematic's page: its picture, and how far each episode was watched (0-100).
    private var cine: com.iptvapp.ui.cinematic.CineDetail? = null
    private var episodePercent: Map<Pair<Int, Int>, Int> = emptyMap()
    // Finished here (>= 95% played, as getRecentlyCompletedEpisodes counts it) or marked watched:
    // Play on TV skips these to send the next episode.
    private var finishedEpisodes: Set<Pair<Int, Int>> = emptySet()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeriesDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Studio Rack look (v6.85): season tabs and the loading spinner in the user's accent (the
        // tab underline as a gradient for a gradient accent). (Shield too since v6.87.)
        lifecycleScope.launch {
            val accent = com.iptvapp.util.RackAccent.load(prefs)
            // The layout's tabIndicatorColor would tint the gradient back to one color; clear it first.
            binding.tabSeasons.setSelectedTabIndicatorColor(android.graphics.Color.TRANSPARENT)
            binding.tabSeasons.setSelectedTabIndicator(android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, accent.stops
            ))
            binding.tabSeasons.setTabTextColors(getColor(com.iptvapp.R.color.rack_text_muted), accent.start)
            binding.progressBar.indeterminateTintList = android.content.res.ColorStateList.valueOf(accent.start)
        }
        // Targeting SDK 35 (Android 15+) makes edge-to-edge content mandatory — the season
        // tab row was drawing underneath the status bar with nothing pushing it down,
        // making the tabs behind the status bar/notification area untappable. Pad the top
        // of the season tabs by exactly the system bar inset instead of guessing a fixed
        // dp value that wouldn't match every device/notch.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            // Grow the row's height by the inset (rather than just padding within its fixed
            // 48dp), so the tabs themselves keep their full tappable height below the
            // status bar instead of being squeezed into whatever's left over.
            // A phone's page has its picture under the bars and keeps itself clear of them (CineDetail).
            if (com.iptvapp.ui.cinematic.CinePhone.on(this)) return@setOnApplyWindowInsetsListener insets
            if (binding.cineDetailBackdrop != null) {
                // Cinematic's tabs are half way down the page: the page itself keeps clear of the bars.
                (binding.seriesInfoPanel.parent as View).updatePadding(top = resources.getDimensionPixelSize(com.iptvapp.R.dimen.cine_detail_top) + bars.top, bottom = bars.bottom, left = bars.left, right = bars.right)
                return@setOnApplyWindowInsetsListener insets
            }
            binding.tabSeasons.updatePadding(top = bars.top)
            binding.tabSeasons.updateLayoutParams<ViewGroup.LayoutParams> {
                height = (48 * resources.displayMetrics.density).toInt() + bars.top
            }
            insets
        }

        val seriesId = intent.getIntExtra("series_id", -1)
        seriesIdField = seriesId
        serverIndexField = intent.getIntExtra("server_index", -1).takeIf { it != -1 }
        val seriesName = intent.getStringExtra("series_name") ?: ""
        seriesNameField = seriesName
        val seriesCover = intent.getStringExtra("series_cover")
        val seriesGenre = intent.getStringExtra("series_genre")
        val seriesRating = intent.getStringExtra("series_rating")
        val seriesPlot = intent.getStringExtra("series_plot")

        binding.tvSeriesTitle.text = seriesName
        binding.tvSeriesGenre.text = seriesGenre ?: ""
        binding.tvSeriesRating.text = if (!seriesRating.isNullOrBlank()) "★ $seriesRating" else ""
        binding.tvSeriesPlot.text = seriesPlot ?: ""
        Glide.with(binding.ivSeriesCover).load(seriesCover)
            .placeholder(com.iptvapp.R.drawable.ph_poster)
            .into(binding.ivSeriesCover)

        cine = com.iptvapp.ui.cinematic.CineDetail.of(binding.cineDetailBackdrop, binding.cineDetailScrim, prefs, seriesCover)
        binding.btnBack.setOnClickListener { finish() }
        // The whole story on a tap, on a phone in Cinematic.
        if (com.iptvapp.ui.cinematic.CinePhone.on(this)) {
            binding.tvSeriesPlot.setOnClickListener { binding.tvSeriesPlot.maxLines = if (binding.tvSeriesPlot.maxLines == 3) 40 else 3 }
            binding.cineDetailBar?.setBackgroundColor(getColor(com.iptvapp.R.color.rack_bg))
        }
        binding.btnPlayOnTv.setOnClickListener {
            lifecycleScope.launch {
                // Read progress now, not at page open: an episode may have just been finished here.
                if (serverIndexField == null && seriesIdField != -1) {
                    finishedEpisodes = finishedEpisodesOf(db.episodeWatchedDao().getForSeries(seriesIdField))
                }
                fun unfinished(e: Episode) = (e.season to e.episodeNum) !in finishedEpisodes
                // This season's next episode, else the first unfinished one in a later season, else a replay.
                val season = currentSeasonEpisodes.firstOrNull()?.season
                val nextEp = currentSeasonEpisodes.firstOrNull(::unfinished)
                    ?: allEpisodes.values.flatten()
                        .filter { season != null && it.season > season && unfinished(it) }
                        .minWithOrNull(compareBy<Episode>({ it.season }, { it.episodeNum }))
                    ?: currentSeasonEpisodes.firstOrNull()
                if (nextEp != null) {
                    flingEpisodeToTv(nextEp)
                } else {
                    android.widget.Toast.makeText(this@SeriesDetailActivity, "No episode available to play", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
        // See loadFavoriteState's kdoc — no favorite wiring exists yet for a merged/secondary
        // provider's series, so the button is hidden rather than left visible-but-broken (no
        // click listener at all) for that case.
        binding.btnFavorite.visibility = if (serverIndexField != null) View.GONE else View.VISIBLE

        episodeAdapter = EpisodeAdapter { episode ->
            launchEpisode(episode)
        }
        binding.rvEpisodes.layoutManager = LinearLayoutManager(this)
        binding.rvEpisodes.adapter = episodeAdapter

        if (seriesId != -1) {
            loadSeriesInfo(seriesId)
            loadFavoriteState(seriesId)
        }
    }

    // No favorite toggle for a merged/secondary-provider series yet — MergedSeriesEntity's
    // favorite flow lives entirely under Providers' own Series mode (see
    // MergedSeriesDao.setFavorite), separate from this primary-provider seriesId lookup, and
    // wiring both here would need a real serverIndex-aware favorite check to avoid silently
    // toggling the wrong row. Scoped to primary series only for now, same boundary
    // serverIndexField already draws for resume/watched tracking elsewhere in this file.
    private fun loadFavoriteState(seriesId: Int) {
        if (serverIndexField != null) return
        lifecycleScope.launch {
            val series = repository.getSeriesById(seriesId) ?: return@launch
            renderFavoriteButton(series.isFavorite)
            binding.btnFavorite.setOnClickListener {
                lifecycleScope.launch {
                    val current = repository.getSeriesById(seriesId) ?: return@launch
                    repository.setSeriesFavorite(seriesId, !current.isFavorite)
                    renderFavoriteButton(!current.isFavorite)
                }
            }
        }
    }

    private fun renderFavoriteButton(isFavorite: Boolean) {
        binding.btnFavorite.text = if (isFavorite) "★  Remove from Favorites" else "☆  Add to Favorites"
    }

    private fun finishedEpisodesOf(rows: Collection<com.iptvapp.data.local.entities.EpisodeWatchedEntity>): Set<Pair<Int, Int>> =
        rows.filter {
            it.watchedAt > 0 || (it.durationMs > 0 && it.watchedMs > 0 && it.watchedMs.toDouble() / it.durationMs >= 0.95)
        }.map { it.season to it.episode }.toSet()

    private fun loadSeriesInfo(seriesId: Int) {
        binding.progressBar.visibility = View.VISIBLE
        lifecycleScope.launch {
            // watchedAt == 0 is a progress-only sentinel (saved by the player mid-episode,
            // via ensureRow) — it must not count as "watched" for the completed-episode dot,
            // only a real completion (Trakt import, cross-device sync) sets watchedAt. Skipped
            // entirely for merged series — episode_watched has no serverIndex column, see
            // serverIndexField kdoc.
            val serverIndex = serverIndexField
            if (serverIndex == null) {
                val episodeProgress = db.episodeWatchedDao().getForSeries(seriesId)
                    .associateBy { it.season to it.episode }
                watchedEpisodes = episodeProgress.filterValues { it.watchedAt > 0 }.keys
                finishedEpisodes = finishedEpisodesOf(episodeProgress.values)
                episodePercent = episodeProgress.filterValues { it.durationMs > 0 && it.watchedMs > 0 }
                    .mapValues { (_, e) -> ((e.watchedMs * 100) / e.durationMs).toInt().coerceIn(1, 100) }
            }
            val result = if (serverIndex == null) repository.fetchSeriesInfo(seriesId)
                else repository.fetchMergedSeriesInfo(serverIndex, seriesId)
            when (result) {
                is Resource.Success -> {
                    binding.progressBar.visibility = View.GONE
                    val info = result.data
                    allEpisodes = info.episodes ?: emptyMap()

                    info.info?.let { detail ->
                        cine?.picture(detail.backdrops().firstOrNull { it.startsWith("http") })
                        if (!detail.plot.isNullOrBlank()) binding.tvSeriesPlot.text = detail.plot
                        if (!detail.genre.isNullOrBlank()) binding.tvSeriesGenre.text = detail.genre
                        if (!detail.rating.isNullOrBlank()) binding.tvSeriesRating.text = "★ ${detail.rating}"
                        // Embedded in-app playback (android-youtube-player library) was tried
                        // and pulled — it failed to actually play trailers in practice. A plain
                        // external link to the YouTube app/browser is far more reliable since it
                        // reuses YouTube's own real player instead of a WebView-based reimplementation.
                        val trailerId = detail.youtubeTrailer?.trim()
                        if (!trailerId.isNullOrBlank()) {
                            binding.btnWatchTrailer?.visibility = View.VISIBLE
                            binding.btnWatchTrailer?.setOnClickListener {
                                val ytIntent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/watch?v=$trailerId"))
                                runCatching { startActivity(ytIntent) }
                                    .onFailure { android.widget.Toast.makeText(this@SeriesDetailActivity, "No app available to open this link", android.widget.Toast.LENGTH_SHORT).show() }
                            }
                        }
                    }

                    if (serverIndex == null) maybeShowRecap(seriesId)

                    val seasons = allEpisodes.keys.sortedBy { it.toIntOrNull() ?: 0 }
                    if (seasons.isEmpty()) {
                        binding.tvEmpty.visibility = View.VISIBLE
                        return@launch
                    }

                    binding.tabSeasons.removeAllTabs()
                    seasons.forEach { season ->
                        binding.tabSeasons.addTab(
                            binding.tabSeasons.newTab().setText(if (cine != null) "Season $season" else "S$season")
                        )
                    }

                    // An episode picked in search opens its season, scrolled to and focused on it.
                    val focusSeason = intent.getIntExtra(EXTRA_FOCUS_SEASON, -1)
                    val focusEpisode = intent.getIntExtra(EXTRA_FOCUS_EPISODE, -1)
                    val focusSeasonIndex = seasons.indexOfFirst { it.toIntOrNull() == focusSeason }

                    fun showSeason(seasonKey: String, focusOn: Int = -1) {
                        val episodes = allEpisodes[seasonKey].orEmpty()
                            .sortedBy { it.episodeNum }
                        currentSeasonEpisodes = episodes
                        val at = episodes.indexOfFirst { it.episodeNum == focusOn }
                        episodeAdapter.submitList(episodes) {
                            if (at >= 0) {
                                binding.rvEpisodes.scrollToPosition(at)
                                binding.rvEpisodes.post {
                                    binding.rvEpisodes.findViewHolderForAdapterPosition(at)?.itemView?.requestFocus()
                                }
                            }
                        }
                        binding.tvEmpty.visibility = if (episodes.isEmpty()) View.VISIBLE else View.GONE
                    }

                    if (focusSeasonIndex >= 0) {
                        binding.tabSeasons.getTabAt(focusSeasonIndex)?.select()
                        showSeason(seasons[focusSeasonIndex], focusEpisode)
                        val launcherLink = intent.getStringExtra("launcher_link")
                        intent.removeExtra("launcher_link") // Consume once, including configuration recreation.
                        val parsed = com.iptvapp.tv.LauncherLink.parse(Intent.ACTION_VIEW, launcherLink)
                        if (parsed is com.iptvapp.tv.LauncherLink.Parsed.Episode) {
                            val credentials = prefs.credentials.first()
                            val valid = com.iptvapp.tv.LauncherLink.verifyIdentity(com.iptvapp.tv.LauncherLinkKey.get(this@SeriesDetailActivity),
                                com.iptvapp.tv.LauncherLink.episodeIdentity(credentials.serverUrl, credentials.username, seriesId, focusSeason, focusEpisode), parsed.token)
                            if (valid) currentSeasonEpisodes.firstOrNull { it.episodeNum == focusEpisode }?.let { launchEpisode(it) }
                        }
                    } else {
                        // Cinematic opens on the season being watched, with that episode on its main button.
                        val on = offerResume(seriesId, serverIndex)
                        val at = seasons.indexOfFirst { it.toIntOrNull() == on?.season }.coerceAtLeast(0)
                        if (at > 0) binding.tabSeasons.getTabAt(at)?.select()
                        showSeason(seasons[at])
                    }

                    binding.tabSeasons.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                        override fun onTabSelected(tab: TabLayout.Tab?) {
                            val idx = tab?.position ?: 0
                            if (idx < seasons.size) showSeason(seasons[idx])
                        }
                        override fun onTabUnselected(tab: TabLayout.Tab?) {}
                        override fun onTabReselected(tab: TabLayout.Tab?) {}
                    })
                }
                is Resource.Error -> {
                    binding.progressBar.visibility = View.GONE
                    binding.tvEmpty.visibility = View.VISIBLE
                    binding.tvEmpty.text = "Failed to load: ${result.message}"
                }
                else -> {}
            }
        }
    }

    // "Previously on..." recap — only for a series the user has real progress on (lastWatchedAt >
    // 0, set by SeriesDao.touchLastWatched on actual episode playback, not Trakt sync — see that
    // DAO method's kdoc) and only after a 30+ day gap since that last playback. Uses the same
    // completion-ratio + rowid-recency convention as getContinueSeriesTicker/getWatchHistoryEpisodes
    // rather than episode_watched.watchedAt, which is only ever set by Trakt import/cross-device
    // sync and would leave the recap empty for anyone who's never connected Trakt.
    private fun maybeShowRecap(seriesId: Int) {
        lifecycleScope.launch {
            val series = repository.getSeriesById(seriesId) ?: return@launch
            val gapMs = System.currentTimeMillis() - series.lastWatchedAt
            val thirtyDaysMs = 30L * 24 * 60 * 60 * 1000
            if (series.lastWatchedAt <= 0 || gapMs < thirtyDaysMs) return@launch

            val recentRefs = db.episodeWatchedDao().getRecentlyCompletedEpisodes(seriesId, limit = 3)
            if (recentRefs.isEmpty()) return@launch

            val episodesByKey = allEpisodes.values.flatten().associateBy { it.season to it.episodeNum }
            val lines = recentRefs.mapNotNull { ref ->
                val ep = episodesByKey[ref.season to ref.episode] ?: return@mapNotNull null
                val plot = ep.info?.plot?.trim()?.take(4000)
                val header = "S${ep.season}E${ep.episodeNum} \"${ep.title}\""
                if (plot.isNullOrBlank()) header
                else "$header: ${plot.take(200)}${if (plot.length > 200) "..." else ""}"
            }
            if (lines.isEmpty()) return@launch

            binding.tvRecapTitle.text = "Previously on $seriesNameField"
            binding.tvRecapBody.text = lines.joinToString("\n\n")
            binding.cardRecap.visibility = View.VISIBLE
            binding.btnRecapDismiss.setOnClickListener { binding.cardRecap.visibility = View.GONE }
        }
    }

    /**
     * Cinematic's main button: the episode being watched, else the first one not finished. Returns
     * it (null on Classic's page, which has no such button, and for a series with no episodes).
     */
    private suspend fun offerResume(seriesId: Int, serverIndex: Int?): Episode? {
        val button = binding.btnSeriesResume ?: return null
        val all = allEpisodes.values.flatten().sortedWith(compareBy({ it.season }, { it.episodeNum }))
        val watching = if (serverIndex != null) null else db.seriesDao().getInProgressSeriesLimited(200, 0.95)
            .firstOrNull { it.series.seriesId == seriesId }
            ?.let { row -> all.firstOrNull { it.season == row.lastSeason && it.episodeNum == row.lastEpisode } }
        val next = watching ?: all.firstOrNull { (it.season to it.episodeNum) !in finishedEpisodes } ?: all.firstOrNull() ?: return null
        button.text = getString(if (watching != null) com.iptvapp.R.string.cine_resume_episode else com.iptvapp.R.string.cine_play_episode, next.season, next.episodeNum)
        com.iptvapp.util.RackAccent.paintFillButton(button, com.iptvapp.util.RackAccent.now(prefs))
        button.visibility = View.VISIBLE
        button.setOnClickListener {
            // Up Next follows the season it is in, whichever one is showing.
            currentSeasonEpisodes = allEpisodes[next.season.toString()].orEmpty().sortedBy { it.episodeNum }.ifEmpty { currentSeasonEpisodes }
            // The button said Resume: the player doesn't ask again.
            launchEpisode(next, resumeChosen = watching != null)
        }
        if (currentFocus == null || currentFocus === binding.btnBack) button.requestFocus()
        return next
    }

    fun launchEpisode(episode: Episode, resumeChosen: Boolean = false) {
        binding.cardRecap.visibility = View.GONE
        val episodes = currentSeasonEpisodes.ifEmpty { return }
        val index = episodes.indexOfFirst { it.id == episode.id }.takeIf { it >= 0 } ?: return
        lifecycleScope.launch {
            val serverIndex = serverIndexField
            val url = if (serverIndex == null) repository.getSeriesEpisodeUrl(episode.id, episode.containerExtension)
                else repository.getMergedSeriesEpisodeUrl(serverIndex, episode.id, episode.containerExtension)
            // No resume tracking for merged series episodes — see serverIndexField kdoc.
            val resumeMs = if (serverIndex == null && seriesIdField != -1)
                db.episodeWatchedDao().getWatchedMs(seriesIdField, episode.season, episode.episodeNum) ?: 0L
            else 0L
            startActivity(Intent(this@SeriesDetailActivity, PlayerActivity::class.java).apply {
                putExtra("stream_url", url)
                putExtra("stream_title", "S${episode.season}E${episode.episodeNum} ${episode.title}")
                putExtra("stream_id", episode.id.hashCode())
                putExtra("is_vod", true)
                // series_id/season_num/episode_num drive the player's watched/resume writes
                // (see PlayerActivity) — left as serverIndexField == null only, otherwise a
                // merged series episode's progress would silently write into the primary
                // provider's episode_watched rows under a colliding seriesId.
                putExtra("series_id", if (serverIndex == null) seriesIdField else -1)
                putExtra("series_name", seriesNameField)
                putExtra("season_num", episode.season)
                putExtra("episode_num", episode.episodeNum)
                putExtra("ep_index", index)
                putExtra("resume_ms", resumeMs)
                if (resumeChosen) putExtra(com.iptvapp.ui.player.EXTRA_RESUME_CHOSEN, true)
                putStringArrayListExtra("ep_ids",      ArrayList(episodes.map { it.id }))
                // Which provider this episode is from, for its saved audio/subtitle sync.
                putExtra("sync_server_index", serverIndex ?: -1)
                putExtra("sync_episode_id", episode.id)
                // The series on its own provider (also an extra one), so the episode can be sent on (handoff).
                putExtra("handoff_series_id", seriesIdField)
                putStringArrayListExtra("ep_titles",   ArrayList(episodes.map { "S${it.season}E${it.episodeNum} ${it.title}" }))
                putStringArrayListExtra("ep_exts",     ArrayList(episodes.map { it.containerExtension }))
            })
        }
    }

    inner class EpisodeAdapter(
        private val onEpisodeClick: (Episode) -> Unit
    ) : ListAdapter<Episode, EpisodeAdapter.VH>(object : DiffUtil.ItemCallback<Episode>() {
        override fun areItemsTheSame(a: Episode, b: Episode) = a.id == b.id
        override fun areContentsTheSame(a: Episode, b: Episode) = a == b
    }) {
        inner class VH(val binding: ItemEpisodeBinding) : RecyclerView.ViewHolder(binding.root) {
            // Cancelled/replaced on every rebind (see onViewRecycled) so a recycled row never
            // keeps updating a since-reassigned holder's download button from a stale collector.
            var downloadJob: kotlinx.coroutines.Job? = null
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(ItemEpisodeBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val ep = getItem(position)
            val watched = (ep.season to ep.episodeNum) in watchedEpisodes
            holder.binding.tvEpisodeNum.text = "E${ep.episodeNum}"
            holder.binding.tvEpisodeTitle.text = if (watched) "✓ ${ep.title}" else ep.title
            holder.binding.tvEpisodeAdded.text = ep.added ?: ""
            holder.binding.root.alpha = if (watched) 0.6f else 1f
            holder.binding.ivEpisodeImage?.let { image ->
                // Cinematic: what it is about instead of when it was added, its picture, and how far in.
                ep.info?.plot?.trim()?.takeIf { it.isNotEmpty() }?.let { holder.binding.tvEpisodeAdded.text = it }
                if (ep.info?.picture == null) Glide.with(image).clear(image)
                else Glide.with(image).load(ep.info.picture).format(com.bumptech.glide.load.DecodeFormat.PREFER_RGB_565).into(image)
                holder.binding.progressEpisode?.let { bar ->
                    val percent = episodePercent[ep.season to ep.episodeNum]
                    bar.visibility = if (percent == null) View.GONE else View.VISIBLE
                    bar.progress = percent ?: 0
                    com.iptvapp.util.RackAccent.paintProgress(bar, com.iptvapp.util.RackAccent.now(prefs))
                }
            }
            holder.binding.root.setOnClickListener { onEpisodeClick(ep) }
            holder.binding.root.setOnLongClickListener {
                showEpisodeActionsDialog(ep)
                true
            }

            holder.downloadJob?.cancel()
            val episodeStreamId = ep.id.hashCode()
            holder.downloadJob = lifecycleScope.launch {
                downloadRepository.observeStatus(episodeStreamId).collect { entity ->
                    val tv = holder.binding.tvEpisodeDownload
                    when (entity?.status) {
                        null -> {
                            tv.text = "⬇"
                            tv.setOnClickListener {
                                lifecycleScope.launch {
                                    val serverIndex = serverIndexField
                                    val url = if (serverIndex == null) repository.getSeriesEpisodeUrl(ep.id, ep.containerExtension)
                                        else repository.getMergedSeriesEpisodeUrl(serverIndex, ep.id, ep.containerExtension)
                                    val started = downloadRepository.startDownload(
                                        episodeStreamId, url, "S${ep.season}E${ep.episodeNum} ${ep.title}",
                                        DownloadType.EPISODE, seriesId = seriesIdField, season = ep.season, episode = ep.episodeNum
                                    )
                                    if (!started) {
                                        android.widget.Toast.makeText(
                                            this@SeriesDetailActivity,
                                            "Not enough free space to start this download",
                                            android.widget.Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            }
                        }
                        DownloadStatus.QUEUED -> {
                            tv.text = "⏳"
                            tv.setOnClickListener { downloadRepository.cancelOrDeleteDownload(episodeStreamId) }
                        }
                        DownloadStatus.DOWNLOADING -> {
                            // Same Content-Length fallback as VodDetailActivity's button — an
                            // episode row only has room for the compact form.
                            tv.text = if (entity.progressPercent > 0) "${entity.progressPercent}%"
                                else "${entity.fileSizeBytes / (1024 * 1024)}MB"
                            tv.setOnClickListener { downloadRepository.cancelOrDeleteDownload(episodeStreamId) }
                        }
                        DownloadStatus.COMPLETE -> {
                            tv.text = "✓"
                            tv.setOnClickListener {
                                AlertDialog.Builder(this@SeriesDetailActivity)
                                    .setTitle("Delete download?")
                                    .setMessage("This removes the downloaded copy of \"S${ep.season}E${ep.episodeNum} ${ep.title}\" from this device.")
                                    .setPositiveButton("Delete") { _, _ -> downloadRepository.cancelOrDeleteDownload(episodeStreamId) }
                                    .setNegativeButton("Cancel", null)
                                    .show()
                            }
                        }
                        DownloadStatus.FAILED -> {
                            tv.text = "⚠"
                            tv.setOnClickListener {
                                lifecycleScope.launch {
                                    val serverIndex = serverIndexField
                                    val url = if (serverIndex == null) repository.getSeriesEpisodeUrl(ep.id, ep.containerExtension)
                                        else repository.getMergedSeriesEpisodeUrl(serverIndex, ep.id, ep.containerExtension)
                                    val started = downloadRepository.startDownload(
                                        episodeStreamId, url, "S${ep.season}E${ep.episodeNum} ${ep.title}",
                                        DownloadType.EPISODE, seriesId = seriesIdField, season = ep.season, episode = ep.episodeNum
                                    )
                                    if (!started) {
                                        android.widget.Toast.makeText(
                                            this@SeriesDetailActivity,
                                            "Not enough free space to start this download",
                                            android.widget.Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        override fun onViewRecycled(holder: VH) {
            holder.downloadJob?.cancel()
            holder.downloadJob = null
        }
    }

    private fun showEpisodeActionsDialog(episode: Episode) {
        val items = arrayOf("▶  Play on this Device", "📺  Play on TV")
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("S${episode.season}E${episode.episodeNum} ${episode.title}")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> launchEpisode(episode)
                    1 -> flingEpisodeToTv(episode)
                }
            }
            .show()
    }

    private fun flingEpisodeToTv(episode: Episode) {
        val peers = com.iptvapp.handoff.Handoff.registry(this).all().filter { it.isTv }
        if (peers.isEmpty()) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Play on TV")
                .setMessage("No paired TV found.\n\nOpen MKTV on your TV, then open Remote on this phone to pair.")
                .setPositiveButton("Open Remote") { _, _ ->
                    startActivity(Intent(this, com.iptvapp.ui.remote.RemoteActivity::class.java))
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        lifecycleScope.launch {
            val serverIndex = serverIndexField
            val resumeMs = if (serverIndex == null && seriesIdField != -1)
                db.episodeWatchedDao().getWatchedMs(seriesIdField, episode.season, episode.episodeNum) ?: 0L
            else 0L

            val epSource = object : com.iptvapp.ui.handoff.HandoffSource {
                override fun unsupportedReason(): String? = null
                override fun handoffKey(): String = "series:$seriesIdField:${episode.season}:${episode.episodeNum}"
                override fun positionMs(): Long = resumeMs
                override fun isPlaying(): Boolean = false
                override fun pauseForHandoff() {}

                override suspend fun descriptor(peer: com.iptvapp.handoff.Peer, txId: String): com.iptvapp.handoff.Descriptor? {
                    // The provider this series came from, named the way the receiver names its own (as PlayerActivity does).
                    val d = com.iptvapp.handoff.Handoff.deps(this@SeriesDetailActivity)
                    val provider = com.iptvapp.handoff.AppHandoffCatalog(d.database(), d.repository(), d.preferences())
                        .providers().firstOrNull { it.serverIndex == (serverIndex ?: -1) } ?: return null
                    val tag = com.iptvapp.handoff.HandoffCrypto.providerTag(peer.secret, provider.identity)
                    return com.iptvapp.handoff.Descriptor(
                        txId = txId,
                        kind = com.iptvapp.handoff.ContentKind.EPISODE,
                        providerTag = tag,
                        providerLabel = com.iptvapp.handoff.HandoffProtocol.safeText(provider.label, 40),
                        streamId = -1,
                        title = com.iptvapp.handoff.HandoffProtocol.safeText(episode.title, 200).ifBlank { "S${episode.season}E${episode.episodeNum}" },
                        seriesId = seriesIdField,
                        seriesTitle = com.iptvapp.handoff.HandoffProtocol.safeText(seriesNameField, 200).ifBlank { "Series" },
                        season = episode.season,
                        episode = episode.episodeNum,
                        episodeId = episode.id,
                        containerExt = episode.containerExtension,
                        positionMs = resumeMs,
                        durationMs = 0L,
                        playing = false,
                        sourceName = com.iptvapp.handoff.Handoff.selfName(this@SeriesDetailActivity)
                    )
                }
            }

            com.iptvapp.ui.handoff.HandoffSendUi.show(this@SeriesDetailActivity, epSource)
        }
    }
}
