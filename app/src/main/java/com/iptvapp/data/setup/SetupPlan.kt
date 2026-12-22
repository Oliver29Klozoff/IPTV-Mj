package com.iptvapp.data.setup

import com.iptvapp.screensaver.PhotoSource
import com.iptvapp.screensaver.ScreensaverSettings
import org.json.JSONArray
import org.json.JSONObject

/**
 * The things an import can change ("cells") and their values; null is "not set". Settings are
 * `p:<key>`; favorites `f:<kind>:<slot>:<id>` ({on, dir = folder name, o = order}); favorite
 * folders `d:<name>`; channel numbers `n:<streamId>`; My Channels and Movie Channel preferences
 * `b:my_channels` / `b:movie_prefs` (JSON text); watch progress `g:vod:<id>`, `g:ser:<id>`,
 * `g:ep:<seriesId>:<season>:<episode>` ({w, d, at}).
 */
interface SetupCells {
    suspend fun read(cells: Collection<String>): Map<String, Any?>

    /** Writes [values] (null clears); returns the cells that couldn't be written. */
    suspend fun write(values: Map<String, Any?>): Set<String>

    /**
     * Which provider logins this device has now (an opaque summary, kept on the device). Favorites,
     * numbers, progress and My Channels are stored by the provider's own ids, so they are only put
     * back while this is unchanged. Empty: not known.
     */
    suspend fun providerFingerprint(): String = ""
}

object Cells {
    const val MY_CHANNELS = "b:my_channels"

    /** Cells stored by a provider's own ids (they mean something else on another login). */
    fun providerScoped(cell: String) = cell.startsWith("f:") || cell.startsWith("n:") || cell.startsWith("g:") || cell == MY_CHANNELS
    const val MOVIE_PREFS = "b:movie_prefs"

    fun pref(key: String) = "p:$key"
    fun fav(kind: FavKind, slot: Int, id: String) = "f:${kind.id}:$slot:$id"
    fun folder(name: String) = "d:$name"
    fun number(streamId: Int) = "n:$streamId"
    fun progress(g: ProgressItem, id: Int = g.id) = when (g.kind) {
        ProgressKind.EPISODE -> "g:ep:$id:${g.season}:${g.episode}"
        else -> "g:${g.kind.id}:$id"
    }

    fun favState(folder: String?, order: Int?): JSONObject =
        JSONObject().put("on", true).apply { folder?.let { put("dir", it) }; order?.let { put("o", it) } }

    /** One text for a value, so a value read back compares equal to the one written (Int vs Long, key order). */
    fun canon(v: Any?): String = when (v) {
        null, JSONObject.NULL -> "null"
        is Boolean -> v.toString()
        is Number -> v.toDouble().let { d -> if (d == Math.floor(d) && !d.isInfinite() && kotlin.math.abs(d) < 9e15) d.toLong().toString() else d.toString() }
        is String -> JSONObject.quote(v)
        is JSONObject -> v.keys().asSequence().sorted().joinToString(",", "{", "}") { k -> JSONObject.quote(k) + ":" + canon(v.opt(k)) }
        is JSONArray -> (0 until v.length()).joinToString(",", "[", "]") { canon(v.opt(it)) }
        else -> JSONObject.quote(v.toString())
    }

    fun same(a: Any?, b: Any?) = canon(a) == canon(b)

    /** A value as kept in a restore point (JSON). */
    fun toJson(v: Any?): Any = when (v) {
        null -> JSONObject.NULL
        is JSONObject, is JSONArray -> JSONObject().put("j", v)
        else -> v
    }

    fun fromJson(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> null
        is JSONObject -> v.opt("j")?.takeIf { it != JSONObject.NULL }
        else -> v
    }
}

/** How a section is brought in. */
enum class ImportMode(val label: String) {
    MERGE("Add to what's here"), REPLACE("Replace what's here"), SKIP("Leave out");
}

/** The device and profile an import lands on. */
data class TargetInfo(
    val deviceName: String,
    val isTv: Boolean,
    val profileName: String,
    val isPrimaryProfile: Boolean,
    val isKidsProfile: Boolean,
    val hasProvider: Boolean,
)

/** One item and the cell it lands on here, or null and why. */
data class Resolved<T>(val item: T, val cell: String?, val byName: Boolean = false, val why: String? = null)

/**
 * What this device found for a setup's provider-dependent content (AppSetupBridge does the lookups;
 * planning itself only reads). [currentFavorites] are the favorite cells here now (Replace clears
 * the ones not coming in); [currentNumbers] streamId → number.
 */
data class Resolution(
    val favorites: List<Resolved<FavItem>> = emptyList(),
    val currentFavorites: Set<String> = emptySet(),
    val currentFolders: Set<String> = emptySet(),
    val numbers: List<Resolved<NumberItem>> = emptyList(),
    val currentNumbers: Map<Int, Int> = emptyMap(),
    val myChannels: List<JSONObject> = emptyList(),
    /** My Channels whose titles weren't found here (left out), and titles not found in the rest. */
    val myChannelsLeftOut: List<String> = emptyList(),
    val myChannelsMissedTitles: Int = 0,
    val currentMyChannels: List<JSONObject> = emptyList(),
    val progress: List<Resolved<ProgressItem>> = emptyList(),
)

data class SectionPreview(
    val section: SetupSection,
    val incoming: Int,
    val existing: Int,
    /** Things that would really change (already-equal values don't count). */
    val changes: Int,
    val modes: List<ImportMode>,
    val mode: ImportMode,
    /** Not brought in, with why (settings for another kind of device, titles not on this provider, conflicts). */
    val notes: List<String>,
    /** Set when this section can't be brought in here at all. */
    val blocked: String? = null,
)

data class SetupPlan(val previews: List<SectionPreview>, val changes: Map<String, Any?>, val sectionOf: Map<String, SetupSection>) {
    val totalChanges: Int get() = changes.size
    val replaces: List<SetupSection> get() = previews.filter { it.mode == ImportMode.REPLACE && it.blocked == null && it.changes > 0 }.map { it.section }
}

/** Works out what an import would change. Reads only: nothing is written while planning. */
object SetupPlanner {
    const val MAX_MY_CHANNELS = 50

    fun modesFor(s: SetupSection): List<ImportMode> = when (s) {
        SetupSection.FAVORITES, SetupSection.NUMBERS, SetupSection.MY_CHANNELS ->
            listOf(ImportMode.MERGE, ImportMode.REPLACE, ImportMode.SKIP)
        else -> listOf(ImportMode.MERGE, ImportMode.SKIP)
    }

    /** The cells planning needs the current values of. */
    fun cellsToRead(pkg: SetupPackage, r: Resolution): Set<String> = buildSet {
        pkg.settings.keys.forEach { add(Cells.pref(it)) }
        r.favorites.mapNotNullTo(this) { it.cell }
        addAll(r.currentFavorites)
        r.progress.mapNotNullTo(this) { it.cell }
        if (SetupSection.MOVIE_PREFS in pkg.sections) add(Cells.MOVIE_PREFS)
    }

    fun plan(
        pkg: SetupPackage,
        target: TargetInfo,
        r: Resolution,
        current: Map<String, Any?>,
        chosen: Map<SetupSection, ImportMode> = emptyMap(),
    ): SetupPlan {
        val changes = LinkedHashMap<String, Any?>()
        val sectionOf = HashMap<String, SetupSection>()
        val previews = ArrayList<SectionPreview>()
        fun put(section: SetupSection, cell: String, value: Any?): Boolean {
            if (cell in current && Cells.same(current[cell], value)) return false
            changes[cell] = value
            sectionOf[cell] = section
            return true
        }
        for (section in SetupSection.entries.filter { it in pkg.sections }) {
            val modes = modesFor(section)
            val mode = chosen[section]?.takeIf { it in modes } ?: ImportMode.MERGE
            val notes = ArrayList<String>()
            val blocked = blockedWhy(section, pkg, target)
            val before = changes.size
            var existing = 0
            if (blocked == null && mode != ImportMode.SKIP) {
                when (section) {
                    SetupSection.FAVORITES -> existing = planFavorites(pkg, r, current, mode, notes, ::put)
                    SetupSection.NUMBERS -> existing = planNumbers(r, mode, notes, ::put)
                    SetupSection.MY_CHANNELS -> existing = planMyChannels(r, mode, notes, ::put)
                    SetupSection.MOVIE_PREFS -> planMoviePrefs(pkg, current, ::put)
                    SetupSection.PROGRESS -> existing = planProgress(r, current, notes, ::put)
                    else -> planSettings(section, pkg, target, current, notes, ::put)
                }
            } else {
                existing = when (section) {
                    SetupSection.FAVORITES -> r.currentFavorites.size
                    SetupSection.NUMBERS -> r.currentNumbers.size
                    SetupSection.MY_CHANNELS -> r.currentMyChannels.size
                    else -> 0
                }
            }
            if (pkg.droppedOnRead > 0 && section == pkg.sections.minByOrNull { it.ordinal }) {
                notes += "${pkg.droppedOnRead} item(s) in this setup weren't valid and were left out."
            }
            previews += SectionPreview(section, pkg.count(section), existing, changes.size - before, modes, mode, notes, blocked)
        }
        return SetupPlan(previews, changes, sectionOf)
    }

    private fun blockedWhy(s: SetupSection, pkg: SetupPackage, t: TargetInfo): String? = when {
        t.isKidsProfile -> "A Kids profile can't bring in a setup. Switch to a grown-up profile first."
        s == SetupSection.PROGRESS && pkg.kind != SetupKind.PERSONAL -> "Watch progress only moves between your own devices."
        s == SetupSection.NUMBERS && !t.isPrimaryProfile -> "Channel numbers belong to the household. Switch to the Primary profile to bring them in."
        (s == SetupSection.FAVORITES || s == SetupSection.NUMBERS || s == SetupSection.MY_CHANNELS || s == SetupSection.PROGRESS) && !t.hasProvider ->
            "Log in to your TV provider on this device first; then open this setup again."
        else -> null
    }

    private fun planSettings(
        section: SetupSection, pkg: SetupPackage, t: TargetInfo, current: Map<String, Any?>, notes: MutableList<String>,
        put: (SetupSection, String, Any?) -> Boolean,
    ) {
        for ((key, value) in pkg.settings) {
            val s = SetupSettings.byKey[key] ?: continue
            if (s.section != section) continue
            if (s.hardware && pkg.sourceTv != t.isTv) {
                notes += "${s.label}: kept this ${if (t.isTv) "TV" else "phone"}'s choice (it was set for a ${if (pkg.sourceTv) "TV" else "phone"})."
                continue
            }
            val v = if (s.type == SetupSettings.Type.SCREENSAVER) mergeScreensaver(current[Cells.pref(key)] as? String, value as String, pkg.kind) else value
            put(section, Cells.pref(key), v)
        }
    }

    /**
     * The incoming screensaver on this device: photos never move (a choice of "my photos" keeps this
     * device's own choice), favourite channels stay this device's, and a template's place is never
     * used (a personal copy brings the person's own place; with none, this device's stays).
     */
    fun mergeScreensaver(currentRaw: String?, incomingRaw: String, kind: SetupKind): String {
        val cur = ScreensaverSettings.fromJson(currentRaw)
        val inc = ScreensaverSettings.fromJson(incomingRaw)
        val merged = inc.copy(
            photoSource = if (inc.photoSource == PhotoSource.PERSONAL) cur.photoSource else inc.photoSource,
            channels = cur.channels,
            weatherPlace = if (kind == SetupKind.PERSONAL) inc.weatherPlace ?: cur.weatherPlace else cur.weatherPlace,
        )
        return merged.toJson().toString()
    }

    /** What a screensaver setting may carry out of this device ([kind] TEMPLATE: no place). */
    fun screensaverOut(raw: String?, kind: SetupKind): String? {
        raw ?: return null
        val s = ScreensaverSettings.fromJson(raw)
        return s.copy(
            channels = emptyList(),
            photoSource = if (s.photoSource == PhotoSource.PERSONAL) PhotoSource.ARTWORK else s.photoSource,
            weatherPlace = if (kind == SetupKind.PERSONAL) s.weatherPlace else null,
        ).toJson().toString()
    }

    private fun planFavorites(
        pkg: SetupPackage, r: Resolution, current: Map<String, Any?>, mode: ImportMode, notes: MutableList<String>,
        put: (SetupSection, String, Any?) -> Boolean,
    ): Int {
        val s = SetupSection.FAVORITES
        val found = r.favorites.filter { it.cell != null }
        val missed = r.favorites.filter { it.cell == null }
        if (missed.isNotEmpty()) {
            notes += "${missed.size} favorite(s) aren't on this device's provider and were left out" +
                missed.take(5).joinToString(", ", ": ", if (missed.size > 5) "…" else "") { "\"${it.item.name}\"" } + "."
        }
        val byName = found.count { it.byName }
        if (byName > 0) notes += "$byName favorite(s) were found by their exact name on this provider."
        // One incoming item per cell (the first), in the setup's order.
        val incoming = found.distinctBy { it.cell }
        val maxOrder = r.currentFavorites.mapNotNull { (current[it] as? JSONObject)?.optInt("o", 0) }.maxOrNull() ?: 0
        val folders = LinkedHashSet<String>()
        var already = 0
        incoming.forEachIndexed { i, res ->
            val cell = res.cell!!
            // Folders hold channels, and other providers' movies and series (the main provider's
            // movies and series have none).
            val slot = cell.split(':').getOrNull(2)?.toIntOrNull() ?: -1
            val folder = res.item.folder?.takeIf { res.item.kind == FavKind.CHANNEL || (res.item.kind != FavKind.CATEGORY && slot >= 0) }
            val usesOrder = res.item.kind == FavKind.CHANNEL
            val isCategory = res.item.kind == FavKind.CATEGORY
            val want: Any = when {
                isCategory -> JSONObject().put("on", true)
                mode == ImportMode.REPLACE -> Cells.favState(folder, if (usesOrder) res.item.order ?: i else null)
                else -> Cells.favState(folder, if (usesOrder) maxOrder + 1 + (res.item.order ?: i).coerceAtLeast(0) else null)
            }
            if (mode == ImportMode.MERGE && current[cell] != null) { already++; return@forEachIndexed }
            folder?.let { folders += it }
            put(s, cell, want)
        }
        if (already > 0) notes += "$already were already favorites here and were kept as they are."
        // Nothing matched here at all: Replace keeps this device's favorites (it would only empty them).
        if (mode == ImportMode.REPLACE && incoming.isEmpty() && r.currentFavorites.isNotEmpty()) {
            notes += "None of these favorites are on this device's provider, so this device's favorites were kept."
        }
        if (mode == ImportMode.REPLACE && incoming.isNotEmpty()) {
            val keep = incoming.mapNotNull { it.cell }.toSet()
            r.currentFavorites.filter { it !in keep }.forEach { put(s, it, null) }
        }
        // No favorite matched here: nothing of the setup's favorites changes this device, folders included.
        if (incoming.isNotEmpty()) {
            (pkg.folders + folders).distinct().filter { it !in r.currentFolders }.forEach { put(s, Cells.folder(it), true) }
        }
        return r.currentFavorites.size
    }

    private fun planNumbers(r: Resolution, mode: ImportMode, notes: MutableList<String>, put: (SetupSection, String, Any?) -> Boolean): Int {
        val s = SetupSection.NUMBERS
        val missed = r.numbers.count { it.cell == null }
        if (missed > 0) notes += "$missed numbered channel(s) aren't on this device's provider."
        val owner = HashMap<Int, Int>() // number → streamId here
        r.currentNumbers.forEach { (id, n) -> owner[n] = id }
        var conflicts = 0
        var kept = 0
        var doubled = 0
        val given = HashSet<Int>() // numbers this setup has given out so far
        val incoming = r.numbers.filter { it.cell != null }.distinctBy { it.cell }
        val assigned = HashSet<Int>() // channels here this import gives a number
        for (res in incoming) {
            val id = res.cell!!.removePrefix("n:").toIntOrNull() ?: continue
            val n = res.item.number
            // One number, one channel: a setup that gives a number twice keeps the first.
            if (!given.add(n)) { doubled++; continue }
            val holder = owner[n]
            if (mode == ImportMode.MERGE) {
                if (r.currentNumbers[id] != null && r.currentNumbers[id] != n) { kept++; continue }
                if (holder != null && holder != id) { conflicts++; continue }
            }
            r.currentNumbers[id]?.let { old -> if (owner[old] == id) owner.remove(old) }
            owner[n] = id
            assigned += id
            put(s, res.cell, n)
        }
        // Replace: the incoming numbering is the whole numbering, so numbers it doesn't give out go.
        // Nothing matched here at all: nothing is replaced (that would only wipe this device's numbers).
        // Every channel here that ends up without a number from this setup is in the plan (and so in
        // the preview and the restore point), including one whose number went to another channel.
        if (mode == ImportMode.REPLACE && assigned.isNotEmpty()) {
            val cleared = r.currentNumbers.keys.filter { it !in assigned }
            cleared.forEach { put(s, Cells.number(it), null) }
            if (cleared.isNotEmpty()) notes += "${cleared.size} channel(s) here lose their number (Replace)."
        }
        if (doubled > 0) notes += "$doubled number(s) were given to more than one channel in this setup; only the first was used."
        if (kept > 0) notes += "$kept channel(s) already have their own number here, kept."
        if (conflicts > 0) notes += "$conflicts number(s) are already used by other channels here and were left out (Replace gives them to the incoming channels)."
        return r.currentNumbers.size
    }

    private fun planMyChannels(r: Resolution, mode: ImportMode, notes: MutableList<String>, put: (SetupSection, String, Any?) -> Boolean): Int {
        if (r.myChannelsLeftOut.isNotEmpty()) {
            notes += "Not found on this provider, so left out: " + r.myChannelsLeftOut.joinToString { "\"$it\"" } + "."
        }
        if (r.myChannelsMissedTitles > 0) notes += "${r.myChannelsMissedTitles} title(s) in My Channels aren't on this provider."
        // Replace with nothing matched here would only delete this device's channels: keep them.
        val replacing = mode == ImportMode.REPLACE && r.myChannels.isNotEmpty()
        if (mode == ImportMode.REPLACE && !replacing && r.currentMyChannels.isNotEmpty()) {
            notes += "None of these channels could be made on this provider, so this device's My Channels were kept."
        }
        val list: List<JSONObject> = if (replacing) r.myChannels else {
            val ids = r.currentMyChannels.map { it.optString("id") }.toSet()
            val same = r.myChannels.count { it.optString("id") in ids }
            if (same > 0) notes += "$same of these are already here and were kept as they are."
            r.currentMyChannels + r.myChannels.filter { it.optString("id") !in ids }
        }
        val overflow = (list.size - MAX_MY_CHANNELS).coerceAtLeast(0)
        if (overflow > 0) notes += "My Channels holds $MAX_MY_CHANNELS, so $overflow didn't fit."
        val text = JSONArray(list.take(MAX_MY_CHANNELS)).toString()
        if (!Cells.same(JSONArray(r.currentMyChannels).toString(), text)) put(SetupSection.MY_CHANNELS, Cells.MY_CHANNELS, text)
        return r.currentMyChannels.size
    }

    private fun planMoviePrefs(pkg: SetupPackage, current: Map<String, Any?>, put: (SetupSection, String, Any?) -> Boolean) {
        val cur = (current[Cells.MOVIE_PREFS] as? String)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        val want = JSONObject()
            .put("prefs", pkg.moviePrefs ?: cur.optJSONObject("prefs") ?: JSONObject())
            .put("decades", JSONArray(pkg.decadeChannels.sorted()))
        if (!Cells.same(cur, want)) put(SetupSection.MOVIE_PREFS, Cells.MOVIE_PREFS, want.toString())
    }

    private fun planProgress(r: Resolution, current: Map<String, Any?>, notes: MutableList<String>, put: (SetupSection, String, Any?) -> Boolean): Int {
        val missed = r.progress.count { it.cell == null }
        if (missed > 0) notes += "$missed item(s) aren't on this device's provider, so their progress stays behind."
        var further = 0
        var existing = 0
        for (res in r.progress.filter { it.cell != null }.distinctBy { it.cell }) {
            val g = res.item
            val cur = current[res.cell] as? JSONObject
            if (cur != null) existing++
            // The latest viewing or choice wins, as in every sync (WatchState). Between copies that
            // don't say when, the one further on, and never over a title restarted or cleared here.
            val W = com.iptvapp.data.watch.WatchCodec
            val mine = cur?.let { W.incoming(it.optString("x"), it.optLong("w"), it.optLong("d")) } ?: com.iptvapp.data.watch.WatchState()
            val merged = com.iptvapp.data.watch.WatchMerge.merge(mine, W.incoming(g.mark, g.watchedMs, g.durationMs))
            if (cur != null && merged.place == mine.place) {
                further++; continue
            }
            val at = if (merged.place == 0L) 0L else maxOf(g.watchedAt, cur?.optLong("at") ?: 0L)
            put(SetupSection.PROGRESS, res.cell!!, JSONObject().put("w", merged.place).put("d", merged.length).put("at", at)
                .also { o -> W.encode(merged)?.let { o.put("x", it) } })
        }
        if (further > 0) notes += "$further are up to date or further along here already and were kept."
        return existing
    }
}
