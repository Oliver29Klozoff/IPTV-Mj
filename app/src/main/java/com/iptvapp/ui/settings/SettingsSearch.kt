package com.iptvapp.ui.settings

/**
 * Find in Settings, as plain logic. Every setting has one entry with the name shown, the view to
 * open and any older or other names that find it too. Results show each destination once, in index
 * order, and never a control this device hides (an unsupported one, or a TV-only row on a phone).
 */
object SettingsSearch {
    data class Entry(
        val label: String,
        /** A disclosure row to open first when the setting sits inside one. */
        val headerId: Int?,
        val targetId: Int,
        val aliases: List<String> = emptyList(),
    )

    fun matches(index: List<Entry>, query: String, visible: (Int) -> Boolean): List<Entry> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return index
            .filter { e -> e.label.contains(q, ignoreCase = true) || e.aliases.any { it.contains(q, ignoreCase = true) } }
            .distinctBy { it.targetId }
            .filter { visible(it.targetId) }
    }

    /** Destinations named more than once in [index] (a duplicate entry instead of an alias). */
    fun duplicateTargets(index: List<Entry>): Set<Int> =
        index.groupBy { it.targetId }.filterValues { it.size > 1 }.keys
}
