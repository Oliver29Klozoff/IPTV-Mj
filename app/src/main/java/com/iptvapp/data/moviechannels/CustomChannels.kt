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
     * Movies and series picked one by one, in the user's order ("v<streamId>", "s<seriesId>"; see
     * [Companion.Entry]). A series plays its episodes in order.
     */
    val picks: List<String> = emptyList(),
    /** Whole movie categories. */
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
    /** The schedule day it was made ([MovieChannelSchedule.dayNumber]): where "in order" starts. */
    val createdDay: Long = 0L,
) {
    enum class Order {
        /** A new mix every day (series still play their episodes in order). */
        SHUFFLE,
        /** The order picked, carrying on from day to day. */
        IN_ORDER,
    }

    val pickedEntries: List<Entry> get() = picks.mapNotNull { Entry.parse(it) }
    val movieIds: List<Int> get() = pickedEntries.filterIsInstance<Entry.Movie>().map { it.streamId }
    val seriesIds: List<Int> get() = pickedEntries.filterIsInstance<Entry.Show>().map { it.seriesId }

    /** Has nothing chosen to play: such a channel can't be made. */
    val hasNoSources: Boolean
        get() = picks.isEmpty() && categoryIds.isEmpty() && !favorites && titleMatch.isBlank()

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name)
        .put("picks", JSONArray(picks)).put("categories", JSONArray(categoryIds))
        .put("favorites", favorites).put("match", titleMatch)
        .put("order", order.name)
        .put("color", color).put("icon", icon).put("enabled", enabled)
        .put("revision", revision).put("createdDay", createdDay)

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

        /** What one entry of a channel is: a movie, or a series (played as a run of its episodes). */
        sealed class Entry {
            abstract val sortKey: String
            data class Movie(val streamId: Int) : Entry() { override val sortKey get() = "v$streamId" }
            data class Show(val seriesId: Int) : Entry() { override val sortKey get() = "s$seriesId" }

            companion object {
                fun parse(key: String?): Entry? {
                    val k = key?.trim() ?: return null
                    val id = k.drop(1).toIntOrNull() ?: return null
                    return when (k.firstOrNull()) { 'v' -> Movie(id); 's' -> Show(id); else -> null }
                }
            }
        }

        /**
         * [entries] in the order [channel] plays them on [day]: shuffled for the day (the same on
         * every device), or the user's order starting where the channel has got to.
         */
        fun arrange(entries: List<Entry>, channel: CustomChannel, day: Long): List<Entry> = when (channel.order) {
            Order.SHUFFLE -> MovieChannelSchedule.order(entries, { it.sortKey }, channel.id, day)
            Order.IN_ORDER -> MovieChannels.rotated(entries, inOrderStart(day, channel.createdDay, entries.size, IN_ORDER_PER_DAY))
        }

        /** About how many titles an "in order" channel gets through in a day (two-hour films). */
        const val IN_ORDER_PER_DAY = 12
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

    companion object {
        const val PREFS = "custom_movie_channels"

        fun hash(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
            .take(12).joinToString("") { "%02x".format(it) }

        /** Puts [def] in the list: replaces the one with its id (a newer revision), or adds it at the end. */
        fun upsert(list: List<CustomChannel>, def: CustomChannel): List<CustomChannel> {
            val i = list.indexOfFirst { it.id == def.id }
            if (i < 0) return list + def.copy(revision = def.revision.coerceAtLeast(1))
            val held = list[i]
            val next = def.copy(revision = maxOf(held.revision, def.revision) + 1, createdDay = held.createdDay)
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
