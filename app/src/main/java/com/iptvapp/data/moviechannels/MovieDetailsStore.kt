package com.iptvapp.data.moviechannels

import java.io.File
import java.security.MessageDigest

/**
 * Movie details Smart Channels need that the provider's movie list doesn't carry (cast, director,
 * genres, release year, rating), kept per main-provider login in one file, as running times are.
 * Each movie is looked up once (the running-time lookup fills this too, for free); a lookup that
 * failed is tried again a day later, never in a loop.
 *
 * Keys: "v<id>" for the main provider, "x<login hash>:<id>" for an extra provider
 * ([SmartRules.movieKey]), so two providers' ids never mix. Nothing here holds a login or a link.
 *
 * One line per movie, tab separated, read and written whole (at most [MAX_ENTRIES] movies, the
 * longest-unchecked dropped first): far quicker to read than JSON on a Fire Stick.
 */
class MovieDetailsStore(private val dir: File) {

    data class Details(
        val actors: List<String>,
        val directors: List<String>,
        /** [MovieGenres] ids its genre text names. */
        val genres: Set<String>,
        val year: Int?,
        val rating: Double?,
        /** The schedule day it was looked up. */
        val checkedDay: Long,
        /** The lookup failed (network, provider error): nothing is known, try again later. */
        val failed: Boolean = false,
    ) {
        val actorKeys: List<String> by lazy { actors.map { SmartNames.key(it) } }
        val directorKeys: List<String> by lazy { directors.map { SmartNames.key(it) } }
    }

    private var provider: String? = null
    private val entries = LinkedHashMap<String, Details>()
    private var dirty = false
    private var names: Map<String, NameCount>? = null

    data class NameCount(val name: String, val actorMovies: Int, val directorMovies: Int)

    /** Switches to [provider]'s file (reading it), unless it's the one already loaded. */
    @Synchronized
    fun use(provider: String) {
        if (this.provider == provider) return
        // What the last login learned is kept before its entries go.
        save()
        entries.clear()
        names = null
        dirty = false
        this.provider = provider
        val f = file(provider)
        if (!f.exists()) return
        try {
            f.bufferedReader().useLines { lines ->
                lines.forEach { line -> parse(line)?.let { (k, d) -> entries[k] = d } }
            }
        } catch (_: Exception) {
            entries.clear()
        }
    }

    @Synchronized
    fun get(key: String): Details? = entries[key]

    @Synchronized
    fun size(): Int = entries.size

    /** Whether [key] needs looking up on [today]: never looked up, or a failed lookup from before today. */
    @Synchronized
    fun needsLookup(key: String, today: Long): Boolean {
        val d = entries[key] ?: return true
        return d.failed && d.checkedDay < today
    }

    /** Keeps what a lookup for [key] found (for [provider] only: an answer for another login is dropped). */
    @Synchronized
    fun put(provider: String, key: String, d: Details) {
        if (this.provider != provider) return
        // A failure never replaces something already known.
        if (d.failed && entries[key]?.failed == false) return
        entries.remove(key)
        entries[key] = d
        while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
        dirty = true
        names = null
    }

    /** Writes the file if anything changed (atomically: a crash keeps the old copy). */
    @Synchronized
    fun save() {
        val p = provider ?: return
        if (!dirty) return
        try {
            val f = file(p)
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.bufferedWriter().use { w -> for ((k, d) in entries) { w.write(line(k, d)); w.write("\n") } }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            dirty = false
        } catch (_: Exception) {
        }
    }

    /**
     * People whose name has every word of [query] ([actors] or directors), most movies first: what
     * the actor and director search lists. Only names seen in details already looked up.
     */
    @Synchronized
    fun searchNames(query: String, actors: Boolean, limit: Int): List<NameCount> {
        val all = names ?: buildNames().also { names = it }
        val words = SmartNames.words(query)
        return all.entries.asSequence()
            .filter { (k, v) -> (if (actors) v.actorMovies else v.directorMovies) > 0 && words.all { w -> SmartNames.hasWord(k, w) || k.split(' ').any { it.startsWith(w) } } }
            .map { it.value }
            .sortedWith(compareByDescending<NameCount> { if (actors) it.actorMovies else it.directorMovies }.thenBy { it.name.lowercase() })
            .take(limit).toList()
    }

    /** Whether [nameKey] is known as a director (more than as an actor): reading "Spielberg movies". */
    @Synchronized
    fun roleOf(nameKey: String): Role? {
        val all = names ?: buildNames().also { names = it }
        val hits = if (' ' in nameKey) listOfNotNull(all[nameKey]) else all.filterKeys { it == nameKey || it.substringAfterLast(' ') == nameKey }.values.toList()
        if (hits.isEmpty()) return null
        val a = hits.sumOf { it.actorMovies }
        val d = hits.sumOf { it.directorMovies }
        return if (d > a) Role.DIRECTOR else Role.ACTOR
    }

    /** The full names a surname stands for ("hanks" → Tom Hanks, Colin Hanks), most movies first. */
    @Synchronized
    fun namesFor(nameKey: String, limit: Int = 4): List<String> {
        val all = names ?: buildNames().also { names = it }
        return all.filterKeys { it == nameKey || it.substringAfterLast(' ') == nameKey }.values
            .sortedByDescending { it.actorMovies + it.directorMovies }.take(limit).map { it.name }
    }

    enum class Role { ACTOR, DIRECTOR }

    private fun buildNames(): Map<String, NameCount> {
        val out = HashMap<String, NameCount>()
        for (d in entries.values) {
            if (d.failed) continue
            for (n in d.actors) { val k = SmartNames.key(n); val c = out[k]; out[k] = NameCount(c?.name ?: n, (c?.actorMovies ?: 0) + 1, c?.directorMovies ?: 0) }
            for (n in d.directors) { val k = SmartNames.key(n); val c = out[k]; out[k] = NameCount(c?.name ?: n, c?.actorMovies ?: 0, (c?.directorMovies ?: 0) + 1) }
        }
        return out
    }

    private fun file(provider: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(provider.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
        return File(dir, "details-$hash.tsv")
    }

    companion object {
        /** Movies kept at most (about 3 MB): far more than Smart Channels ever look up in a day. */
        const val MAX_ENTRIES = 30_000
        /** Cast names kept per movie: the top of the billing is what people pick channels by. */
        const val MAX_CAST = 10

        private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('|', ' ')

        internal fun line(k: String, d: Details): String = listOf(
            k, d.checkedDay.toString(), if (d.failed) "f" else "",
            d.year?.toString().orEmpty(), d.rating?.let { "%.2f".format(java.util.Locale.US, it) }.orEmpty(),
            d.genres.joinToString(","), d.directors.joinToString("|") { clean(it) }, d.actors.joinToString("|") { clean(it) },
        ).joinToString("\t")

        internal fun parse(line: String): Pair<String, Details>? {
            val p = line.split('\t')
            if (p.size < 8 || p[0].isEmpty()) return null
            val day = p[1].toLongOrNull() ?: return null
            fun people(s: String) = s.split('|').filter { it.isNotBlank() }
            return p[0] to Details(
                actors = people(p[7]), directors = people(p[6]),
                genres = p[5].split(',').filter { MovieGenres.byId(it) != null }.toSet(),
                year = p[3].toIntOrNull(), rating = p[4].toDoubleOrNull(),
                checkedDay = day, failed = p[2] == "f",
            )
        }

        /**
         * What a provider's movie info says, as kept here. [genreText] "Action, Thriller" → the
         * [MovieGenres] it names; the year from the release date; the rating on 0–10.
         */
        fun fromInfo(actors: String?, directors: String?, genreText: String?, releaseDate: String?, rating: String?, day: Long, currentYear: Int): Details =
            Details(
                actors = SmartNames.split(actors).take(MAX_CAST),
                directors = SmartNames.split(directors).take(4),
                genres = genreText?.let { g -> MovieGenres.ALL.filter { it.id != MovieGenres.CHRISTMAS && it.category.containsMatchIn(g) }.map { it.id }.toSet() }.orEmpty(),
                year = MovieFacts.yearFromReleaseDate(releaseDate, currentYear),
                rating = MovieFacts.rating10(rating),
                checkedDay = day,
            )

        fun failed(day: Long) = Details(emptyList(), emptyList(), emptySet(), null, null, day, failed = true)
    }
}
