package com.iptvapp.sync

import android.content.Context
import android.os.Build
import android.util.Log
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.FavoriteFolderEntity
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.handoff.AppHandoffCatalog
import com.iptvapp.handoff.HandoffCrypto
import com.iptvapp.remote.RemoteControlServer
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

data class LocalSyncResult(
    val success: Boolean,
    val message: String,
    val favoritesCount: Int = 0,
    val categoriesCount: Int = 0,
    val targetDevice: String = "",
    /** The HTTP code the TV answered with (0: none) and its error text, when it refused. */
    val httpCode: Int = 0,
    val refusal: String = "",
    /** Left in the online mailbox: the TV adds it the next time MKTV is open there. */
    val queued: Boolean = false,
    /** Applying failed on an error (not a refusal): worth trying again later. */
    val retryable: Boolean = false,
)

/**
 * Direct Local Network (LAN) Sync between paired MKTV devices.
 * Zero cloud dependency: transfers and merges favorites, custom folders, channel order,
 * top favorites and preferences over the local home Wi-Fi.
 * Authenticated using the HMAC-SHA256 pairing token from RemoteControlServer.
 *
 * The request is signed, not encrypted, so the payload never carries provider logins, server
 * addresses or stream URLs. Providers are named only by HandoffCrypto.providerTag, keyed by the
 * pairing token, so the other side can tell "same account" without learning the account.
 * Stream ids, categories and watch progress belong to one provider: they're applied by id only
 * when both sides' main provider tags match; otherwise favorites are matched by exact name and
 * the rest is skipped.
 *
 * My Channels travel too (rules and ids only: picks, categories, title words, look). They name the
 * main provider's movies, so they're applied only when both main providers' tags match, to the
 * profile watching on the receiving side.
 */
@Singleton
class LocalSyncManager @Inject constructor(
    private val db: IptvDatabase,
    private val prefs: PreferencesManager,
    private val repository: XtreamRepository,
    private val smartChannels: com.iptvapp.data.smart.SmartChannelStore,
    private val movieChannels: com.iptvapp.data.moviechannels.MovieChannels,
) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface LocalSyncEntryPoint {
        fun localSyncManager(): LocalSyncManager
    }

    companion object {
        private const val TAG = "LocalSyncManager"
        /** Mailbox items read per phone per check. */
        private const val MAILBOX_BATCH = 20

        fun get(context: Context): LocalSyncManager =
            EntryPointAccessors.fromApplication(context.applicationContext, LocalSyncEntryPoint::class.java).localSyncManager()

        /**
         * The TV's answer to /sync/pull, signed with the pairing token and tied to the phone's
         * request signature, so nobody else on the Wi-Fi can swap in their own favorites.
         */
        fun sealPullReply(token: String, requestSig: String, payload: JSONObject): JSONObject {
            val text = payload.toString()
            return JSONObject().put("payload", text).put("sig", replySig(token, requestSig, text))
        }

        /** The payload inside a [sealPullReply] answer, or null when it isn't signed by the paired TV for this request. */
        fun openPullReply(token: String, requestSig: String, reply: JSONObject): JSONObject? {
            val text = reply.optString("payload", "")
            val sig = reply.optString("sig", "")
            if (text.isEmpty() || !HandoffCrypto.constantTimeEquals(sig, replySig(token, requestSig, text))) return null
            return try { JSONObject(text) } catch (_: Exception) { null }
        }

        private fun replySig(token: String, requestSig: String, text: String) =
            RemoteControlServer.sign(token, "REPLY", "/sync/pull", 0L, "$requestSig\n$text")
    }

    /** serverIndex → provider tag for every enabled provider, keyed by the pairing [token]. */
    internal suspend fun providerTags(token: String): Map<String, String> =
        AppHandoffCatalog(db, repository, prefs).providers()
            .associate { it.serverIndex.toString() to HandoffCrypto.providerTag(token, it.identity) }

    /** This device's tag for provider [serverIndex] under the pairing [token]; null when it isn't enabled. */
    suspend fun providerTag(token: String, serverIndex: Int): String? = providerTags(token)[serverIndex.toString()]

    /**
     * A channel a paired device named by provider tag + stream id, on this device: only on the
     * provider with that tag, and only when that channel is there. Null means "find it by name".
     */
    suspend fun resolveTaggedChannel(token: String, tag: String, streamId: Int, name: String): com.iptvapp.util.VoiceTuner.Target? =
        withContext(Dispatchers.IO) {
            val serverIndex = providerTags(token).entries
                .firstOrNull { HandoffCrypto.constantTimeEquals(it.value, tag) }?.key?.toIntOrNull()
                ?: return@withContext null
            // The main provider's channel may be only in the Providers browser's list (slot -1).
            val exists = (serverIndex == -1 && db.channelDao().getChannelById(streamId) != null) ||
                db.mergedChannelDao().getByIndexAndId(serverIndex, streamId) != null
            if (exists) com.iptvapp.util.VoiceTuner.Target(serverIndex, streamId, name, null) else null
        }

    suspend fun buildSyncPayload(token: String): JSONObject = withContext(Dispatchers.IO) {
        val favChannelIds = db.channelDao().getFavoriteChannelIds()
        val favChannels = db.channelDao().getFavoriteChannelsBlocking()
        val favCategoryIds = prefs.favoriteLiveCategoryIds.first().toList()
        val folders = db.favoriteFolderDao().getAll().first()
        val folderNameById = folders.associate { it.id to it.name }
        val channelFolders = favChannels
            .mapNotNull { ch -> ch.favoriteFolderId?.let { fid -> folderNameById[fid]?.let { name -> ch.streamId.toString() to name } } }
            .toMap()

        val channelNames = favChannels.associate { it.streamId.toString() to it.name }

        JSONObject().apply {
            put("version", 2)
            put("syncedAt", System.currentTimeMillis())
            put("device", Build.MODEL)
            put("providers", JSONObject(providerTags(token)))
            put("favoriteChannelIds", JSONArray(favChannelIds))
            put("favoriteCategoryIds", JSONArray(favCategoryIds))
            put("channelNames", JSONObject(channelNames))
            put("favoriteFolders", JSONArray(folders.map { it.name }))
            put("channelFolders", JSONObject(channelFolders))
            put("favoriteOrder", JSONArray(favChannels.map { it.streamId }))
            // The shared order value itself: extra-provider favorites interleave with these.
            put("favoriteOrderValues", JSONObject(favChannels.associate { it.streamId.toString() to it.favOrder }))

            // Favorites from the other providers, named by provider tag (never a login).
            val tags = providerTags(token)
            put("extraFavorites", JSONArray(db.mergedChannelDao().getAllFavorites().first().mapNotNull { ch ->
                val tag = tags[ch.serverIndex.toString()] ?: return@mapNotNull null
                JSONObject().put("p", tag).put("i", ch.streamId).put("n", ch.name).put("o", ch.favOrder)
                    .apply { ch.favoriteFolderId?.let { folderNameById[it] }?.let { put("f", it) } }
            }))

            // Smart Channel favorites: the star is on the group, not on a channel row. Each group
            // travels as its members (provider tag + id, and the name for a different provider).
            put("groupFavorites", JSONArray(smartChannels.playbackGroups()
                .filter { it.groupFavorite && (it.reviewState == com.iptvapp.util.SmartChannels.VERIFIED || it.reviewState == com.iptvapp.util.SmartChannels.MANUAL) }
                .mapNotNull { g ->
                    val members = g.members.mapNotNull { m ->
                        tags[m.key.serverIndex.toString()]?.let { JSONObject().put("p", it).put("i", m.key.streamId).put("n", m.displayName) }
                    }
                    if (members.isEmpty()) null else JSONObject().put("m", JSONArray(members))
                }))

            // Top favorites if set
            val topFavJson = prefs.topFavoritesJson.first()
            if (!topFavJson.isNullOrBlank()) {
                put("topFavorites", topFavJson)
            }

            // Core user preferences
            put("preferences", JSONObject().apply {
                put("preferredFormat", prefs.preferredFormat.first())
                put("preferredAudioLanguage", prefs.preferredAudioLanguage.first())
                put("preferredSubtitleLanguage", prefs.preferredSubtitleLanguage.first())
                put("usaOnlyChannels", prefs.usaOnlyChannels.first())
                put("showMovies", prefs.showMovies.first())
                put("showSeries", prefs.showSeries.first())
                put("combineDuplicates", prefs.combineDuplicates.first())
            })

            // Watch progress (VOD & Series)
            val vodWatched = db.vodDao().getUserData().filter { it.watchedMs > 0 }
                .map { JSONObject().apply { put("streamId", it.streamId); put("watchedMs", it.watchedMs); put("durationMs", it.durationMs) } }
            put("vodProgress", JSONArray(vodWatched))

            // My Channels of the profile watching here (none without a main provider).
            val mine = try { movieChannels.customDefinitions() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { emptyList() }
            if (mine.isNotEmpty()) {
                val out = mine.map { outgoing(it) }
                put("customChannels", JSONArray(out.map { it.toJson() }))
                putCustomChannelNames(this, out)
            }
        }
    }

    /**
     * [c] as it's sent: its extra-provider picks numbered as this device's providers are now (the
     * "providers" tags say which is which), and without its provider ties (login hashes stay here).
     */
    internal suspend fun outgoing(c: com.iptvapp.data.moviechannels.CustomChannel): com.iptvapp.data.moviechannels.CustomChannel =
        try { movieChannels.withCurrentServers(c) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { c }
            .copy(servers = emptyMap())

    /**
     * The titles of the movies and series [channels] picked and the names of their categories (on
     * every provider), so a device without the same provider can find them there by name. Names
     * only, never links.
     */
    internal suspend fun putCustomChannelNames(json: JSONObject, channels: List<com.iptvapp.data.moviechannels.CustomChannel>) {
        try {
            val entries = channels.flatMap { it.pickedEntries }.distinct()
            val picks = JSONObject()
            entries.filter { it.serverIndex < 0 }.let { main ->
                main.filterIsInstance<com.iptvapp.data.moviechannels.CustomChannel.Companion.Entry.Movie>().map { it.streamId }.chunked(500).forEach { ids -> db.vodDao().getVodByIds(ids).forEach { picks.put("v${it.streamId}", it.name) } }
                main.filterIsInstance<com.iptvapp.data.moviechannels.CustomChannel.Companion.Entry.Show>().map { it.seriesId }.chunked(500).forEach { ids -> db.seriesDao().getSeriesByIds(ids).forEach { picks.put("s${it.seriesId}", it.name) } }
            }
            for ((i, list) in entries.filter { it.serverIndex >= 0 }.groupBy { it.serverIndex }) {
                list.filterIsInstance<com.iptvapp.data.moviechannels.CustomChannel.Companion.Entry.Movie>().map { it.streamId }.chunked(500).forEach { ids ->
                    db.mergedVodDao().getByIndexAndIds(i, ids).forEach { picks.put(com.iptvapp.data.moviechannels.CustomChannel.Companion.Entry.Movie(it.streamId, i).sortKey, it.name) }
                }
                list.filterIsInstance<com.iptvapp.data.moviechannels.CustomChannel.Companion.Entry.Show>().map { it.seriesId }.chunked(500).forEach { ids ->
                    db.mergedSeriesDao().getByIndexAndIds(i, ids).forEach { picks.put(com.iptvapp.data.moviechannels.CustomChannel.Companion.Entry.Show(it.seriesId, i).sortKey, it.name) }
                }
            }
            val cats = JSONObject()
            val keys = channels.flatMap { it.categoryIds }.distinct().map { com.iptvapp.data.moviechannels.CategoryKey.parse(it) }
            keys.filter { it.serverIndex < 0 }.forEach { k -> db.categoryDao().getCategoryById(k.categoryId)?.let { cats.put(k.key, it.categoryName) } }
            for ((i, list) in keys.filter { it.serverIndex >= 0 }.groupBy { it.serverIndex }) {
                val names = db.mergedVodDao().getCategorySummaries(i).first().associate { it.categoryId to it.categoryName }
                list.forEach { k -> names[k.categoryId]?.takeIf { it.isNotBlank() }?.let { cats.put(k.key, it) } }
            }
            if (picks.length() > 0) json.put("customChannelPickNames", picks)
            if (cats.length() > 0) json.put("customChannelCategoryNames", cats)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "My Channels names not added", e)
        }
    }

    /** "Send to TV" for one of My Channels: only that channel, with the provider tags it's checked against. */
    suspend fun buildCustomChannelPayload(token: String, channel: com.iptvapp.data.moviechannels.CustomChannel): JSONObject =
        withContext(Dispatchers.IO) {
            JSONObject()
                .put("version", 2)
                .put("syncedAt", System.currentTimeMillis())
                .put("device", Build.MODEL)
                .put("providers", JSONObject(providerTags(token)))
                .also { o -> outgoing(channel).let { c -> o.put("customChannelSingle", c.toJson()); putCustomChannelNames(o, listOf(c)) } }
        }

    /** What applying My Channels from a payload did. */
    private data class MyChannelsApplied(
        val added: Int,
        val updated: Int,
        val names: List<String>,
        /** Nothing was copied, and why. */
        val note: String,
        /** Copied, with something to know (titles not found, list full). */
        val info: String = "",
        /** Came from another main provider: picks and categories were found by name. */
        val byTitle: Boolean = false,
    ) {
        val changed get() = added + updated
    }

    /**
     * My Channels in [json]: one sent on purpose ("customChannelSingle", always lands) or a whole
     * list (merged). Between different main providers, title words and favorites land as they are,
     * and picks and categories are found here by title and category name
     * ([com.iptvapp.data.moviechannels.CustomChannelCrossProvider]).
     */
    private suspend fun applyCustomChannels(json: JSONObject, localTags: Map<String, String>, remoteTags: Map<String, String>): MyChannelsApplied? {
        val CC = com.iptvapp.data.moviechannels.CustomChannel
        val single = json.optJSONObject("customChannelSingle")?.let { CC.fromJson(it) }
        val list = json.optJSONArray("customChannels")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { o -> CC.fromJson(o) } }.distinctBy { it.id }.take(CC.MAX_CHANNELS)
        }.orEmpty()
        if (single == null && list.isEmpty()) return null
        val received = if (single != null) listOf(single) else list
        val t = translateCustomChannels(
            received, json.optJSONObject("customChannelPickNames").toStringMap(), json.optJSONObject("customChannelCategoryNames").toStringMap(),
            localTags, remoteTags,
        )
        val skipped = t.leftOut
        val missedTitles = t.missedTitles
        val byTitle = t.byTitle
        val incoming = t.channels
        if (incoming.isEmpty()) {
            return MyChannelsApplied(0, 0, emptyList(), when (skipped.size) {
                1 -> "Couldn't match \"${skipped[0]}\" titles on this provider, so it wasn't copied."
                else -> "Couldn't match the titles of ${skipped.joinToString { "\"$it\"" }} on this provider, so they weren't copied."
            })
        }
        val translatedSingle = if (single != null) incoming.single() else null
        val before = movieChannels.customDefinitions().associateBy { it.id }
        val saved = movieChannels.updateCustom { current ->
            if (translatedSingle != null) com.iptvapp.data.moviechannels.CustomChannelStore.upsertFromSync(current, translatedSingle)
            else com.iptvapp.data.moviechannels.CustomChannelStore.mergeSyncLists(current, incoming)
        } ?: return MyChannelsApplied(0, 0, emptyList(), "My Channels weren't copied: this device isn't logged in.")
        val savedById = saved.associateBy { it.id }
        val changed = incoming.mapNotNull { c -> savedById[c.id]?.takeIf { s -> before[c.id] != s } }
        val dropped = incoming.count { it.id !in savedById }
        val info = listOfNotNull(
            if (dropped > 0) "My Channels is full (${CC.MAX_CHANNELS}), so $dropped didn't fit." else null,
            if (missedTitles > 0) "$missedTitles of the titles aren't on this provider." else null,
            if (skipped.isNotEmpty()) "Couldn't match ${skipped.joinToString { "\"$it\"" }} on this provider." else null,
        ).joinToString(" ")
        // A single channel that didn't fit is a failure; a list that partly fit isn't.
        val note = if (single != null && dropped > 0) "My Channels is full (${CC.MAX_CHANNELS}), so \"${single.name}\" didn't fit." else ""
        return MyChannelsApplied(changed.count { it.id !in before }, changed.count { it.id in before }, changed.map { it.name }, note,
            info = if (note.isEmpty()) info else "", byTitle = byTitle)
    }

    /** My Channels from another device, moved onto this device's providers (see [applyCustomChannels]). */
    internal data class MyChannelsTranslated(
        val channels: List<com.iptvapp.data.moviechannels.CustomChannel>,
        /** Channels left out: nothing they play was found here. */
        val leftOut: List<String>,
        /** Titles not found in the channels that were kept. */
        val missedTitles: Int,
        val byTitle: Boolean,
    )

    /**
     * [received] moved onto this device: the sender's provider n is this device's provider m when
     * their tags ([remoteTags] / [localTags], made with the same key) match; otherwise picks and
     * categories are found by the titles and names in [pickNames] / [catNames].
     */
    internal suspend fun translateCustomChannels(
        received: List<com.iptvapp.data.moviechannels.CustomChannel>,
        pickNames: Map<String, String>,
        catNames: Map<String, String>,
        localTags: Map<String, String>,
        remoteTags: Map<String, String>,
    ): MyChannelsTranslated {
        val X = com.iptvapp.data.moviechannels.CustomChannelCrossProvider
        // The sender's provider n is this device's provider m when their tags (keyed by the
        // pairing) match: its picks keep their ids there. -1 is the main provider on either side.
        val extraHere = repository.movieChannelExtraServers().mapTo(HashSet()) { it.index }
        val serverMap = HashMap<Int, Int?>()
        fun mapServer(theirs: Int): Int? = serverMap.getOrPut(theirs) {
            val rt = remoteTags[theirs.toString()]?.takeIf { it.isNotEmpty() } ?: return@getOrPut null
            val mine = localTags.entries.firstOrNull { HandoffCrypto.constantTimeEquals(it.value, rt) }?.key?.toIntOrNull() ?: return@getOrPut null
            mine.takeIf { it == -1 || it in extraHere }
        }
        val movieCache = HashMap<String, String?>()
        val seriesCache = HashMap<String, String?>()
        var localCats: Map<String, String>? = null
        suspend fun localCategory(name: String): String? {
            val cats = localCats ?: run {
                // The main provider's categories first, then each extra provider's.
                val main = db.categoryDao().getCategoriesByType("vod").first().map { X.normalize(it.categoryName) to it.categoryId }
                val extra = repository.movieChannelMergedCategories().map { (i, id, n) -> X.normalize(n) to com.iptvapp.data.moviechannels.CategoryKey(i, id).key }
                (main + extra).groupBy({ it.first }, { it.second }).mapValues { it.value.first() }
            }.also { localCats = it }
            return cats[X.normalize(name)]
        }
        val skipped = ArrayList<String>()
        var missedTitles = 0
        var byTitle = false
        val incoming = received.mapNotNull { c ->
            val r = X.translate(c, pickNames, catNames, ::mapServer,
                findMovie = { t -> movieCache.getOrPut(X.normalize(t)) { findLocalMovie(t, extraHere) } },
                findSeries = { t -> seriesCache.getOrPut(X.normalize(t)) { findLocalSeries(t, extraHere) } },
                findCategory = { n -> localCategory(n) },
            )
            if (r.byName > 0) byTitle = true
            // A channel left out is named on its own; its missing titles aren't counted again.
            if (r.channel == null) skipped += c.name else missedTitles += r.missed
            r.channel
        }
        return MyChannelsTranslated(incoming, skipped, missedTitles, byTitle)
    }

    private fun JSONObject?.toStringMap(): Map<String, String> =
        this?.let { o -> o.keys().asSequence().associateWith { o.optString(it) }.filterValues { it.isNotBlank() } }.orEmpty()

    /**
     * The movie on this device with exactly [title] (case and spacing aside): its key on the main
     * provider ("v12") if it's there, otherwise on the first extra provider in [extra] that has it
     * ("v0:12"). The title as it is first (LIKE ignores case), then any spacing of the same words.
     */
    private suspend fun findLocalMovie(title: String, extra: Set<Int>): String? {
        val want = com.iptvapp.data.moviechannels.CustomChannelCrossProvider.normalize(title)
        fun same(name: String) = com.iptvapp.data.moviechannels.CustomChannelCrossProvider.normalize(name) == want
        val spaced = "%" + want.split(" ").joinToString("%") + "%"
        (db.vodDao().findByNameLike(want).firstOrNull { same(it.name) } ?: db.vodDao().findByNameLike(spaced).firstOrNull { same(it.name) })
            ?.let { return "v${it.streamId}" }
        for (i in extra.sorted()) {
            (db.mergedVodDao().findByNameLike(i, want).firstOrNull { same(it.name) } ?: db.mergedVodDao().findByNameLike(i, spaced).firstOrNull { same(it.name) })
                ?.let { return com.iptvapp.data.moviechannels.CustomChannel.Companion.Entry.Movie(it.streamId, i).sortKey }
        }
        return null
    }

    /** The same for a series (hidden ones aren't used). */
    private suspend fun findLocalSeries(title: String, extra: Set<Int>): String? {
        val want = com.iptvapp.data.moviechannels.CustomChannelCrossProvider.normalize(title)
        fun same(name: String) = com.iptvapp.data.moviechannels.CustomChannelCrossProvider.normalize(name) == want
        val spaced = "%" + want.split(" ").joinToString("%") + "%"
        (db.seriesDao().findByNameLike(want).firstOrNull { same(it.name) } ?: db.seriesDao().findByNameLike(spaced).firstOrNull { same(it.name) })
            ?.let { return "s${it.seriesId}" }
        for (i in extra.sorted()) {
            (db.mergedSeriesDao().findByNameLike(i, want).firstOrNull { same(it.name) } ?: db.mergedSeriesDao().findByNameLike(i, spaced).firstOrNull { same(it.name) })
                ?.let { return com.iptvapp.data.moviechannels.CustomChannel.Companion.Entry.Show(it.seriesId, i).sortKey }
        }
        return null
    }

    suspend fun applySyncPayload(json: JSONObject, token: String): LocalSyncResult = withContext(Dispatchers.IO) {
        var favCount = 0
        var catCount = 0
        val fromDevice = json.optString("device", "paired device")

        try {
            // Older builds sent provider logins here; they are never applied.
            val localTags = providerTags(token)
            val remoteTags = json.optJSONObject("providers")?.let { o -> o.keys().asSequence().associateWith { o.optString(it) } }.orEmpty()
            val samePrimary = localTags["-1"]?.let { HandoffCrypto.constantTimeEquals(it, remoteTags["-1"].orEmpty()) } == true
            val sameProviders = localTags.isNotEmpty() && localTags.keys == remoteTags.keys &&
                localTags.all { (k, v) -> HandoffCrypto.constantTimeEquals(v, remoteTags[k].orEmpty()) }

            // The sender's main provider may be one of this device's extra providers: then its
            // favorites go there by id (4a), not to a namesake on this device's main provider.
            val primaryAsExtra = if (samePrimary) null else remoteTags["-1"]?.takeIf { it.isNotEmpty() }?.let { rt ->
                localTags.entries.firstOrNull { it.key != "-1" && HandoffCrypto.constantTimeEquals(it.value, rt) }?.key?.toIntOrNull()
            }

            // Remote stream id → local main-provider stream id: the same id on the same provider,
            // otherwise one channel with exactly that name.
            val channelNames = json.optJSONObject("channelNames")
            val existingIds = if (samePrimary) db.channelDao().getAllChannelIds().toSet() else emptySet()
            val idMap = HashMap<Int, Int?>()
            suspend fun localId(remoteId: Int): Int? = idMap.getOrPut(remoteId) {
                if (samePrimary) return@getOrPut remoteId.takeIf { it in existingIds }
                if (primaryAsExtra != null) return@getOrPut null
                val name = channelNames?.optString(remoteId.toString(), "")?.trim().orEmpty()
                if (name.isBlank()) return@getOrPut null
                db.channelDao().findByNameLike(name).firstOrNull { it.name.trim().equals(name, ignoreCase = true) }?.streamId
            }

            // 1. Favorite Categories (category ids belong to one provider)
            val favCats = json.optJSONArray("favoriteCategoryIds")
            if (favCats != null && samePrimary) {
                val remoteCats = (0 until favCats.length()).map { favCats.getString(it) }.toSet()
                val localCats = prefs.favoriteLiveCategoryIds.first()
                val mergedCats = localCats + remoteCats
                prefs.setFavoriteLiveCategoryIds(mergedCats)
                catCount = remoteCats.size
            }

            // 2. Favorite Channels
            val favChannels = json.optJSONArray("favoriteChannelIds")
            if (favChannels != null) {
                for (i in 0 until favChannels.length()) {
                    val id = localId(favChannels.optInt(i, -1)) ?: continue
                    db.channelDao().setFavorite(id, true)
                    favCount++
                }
            }

            // 3. Folders
            val folders = json.optJSONArray("favoriteFolders")
            val channelFolders = json.optJSONObject("channelFolders")
            if (folders != null) {
                val existingFolders = db.favoriteFolderDao().getAll().first()
                val idByName = existingFolders.associate { it.name to it.id }.toMutableMap()
                var nextOrder = existingFolders.size
                for (i in 0 until folders.length()) {
                    val name = folders.getString(i)
                    if (name !in idByName) {
                        val newId = db.favoriteFolderDao().insert(
                            FavoriteFolderEntity(name = name, sortOrder = nextOrder++)
                        ).toInt()
                        idByName[name] = newId
                    }
                }
                if (channelFolders != null) {
                    val keys = channelFolders.keys()
                    while (keys.hasNext()) {
                        val streamIdStr = keys.next()
                        val folderName = channelFolders.optString(streamIdStr)
                        val streamId = streamIdStr.toIntOrNull()?.let { localId(it) }
                        if (streamId != null && folderName.isNotEmpty()) {
                            idByName[folderName]?.let { folderId ->
                                db.channelDao().setFavoriteFolder(streamId, folderId)
                            }
                        }
                    }
                }
            }

            // 4. Favorite Order. Main and extra-provider favorites share one order (favOrder), so the
            // sender's own values travel (favoriteOrderValues); a list position is the fallback.
            val favOrder = json.optJSONArray("favoriteOrder")
            val orderValues = json.optJSONObject("favoriteOrderValues")
            fun orderOf(remoteId: Int, index: Int): Int =
                if (orderValues?.has(remoteId.toString()) == true) orderValues.optInt(remoteId.toString(), index) else index
            if (favOrder != null) {
                val localFavs = db.channelDao().getFavoriteChannelIds().toSet()
                for (i in 0 until favOrder.length()) {
                    val remoteId = favOrder.optInt(i, -1)
                    val streamId = localId(remoteId) ?: continue
                    if (streamId in localFavs) {
                        db.channelDao().updateFavOrder(streamId, orderOf(remoteId, i))
                    }
                }
            }

            // 4a. The sender's main-provider favorites that belong in the merged catalog here, by id:
            // its main provider is an extra one here, or it's this main provider too and the channel
            // is only in the Providers browser's list (slot -1). Favorites, folders and order there.
            val mergedSlot = primaryAsExtra ?: if (samePrimary) -1 else null
            if (mergedSlot != null && favChannels != null) {
                val folderIds = db.favoriteFolderDao().getAll().first().associate { it.name to it.id }
                val position = json.optJSONArray("favoriteOrder")
                    ?.let { a -> (0 until a.length()).associate { a.optInt(it) to orderOf(a.optInt(it), it) } }.orEmpty()
                for (i in 0 until favChannels.length()) {
                    val sid = favChannels.optInt(i, -1)
                    if (mergedSlot == -1 && sid in existingIds) continue // in the main list: done in step 2
                    if (db.mergedChannelDao().getByIndexAndId(mergedSlot, sid) == null) continue
                    val folderId = channelFolders?.optString(sid.toString(), "")?.takeIf { it.isNotEmpty() }?.let { folderIds[it] }
                    if (folderId != null) db.mergedChannelDao().setFavoriteFolder(mergedSlot, sid, folderId)
                    else db.mergedChannelDao().setFavorite(mergedSlot, sid, true)
                    position[sid]?.let { db.mergedChannelDao().updateFavOrder(mergedSlot, sid, it) }
                    favCount++
                }
            }

            // 4b. Other providers' favorites: by id, only on the local provider with the same tag —
            // which may be this device's main provider (then they go in the main channel list).
            val extras = json.optJSONArray("extraFavorites")
            if (extras != null && extras.length() > 0) {
                val indexByTag = localTags.entries.associate { (k, v) -> v to k.toInt() }
                val folderIds = db.favoriteFolderDao().getAll().first().associate { it.name to it.id }
                for (i in 0 until extras.length()) {
                    val item = extras.optJSONObject(i) ?: continue
                    val serverIndex = indexByTag[item.optString("p")] ?: continue
                    val streamId = item.optInt("i", -1)
                    val folderId = item.optString("f", "").takeIf { it.isNotEmpty() }?.let { folderIds[it] }
                    // A main-provider channel may be only in the Providers browser's list (merged_channels, slot -1).
                    if (serverIndex == -1 && db.channelDao().getChannelById(streamId) != null) {
                        if (folderId != null) db.channelDao().setFavoriteFolder(streamId, folderId)
                        db.channelDao().setFavorite(streamId, true)
                        if (item.has("o")) db.channelDao().updateFavOrder(streamId, item.optInt("o"))
                    } else {
                        if (db.mergedChannelDao().getByIndexAndId(serverIndex, streamId) == null) continue
                        if (folderId != null) db.mergedChannelDao().setFavoriteFolder(serverIndex, streamId, folderId)
                        else db.mergedChannelDao().setFavorite(serverIndex, streamId, true)
                        if (item.has("o")) db.mergedChannelDao().updateFavOrder(serverIndex, streamId, item.optInt("o"))
                    }
                    favCount++
                }
            }

            // 4c. Smart Channel favorites. A member resolves by id on the provider with its tag, or
            // (main provider differs and isn't here as an extra) by exact name on the main provider.
            // Starred as the local group holding that channel, else as the channel itself.
            val groupFavs = json.optJSONArray("groupFavorites")
            if (groupFavs != null && groupFavs.length() > 0) {
                val indexByTag = localTags.entries.associate { (k, v) -> v to k.toInt() }
                val byName = !samePrimary && primaryAsExtra == null
                for (i in 0 until groupFavs.length()) {
                    val members = groupFavs.optJSONObject(i)?.optJSONArray("m") ?: continue
                    val resolved = ArrayList<Pair<Int, Int>>()
                    for (j in 0 until members.length()) {
                        val m = members.optJSONObject(j) ?: continue
                        val serverIndex = indexByTag[m.optString("p")]
                        val streamId = m.optInt("i", -1)
                        val here = serverIndex != null && (
                            (serverIndex == -1 && db.channelDao().getChannelById(streamId) != null) ||
                                db.mergedChannelDao().getByIndexAndId(serverIndex, streamId) != null)
                        if (here) { resolved += serverIndex!! to streamId; continue }
                        val name = m.optString("n", "").trim()
                        if (byName && serverIndex == null && name.isNotEmpty()) {
                            db.channelDao().findByNameLike(name).firstOrNull { it.name.trim().equals(name, ignoreCase = true) }
                                ?.let { resolved += -1 to it.streamId }
                        }
                    }
                    if (resolved.isEmpty()) continue
                    val groupId = resolved.firstNotNullOfOrNull { (s, id) -> smartChannels.playbackGroupId(s, id) }
                    if (groupId != null) {
                        smartChannels.favoriteGroup(groupId)
                    } else {
                        val (s, id) = resolved.first()
                        if (s == -1 && db.channelDao().getChannelById(id) != null) db.channelDao().setFavorite(id, true)
                        else db.mergedChannelDao().setFavorite(s, id, true)
                    }
                    favCount++
                }
            }

            // 5. Top Favorites: its items name provider slots, so only between identical setups
            val topFav = json.optString("topFavorites", "")
            if (topFav.isNotEmpty() && sameProviders) {
                // Only items on a slot verified as the same provider on both sides: a disabled
                // provider has no tag, so its slot may hold a different provider here.
                val state = com.iptvapp.data.home.TopFavorites.parse(topFav)
                val kept = state.copy(items = state.items.filter { it.serverIndex.toString() in localTags })
                prefs.setTopFavoritesJson(com.iptvapp.data.home.TopFavorites.toJson(kept))
            }

            // 6. Preferences
            val prefJson = json.optJSONObject("preferences")
            if (prefJson != null) {
                prefJson.optString("preferredFormat", "").takeIf { it.isNotEmpty() }?.let { prefs.setPreferredFormat(it) }
                // "" is a real choice here: No preference.
                if (prefJson.has("preferredAudioLanguage")) prefs.setPreferredAudioLanguage(prefJson.optString("preferredAudioLanguage", ""))
                if (prefJson.has("preferredSubtitleLanguage")) prefs.setPreferredSubtitleLanguage(prefJson.optString("preferredSubtitleLanguage", ""))
                if (prefJson.has("usaOnlyChannels")) prefs.setUsaOnlyChannels(prefJson.optBoolean("usaOnlyChannels", true))
                if (prefJson.has("showMovies")) prefs.setShowMovies(prefJson.optBoolean("showMovies", true))
                if (prefJson.has("showSeries")) prefs.setShowSeries(prefJson.optBoolean("showSeries", true))
                if (prefJson.has("combineDuplicates")) prefs.setCombineDuplicates(prefJson.optBoolean("combineDuplicates", true))
            }

            // 7. VOD Progress (movie ids belong to one provider)
            val vodProgress = json.optJSONArray("vodProgress")
            if (vodProgress != null && samePrimary) {
                for (i in 0 until vodProgress.length()) {
                    val item = vodProgress.optJSONObject(i) ?: continue
                    val sid = item.optInt("streamId", -1)
                    val watched = item.optLong("watchedMs", 0L)
                    val dur = item.optLong("durationMs", 0L)
                    if (sid > 0 && watched > 0) {
                        val current = db.vodDao().getWatchedMs(sid) ?: 0L
                        if (watched > current) db.vodDao().updateWatchProgress(sid, watched, dur)
                    }
                }
            }

            // 8. My Channels.
            val mine = applyCustomChannels(json, localTags, remoteTags)

            prefs.setLastSyncTime(System.currentTimeMillis())
            // Just one of My Channels, sent on purpose: say what happened to it.
            if (json.has("customChannelSingle") && !json.has("favoriteChannelIds")) {
                val byTitleNote = if (mine?.byTitle == true) " (matched by title)" else ""
                val name = json.optJSONObject("customChannelSingle")?.optString("name").orEmpty()
                val msg = when {
                    mine == null -> "Couldn't read the channel sent from $fromDevice."
                    mine.note.isNotEmpty() -> mine.note
                    mine.added > 0 -> "Added \"${mine.names.first()}\" to My Channels from $fromDevice$byTitleNote."
                    mine.updated > 0 -> "Updated \"${mine.names.first()}\" in My Channels from $fromDevice$byTitleNote."
                    else -> "\"$name\" from $fromDevice is already in My Channels."
                } + mine?.info?.takeIf { it.isNotEmpty() && mine.note.isEmpty() }?.let { " $it" }.orEmpty()
                return@withContext LocalSyncResult(success = mine != null && mine.note.isEmpty(), message = msg, targetDevice = fromDevice)
            }
            val channels = if (mine != null && mine.changed > 0) " and ${mine.changed} of My Channels" else ""
            val match = if (samePrimary || primaryAsExtra != null) "" else " (different provider: matched by name)"
            val note = (mine?.note?.takeIf { it.isNotEmpty() } ?: mine?.info?.takeIf { it.isNotEmpty() })?.let { " $it" }.orEmpty()
            LocalSyncResult(
                success = true,
                message = "Synced $favCount favorites$channels from $fromDevice$match.$note",
                favoritesCount = favCount,
                categoriesCount = catCount,
                targetDevice = fromDevice
            )
        } catch (e: Exception) {
            Log.e(TAG, "applySyncPayload error", e)
            LocalSyncResult(success = false, message = "Sync from $fromDevice failed", retryable = true)
        }
    }

    /**
     * Sends one of My Channels to the paired TV at [host]. The TV adds it (or updates its copy) for
     * the profile watching there and says so on screen.
     */
    suspend fun pushCustomChannel(
        host: String,
        port: Int = RemoteControlServer.PORT,
        token: String,
        channel: com.iptvapp.data.moviechannels.CustomChannel,
    ): LocalSyncResult = withContext(Dispatchers.IO) {
        try {
            val (code, err) = postSync(host, port, token, buildCustomChannelPayload(token, channel))
            if (code in 200..299) LocalSyncResult(success = true, message = "Sent \"${channel.name}\". The TV shows a message when it's in My Channels.")
            else LocalSyncResult(success = false, message = "TV returned: $err", httpCode = code, refusal = err)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "pushCustomChannel failed", e)
            LocalSyncResult(success = false, message = "Could not reach the TV. Check it's on and on the same Wi-Fi.")
        }
    }

    // ---- Off-network Send to TV: the online mailbox (MailboxEnvelope, MyChannelMailbox) ----

    private var mailboxStoreOverride: MailboxStore? = null
    private val mailboxStore: MailboxStore by lazy { mailboxStoreOverride ?: FirestoreMailboxStore() }
    private val mailboxLock = kotlinx.coroutines.sync.Mutex()

    /** Tests replace the online mailbox with their own. */
    internal fun useMailboxStore(store: MailboxStore) { mailboxStoreOverride = store }

    /**
     * Leaves one of My Channels for the TV paired under [token] ([tvLabel]) in the online mailbox,
     * locked with the pairing secret. The TV adds it the next time MKTV is open there.
     */
    suspend fun mailCustomChannel(
        tvLabel: String,
        token: String,
        channel: com.iptvapp.data.moviechannels.CustomChannel,
        nowMs: Long = System.currentTimeMillis(),
    ): LocalSyncResult = withContext(Dispatchers.IO) {
        try {
            val payload = com.iptvapp.handoff.MailboxEnvelope.onlyMyChannel(buildCustomChannelPayload(token, channel))
                ?: return@withContext LocalSyncResult(success = false, message = "Couldn't send \"${channel.name}\".")
            val item = com.iptvapp.handoff.MailboxEnvelope.seal(token, payload, nowMs)
                ?: return@withContext LocalSyncResult(success = false, message = "\"${channel.name}\" is too big to send off Wi-Fi. Send it when you're on the TV's Wi-Fi.")
            mailboxStore.put(com.iptvapp.handoff.MailboxEnvelope.boxId(token), item, nowMs + com.iptvapp.handoff.MailboxEnvelope.MAX_AGE_MS)
            LocalSyncResult(success = true, queued = true,
                message = "Sent \"${channel.name}\". It appears on $tvLabel the next time MKTV is open there.")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "mailCustomChannel failed: ${e.javaClass.simpleName}")
            LocalSyncResult(success = false, message = "Couldn't reach $tvLabel or the internet. Try again when this phone is online.")
        }
    }

    /**
     * Adds My Channels left in the online mailbox by the phones paired under [secrets] (this TV's
     * pairing secrets, RemoteControlServer.pairedTokens: the ones Wi-Fi sends are accepted with),
     * then deletes them; one that hit an error while being added stays for the next check (until a
     * week old). Anything that isn't for this pairing, was changed, or is more
     * than a week old is deleted unread. Returns what each one did, for the TV to show.
     */
    suspend fun collectMailbox(
        secrets: Collection<String>,
        nowMs: Long = System.currentTimeMillis(),
    ): List<LocalSyncResult> = withContext(Dispatchers.IO) {
        if (!mailboxLock.tryLock()) return@withContext emptyList()
        try {
            val out = mutableListOf<LocalSyncResult>()
            for (secret in secrets.filter { it.isNotEmpty() }.distinct()) {
                val box = com.iptvapp.handoff.MailboxEnvelope.boxId(secret)
                val items = try { mailboxStore.list(box, MAILBOX_BATCH) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { Log.w(TAG, "mailbox check failed: ${e.javaClass.simpleName}"); continue }
                for ((id, item) in items.sortedBy { it.second?.sentAtMs ?: 0L }) {
                    val payload = item?.let { com.iptvapp.handoff.MailboxEnvelope.open(secret, it, nowMs) }
                        ?.let { com.iptvapp.handoff.MailboxEnvelope.onlyMyChannel(it) }
                    if (payload != null) {
                        val res = applySyncPayload(payload, secret)
                        // An error here (not a refusal) leaves it for the next check, quietly.
                        if (res.retryable) continue
                        out += res
                    }
                    try { mailboxStore.delete(box, id) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { Log.w(TAG, "mailbox delete failed: ${e.javaClass.simpleName}") }
                }
            }
            out
        } finally {
            mailboxLock.unlock()
        }
    }

    /** POSTs a signed sync [payload] to /sync/push: the HTTP code, and the TV's error text when it refused. */
    private fun postSync(host: String, port: Int, token: String, payload: JSONObject): Pair<Int, String> {
        val bodyStr = payload.toString()
        val now = System.currentTimeMillis()
        val sig = RemoteControlServer.sign(token, "POST", "/sync/push", now, bodyStr)
        val url = URL("http://${RemoteControlServer.hostForUrl(host)}:$port/sync/push")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 6000
            readTimeout = 20000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("X-MKTV-Time", now.toString())
            setRequestProperty("X-MKTV-Sig", sig)
        }
        try {
            conn.outputStream.use { it.write(bodyStr.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
                return code to ""
            }
            val errText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
            val errJson = try { JSONObject(errText) } catch (_: Exception) { null }
            return code to (errJson?.optString("error")?.takeIf { it.isNotEmpty() } ?: "HTTP $code")
        } finally {
            conn.disconnect()
        }
    }

    suspend fun pushToTv(
        host: String,
        port: Int = RemoteControlServer.PORT,
        token: String
    ): LocalSyncResult = withContext(Dispatchers.IO) {
        try {
            val payload = buildSyncPayload(token)
            val bodyStr = payload.toString()
            val now = System.currentTimeMillis()
            val sig = RemoteControlServer.sign(token, "POST", "/sync/push", now, bodyStr)

            val url = URL("http://${RemoteControlServer.hostForUrl(host)}:$port/sync/push")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 6000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-MKTV-Time", now.toString())
                setRequestProperty("X-MKTV-Sig", sig)
            }

            conn.outputStream.use { it.write(bodyStr.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
                prefs.setLastSyncTime(System.currentTimeMillis())
                // The TV applies it in the background and shows its own "Synced" message.
                LocalSyncResult(
                    success = true,
                    message = "Sent ${payload.optJSONArray("favoriteChannelIds")?.length() ?: 0} favorites, settings" +
                        (payload.optJSONArray("customChannels")?.length()?.takeIf { it > 0 }?.let { " and $it of My Channels" } ?: "") +
                        " to the TV. It shows a message when they're in.",
                    favoritesCount = payload.optJSONArray("favoriteChannelIds")?.length() ?: 0
                )
            } else {
                val errText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                val errJson = try { JSONObject(errText) } catch (_: Exception) { null }
                val errMsg = errJson?.optString("error") ?: "HTTP $code"
                LocalSyncResult(success = false, message = "TV returned: $errMsg")
            }
        } catch (e: Exception) {
            Log.e(TAG, "pushToTv failed", e)
            LocalSyncResult(success = false, message = "Could not reach TV: ${e.message}")
        }
    }

    suspend fun pullFromTv(
        host: String,
        port: Int = RemoteControlServer.PORT,
        token: String
    ): LocalSyncResult = withContext(Dispatchers.IO) {
        try {
            val now = System.currentTimeMillis()
            val sig = RemoteControlServer.sign(token, "GET", "/sync/pull", now, "")

            val url = URL("http://${RemoteControlServer.hostForUrl(host)}:$port/sync/pull")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 20000
                setRequestProperty("X-MKTV-Time", now.toString())
                setRequestProperty("X-MKTV-Sig", sig)
            }

            val code = conn.responseCode
            if (code in 200..299) {
                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val payload = openPullReply(token, sig, JSONObject(responseText))
                    ?: return@withContext LocalSyncResult(success = false, message = "The TV's answer wasn't signed by your paired TV, so nothing was changed")
                applySyncPayload(payload, token)
            } else {
                val errText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                val errJson = try { JSONObject(errText) } catch (_: Exception) { null }
                val errMsg = errJson?.optString("error") ?: "HTTP $code"
                LocalSyncResult(success = false, message = "TV returned: $errMsg")
            }
        } catch (e: Exception) {
            Log.e(TAG, "pullFromTv failed", e)
            LocalSyncResult(success = false, message = "Could not reach TV: ${e.message}")
        }
    }
}
