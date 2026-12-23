package com.iptvapp.ui.cinematic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import androidx.core.graphics.ColorUtils
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition

/**
 * A background with a picture across the top [share] of it, dark on the left where the words are and
 * gone at its foot. [tall]: a phone held upright, with the words under the picture, so nothing is
 * dark on the left; only the top, behind the title bar, and the foot.
 */
class CineBackdrop(private val share: Float, private val tall: Boolean = false) : Drawable() {
    /** Shown while there is no picture: a quiet tint of its own, from the top down (0: none). */
    var wash = 0
        set(value) { field = value; invalidateSelf() }
    var color = 0xFF000000.toInt()
        set(value) { field = value; invalidateSelf() }
    private var image: Bitmap? = null
        set(value) { field = value; invalidateSelf() }
    // The picture on screen, and the one on its way to replace it.
    private var shown: CustomTarget<Bitmap>? = null
    private var coming: CustomTarget<Bitmap>? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val shade = Paint()
    private val fit = Matrix()

    /** Shows [url] behind [view] (null: only the colour). The one before it stays until this one is here. */
    fun load(view: View, url: String?) {
        val glide = Glide.with(view)
        coming?.let { coming = null; glide.clear(it) }
        fun none() { shown?.let { shown = null; glide.clear(it) }; image = null }
        if (url.isNullOrBlank()) { none(); return }
        coming = object : CustomTarget<Bitmap>(960, 540) {
            override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                val before = shown
                shown = this
                coming = null
                image = resource
                if (before != null && before !== this) view.post { glide.clear(before) }
            }
            // Another title's picture isn't left behind this one's words.
            override fun onLoadFailed(errorDrawable: Drawable?) { if (coming === this) { coming = null; view.post { if (coming == null) none() } } }
            // Given back: it must not be drawn again.
            override fun onLoadCleared(placeholder: Drawable?) { if (shown === this) { shown = null; image = null } }
        }.also { glide.asBitmap().load(url).format(DecodeFormat.PREFER_RGB_565).centerCrop().into(it) }
    }

    override fun draw(canvas: Canvas) {
        paint.color = color
        canvas.drawRect(bounds, paint)
        val w = bounds.width().toFloat()
        val h = bounds.height() * share
        val bmp = image?.takeUnless { it.isRecycled }
        if (bmp == null) {
            if (wash == 0) return
            shade.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(wash, ColorUtils.blendARGB(wash, color, 0.55f), color), null, Shader.TileMode.CLAMP)
            canvas.drawRect(bounds.left.toFloat(), bounds.top.toFloat(), bounds.left + w, bounds.top + h, shade)
            return
        }
        val scale = maxOf(w / bmp.width, h / bmp.height)
        fit.setScale(scale, scale)
        fit.postTranslate((w - bmp.width * scale) / 2f, (h - bmp.height * scale) * 0.25f)
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.clipRect(0f, 0f, w, h)
        canvas.drawBitmap(bmp, fit, paint)
        fun fade(a: Int) = ColorUtils.setAlphaComponent(color, a)
        if (tall) {
            shade.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(fade(150), fade(20), fade(30), fade(165), fade(255)), floatArrayOf(0f, 0.2f, 0.42f, 0.7f, 1f), Shader.TileMode.CLAMP)
        } else {
            shade.shader = LinearGradient(0f, 0f, w, 0f, intArrayOf(fade(245), fade(205), fade(80), fade(40)), null, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, w, h, shade)
            shade.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(fade(110), fade(20), fade(150), fade(255)), null, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, w, h, shade)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.OPAQUE
}
