package com.iptvapp.ui.cinematic

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.FontRes
import androidx.core.content.res.ResourcesCompat
import com.iptvapp.R

/**
 * More, on a phone in Cinematic: everything that isn't one of the four other places. Things to watch
 * as tiles, the rest as plain lines, and what the old status strip said (provider, channels, guide)
 * at the end. What is switched off in Settings, or not for a Kids profile, isn't made at all.
 */
class CinePhoneMore(private val column: LinearLayout) {

    data class Tile(val id: String, val label: Int, @DrawableRes val icon: Int)
    data class Line(val id: String, val label: CharSequence, val detail: CharSequence?, @DrawableRes val icon: Int)

    private val ctx = column.context
    var onPick: (String) -> Unit = {}

    fun fill(s: CineStyle, watch: List<Tile>, tools: List<Line>, app: List<Line>, status: CharSequence?) {
        column.removeAllViews()
        heading(s, R.string.cp_section_watch)
        val across = if (ctx.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) 4 else 2
        for (group in watch.chunked(across)) column.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            for (i in 0 until across) addView(group.getOrNull(i)?.let { tile(s, it) } ?: View(ctx),
                LinearLayout.LayoutParams(0, s.dp(64), 1f).apply { if (i < across - 1) marginEnd = s.dp(10) })
        }, wide().apply { bottomMargin = s.dp(10) })
        lines(s, R.string.cp_section_tools, tools)
        lines(s, R.string.cp_section_app, app)
        if (!status.isNullOrBlank()) column.addView(text(13f, R.font.barlow_regular, s.textMuted).apply { text = status; setPadding(0, s.dp(14), 0, 0) }, wide())
    }

    private fun wide() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun text(size: Float, @FontRes font: Int, color: Int) = TextView(ctx).apply {
        textSize = size
        typeface = ResourcesCompat.getFont(ctx, font)
        setTextColor(color)
    }

    private fun heading(s: CineStyle, label: Int) = column.addView(text(18f, R.font.barlow_semibold, s.text).apply {
        setText(label)
        setPadding(0, s.dp(12), 0, s.dp(10))
    }, wide())

    private fun panel(s: CineStyle, radius: Int): RippleDrawable {
        fun shape(color: Int) = GradientDrawable().apply { cornerRadius = s.dp(radius).toFloat(); setColor(color) }
        return RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), shape(0x14FFFFFF), shape(-1))
    }

    private fun icon(@DrawableRes res: Int, color: Int) = ImageView(ctx).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(color)
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun tile(s: CineStyle, t: Tile) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = panel(s, 12)
        setPadding(s.dp(14), 0, s.dp(8), 0)
        isClickable = true
        isFocusable = true
        addView(icon(t.icon, s.accent.start), LinearLayout.LayoutParams(s.dp(24), s.dp(24)))
        addView(text(16f, R.font.barlow_semibold, s.text).apply { setText(t.label); maxLines = 2 },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = s.dp(12) })
        setOnClickListener { onPick(t.id) }
    }

    /** A group of lines on one panel. */
    private fun lines(s: CineStyle, title: Int, all: List<Line>) {
        if (all.isEmpty()) return
        heading(s, title)
        column.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = s.dp(12).toFloat(); setColor(0x0FFFFFFF) }
            clipToOutline = true
            all.forEachIndexed { i, l ->
                if (i > 0) addView(View(ctx).apply { setBackgroundColor(0x12FFFFFF) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = s.dp(52) })
                addView(line(s, l), wide())
            }
        }, wide())
    }

    private fun line(s: CineStyle, l: Line) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = s.dp(58)
        setPadding(s.dp(14), s.dp(8), s.dp(10), s.dp(8))
        setBackgroundResource(R.drawable.home_tab_bg)
        isClickable = true
        isFocusable = true
        addView(icon(l.icon, s.textSoft), LinearLayout.LayoutParams(s.dp(24), s.dp(24)))
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(16f, R.font.barlow_medium, s.text).apply { text = l.label })
            if (!l.detail.isNullOrBlank()) addView(text(13f, R.font.barlow_regular, s.textMuted).apply { text = l.detail })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = s.dp(14) })
        addView(icon(R.drawable.ic_cp_chevron, s.textMuted), LinearLayout.LayoutParams(s.dp(18), s.dp(18)))
        setOnClickListener { onPick(l.id) }
    }
}
