package com.iptvapp.ui.home

import android.app.Activity
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.R
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.CategoryEntity
import com.iptvapp.data.repository.GroupHeadings
import com.iptvapp.ui.cinematic.CineSheet
import com.iptvapp.ui.cinematic.CineStyle
import com.iptvapp.util.RackAccent
import com.iptvapp.util.focusFirstItemWhenLaidOut

/**
 * Choosing one group on the screens that otherwise go by genre (Series, and a TV's Movies), for a server whose
 * titles load by group. The chosen one takes the genre's place there: a genre "group:<id>".
 */
object LibraryGroups {
    private const val MARK = "group:"

    fun genreOf(categoryId: String) = MARK + categoryId
    /** The group a genre stands for; null for a real genre. */
    fun idOf(genre: String?): String? = genre?.takeIf { it.startsWith(MARK) }?.removePrefix(MARK)

    /** " (12)" after a name; nothing for a group or provider none of whose titles are loaded yet. */
    fun count(n: Int) = if (n == 0) "" else " ($n)"

    /** What the chip says: the open group's name, or that one can be chosen. */
    fun chipLabel(genre: String?, groups: List<CategoryEntity>): String =
        idOf(genre)?.let { id -> groups.firstOrNull { it.categoryId == id }?.categoryName?.trim() }?.ifEmpty { null } ?: "Choose a group"

    /** Said where everything is listed ("All"): of a server whose titles load by group, that is only what was loaded. */
    fun note(movies: Boolean) = "Only ${if (movies) "movies" else "shows"} from groups already loaded on this device are listed here. Choose a group to load more."

    fun pick(activity: Activity, prefs: PreferencesManager, kind: String, groups: List<CategoryEntity>, headings: GroupHeadings, genre: String?, titles: Map<String, Int> = emptyMap(), onPick: (genre: String) -> Unit) {
        val now = idOf(genre)
        val choices = CineSheet.underHeadings(groups.map { CineSheet.Choice(it.categoryId, it.categoryName.trim() + count(titles[it.categoryId] ?: 0), chosen = it.categoryId == now) },
            headings.above(groups.map { GroupHeadings.Group(-1, kind, it.categoryId) }))
        val sheet = CineSheet.show(activity, CineStyle(activity, prefs.baseThemeNow(), RackAccent.now(prefs)), "Groups", activity.getString(R.string.cp_find_category), choices) { onPick(genreOf(it.id)) }
        // A remote starts on the list, not in the search box.
        if (!activity.window.decorView.isInTouchMode) (sheet.window?.decorView)?.let(::listIn)?.focusFirstItemWhenLaidOut()
    }

    private fun listIn(v: android.view.View): RecyclerView? = when (v) {
        is RecyclerView -> v
        is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { listIn(v.getChildAt(it)) }
        else -> null
    }
}
