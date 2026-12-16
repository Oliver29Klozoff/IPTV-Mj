package com.iptvapp.data.moviechannels

/**
 * My Channels sent from a device whose main provider is a different one (Strong on the TV, Trex on
 * the phone). Title words and favorites don't depend on the provider, so those channels land as
 * they are. Picked movies and series and whole categories are the sender's provider ids: they are
 * matched here by exact title or category name (case and extra spaces ignored), using the names
 * the sender put in the payload.
 */
object CustomChannelCrossProvider {

    /** A title or category name as compared: one-spaced, trimmed, lower case. */
    fun normalize(s: String): String = s.replace(Regex("\\s+"), " ").trim().lowercase()

    /** Plays nothing that depends on provider ids: only title words and/or favorites. */
    fun isProviderFree(c: CustomChannel): Boolean = c.picks.isEmpty() && c.categoryIds.isEmpty()

    /**
     * What came of moving one channel over: [channel] is null when nothing it plays was found here.
     * [matched] picks and categories were found by name, [missed] weren't.
     */
    data class Result(val channel: CustomChannel?, val matched: Int, val missed: Int)

    /**
     * [c] with its picks and categories moved onto this device's main provider. [pickNames] are the
     * sender's titles ("v12" → "The Matrix", "s4" → "Breaking Bad"), [categoryNames] its category
     * names; the find functions look an exact title or name up here (null: not found). The order of
     * the picks is kept, and everything else about the channel (name, colour, order, favorites,
     * title words) is unchanged.
     */
    suspend fun translate(
        c: CustomChannel,
        pickNames: Map<String, String>,
        categoryNames: Map<String, String>,
        findMovie: suspend (String) -> Int?,
        findSeries: suspend (String) -> Int?,
        findCategory: suspend (String) -> String?,
    ): Result {
        if (isProviderFree(c)) return Result(c, 0, 0)
        var missed = 0
        val picks = ArrayList<String>()
        for (e in c.pickedEntries) {
            val title = pickNames[e.sortKey]?.takeIf { it.isNotBlank() }
            val local = when {
                title == null -> null
                e is CustomChannel.Companion.Entry.Movie -> findMovie(title)?.let { "v$it" }
                else -> findSeries(title)?.let { "s$it" }
            }
            if (local == null) missed++ else picks += local
        }
        val cats = ArrayList<String>()
        for (id in c.categoryIds) {
            val local = categoryNames[id]?.takeIf { it.isNotBlank() }?.let { findCategory(it) }
            if (local == null) missed++ else if (local !in cats) cats += local
        }
        val out = c.copy(picks = CustomChannel.cleanPicks(picks), categoryIds = cats)
        return Result(out.takeUnless { it.hasNoSources }, out.picks.size + out.categoryIds.size, missed)
    }
}
