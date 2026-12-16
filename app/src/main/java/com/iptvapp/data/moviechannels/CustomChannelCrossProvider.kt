package com.iptvapp.data.moviechannels

/**
 * My Channels sent from another device, moved onto this device's providers. Title words and
 * favorites don't depend on the provider, so those land as they are. A pick or category on a
 * provider both devices have (the same main provider, or the sender's main provider being an extra
 * one here, or the same extra provider) keeps its id on that provider here. Anything else is found
 * by exact title or category name (case and extra spaces ignored), using the names the sender put
 * in the payload, on this device's main provider first and then its extra ones.
 */
object CustomChannelCrossProvider {

    /** A title or category name as compared: one-spaced, trimmed, lower case. */
    fun normalize(s: String): String = s.replace(Regex("\\s+"), " ").trim().lowercase()

    /** Plays nothing that depends on provider ids: only title words and/or favorites. */
    fun isProviderFree(c: CustomChannel): Boolean = c.picks.isEmpty() && c.categoryIds.isEmpty()

    /**
     * What came of moving one channel over: [channel] is null when nothing it plays was found here.
     * [byId] picks and categories kept their id (same provider), [byName] were found by name,
     * [missed] weren't found.
     */
    data class Result(val channel: CustomChannel?, val byId: Int, val byName: Int, val missed: Int)

    /**
     * [c] moved onto this device. [mapServer] gives this device's index (-1: main provider) for the
     * sender's provider index when it's the same provider here, else null. [pickNames] are the
     * sender's titles by pick key ("v12", "s0:4"), [categoryNames] its category names by category
     * key; the find functions look an exact title or name up here and return this device's key
     * ("v12", "v0:12", "s3", "m0:40"), or null. The order of the picks is kept, and everything else
     * about the channel (name, colour, order, favorites, title words) is unchanged. The sender's
     * provider ties ([CustomChannel.servers]) mean nothing here and are dropped.
     */
    suspend fun translate(
        c: CustomChannel,
        pickNames: Map<String, String>,
        categoryNames: Map<String, String>,
        mapServer: (Int) -> Int?,
        findMovie: suspend (String) -> String?,
        findSeries: suspend (String) -> String?,
        findCategory: suspend (String) -> String?,
    ): Result {
        val bare = c.copy(servers = emptyMap())
        if (isProviderFree(c)) return Result(bare, 0, 0, 0)
        var byId = 0
        var byName = 0
        var missed = 0
        val picks = ArrayList<String>()
        for (e in c.pickedEntries) {
            val here = mapServer(e.serverIndex)
            if (here != null) {
                byId++
                picks += when (e) {
                    is CustomChannel.Companion.Entry.Movie -> e.copy(serverIndex = here).sortKey
                    is CustomChannel.Companion.Entry.Show -> e.copy(serverIndex = here).sortKey
                }
                continue
            }
            val title = pickNames[e.sortKey]?.takeIf { it.isNotBlank() }
            val local = when {
                title == null -> null
                e is CustomChannel.Companion.Entry.Movie -> findMovie(title)
                else -> findSeries(title)
            }
            if (local == null) missed++ else { byName++; picks += local }
        }
        val cats = ArrayList<String>()
        for (key in c.categoryIds) {
            val k = CategoryKey.parse(key)
            val here = mapServer(k.serverIndex)
            val local = if (here != null) k.copy(serverIndex = here).key.also { byId++ }
                else categoryNames[key]?.takeIf { it.isNotBlank() }?.let { findCategory(it) }?.also { byName++ }
            if (local == null) missed++ else if (local !in cats) cats += local
        }
        val out = bare.copy(picks = CustomChannel.cleanPicks(picks), categoryIds = cats.take(CustomChannel.MAX_CATEGORIES))
        return Result(out.takeUnless { it.hasNoSources }, byId, byName, missed)
    }
}
