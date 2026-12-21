package com.iptvapp.ui.easy

import android.view.View
import com.iptvapp.R

/**
 * The player in Easy Mode (data/easy/EasyMode): its advanced buttons stay hidden, the everyday ones
 * (play/pause, guide, audio and subtitles, cast, Play on TV, start over, channel and episode
 * controls, sleep) stay. Nothing about playback changes; Full MKTV shows them all again.
 *
 * The player shows and hides many of its buttons itself as it goes (a sports channel, a recording),
 * so they are hidden again after every layout pass rather than once.
 */
object EasyPlayerControls {

    /** Hidden in Easy Mode. */
    val ADVANCED: Set<Int> = setOf(
        R.id.btnStats,
        R.id.btnSportsMode,
        R.id.btnScoreOverlay,
        R.id.btnPinTeams,
        R.id.btnCommercials,
        R.id.btnMarks,
        R.id.btnWatchParty,
        R.id.btnLock,
        R.id.btnAudioOnly,
        R.id.btnResize,
        R.id.btnRecordDot,
        R.id.btnRewatchNotes,
    )

    fun apply(root: View) {
        hide(root)
        root.viewTreeObserver.addOnGlobalLayoutListener { hide(root) }
    }

    private fun hide(root: View) {
        for (id in ADVANCED) {
            val v = root.findViewById<View?>(id) ?: continue
            if (v.visibility != View.GONE) {
                // Focus on a button about to go would be lost; hand it to the next one first.
                if (v.isFocused) v.focusSearch(View.FOCUS_RIGHT)?.requestFocus()
                v.visibility = View.GONE
            }
        }
    }
}
