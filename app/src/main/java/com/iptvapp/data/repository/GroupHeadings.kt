package com.iptvapp.data.repository

/**
 * The provider each group is from, for servers that join several and say so (Roost: `roost_source`
 * with every group). Empty unless groups are shown in the provider's order: A to Z mixes them.
 */
class GroupHeadings(
    /** (server index, "live"/"vod"/"series") to its groups' providers, only for servers that say. */
    private val providers: Map<Pair<Int, String>, Map<String, From>> = emptyMap(),
    private val serverNames: Map<Int, String> = emptyMap(),
) {
    /** A server's provider: [source] tells two of the same [name] apart. */
    data class From(val source: String, val name: String)

    data class Group(val serverIndex: Int, val kind: String, val id: String?, val favorite: Boolean = false)

    val isEmpty: Boolean get() = providers.isEmpty()

    /** One entry per row: the heading above it, or null. A null group is a row of MKTV's own (Favorites, Show hidden). */
    fun above(rows: List<Group?>): List<String?> {
        val none = List<String?>(rows.size) { null }
        if (isEmpty || rows.none { it != null && (it.serverIndex to it.kind) in providers }) return none
        val from = rows.map { it?.let(::fromOf) }
        if (from.filterNotNull().distinct().size < 2) return none
        // Favorites are moved to the top, whoever they are from. A list of only favorites is in order.
        val kept = rows.indexOfFirst { it != null && !it.favorite }.coerceAtLeast(0)
        var last: From? = null
        return from.mapIndexed { i, it ->
            if (i < kept || it == null || it == last) null else it.name.also { _ -> last = it }
        }
    }

    private fun fromOf(group: Group): From? {
        val own = providers[group.serverIndex to group.kind] ?: return serverNames[group.serverIndex]?.let { From("server ${group.serverIndex}", it) }
        return own[group.id]
    }

    companion object {
        /** Groups of the server itself: its own channels, the antenna, Uncategorized. */
        const val SERVERS_OWN = "Roost"
    }
}
