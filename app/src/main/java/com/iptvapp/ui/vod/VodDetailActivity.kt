package com.iptvapp.ui.vod

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import androidx.appcompat.app.AlertDialog
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.entities.DownloadStatus
import com.iptvapp.data.local.entities.DownloadType
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.databinding.ActivityVodDetailBinding
import com.iptvapp.download.DownloadRepository
import com.iptvapp.ui.player.PlayerActivity
import com.iptvapp.util.Resource
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import javax.inject.Inject

/** Long-press a movie tile to get here — mirrors SeriesDetailActivity's plot/cast/rating
 * treatment (which movies never had, despite series getting one), while keeping the existing
 * single-tap-to-play behavior on the grid untouched for anyone used to it. */
@AndroidEntryPoint
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class VodDetailActivity : com.iptvapp.ui.MktvActivity() {

    private lateinit var binding: ActivityVodDetailBinding

    @Inject lateinit var repository: XtreamRepository
    @Inject lateinit var prefs: com.iptvapp.data.local.PreferencesManager
    @Inject lateinit var db: IptvDatabase
    @Inject lateinit var downloadRepository: DownloadRepository

    private var streamId: Int = -1
    private var vodName: String = ""
    private var containerExtension: String = "mp4"
    private var resumePositionMs: Long = 0L
    private var cine: com.iptvapp.ui.cinematic.CineDetail? = null

    /** "01:50:00" as "1 h 50 min"; anything else as the provider sent it. */
    private fun length(raw: String): String {
        val (h, m) = Regex("^(\\d{1,2}):(\\d{2}):\\d{2}$").find(raw.trim())?.destructured?.let { (h, m) -> h.toInt() to m.toInt() } ?: return raw
        return when {
            h == 0 -> getString(com.iptvapp.R.string.cp_minutes, m)
            m == 0 -> getString(com.iptvapp.R.string.cp_hours, h)
            else -> getString(com.iptvapp.R.string.cp_hours_minutes, h, m)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVodDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Studio Rack look (v6.85): Play and the watch-progress bar in the user's accent (or
        // gradient). Every device, the Shield included (v6.87).
        lifecycleScope.launch {
            val accent = com.iptvapp.util.RackAccent.load(prefs)
            com.iptvapp.util.RackAccent.paintFillButton(binding.btnPlay, accent)
            com.iptvapp.util.RackAccent.paintProgress(binding.progressVod, accent)
        }

        streamId = intent.getIntExtra("vod_stream_id", -1)
        vodName = intent.getStringExtra("vod_name") ?: ""
        containerExtension = intent.getStringExtra("vod_container_extension") ?: "mp4"
        val cover = intent.getStringExtra("vod_cover")
        val rating = intent.getStringExtra("vod_rating")

        binding.tvVodTitle.text = vodName
        binding.tvVodRating.text = if (!rating.isNullOrBlank()) "★ $rating" else ""
        Glide.with(binding.ivVodCover).load(cover)
            .placeholder(com.iptvapp.R.drawable.ph_poster)
            .error(com.iptvapp.R.drawable.ph_poster)
            .into(binding.ivVodCover)

        cine = com.iptvapp.ui.cinematic.CineDetail.of(binding.cineDetailBackdrop, binding.cineDetailScrim, prefs, cover, first = binding.btnPlay)
        binding.btnBack.setOnClickListener { finish() }
        binding.btnPlay.setOnClickListener { launchPlayer() }
        binding.btnPlayOnTv.setOnClickListener { flingMovieToTv() }
        if (savedInstanceState == null && intent.hasExtra("launcher_link")) lifecycleScope.launch {
            val link = com.iptvapp.tv.LauncherLink.parse(Intent.ACTION_VIEW, intent.getStringExtra("launcher_link"))
            val credentials = prefs.credentials.first()
            if (link is com.iptvapp.tv.LauncherLink.Parsed.Movie && link.vodId == streamId &&
                com.iptvapp.tv.LauncherLink.verifyIdentity(com.iptvapp.tv.LauncherLinkKey.get(this@VodDetailActivity),
                    com.iptvapp.tv.LauncherLink.movieIdentity(credentials.serverUrl, credentials.username, streamId), link.token)) launchPlayer()
        }
        // Without this, initial D-pad focus could land anywhere/nowhere on this screen (nothing
        // requests it by default) — Play is the natural first stop, matching where the button
        // chain (nextFocusDown/Up) starts from.
        binding.btnPlay.requestFocus()

        if (streamId != -1) {
            loadVodInfo(streamId)
            loadResumeProgress(streamId)
            loadFavoriteState(streamId)
            observeDownloadState(streamId)
        }
    }

    // Drives btnDownload's three states (Download / Downloading X% tap-to-cancel / Downloaded
    // tap-to-delete) off the same Room row DownloadProgressListener updates from Media3's own
    // DownloadManager — see DownloadRepository/DownloadProgressListener kdocs.
    private fun observeDownloadState(streamId: Int) {
        lifecycleScope.launch {
            downloadRepository.observeStatus(streamId).collect { entity ->
                when (entity?.status) {
                    null -> {
                        binding.btnDownload.text = "⬇  Download"
                        binding.btnDownload.setOnClickListener {
                            lifecycleScope.launch {
                                val url = repository.getVodStreamUrl(streamId, containerExtension)
                                val started = downloadRepository.startDownload(streamId, url, vodName, DownloadType.MOVIE)
                                if (!started) {
                                    android.widget.Toast.makeText(
                                        this@VodDetailActivity,
                                        "Not enough free space to start this download",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    }
                    DownloadStatus.QUEUED -> {
                        binding.btnDownload.text = "⏳  Queued (tap to cancel)"
                        binding.btnDownload.setOnClickListener { downloadRepository.cancelOrDeleteDownload(streamId) }
                    }
                    DownloadStatus.DOWNLOADING -> {
                        // Percent stays 0 when the provider omits Content-Length (common for
                        // Xtream VOD) — fall back to showing MB so progress is still visible.
                        val progressLabel = if (entity.progressPercent > 0) "${entity.progressPercent}%"
                            else "${entity.fileSizeBytes / (1024 * 1024)} MB"
                        binding.btnDownload.text = "⏳  Downloading $progressLabel (tap to cancel)"
                        binding.btnDownload.setOnClickListener { downloadRepository.cancelOrDeleteDownload(streamId) }
                    }
                    DownloadStatus.COMPLETE -> {
                        binding.btnDownload.text = "✓  Downloaded (tap to delete)"
                        binding.btnDownload.setOnClickListener { confirmDeleteDownload(streamId) }
                    }
                    DownloadStatus.FAILED -> {
                        binding.btnDownload.text = "⚠  Download failed (tap to retry)"
                        binding.btnDownload.setOnClickListener {
                            lifecycleScope.launch {
                                val url = repository.getVodStreamUrl(streamId, containerExtension)
                                val started = downloadRepository.startDownload(streamId, url, vodName, DownloadType.MOVIE)
                                if (!started) {
                                    android.widget.Toast.makeText(
                                        this@VodDetailActivity,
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

    private fun confirmDeleteDownload(streamId: Int) {
        AlertDialog.Builder(this)
            .setTitle("Delete download?")
            .setMessage("This removes the downloaded copy of \"$vodName\" from this device.")
            .setPositiveButton("Delete") { _, _ -> downloadRepository.cancelOrDeleteDownload(streamId) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun loadFavoriteState(streamId: Int) {
        lifecycleScope.launch {
            val vod = repository.getVodByStreamId(streamId) ?: return@launch
            renderFavoriteButton(vod.isFavorite)
            binding.btnFavorite.setOnClickListener {
                lifecycleScope.launch {
                    val current = repository.getVodByStreamId(streamId) ?: return@launch
                    repository.setVodFavorite(streamId, !current.isFavorite)
                    renderFavoriteButton(!current.isFavorite)
                }
            }
        }
    }

    private fun renderFavoriteButton(isFavorite: Boolean) {
        binding.btnFavorite.text = if (isFavorite) "★  Remove from Favorites" else "☆  Add to Favorites"
    }

    private fun loadResumeProgress(streamId: Int) {
        lifecycleScope.launch {
            val (watchedMs, durationMs) = repository.getVodProgress(streamId)
            resumePositionMs = watchedMs
            if (watchedMs > 0 && durationMs > 0) {
                val pct = ((watchedMs * 100) / durationMs).coerceIn(0, 100).toInt()
                binding.progressVod.progress = pct
                binding.progressVod.visibility = View.VISIBLE
                binding.btnPlay.text = "▶  Resume ($pct%)"
                binding.btnClearProgress.visibility = View.VISIBLE
                binding.btnClearProgress.setOnClickListener {
                    lifecycleScope.launch {
                        repository.clearVodProgress(-1, streamId)
                        binding.progressVod.visibility = View.GONE
                        binding.btnPlay.text = "▶  Play"
                        binding.btnClearProgress.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun launchPlayer() {
        lifecycleScope.launch {
            val url = repository.getVodStreamUrl(streamId, containerExtension)
            val (watchedMs, _) = repository.getVodProgress(streamId)
            startActivity(Intent(this@VodDetailActivity, PlayerActivity::class.java).apply {
                putExtra("stream_url", url)
                putExtra("stream_title", vodName)
                putExtra("stream_id", streamId)
                putExtra("is_vod", true)
                if (watchedMs > 0) putExtra("resume_ms", watchedMs)
                // Cinematic's button says Resume, with Clear Progress beside it: the player doesn't ask again.
                if (cine != null) putExtra(com.iptvapp.ui.player.EXTRA_RESUME_CHOSEN, true)
            })
        }
    }

    private fun loadVodInfo(streamId: Int) {
        binding.progressBar.visibility = View.VISIBLE
        lifecycleScope.launch {
            when (val result = repository.fetchVodInfo(streamId)) {
                is Resource.Success -> {
                    binding.progressBar.visibility = View.GONE
                    val detail = result.data.info
                    if (detail != null) {
                        cine?.picture(detail.backdropPath.orEmpty().firstOrNull { it.startsWith("http") })
                        if (!detail.plot.isNullOrBlank()) binding.tvVodPlot.text = detail.plot
                        if (!detail.genre.isNullOrBlank()) binding.tvVodGenre.text = detail.genre
                        if (!detail.rating.isNullOrBlank()) binding.tvVodRating.text = "★ ${detail.rating}"
                        if (!detail.releaseDate.isNullOrBlank()) binding.tvVodYear.text = detail.releaseDate.take(4)
                        if (!detail.duration.isNullOrBlank()) binding.tvVodDuration.text =
                            if (com.iptvapp.ui.cinematic.CinePhone.on(this@VodDetailActivity)) length(detail.duration) else detail.duration
                        if (!detail.actors.isNullOrBlank()) binding.tvVodCast.text = "Cast: ${detail.actors}"
                        if (!detail.director.isNullOrBlank()) binding.tvVodDirector.text = "Director: ${detail.director}"
                        val fullCover = detail.coverBig ?: detail.movieImage
                        if (!fullCover.isNullOrBlank()) {
                            Glide.with(binding.ivVodCover).load(fullCover)
                                .placeholder(com.iptvapp.R.drawable.ph_poster)
                                .into(binding.ivVodCover)
                        }
                        // Embedded in-app playback (android-youtube-player library) was tried
                        // and pulled — it failed to actually play trailers in practice. A plain
                        // external link to the YouTube app/browser is far more reliable since it
                        // reuses YouTube's own real player instead of a WebView-based reimplementation.
                        val trailerId = detail.youtubeTrailer?.trim()
                        if (!trailerId.isNullOrBlank()) {
                            binding.btnWatchTrailer.visibility = View.VISIBLE
                            binding.btnWatchTrailer.setOnClickListener {
                                val ytIntent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/watch?v=$trailerId"))
                                runCatching { startActivity(ytIntent) }
                                    .onFailure { android.widget.Toast.makeText(this@VodDetailActivity, "No app available to open this link", android.widget.Toast.LENGTH_SHORT).show() }
                            }
                        }
                    }
                }
                is Resource.Error -> {
                    binding.progressBar.visibility = View.GONE
                    binding.tvVodPlot.text = "Couldn't load details: ${result.message}"
                }
                else -> {}
            }
        }
    }

    private fun flingMovieToTv() {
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

        val movieSource = object : com.iptvapp.ui.handoff.HandoffSource {
            override fun unsupportedReason(): String? = null
            override fun handoffKey(): String = "vod:$streamId"
            override fun positionMs(): Long = resumePositionMs
            override fun isPlaying(): Boolean = false
            override fun pauseForHandoff() {}

            override suspend fun descriptor(peer: com.iptvapp.handoff.Peer, txId: String): com.iptvapp.handoff.Descriptor? {
                // The saved spot now, not when this page opened (Clear Progress, or watched more since).
                resumePositionMs = repository.getVodProgress(streamId).first
                // This screen shows main-provider movies (slot -1), named the way the receiver names its own.
                val d = com.iptvapp.handoff.Handoff.deps(this@VodDetailActivity)
                val provider = com.iptvapp.handoff.AppHandoffCatalog(d.database(), d.repository(), d.preferences())
                    .providers().firstOrNull { it.serverIndex == -1 } ?: return null
                val tag = com.iptvapp.handoff.HandoffCrypto.providerTag(peer.secret, provider.identity)
                return com.iptvapp.handoff.Descriptor(
                    txId = txId,
                    kind = com.iptvapp.handoff.ContentKind.MOVIE,
                    providerTag = tag,
                    providerLabel = com.iptvapp.handoff.HandoffProtocol.safeText(provider.label, 40),
                    streamId = streamId,
                    title = com.iptvapp.handoff.HandoffProtocol.safeText(vodName, 200).ifBlank { "Movie" },
                    year = com.iptvapp.handoff.AppHandoffCatalog.yearOf(vodName),
                    containerExt = containerExtension,
                    positionMs = resumePositionMs,
                    durationMs = 0L,
                    playing = false,
                    sourceName = com.iptvapp.handoff.Handoff.selfName(this@VodDetailActivity)
                )
            }
        }

        com.iptvapp.ui.handoff.HandoffSendUi.show(this, movieSource)
    }
}
