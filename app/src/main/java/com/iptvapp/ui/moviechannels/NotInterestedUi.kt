package com.iptvapp.ui.moviechannels

import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.iptvapp.data.moviechannels.MovieChannels
import kotlinx.coroutines.launch

/**
 * Not Interested, the same from the guide, Quick Peek, the player and search: marks a movie, then
 * says what happens with an Undo button (a dialog, not a snackbar, so a remote can reach Undo).
 * Nothing playing is interrupted.
 */
object NotInterestedUi {

    /** Whether [title] on [channel] can be marked: a movie on an automatic channel (not My Channels' picks). */
    fun offered(channel: MovieChannels.Channel?, title: MovieChannels.Title): Boolean =
        title.vodStreamId > 0 && title.episodeId == null &&
            channel?.kind != MovieChannels.Kind.CUSTOM && channel?.kind != MovieChannels.Kind.SERIES

    fun mark(activity: AppCompatActivity, movieChannels: MovieChannels, title: MovieChannels.Title, after: () -> Unit = {}) {
        activity.lifecycleScope.launch {
            if (!movieChannels.notInterested(title)) {
                Toast.makeText(activity, "Only movies can be marked Not Interested.", Toast.LENGTH_SHORT).show()
                after()
                return@launch
            }
            if (activity.isFinishing) return@launch
            AlertDialog.Builder(activity)
                .setTitle("Not interested")
                .setMessage("\u201C${title.name}\u201D won't be put on your movie channels from tomorrow's schedule. " +
                    "It stays in Movies and search. You can bring it back in Movie Channel Preferences.")
                .setPositiveButton("OK", null)
                .setNegativeButton("Undo") { _, _ ->
                    activity.lifecycleScope.launch {
                        movieChannels.restoreExcluded(title.vodStreamId)
                        Toast.makeText(activity, "Undone. It may play again.", Toast.LENGTH_SHORT).show()
                    }
                }
                .setOnDismissListener { after() }
                .show()
        }
    }
}
