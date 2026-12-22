package com.iptvapp.data.setup

import org.json.JSONArray
import org.json.JSONObject

/**
 * Writes and reads a setup ("mktv-setup" JSON). Reading is strict about shape and size before
 * anything is kept: too big, the wrong format, a newer format this MKTV can't read, or a template
 * that carries watch progress is refused whole; a single item that isn't valid is left out and
 * counted ([SetupPackage.droppedOnRead]). Data of a section the setup doesn't list is never read.
 */
object SetupCodec {
    const val FORMAT = "mktv-setup"
    const val SCHEMA = 1
    /** A setup file or delivery, as text. */
    const val MAX_BYTES = 1_500_000
    const val MAX_FAVORITES = 5_000
    const val MAX_FOLDERS = 200
    const val MAX_NUMBERS = 5_000
    const val MAX_MY_CHANNELS = 50
    const val MAX_NAMES = 5_000
    const val MAX_PROGRESS = 5_000
    const val MAX_NAME = 200
    const val MAX_FOLDER = 60
    const val MAX_SETUP_NAME = 40

    private val HEX32 = Regex("[0-9a-f]{32}")
    private val TAG = Regex("[0-9a-f]{64}")
    private val CATEGORY_ID = Regex("[A-Za-z0-9_:-]{1,40}")
    private val PICK_KEY = Regex("[vsm]?[0-9]{0,3}:?[A-Za-z0-9_-]{1,40}")

    fun encode(p: SetupPackage): JSONObject = JSONObject().apply {
        put("format", FORMAT)
        put("schema", SCHEMA)
        put("minReader", SCHEMA)
        put("id", p.id)
        put("kind", p.kind.id)
        put("name", p.name)
        put("createdAt", p.createdAtMs)
        put("source", JSONObject().put("name", p.sourceName).put("tv", p.sourceTv))
        put("app", p.appVersion)
        put("sections", JSONArray(p.sections.map { it.id }))
        if (p.kind == SetupKind.PERSONAL && p.tagKey.isNotEmpty()) {
            put("tagKey", p.tagKey)
            put("providers", JSONObject().apply { p.providers.forEach { (slot, tag) -> put(slot.toString(), tag) } })
        }
        put("settings", JSONObject().apply { p.settings.forEach { (k, v) -> put(k, v) } })
        if (SetupSection.FAVORITES in p.sections) {
            put("favorites", JSONArray(p.favorites.map { f ->
                JSONObject().put("k", f.kind.id).put("p", tagOut(p, f.provider)).put("i", f.id).put("n", f.name)
                    .apply { f.folder?.let { put("f", it) }; f.order?.let { put("o", it) }; if (f.combined) put("m", true) }
            }))
            put("folders", JSONArray(p.folders))
        }
        if (SetupSection.NUMBERS in p.sections) {
            put("numbers", JSONArray(p.numbers.map { JSONObject().put("p", tagOut(p, it.provider)).put("i", it.id).put("n", it.name).put("num", it.number) }))
        }
        if (SetupSection.MY_CHANNELS in p.sections) {
            put("myChannels", JSONArray(p.myChannels))
            put("pickNames", JSONObject(p.pickNames))
            put("categoryNames", JSONObject(p.categoryNames))
        }
        if (SetupSection.MOVIE_PREFS in p.sections) {
            p.moviePrefs?.let { put("moviePrefs", it) }
            put("decadeChannels", JSONArray(p.decadeChannels.sorted()))
        }
        if (SetupSection.PROGRESS in p.sections && p.kind == SetupKind.PERSONAL) {
            put("progress", JSONArray(p.progress.map { g ->
                JSONObject().put("k", g.kind.id).put("p", tagOut(p, g.provider)).put("i", g.id).put("n", g.name)
                    .put("w", g.watchedMs).put("d", g.durationMs).put("s", g.season).put("e", g.episode).put("at", g.watchedAt)
                    .also { o -> g.mark?.let { o.put("x", it) } }
            }))
        }
    }

    private fun tagOut(p: SetupPackage, tag: String) = if (p.kind == SetupKind.TEMPLATE) "" else tag

    /** Reads a setup from [text]; [SetupRejected] says why one can't be used. */
    fun decode(text: String): SetupPackage {
        if (text.length > MAX_BYTES) throw SetupRejected("This setup is too big to be an MKTV setup.")
        val o = try { JSONObject(text) } catch (_: Exception) { throw SetupRejected("This isn't an MKTV setup file.") }
        return decode(o)
    }

    fun decode(o: JSONObject): SetupPackage {
        if (o.optString("format") != FORMAT) throw SetupRejected("This isn't an MKTV setup file.")
        val minReader = (o.opt("minReader") as? Number)?.toInt() ?: throw SetupRejected("This setup file is damaged.")
        if (minReader > SCHEMA) throw SetupRejected("This setup was made by a newer MKTV. Update MKTV on this device, then try again.")
        val id = o.optString("id").takeIf { HEX32.matches(it) } ?: throw SetupRejected("This setup file is damaged.")
        val kind = SetupKind.of(o.optString("kind")) ?: throw SetupRejected("This setup file is damaged.")
        var dropped = 0
        val sections = o.optJSONArray("sections")?.let { a -> (0 until a.length()).mapNotNull { SetupSection.of(a.optString(it)) }.toSet() }
            ?: throw SetupRejected("This setup file is damaged.")
        if (kind == SetupKind.TEMPLATE && SetupSection.PROGRESS in sections) {
            throw SetupRejected("A Setup Profile can't carry watch progress, so this one wasn't opened.")
        }
        val source = o.optJSONObject("source")
        val personal = kind == SetupKind.PERSONAL
        val tagKey = if (personal) o.optString("tagKey").takeIf { it == SetupTags.FILE || it == SetupTags.PAIR }.orEmpty() else ""
        val providers = if (tagKey.isEmpty()) emptyMap() else o.optJSONObject("providers")?.let { m ->
            m.keys().asSequence().take(32).mapNotNull { k ->
                val slot = k.toIntOrNull()?.takeIf { it in -1..63 } ?: return@mapNotNull null
                m.optString(k).takeIf { TAG.matches(it) }?.let { slot to it }
            }.toMap()
        }.orEmpty()
        fun tag(raw: String): String = if (tagKey.isNotEmpty() && TAG.matches(raw)) raw else ""

        val settings = LinkedHashMap<String, Any>()
        o.optJSONObject("settings")?.let { m ->
            val keys = m.keys().asSequence().take(500).toList()
            for (k in keys) {
                val s = SetupSettings.byKey[k] ?: continue // not on the list: never read
                if (s.section !in sections) continue
                val v = SetupSettings.accept(s, m.opt(k))
                if (v == null) dropped++ else settings[k] = v
            }
        }

        val favorites = ArrayList<FavItem>()
        val folders = ArrayList<String>()
        if (SetupSection.FAVORITES in sections) {
            val a = o.optJSONArray("favorites") ?: JSONArray()
            if (a.length() > MAX_FAVORITES) throw SetupRejected("This setup has more favorites than MKTV can bring in at once.")
            for (i in 0 until a.length()) {
                val f = a.optJSONObject(i)
                val item = f?.let { favorite(it, ::tag) }
                if (item == null) dropped++ else favorites += item
            }
            val fa = o.optJSONArray("folders") ?: JSONArray()
            if (fa.length() > MAX_FOLDERS) throw SetupRejected("This setup has more folders than MKTV can bring in at once.")
            for (i in 0 until fa.length()) {
                val n = (fa.opt(i) as? String)?.let { SetupText.clean(it, MAX_FOLDER) }?.takeIf { it.isNotEmpty() && !SetupText.looksLikeLink(it) }
                if (n == null) dropped++ else if (n !in folders) folders += n
            }
        }

        val numbers = ArrayList<NumberItem>()
        if (SetupSection.NUMBERS in sections) {
            val a = o.optJSONArray("numbers") ?: JSONArray()
            if (a.length() > MAX_NUMBERS) throw SetupRejected("This setup has more channel numbers than MKTV can bring in at once.")
            for (i in 0 until a.length()) {
                val n = a.optJSONObject(i)
                val sid = (n?.opt("i") as? Number)?.toLong()?.takeIf { it in 0..Int.MAX_VALUE }?.toInt()
                val num = (n?.opt("num") as? Number)?.toLong()?.takeIf { it in 1..99_999 }?.toInt()
                val name = n?.optString("n")?.let { SetupText.clean(it, MAX_NAME) }?.takeIf { !SetupText.looksLikeLink(it) }
                if (sid == null || num == null || name == null) dropped++ else numbers += NumberItem(tag(n.optString("p")), sid, name, num)
            }
        }

        val myChannels = ArrayList<JSONObject>()
        val pickNames = LinkedHashMap<String, String>()
        val categoryNames = LinkedHashMap<String, String>()
        if (SetupSection.MY_CHANNELS in sections) {
            val a = o.optJSONArray("myChannels") ?: JSONArray()
            if (a.length() > MAX_MY_CHANNELS) throw SetupRejected("This setup has more of My Channels than MKTV can keep.")
            for (i in 0 until a.length()) {
                val c = a.optJSONObject(i)
                if (c == null || c.toString().length > 64_000 || !SetupText.safeJson(c.toString().let { s -> stripRuleText(s) })) dropped++
                else myChannels += c
            }
            names(o.optJSONObject("pickNames"), PICK_KEY, pickNames).let { dropped += it }
            names(o.optJSONObject("categoryNames"), PICK_KEY, categoryNames).let { dropped += it }
        }

        var moviePrefs: JSONObject? = null
        val decades = HashSet<Int>()
        if (SetupSection.MOVIE_PREFS in sections) {
            // Read back the way this MKTV keeps them (unknown fields dropped, values bounded).
            moviePrefs = o.optJSONObject("moviePrefs")?.takeIf { it.length() <= 20 && SetupText.safeJson(it.toString()) }
                ?.let { com.iptvapp.data.moviechannels.SmartPrefs.fromJson(it).toJson() }
            o.optJSONArray("decadeChannels")?.let { a ->
                for (i in 0 until minOf(a.length(), 20)) (a.opt(i) as? Number)?.toInt()?.takeIf { it == 0 || it in 1900..2100 }?.let { decades += it }
            }
        }

        val progress = ArrayList<ProgressItem>()
        if (SetupSection.PROGRESS in sections && personal) {
            val a = o.optJSONArray("progress") ?: JSONArray()
            if (a.length() > MAX_PROGRESS) throw SetupRejected("This setup has more watch progress than MKTV can bring in at once.")
            for (i in 0 until a.length()) {
                val g = a.optJSONObject(i)?.let { progressItem(it, ::tag) }
                if (g == null) dropped++ else progress += g
            }
        }

        return SetupPackage(
            id = id,
            kind = kind,
            name = SetupText.clean(o.optString("name"), MAX_SETUP_NAME).takeIf { !SetupText.looksLikeLink(it) }.orEmpty().ifEmpty { "MKTV setup" },
            createdAtMs = (o.opt("createdAt") as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L,
            sourceName = source?.optString("name")?.let { SetupText.clean(it, 60) }?.takeIf { !SetupText.looksLikeLink(it) }.orEmpty()
                .ifEmpty { "another device" },
            sourceTv = source?.optBoolean("tv", false) ?: false,
            appVersion = (o.opt("app") as? Number)?.toInt() ?: 0,
            sections = sections,
            tagKey = tagKey,
            providers = providers,
            settings = settings,
            favorites = favorites,
            folders = folders,
            numbers = numbers,
            myChannels = myChannels,
            pickNames = pickNames,
            categoryNames = categoryNames,
            moviePrefs = moviePrefs,
            decadeChannels = decades,
            progress = progress,
            droppedOnRead = dropped,
        )
    }

    // A Smart Channel's rule words (actor names and the like) may hold "@" or dots as typed; links
    // are still refused in every other field. Rule values are checked by SmartRules.fromJson.
    private fun stripRuleText(s: String): String = try {
        JSONObject(s).apply { remove("rules"); remove("match") }.toString()
    } catch (_: Exception) {
        s
    }

    private fun favorite(f: JSONObject, tag: (String) -> String): FavItem? {
        val kind = FavKind.of(f.optString("k")) ?: return null
        val rawId = f.opt("i")
        val id = when (kind) {
            FavKind.CATEGORY -> (rawId as? String)?.takeIf { CATEGORY_ID.matches(it) } ?: (rawId as? Number)?.toLong()?.takeIf { it >= 0 }?.toString()
            else -> ((rawId as? Number)?.toLong() ?: (rawId as? String)?.toLongOrNull())?.takeIf { it in 0..Int.MAX_VALUE }?.toString()
        } ?: return null
        val name = SetupText.clean(f.optString("n"), MAX_NAME).takeIf { !SetupText.looksLikeLink(it) } ?: return null
        val folder = if (f.has("f")) {
            (f.opt("f") as? String)?.let { SetupText.clean(it, MAX_FOLDER) }?.takeIf { it.isNotEmpty() && !SetupText.looksLikeLink(it) } ?: return null
        } else null
        val order = (f.opt("o") as? Number)?.toLong()?.takeIf { it in -1_000_000..1_000_000 }?.toInt()
        return FavItem(kind, tag(f.optString("p")), id, name, folder, order, combined = kind == FavKind.CHANNEL && f.optBoolean("m"))
    }

    private fun progressItem(g: JSONObject, tag: (String) -> String): ProgressItem? {
        val kind = ProgressKind.of(g.optString("k")) ?: return null
        val id = (g.opt("i") as? Number)?.toLong()?.takeIf { it in 0..Int.MAX_VALUE }?.toInt() ?: return null
        val name = SetupText.clean(g.optString("n"), MAX_NAME).takeIf { !SetupText.looksLikeLink(it) } ?: return null
        val w = (g.opt("w") as? Number)?.toLong()?.takeIf { it in 0..(48L * 3_600_000) } ?: return null
        val d = (g.opt("d") as? Number)?.toLong()?.takeIf { it in 0..(48L * 3_600_000) } ?: return null
        val s = (g.opt("s") as? Number)?.toInt()?.takeIf { it in 0..1_000 } ?: 0
        val e = (g.opt("e") as? Number)?.toInt()?.takeIf { it in 0..10_000 } ?: 0
        val at = (g.opt("at") as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
        if (kind == ProgressKind.EPISODE && (s <= 0 && e <= 0)) return null
        // A mark that can't be read is left out: the item is then plain progress.
        val mark = g.optString("x").takeIf { com.iptvapp.data.watch.WatchCodec.decode(it) != null }
        return ProgressItem(kind, tag(g.optString("p")), id, name, w, d, s, e, at, mark)
    }

    private fun names(m: JSONObject?, keyShape: Regex, out: MutableMap<String, String>): Int {
        m ?: return 0
        var dropped = 0
        val keys = m.keys().asSequence().toList()
        if (keys.size > MAX_NAMES) throw SetupRejected("This setup has more titles than MKTV can bring in at once.")
        for (k in keys) {
            val v = (m.opt(k) as? String)?.let { SetupText.clean(it, MAX_NAME) }?.takeIf { it.isNotEmpty() && !SetupText.looksLikeLink(it) }
            if (!keyShape.matches(k) || v == null) dropped++ else out[k] = v
        }
        return dropped
    }
}

/** How provider tags in a setup are made (see SetupPackage.tagKey). */
object SetupTags {
    /** A file: tags keyed by a fixed MKTV key, so the same login matches on any device. */
    const val FILE = "file"
    /** A delivery to a paired device: tags keyed by that pairing's secret. */
    const val PAIR = "pair"
    /** The key FILE tags are made with (public: a tag only proves "same provider login" to one who has it). */
    const val FILE_KEY = "mktv-setup-file-v1"
}
