package com.iptvapp.ui.guide

import android.graphics.Rect
import java.lang.ref.WeakReference

/**
 * The live picture beside the Cinematic guide. The guide opens see-through over the screen that is
 * playing ([EpgTimelineOverActivity]), which stays on and moves its own picture into the space the
 * guide leaves for it: the same player, the same sound and the same connection throughout, so
 * nothing is tuned to open the guide or to come back from it.
 */
object GuidePreview {

    /** The screen that is playing (the full player, or TV Home's live picture). */
    interface Host {
        /** Puts the picture exactly there ([bounds], on the screen), or back where it was (null). */
        fun placePreview(bounds: Rect?)
        /** The channel playing: provider (-1 the main one) and its id there. */
        val previewChannel: Pair<Int, Int>
    }

    private var host: WeakReference<Host>? = null
    private var bounds: Rect? = null

    /** A screen is playing under the guide. False after Android closed MKTV and brought back only the guide. */
    val playing: Boolean get() = host?.get() != null
    /** The guide's: a screen under it is ready to fill the space, or has closed (a sleep timer) and left it empty. */
    var onChange: (() -> Unit)? = null

    val channel: Pair<Int, Int>? get() = host?.get()?.previewChannel

    /** [h] is about to open the guide over itself, or is back under one that is still open. */
    fun start(h: Host) {
        host = WeakReference(h)
        bounds?.let { h.placePreview(it) }
        onChange?.invoke()
    }

    /** The guide's space for the picture moved (laid out, keyboard), or it is closing (null). */
    fun place(at: Rect?) {
        bounds = at
        host?.get()?.placePreview(at)
    }

    /** [h] couldn't be moved yet (no size): moved now, if the guide is still open over it. */
    fun reapply(h: Host) {
        if (host?.get() === h) bounds?.let { h.placePreview(it) }
    }

    /** [h] has its picture to itself again. */
    fun end(h: Host) {
        if (host?.get() !== h) return
        bounds = null
        host = null
        h.placePreview(null)
        onChange?.invoke()
    }

    /** [h] is gone for good: the guide, if it is still open, closes the space it filled. */
    fun closed(h: Host) {
        if (host?.get() !== h) return
        host = null
        onChange?.invoke()
    }
}
