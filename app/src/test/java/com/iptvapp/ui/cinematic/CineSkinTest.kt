package com.iptvapp.ui.cinematic

import org.junit.Assert.assertEquals
import org.junit.Test

/** Classic's capital labels as Cinematic shows them. The text itself never changes. */
class CineSkinTest {
    @Test
    fun `Classic's own labels read as words`() {
        assertEquals("What's on now", CineSkin.words("WHAT'S ON NOW"))
        assertEquals("⚙  Settings", CineSkin.words("⚙  SETTINGS"))
        assertEquals("Start on: home", CineSkin.words("START ON: HOME"))
        assertEquals("Live TV", CineSkin.words("LIVE"))
        assertEquals("Refresh EPG", CineSkin.words("REFRESH EPG"))
        assertEquals("← Guide", CineSkin.words("← GUIDE"))
    }

    @Test
    fun `names and ordinary text stay as they come`() {
        for (t in listOf("US| ESPN HD", "US: FOX NEWS", "UK| MOVIES", "Harbor Lights", "HD", "4K", "CNN", "⬇", "", "8:42 PM", "Resume (45%)"))
            assertEquals(t, CineSkin.words(t))
    }
}
