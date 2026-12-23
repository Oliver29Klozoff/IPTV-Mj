package com.iptvapp.ui.cinematic

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.R
import com.iptvapp.data.search.SearchHit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Movies and Series on the TV in Cinematic: the title the remote is on, large, over its own wide
 * picture, with the posters under it. The search box, genres, posters and everything they do are
 * Classic's (activity_tv_home's full-screen panels), moved into place.
 */
class CineBrowse(
    private val panel: LinearLayout,
    searchRow: View,
    chips: View,
    private val grid: RecyclerView,
    private val scope: CoroutineScope,
    /** What the poster at a position is; null when the list has moved on. */
    private val titleAt: (Int) -> Title?,
    /** More about it, from the provider: asked once the remote has rested there, once per title. */
    private val more: suspend (Title) -> CineArt.Details?,
) {
    data class Title(val key: String, val name: String, val line: String, val plot: String?, val hit: SearchHit)

    private val ctx = panel.context
    private val dp = ctx.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp + 0.5f).toInt()
    private fun text(size: Float, font: Int, lines: Int) = TextView(ctx).apply {
        textSize = size
        typeface = ResourcesCompat.getFont(ctx, font)
        maxLines = lines
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val name = text(30f, R.font.barlow_semibold, 1)
    private val line = text(15f, R.font.barlow_medium, 1)
    private val plot = text(15f, R.font.barlow_regular, 2)
    private val back = CineBackdrop(0.62f)
    private var shown: String? = null
    private var job: Job? = null

    init {
        panel.background = back
        panel.setTag(R.id.theme_engine_skip, true)
        val info = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            setPadding(px(48), 0, px(48), px(6))
            fun wide(top: Int) = LinearLayout.LayoutParams(px(560), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = top }
            addView(name, wide(0))
            addView(line, wide(0))
            addView(plot, wide(px(4)))
        }
        panel.removeView(searchRow)
        panel.removeView(chips)
        chips.background = null
        searchRow.background = null
        searchRow.setPadding(0, 0, px(40), 0)
        // One-sign buttons of a set size: a button's usual room at the sides leaves none for the sign.
        (searchRow as? ViewGroup)?.let { row ->
            for (i in 0 until row.childCount) (row.getChildAt(i) as? android.widget.Button)?.takeIf { it.layoutParams.width > 0 }?.setPadding(0, 0, 0, 0)
        }
        val tools = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(chips, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(36) })
            addView(searchRow, LinearLayout.LayoutParams(px(400), px(52)))
        }
        panel.addView(info, 0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(134)))
        panel.addView(tools, 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        grid.setPadding(px(40), px(4), px(40), px(24))
        grid.clipToPadding = false
        grid.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            if (now == null || panel.visibility != View.VISIBLE) return@addOnGlobalFocusChangeListener
            val row = grid.findContainingItemView(now) ?: return@addOnGlobalFocusChangeListener
            val at = grid.getChildAdapterPosition(row)
            if (at != RecyclerView.NO_POSITION) titleAt(at)?.let(::show)
        }
    }

    fun style(s: CineStyle) {
        name.setTextColor(s.text)
        line.setTextColor(s.accent.start)
        plot.setTextColor(s.textSoft)
        back.color = s.theme.backgroundColor
        back.invalidateSelf()
    }

    private fun show(t: Title) {
        if (t.key == shown) return
        shown = t.key
        name.text = t.name
        line.text = t.line
        plot.text = t.plot.orEmpty()
        job?.cancel()
        job = scope.launch {
            // Going through the posters quickly asks for nothing.
            delay(REST_MS)
            val d = more(t)
            if (shown != t.key) return@launch
            if (d != null) {
                if (!d.line.isNullOrBlank()) line.text = listOf(t.line, d.line).filter { it.isNotBlank() }.joinToString("  ·  ")
                if (!d.plot.isNullOrBlank()) plot.text = d.plot
            }
            back.load(panel, d?.wide)
        }
    }

    private companion object { const val REST_MS = 600L }
}
