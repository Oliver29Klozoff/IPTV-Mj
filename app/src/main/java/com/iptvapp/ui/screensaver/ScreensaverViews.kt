package com.iptvapp.ui.screensaver

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target

/** The screensaver's look: dark, warm-white type, one cool accent shared with the rest of MKTV's newer screens. */
internal object SsStyle {
    val INK = Color.parseColor("#F4F1EC")
    val SOFT = Color.parseColor("#C9C4BC")
    val DIM = Color.parseColor("#8E8A84")
    val ACCENT = Color.parseColor("#8FC1FF")
    val GOLD = Color.parseColor("#E8C27A")
    val LIVE = Color.parseColor("#FF6B5E")
    val CARD = Color.parseColor("#CC14181D")
    val CARD_FOCUS = Color.parseColor("#E61E2630")
    val BG = Color.parseColor("#07090B")

    val thin: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    val regular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val condensed: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    val display: Typeface = Typeface.create("serif", Typeface.BOLD)
}

/** Builds the screensaver's pieces at one scale (TV or phone). */
internal class SsKit(private val context: Context, val scale: Float) {

    fun dp(v: Float): Int = (v * context.resources.displayMetrics.density + 0.5f).toInt()
    fun dp(v: Int): Int = dp(v.toFloat())

    fun text(size: Float, color: Int = SsStyle.INK, face: Typeface = SsStyle.regular, lines: Int = 1): TextView =
        TextView(context).apply {
            textSize = size * scale
            setTextColor(color)
            typeface = face
            if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
            includeFontPadding = false
            setShadowLayer(dp(6).toFloat(), 0f, dp(1).toFloat(), Color.argb(150, 0, 0, 0))
        }

    /** Small spaced capitals above a section. */
    fun eyebrow(label: String, color: Int = SsStyle.GOLD): TextView = text(13f, color, SsStyle.condensed).apply {
        text = label.uppercase()
        letterSpacing = 0.18f
    }

    fun rounded(color: Int, radius: Float = 14f, stroke: Int = 0, strokeColor: Int = Color.TRANSPARENT): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (stroke > 0) setStroke(stroke, strokeColor)
        }

    /** A focusable tile: lifts and gets an accent edge when the remote lands on it. */
    fun card(radius: Float = 14f): FrameLayout = FrameLayout(context).apply {
        isFocusable = true
        isClickable = true
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), rounded(SsStyle.CARD_FOCUS, radius, dp(3), SsStyle.ACCENT))
            addState(intArrayOf(android.R.attr.state_pressed), rounded(SsStyle.CARD_FOCUS, radius, dp(3), SsStyle.ACCENT))
            addState(intArrayOf(), rounded(SsStyle.CARD, radius))
        }
        setOnFocusChangeListener { v, has ->
            v.animate().scaleX(if (has) 1.05f else 1f).scaleY(if (has) 1.05f else 1f).translationZ(if (has) dp(8).toFloat() else 0f)
                .setDuration(160).start()
        }
    }

    /** A pill button, filled when [primary]. */
    fun button(label: String, primary: Boolean = false, onClick: () -> Unit): TextView = text(16f, if (primary) SsStyle.BG else SsStyle.INK, SsStyle.medium).apply {
        text = label
        gravity = Gravity.CENTER
        isFocusable = true
        isClickable = true
        setPadding(dp(22 * scale), dp(11 * scale), dp(22 * scale), dp(11 * scale))
        setShadowLayer(0f, 0f, 0f, 0)
        val normal = if (primary) rounded(SsStyle.INK, 40f) else rounded(Color.argb(90, 255, 255, 255), 40f)
        val focused = rounded(SsStyle.ACCENT, 40f, dp(2), Color.WHITE)
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), focused)
            addState(intArrayOf(), normal)
        }
        setOnFocusChangeListener { v, has ->
            (v as TextView).setTextColor(if (has || primary) SsStyle.BG else SsStyle.INK)
            v.animate().scaleX(if (has) 1.06f else 1f).scaleY(if (has) 1.06f else 1f).setDuration(140).start()
        }
        setOnClickListener { onClick() }
    }

    /** A thin progress line (0–1). */
    fun progress(fraction: Float, color: Int = SsStyle.ACCENT): SsProgressBar = SsProgressBar(context, color).apply {
        value = fraction
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4))
    }

    fun row(): LinearLayout = WrapLinear(context).apply { orientation = LinearLayout.HORIZONTAL }
    fun column(): LinearLayout = WrapLinear(context).apply { orientation = LinearLayout.VERTICAL }

    /**
     * A LinearLayout whose children are sized to their content unless told otherwise. (A plain
     * vertical one stretches a child added without sizes to its widest sibling, which cut the big
     * clock down to "8:…".)
     */
    private class WrapLinear(context: Context) : LinearLayout(context) {
        override fun generateDefaultLayoutParams(): LayoutParams =
            LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    fun lp(w: Int = ViewGroup.LayoutParams.WRAP_CONTENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, top: Int = 0, end: Int = 0) =
        LinearLayout.LayoutParams(w, h).apply { topMargin = dp(top); marginEnd = dp(end) }

    /** Loads artwork the way the rest of MKTV does (Glide), small and in 16-bit colour to spare memory. */
    fun image(view: ImageView, url: String?, w: Int, h: Int, onDone: ((Boolean) -> Unit)? = null) {
        if (url.isNullOrBlank()) { view.setImageDrawable(null); onDone?.invoke(false); return }
        Glide.with(view).load(url)
            .format(DecodeFormat.PREFER_RGB_565)
            .override(w, h)
            .centerCrop()
            .listener(object : RequestListener<Drawable> {
                override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                    onDone?.invoke(false); return false
                }
                override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                    onDone?.invoke(true); return false
                }
            })
            .into(view)
    }

    /** A letter tile for a channel without a logo. */
    fun initials(name: String): Drawable = object : ColorDrawable(Color.parseColor("#26303A")) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SsStyle.SOFT; typeface = SsStyle.condensed; textAlign = Paint.Align.CENTER }
        override fun draw(canvas: Canvas) {
            super.draw(canvas)
            val b = bounds
            p.textSize = b.height() * 0.38f
            val label = name.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1) }.uppercase()
            canvas.drawText(label, b.exactCenterX(), b.exactCenterY() - (p.descent() + p.ascent()) / 2, p)
        }
    }
}

/** A thin rounded progress line (0–1). */
internal class SsProgressBar(context: Context, color: Int) : View(context) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Color.argb(70, 255, 255, 255) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    var value = 0f
        set(v) { field = v; invalidate() }
    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, track)
        canvas.drawRoundRect(0f, 0f, width * value.coerceIn(0f, 1f), height.toFloat(), r, r, fill)
    }
}

/**
 * "Scenic light": slow drifting colour clouds drawn on the device, for the photo slideshow when no
 * artwork or photos are wanted. Redraws about ten times a second only while animated.
 */
internal class ScenicView(context: Context) : View(context) {
    var animated = true
        set(v) { field = v; invalidate() }
    var palette = 0
        set(v) { field = v; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val start = SystemClock.elapsedRealtime()
    private val palettes = listOf(
        intArrayOf(0xFF0B1F3A.toInt(), 0xFF1D6B7A.toInt(), 0xFF5A2E6E.toInt(), 0xFF0E3B2E.toInt()),
        intArrayOf(0xFF2A0F1E.toInt(), 0xFFB0563A.toInt(), 0xFF6B2C55.toInt(), 0xFF1A2440.toInt()),
        intArrayOf(0xFF081B16.toInt(), 0xFF2F7D5B.toInt(), 0xFF1C4C7A.toInt(), 0xFF3B2A12.toInt()),
    )

    override fun onDraw(canvas: Canvas) {
        val c = palettes[palette.mod(palettes.size)]
        val t = if (animated) (SystemClock.elapsedRealtime() - start) / 1000.0 else 0.0
        val w = width.toFloat(); val h = height.toFloat()
        paint.shader = LinearGradient(0f, 0f, w, h, c[0], Color.BLACK, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint)
        for (i in 1..3) {
            val a = t / (40.0 + i * 17) + i * 2.1
            val cx = (w * (0.5 + 0.38 * Math.cos(a))).toFloat()
            val cy = (h * (0.5 + 0.34 * Math.sin(a * 1.3))).toFloat()
            val r = maxOf(w, h) * (0.45f + 0.1f * i)
            paint.shader = RadialGradient(cx, cy, r, Color.argb(120, Color.red(c[i]), Color.green(c[i]), Color.blue(c[i])), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, r, paint)
        }
        if (animated && isShown) postInvalidateDelayed(100)
    }
}

/**
 * Two stacked images that cross-fade from one picture to the next, with an optional slow zoom
 * ("Ken Burns"). Only two bitmaps are ever held.
 */
internal class Backdrop(context: Context, private val kit: SsKit) : FrameLayout(context) {
    private val a = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val b = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
    private var showingA = true
    private var zoom: ValueAnimator? = null
    var zoomMs = 40_000L
    var animated = true
    var fadeMs = 1_400L
    private var token = 0

    init {
        addView(a, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(b, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun show(url: String?, w: Int, h: Int) {
        val next = if (showingA) b else a
        val current = if (showingA) a else b
        val mine = ++token
        kit.image(next, url, w, h) { ok ->
            if (mine != token) return@image
            if (!ok) { next.setImageDrawable(null) }
            swap(current, next)
        }
    }

    fun showFile(file: java.io.File, w: Int, h: Int) {
        val next = if (showingA) b else a
        val current = if (showingA) a else b
        val mine = ++token
        Glide.with(next).load(file).format(DecodeFormat.PREFER_RGB_565).override(w, h).centerCrop().into(next)
        postDelayed({ if (mine == token) swap(current, next) }, 400)
    }

    /** Lets both pictures go (Glide also frees them by itself when the screen closes). */
    fun clear() {
        token++
        zoom?.cancel()
        val activity = context as? android.app.Activity
        if (activity == null || !activity.isDestroyed) { Glide.with(a).clear(a); Glide.with(b).clear(b) }
        a.setImageDrawable(null); b.setImageDrawable(null)
    }

    private fun swap(current: ImageView, next: ImageView) {
        showingA = next === a
        zoom?.cancel()
        next.scaleX = 1f; next.scaleY = 1f
        if (animated) {
            next.animate().alpha(1f).setDuration(fadeMs).start()
            current.animate().alpha(0f).setDuration(fadeMs).withEndAction {
                if (current.alpha == 0f) Glide.with(current).clear(current)
            }.start()
            zoom = ValueAnimator.ofFloat(1f, 1.08f).apply {
                duration = zoomMs
                addUpdateListener { v -> val s = v.animatedValue as Float; next.scaleX = s; next.scaleY = s }
                start()
            }
        } else {
            next.alpha = 1f; current.alpha = 0f
            Glide.with(current).clear(current)
        }
    }

    override fun onDetachedFromWindow() {
        zoom?.cancel()
        super.onDetachedFromWindow()
    }
}

/**
 * Holds one child at its full natural height, centred, and scales it down evenly when it is
 * taller than the box (a plain FrameLayout would cut the bottom off instead).
 */
class FitBox(context: Context) : ViewGroup(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        getChildAt(0)?.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val child = getChildAt(0) ?: return
        val room = b - t
        val need = child.measuredHeight
        val fit = if (need > room && need > 0) room.toFloat() / need else 1f
        val top = ((room - need) / 2)
        child.layout(0, top, child.measuredWidth, top + need)
        child.pivotX = 0f
        child.pivotY = need / 2f
        child.scaleX = fit
        child.scaleY = fit
    }
}
