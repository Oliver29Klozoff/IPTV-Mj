package com.iptvapp.episode

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.CRC32

/** What one sitting heard of an episode: its beginning and its end. */
class EpisodeSound(
    /** Which episode, so watching one twice doesn't count as two. */
    val episode: Long,
    val durationMs: Long,
    val head: SoundPrint,
    val tail: SoundPrint,
)

/** A sound that comes back in every episode of a season. [episodes]: where it was heard. */
class Theme(val print: SoundPrint, val episodes: Set<Long>) {
    /** Two different episodes had it: enough to recognize it in a third. */
    val proven get() = episodes.size >= 2
}

/** One side of a season, its openings or its endings. */
class ThemeShelf(
    val themes: List<Theme> = emptyList(),
    /** The latest episodes, for finding a theme between them. */
    val recent: List<EpisodeSound> = emptyList(),
    /** Its length changed from one episode to the next too much to say where it ends: never offered. */
    val unsure: Boolean = false,
)

/**
 * What this device has learned about one season. Learning happens after an episode, from what was
 * played anyway. The first two episodes teach it; from the third on it can be recognized.
 */
class SeasonSound(val openings: ThemeShelf = ThemeShelf(), val endings: ThemeShelf = ThemeShelf()) {

    fun learn(heard: EpisodeSound): SeasonSound = SeasonSound(
        learn(openings, heard, MAX_OPENING_MS) { it.head },
        learn(endings, heard, MAX_ENDING_MS) { it.tail },
    )

    private fun learn(shelf: ThemeShelf, sitting: EpisodeSound, maxMs: Long, side: (EpisodeSound) -> SoundPrint): ThemeShelf {
        // The other half of an episode begun earlier: one episode, heard in two goes.
        val before = shelf.recent.firstOrNull { it.episode == sitting.episode }
        val sameFile = before != null && kotlin.math.abs(before.durationMs - sitting.durationMs) <= SAME_LENGTH_MS
        val heard = if (before != null && sameFile) EpisodeSound(sitting.episode, sitting.durationMs, sitting.head.filledFrom(before.head), sitting.tail.filledFrom(before.tail)) else sitting
        val print = side(heard)
        if (print.heardCount() < MIN_HEARD) return shelf
        val recent = (listOf(heard) + shelf.recent.filter { it.episode != heard.episode }).take(KEEP_EPISODES)
        if (shelf.unsure) return ThemeShelf(emptyList(), emptyList(), true)

        var known = false
        val themes = ArrayList<Theme>()
        for (theme in shelf.themes) {
            when (val seen = lookFor(theme.print, print)) {
                Seen.Nowhere -> themes += theme
                Seen.Whole -> { known = true; themes += Theme(theme.print, theme.episodes + heard.episode) }
                is Seen.Partly -> {
                    // Cut differently here. Only what every episode so far had can be relied on.
                    known = true
                    if (seen.to - seen.from < SoundPrint.framesIn(MIN_THEME_MS)) return ThemeShelf(emptyList(), emptyList(), true)
                    themes += Theme(theme.print.slice(seen.from, seen.to), theme.episodes + heard.episode)
                }
            }
        }
        if (!known) for (other in recent) {
            if (other.episode == heard.episode) continue
            val found = common(side(other), print, maxMs) ?: continue
            themes.add(0, Theme(print.slice(found.from + found.shift, found.to + found.shift), setOf(other.episode, heard.episode)))
            break
        }
        return ThemeShelf(themes.sortedByDescending { it.episodes.size }.take(KEEP_THEMES), recent)
    }

    internal sealed class Seen {
        object Nowhere : Seen()
        object Whole : Seen()
        data class Partly(val from: Int, val to: Int) : Seen()
    }

    companion object {
        /** Shorter than this is a jingle or a "previously on". */
        const val MIN_THEME_MS = 15_000L
        /** Longer than this in two episodes is the same episode twice, not an opening. */
        const val MAX_OPENING_MS = 150_000L
        const val MAX_ENDING_MS = 300_000L
        private const val SAME_LENGTH_MS = 2_000L
        /** Less than about 20 s of sound teaches nothing. */
        private const val MIN_HEARD = 312
        const val KEEP_EPISODES = 3
        const val KEEP_THEMES = 3

        /** The one long stretch two different episodes share, or null: none, too long, or more than one to choose from. */
        internal fun common(a: SoundPrint, b: SoundPrint, maxMs: Long): Stretch? {
            val all = ThemeFinder.shared(a, b, SoundPrint.framesIn(MIN_THEME_MS))
            val top = all.firstOrNull() ?: return null
            if (SoundPrint.msAt(top.frames) > maxMs) return null
            val rival = all.any { s ->
                s !== top && s.frames >= top.frames * 0.7f && (s.to <= top.from || s.from >= top.to) &&
                    (s.to + s.shift <= top.from + top.shift || s.from + s.shift >= top.to + top.shift)
            }
            return if (rival) null else top
        }

        /** Where [theme] is in an episode, and whether all of it that could be heard was there. */
        internal fun lookFor(theme: SoundPrint, episode: SoundPrint): Seen {
            val at = ThemeFinder.shared(theme, episode, minOf(theme.size, SoundPrint.framesIn(6_000L))).firstOrNull() ?: return Seen.Nowhere
            var from = 0
            var to = theme.size
            // A second or so next to where the agreement ends is neither one nor the other.
            differs(theme, episode, at.to + EDGE, theme.size, at.shift)?.let { to = minOf(at.to, it) }
            differs(theme, episode, 0, at.from - EDGE, at.shift)?.let { from = at.from }
            return if (from == 0 && to == theme.size) Seen.Whole else Seen.Partly(from, to)
        }

        /** The first place in [from] until [to] where the episode plays something else; not heard is not different. */
        private fun differs(theme: SoundPrint, episode: SoundPrint, from: Int, to: Int, shift: Int): Int? {
            if (to - from < CHECK) return null
            var i = from
            while (i < to) {
                val end = minOf(to, i + CHECK * 2)
                val (error, n) = ThemeFinder.error(theme, episode, i, end, shift)
                if (n >= CHECK && error > ThemeFinder.DIFFERENT) return i
                i += CHECK
            }
            return null
        }

        private const val EDGE = 6
        /** About 0.8 s: unrelated sound differs clearly over that. */
        private const val CHECK = 12
    }
}

/** [SeasonSound] as bytes, with a checksum: a damaged or older file reads as nothing learned yet. */
object SeasonSoundCodec {
    private const val MAGIC = 0x4D4B5331 // "MKS1"
    private const val MAX_FRAMES = 40_000

    fun encode(s: SeasonSound): ByteArray {
        val body = ByteArrayOutputStream()
        DataOutputStream(body).use { o ->
            for (shelf in listOf(s.openings, s.endings)) {
                o.writeBoolean(shelf.unsure)
                o.writeByte(shelf.themes.size)
                for (t in shelf.themes) {
                    print(o, t.print)
                    o.writeByte(minOf(t.episodes.size, 100))
                    t.episodes.take(100).forEach { o.writeLong(it) }
                }
            }
            // Both shelves mostly hold the same episodes: each is written once.
            val episodes = (s.openings.recent + s.endings.recent).distinctBy { System.identityHashCode(it) }
            o.writeByte(episodes.size)
            for (e in episodes) {
                o.writeLong(e.episode); o.writeLong(e.durationMs); print(o, e.head); print(o, e.tail)
            }
            for (shelf in listOf(s.openings, s.endings)) {
                o.writeByte(shelf.recent.size)
                shelf.recent.forEach { r -> o.writeByte(episodes.indexOfFirst { it === r }) }
            }
        }
        val bytes = body.toByteArray()
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { o -> o.writeInt(MAGIC); o.writeLong(CRC32().apply { update(bytes) }.value); o.write(bytes) }
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): SeasonSound? = try {
        val i = DataInputStream(ByteArrayInputStream(bytes))
        if (i.readInt() != MAGIC) null else {
            val sum = i.readLong()
            val body = i.readBytes()
            if (CRC32().apply { update(body) }.value != sum) null else read(DataInputStream(ByteArrayInputStream(body)))
        }
    } catch (_: IOException) { null } catch (_: RuntimeException) { null }

    private fun read(i: DataInputStream): SeasonSound {
        val sides = List(2) {
            val unsure = i.readBoolean()
            val themes = List(i.readUnsignedByte()) { val p = print(i); Theme(p, List(i.readUnsignedByte()) { i.readLong() }.toSet()) }
            unsure to themes
        }
        val episodes = List(i.readUnsignedByte()) { EpisodeSound(i.readLong(), i.readLong(), print(i), print(i)) }
        val recents = List(2) { List(i.readUnsignedByte()) { episodes[i.readUnsignedByte()] } }
        return SeasonSound(ThemeShelf(sides[0].second, recents[0], sides[0].first), ThemeShelf(sides[1].second, recents[1], sides[1].first))
    }

    private fun print(o: DataOutputStream, p: SoundPrint) {
        o.writeInt(p.size)
        o.write(p.states())
        p.bits.forEach { o.writeInt(it) }
    }

    private fun print(i: DataInputStream): SoundPrint {
        val n = i.readInt()
        if (n !in 0..MAX_FRAMES) throw IOException("size")
        val state = ByteArray(n)
        i.readFully(state)
        return SoundPrint(IntArray(n) { i.readInt() }, state)
    }
}

/**
 * A small file per season, on this device only: numbers about sound, under a name made from a hash
 * of the provider account, series and season. No titles, addresses or logins. Bounded, oldest
 * first; anything unreadable is simply learned again.
 */
class SeasonSoundStore(private val dir: File, private val maxFiles: Int = 60, private val maxBytes: Long = 8L * 1024 * 1024) {

    fun load(key: String): SeasonSound {
        val f = File(dir, key)
        return try {
            if (!f.isFile) SeasonSound() else SeasonSoundCodec.decode(f.readBytes())?.also { f.setLastModified(System.currentTimeMillis()) }
                ?: SeasonSound().also { f.delete() }
        } catch (_: IOException) { SeasonSound() }
    }

    fun save(key: String, sound: SeasonSound) {
        try {
            dir.mkdirs()
            val next = File(dir, "$key.new")
            next.writeBytes(SeasonSoundCodec.encode(sound))
            val f = File(dir, key)
            if (!next.renameTo(f)) { f.delete(); if (!next.renameTo(f)) next.delete() }
            trim(f)
        } catch (_: IOException) { /* no room: learned again another time */ }
    }

    private fun trim(keep: File) {
        val files = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: return
        var bytes = 0L
        files.forEachIndexed { n, f ->
            bytes += f.length()
            if (f != keep && (n >= maxFiles || bytes > maxBytes)) f.delete()
        }
    }

    companion object {
        /** [account] is only ever used through this hash. */
        fun key(account: String, seriesId: Int, season: Int): String =
            MessageDigest.getInstance("SHA-256").digest("$account\n$seriesId\n$season".toByteArray(Charsets.UTF_8))
                .take(16).joinToString("") { "%02x".format(it) }

        fun episode(id: String): Long = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
            .take(8).fold(0L) { a, b -> (a shl 8) or (b.toLong() and 0xff) }
    }
}
