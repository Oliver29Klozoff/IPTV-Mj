package com.iptvapp.ui.cinematic

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import com.iptvapp.R

/**
 * A phone's five places, in Cinematic: along the bottom, or down the left with the phone on its side
 * (the layout's orientation). The same bar on Home and on the guide, so it never moves.
 */
class CineNavBar @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {

    enum class Place(@StringRes val label: Int, @DrawableRes val icon: Int) {
        HOME(R.string.cp_home, R.drawable.ic_cp_home),
        LIVE(R.string.cp_live, R.drawable.ic_cp_live),
        GUIDE(R.string.cp_guide, R.drawable.ic_cp_guide),
        MOVIES(R.string.cp_movies, R.drawable.ic_cp_movies),
        MORE(R.string.cine_more, R.drawable.ic_cp_more),
    }

    private class Item(val root: LinearLayout, val icon: ImageView, val label: TextView)

    private val items = LinkedHashMap<Place, Item>()
    private var style: CineStyle? = null
    var onPick: (Place) -> Unit = {}

    var current: Place? = null
        set(value) {
            if (field == value) return
            field = value
            paint()
        }

    init {
        // Painted here, from the theme (style); not as one of the screen's own panels.
        setTag(R.id.theme_engine_skip, true)
        gravity = Gravity.CENTER
        val dp = resources.displayMetrics.density
        for (place in Place.entries) {
            val icon = ImageView(context).apply {
                setImageResource(place.icon)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val label = TextView(context).apply {
                setText(place.label)
                textSize = 12f
                typeface = ResourcesCompat.getFont(context, R.font.barlow_semibold)
                maxLines = 1
                gravity = Gravity.CENTER
                includeFontPadding = false
            }
            val root = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                contentDescription = context.getString(place.label)
                addView(icon, LayoutParams((54 * dp).toInt(), (28 * dp).toInt()))
                addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = (3 * dp).toInt() })
                setOnClickListener { onPick(place) }
            }
            items[place] = Item(root, icon, label)
        }
        lay()
    }

    /** The XML's orientation is known once it is read; the items share the length evenly either way. */
    private fun lay() {
        removeAllViews()
        for (item in items.values) addView(item.root,
            if (orientation == HORIZONTAL) LayoutParams(0, LayoutParams.MATCH_PARENT, 1f) else LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    /** Movies and Series can both be switched off in Settings; [label] when only Series is left. */
    fun show(place: Place, shown: Boolean, @StringRes label: Int = place.label, @DrawableRes icon: Int = place.icon) {
        val item = items.getValue(place)
        item.root.visibility = if (shown) View.VISIBLE else View.GONE
        item.label.setText(label)
        item.icon.setImageResource(icon)
        item.root.contentDescription = context.getString(label)
        paint()
    }

    fun shows(place: Place) = items.getValue(place).root.visibility == View.VISIBLE

    fun style(s: CineStyle) {
        style = s
        setBackgroundColor(ColorUtils.blendARGB(s.theme.backgroundColor, s.theme.surfaceColor, 0.6f))
        paint()
    }

    private fun paint() {
        val s = style ?: return
        for ((place, item) in items) {
            val on = place == current
            val color = if (on) s.accent.start else s.textMuted
            item.icon.imageTintList = ColorStateList.valueOf(color)
            item.label.setTextColor(if (on) s.text else s.textMuted)
            fun pill(fill: Int) = GradientDrawable().apply { cornerRadius = s.dp(14).toFloat(); setColor(fill) }
            item.icon.background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), pill(if (on) ColorUtils.setAlphaComponent(s.accent.start, 0x2B) else 0), pill(-1))
            item.root.isSelected = on
        }
    }
}
