package com.iptvapp.data.repository

/**
 * The provider each group is from, for servers that join several and say so (Roost: `roost_source`
 * with every group). Empty unless groups are shown in the provider's order: A to Z mixes them.
 */
class GroupHeadings(
    /** (server index, "live"/"vod"/"series") to its groups' providers, only for servers that say. */
    private val providers: Map<Pair<Int, String>, Map<String, String>> = emptyMap(),
    private val serverNames: Map<Int, String> = emptyMap(),
) {
    data class Group(val serverIndex: Int, val kind: String, val id: String?, val favorite: Boolean = false)

    val isEmpty: Boolean get() = providers.isEmpty()

    /** One entry per row: the heading above it, or null. A null group is a row of MKTV's own (Favorites, Show hidden). */
    fun above(rows: List<Group?>): List<String?> {
        val none = List<String?>(rows.size) { null }
        if (isEmpty || rows.none { it != null && (it.serverIndex to it.kind) in providers }) return none
        val names = rows.map { it?.let(::nameOf) }
        if (names.filterNotNull().distinct().size < 2) return none
        // Favorites are moved to the top, whoever they are from. A list of only favorites is in order.
        val kept = rows.indexOfFirst { it != null && !it.favorite }.coerceAtLeast(0)
        var last: String? = null
        return names.mapIndexed { i, name ->
            if (i < kept || name == null || name == last) null else name.also { last = it }
        }
    }

    private fun nameOf(group: Group): String? {
        val own = providers[group.serverIndex to group.kind] ?: return serverNames[group.serverIndex]
        return own[group.id]
    }

    companion object {
        /** Groups of the server itself: its own channels, the antenna, Uncategorized. */
        const val SERVERS_OWN = "Roost"
    }
}
