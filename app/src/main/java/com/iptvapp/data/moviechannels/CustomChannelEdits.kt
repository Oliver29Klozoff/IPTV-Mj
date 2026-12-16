package com.iptvapp.data.moviechannels

/**
 * The channel editor's rules, kept apart from the screen so they can be tested: ticking and
 * unticking content (with the limits), putting picks in order, and the plain-words summaries.
 */
object CustomChannelEdits {

    sealed class Result {
        data class Ok(val channel: CustomChannel) : Result()
        data class Refused(val message: String) : Result()
    }

    /** Ticks or unticks movie or series [key] ("v12", "s7"). */
    fun togglePick(c: CustomChannel, key: String): Result {
        val entry = CustomChannel.Companion.Entry.parse(key) ?: return Result.Refused("That can't be added.")
        if (key in c.picks) return Result.Ok(c.copy(picks = c.picks - key))
        if (c.picks.size >= CustomChannel.MAX_PICKS) {
            return Result.Refused("A channel can have up to ${CustomChannel.MAX_PICKS} picks. Add a whole category instead.")
        }
        if (entry is CustomChannel.Companion.Entry.Show && c.seriesCount >= CustomChannel.MAX_SERIES) {
            return Result.Refused("A channel can have up to ${CustomChannel.MAX_SERIES} series.")
        }
        return Result.Ok(c.copy(picks = c.picks + entry.sortKey))
    }

    fun toggleCategory(c: CustomChannel, categoryId: String): Result {
        if (categoryId in c.categoryIds) return Result.Ok(c.copy(categoryIds = c.categoryIds - categoryId))
        if (c.categoryIds.size >= CustomChannel.MAX_CATEGORIES) {
            return Result.Refused("A channel can have up to ${CustomChannel.MAX_CATEGORIES} categories.")
        }
        return Result.Ok(c.copy(categoryIds = c.categoryIds + categoryId))
    }

    /** Moves pick [key] one place ([delta] -1 earlier, +1 later); unchanged at either end. */
    fun movePick(c: CustomChannel, key: String, delta: Int): CustomChannel {
        val i = c.picks.indexOf(key)
        val j = i + delta
        if (i < 0 || j < 0 || j >= c.picks.size) return c
        val list = c.picks.toMutableList()
        list[i] = list[j].also { list[j] = list[i] }
        return c.copy(picks = list)
    }

    /** The name to save, or null when there's none ([nameProblem] says so). */
    fun nameOrNull(raw: String): String? = CustomChannel.cleanName(raw).ifEmpty { null }

    fun nameProblem(raw: String): String? = if (nameOrNull(raw) == null) "Give your channel a name." else null

    /** What's chosen, in a line: "3 movies · 1 series · 2 categories · favorites · titles with "star wars"". */
    fun chosenSummary(c: CustomChannel): String {
        val parts = ArrayList<String>()
        val movies = c.movieCount
        val series = c.seriesCount
        if (movies > 0) parts += if (movies == 1) "1 movie" else "$movies movies"
        if (series > 0) parts += "$series series"
        if (c.categoryIds.isNotEmpty()) parts += if (c.categoryIds.size == 1) "1 category" else "${c.categoryIds.size} categories"
        if (c.favorites) parts += "your favorites"
        if (c.titleMatch.isNotBlank()) parts += "titles with “${c.titleMatch.trim()}”"
        return if (parts.isEmpty()) "Nothing chosen yet." else "Chosen: " + parts.joinToString(" · ")
    }

    fun orderLabel(order: CustomChannel.Order): String = when (order) {
        CustomChannel.Order.SHUFFLE -> "Shuffled every day"
        CustomChannel.Order.IN_ORDER -> "In the order you chose"
    }

    /** A row of My Channels: what it plays, how, and whether it's off. */
    fun manageSummary(c: CustomChannel): String {
        c.rules?.let { r -> return "Smart · " + r.describe { k -> if (k == SmartRules.MAIN) "main provider" else "another provider" } + " · " + orderLabel(c.order) + if (c.enabled) "" else " · Off" }
        val what = chosenSummary(c).removePrefix("Chosen: ").let { if (c.hasNoSources) "Nothing chosen" else it }
        return what + " · " + orderLabel(c.order) + if (c.enabled) "" else " · Off"
    }

    /** The preview's line about how much there is, or what to do when there's nothing. */
    fun previewSummary(p: MovieChannels.Preview, order: CustomChannel.Order): String {
        if (p.isEmpty) return "Nothing to play yet. Go back and choose some movies, series or a category that has titles in it."
        val parts = ArrayList<String>()
        if (p.movies > 0) parts += if (p.movies == 1) "1 movie" else "%,d movies".format(p.movies)
        if (p.series > 0) parts += "${p.series} series"
        return parts.joinToString(" and ") + ". " + orderLabel(order) + ", around the clock."
    }
}
