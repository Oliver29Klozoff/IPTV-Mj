package com.iptvapp.ui.cinematic

import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.graphics.ColorUtils
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DecodeFormat
import com.iptvapp.R
import com.iptvapp.databinding.ActivityEpgTimelineBinding
import com.iptvapp.ui.guide.GuidePreview
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The top of the Cinematic guide, beside the program's details: the channel still playing, in the
 * upper right ([overPlaying]), or, from Home, artwork for the program the remote is on. Neither
 * starts a stream.
 */
class CineGuide(
    private val b: ActivityEpgTimelineBinding,
    private val style: CineStyle,
    private val overPlaying: Boolean,
    private val scope: CoroutineScope,
    private val artFor: suspend (title: String) -> CineArt.Art?,
) {
    private val art: ImageView get() = b.cineGuideArt!!
    private val preview: View get() = b.cineGuidePreview!!
    private var shown: String? = null
    private var job: Job? = null

    init {
        b.root.setTag(R.id.theme_engine_skip, true)
        val bg = style.theme.backgroundColor
        fun fade(alpha: Int) = ColorUtils.setAlphaComponent(bg, alpha)
        b.cineGuideBack!!.setColor(bg)
        b.cineGuideScrimSide!!.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(fade(245), fade(215), fade(90), fade(40)))
        b.cineGuideScrimBottom!!.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(fade(150), fade(40), fade(150), bg))
        val artViews = listOf(art, b.cineGuideScrimSide, b.cineGuideScrimBottom)
        artViews.forEach { it!!.visibility = if (overPlaying) View.GONE else View.VISIBLE }
        preview.visibility = if (overPlaying) View.VISIBLE else View.GONE
        // With no picture to its right, the text has more room.
        if (!overPlaying) (b.guideDetailPanel.layoutParams as ConstraintLayout.LayoutParams).let {
            it.matchConstraintPercentWidth = if (b.root.resources.configuration.screenWidthDp < 600) 1f else 0.66f
            b.guideDetailPanel.layoutParams = it
        }
        if (overPlaying) preview.addOnLayoutChangeListener { _, l, t, r, btm, ol, ot, or, ob ->
            if (l != ol || t != ot || r != or || btm != ob) preview.post { place() }
        }
    }

    /** Tells the playing screen where its picture goes, and opens the background there. */
    fun place() {
        if (!overPlaying || preview.width == 0 || !preview.isAttachedToWindow) return
        val at = IntArray(2)
        preview.getLocationOnScreen(at)
        val on = Rect(at[0], at[1], at[0] + preview.width, at[1] + preview.height)
        b.cineGuideBack!!.getLocationOnScreen(at)
        b.cineGuideBack!!.opening = if (GuidePreview.playing) RectF(on).apply { offset(-at[0].toFloat(), -at[1].toFloat()) } else null
        GuidePreview.place(on)
    }

    /**
     * The program the details describe. Artwork waits until the remote has rested on it, so going
     * through the grid quickly looks nothing up; [logo] is the channel's, for when there is none.
     */
    fun show(title: String, logo: String?) {
        if (overPlaying) return
        val key = "$title\u0000$logo"
        if (key == shown) return
        shown = key
        job?.cancel()
        job = scope.launch {
            delay(REST_MS)
            val found = artFor(title)
            art.background = style.tint(title)
            val url = found?.wide ?: found?.poster
            if (url != null) {
                art.scaleType = ImageView.ScaleType.CENTER_CROP
                art.setPadding(0, 0, 0, 0)
                Glide.with(art).load(url).format(DecodeFormat.PREFER_RGB_565).override(960, 540).dontAnimate().into(art)
            } else if (!logo.isNullOrBlank()) {
                // The channel's own logo, whole, on the right where the text isn't.
                art.scaleType = ImageView.ScaleType.FIT_END
                art.setPadding(0, style.dp(28), style.dp(64), style.dp(36))
                Glide.with(art).load(logo).override(480, 270).dontAnimate().into(art)
            } else {
                Glide.with(art).clear(art)
            }
        }
    }

    private companion object { const val REST_MS = 350L }
}
