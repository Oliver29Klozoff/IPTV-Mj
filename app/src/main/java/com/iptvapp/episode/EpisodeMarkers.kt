package com.iptvapp.episode

/** Where an opening or the end credits are in the file playing now. */
data class Marker(
    val startMs: Long,
    val endMs: Long,
    val source: Source,
    /** Credits that run to the very end, so nothing comes after them. Only ever said by the file itself. */
    val toTheEnd: Boolean = false,
) {
    enum class Source {
        /** Named in the file. */
        CHAPTER,
        /** Recognized by its sound. */
        SOUND
    }
}

data class EpisodeMarkers(val opening: Marker? = null, val credits: Marker? = null) {

    /** One chapter as the file lists it; a negative end is unknown. */
    data class Chapter(val startMs: Long, val endMs: Long, val title: String)

    companion object {
        const val MIN_OPENING_MS = 8_000L
        const val MAX_OPENING_MS = 240_000L
        private const val MIN_CREDITS_MS = 5_000L
        private const val MAX_CREDITS_MS = 900_000L
        private const val TO_THE_END_MS = 3_000L

        private val OPENING = Regex("""(the )?(intro|introduction|opening|opening (credits|titles|theme|song)|title (sequence|card)|main titles?|theme( song)?|op|vorspann|générique( de début)?|sigla|cabecera|abertura)( ?\d{1,2})?""")
        private val CREDITS = Regex("""(the )?((end|ending|closing|final) (credits|titles|theme|song)|credits|end titles?|ending|outro|ed|abspann|générique de fin|créditos( finales)?|titoli di coda)( ?\d{1,2})?""")

        /**
         * The opening and credits among a file's own chapters. Anything that doesn't add up (outside
         * the episode, an odd length or place, two openings) is left out rather than guessed at.
         */
        fun fromChapters(chapters: List<Chapter>, durationMs: Long): EpisodeMarkers {
            if (durationMs <= 0L || chapters.isEmpty()) return EpisodeMarkers()
            val sorted = chapters.filter { it.startMs in 0 until durationMs }.sortedBy { it.startMs }
            val spans = sorted.mapIndexed { i, c ->
                val next = sorted.drop(i + 1).firstOrNull { it.startMs > c.startMs }?.startMs ?: durationMs
                // Some files give no end; some give one that runs into the next chapter.
                Triple(name(c.title), c.startMs, if (c.endMs > c.startMs) minOf(c.endMs, durationMs) else next)
            }
            val opening = spans.filter { (n, _, _) -> OPENING.matches(n) }.singleOrNull()
                ?.let { (_, s, e) -> Marker(s, e, Marker.Source.CHAPTER) }?.takeIf { validOpening(it, durationMs) }
            val credits = spans.filter { (n, _, _) -> CREDITS.matches(n) }.lastOrNull()?.let { (_, s, e) ->
                Marker(s, e, Marker.Source.CHAPTER, toTheEnd = durationMs - e <= TO_THE_END_MS && spans.none { it.second > s })
            }?.takeIf { validCredits(it, durationMs) }
            return EpisodeMarkers(opening, credits)
        }

        fun validOpening(m: Marker, durationMs: Long): Boolean =
            m.startMs >= 0L && m.endMs - m.startMs in MIN_OPENING_MS..MAX_OPENING_MS && m.endMs < durationMs &&
                m.startMs <= durationMs / 2

        fun validCredits(m: Marker, durationMs: Long): Boolean =
            m.startMs >= durationMs * 6 / 10 && m.endMs <= durationMs + 2_000L && m.endMs - m.startMs in MIN_CREDITS_MS..MAX_CREDITS_MS

        private fun name(title: String) = title.lowercase().trim().trim('-', '–', ':', '.', '[', ']', '(', ')', ' ').replace(Regex("""\s+"""), " ")
    }
}
