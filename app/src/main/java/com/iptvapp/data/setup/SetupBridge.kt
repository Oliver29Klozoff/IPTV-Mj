package com.iptvapp.data.setup

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.room.withTransaction
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.moviechannels.CustomChannel
import com.iptvapp.data.moviechannels.CustomChannelCrossProvider
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.data.moviechannels.SmartPrefs
import com.iptvapp.data.profile.Profile
import com.iptvapp.data.profile.ProfileStore
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.handoff.AppHandoffCatalog
import com.iptvapp.handoff.Handoff
import com.iptvapp.handoff.HandoffCrypto
import com.iptvapp.sync.LocalSyncManager
import com.iptvapp.util.isLargeScreenDevice
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Easy Transfer on this device: makes a setup from what's here, finds a setup's favorites, numbers,
 * My Channels and progress on this device's providers, and reads and writes the cells an import
 * changes ([SetupCells]). Only allowlisted settings ([SetupSettings]) are ever read or written.
 */
@Singleton
class SetupBridge @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: IptvDatabase,
    private val prefs: PreferencesManager,
    private val repository: XtreamRepository,
    private val movieChannels: MovieChannels,
    private val sync: LocalSyncManager,
) : SetupCells {

    val restoreStore: RestoreStore by lazy { RestoreStore(File(context.filesDir, "setup/restore")) }
    val applier: SetupApplier by lazy { SetupApplier(this, restoreStore) }
    val templates: SetupTemplateStore by lazy { SetupTemplateStore(File(context.filesDir, "setup/templates")) }

    /** Provider tags made with [token], by slot (-1 = main provider), for enabled providers. */
    private suspend fun tags(token: String): Map<Int, String> =
        AppHandoffCatalog(db, repository, prefs).providers().associate { it.serverIndex to HandoffCrypto.providerTag(token, it.identity) }

    private fun tokenFor(tagKey: String, pairSecret: String?): String? = when (tagKey) {
        SetupTags.FILE -> SetupTags.FILE_KEY
        SetupTags.PAIR -> pairSecret
        else -> null
    }

    suspend fun targetInfo(): TargetInfo = withContext(Dispatchers.IO) {
        val active = ProfileStore.activeNow(prefs)
        TargetInfo(
            deviceName = Handoff.selfName(context),
            // The screen layout, not the pairing role: a paired car box keeps its phone-layout choices.
            isTv = context.isLargeScreenDevice(),
            profileName = active.name,
            isPrimaryProfile = active.id == Profile.PRIMARY_ID,
            isKidsProfile = prefs.kidsSafeMode.first(),
            hasProvider = repository.movieChannelProvider() != null,
        )
    }

    // ── Making a setup ──────────────────────────────────────────────────────────────

    /**
     * A setup of [sections] from this device. [kind] TEMPLATE carries no provider tags and no
     * progress. [pairSecret] set: tags for that paired device; otherwise file tags.
     */
    suspend fun build(kind: SetupKind, sections: Set<SetupSection>, name: String, pairSecret: String? = null): SetupPackage =
        withContext(Dispatchers.IO) {
            val wanted = if (kind == SetupKind.TEMPLATE) sections - SetupSection.PROGRESS else sections
            val tagKey = if (kind == SetupKind.TEMPLATE) "" else if (pairSecret != null) SetupTags.PAIR else SetupTags.FILE
            val providers = tokenFor(tagKey, pairSecret)?.let { tags(it) }.orEmpty()
            fun tag(slot: Int) = providers[slot].orEmpty()

            val all = prefs.allPrefs().asMap().mapKeys { it.key.name }
            val settings = LinkedHashMap<String, Any>()
            for (s in SetupSettings.all) {
                if (s.section !in wanted) continue
                val raw = normalize(all[s.key]) ?: continue
                val out = if (s.type == SetupSettings.Type.SCREENSAVER) SetupPlanner.screensaverOut(raw as? String, kind) else raw
                SetupSettings.accept(s, out)?.let { settings[s.key] = it }
            }

            val favorites = ArrayList<FavItem>()
            val folders = ArrayList<String>()
            if (SetupSection.FAVORITES in wanted) {
                val folderNames = db.favoriteFolderDao().getAll().first().also { l -> folders += l.map { it.name } }.associate { it.id to it.name }
                db.channelDao().getFavoriteChannelsBlocking().sortedBy { it.favOrder }.forEach {
                    favorites += FavItem(FavKind.CHANNEL, tag(-1), it.streamId.toString(), it.name, it.favoriteFolderId?.let(folderNames::get), it.favOrder)
                }
                db.mergedChannelDao().getAllFavorites().first().forEach {
                    favorites += FavItem(
                        FavKind.CHANNEL, tag(it.serverIndex), it.streamId.toString(), it.name, it.favoriteFolderId?.let(folderNames::get), it.favOrder,
                        combined = it.serverIndex < 0,
                    )
                }
                db.vodDao().getFavoriteVod().first().forEach { favorites += FavItem(FavKind.MOVIE, tag(-1), it.streamId.toString(), it.name) }
                db.mergedVodDao().getAllFavorites().first().forEach {
                    favorites += FavItem(FavKind.MOVIE, tag(it.serverIndex), it.streamId.toString(), it.name, it.favoriteFolderId?.let(folderNames::get))
                }
                db.seriesDao().getFavoriteSeries().first().forEach { favorites += FavItem(FavKind.SERIES, tag(-1), it.seriesId.toString(), it.name) }
                db.mergedSeriesDao().getAllFavorites().first().forEach {
                    favorites += FavItem(FavKind.SERIES, tag(it.serverIndex), it.seriesId.toString(), it.name, it.favoriteFolderId?.let(folderNames::get))
                }
                prefs.favoriteLiveCategoryIds.first().forEach { id ->
                    db.categoryDao().getCategoryById(id)?.let { favorites += FavItem(FavKind.CATEGORY, tag(-1), id, it.categoryName) }
                }
            }

            val numbers = if (SetupSection.NUMBERS in wanted) {
                db.channelDao().getCustomNumbered().mapNotNull { c -> c.customNum?.let { NumberItem(tag(-1), c.streamId, c.name, it) } }
            } else emptyList()

            val myChannels = ArrayList<JSONObject>()
            val pickNames = LinkedHashMap<String, String>()
            val categoryNames = LinkedHashMap<String, String>()
            if (SetupSection.MY_CHANNELS in wanted) {
                val mine = movieChannels.customDefinitions().map { sync.outgoing(it) }
                mine.forEach { myChannels += it.toJson().apply { remove("servers") } }
                val names = JSONObject()
                sync.putCustomChannelNames(names, mine)
                names.optJSONObject("customChannelPickNames")?.let { o -> o.keys().forEach { k -> pickNames[k] = o.optString(k) } }
                names.optJSONObject("customChannelCategoryNames")?.let { o -> o.keys().forEach { k -> categoryNames[k] = o.optString(k) } }
            }

            val moviePrefs = if (SetupSection.MOVIE_PREFS in wanted) movieChannels.smartPrefs().toJson() else null
            val decades = if (SetupSection.MOVIE_PREFS in wanted) movieChannels.decadeChannelsOn() else emptySet()

            val progress = if (SetupSection.PROGRESS in wanted && kind == SetupKind.PERSONAL) readProgressOut(tag(-1)) else emptyList()

            // Through the codec and back: exactly what a receiver would read, nothing more.
            val pkg = SetupPackage(
                id = SetupFiles.newId(), kind = kind, name = SetupText.clean(name, SetupCodec.MAX_SETUP_NAME).ifEmpty { "My MKTV setup" },
                createdAtMs = System.currentTimeMillis(), sourceName = Handoff.selfName(context), sourceTv = context.isLargeScreenDevice(),
                appVersion = com.iptvapp.BuildConfig.VERSION_CODE, sections = wanted, tagKey = tagKey, providers = providers,
                settings = settings, favorites = favorites.take(SetupCodec.MAX_FAVORITES), folders = folders.take(SetupCodec.MAX_FOLDERS),
                numbers = numbers.take(SetupCodec.MAX_NUMBERS), myChannels = myChannels, pickNames = pickNames, categoryNames = categoryNames,
                moviePrefs = moviePrefs, decadeChannels = decades, progress = progress.take(SetupCodec.MAX_PROGRESS),
            )
            SetupCodec.decode(SetupCodec.encode(pkg))
        }

    private fun targetOf(parts: List<String>): com.iptvapp.data.watch.WatchTarget? = when (parts[1]) {
        "vod" -> com.iptvapp.data.watch.WatchTarget.Movie(-1, parts[2].toInt())
        "ep" -> com.iptvapp.data.watch.WatchTarget.Episode(parts[2].toInt(), parts[3].toInt(), parts[4].toInt())
        else -> null
    }

    private suspend fun readProgressOut(tag: String): List<ProgressItem> {
        val marks = repository.watch.marks()
        return readRowsOut(tag).map { g ->
            when (g.kind) {
                ProgressKind.MOVIE -> g.copy(mark = marks[com.iptvapp.data.watch.WatchTarget.Movie(-1, g.id)])
                ProgressKind.EPISODE -> g.copy(mark = marks[com.iptvapp.data.watch.WatchTarget.Episode(g.id, g.season, g.episode)])
                ProgressKind.SERIES -> g
            }
        }
    }

    private fun readRowsOut(tag: String): List<ProgressItem> {
        val sql = db.openHelper.readableDatabase
        val out = ArrayList<ProgressItem>()
        sql.query("SELECT streamId, name, watchedMs, durationMs, lastWatchedAt FROM vod_streams WHERE watchedMs > 0").use { c ->
            while (c.moveToNext()) out += ProgressItem(ProgressKind.MOVIE, tag, c.getInt(0), c.getString(1) ?: "", c.getLong(2), c.getLong(3), watchedAt = c.getLong(4))
        }
        sql.query("SELECT seriesId, name, watchedMs, durationMs, lastWatchedAt FROM series WHERE watchedMs > 0").use { c ->
            while (c.moveToNext()) out += ProgressItem(ProgressKind.SERIES, tag, c.getInt(0), c.getString(1) ?: "", c.getLong(2), c.getLong(3), watchedAt = c.getLong(4))
        }
        sql.query("SELECT e.seriesId, IFNULL(s.name, ''), e.watchedMs, e.durationMs, e.season, e.episode, e.watchedAt FROM episode_watched e LEFT JOIN series s ON s.seriesId = e.seriesId").use { c ->
            while (c.moveToNext()) out += ProgressItem(ProgressKind.EPISODE, tag, c.getInt(0), c.getString(1), c.getLong(2), c.getLong(3), c.getInt(4), c.getInt(5), c.getLong(6))
        }
        return out
    }

    // ── Finding a setup's content here (reads only) ─────────────────────────────────

    /** [pkg]'s provider-dependent content on this device. [pairSecret]: the pairing it came over. */
    suspend fun resolve(pkg: SetupPackage, pairSecret: String? = null): Resolution = withContext(Dispatchers.IO) {
        val token = tokenFor(pkg.tagKey, pairSecret)
        val here = token?.let { tags(it) }.orEmpty()
        val slotByTag = here.entries.associate { (slot, t) -> t to slot }
        fun slotOf(tag: String): Int? = if (tag.isEmpty()) null else slotByTag.entries.firstOrNull { HandoffCrypto.constantTimeEquals(it.key, tag) }?.value
        val sql = db.openHelper.readableDatabase
        fun exists(q: String, vararg a: Any): Boolean = sql.query(q, a).use { it.moveToFirst() }
        fun uniqueByName(table: String, idCol: String, name: String, extra: String = ""): Int? {
            val want = CustomChannelCrossProvider.normalize(name)
            if (want.isEmpty()) return null
            // Every candidate is looked at (no cap that could hide the exact one); a second exact
            // match ends it, since then the name isn't reliable.
            val ids = LinkedHashSet<Int>()
            sql.query("SELECT $idCol, name FROM $table WHERE name LIKE ? $extra", arrayOf<Any>("%" + want.split(" ").joinToString("%") + "%")).use { c ->
                while (ids.size < 2 && c.moveToNext()) if (CustomChannelCrossProvider.normalize(c.getString(1) ?: "") == want) ids += c.getInt(0)
            }
            // Reliable only when exactly one thing here has that name.
            return ids.singleOrNull()
        }

        val favorites = if (SetupSection.FAVORITES in pkg.sections) pkg.favorites.map { f ->
            val slot = slotOf(f.provider)
            val id = f.id
            val cell: String? = when (f.kind) {
                FavKind.CHANNEL -> when {
                    // Back to the list it came from: an id can be in both the main and the combined list.
                    slot == -1 && f.combined && exists("SELECT 1 FROM merged_channels WHERE serverIndex = -1 AND streamId = ?", id.toInt()) ->
                        Cells.fav(f.kind, MAIN_IN_PROVIDERS, id)
                    slot == -1 && exists("SELECT 1 FROM channels WHERE streamId = ?", id.toInt()) -> Cells.fav(f.kind, -1, id)
                    slot == -1 && exists("SELECT 1 FROM merged_channels WHERE serverIndex = -1 AND streamId = ?", id.toInt()) -> Cells.fav(f.kind, MAIN_IN_PROVIDERS, id)
                    slot != null && slot >= 0 && exists("SELECT 1 FROM merged_channels WHERE serverIndex = ? AND streamId = ?", slot, id.toInt()) -> Cells.fav(f.kind, slot, id)
                    else -> null
                }
                FavKind.MOVIE -> when {
                    slot == -1 && exists("SELECT 1 FROM vod_streams WHERE streamId = ?", id.toInt()) -> Cells.fav(f.kind, -1, id)
                    slot != null && slot >= 0 && exists("SELECT 1 FROM merged_vod WHERE serverIndex = ? AND streamId = ?", slot, id.toInt()) -> Cells.fav(f.kind, slot, id)
                    else -> null
                }
                FavKind.SERIES -> when {
                    slot == -1 && exists("SELECT 1 FROM series WHERE seriesId = ?", id.toInt()) -> Cells.fav(f.kind, -1, id)
                    slot != null && slot >= 0 && exists("SELECT 1 FROM merged_series WHERE serverIndex = ? AND seriesId = ?", slot, id.toInt()) -> Cells.fav(f.kind, slot, id)
                    else -> null
                }
                FavKind.CATEGORY -> if (slot == -1 && exists("SELECT 1 FROM categories WHERE categoryId = ? AND type = 'live'", id)) Cells.fav(f.kind, -1, id) else null
            }
            if (cell != null) return@map Resolved(f, cell)
            // The same provider here but the item is gone: never matched by name onto something else.
            if (slot != null) return@map Resolved<FavItem>(f, null, why = "not on this provider any more")
            val byName = when (f.kind) {
                FavKind.CHANNEL -> uniqueByName("channels", "streamId", f.name, "AND isHidden = 0")?.let { Cells.fav(f.kind, -1, it.toString()) }
                FavKind.MOVIE -> uniqueByName("vod_streams", "streamId", f.name)?.let { Cells.fav(f.kind, -1, it.toString()) }
                FavKind.SERIES -> uniqueByName("series", "seriesId", f.name, "AND isHidden = 0")?.let { Cells.fav(f.kind, -1, it.toString()) }
                FavKind.CATEGORY -> uniqueCategory(f.name)?.let { Cells.fav(f.kind, -1, it) }
            }
            Resolved(f, byName, byName = byName != null, why = if (byName == null) "no single match by name" else null)
        } else emptyList()

        val numbers = if (SetupSection.NUMBERS in pkg.sections) pkg.numbers.map { n ->
            val slot = slotOf(n.provider)
            val id = when {
                slot == -1 -> n.id.takeIf { exists("SELECT 1 FROM channels WHERE streamId = ?", it) }
                slot != null -> null
                else -> uniqueByName("channels", "streamId", n.name, "AND isHidden = 0")
            }
            Resolved(n, id?.let { Cells.number(it) }, byName = slot == null && id != null)
        } else emptyList()

        var myChannels = emptyList<JSONObject>()
        var leftOut = emptyList<String>()
        var missedTitles = 0
        val currentMine = if (SetupSection.MY_CHANNELS in pkg.sections) currentMyChannels() else emptyList()
        if (SetupSection.MY_CHANNELS in pkg.sections && repository.movieChannelProvider() != null) {
            val received = pkg.myChannels.mapNotNull { CustomChannel.fromJson(it) }.distinctBy { it.id }.take(CustomChannel.MAX_CHANNELS)
            val local = here.mapKeys { it.key.toString() }
            val remote = pkg.providers.mapKeys { it.key.toString() }
            val t = sync.translateCustomChannels(received, pkg.pickNames, pkg.categoryNames, local, remote)
            myChannels = t.channels.map { canonical(it) }
            leftOut = t.leftOut
            missedTitles = t.missedTitles
        }

        val progress = if (SetupSection.PROGRESS in pkg.sections && pkg.kind == SetupKind.PERSONAL) pkg.progress.map { g ->
            // Progress only lands on the same provider login, by id.
            val ok = slotOf(g.provider) == -1 && when (g.kind) {
                ProgressKind.MOVIE -> exists("SELECT 1 FROM vod_streams WHERE streamId = ?", g.id)
                else -> exists("SELECT 1 FROM series WHERE seriesId = ?", g.id)
            }
            Resolved(g, if (ok) Cells.progress(g) else null)
        } else emptyList()

        Resolution(
            favorites = favorites,
            currentFavorites = if (SetupSection.FAVORITES in pkg.sections) currentFavoriteCells() else emptySet(),
            currentFolders = db.favoriteFolderDao().getAll().first().map { it.name }.toSet(),
            numbers = numbers,
            currentNumbers = if (SetupSection.NUMBERS in pkg.sections) db.channelDao().getCustomNumbered().mapNotNull { c -> c.customNum?.let { c.streamId to it } }.toMap() else emptyMap(),
            myChannels = myChannels,
            myChannelsLeftOut = leftOut,
            myChannelsMissedTitles = missedTitles,
            currentMyChannels = currentMine,
            progress = progress,
        )
    }

    private fun uniqueCategory(name: String): String? {
        val want = CustomChannelCrossProvider.normalize(name)
        val ids = ArrayList<String>()
        db.openHelper.readableDatabase.query("SELECT categoryId, categoryName FROM categories WHERE type = 'live'").use { c ->
            while (c.moveToNext()) if (CustomChannelCrossProvider.normalize(c.getString(1) ?: "") == want) ids += c.getString(0)
        }
        return ids.distinct().singleOrNull()
    }

    private suspend fun currentFavoriteCells(): Set<String> {
        val out = LinkedHashSet<String>()
        val sql = db.openHelper.readableDatabase
        fun collect(q: String, make: (android.database.Cursor) -> String) = sql.query(q).use { c -> while (c.moveToNext()) out += make(c) }
        collect("SELECT streamId FROM channels WHERE isFavorite = 1") { Cells.fav(FavKind.CHANNEL, -1, it.getInt(0).toString()) }
        collect("SELECT serverIndex, streamId FROM merged_channels WHERE isFavorite = 1") {
            Cells.fav(FavKind.CHANNEL, it.getInt(0).let { s -> if (s < 0) MAIN_IN_PROVIDERS else s }, it.getInt(1).toString())
        }
        collect("SELECT streamId FROM vod_streams WHERE isFavorite = 1") { Cells.fav(FavKind.MOVIE, -1, it.getInt(0).toString()) }
        collect("SELECT serverIndex, streamId FROM merged_vod WHERE isFavorite = 1 AND serverIndex >= 0") { Cells.fav(FavKind.MOVIE, it.getInt(0), it.getInt(1).toString()) }
        collect("SELECT seriesId FROM series WHERE isFavorite = 1") { Cells.fav(FavKind.SERIES, -1, it.getInt(0).toString()) }
        collect("SELECT serverIndex, seriesId FROM merged_series WHERE isFavorite = 1 AND serverIndex >= 0") { Cells.fav(FavKind.SERIES, it.getInt(0), it.getInt(1).toString()) }
        prefs.favoriteLiveCategoryIds.first().forEach { out += Cells.fav(FavKind.CATEGORY, -1, it) }
        return out
    }

    /** A channel as this device keeps it, without its provider ties (they're bound when saved). */
    private fun canonical(c: CustomChannel): JSONObject = c.copy(servers = emptyMap()).toJson().apply { remove("servers") }

    private suspend fun currentMyChannels(): List<JSONObject> = movieChannels.customDefinitions().map { canonical(it) }

    // ── Cells ─────────────────────────────────────────────────────────────────────

    override suspend fun providerFingerprint(): String = withContext(Dispatchers.IO) {
        val t = tags(SetupTags.FILE_KEY)
        if (t.isEmpty()) "none" else SetupWire.sha256(t.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}=${it.value}" }.toByteArray())
    }

    override suspend fun read(cells: Collection<String>): Map<String, Any?> = withContext(Dispatchers.IO) {
        val out = HashMap<String, Any?>()
        val all = if (cells.any { it.startsWith("p:") }) prefs.allPrefs().asMap().mapKeys { it.key.name } else emptyMap()
        val folderNames = if (cells.any { it.startsWith("f:") || it.startsWith("d:") }) {
            db.favoriteFolderDao().getAll().first().associate { it.id to it.name }
        } else emptyMap()
        val favCats = if (cells.any { it.startsWith("f:cat:") }) prefs.favoriteLiveCategoryIds.first() else emptySet()
        val marks = if (cells.any { it.startsWith("g:") }) repository.watch.marks() else emptyMap()
        val sql = db.openHelper.readableDatabase
        for (cell in cells) {
            val parts = cell.split(':')
            out[cell] = when (parts[0]) {
                "p" -> normalize(all[cell.removePrefix("p:")])
                "d" -> if (folderNames.containsValue(cell.removePrefix("d:"))) true else null
                "n" -> sql.query("SELECT customNum FROM channels WHERE streamId = ?", arrayOf<Any>(parts[1].toInt())).use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else null
                }
                "f" -> readFavorite(FavKind.of(parts[1]), parts[2].toInt(), parts.drop(3).joinToString(":"), folderNames, favCats)
                "g" -> readProgress(parts, marks)
                "b" -> when (cell) {
                    Cells.MY_CHANNELS -> if (repository.movieChannelProvider() == null) null else JSONArray(currentMyChannels()).toString()
                    Cells.MOVIE_PREFS -> JSONObject().put("prefs", movieChannels.smartPrefs().toJson()).put("decades", JSONArray(movieChannels.decadeChannelsOn().sorted())).toString()
                    else -> null
                }
                else -> null
            }
        }
        out
    }

    private fun readFavorite(kind: FavKind?, slot: Int, id: String, folderNames: Map<Int, String>, favCats: Set<String>): Any? {
        kind ?: return null
        if (kind == FavKind.CATEGORY) return if (id in favCats) JSONObject().put("on", true) else null
        val t = table(kind, slot) ?: return null
        val cols = listOf("isFavorite") + (if (t.folder) listOf("favoriteFolderId") else emptyList()) + (if (t.order) listOf("favOrder") else emptyList())
        return db.openHelper.readableDatabase.query("SELECT ${cols.joinToString()} FROM ${t.name} WHERE ${t.where}", t.args(id)).use { c ->
            if (!c.moveToFirst() || c.getInt(0) == 0) return@use null
            var i = 1
            val folder = if (t.folder) (if (c.isNull(i)) null else folderNames[c.getInt(i)]).also { i++ } else null
            val order = if (t.order) c.getInt(i) else null
            Cells.favState(folder, order)
        }
    }

    private fun readProgress(parts: List<String>, marks: Map<com.iptvapp.data.watch.WatchTarget, String>): Any? {
        val sql = db.openHelper.readableDatabase
        val mark = targetOf(parts)?.let { marks[it] }
        fun marked(o: JSONObject?): JSONObject? = when {
            mark == null -> o
            // Cleared here: nothing to resume, but a choice a copy must not undo.
            else -> (o ?: JSONObject().put("w", 0L).put("d", 0L).put("at", 0L)).put("x", mark)
        }
        return when (parts[1]) {
            "vod", "ser" -> {
                val (table, col) = if (parts[1] == "vod") "vod_streams" to "streamId" else "series" to "seriesId"
                sql.query("SELECT watchedMs, durationMs, lastWatchedAt FROM $table WHERE $col = ?", arrayOf<Any>(parts[2].toInt())).use { c ->
                    marked(if (!c.moveToFirst() || c.getLong(0) <= 0) null else JSONObject().put("w", c.getLong(0)).put("d", c.getLong(1)).put("at", c.getLong(2)))
                }
            }
            "ep" -> sql.query(
                "SELECT watchedMs, durationMs, watchedAt FROM episode_watched WHERE seriesId = ? AND season = ? AND episode = ?",
                arrayOf<Any>(parts[2].toInt(), parts[3].toInt(), parts[4].toInt()),
            ).use { c -> marked(if (!c.moveToFirst()) null else JSONObject().put("w", c.getLong(0)).put("d", c.getLong(1)).put("at", c.getLong(2))) }
            else -> null
        }
    }

    override suspend fun write(values: Map<String, Any?>): Set<String> = withContext(Dispatchers.IO) {
        val failed = HashSet<String>()
        val byGroup = values.entries.groupBy { it.key.substringBefore(':') }
        // Settings: one write.
        byGroup["p"]?.let { list ->
            try {
                prefs.editRaw { p ->
                    for ((cell, v) in list) {
                        val s = SetupSettings.byKey[cell.removePrefix("p:")] ?: run { failed += cell; continue }
                        writePref(p, s, v)
                    }
                    // A setup from MKTV before v8.59 carries only the old on/off: let it decide, rather
                    // than this device's own Auto / On / Off quietly winning over what was sent.
                    val sent = list.map { it.key.removePrefix("p:") }.toSet()
                    if ("extra_buffering_enabled" in sent && "extra_buffering_mode" !in sent) {
                        p.remove(stringPreferencesKey("extra_buffering_mode"))
                    }
                }
            } catch (e: Exception) {
                failed += list.map { it.key }
            }
        }
        // Favorites, folders, numbers and progress: one transaction, while no refresh or profile
        // switch can write them.
        val dbCells = values.filterKeys { it.startsWith("f:") || it.startsWith("d:") || it.startsWith("n:") || it.startsWith("g:") }
        if (dbCells.isNotEmpty()) {
            try {
                repository.withPersonalDataExclusive {
                    com.iptvapp.data.watch.WatchStore.lock.withLock { writeDb(dbCells, failed) }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                failed += dbCells.keys
            }
        }
        if (Cells.MY_CHANNELS in values) {
            try {
                // Null: back to none (an undo onto a device that had none).
                val list = (values[Cells.MY_CHANNELS] as? String)?.let { JSONArray(it) }
                    ?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(CustomChannel::fromJson) } }.orEmpty()
                movieChannels.updateCustom { _ -> list } ?: run { failed += Cells.MY_CHANNELS }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                failed += Cells.MY_CHANNELS
            }
        }
        if (Cells.MOVIE_PREFS in values) {
            try {
                val o = (values[Cells.MOVIE_PREFS] as? String)?.let { JSONObject(it) } ?: JSONObject()
                // From tomorrow's schedule: what's on today keeps playing.
                movieChannels.setSmartPrefs(SmartPrefs.fromJson(o.optJSONObject("prefs")), now = false)
                val want = o.optJSONArray("decades")?.let { a -> (0 until a.length()).map { a.optInt(it) }.toSet() }.orEmpty()
                val have = movieChannels.decadeChannelsOn()
                (have - want).forEach { movieChannels.setDecadeChannel(it, false) }
                (want - have).forEach { movieChannels.setDecadeChannel(it, true) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                failed += Cells.MOVIE_PREFS
            }
        }
        failed
    }

    private fun writePref(p: androidx.datastore.preferences.core.MutablePreferences, s: SetupSettings.Setting, v: Any?) {
        // Each key keeps the type PreferencesManager stores it as.
        when (s.type) {
            SetupSettings.Type.BOOL -> booleanPreferencesKey(s.key).let { k -> if (v == null) p.remove(k) else p[k] = v as Boolean }
            SetupSettings.Type.INT -> intPreferencesKey(s.key).let { k -> if (v == null) p.remove(k) else p[k] = (v as Number).toInt() }
            SetupSettings.Type.FLOAT -> floatPreferencesKey(s.key).let { k -> if (v == null) p.remove(k) else p[k] = (v as Number).toFloat() }
            else -> stringPreferencesKey(s.key).let { k -> if (v == null) p.remove(k) else p[k] = v as String }
        }
    }

    private suspend fun writeDb(values: Map<String, Any?>, failed: MutableSet<String>) {
        val catChanges = HashMap<String, Boolean>()
        val profile = repository.watch.owner.profileId()
        val accounts = repository.watch.owner.accounts()
        db.withTransaction {
            val sql = db.openHelper.writableDatabase
            // Folders that are coming first (favorites name them), the ones going last.
            values.filter { it.key.startsWith("d:") && it.value != null }.keys.forEach { cell ->
                val name = cell.removePrefix("d:")
                sql.query("SELECT 1 FROM favorite_folders WHERE name = ?", arrayOf<Any>(name)).use { c -> c.moveToFirst() }.let { has ->
                    if (!has) sql.execSQL("INSERT INTO favorite_folders (name, sortOrder) VALUES (?, (SELECT IFNULL(MAX(sortOrder), -1) + 1 FROM favorite_folders))", arrayOf<Any>(name))
                }
            }
            val folderIds = HashMap<String, Int>()
            sql.query("SELECT id, name FROM favorite_folders").use { c -> while (c.moveToNext()) folderIds[c.getString(1)] = c.getInt(0) }
            for ((cell, v) in values) {
                val parts = cell.split(':')
                when (parts[0]) {
                    "f" -> {
                        val kind = FavKind.of(parts[1]) ?: run { failed += cell; continue }
                        val id = parts.drop(3).joinToString(":")
                        if (kind == FavKind.CATEGORY) { catChanges[id] = v != null; continue }
                        val t = table(kind, parts[2].toInt()) ?: run { failed += cell; continue }
                        val o = v as? JSONObject
                        val sets = ArrayList<String>()
                        val args = ArrayList<Any?>()
                        sets += "isFavorite = ?"; args += if (o != null) 1 else 0
                        if (t.folder) { sets += "favoriteFolderId = ?"; args += o?.optString("dir")?.takeIf { o.has("dir") }?.let { folderIds[it] } }
                        if (t.order) { sets += "favOrder = ?"; args += if (o != null && o.has("o")) o.optInt("o") else 0 }
                        sql.execSQL("UPDATE ${t.name} SET ${sets.joinToString()} WHERE ${t.where}", (args + t.args(id).toList()).toTypedArray())
                    }
                    "n" -> {
                        val id = parts[1].toInt()
                        val n = (v as? Number)?.toInt()
                        // A number belongs to one channel (as Edit Channel Number keeps it).
                        if (n != null) sql.execSQL("UPDATE channels SET customNum = NULL WHERE customNum = ? AND streamId != ?", arrayOf<Any>(n, id))
                        sql.execSQL("UPDATE channels SET customNum = ? WHERE streamId = ?", arrayOf<Any?>(n, id))
                    }
                    "g" -> {
                        val o = v as? JSONObject
                        // Its record goes with it (none for plain progress), so an undo is exact.
                        targetOf(parts)?.let { t ->
                            val k = com.iptvapp.data.watch.WatchStore.keyOf(t, accounts)
                            val s = com.iptvapp.data.watch.WatchCodec.decode(o?.optString("x"))
                            if (s != null) db.watchStateDao().upsert(com.iptvapp.data.watch.WatchStateEntity.of(profile, k, s))
                            else db.watchStateDao().delete(profile, k.provider, k.kind.code, k.id, k.season, k.episode)
                        }
                        when (parts[1]) {
                            "vod", "ser" -> {
                                val (table, col) = if (parts[1] == "vod") "vod_streams" to "streamId" else "series" to "seriesId"
                                sql.execSQL(
                                    "UPDATE $table SET watchedMs = ?, durationMs = ?, lastWatchedAt = ? WHERE $col = ?",
                                    arrayOf<Any>(o?.optLong("w") ?: 0L, o?.optLong("d") ?: 0L, o?.optLong("at") ?: 0L, parts[2].toInt()),
                                )
                            }
                            "ep" -> if (o == null || o.optLong("w") == 0L && o.optLong("d") == 0L && o.optLong("at") == 0L && o.has("x")) {
                                sql.execSQL("DELETE FROM episode_watched WHERE seriesId = ? AND season = ? AND episode = ?", arrayOf<Any>(parts[2].toInt(), parts[3].toInt(), parts[4].toInt()))
                            } else {
                                sql.execSQL(
                                    "INSERT OR REPLACE INTO episode_watched (seriesId, season, episode, watchedAt, watchedMs, durationMs) VALUES (?, ?, ?, ?, ?, ?)",
                                    arrayOf<Any>(parts[2].toInt(), parts[3].toInt(), parts[4].toInt(), o.optLong("at"), o.optLong("w"), o.optLong("d")),
                                )
                            }
                        }
                    }
                }
            }
            // A folder going away (an undo) only when nothing is filed in it any more.
            values.filter { it.key.startsWith("d:") && it.value == null }.keys.forEach { cell ->
                val id = folderIds[cell.removePrefix("d:")] ?: return@forEach
                val used = listOf("channels", "merged_channels", "merged_vod", "merged_series").any { t ->
                    sql.query("SELECT 1 FROM $t WHERE favoriteFolderId = ? LIMIT 1", arrayOf<Any>(id)).use { it.moveToFirst() }
                }
                if (used) failed += cell else sql.execSQL("DELETE FROM favorite_folders WHERE id = ?", arrayOf<Any>(id))
            }
        }
        if (catChanges.isNotEmpty()) {
            prefs.editRaw { p ->
                val k = stringSetPreferencesKey("favorite_live_category_ids")
                val now = (p[k] ?: emptySet()).toMutableSet()
                catChanges.forEach { (id, on) -> if (on) now += id else now -= id }
                p[k] = now
            }
        }
    }

    private class Table(val name: String, val where: String, val folder: Boolean, val order: Boolean, val slot: Int?) {
        fun args(id: String): Array<Any> = if (slot == null) arrayOf(id.toInt()) else arrayOf(slot, id.toInt())
    }

    private fun table(kind: FavKind, slot: Int): Table? = when (kind) {
        FavKind.CHANNEL -> when {
            slot == -1 -> Table("channels", "streamId = ?", folder = true, order = true, slot = null)
            slot == MAIN_IN_PROVIDERS -> Table("merged_channels", "serverIndex = ? AND streamId = ?", folder = true, order = true, slot = -1)
            slot >= 0 -> Table("merged_channels", "serverIndex = ? AND streamId = ?", folder = true, order = true, slot = slot)
            else -> null
        }
        FavKind.MOVIE -> if (slot == -1) Table("vod_streams", "streamId = ?", folder = false, order = false, slot = null)
            else if (slot >= 0) Table("merged_vod", "serverIndex = ? AND streamId = ?", folder = true, order = false, slot = slot) else null
        FavKind.SERIES -> if (slot == -1) Table("series", "seriesId = ?", folder = false, order = false, slot = null)
            else if (slot >= 0) Table("merged_series", "serverIndex = ? AND seriesId = ?", folder = true, order = false, slot = slot) else null
        FavKind.CATEGORY -> null
    }

    /** After an import or undo: background work follows the new settings, once. */
    suspend fun afterChange(sections: Set<SetupSection>) {
        if (SetupSection.GUIDE in sections || SetupSection.PLAYBACK in sections) {
            runCatching { com.iptvapp.worker.BackgroundWork.syncAll(context.applicationContext, prefs) }
        }
    }

    companion object {
        /** Slot for the main provider's channels that are only in the Providers browser's list. */
        const val MAIN_IN_PROVIDERS = -2

        /** A stored value as a setup holds it (a Float as its decimal value, so it reads back equal). */
        fun normalize(v: Any?): Any? = when (v) {
            null -> null
            is Float -> v.toString().toDouble()
            is Set<*> -> null
            else -> v
        }
    }
}
