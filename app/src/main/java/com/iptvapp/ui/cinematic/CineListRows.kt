package com.iptvapp.ui.cinematic

import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.iptvapp.R
import com.iptvapp.data.local.entities.EpgEntity
import com.iptvapp.data.local.entities.RecordingEntity
import com.iptvapp.data.search.SearchHit
import com.iptvapp.databinding.ItemGuideRowBinding
import com.iptvapp.databinding.ItemRecordingBinding
import com.iptvapp.databinding.ItemSearchResultBinding
import com.iptvapp.ui.guide.GuideRow
import com.iptvapp.ui.search.SearchHitUi

/**
 * Rows of the phone's other lists in Cinematic: search results, recordings and what's on now. As
 * with CineChannelRow, the list fills the row as it does in Classic and these show the same things
 * the Cinematic way. Each does nothing on any other screen.
 */
object CineListRows {

    /** [url] in [image]; [words] stand in while there is none, or it won't load. */
    fun picture(image: ImageView, words: TextView, url: String?, name: String, logo: Boolean) {
        words.text = name
        words.visibility = View.VISIBLE
        image.scaleType = if (logo) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        val pad = if (logo) (7 * image.resources.displayMetrics.density).toInt() else 0
        image.setPadding(pad, pad, pad, pad)
        image.background = null
        if (url.isNullOrBlank()) { Glide.with(image).clear(image); image.setImageDrawable(null); return }
        Glide.with(image).load(url).format(if (logo) DecodeFormat.PREFER_ARGB_8888 else DecodeFormat.PREFER_RGB_565).listener(object : RequestListener<Drawable> {
            override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirst: Boolean): Boolean { words.visibility = View.VISIBLE; return false }
            override fun onResourceReady(d: Drawable, model: Any, target: Target<Drawable>?, source: DataSource, isFirst: Boolean): Boolean { words.visibility = View.INVISIBLE; return false }
        }).into(image)
    }

    // ── Search ──

    fun result(b: ItemSearchResultBinding, hit: SearchHit) {
        val frame = b.cineResultFrame ?: return
        val words = b.tvCineResultWords ?: return
        val s = CinePhone.style(b.root.context)
        val logo = hit is SearchHit.Channel || hit is SearchHit.Program || hit is SearchHit.Recording
        frame.layoutParams = frame.layoutParams.apply { width = s.dp(if (logo) 84 else 54); height = s.dp(if (logo) 50 else 80) }
        val name = when (hit) {
            is SearchHit.Channel -> hit.title
            is SearchHit.Program -> hit.channelName
            is SearchHit.Recording -> hit.recording.channelName
            is SearchHit.Episode -> hit.series.title
            else -> hit.title
        }
        frame.background = s.tint(name)
        picture(b.ivResultImage, words, SearchHitUi.imageOf(hit), name, logo)
        b.tvResultKind.setTextColor(s.accent.start)
    }

    fun star(view: ImageView, on: Boolean) {
        val ctx = view.context
        if (CinePhone.on(ctx)) {
            val said = view.contentDescription
            CineChannelRow.star(view, on, CinePhone.style(ctx))
            // Search says which: "favorite this channel", not the program.
            if (!said.isNullOrEmpty()) view.contentDescription = said
        }
    }

    // ── Recordings ──

    /** [icon]: its channel's logo. [art]: the show's own picture, once found (null: none). */
    fun recording(b: ItemRecordingBinding, rec: RecordingEntity, details: String, icon: String?, art: String?) {
        val image = b.ivCineRec ?: return
        val words = b.tvCineRecWords ?: return
        val ctx = b.root.context
        val s = CinePhone.style(ctx)
        val show = rec.programTitle?.takeIf { it.isNotBlank() }
        b.tvRecChannel.text = show ?: rec.channelName
        b.tvRecDetails.text = if (show != null) "${rec.channelName}\n$details" else details
        b.cineRecFrame?.background = s.tint(rec.channelName)
        picture(image, words, art ?: icon, rec.channelName, logo = art == null)
        val now = System.currentTimeMillis()
        val (label, color) = when (rec.status) {
            "RECORDING" -> R.string.cp_rec_now to 0xFFFF6B60.toInt()
            "COMPRESSING" -> R.string.cp_rec_compressing to 0xFFC58BF2.toInt()
            "DONE" -> R.string.cp_rec_done to s.accent.start
            "FAILED" -> R.string.cp_rec_failed to 0xFFFFA64D.toInt()
            else -> R.string.cp_rec_scheduled to s.textSoft
        }
        b.tvRecStatus.background = null
        b.tvRecStatus.setText(label)
        b.tvRecStatus.setTextColor(color)
        b.pbCineRec?.let { bar ->
            val on = rec.status == "RECORDING" && rec.durationMs > 0
            bar.visibility = if (on) View.VISIBLE else View.GONE
            if (on) { s.progress(bar); bar.progress = ((now - rec.scheduledStartMs) * 100 / rec.durationMs).toInt().coerceIn(0, 100) }
        }
        // Play is what a finished one is for: the accent, first in the row.
        b.btnPlay.background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, s.accent.stops).apply { cornerRadius = s.dp(8).toFloat() }
        b.btnPlay.imageTintList = android.content.res.ColorStateList.valueOf(s.accent.onAccent)
        b.btnPlay.layoutParams = b.btnPlay.layoutParams.apply { width = s.dp(92) }
    }

    // ── On now ──

    /** True when this row was filled here; false on any other screen. */
    fun onNow(b: ItemGuideRowBinding, row: GuideRow, programs: List<EpgEntity>, nowMs: Long, time: (Long) -> String, chip: (EpgEntity, String) -> View): Boolean {
        val title = b.tvCineGuideNow ?: return false
        val ctx = b.root.context
        val s = CinePhone.style(ctx)
        fun ms(t: Long) = if (t < 100_000_000_000L) t * 1000L else t
        val on = programs.firstOrNull { ms(it.startTimestamp) <= nowMs && nowMs < ms(it.stopTimestamp) }
        title.text = on?.title ?: ctx.getString(R.string.cine_no_info)
        title.setTextColor(if (on != null) s.text else s.textMuted)
        b.tvCineGuideMeta?.let { m ->
            m.text = on?.let { ctx.getString(R.string.cp_until, time(it.stopTimestamp)) }.orEmpty()
            m.visibility = if (on == null) View.GONE else View.VISIBLE
        }
        b.pbCineGuide?.let { bar ->
            bar.visibility = if (on == null) View.GONE else View.VISIBLE
            if (on != null) {
                s.progress(bar)
                bar.progress = ((nowMs - ms(on.startTimestamp)) * 100 / (ms(on.stopTimestamp) - ms(on.startTimestamp)).coerceAtLeast(1)).toInt().coerceIn(0, 100)
            }
        }
        b.cineGuideTile?.background = s.tint(row.name)
        val words = b.tvCineGuideWords
        val image = b.ivCineGuideLogo
        if (words != null && image != null) picture(image, words, row.streamIcon, row.name, logo = true)
        b.programContainer.removeAllViews()
        for (p in programs) if (p !== on) b.programContainer.addView(chip(p, "${time(p.startTimestamp)}  ${p.title}").also { v ->
            (v as? TextView)?.apply {
                textSize = 13f
                typeface = ResourcesCompat.getFont(ctx, R.font.barlow_medium)
                maxLines = 1
                maxWidth = s.dp(220)
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(s.textSoft)
                setBackgroundResource(R.drawable.home_chip_bg)
                gravity = android.view.Gravity.CENTER
                minWidth = 0
                setPadding(s.dp(12), 0, s.dp(12), 0)
            }
            v.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, s.dp(36)).apply { marginEnd = s.dp(6) }
        })
        (b.programContainer.parent as? View)?.visibility = if (b.programContainer.childCount == 0) View.GONE else View.VISIBLE
        return true
    }
}
