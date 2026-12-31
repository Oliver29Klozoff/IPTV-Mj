package com.iptvapp.data.favorites

import androidx.room.withTransaction
import com.iptvapp.data.home.TopFavorites
import com.iptvapp.data.home.TopFavoritesStore
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.util.KidsFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Moves favorite channels to the same channels on another provider, such as a Roost server that
 * joins the old ones. Only favorites change: folder, place and genre go along, no channel is
 * deleted, and [undo] puts everything back.
 */
@Singleton
class FavoriteMover @Inject constructor(
    private val db: IptvDatabase,
    private val prefs: PreferencesManager,
    private val repository: XtreamRepository,
) {
    /** Where a favorite is kept: the main provider's own table, or All Providers' (its -1 is the main one too). */
    data class Place(val main: Boolean, val serverIndex: Int, val streamId: Int)

    data class Favorite(
        val place: Place,
        val channel: FavoriteMatch.Channel,
        val providerName: String,
        val folderId: Int?,
        val order: Int,
        val genre: String?,
        val numbered: Boolean,
    )

    data class Row(val favorite: Favorite, val verdict: FavoriteMatch.Verdict, val options: List<FavoriteMatch.Channel>)

    data class Pick(val favorite: Favorite, val streamId: Int)

    private data class Before(val place: Place, val favorite: Boolean, val folderId: Int?, val order: Int, val genre: String?)

    class Done internal constructor(
        /** Favorites now on the new provider. */
        val moved: Int,
        /** Channels that went away, or stopped being favorites, since the list was made. */
        val skipped: Int,
        internal val target: XtreamRepository.ChannelServer,
        private val before: List<Any>,
        internal val topBefore: TopFavorites.State?,
        internal val topAfter: TopFavorites.State?,
    ) {
        @Suppress("UNCHECKED_CAST") internal fun <T> states() = before as List<T>
    }

    suspend fun servers(): List<XtreamRepository.ChannelServer> = repository.channelServers()

    private fun place(target: Int, streamId: Int) = Place(target == -1, target, streamId)

    /** Every favorite channel that isn't on [target] yet, with what it could be there. */
    suspend fun plan(target: XtreamRepository.ChannelServer): List<Row> = withContext(Dispatchers.Default) {
        val names = repository.channelServers().associate { it.index to it.name }
        val kids = prefs.kidsSafeMode.first()
        val groups = db.categoryDao().getCategoriesByType("live").first().associate { it.categoryId to it.categoryName }
        val favorites = ArrayList<Favorite>()
        if (target.index != -1) db.channelDao().getFavoriteChannels().first().mapTo(favorites) {
            Favorite(Place(true, -1, it.streamId), FavoriteMatch.Channel(it.streamId, it.name, groups[it.categoryId], it.epgChannelId, it.num),
                names[-1].orEmpty(), it.favoriteFolderId, it.favOrder, it.manualGenre, it.customNum != null)
        }
        db.mergedChannelDao().getAllFavorites().first().filter { it.serverIndex != target.index && it.serverIndex in names }.mapTo(favorites) {
            Favorite(Place(false, it.serverIndex, it.streamId), FavoriteMatch.Channel(it.streamId, it.name, it.categoryName, it.epgChannelId, it.num),
                names[it.serverIndex].orEmpty(), it.favoriteFolderId, it.favOrder, it.manualGenre, false)
        }
        if (favorites.isEmpty()) return@withContext emptyList()
        val keys = favorites.map { FavoriteMatch.key(it.channel.name) }
        val byKey = keys.toSet().associateWith { ArrayList<FavoriteMatch.Channel>() }
        val byGuide = favorites.mapNotNull { FavoriteMatch.epg(it.channel.epgId) }.toSet().associateWith { ArrayList<FavoriteMatch.Channel>() }
        // A joined server can list over 100,000 channels, so they're read in parts and only likely ones kept.
        var after = Long.MIN_VALUE
        while (true) {
            ensureActive()
            val page = if (target.index == -1) db.channelDao().matchPage(after, PAGE) else db.mergedChannelDao().matchPage(target.index, after, PAGE)
            for (c in page) {
                if (kids && (KidsFilter.isAdult(c.name) || KidsFilter.isAdult(c.categoryName))) continue
                val same = byKey[FavoriteMatch.key(c.name)]
                val guide = FavoriteMatch.epg(c.epgChannelId)?.let { byGuide[it] }
                if (same == null && guide == null) continue
                val channel = FavoriteMatch.Channel(c.streamId, c.name, c.categoryName, c.epgChannelId, c.num, target.providers[c.categoryId])
                same?.add(channel); guide?.add(channel)
            }
            if (page.size < PAGE) break
            after = page.last().streamId.toLong()
        }
        favorites.sortedBy { it.order }.map { f ->
            val near = (byKey[FavoriteMatch.key(f.channel.name)].orEmpty() + FavoriteMatch.epg(f.channel.epgId)?.let { byGuide[it] }.orEmpty())
                .distinctBy { it.streamId }
            val m = FavoriteMatch.match(f.channel, f.providerName, near)
            Row(f, m.verdict, m.options)
        }
    }

    /** [target]'s channels for words typed by hand. */
    suspend fun search(target: XtreamRepository.ChannelServer, words: String): List<FavoriteMatch.Channel> = withContext(Dispatchers.Default) {
        if (words.isBlank()) return@withContext emptyList()
        if (target.index == -1) {
            val groups = db.categoryDao().getCategoriesByType("live").first().associate { it.categoryId to it.categoryName }
            repository.searchChannels(words).first().take(SEARCH_LIMIT).map {
                FavoriteMatch.Channel(it.streamId, it.name, groups[it.categoryId], it.epgChannelId, it.num, target.providers[it.categoryId])
            }
        } else {
            val kids = prefs.kidsSafeMode.first()
            repository.searchMergedChannelsOn(words, listOf(target.index), SEARCH_LIMIT)
                .filterNot { kids && (KidsFilter.isAdult(it.name) || KidsFilter.isAdult(it.categoryName)) }
                .map { FavoriteMatch.Channel(it.streamId, it.name, it.categoryName, it.epgChannelId, it.num, target.providers[it.categoryId]) }
        }
    }

    /**
     * Makes each pick a favorite on [target], in its old folder and place; one that already is a
     * favorite there stays as it is. Unless [keepOld], the old ones leave Favorites. Null, with
     * nothing changed, when [target] is no longer the provider the list was made for.
     */
    suspend fun apply(target: XtreamRepository.ChannelServer, picks: List<Pick>, keepOld: Boolean): Done? = withContext(Dispatchers.IO + NonCancellable) {
        repository.withChannelListsStill {
            if (!stillThere(target)) return@withChannelListsStill null
            val before = ArrayList<Before>()
            val went = LinkedHashMap<Place, Place>()
            var skipped = 0
            db.withTransaction {
                for (pick in picks) {
                    val old = state(pick.favorite.place)
                    val to = place(target.index, pick.streamId)
                    val new = state(to)
                    if (old?.favorite != true || new == null || to == pick.favorite.place) { skipped++; continue }
                    if (!new.favorite) { before += new; put(new.copy(favorite = true, folderId = old.folderId, order = old.order, genre = old.genre)) }
                    if (!keepOld) { before += old; put(old.copy(favorite = false)) }
                    went[pick.favorite.place] = to
                }
            }
            var topBefore: TopFavorites.State? = null
            val topAfter = if (keepOld || went.isEmpty()) null else {
                val refs = went.entries.associate { (from, to) -> from.ref() to to.ref() }
                TopFavoritesStore.update(prefs) { s -> topBefore = s; s.copy(items = s.items.map { refs[it] ?: it }.distinct()) }
            }
            Done(went.size, skipped, target, before, topBefore, topAfter)
        }
    }

    /** Puts back what [apply] changed. False, with nothing changed, when the providers have changed since. */
    suspend fun undo(done: Done): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        repository.withChannelListsStill {
            if (!stillThere(done.target)) return@withChannelListsStill false
            db.withTransaction { done.states<Before>().asReversed().forEach { put(it) } }
            val was = done.topBefore
            if (was != null) TopFavoritesStore.update(prefs) { s -> if (s == done.topAfter) was else s }
            true
        }
    }

    private fun Place.ref() = TopFavorites.ref(serverIndex, streamId)

    // The whole list, not just the target: removing any provider renumbers the ones after it.
    private suspend fun stillThere(target: XtreamRepository.ChannelServer) =
        repository.channelServers().map { it.index to it.login } == target.all

    private suspend fun state(p: Place): Before? =
        if (p.main) db.channelDao().getChannelById(p.streamId)?.takeIf { !it.isHidden }?.let { Before(p, it.isFavorite, it.favoriteFolderId, it.favOrder, it.manualGenre) }
        else db.mergedChannelDao().getByIndexAndId(p.serverIndex, p.streamId)?.takeIf { !it.isHidden }?.let { Before(p, it.isFavorite, it.favoriteFolderId, it.favOrder, it.manualGenre) }

    private suspend fun put(s: Before) =
        if (s.place.main) db.channelDao().putFavorite(s.place.streamId, s.favorite, s.folderId, s.order, s.genre)
        else db.mergedChannelDao().putFavorite(s.place.serverIndex, s.place.streamId, s.favorite, s.folderId, s.order, s.genre)

    private companion object {
        const val PAGE = 5000
        const val SEARCH_LIMIT = 50
    }
}
