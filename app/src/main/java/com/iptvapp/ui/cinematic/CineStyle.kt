package com.iptvapp.ui.cinematic

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.iptvapp.data.theme.AppBaseTheme
import com.iptvapp.util.RackAccent

/** The Cinematic look's shared pieces: surfaces from the theme, one accent, one focus frame. */
class CineStyle(val context: Context, val theme: AppBaseTheme, val accent: RackAccent.Accent) {
    private val density = context.resources.displayMetrics.density
    fun dp(v: Float) = (v * density + 0.5f).toInt()
    fun dp(v: Int) = dp(v.toFloat())

    val text = 0xFFF3F6F7.toInt()
    val textSoft = 0xFFB6C0C6.toInt()
    val textMuted = 0xFF8C979E.toInt()

    /** The filled button (Resume, Watch): accent, with a light frame under the remote. */
    fun fill(button: TextView) {
        fun shape(radius: Int) = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, accent.stops).apply { cornerRadius = dp(radius).toFloat() }
        // A white ring with a dark line inside it, so it shows on any accent, white ones too.
        fun plain(radius: Int, color: Int) = GradientDrawable().apply { cornerRadius = dp(radius).toFloat(); setColor(color) }
        val focused = LayerDrawable(arrayOf(plain(RADIUS, Color.WHITE), plain(RADIUS - 2, theme.backgroundColor), shape(RADIUS - 4))).apply {
            setLayerInset(1, dp(2), dp(2), dp(2), dp(2))
            setLayerInset(2, dp(4), dp(4), dp(4), dp(4))
        }
        button.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), shape(RADIUS))
        }
        button.setTextColor(accent.onAccent)
        lift(button)
    }

    /** The second button (TV Guide): see-through until focused. */
    fun outline(button: TextView) {
        button.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                cornerRadius = dp(RADIUS).toFloat(); setColor(0x33FFFFFF); setStroke(dp(3), accent.start)
            })
            addState(intArrayOf(), GradientDrawable().apply { cornerRadius = dp(RADIUS).toFloat(); setColor(0x26FFFFFF) })
        }
        button.setTextColor(text)
        lift(button)
    }

    /** A place in the top bar: accent text and underline for where you are, a filled pill under the remote. */
    fun nav(item: TextView, current: Boolean) {
        item.setTag(com.iptvapp.R.id.cine_own_focus, true)
        val r = dp(18).toFloat()
        item.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, accent.stops).apply { cornerRadius = r })
            addState(intArrayOf(), GradientDrawable().apply { cornerRadius = r; setColor(if (current) 0x1FFFFFFF else Color.TRANSPARENT) })
        }
        item.setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(accent.onAccent, if (current) accent.start else textSoft)))
    }

    /** A choice in a row of choices (genres, days): a pill, filled while chosen. */
    fun chip(item: TextView, chosen: Boolean) {
        val r = dp(18).toFloat()
        fun plain(color: Int) = GradientDrawable().apply { cornerRadius = r; setColor(color) }
        item.setTag(com.iptvapp.R.id.cine_filled, if (chosen) true else null)
        item.background = StateListDrawable().apply {
            if (chosen) addState(intArrayOf(), GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, accent.stops).apply { cornerRadius = r })
            else {
                addState(intArrayOf(android.R.attr.state_focused), plain(0x33FFFFFF))
                addState(intArrayOf(), plain(0x14FFFFFF))
            }
        }
        item.setTextColor(if (chosen) accent.onAccent else textSoft)
    }

    /** A picture's frame: rounded, with the accent around it while focused. Goes on the picture, not the text under it. */
    fun card(frame: View) {
        val r = dp(RADIUS).toFloat()
        frame.background = GradientDrawable().apply { cornerRadius = r; setColor(theme.cardColor) }
        frame.foreground = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = r; setStroke(dp(3), accent.start) })
            addState(intArrayOf(), GradientDrawable().apply { cornerRadius = r; setStroke(dp(1), 0x14FFFFFF) })
        }
        frame.clipToOutline = true
        frame.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, r)
        }
    }

    /** A little bigger under the remote. */
    fun lift(v: View) {
        v.setTag(com.iptvapp.R.id.cine_own_focus, true)
        v.setOnFocusChangeListener { view, focused ->
            val s = if (focused) 1.05f else 1f
            view.animate().scaleX(s).scaleY(s).setDuration(130).start()
        }
    }

    fun progress(bar: ProgressBar) {
        val r = dp(2).toFloat()
        val track = GradientDrawable().apply { cornerRadius = r; setColor(0x40FFFFFF) }
        val done = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, accent.stops).apply { cornerRadius = r }
        bar.progressDrawable = LayerDrawable(arrayOf(track, ClipDrawable(done, Gravity.START, ClipDrawable.HORIZONTAL))).apply {
            setId(0, android.R.id.background); setId(1, android.R.id.progress)
        }
    }

    /** Behind a channel logo or a missing poster: a quiet tint from the title, never the same for all. */
    fun tint(seed: String): GradientDrawable {
        val hue = (seed.hashCode() and 0x7FFFFFFF) % 360
        val top = ColorUtils.blendARGB(theme.cardColor, Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.45f, 0.42f)), 0.55f)
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(top, theme.surfaceColor)).apply { cornerRadius = dp(RADIUS).toFloat() }
    }

    companion object { const val RADIUS = 8 }
}
