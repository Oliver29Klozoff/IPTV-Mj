package com.iptvapp.ui.search

import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.data.search.SearchHit
import com.iptvapp.ui.moviechannels.MovieChannelGuideActivity
import com.iptvapp.ui.moviechannels.MovieChannelsActivity
import com.iptvapp.ui.moviechannels.NotInterestedUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * What picking a Movie Channel search result offers: Watch now, Start over, View in Guide and Not
 * interested (a list, so a remote reaches every choice).
 *
 * A result is a snapshot. Before anything plays, the channel is looked up again (it may be gone:
 * US ONLY, a refresh, another profile) and the title checked against its schedule as it is now.
 * Watch now and Start over only ever play the title that was picked; when it is no longer on,
 * that is said, and playing the channel instead is a separate choice.
 */
class MovieChannelSearchActions(
    private val activity: AppCompatActivity,
    private val movieChannels: MovieChannels,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var job: Job? = null

    fun open(hit: SearchHit.MovieChannelHit) {
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        val item = hit.item
        when (hit.kind) {
            SearchHit.Kind.MC_ON_AIR -> {
                labels += "Watch now"; actions += { run { watchTitle(hit, restart = false) } }
                labels += "Start from beginning"; actions += { run { watchTitle(hit, restart = true) } }
            }
            SearchHit.Kind.MC_COMING_UP -> {
                if (item != null) { labels += "Play now"; actions += { run { playNow(hit) } } }
                labels += "Watch ${hit.channel.name} live"; actions += { run { watchChannel(hit) } }
            }
            else -> { labels += "Watch now"; actions += { run { watchChannel(hit) } } }
        }
        labels += "View in Guide"; actions += { viewInGuide(hit) }
        if (item != null && hit.kind != SearchHit.Kind.MC_CHANNEL && NotInterestedUi.offered(hit.channel, item)) {
            labels += "Not interested"; actions += { NotInterestedUi.mark(activity, movieChannels, item) }
        }
        AlertDialog.Builder(activity)
            .setTitle(titleOf(hit))
            .setItems(labels.toTypedArray()) { _, which -> actions[which]() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun titleOf(hit: SearchHit.MovieChannelHit): String {
        val ch = "CH ${hit.channel.number} ${hit.channel.name}"
        return when (hit.kind) {
            SearchHit.Kind.MC_ON_AIR -> "“${hit.title}” · on $ch now"
            SearchHit.Kind.MC_COMING_UP ->
                "“${hit.title}” · $ch, ${SearchHitUi.formatWhen(activity, hit.startMs, past = false)}"
            else -> ch
        }
    }

    private fun run(block: suspend () -> Unit) {
        if (job?.isActive == true) return
        job = activity.lifecycleScope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) {
                say("Couldn't open that channel. Try again.")
            }
        }
    }

    /** The channel as Movie Channels lists it now, or null when it's gone. */
    private suspend fun fresh(hit: SearchHit.MovieChannelHit): MovieChannels.Channel? =
        movieChannels.channels(clock()).firstOrNull { it.key == hit.channel.key }

    private suspend fun watchChannel(hit: SearchHit.MovieChannelHit) {
        val channel = fresh(hit) ?: return gone(hit)
        val tune = movieChannels.tune(channel, clock()) ?: return say("Nothing is playing on ${channel.name} right now.")
        play(tune)
    }

    private suspend fun watchTitle(hit: SearchHit.MovieChannelHit, restart: Boolean) {
        val item = hit.item ?: return watchChannel(hit)
        val channel = fresh(hit) ?: return gone(hit)
        if (!restart) {
            val tune = movieChannels.tune(channel, clock())
            // The picked title, or nothing: tuning in its last minute gives the next title.
            if (tune != null && tune.title.id == item.id) return play(tune)
            return notOn(hit, channel, stillOn = playingSlot(channel, item) != null)
        }
        val slot = playingSlot(channel, item) ?: return notOn(hit, channel, stillOn = false)
        // Saved by the player once it plays (a title that won't start leaves the schedule).
        val tune = movieChannels.planShift(channel, slot.startMs, clock, expectId = item.id)
        if (tune == null || tune.title.id != item.id) return say("Couldn't start “${hit.title}” over. Try again.")
        play(tune)
    }

    /**
     * Play now: the title coming up plays from its start now, and the channel's schedule moves to
     * follow. Its next airing on the schedule as it is now (the channel may have moved since the search).
     */
    private suspend fun playNow(hit: SearchHit.MovieChannelHit) {
        val item = hit.item ?: return watchChannel(hit)
        val channel = fresh(hit) ?: return gone(hit)
        val now = clock()
        val slots = (movieChannels.lineup(channel, now) + movieChannels.lineup(channel, movieChannels.nextScheduleDayMs(channel, now)))
        val slot = slots.firstOrNull { it.item.id == item.id && it.endMs > now }
            ?: return notOn(hit, channel, stillOn = false)
        val tune = movieChannels.planShift(channel, slot.startMs, clock, expectId = item.id)
            ?: return say("Couldn't play “${hit.title}” now. Try again.")
        play(tune)
    }

    /** [item]'s airing on [channel] at this moment, on its schedule as it is now. */
    private suspend fun playingSlot(channel: MovieChannels.Channel, item: MovieChannels.Title) =
        clock().let { now -> movieChannels.lineup(channel, now).firstOrNull { it.item.id == item.id && it.startMs <= now && it.endMs > now } }

    private fun notOn(hit: SearchHit.MovieChannelHit, channel: MovieChannels.Channel, stillOn: Boolean) {
        if (!started()) return
        val b = AlertDialog.Builder(activity)
            .setTitle("“${hit.title}”")
            .setMessage(
                if (stillOn) "“${hit.title}” is ending on ${channel.name}. Start it from the beginning?"
                else "“${hit.title}” is no longer on ${channel.name}."
            )
            .setNegativeButton(android.R.string.cancel, null)
        if (stillOn) b.setPositiveButton("Start from beginning") { _, _ -> run { watchTitle(hit, restart = true) } }
        else b.setPositiveButton("Watch ${channel.name}") { _, _ -> run { watchChannel(hit) } }
        b.show()
    }

    private fun gone(hit: SearchHit.MovieChannelHit) =
        say("${hit.channel.name} isn't on your Movie Channels any more.")

    private fun play(tune: MovieChannels.Tune) {
        if (!started()) return
        MovieChannelsActivity.rememberChannel(activity, tune.channel.key)
        activity.startActivity(MovieChannelsActivity.playerIntent(activity, tune))
    }

    private fun viewInGuide(hit: SearchHit.MovieChannelHit) {
        val at = if (hit.kind == SearchHit.Kind.MC_COMING_UP) hit.startMs else clock()
        activity.startActivity(
            Intent(activity, MovieChannelGuideActivity::class.java)
                .putExtra(MovieChannelGuideActivity.EXTRA_FOCUS_CHANNEL, hit.channel.key)
                .putExtra(MovieChannelGuideActivity.EXTRA_FOCUS_TIME, at)
        )
    }

    private fun started() = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private fun say(text: String) {
        if (started()) Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
    }
}
