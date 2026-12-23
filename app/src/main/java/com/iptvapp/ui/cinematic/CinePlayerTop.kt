package com.iptvapp.ui.cinematic

import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout

/**
 * The player's top row on a phone in Cinematic. Held upright there isn't the width for the channel's
 * name and a row of buttons side by side, so the buttons go under it; turned, they are one row again.
 * The player isn't rebuilt when the phone turns, so the same views are moved.
 */
class CinePlayerTop(private val bar: LinearLayout) {
    private val pieces = (0 until bar.childCount).map { bar.getChildAt(it) }.map { it to it.layoutParams }
    private val first = LinearLayout(bar.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = bar.gravity
    }
    private var upright: Boolean? = null

    fun arrange(config: Configuration) {
        if (!CinePhone.on(bar.context)) return
        val tall = config.orientation == Configuration.ORIENTATION_PORTRAIT
        if (tall == upright) return
        upright = tall
        bar.removeAllViews()
        first.removeAllViews()
        bar.orientation = if (tall) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        for ((view, params) in pieces) {
            if (tall && view is HorizontalScrollView) bar.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (6 * bar.resources.displayMetrics.density).toInt() })
            else if (tall) { if (first.parent == null) bar.addView(first, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)); first.addView(view, params) }
            else bar.addView(view, params)
        }
    }
}
