package com.iptvapp.ui.player

/**
 * How long changing channel takes, from the press to the new channel's picture. Local timings only;
 * never includes URLs, names or credentials. Ready is not first video.
 */
class TuneTrace(
    private val clock: () -> Long,
    private val emit: (String) -> Unit,
    /** Told once per change of channel: its first picture came, so many milliseconds after the press. */
    private val pictured: (Long) -> Unit = {},
) {
    /** One change of channel, in milliseconds from the press. Null: that never came. */
    class Change(val askedMs: Long?, val pictureMs: Long?, val playingMs: Long?, val failed: Boolean)

    private var serial = 0L
    private var start = 0L
    private var mediaId: String? = null
    private var active = false
    private var asked: Long? = null
    private var bufferingAt: Long? = null
    private var bufferedMs = 0L
    private var error = false
    private val seen = LinkedHashMap<String, Long>()
    private val changes = ArrayDeque<Change>()

    /** [pressedAtMs]: when the press was, if that was before now (another screen took it). */
    fun select(mode: String, pressedAtMs: Long = clock()) {
        if (active && "video" !in seen) emit("tune=$serial outcome=superseded")
        finish()
        serial++
        start = pressedAtMs
        active = true
        asked = null
        bufferingAt = null
        bufferedMs = 0
        error = false
        mediaId = null
        seen.clear()
        emit("tune=$serial mode=$mode event=selection")
    }

    /** The provider is being asked for the channel: until here it was all MKTV. */
    fun commit(id: String) {
        if (!active) return
        if (id != mediaId) seen.clear()
        mediaId = id
        if (asked == null) { asked = clock() - start; emit("tune=$serial event=asked elapsedMs=$asked") }
    }

    fun event(id: String?, name: String) {
        if (!active || id == null || id != mediaId) return
        if (name == "error") error = true
        if (name == "buffering" && bufferingAt == null) bufferingAt = clock()
        if (name == "ready") {
            bufferingAt?.let { bufferedMs += clock() - it }
            bufferingAt = null
            emit("tune=$serial bufferingMs=$bufferedMs")
        }
        if (name in seen) return
        seen[name] = clock() - start
        if (name == "video") pictured(clock() - start)
        emit("tune=$serial event=$name elapsedMs=${clock() - start}")
    }

    fun cancel() {
        if (active && "video" !in seen) emit("tune=$serial outcome=cancelled")
        finish()
        mediaId = null
        active = false
        bufferingAt = null
    }

    /** The one that ends counts if its picture came, or if it was given long enough or refused. Not if it was only passed. */
    private fun finish() {
        if (!active) return
        val change = current()
        if (change.pictureMs == null && !change.failed) return
        changes += change
        if (changes.size > KEPT) changes.removeFirst()
    }

    private fun current() = Change(asked, seen["video"], seen["ready"], "video" !in seen && (error || clock() - start >= TOO_LONG_MS))

    /** The last change and all of them since the player opened, for the stats on the picture. Null before the first. */
    fun summary(): String? {
        val now = if (active) current() else changes.lastOrNull()
        val all = if (active && (now?.pictureMs != null || now?.failed == true)) changes + now else changes.toList()
        if (now == null && all.isEmpty()) return null
        return buildString {
            append("ZAP   ")
            append(now?.pictureMs?.let { "picture ${sec(it)}, playing ${now.playingMs?.let(::sec) ?: "—"} (MKTV ${sec(now.askedMs ?: 0L)})" } ?: if (now?.failed == true) "no picture" else "…")
            val pictures = all.mapNotNull { it.pictureMs }.sorted()
            val playing = all.mapNotNull { it.playingMs }.sorted()
            if (pictures.isNotEmpty()) append("\nZAPS  ${all.size}: picture ${spread(pictures)}, playing ${if (playing.isEmpty()) "—" else spread(playing)}, failed ${all.count { it.failed }}")
        }
    }

    private fun spread(sorted: List<Long>) = "${sec(sorted[sorted.size / 2])} (95% in ${sec(sorted[((sorted.size * 95 + 99) / 100 - 1).coerceIn(0, sorted.size - 1)])})"
    private fun sec(ms: Long) = "%.1f s".format(java.util.Locale.US, ms / 1000.0)

    private companion object {
        const val KEPT = 200
        const val TOO_LONG_MS = 15_000L
    }
}
