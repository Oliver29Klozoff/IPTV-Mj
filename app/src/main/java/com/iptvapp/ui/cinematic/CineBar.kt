package com.iptvapp.ui.cinematic

import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import com.iptvapp.R
import com.iptvapp.databinding.ViewCineBarBinding

/**
 * The bar along the top of the TV in Cinematic: MKTV, the places, and the time. It stays there on
 * Home and in every section of that screen, with the place you are in marked.
 */
class CineBar(val b: ViewCineBarBinding, private val open: (String) -> Unit, private val openMore: (List<CineHomeModel.NavItem>) -> Unit) {

    private var style: CineStyle? = null
    private var items: List<CineHomeModel.NavItem> = emptyList()
    private var more: List<CineHomeModel.NavItem> = emptyList()
    private var current = HOME
    private val ctx get() = b.root.context

    init { b.root.setTag(R.id.theme_engine_skip, true) }

    val hasFocus get() = b.cineNav.hasFocus()

    fun style(s: CineStyle) {
        style = s
        val bg = s.theme.backgroundColor
        fun fade(alpha: Int) = ColorUtils.setAlphaComponent(bg, alpha)
        b.cineBarSolid.setBackgroundColor(bg)
        b.cineTopBar.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(fade(235), fade(180), fade(0)))
        b.cineWordmark.setTextColor(s.accent.start)
        b.cineClock.setTextColor(s.text)
        draw()
    }

    /** [shown]: sidebar entries showing now (Customize Sidebar); [extra] always go under More. */
    fun places(shown: List<String>, extra: List<CineHomeModel.NavItem>) {
        val (bar, rest) = CineHomeModel.bar(shown)
        if (bar == items && rest + extra == more) return
        items = bar
        more = rest + extra
        draw()
    }

    /** The place that is open. One that lives under More marks More. */
    fun current(id: String) {
        if (id == current) return
        current = id
        draw()
    }

    /** 0: see-through over a picture. 1: solid, with things passing under it. */
    fun solid(amount: Float) { b.cineBarSolid.alpha = amount }

    fun clock(text: CharSequence) { b.cineClock.text = text }

    private fun draw() {
        val s = style ?: return
        val focused = (0 until b.cineNav.childCount).firstOrNull { b.cineNav.getChildAt(it).isFocused }
        b.cineNav.removeAllViews()
        fun add(label: String, here: Boolean, click: () -> Unit) = b.cineNav.addView(TextView(ctx).apply {
            text = label
            textSize = 17f
            typeface = ResourcesCompat.getFont(ctx, R.font.barlow_semibold)
            gravity = android.view.Gravity.CENTER
            minHeight = s.dp(38)
            setPadding(s.dp(14), 0, s.dp(14), 0)
            isFocusable = true
            isClickable = true
            isSelected = here
            if (here) contentDescription = ctx.getString(R.string.cine_place_open, label)
            s.nav(this, here)
            setOnClickListener { click() }
        })
        items.forEach { item -> add(item.label, item.id == current) { open(item.id) } }
        if (more.isNotEmpty()) add(ctx.getString(R.string.cine_more), items.none { it.id == current }) { openMore(more) }
        focused?.let { b.cineNav.getChildAt(it.coerceAtMost(b.cineNav.childCount - 1))?.requestFocus() }
    }

    /** The remote on the place that is open (or the first one). */
    fun focus(): Boolean {
        val at = (0 until b.cineNav.childCount).map { b.cineNav.getChildAt(it) }
        return (at.firstOrNull { it.isSelected } ?: at.firstOrNull())?.requestFocus() == true
    }

    /** On the bar's Home, where one more Back leaves MKTV. */
    val onHome: Boolean get() = items.firstOrNull()?.id == HOME && b.cineNav.getChildAt(0)?.isFocused == true

    /** Left at the first place and Right at the last stay put. */
    fun atEnd(right: Boolean): Boolean {
        val n = b.cineNav.childCount
        return n == 0 || b.cineNav.getChildAt(if (right) n - 1 else 0).isFocused
    }

    var visible: Boolean
        get() = b.root.visibility == View.VISIBLE
        set(value) { b.root.visibility = if (value) View.VISIBLE else View.GONE }

    companion object { const val HOME = "home" }
}
