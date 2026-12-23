package com.iptvapp.ui.cinematic

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.TextView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.iptvapp.R
import com.iptvapp.databinding.ItemCategoryBinding
import com.iptvapp.databinding.ItemChannelBinding

/**
 * A channel in a list, and a category as a chip, on a phone in Cinematic. The lists and what a tap
 * does are Classic's; after a row is filled, this shows the same things the Cinematic way: what is
 * on first, large, with its time left and how far it is. Does nothing on any other screen.
 */
object CineChannelRow {

    /** What is on, read from the lists' own line ("NOW: Rivers of Ice (41m)  •  NEXT: Sunday Table"). */
    data class Airing(val now: String?, val minutesLeft: Int?, val next: String?)

    private val NEXT = Regex("\\s+(?:•\\s+)?NEXT: ")
    private val LEFT = Regex("\\s*\\((\\d+)m\\)$")

    fun read(line: String?): Airing {
        val text = line?.trim().orEmpty()
        if (!text.startsWith("NOW: ")) return Airing(null, null, null)
        val cut = NEXT.find(text)
        val now = text.substring(5, cut?.range?.first ?: text.length).trim()
        val left = LEFT.find(now)
        return Airing(now.removeRange(left?.range ?: IntRange.EMPTY).trim().ifEmpty { null }, left?.groupValues?.get(1)?.toIntOrNull(),
            cut?.let { text.substring(it.range.last + 1).trim().ifEmpty { null } })
    }

    fun under(context: Context, a: Airing): String = listOfNotNull(
        a.minutesLeft?.takeIf { it > 0 }?.let { context.getString(R.string.cp_minutes_left, it) },
        a.next?.let { context.getString(R.string.cp_next, it) },
    ).joinToString("  ·  ")

    /** [guide] null: not loaded yet; [hasGuide] false: this list never shows one (recently watched). */
    fun show(b: ItemChannelBinding, name: String, icon: String?, guide: String?, progress: Int?, favorite: Boolean, other: Boolean = false, hasGuide: Boolean = true) {
        val ctx = b.root.context
        if (!CinePhone.on(ctx)) return
        val s = CinePhone.style(ctx)
        val a = read(guide)
        // With nothing on to lead with, the channel's name does.
        val line = a.now ?: if (hasGuide && guide == null) ctx.getString(R.string.cp_loading) else ctx.getString(R.string.cine_no_info)
        if (hasGuide) {
            b.tvEpgNow.visibility = View.VISIBLE
            b.tvEpgNow.text = line
            b.tvEpgNow.setTextColor(if (a.now != null) s.text else s.textMuted)
            b.tvChannelName.textSize = 13f
            b.tvChannelName.setTextColor(s.textSoft)
        } else {
            b.tvEpgNow.visibility = View.GONE
            b.tvChannelName.textSize = 16f
            b.tvChannelName.setTextColor(s.text)
        }
        val under = under(ctx, a)
        b.tvEpgNext?.text = under
        b.tvEpgNext?.visibility = if (under.isEmpty()) View.GONE else View.VISIBLE
        b.epgProgressBar?.let { bar ->
            if (bar.getTag(R.id.cine_picture_of) != s.accent) { s.progress(bar); bar.setTag(R.id.cine_picture_of, s.accent) }
            bar.visibility = if (a.now != null && progress != null && progress > 0) View.VISIBLE else View.GONE
            bar.progress = progress ?: 0
        }
        star(b.ivFavorite, favorite, s)
        // Whose channel it is matters only for another provider's.
        if (!other) b.tvServerNickname?.visibility = View.GONE
        b.root.contentDescription = listOf(name, line, under).filter { it.isNotBlank() }.joinToString(", ")
        logo(b, s, name, icon)
        playing(b.root, s)
    }

    fun star(view: android.widget.ImageView, on: Boolean, s: CineStyle) {
        view.setImageResource(if (on) R.drawable.ic_cp_star_on else R.drawable.ic_cp_star)
        view.colorFilter = null
        view.imageTintList = ColorStateList.valueOf(if (on) s.accent.start else s.textMuted)
        view.contentDescription = view.context.getString(if (on) R.string.cp_favorite_remove else R.string.cp_favorite_add)
    }

    /** The channel on the player: a quiet panel in the accent, not a bright one. */
    private fun playing(row: View, s: CineStyle) {
        if (!row.isSelected) return
        row.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = s.dp(10).toFloat()
            setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(s.accent.start, 0x24))
        }
    }

    /** Its logo on a tile of its own colour; its name there when it has none, or it won't load. */
    private fun logo(b: ItemChannelBinding, s: CineStyle, name: String, icon: String?) {
        val words: TextView = b.tvCineLogoWords ?: return
        b.channelLogoOverlay?.background = s.tint(name)
        words.text = name
        words.visibility = View.VISIBLE
        val image = b.ivChannelLogo
        image.background = null
        if (icon.isNullOrBlank()) { Glide.with(image).clear(image); image.setImageDrawable(null); return }
        Glide.with(image).load(icon).listener(object : RequestListener<Drawable> {
            override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirst: Boolean): Boolean { words.visibility = View.VISIBLE; return false }
            override fun onResourceReady(d: Drawable, model: Any, target: Target<Drawable>?, source: DataSource, isFirst: Boolean): Boolean { words.visibility = View.INVISIBLE; return false }
        }).into(image)
    }

    /** A category: a pill, filled with the accent while it is the one showing. */
    fun chip(b: ItemCategoryBinding, chosen: Boolean) {
        val ctx = b.root.context
        if (!CinePhone.on(ctx)) return
        val s = CinePhone.style(ctx)
        val r = s.dp(18).toFloat()
        b.root.background = if (chosen) android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, s.accent.stops).apply { cornerRadius = r }
            else android.graphics.drawable.GradientDrawable().apply { cornerRadius = r; setColor(0x17FFFFFF) }
        val color = if (chosen) s.accent.onAccent else s.textSoft
        b.tvCategoryName.setTextColor(color)
        b.ivCategoryStar.imageTintList = ColorStateList.valueOf(if (chosen) s.accent.onAccent else s.accent.start)
        // Another provider's colour, only on its own categories.
        b.viewCategoryProviderStripe?.let { stripe ->
            val own = (stripe.background as? android.graphics.drawable.ColorDrawable)?.color ?: 0
            stripe.visibility = if (own ushr 24 == 0) View.GONE else View.VISIBLE
        }
    }
}
