package com.iptvapp.ui.cinematic

import android.content.Context
import android.content.Intent
import com.iptvapp.data.home.HomeCard
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.data.search.SearchHit
import com.iptvapp.ui.player.EXTRA_RESUME_CHOSEN
import com.iptvapp.ui.player.PlayerActivity
import com.iptvapp.util.Resource

/**
 * Straight into the player where a movie or episode was left (one OK, no second question). The
 * place is read again here, so it is the latest one, a linked device's included.
 */
object ResumeLaunch {

    /** Null when it can't be played from here (the provider didn't answer, the episode is gone): open its page instead. */
    suspend fun intent(context: Context, repository: XtreamRepository, card: HomeCard): Intent? = when (val hit = card.hit) {
        is SearchHit.Movie -> hit.vod?.let { vod ->
            Intent(context, PlayerActivity::class.java).apply {
                putExtra("stream_url", repository.getVodStreamUrl(vod.streamId, vod.containerExtension))
                putExtra("stream_title", vod.name)
                putExtra("stream_id", vod.streamId)
                putExtra("is_vod", true)
                putExtra("resume_ms", repository.getVodProgress(vod.streamId).first)
                putExtra(EXTRA_RESUME_CHOSEN, true)
            }
        }
        is SearchHit.Episode -> episode(context, repository, hit)
        else -> null
    }

    private suspend fun episode(context: Context, repository: XtreamRepository, hit: SearchHit.Episode): Intent? {
        val series = hit.series.series ?: return null
        // Episodes aren't stored: their links come from the provider, as when the series is opened.
        val info = (repository.fetchSeriesInfo(series.seriesId) as? Resource.Success)?.data ?: return null
        val season = info.episodes?.get(hit.season.toString())?.sortedBy { it.episodeNum } ?: return null
        val index = season.indexOfFirst { it.episodeNum == hit.episode }.takeIf { it >= 0 } ?: return null
        val e = season[index]
        return Intent(context, PlayerActivity::class.java).apply {
            putExtra("stream_url", repository.getSeriesEpisodeUrl(e.id, e.containerExtension))
            putExtra("stream_title", "S${hit.season}E${e.episodeNum} ${e.title}")
            putExtra("stream_id", e.id.hashCode())
            putExtra("is_vod", true)
            putExtra("series_id", series.seriesId)
            putExtra("series_name", series.name)
            putExtra("season_num", hit.season)
            putExtra("episode_num", e.episodeNum)
            putExtra("ep_index", index)
            putExtra("resume_ms", repository.getEpisodeProgress(series.seriesId, hit.season, e.episodeNum).first)
            putExtra(EXTRA_RESUME_CHOSEN, true)
            // The rest of the season, so Up Next works as it does from the series' own page.
            putStringArrayListExtra("ep_ids", ArrayList(season.map { it.id }))
            putStringArrayListExtra("ep_titles", ArrayList(season.map { "S${hit.season}E${it.episodeNum} ${it.title}" }))
            putStringArrayListExtra("ep_exts", ArrayList(season.map { it.containerExtension }))
            putExtra("sync_server_index", -1)
            putExtra("sync_episode_id", e.id)
            putExtra("handoff_series_id", series.seriesId)
        }
    }
}
