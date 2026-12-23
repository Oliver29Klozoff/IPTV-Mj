package com.iptvapp.episode

import com.iptvapp.episode.EpisodeMarkers.Chapter
import com.iptvapp.episode.EpisodeOffers.Card
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When Skip intro, Next episode and the countdown show, on a 40-minute episode. */
class EpisodeOffersTest {
    private val length = 40 * 60_000L
    private val o = EpisodeOffers()
    private var now = 1_000_000L
    private var autoplay = true
    private var hasNext = true
    private var own = true
    private var hold = false
    private var playing = true

    private fun at(ms: Long, seekable: Boolean = true, duration: Long = length): EpisodeOffers.Show {
        now += 500
        return o.tick(EpisodeOffers.Moment(ms, duration, playing, seekable, own, hold, autoplay, hasNext), now)
    }

    /** Plays on from [ms] for [seconds]; everything it said. */
    private fun play(ms: Long, seconds: Int) = (0 until seconds * 2).map { at(minOf(ms + it * 500L, length)) }

    private fun sound(s: Long, e: Long) = Marker(s, e, Marker.Source.SOUND)
    private fun intro(s: Long = 60_000, e: Long = 120_000) { o.markers = o.markers.copy(opening = sound(s, e)) }
    private fun credits(toTheEnd: Boolean, source: Marker.Source = Marker.Source.CHAPTER) {
        o.markers = o.markers.copy(credits = Marker(length - 120_000, length - if (toTheEnd) 0 else 30_000, source, toTheEnd))
    }

    // ── Skip intro ──

    @Test fun `it shows inside the opening only, and not for its last moments`() {
        intro()
        assertFalse(at(59_000).skipIntro)
        assertTrue(at(60_000).skipIntro)
        assertTrue(at(115_000).skipIntro)
        assertFalse(at(117_000).skipIntro)
        assertFalse(at(200_000).skipIntro)
    }

    @Test fun `one press moves once, and Undo goes back to exactly there, once`() {
        intro()
        at(71_234)
        assertEquals(118_500L, o.skipIntro(71_234, now))
        assertNull("a second tap", o.skipIntro(71_240, now))
        o.seeked(118_500)
        val s = at(118_500)
        assertTrue(s.undo); assertFalse(s.skipIntro)
        assertEquals(71_234L, o.undo(now))
        assertNull(o.undo(now))
        o.seeked(71_234)
        assertFalse("not offered again straight away", at(71_234).skipIntro)
        assertFalse(at(90_000).undo)
        // Gone back to before it: a new pass.
        at(50_000)
        assertTrue(at(61_000).skipIntro)
    }

    @Test fun `Undo goes after eight seconds, or when the viewer moves on their own`() {
        intro()
        at(70_000); o.skipIntro(70_000, now)
        now += EpisodeOffers.UNDO_MS
        assertFalse(at(126_000).undo)
        assertNull(o.undo(now))
        at(50_000); at(70_000); o.skipIntro(70_000, now); o.seeked(118_500)
        o.seeked(300_000)
        assertFalse(at(300_000).undo)
    }

    @Test fun `never two at once`() {
        intro(length - 200_000, length - 121_000); credits(toTheEnd = false)
        // The oddest file: an opening right before the credits. Every step of it says one thing at most.
        o.markers = o.markers.copy(opening = Marker(60_000, 120_000, Marker.Source.SOUND))
        at(70_000); o.skipIntro(70_000, now)
        for (t in listOf(118_500L, length - 119_000, length - 59_000, length - 20_000, length)) {
            val s = at(t)
            assertTrue("$t: $s", listOf(s.skipIntro, s.undo, s.card != Card.NONE, s.lastMinute).count { it } <= 1)
        }
    }

    @Test fun `put away it stays away, and a cut that turned out different takes it back`() {
        intro()
        assertTrue(at(70_000).skipIntro)
        o.dismissIntro()
        assertFalse(at(71_000).skipIntro)
        val other = EpisodeOffers().also { it.markers = EpisodeMarkers(opening = sound(60_000, 120_000)); it.openingLost() }
        assertNull(other.skipIntro(70_000, now))
    }

    @Test fun `never outside its place - live, a party, a stream that can't seek, while choosing a place`() {
        intro()
        assertFalse(at(70_000, seekable = false).skipIntro)
        assertFalse(at(70_000, duration = 0).skipIntro)
        own = false; assertFalse(at(70_000).skipIntro); own = true
        hold = true; assertFalse(at(70_000).skipIntro); hold = false
        assertTrue(at(70_000).skipIntro)
        // Marked past the end of this file (another version of it).
        intro(60_000, 150_000)
        assertFalse(at(70_000, duration = 140_000).skipIntro)
    }

    // ── Credits ──

    @Test fun `credits that end the file count down early, once, and only after watching up to them`() {
        credits(toTheEnd = true)
        at(length - 130_000)
        val said = play(length - 120_000, 14)
        assertEquals(Card.COUNTDOWN, said.first().card)
        assertEquals(1, said.count { it.advance })
        assertEquals(20, said.indexOfFirst { it.advance })
        assertFalse("and nobody can go on twice", o.takeAdvance())
        // Resumed right in the credits: asked, not moved on.
        val resumed = EpisodeOffers().also { it.markers = o.markers }
        val m = EpisodeOffers.Moment(length - 100_000, length, true, true, true, false, true, true)
        repeat(60) { now += 500; assertEquals(Card.OFFER, resumed.tick(m, now).card) }
    }

    @Test fun `credits known by ear, or with something after them, wait for the end`() {
        for (known in listOf({ credits(false) }, { credits(true, Marker.Source.SOUND); o.markers = o.markers.copy(credits = o.markers.credits!!.copy(toTheEnd = false)) })) {
            known()
            at(length - 130_000)
            val said = play(length - 119_000, 60)
            assertTrue(said.all { it.card == Card.OFFER && !it.advance })
        }
        // At the natural end the usual countdown takes over the same card.
        o.end()
        val after = play(length, 12)
        assertEquals(Card.COUNTDOWN, after.first().card)
        assertEquals(1, after.count { it.advance })
    }

    @Test fun `the scene after the credits is not covered`() {
        credits(toTheEnd = false)
        at(length - 130_000)
        assertEquals(Card.OFFER, at(length - 60_000).card)
        val scene = at(length - 20_000)
        assertEquals(Card.NONE, scene.card)
        assertTrue("the last-minute button as always", scene.lastMinute)
    }

    @Test fun `Keep watching ends it for this episode, also at the end`() {
        credits(toTheEnd = true)
        at(length - 130_000); at(length - 119_000)
        o.keepWatching()
        assertTrue(play(length - 118_000, 118).all { it.card == Card.NONE && !it.advance })
        o.end()
        assertTrue(play(length, 30).all { it.card == Card.NONE && !it.advance })
    }

    @Test fun `with autoplay off nothing happens by itself`() {
        autoplay = false
        credits(toTheEnd = true)
        at(length - 130_000)
        assertTrue(play(length - 119_000, 60).all { it.card == Card.OFFER && !it.advance })
        o.end()
        assertTrue(play(length, 30).none { it.advance })
    }

    @Test fun `a missing next episode is never offered`() {
        hasNext = false
        credits(toTheEnd = true)
        at(length - 130_000)
        assertTrue(play(length - 119_000, 118).all { it.card == Card.NONE && !it.lastMinute })
        o.end()
        assertTrue(play(length, 30).all { it.card == Card.NONE && !it.advance && !it.lastMinute })
    }

    @Test fun `the countdown waits while paused, and starts over after going back`() {
        credits(toTheEnd = true)
        at(length - 130_000)
        play(length - 119_000, 5)
        playing = false
        assertTrue(play(length - 114_000, 60).none { it.advance })
        playing = true
        o.seeked(length - 200_000)
        assertEquals(Card.NONE, at(length - 200_000).card)
        assertTrue(play(length - 119_000, 9).none { it.advance })
    }

    @Test fun `without markers it is as before`() {
        assertFalse(at(length - 61_000).lastMinute)
        assertTrue(at(length - 59_000).lastMinute)
        o.end()
        val end = play(length, 11)
        assertEquals(Card.COUNTDOWN, end.first().card)
        assertEquals(1, end.count { it.advance })
    }

    @Test fun `in a party the new offers are off and the end is as before`() {
        own = false
        credits(toTheEnd = true); intro()
        at(length - 130_000)
        assertEquals(Card.NONE, at(length - 100_000).card)
        o.end()
        assertEquals(Card.COUNTDOWN, at(length).card)
    }

    @Test fun `two presses and the countdown together go on once`() {
        credits(toTheEnd = true)
        at(length - 130_000); at(length - 119_000)
        assertTrue(o.takeAdvance())
        assertFalse(o.takeAdvance())
        assertTrue(play(length - 118_000, 30).none { it.advance || it.card != Card.NONE })
    }

    // ── The file's own chapters ──

    private fun chapters(vararg c: Triple<Long, Long, String>) = EpisodeMarkers.fromChapters(c.map { Chapter(it.first, it.second, it.third) }, length)

    @Test fun `chapters named intro and credits are used, with or without ends`() {
        val m = chapters(Triple(0, -1, "Prologue"), Triple(90_000, -1, "Intro"), Triple(150_000, -1, "Part 1"), Triple(length - 90_000, -1, "End Credits"))
        assertEquals(Marker(90_000, 150_000, Marker.Source.CHAPTER), m.opening)
        assertEquals(Marker(length - 90_000, length, Marker.Source.CHAPTER, toTheEnd = true), m.credits)
        val anime = chapters(Triple(0, 90_000, "OP"), Triple(90_000, length - 120_000, "Episode"), Triple(length - 120_000, length - 30_000, "ED"), Triple(length - 30_000, length, "Preview"))
        assertEquals(90_000L, anime.opening!!.endMs)
        assertFalse("a preview follows", anime.credits!!.toTheEnd)
    }

    @Test fun `chapters that don't add up are left out`() {
        assertNull("two openings", chapters(Triple(0, 60_000, "Intro"), Triple(300_000, 360_000, "Opening")).opening)
        assertNull("too long", chapters(Triple(0, 600_000, "Intro")).opening)
        assertNull("too short", chapters(Triple(0, 3_000, "Intro"), Triple(3_000, -1, "Part 1")).opening)
        assertNull("near the end", chapters(Triple(length - 200_000, length - 100_000, "Intro")).opening)
        assertNull("outside the file", chapters(Triple(length + 5_000, length + 65_000, "Intro")).opening)
        assertNull("credits at the start", chapters(Triple(0, 60_000, "Credits")).credits)
        assertNull("just a word in a name", chapters(Triple(60_000, 120_000, "The Introduction of Mr. Lind")).opening)
        assertEquals(EpisodeMarkers(), EpisodeMarkers.fromChapters(listOf(Chapter(0, 60_000, "Intro")), 0))
        assertEquals(EpisodeMarkers(), chapters(Triple(0, -1, "Chapter 1"), Triple(60_000, -1, "Chapter 2")))
    }
}
