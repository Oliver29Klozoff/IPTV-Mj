package com.iptvapp.data.moviechannels

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/**
 * A Movie Channel the user made (My Channels): a name, the content it plays and the order. Only
 * content ids and rules are kept, never links (they carry the login) and never a list position or
 * name as its identity: [id] ("c:<uuid>") is made once and never changes, and can't be mistaken for
 * a built-in channel's key ("g:", "v:", "s:").
 *
 * [revision] goes up with every change: it's part of the schedule's cache key, so an edit only
 * rebuilds this channel's schedules, and an answer worked out for an older revision is never
 * shown as the new one's.
 */
data class CustomChannel(
    val id: String,
    val name: String,
    /**
     * Movies and series picked one by one, in the user's order ("v<streamId>", "s<seriesId>" on the
     * main provider; "v<n>:<streamId>", "s<n>:<seriesId>" on extra provider n; see
     * [Companion.Entry]). A series plays its episodes in order.
     */
    val picks: List<String> = emptyList(),
    /** Whole movie categories: "<categoryId>" on the main provider, "m<n>:<categoryId>" on extra provider n ([CategoryKey]). */
    val categoryIds: List<String> = emptyList(),
    /** The profile's favorite movies, as they are when the day's schedule is made. */
    val favorites: Boolean = false,
    /** Movies whose title has these words ("Star Wars", "Harry Potter"); blank for none. */
    val titleMatch: String = "",
    val order: Order = Order.SHUFFLE,
    val color: Int = COLORS[0],
    val icon: String = ICONS[0],
    val enabled: Boolean = true,
    val revision: Int = 1,
    /** The schedule day its content was set ([MovieChannelSchedule.dayNumber]): where it starts playing from the top. */
    val createdDay: Long = 0L,
    /**
     * Smart Movie Channels' preferences (release years, rating) also choose among the movies its
     * categories, favorites and title words bring in. Movies picked by hand always play.
     */
    val usePrefs: Boolean = false,
    /**
     * Which extra provider each index in the picks and categories meant when they were chosen
     * (index → a hash of that provider's login, never the login itself). Moving or removing an
     * extra provider changes the indexes; this keeps a pick on its own provider, or leaves it out.
     */
    val servers: Map<Int, String> = emptyMap(),
    /**
     * A Smart Channel (v8.36): rules each device matches against its own catalog. Null for a
     * channel made by picking. Kept apart from picks and categories, so an older MKTV that can't
     * read rules sees a channel with nothing in it (plays nothing), never one that plays everything.
     */
    val rules: SmartRules? = null,
) {
    val isSmart: Boolean get() = rules != null

    enum class Order {
        /** A new mix every day (series still play their episodes in order). */
        SHUFFLE,
        /** The order picked, carrying on from day to day. */
        IN_ORDER,
    }

    val pickedEntries: List<Entry> get() = picks.mapNotNull { Entry.parse(it) }

    /** What the channel plays and how: its progress is kept for this, so a rename keeps it. */
    val contentKey: String
        get() = CustomChannelStore.hash(listOf(picks.joinToString(","), categoryIds.joinToString(","), favorites, titleMatch.trim().lowercase(), order).joinToString("|") + (if (usePrefs) "|smart" else "") + (rules?.let { "|rules:" + CustomChannelStore.hash(it.matchSignature) } ?: ""))
    /** Picked movies and series on the main provider. */
    val movieIds: List<Int> get() = pickedEntries.filterIsInstance<Entry.Movie>().filter { it.serverIndex < 0 }.map { it.streamId }
    val seriesIds: List<Int> get() = pickedEntries.filterIsInstance<Entry.Show>().filter { it.serverIndex < 0 }.map { it.seriesId }
    /** How many movies and series are picked, on every provider. */
    val movieCount: Int get() = pickedEntries.count { it is Entry.Movie }
    val seriesCount: Int get() = pickedEntries.count { it is Entry.Show }

    /** Every extra-provider index the picks and categories use. */
    val extraServerIndexes: Set<Int>
        get() = (pickedEntries.map { it.serverIndex } + categoryIds.map { CategoryKey.parse(it).serverIndex }).filter { it >= 0 }.toSet()

    /** Has nothing chosen to play: such a channel can't be made. */
    val hasNoSources: Boolean
        get() = picks.isEmpty() && categoryIds.isEmpty() && !favorites && titleMatch.isBlank() && (rules == null || rules.isEmpty)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name)
        .put("picks", JSONArray(picks)).put("categories", JSONArray(categoryIds))
        .put("favorites", favorites).put("match", titleMatch)
        .put("order", order.name)
        .put("color", color).put("icon", icon).put("enabled", enabled)
        .put("revision", revision).put("createdDay", createdDay).put("usePrefs", usePrefs)
        .apply { rules?.let { put("rules", it.toJson()) } }
        .apply { if (servers.isNotEmpty()) put("servers", JSONObject().apply { servers.forEach { (k, v) -> put(k.toString(), v) } }) }

    companion object {
        const val KEY_PREFIX = "c:"
        const val MAX_NAME = 30
        const val MAX_PICKS = 300
        const val MAX_CATEGORIES = 60
        const val MAX_SERIES = 30
        const val MAX_MATCH = 60
        const val MAX_CHANNELS = 50

        /** Teal, Amber, Coral, Violet, Green, Pink, Blue, Slate. */
        val COLORS = listOf(
            0xFF14B8A6.toInt(), 0xFFF59E0B.toInt(), 0xFFF97316.toInt(), 0xFF8B5CF6.toInt(),
            0xFF22C55E.toInt(), 0xFFEC4899.toInt(), 0xFF3B82F6.toInt(), 0xFF94A3B8.toInt(),
        )
        val ICONS = listOf("🎬", "🍿", "⭐", "❤️", "🚀", "👻", "🤠", "🎄", "🦸", "😂", "🏆", "📺")

        fun newId(): String = KEY_PREFIX + UUID.randomUUID().toString()

        /** Picks as kept: readable ones only, each once, at most [MAX_PICKS] and [MAX_SERIES] series. */
        fun cleanPicks(raw: List<String>): List<String> {
            var shows = 0
            return raw.mapNotNull { Entry.parse(it) }.distinct()
                .filter { it !is Entry.Show || ++shows <= MAX_SERIES }
                .take(MAX_PICKS).map { it.sortKey }
        }

        fun isCustomKey(key: String?): Boolean = key != null && key.startsWith(KEY_PREFIX)

        /** A name as kept: trimmed, one line, at most [MAX_NAME] characters. */
        fun cleanName(raw: String): String = raw.replace(Regex("\\s+"), " ").trim().take(MAX_NAME).trim()

        fun fromJson(o: JSONObject): CustomChannel? {
            val id = o.optString("id")
            if (!isCustomKey(id) || id.length < KEY_PREFIX.length + 8) return null
            val name = cleanName(o.optString("name")).ifEmpty { return null }
            val picks = o.optJSONArray("picks")?.let { a -> cleanPicks((0 until a.length()).map { a.optString(it) }) } ?: emptyList()
            val cats = o.optJSONArray("categories")?.let { a ->
                (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } }.distinct().take(MAX_CATEGORIES)
            } ?: emptyList()
            return CustomChannel(
                id = id,
                name = name,
                picks = picks,
                categoryIds = cats,
                favorites = o.optBoolean("favorites", false),
                titleMatch = o.optString("match").trim().take(MAX_MATCH),
                order = Order.entries.firstOrNull { it.name == o.optString("order") } ?: Order.SHUFFLE,
                color = o.optInt("color", COLORS[0]),
                icon = o.optString("icon").takeIf { it in ICONS } ?: ICONS[0],
                enabled = o.optBoolean("enabled", true),
                revision = o.optInt("revision", 1).coerceAtLeast(1),
                createdDay = o.optLong("createdDay", 0L),
                usePrefs = o.optBoolean("usePrefs", false),
                servers = o.optJSONObject("servers")?.let { m ->
                    m.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.takeIf { it >= 0 }?.let { it to m.optString(k) } }
                        .filter { it.second.isNotBlank() }.toMap()
                }.orEmpty(),
                rules = SmartRules.fromJson(o.optJSONObject("rules")),
            )
        }

        /** A saved list; anything unreadable is left out, and an id is only kept once. */
        fun listFromJson(json: String?): List<CustomChannel> = try {
            val a = JSONArray(json ?: "[]")
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::fromJson) }.distinctBy { it.id }.take(MAX_CHANNELS)
        } catch (_: Exception) {
            emptyList()
        }

        fun listToJson(list: List<CustomChannel>): String = JSONArray(list.map { it.toJson() }).toString()

        /**
         * The first channel number for My Channels: 1000, or the next thousand above the built-in
         * channels, so making a channel never renumbers a built-in one.
         */
        fun firstNumber(builtInCount: Int): Int = ((builtInCount / 1000) + 1) * 1000 + 1

        /**
         * Where an "in order" channel starts on [day]: it moves on [perDay] titles a day from the
         * day it was made, so it carries on rather than starting over each morning.
         */
        fun inOrderStart(day: Long, createdDay: Long, size: Int, perDay: Int): Int {
            if (size <= 0) return 0
            val days = (day - createdDay).coerceAtLeast(0L)
            return Math.floorMod(days * perDay.coerceAtLeast(1), size.toLong()).toInt()
        }

        /** Where a series' episodes pick up on [day]: [perDay] further on each day since [createdDay]. */
        fun episodeStart(day: Long, createdDay: Long, episodes: Int, perDay: Int): Int =
            inOrderStart(day, createdDay, episodes, perDay)

        /**
         * About how many episodes of a series a day gets through, when one pass of the channel takes
         * [passSec] and plays [run] of them: so tomorrow picks up about where today stops.
         */
        fun episodesPerDay(passSec: Long, run: Int): Int {
            if (passSec <= 0L || run <= 0) return run.coerceAtLeast(1)
            return Math.round(DAY_SEC.toDouble() / passSec * run).toInt().coerceAtLeast(1)
        }

        private const val DAY_SEC = 24 * 3600L

        /**
         * One copy of each film: HD and 4K copies (and the same film in two categories) play once,
         * the first kept. Titles that are only punctuation fall back to their id.
         */
        fun <T> distinctFilms(items: List<T>, name: (T) -> String, id: (T) -> Int): List<T> {
            val seenIds = HashSet<Int>()
            val seenNames = HashSet<String>()
            return items.filter { seenIds.add(id(it)) && seenNames.add(MovieGenres.sameFilmKey(name(it)).ifEmpty { "#${id(it)}" }) }
        }

        /**
         * What one entry of a channel is: a movie, or a series (played as a run of its episodes), on
         * the main provider ([serverIndex] -1: "v12", "s4") or extra provider n ("v0:12", "s1:4").
         */
        sealed class Entry {
            abstract val sortKey: String
            abstract val serverIndex: Int
            data class Movie(val streamId: Int, override val serverIndex: Int = -1) : Entry() {
                override val sortKey get() = if (serverIndex < 0) "v$streamId" else "v$serverIndex:$streamId"
            }
            data class Show(val seriesId: Int, override val serverIndex: Int = -1) : Entry() {
                override val sortKey get() = if (serverIndex < 0) "s$seriesId" else "s$serverIndex:$seriesId"

                /**
                 * Where its next episode is kept in [CustomProgress.cursors]: the series id on the main
                 * provider; a negative number made from the key on an extra one, so the same id on two
                 * providers never shares a place.
                 */
                val progressId: Int get() = if (serverIndex < 0) seriesId else -1 - (sortKey.hashCode() and 0x3fffffff)
            }

            companion object {
                fun parse(key: String?): Entry? {
                    val k = key?.trim() ?: return null
                    val body = k.drop(1)
                    val colon = body.indexOf(':')
                    val server = if (colon < 0) -1 else body.substring(0, colon).toIntOrNull()?.takeIf { it in 0..MAX_SERVER_INDEX } ?: return null
                    val id = (if (colon < 0) body else body.substring(colon + 1)).toIntOrNull() ?: return null
                    // Digits only: "v+12" or "v 12" isn't a key.
                    if (!body.all { it.isDigit() || it == ':' } || body.count { it == ':' } > 1) return null
                    return when (k.firstOrNull()) { 'v' -> Movie(id, server); 's' -> Show(id, server); else -> null }
                }
            }
        }

        /** The highest extra-provider index a key may name. */
        const val MAX_SERVER_INDEX = 99

        /**
         * [entries] in the order [channel] plays them on [day]: shuffled for the day (the same on
         * every device), or the user's order starting where the channel has got to.
         */
        fun arrange(entries: List<Entry>, channel: CustomChannel, day: Long): List<Entry> = when (channel.order) {
            Order.SHUFFLE -> MovieChannelSchedule.order(entries, { it.sortKey }, channel.id, day)
            // Where an in-order day starts is its CustomProgress (the day before, as it played).
            Order.IN_ORDER -> entries
        }

        /**
         * Where a channel has got to [days] days after [from], estimated with default running
         * times: only for days MKTV wasn't opened on for a long while (it works out the last week
         * exactly). [episodeSecs] are each series' episode running times.
         */
        fun estimateProgress(
            from: CustomProgress,
            days: Long,
            entries: List<Entry>,
            episodeSecs: Map<Int, List<Int?>>,
            marathon: Int,
            order: Order,
        ): CustomProgress {
            if (days <= 0 || entries.isEmpty()) return from
            val passSec = entries.sumOf { e ->
                when (e) {
                    is Entry.Movie -> MovieChannelSchedule.DEFAULT_MOVIE_SEC.toLong()
                    is Entry.Show -> episodeSecs[e.progressId].orEmpty().take(marathon)
                        .sumOf { MovieChannelSchedule.usableSec(it, MovieChannelSchedule.DEFAULT_EPISODE_SEC).toLong() }
                }
            }
            val cursors = HashMap(from.cursors)
            for ((id, secs) in episodeSecs) {
                if (secs.isEmpty()) continue
                val perDay = episodesPerDay(passSec, minOf(marathon, secs.size))
                cursors[id] = Math.floorMod((cursors[id] ?: 0) + days * perDay, secs.size.toLong()).toInt()
            }
            val entry = if (order == Order.SHUFFLE) 0
                else Math.floorMod(from.entry + days * IN_ORDER_PER_DAY, entries.size.toLong()).toInt()
            return CustomProgress(entry, cursors)
        }

        /**
         * [p] made against [old] entries, moved onto [new] ones (a day's filter added or removed
         * some): it points at the same entry, or the next one of [old] still in [new]. A series
         * part-way through a run carries on only if it is still the entry pointed at.
         */
        fun remapProgress(p: CustomProgress, old: List<Entry>, new: List<Entry>): CustomProgress {
            if (old == new || old.isEmpty() || new.isEmpty()) return p
            val at = new.withIndex().associate { it.value.sortKey to it.index }
            val start = p.entry.mod(old.size)
            for (k in old.indices) {
                val i = at[old[(start + k) % old.size].sortKey] ?: continue
                return p.copy(entry = i, runLeft = if (k == 0) p.runLeft else 0)
            }
            return p.copy(entry = 0, runLeft = 0)
        }

        /** About how many titles an "in order" channel gets through in a day (two-hour films). */
        const val IN_ORDER_PER_DAY = 12
    }
}

/**
 * A My Channels category: "<categoryId>" on the main provider, "m<n>:<categoryId>" on extra
 * provider n. A main-provider id that happens to look like "m1:x" can't be told apart, but Xtream
 * category ids are numbers (and M3U ones start "m3u_").
 */
data class CategoryKey(val serverIndex: Int, val categoryId: String) {
    val key: String get() = if (serverIndex < 0) categoryId else "m$serverIndex:$categoryId"

    companion object {
        private val EXTRA = Regex("^m(\\d{1,2}):(.+)$")

        fun parse(key: String): CategoryKey {
            val m = EXTRA.matchEntire(key) ?: return CategoryKey(-1, key)
            return CategoryKey(m.groupValues[1].toInt(), m.groupValues[2])
        }
    }
}

/**
 * Where a custom channel's day starts: the entry it's on ([entry], in the user's order) and each
 * series' next episode ([cursors], series id → episode index).
 */
data class CustomProgress(
    val entry: Int,
    val cursors: Map<Int, Int>,
    /** The day starts in the middle of a series run: this many of its episodes are left (0: a new run). */
    val runLeft: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().put("entry", entry).put("runLeft", runLeft)
        .put("cursors", JSONObject().apply { cursors.forEach { (k, v) -> put(k.toString(), v) } })

    companion object {
        val START = CustomProgress(0, emptyMap())

        fun fromJson(o: JSONObject): CustomProgress {
            val c = o.optJSONObject("cursors")
            val cursors = HashMap<Int, Int>()
            c?.keys()?.forEach { k -> k.toIntOrNull()?.let { cursors[it] = c.optInt(k) } }
            return CustomProgress(o.optInt("entry").coerceAtLeast(0), cursors, o.optInt("runLeft").coerceAtLeast(0))
        }
    }
}

/**
 * Where My Channels are kept: one list per provider login and profile, in the app's own settings
 * file (no database change). The login is only ever used as a hash here.
 */
class CustomChannelStore(private val prefs: SharedPreferences) {

    private fun key(provider: String, profileId: String) = "list/${hash(provider)}/$profileId"

    @Synchronized
    fun load(provider: String, profileId: String): List<CustomChannel> =
        CustomChannel.listFromJson(prefs.getString(key(provider, profileId), null))

    /**
     * Changes the list of [provider] and [profileId] with [change], reading the latest copy first
     * (two screens changing it can't undo each other). Returns the list saved.
     */
    @Synchronized
    fun update(provider: String, profileId: String, change: (List<CustomChannel>) -> List<CustomChannel>): List<CustomChannel> {
        val saved = change(load(provider, profileId)).distinctBy { it.id }.take(CustomChannel.MAX_CHANNELS)
        prefs.edit().putString(key(provider, profileId), CustomChannel.listToJson(saved)).commit()
        return saved
    }

    private fun progressKey(provider: String, profileId: String, id: String) = "progress/${hash(provider)}/$profileId/$id"

    /**
     * The days [def] has worked out where they start (day number → progress). Kept for what it
     * plays: changing its content or order starts it over, a new name or colour doesn't.
     */
    @Synchronized
    fun progress(provider: String, profileId: String, def: CustomChannel): Map<Long, CustomProgress> = try {
        val o = JSONObject(prefs.getString(progressKey(provider, profileId, def.id), null) ?: "{}")
        if (o.optString("content") != def.contentKey) emptyMap() else {
            val days = o.optJSONObject("days") ?: JSONObject()
            days.keys().asSequence().mapNotNull { k -> k.toLongOrNull()?.let { it to CustomProgress.fromJson(days.getJSONObject(k)) } }.toMap()
        }
    } catch (_: Exception) {
        emptyMap()
    }

    @Synchronized
    fun saveProgress(provider: String, profileId: String, def: CustomChannel, day: Long, p: CustomProgress) {
        val all = progress(provider, profileId, def).toMutableMap()
        all[day] = p
        val keep = all.keys.sortedDescending().take(KEEP_DAYS).toSet()
        val days = JSONObject()
        all.filterKeys { it in keep }.forEach { (d, v) -> days.put(d.toString(), v.toJson()) }
        prefs.edit().putString(progressKey(provider, profileId, def.id), JSONObject().put("content", def.contentKey).put("days", days).toString()).apply()
    }

    /**
     * Forgets where [def]'s days after [day] start: a change from [day] on (preferences, Not
     * Interested) moves them, so they are worked out again from the days before.
     */
    @Synchronized
    fun forgetProgressAfter(provider: String, profileId: String, def: CustomChannel, day: Long) {
        val all = progress(provider, profileId, def)
        if (all.keys.none { it > day }) return
        val days = JSONObject()
        all.filterKeys { it <= day }.forEach { (d, v) -> days.put(d.toString(), v.toJson()) }
        prefs.edit().putString(progressKey(provider, profileId, def.id), JSONObject().put("content", def.contentKey).put("days", days).toString()).commit()
    }

    /**
     * [forgetProgressAfter] for every login [profileId] has: preferences belong to the profile, so a
     * change to them moves the days after [day] on each provider's My Channels.
     */
    @Synchronized
    fun forgetProgressAfterEverywhere(profileId: String, day: Long) {
        val keys = prefs.all.keys.filter { it.startsWith("progress/") && it.split("/").getOrNull(2) == profileId }
        if (keys.isEmpty()) return
        val e = prefs.edit()
        for (k in keys) {
            val o = try { JSONObject(prefs.getString(k, null) ?: continue) } catch (_: Exception) { e.remove(k); continue }
            val days = o.optJSONObject("days") ?: continue
            val later = days.keys().asSequence().filter { (it.toLongOrNull() ?: Long.MAX_VALUE) > day }.toList()
            if (later.isEmpty()) continue
            later.forEach { days.remove(it) }
            e.putString(k, o.put("days", days).toString())
        }
        e.commit()
    }

    private fun matchesKey(provider: String, profileId: String, id: String) = "smart/${hash(provider)}/$profileId/$id"

    /**
     * A Smart Channel's match lists on this device, oldest first: each counts from its [SmartMatches.fromDay]
     * for the content it was worked out for. Only lists for [def]'s current content are returned.
     */
    @Synchronized
    fun smartMatches(provider: String, profileId: String, def: CustomChannel): List<SmartMatches> = try {
        val a = JSONObject(prefs.getString(matchesKey(provider, profileId, def.id), null) ?: "{}").optJSONArray("versions") ?: JSONArray()
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(SmartMatches::fromJson) }
            .filter { it.content == def.contentKey }.sortedBy { it.fromDay }
    } catch (_: Exception) {
        emptyList()
    }

    /**
     * Keeps [m] for [def]: it replaces a list from the same day, and lists older than the one
     * counting on [today] are let go (days before it are never built again).
     */
    @Synchronized
    fun saveSmartMatches(provider: String, profileId: String, def: CustomChannel, m: SmartMatches, today: Long) {
        val held = smartMatches(provider, profileId, def).filterNot { it.fromDay == m.fromDay }
        val counting = held.filter { it.fromDay <= today - KEEP_DAYS }.maxByOrNull { it.fromDay }
        val keep = (held.filter { it.fromDay > today - KEEP_DAYS } + listOfNotNull(counting) + m).sortedBy { it.fromDay }.takeLast(MAX_MATCH_VERSIONS)
        prefs.edit().putString(matchesKey(provider, profileId, def.id), JSONObject().put("versions", JSONArray(keep.map { it.toJson() })).toString()).commit()
    }

    /** A deleted channel's progress, under every login and profile. */
    @Synchronized
    fun forgetProgress(id: String) {
        val gone = prefs.all.keys.filter { (it.startsWith("progress/") || it.startsWith("smart/")) && it.endsWith("/$id") }
        if (gone.isNotEmpty()) prefs.edit().apply { gone.forEach { remove(it) } }.apply()
    }

    companion object {
        const val PREFS = "custom_movie_channels"
        private const val KEEP_DAYS = 10
        private const val MAX_MATCH_VERSIONS = 6

        fun hash(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
            .take(12).joinToString("") { "%02x".format(it) }

        /** The same channel apart from its revision: a synced copy like this changes nothing. */
        fun sameChannel(a: CustomChannel, b: CustomChannel): Boolean = a.copy(revision = 0) == b.copy(revision = 0)

        /**
         * A channel sent from another device ([incoming], same id = same channel) put in [existing].
         * Sent on purpose it always lands; with [preferNewer] (a whole-list sync) a local copy with a
         * higher revision stays. Changed content gets a revision above both, so its schedules are
         * built again; the same content keeps its own start day. A new channel goes at the end, unless
         * the list is full ([MAX_CHANNELS]).
         */
        fun upsertFromSync(existing: List<CustomChannel>, incoming: CustomChannel, preferNewer: Boolean = false): List<CustomChannel> {
            val i = existing.indexOfFirst { it.id == incoming.id }
            if (i < 0) {
                return if (existing.size >= CustomChannel.MAX_CHANNELS) existing
                else existing + incoming.copy(revision = incoming.revision.coerceAtLeast(1))
            }
            val held = existing[i]
            if (preferNewer && held.revision > incoming.revision) return existing
            // An older MKTV edited a Smart Channel and sent it back without the rules it can't read:
            // keep the rules rather than turn the channel into an empty one.
            val incoming = if (held.rules != null && incoming.rules == null && incoming.hasNoSources) incoming.copy(rules = held.rules) else incoming
            val since = if (held.contentKey == incoming.contentKey) held.createdDay else incoming.createdDay
            val next = incoming.copy(createdDay = since)
            if (sameChannel(held, next)) return existing
            return existing.toMutableList().also { it[i] = next.copy(revision = maxOf(held.revision, incoming.revision) + 1) }
        }

        /**
         * Another device's whole list merged into [existing]: channels only here stay, new ones are
         * added (up to [MAX_CHANNELS]), and for the same channel the newer revision wins (theirs on a tie).
         */
        fun mergeSyncLists(existing: List<CustomChannel>, incoming: List<CustomChannel>): List<CustomChannel> =
            incoming.distinctBy { it.id }.fold(existing) { list, c -> upsertFromSync(list, c, preferNewer = true) }

        /** Puts [def] in the list: replaces the one with its id (a newer revision), or adds it at the end. */
        fun upsert(list: List<CustomChannel>, def: CustomChannel): List<CustomChannel> {
            val i = list.indexOfFirst { it.id == def.id }
            if (i < 0) return list + def.copy(revision = def.revision.coerceAtLeast(1))
            val held = list[i]
            // Same content: it carries on from when it started. New content starts on the day given.
            val since = if (held.contentKey == def.contentKey) held.createdDay else def.createdDay
            val next = def.copy(revision = maxOf(held.revision, def.revision) + 1, createdDay = since)
            return list.toMutableList().also { it[i] = next }
        }

        /** Moves channel [id] [delta] places (-1 up, +1 down); the list is unchanged at either end. */
        fun move(list: List<CustomChannel>, id: String, delta: Int): List<CustomChannel> {
            val i = list.indexOfFirst { it.id == id }
            val j = i + delta
            if (i < 0 || j < 0 || j >= list.size) return list
            return list.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t }
        }
    }
}

/**
 * What a Smart Channel matched on this device: [keys] ([SmartRules.movieKey], best first, at most
 * [MAX_KEYS]) play from [fromDay], for the channel content [content]. [total] is how many matched
 * before the cap; [pending] how many might match once their details are looked up; [missing] how
 * many the provider gives too little about to tell.
 */
data class SmartMatches(
    val fromDay: Long,
    val content: String,
    val keys: List<String>,
    val total: Int,
    val pending: Int,
    val missing: Int,
    val checkedAt: Long,
) {
    /** A short token for the schedule's cache key: a new list never serves an older list's day. */
    val token: String get() = "m$fromDay:" + keys.hashCode()

    fun toJson(): JSONObject = JSONObject().put("from", fromDay).put("content", content).put("keys", keys.joinToString(","))
        .put("total", total).put("pending", pending).put("missing", missing).put("at", checkedAt)

    companion object {
        const val MAX_KEYS = 3000

        fun fromJson(o: JSONObject): SmartMatches? {
            if (!o.has("from") || !o.has("content")) return null
            return SmartMatches(
                o.optLong("from"), o.optString("content"),
                o.optString("keys").split(',').filter { it.isNotBlank() }.take(MAX_KEYS),
                o.optInt("total"), o.optInt("pending"), o.optInt("missing"), o.optLong("at"),
            )
        }

        /** The list counting on [day]: the newest from that day or before. */
        fun on(versions: List<SmartMatches>, day: Long): SmartMatches? = versions.filter { it.fromDay <= day }.maxByOrNull { it.fromDay }
    }
}
