package com.iptvapp.ui.home

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.ViewTreeObserver
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.data.local.entities.CategoryEntity
import com.iptvapp.data.repository.GroupHeadings

/** A list of groups that knows which rows start another provider. */
interface HeadedGroups { fun headingAt(position: Int): String? }

/** Works the headings out once for each list, set of favorites and set of names. */
class HeadingCache {
    private var made: List<Any>? = null
    private var above: List<String?> = emptyList()
    var headings = GroupHeadings()

    fun <T> at(position: Int, list: List<T>, favorites: Set<String>, group: (T) -> GroupHeadings.Group?): String? {
        if (headings.isEmpty) return null
        val from = made
        if (from == null || from[0] !== list || from[1] !== favorites || from[2] !== headings) {
            above = headings.above(list.map(group))
            made = listOf(list, favorites, headings)
        }
        return above.getOrNull(position)
    }
}

/**
 * The group a row of CategoryAdapter stands for. Phone rows of an extra provider are named
 * "server:group"; on TV the list is always one server's, which [openServer] gives by kind.
 */
fun CategoryEntity.asGroup(favorite: Boolean, openServer: ((String) -> Int?)?): GroupHeadings.Group? {
    val kind = when (type) {
        "live", "merged_category" -> "live"
        "vod", "merged_vod_category" -> "vod"
        "series", "merged_series_category" -> "series"
        else -> return null
    }
    if (!type.startsWith("merged_")) return GroupHeadings.Group(-1, kind, categoryId, favorite)
    val server = if (openServer != null) openServer(kind) else categoryId.substringBefore(':').toIntOrNull()
    return GroupHeadings.Group(server ?: return null, kind, if (openServer != null) categoryId else categoryId.substringAfter(':'), favorite)
}

/**
 * Draws each provider's name above its first group (before it, in a row of chips). Not a row of its
 * own, so positions, selection and the remote's path through the list stay as they are.
 */
class GroupHeadingDecoration private constructor(private val list: RecyclerView, color: Int) : RecyclerView.ItemDecoration() {
    private val dp = list.resources.displayMetrics.density
    private val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        textSize = 13f * dp * list.resources.configuration.fontScale
        typeface = Typeface.DEFAULT_BOLD
    }
    private val gap = 12 * dp
    private val height = (paint.fontSpacing + 14 * dp).toInt()

    private fun heading(view: View): String? {
        val position = list.getChildAdapterPosition(view)
        return if (position < 0) null else (list.adapter as? HeadedGroups)?.headingAt(position)
    }
    private val sideways get() = (list.layoutManager as? LinearLayoutManager)?.orientation == RecyclerView.HORIZONTAL

    override fun getItemOffsets(out: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        out.setEmpty()
        val text = heading(view) ?: return
        if (sideways) out.left = (paint.measureText(text) + 2 * gap).toInt() else out.top = height
    }

    override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        for (i in 0 until parent.childCount) {
            val row = parent.getChildAt(i)
            val text = heading(row) ?: continue
            if (sideways) {
                val y = (row.top + row.bottom) / 2f - (paint.ascent() + paint.descent()) / 2
                canvas.drawText(text, row.left + row.translationX - gap - paint.measureText(text), y, paint)
            } else {
                val shown = TextUtils.ellipsize(text, paint, row.width - 2 * gap, TextUtils.TruncateAt.END)
                canvas.drawText(shown, 0, shown.length, row.left + gap, row.top + row.translationY - 6 * dp - paint.descent(), paint)
            }
        }
    }

    /** Moving up to a provider's first group with the remote stops at the row: its heading would stay out of sight. */
    private fun followFocus() = list.viewTreeObserver.addOnGlobalFocusChangeListener(ViewTreeObserver.OnGlobalFocusChangeListener { _, now ->
        if (now == null || now.parent !== list || sideways || heading(now) == null) return@OnGlobalFocusChangeListener
        list.post {
            val hidden = now.top - height - list.paddingTop
            if (now.parent === list && hidden < 0) list.scrollBy(0, hidden)
        }
    })

    companion object {
        fun attach(list: RecyclerView, color: Int) {
            list.addItemDecoration(GroupHeadingDecoration(list, color).also { it.followFocus() })
        }
    }
}
