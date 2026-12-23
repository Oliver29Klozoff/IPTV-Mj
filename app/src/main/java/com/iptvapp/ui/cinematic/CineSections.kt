package com.iptvapp.ui.cinematic

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.iptvapp.R
import com.iptvapp.databinding.ActivityTvHomeBinding

/**
 * TV Home's sections (Live TV, Favorites, Categories, Providers, Movies, Series) laid out for
 * Cinematic: under the bar, the list on the left, and on the right the channel playing with what
 * is on. The views, and what every one of them does, are Classic's.
 */
class CineSections(private val b: ActivityTvHomeBinding) {

    private val watch: TextView = TextView(b.root.context).apply {
        // Part of the picture: the picture has the remote, and OK on it is full screen.
        isDuplicateParentStateEnabled = true
        setText(R.string.cine_watch_full)
        textSize = 16f
        typeface = ResourcesCompat.getFont(context, R.font.barlow_semibold)
        gravity = Gravity.CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun px(v: Int) = (v * b.root.resources.displayMetrics.density + 0.5f).toInt()
    private val top = b.root.resources.getDimensionPixelSize(R.dimen.cine_bar_height)
    private val pad = intArrayOf(px(28), px(12), px(48), px(20))

    init {
        for (v in listOf(b.tvMainContent, b.tvMoviesFullScreen, b.tvSeriesFullScreen)) {
            v.layoutParams = (v.layoutParams as FrameLayout.LayoutParams).apply { topMargin = top }
        }
        // A picture's own shape, not a black panel with a picture in it.
        val section = b.tvMiniPlayerSection
        section.setBackgroundColor(Color.TRANSPARENT)
        section.setPadding(pad[0], pad[1], pad[2], pad[3])
        b.tvMiniPlayerContainer.setBackgroundColor(Color.BLACK)
        b.tvMiniPlayerContainer.addView(watch, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(40), Gravity.BOTTOM or Gravity.START)
            .apply { setMargins(px(14), 0, 0, px(14)) })
        watch.setPadding(px(18), 0, px(18), 0)
        section.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) section.post { shape() } }
        b.tvMiniPlayerFooter.setBackgroundColor(Color.TRANSPARENT)
        b.tvMiniPlayerFooter.setPadding(0, px(14), 0, px(10))
        b.tvTvChannelName.textSize = 26f
        b.tvTvChannelName.typeface = ResourcesCompat.getFont(b.root.context, R.font.barlow_semibold)
        b.tvTvEpg.textSize = 17f
        b.tvTvEpg.setLineSpacing(0f, 1.1f)
        b.tvEpgProgress.layoutParams = b.tvEpgProgress.layoutParams.apply { height = px(4) }
        b.tvWhatsOnNowContainer.setBackgroundColor(Color.TRANSPARENT)
        for (panel in listOf(b.tvCatPanel, b.tvChanPanel, b.tvGuidePanel)) {
            panel.background = null
            panel.setPadding(px(36), 0, 0, 0)
            for (i in 0 until panel.childCount) panel.getChildAt(i).let { if (it.background is android.graphics.drawable.ColorDrawable) it.background = null }
        }
        for (t in listOf(b.tvCatTitle, b.tvChanTitle)) {
            t.textSize = 20f
            t.typeface = ResourcesCompat.getFont(b.root.context, R.font.barlow_semibold)
        }
    }

    private var filled = false

    private fun margins(topPx: Int) {
        b.tvMainContent.layoutParams = (b.tvMainContent.layoutParams as FrameLayout.LayoutParams).apply { topMargin = topPx }
    }

    /** 16:9 by the room there is; the rest is under it. Filling the screen, it has all of it. */
    private fun shape() {
        if (filled) return
        val box = b.tvMiniPlayerContainer
        val lp = box.layoutParams as LinearLayout.LayoutParams
        val w = b.tvMiniPlayerSection.width - b.tvMiniPlayerSection.paddingLeft - b.tvMiniPlayerSection.paddingRight
        val room = b.tvMiniPlayerSection.height * 3 / 4
        val h = (w * 9 / 16).coerceAtMost(room)
        if (w <= 0 || (lp.height == h && lp.weight == 0f)) return
        lp.height = h
        lp.weight = 0f
        box.layoutParams = lp
    }

    fun style(s: CineStyle) {
        val r = s.dp(CineStyle.RADIUS).toFloat()
        watch.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, s.accent.stops).apply { cornerRadius = r })
            addState(intArrayOf(), GradientDrawable().apply { cornerRadius = r; setColor(0xB3101416.toInt()) })
        }
        watch.setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(s.accent.onAccent, s.text)))
        s.progress(b.tvEpgProgress)
    }

    /** The picture fills the screen (nothing pressed for a while, or the phone remote's Full screen). */
    fun expand(on: Boolean) {
        margins(if (on) 0 else top)
        if (on) fill() else restore()
    }

    /** The picture alone, exactly at [at] (in this screen's coordinates), under the guide; null: as it was. */
    fun preview(at: android.graphics.Rect?) {
        if (at == null) { margins(top); restore(); return }
        margins(0)
        fill()
        b.tvMiniPlayerFooter.visibility = View.GONE
        b.tvEpgProgress.visibility = View.GONE
        val w = b.root.width
        val h = b.root.height
        b.tvMiniPlayerSection.setPadding(at.left, at.top, w - at.right, h - at.bottom)
    }

    private var watchWas = View.VISIBLE
    private fun fill() {
        watch.visibility = View.GONE
        filled = true
        b.tvMiniPlayerSection.setPadding(0, 0, 0, 0)
        b.tvMiniPlayerContainer.layoutParams = (b.tvMiniPlayerContainer.layoutParams as LinearLayout.LayoutParams).apply { height = 0; weight = 1f }
    }

    private fun restore() {
        if (!filled) return
        filled = false
        watch.visibility = watchWas
        b.tvMiniPlayerFooter.visibility = View.VISIBLE
        b.tvMiniPlayerSection.setPadding(pad[0], pad[1], pad[2], pad[3])
        b.tvMiniPlayerSection.post { shape() }
    }

    /** Nothing chosen to watch yet: no "Watch live" on an empty picture. */
    fun playing(anything: Boolean) {
        watchWas = if (anything) View.VISIBLE else View.GONE
        if (!filled) watch.visibility = watchWas
    }
}
