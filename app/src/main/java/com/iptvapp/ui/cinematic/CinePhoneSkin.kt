package com.iptvapp.ui.cinematic

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.content.res.ResourcesCompat
import com.iptvapp.R

/**
 * The phone's screens that have no Cinematic layout of their own, or draw themselves in code with
 * colours of their own (Family Support, Fix My MKTV, Easy Transfer, Concierge, the screensaver's
 * settings): the same type, panels, accent and title with a way back as everywhere else. CineSkin
 * goes over each screen as it comes forward and as it changes; only looks are touched, never what a
 * button says or does.
 */
internal object CinePhoneSkin {

    /** Buttons those screens fill to say "this one"; here it is the profile's accent. */
    private val CHIEF = setOf(0xFF2B5A8C.toInt(), 0xFF2E6B4F.toInt())
    /** Their plain buttons and panels. */
    private val PANEL = setOf(0xFF1C232B.toInt(), 0xFF2A333D.toInt(), 0xFF22303D.toInt(), 0xFF171C22.toInt(), 0xFF11171D.toInt())
    /** Their headings and links. */
    private val HEADING = setOf(0xFF8FC1FF.toInt(), 0xFFE8C27A.toInt())
    private val QUIET = setOf(0xFFBDB8B0.toInt(), 0xFFB4BEC8.toInt())
    private val INK = setOf(0xFFF4F1EC.toInt())

    /** Screen titles a layout shows in the accent, each in its own size: one look for all of them. */
    private val TITLES = setOf(R.id.tvMovieChannelsTitle, R.id.tvMcgTitle, R.id.tvMcsTitle, R.id.tvCcTitle, R.id.tvCceTitle, R.id.tvSbTitle, R.id.tvSportsTitle)

    /** Screens made in code, whose title is their first line and whose only way back was the phone's own. */
    private val PAGES = setOf("FamilySupportActivity", "DeviceCenterActivity", "FixMyMktvActivity", "EasyTransferActivity", "ConciergeActivity", "ScreensaverSettingsActivity")

    private val SYSTEM_FACES: List<Typeface?> by lazy {
        listOf(null, Typeface.DEFAULT, Typeface.DEFAULT_BOLD, Typeface.SANS_SERIF, Typeface.SERIF, Typeface.create(Typeface.SERIF, Typeface.BOLD),
            Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD), Typeface.defaultFromStyle(Typeface.BOLD), Typeface.create("serif", Typeface.NORMAL), Typeface.create("serif", Typeface.BOLD),
            Typeface.create("sans-serif-medium", Typeface.NORMAL))
    }

    fun apply(activity: Activity, content: View) {
        val s = CinePhone.style(activity)
        val page = activity.javaClass.simpleName in PAGES
        val root = (content as? ViewGroup)?.getChildAt(0)
        if (page || activity is com.iptvapp.ui.easy.EasyHomeActivity) (root?.background as? android.graphics.drawable.ColorDrawable)?.let {
            if (it.color != s.theme.backgroundColor) root.setBackgroundColor(s.theme.backgroundColor)
        }
        if (page) title(activity, content, s)
        walk(content, s)
    }

    private fun walk(v: View, s: CineStyle) {
        if (v.visibility == View.GONE || v.getTag(R.id.theme_engine_skip) == true) return
        if (v is TextView) words(v, s)
        if (v is com.google.android.material.button.MaterialButton && v.id == R.id.btnBack) arrow(v, s)
        if (v is android.widget.ImageButton) plain(v)
        panel(v, s)
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), s)
    }

    private fun words(v: TextView, s: CineStyle) {
        if (v.id in TITLES) {
            if (v.currentTextColor != s.text) v.setTextColor(s.text)
            if (v.getTag(R.id.cine_phone_seen) == null) {
                v.setTag(R.id.cine_phone_seen, true)
                v.textSize = 22f
                v.letterSpacing = 0f
                v.typeface = ResourcesCompat.getFont(v.context, R.font.barlow_semibold)
            }
            return
        }
        when (v.currentTextColor) {
            // A screen's title, at the top of it, in the accent: white, as on every other one.
            s.accent.start -> if (!v.isClickable && v.textSize >= 19.5f * v.resources.displayMetrics.scaledDensity && atTop(v)) { v.setTextColor(s.text); v.textSize = 22f; v.letterSpacing = 0f }
            in HEADING -> v.setTextColor(s.accent.start)
            in QUIET -> v.setTextColor(s.textSoft)
            in INK -> v.setTextColor(s.text)
        }
        if (v.getTag(R.id.cine_phone_seen) != null) return
        v.setTag(R.id.cine_phone_seen, true)
        // A title in capitals of its own, the only one left on a phone.
        if (v.text?.toString() == "MULTI-VIEW") v.text = v.context.getString(R.string.cp_multiview)
        val face = v.typeface
        if (SYSTEM_FACES.any { it == face }) v.typeface = ResourcesCompat.getFont(v.context,
            if (v is Button || face?.isBold == true) R.font.barlow_semibold else R.font.barlow_regular)
    }

    private fun atTop(v: View): Boolean {
        val at = IntArray(2)
        v.getLocationInWindow(at)
        return v.height > 0 && at[1] < 110 * v.resources.displayMetrics.density
    }

    /** "Back" in a box: the arrow every other screen has. */
    private fun arrow(v: com.google.android.material.button.MaterialButton, s: CineStyle) {
        if (v.text.isNullOrEmpty()) return
        v.contentDescription = v.context.getString(R.string.cp_back)
        v.text = ""
        v.setIconResource(R.drawable.ic_cp_back)
        v.iconSize = s.dp(24)
        v.iconPadding = 0
        v.iconGravity = com.google.android.material.button.MaterialButton.ICON_GRAVITY_TEXT_START
        v.iconTint = ColorStateList.valueOf(s.text)
        v.strokeWidth = 0
        v.minWidth = 0
        v.minimumWidth = 0
        v.setPadding(s.dp(12), 0, s.dp(12), 0)
        v.backgroundTintList = ColorStateList.valueOf(0)
    }

    /** The arrow back at the start of a title row has no box of its own. */
    private fun plain(v: android.widget.ImageButton) {
        if (v.getTag(R.id.cine_phone_seen) != null || v.height == 0) return
        v.setTag(R.id.cine_phone_seen, true)
        val at = IntArray(2)
        v.getLocationInWindow(at)
        if (!atTop(v) || at[0] > 28 * v.resources.displayMetrics.density) return
        v.setBackgroundResource(R.drawable.home_tab_bg)
        if (v.contentDescription?.startsWith("Back") == true) v.setImageResource(R.drawable.ic_cp_back)
    }

    /** The shape a background shows now, out of any ripple and states around it. */
    private fun shapeOf(d: android.graphics.drawable.Drawable?): GradientDrawable? = when (d) {
        is GradientDrawable -> d
        is StateListDrawable -> shapeOf(d.current)
        is android.graphics.drawable.LayerDrawable -> (0 until d.numberOfLayers).firstOrNull { d.getId(it) != android.R.id.mask }?.let { shapeOf(d.getDrawable(it)) }
        else -> null
    }

    private fun panel(v: View, s: CineStyle) {
        val shape = shapeOf(v.background) ?: return
        val color = shape.color?.defaultColor ?: return
        fun round(c: Int) = GradientDrawable().apply { cornerRadius = s.dp(12).toFloat(); setColor(c) }
        when {
            // A light button with dark words is how a few screens say "start here".
            // Several big ones under each other are choices, not one thing to do: panels.
            color in CHIEF && v.minimumHeight >= s.dp(90) || color in CHIEF && v is TextView && v.minHeight >= s.dp(90) ->
                v.background = RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), round(0x1AFFFFFF), round(-1))
            color in CHIEF || v is TextView && v.isClickable && light(color) && !light(v.currentTextColor) -> {
                v.background = RippleDrawable(ColorStateList.valueOf(0x33000000), StateListDrawable().apply {
                    addState(intArrayOf(-android.R.attr.state_enabled), round(0x21FFFFFF))
                    addState(intArrayOf(), GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, s.accent.stops).apply { cornerRadius = s.dp(12).toFloat() })
                }, round(-1))
                (v as? TextView)?.setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(s.textMuted, s.accent.onAccent)))
            }
            color in PANEL -> v.background = if (v.isClickable) RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), round(0x17FFFFFF), round(-1)) else round(0x12FFFFFF)
        }
    }

    private fun light(c: Int) = c ushr 24 == 0xFF && androidx.core.graphics.ColorUtils.calculateLuminance(c) > 0.7

    /** The first large line of a page made in code: the title, with the arrow back every other screen has. */
    private fun title(activity: Activity, content: View, s: CineStyle) {
        val v = firstLarge(content, 24 * activity.resources.displayMetrics.scaledDensity) ?: return
        if (v.getTag(R.id.cine_own_focus) == true) return
        v.setTag(R.id.cine_own_focus, true)
        v.textSize = 23f
        v.setTextColor(s.text)
        val arrow = androidx.core.content.ContextCompat.getDrawable(activity, R.drawable.ic_cp_back)?.mutate()
        arrow?.setTint(s.text)
        v.setCompoundDrawablesRelativeWithIntrinsicBounds(arrow, null, null, null)
        v.compoundDrawablePadding = s.dp(10)
        v.gravity = android.view.Gravity.CENTER_VERTICAL
        v.minHeight = s.dp(48)
        v.isClickable = true
        v.setBackgroundResource(R.drawable.home_tab_bg)
        v.setOnClickListener { (activity as? ComponentActivity)?.onBackPressedDispatcher?.onBackPressed() ?: activity.finish() }
        androidx.core.view.ViewCompat.replaceAccessibilityAction(v, androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
            activity.getString(R.string.cp_back), null)
    }

    private fun firstLarge(v: View, size: Float): TextView? {
        if (v.visibility != View.VISIBLE) return null
        if (v is TextView && v !is Button) return v.takeIf { it.textSize >= size - 0.5f }
        if (v is ViewGroup) for (i in 0 until v.childCount) firstLarge(v.getChildAt(i), size)?.let { return it }
        return null
    }
}
