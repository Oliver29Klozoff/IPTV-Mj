package com.iptvapp.data.watch

import com.iptvapp.data.profile.Profile
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Watch progress as it travels: in the cloud library, over Wi-Fi and in backups.
 *
 * Every entry keeps the fields older versions read, and adds "x" ([WatchCodec]). Older versions
 * ignore "x"; the cloud rules check these lists' size, not what is in an entry, so they stay as
 * they are. An entry without "x" (an older version wrote it) counts as unstamped.
 */
class WatchWire(private val store: WatchStore) {

    // ── Cloud library (users/{uid}) ──────────────────────────────────────────────

    data class Cloud(
        val vodProgress: Map<String, Map<String, Any>>,
        val seriesProgress: Map<String, Map<String, Any>>,
        val episodesWatched: List<Map<String, Any>>,
    )

    /** The Primary profile's progress for the library of [uid]. */
    suspend fun toCloud(uid: String, legacySeries: Map<Int, Pair<Long, Long>> = emptyMap()): Cloud {
        val accounts = store.owner.accounts()
        val slotOf = accounts.entries.groupBy({ WatchStore.providerId(it.value) }, { it.key }).mapValues { it.value.min() }
        val vod = LinkedHashMap<String, Map<String, Any>>()
        val series = LinkedHashMap<String, Map<String, Any>>()
        legacySeries.forEach { (id, p) -> series[id.toString()] = mapOf("watchedMs" to p.first, "durationMs" to p.second) }
        val episodes = ArrayList<Map<String, Any>>()
        val main = accounts[-1].orEmpty()
        vod[META] = mapOf("p" to accountTag(uid, main), "u" to userTag(uid, main))
        var movieBytes = 0
        var episodeBytes = 0
        for (k in store.known(Profile.PRIMARY_ID)) {
            val s = k.state
            val x = WatchCodec.encode(s)
            if (x == null && s.blank) continue
            val slot = slotOf[k.key.provider] ?: continue
            val extra = HashMap<String, Any>()
            if (x != null) extra["x"] = x
            if (k.name.isNotBlank()) extra["n"] = nameTag(k.name)
            val progress = mapOf<String, Any>("watchedMs" to s.place, "durationMs" to s.length) + extra
            // Newest first, so a library too big for one document loses only what was longest ago.
            when (k.key.kind) {
                WatchKind.MOVIE -> {
                    movieBytes += ENTRY_BYTES + (x?.length ?: 0)
                    if (movieBytes > MOVIE_BYTES) continue
                    vod[if (slot == -1) k.key.id.toString() else "$EXTRA${accountTag(uid, accounts.getValue(slot))}:${k.key.id}"] = progress
                }
                WatchKind.EPISODE -> {
                    episodeBytes += ENTRY_BYTES + 60 + (x?.length ?: 0)
                    if (slot != -1 || episodeBytes > EPISODE_BYTES) continue
                    episodes += mapOf<String, Any>("seriesId" to k.key.id, "season" to k.key.season, "episode" to k.key.episode, "watchedAt" to s.markedWatchedAt) + progress
                }
                WatchKind.SERIES -> if (slot == -1 && x != null) {
                    val id = k.key.id.toString()
                    series[id] = series[id].orEmpty() + extra
                }
            }
        }
        return Cloud(vod, series, episodes)
    }

    /** [unsure]: entries for a provider this device can't be certain is one of its own; left alone. */
    data class CloudMerged(val changed: Int, val waiting: Int, val unsure: Int)

    /** Combines the library of [uid] into the Primary profile's progress. */
    suspend fun fromCloud(uid: String, vodProgress: Map<*, *>?, seriesProgress: Map<*, *>?, episodesWatched: List<*>?): CloudMerged {
        val accounts = store.owner.accounts()
        val main = accounts[-1].orEmpty()
        val mainId = WatchStore.providerId(main)
        val meta = vodProgress?.get(META) as? Map<*, *>
        val tags = accounts.values.associateBy { accountTag(uid, it) }
        val sender: String?
        var checkNames = false
        if (meta == null) {
            // Written by a version before v8.61, which never said which provider. As it always was.
            sender = mainId
        } else {
            val same = tags[(meta["p"] as? String).orEmpty()]
            // The same user name at another address: providers move, so this is probably the same
            // account. Sure only for a title whose id and name both match.
            checkNames = same == null && userTag(uid, main).let { it.isNotEmpty() && it == meta["u"] }
            sender = if (same != null) WatchStore.providerId(same) else mainId.takeIf { checkNames }
        }
        var unsure = 0
        val movies = ArrayList<Triple<WatchKey, WatchState, String>>()
        val shows = ArrayList<Triple<WatchKey, WatchState, String>>()
        vodProgress?.forEach { (rawKey, value) ->
            val k = rawKey as? String ?: return@forEach
            val e = value as? Map<*, *> ?: return@forEach
            if (k == META) return@forEach
            val provider: String?
            val id: Int?
            if (k.startsWith(EXTRA)) {
                provider = tags[k.substring(1).substringBefore(':')]?.let(WatchStore::providerId)
                id = k.substringAfter(':', "").toIntOrNull()
            } else {
                provider = sender
                id = k.toIntOrNull()
            }
            if (id == null || id < 0) return@forEach
            if (provider == null) { unsure++; return@forEach }
            val state = incoming(e) ?: return@forEach
            movies += Triple(WatchKey(provider, WatchKind.MOVIE, id), state, if (k.startsWith(EXTRA)) SURE else (e["n"] as? String).orEmpty())
        }
        episodesWatched?.forEach { value ->
            val e = value as? Map<*, *> ?: return@forEach
            val id = num(e["seriesId"])?.toInt() ?: return@forEach
            val season = num(e["season"])?.toInt() ?: return@forEach
            val episode = num(e["episode"])?.toInt() ?: return@forEach
            // Only the main provider's episodes keep progress here.
            if (sender != mainId) { unsure++; return@forEach }
            val state = incoming(e) ?: return@forEach
            shows += Triple(WatchKey(mainId, WatchKind.EPISODE, id, season, episode), state.copy(hiddenStamp = 0L), (e["n"] as? String).orEmpty())
        }
        seriesProgress?.forEach { (rawKey, value) ->
            val id = (rawKey as? String)?.toIntOrNull() ?: return@forEach
            val e = value as? Map<*, *> ?: return@forEach
            val x = WatchCodec.decode(e["x"] as? String) ?: return@forEach
            if (sender != mainId || x.hiddenStamp == 0L) return@forEach
            shows += Triple(WatchKey(mainId, WatchKind.SERIES, id), WatchState(hiddenStamp = x.hiddenStamp), (e["n"] as? String).orEmpty())
        }
        var all = movies + shows
        if (checkNames) {
            val movieNames = store.names(WatchKind.MOVIE, movies.map { it.first.id })
            val showNames = store.names(WatchKind.SERIES, shows.map { it.first.id })
            val sure = all.filter { (k, _, tag) ->
                tag == SURE || tag.isNotEmpty() && (if (k.kind == WatchKind.MOVIE) movieNames else showNames)[k.id]?.let(::nameTag) == tag
            }
            unsure += all.size - sure.size
            all = sure
        }
        val m = store.mergeAll(Profile.PRIMARY_ID, all.map { it.first to it.second })
        return CloudMerged(m.changed, m.waiting, unsure)
    }

    private fun incoming(e: Map<*, *>): WatchState? {
        val w = num(e["watchedMs"]) ?: 0L
        val d = num(e["durationMs"]) ?: 0L
        val at = num(e["watchedAt"]) ?: 0L
        return WatchCodec.incoming(e["x"] as? String, w, d, at).takeIf { it != WatchState() }
    }

    private fun num(v: Any?): Long? = (v as? Number)?.toLong()

    // ── Wi-Fi sync ───────────────────────────────────────────────────────────────

    /**
     * Adds progress to a Wi-Fi payload: only the Primary profile's, the one linked devices share.
     * [tagOf] names a provider slot for the paired device; [room] is what the payload may still grow.
     */
    suspend fun toLocal(json: JSONObject, tagOf: Map<String, String>, room: Int) {
        if (store.owner.profileId() != Profile.PRIMARY_ID) return
        val slotOf = store.owner.accounts().entries.groupBy({ WatchStore.providerId(it.value) }, { it.key }).mapValues { it.value.min() }
        val known = store.known(Profile.PRIMARY_ID)
        val old = JSONArray()
        val out = JSONArray()
        var left = room
        for (k in known) {
            val x = WatchCodec.encode(k.state)
            if (x == null && k.state.blank) continue
            val slot = slotOf[k.key.provider] ?: continue
            // What versions before v8.61 read: the main provider's movies.
            if (k.key.kind == WatchKind.MOVIE && slot == -1 && k.state.place > 0L) {
                val e = JSONObject().put("streamId", k.key.id).put("watchedMs", k.state.place).put("durationMs", k.state.length)
                left -= e.toString().length + 1
                if (left >= 0) old.put(e)
            }
            val tag = tagOf[slot.toString()] ?: continue
            val e = JSONObject().put("p", tag).put("k", k.key.kind.code).put("i", k.key.id)
            if (k.key.kind == WatchKind.EPISODE) e.put("s", k.key.season).put("e", k.key.episode).put("at", k.state.markedWatchedAt)
            e.put("w", k.state.place).put("d", k.state.length)
            if (x != null) e.put("x", x)
            left -= e.toString().length + 1
            if (left >= 0) out.put(e)
        }
        json.put("vodProgress", old)
        json.put("watch", out)
    }

    /** Applies a Wi-Fi payload's progress. [slotOf] finds the sender's provider here by its tag. */
    suspend fun fromLocal(json: JSONObject, samePrimary: Boolean, slotOf: (String) -> Int?): WatchStore.Merged {
        // Another profile is watching here: its history is its own (and a Kids profile never gets a grown-up's).
        if (store.owner.profileId() != Profile.PRIMARY_ID) return WatchStore.Merged(0, 0)
        val accounts = store.owner.accounts()
        val items = ArrayList<Pair<WatchKey, WatchState>>()
        val watch = json.optJSONArray("watch")
        if (watch != null) {
            for (i in 0 until minOf(watch.length(), MAX_LOCAL)) {
                val e = watch.optJSONObject(i) ?: continue
                val kind = WatchKind.of(e.optString("k")) ?: continue
                val slot = slotOf(e.optString("p")) ?: continue
                val id = e.optInt("i", -1).takeIf { it >= 0 } ?: continue
                if (kind != WatchKind.MOVIE && slot != -1) continue
                val key = WatchKey(WatchStore.providerId(accounts[slot] ?: continue), kind, id,
                    if (kind == WatchKind.EPISODE) e.optInt("s") else 0, if (kind == WatchKind.EPISODE) e.optInt("e") else 0)
                val s = WatchCodec.incoming(e.optString("x"), e.optLong("w"), e.optLong("d"), e.optLong("at"))
                items += key to when (kind) {
                    WatchKind.MOVIE -> s
                    WatchKind.EPISODE -> s.copy(hiddenStamp = 0L)
                    WatchKind.SERIES -> WatchState(hiddenStamp = s.hiddenStamp)
                }
            }
        } else if (samePrimary) {
            val old = json.optJSONArray("vodProgress")
            for (i in 0 until minOf(old?.length() ?: 0, MAX_LOCAL)) {
                val e = old!!.optJSONObject(i) ?: continue
                val id = e.optInt("streamId", -1).takeIf { it > 0 } ?: continue
                items += WatchStore.keyOf(WatchTarget.Movie(-1, id), accounts) to WatchState.unstamped(e.optLong("watchedMs"), e.optLong("durationMs"))
            }
        }
        return store.mergeAll(Profile.PRIMARY_ID, items.filter { it.second != WatchState() })
    }

    // ── Backups (this device's main provider, the profile in now) ─────────────────

    suspend fun toBackup(json: JSONObject) {
        val main = WatchStore.providerId(store.owner.accounts()[-1].orEmpty())
        val movies = JSONObject()
        val episodes = JSONArray()
        val removed = JSONObject()
        for (k in store.known(store.owner.profileId()).filter { it.key.provider == main }) {
            val s = k.state
            val x = WatchCodec.encode(s)
            if (x == null && s.blank) continue
            when (k.key.kind) {
                WatchKind.MOVIE -> movies.put(k.key.id.toString(), JSONObject().put("watchedMs", s.place).put("durationMs", s.length).also { if (x != null) it.put("x", x) })
                WatchKind.EPISODE -> episodes.put(JSONObject().put("seriesId", k.key.id).put("season", k.key.season).put("episode", k.key.episode)
                    .put("watchedAt", s.markedWatchedAt).put("watchedMs", s.place).put("durationMs", s.length).also { if (x != null) it.put("x", x) })
                WatchKind.SERIES -> if (x != null) removed.put(k.key.id.toString(), x)
            }
        }
        json.put("vodProgress", movies).put("episodesWatched", episodes)
        if (removed.length() > 0) json.put("watchRemoved", removed)
    }

    /**
     * A restore puts each title in the backup back as it was then. A choice made since on a linked
     * device is newer than the backup, so the next sync brings it back.
     */
    suspend fun fromBackup(json: JSONObject) {
        val out = ArrayList<WatchStore.Restored>()
        json.optJSONObject("watchRemoved")?.let { o ->
            o.keys().forEach { k ->
                val id = k.toIntOrNull() ?: return@forEach
                WatchCodec.decode(o.optString(k))?.let { out += WatchStore.Restored(WatchTarget.Series(id), WatchState(hiddenStamp = it.hiddenStamp), 0L, 0L) }
            }
        }
        json.optJSONObject("vodProgress")?.let { o ->
            o.keys().forEach { k ->
                val id = k.toIntOrNull() ?: return@forEach
                val p = o.optJSONObject(k) ?: return@forEach
                out += WatchStore.Restored(WatchTarget.Movie(-1, id), WatchCodec.decode(p.optString("x")), p.optLong("watchedMs"), p.optLong("durationMs"))
            }
        }
        json.optJSONArray("episodesWatched")?.let { a ->
            for (i in 0 until a.length()) {
                val e = a.optJSONObject(i) ?: continue
                val series = e.optInt("seriesId", -1)
                val season = e.optInt("season", -1)
                val episode = e.optInt("episode", -1)
                if (series < 0 || season < 0 || episode < 0) continue
                out += WatchStore.Restored(WatchTarget.Episode(series, season, episode), WatchCodec.decode(e.optString("x")),
                    e.optLong("watchedMs"), e.optLong("durationMs"), e.optLong("watchedAt"))
            }
        }
        store.restore(out)
    }

    companion object {
        private const val META = "_"
        private const val EXTRA = "x"
        private const val SURE = "\u0000"
        const val MAX_LOCAL = 5_000

        // A cloud document holds 1 MB, favorites included.
        private const val ENTRY_BYTES = 75
        private const val MOVIE_BYTES = 300_000
        private const val EPISODE_BYTES = 400_000

        /**
         * An account as named in the library of [uid]: a keyed hash, comparable only by a device that
         * has the same account. It differs per library, and carries no address, user name or password.
         */
        internal fun accountTag(uid: String, account: String) = mac(uid, "account\n$account").take(16)
        internal fun userTag(uid: String, account: String) =
            account.substringAfter('\n', "").let { if (it.isBlank()) "" else mac(uid, "user\n$it").take(16) }

        /** Enough of a title to notice that one id means two different titles. */
        internal fun nameTag(name: String) =
            WatchStore.providerId(name.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { name.trim() }).take(8)

        private fun mac(key: String, text: String): String {
            val m = Mac.getInstance("HmacSHA256")
            m.init(SecretKeySpec("mktv-watch\n$key".toByteArray(Charsets.UTF_8), "HmacSHA256"))
            return m.doFinal(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
    }
}
