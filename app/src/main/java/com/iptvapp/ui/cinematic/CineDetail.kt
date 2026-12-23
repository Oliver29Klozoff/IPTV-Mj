package com.iptvapp.ui.cinematic

import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DecodeFormat
import com.iptvapp.data.local.PreferencesManager

/** The picture behind a movie's or series' page in Cinematic. Null on Classic's pages, which have none. */
class CineDetail private constructor(private val image: ImageView, private val poster: String?) {

    /** [url]: the provider's wide picture; without one, the poster fills in, dimmed. */
    fun picture(url: String?) {
        val use = url ?: poster?.takeIf { it.isNotBlank() }
        // At the top of a phone's page the poster is the picture; behind a whole page it stays dim.
        image.alpha = if (url != null) 1f else if (CinePhone.on(image.context)) 0.85f else 0.35f
        if (use == null) { Glide.with(image).clear(image); return }
        Glide.with(image).load(use).format(DecodeFormat.PREFER_RGB_565).override(960, 540).centerCrop().dontAnimate().into(image)
    }

    companion object {
        /** [first]: where the remote starts, once the page has a size. */
        fun of(image: ImageView?, scrim: View?, prefs: PreferencesManager, poster: String?, first: View? = null): CineDetail? {
            if (image == null || scrim == null) return null
            val bg = prefs.baseThemeNow().backgroundColor
            fun fade(alpha: Int) = ColorUtils.setAlphaComponent(bg, alpha)
            if (CinePhone.on(image.context)) return phone(image, scrim, poster, bg)
            scrim.background = android.graphics.drawable.LayerDrawable(arrayOf(
                GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(fade(240), fade(190), fade(70), fade(40))),
                GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(fade(90), fade(60), fade(235))),
            ))
            // The page keeps clear of a phone's bars; the picture goes under them.
            val page = (image.parent as android.view.ViewGroup).let { it.getChildAt(it.childCount - 1) }
            if (page is android.widget.ScrollView) androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(page) { v, insets ->
                val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
            first?.post { if (first.isShown) first.requestFocus() }
            return CineDetail(image, poster).also { it.picture(null) }
        }

        /** A phone: the picture is the top of the page, under its bars, and fades out where the words start. */
        private fun phone(image: ImageView, scrim: View, poster: String?, bg: Int): CineDetail {
            fun fade(alpha: Int) = ColorUtils.setAlphaComponent(bg, alpha)
            scrim.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(fade(110), fade(10), fade(60), fade(190), fade(255)))
            val root = image.rootView.findViewById<View>(android.R.id.content) ?: image
            // Less of a small screen, so what can be done with the title is in sight there too.
            root.findViewById<View>(com.iptvapp.R.id.cineDetailHead)?.let { head ->
                val most = (image.resources.displayMetrics.heightPixels * (if (image.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) 0.44f else 0.6f)).toInt()
                if (head.layoutParams.height > most) head.layoutParams = head.layoutParams.apply { height = most }
            }
            val back = root.findViewById<View>(com.iptvapp.R.id.btnBack)
            val page = root.findViewById<View>(com.iptvapp.R.id.cineDetailPage)
            if (back != null && page != null) androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(page) { v, insets ->
                val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
                back.translationY = bars.top.toFloat()
                back.translationX = bars.left.toFloat()
                v.setPadding(bars.left, 0, bars.right, bars.bottom)
                insets
            }
            return CineDetail(image, poster).also { it.picture(null) }
        }
    }
}
