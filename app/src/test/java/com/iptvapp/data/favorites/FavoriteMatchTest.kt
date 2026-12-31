package com.iptvapp.data.favorites

import com.iptvapp.data.favorites.FavoriteMatch.Channel
import com.iptvapp.data.favorites.FavoriteMatch.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** v8.75: only what is plainly the same channel is moved without asking. */
class FavoriteMatchTest {
    private fun match(favorite: Channel, vararg there: Channel, from: String = "Old") =
        FavoriteMatch.match(favorite, from, there.toList()).let { it.verdict to it.options.map { o -> o.streamId } }

    @Test fun theSameChannelIsSure() {
        assertEquals(Verdict.SURE to listOf(1), match(Channel(9, "US| ESPN HD", "US| SPORTS"), Channel(1, "US| ESPN HD", "US| SPORTS")))
        assertEquals("another quality and way of writing", Verdict.SURE to listOf(1), match(Channel(9, "US| ESPN HD"), Channel(1, "USA: ESPN ᶠᴴᴰ")))
        assertEquals("country from the group", Verdict.SURE to listOf(1), match(Channel(9, "ESPN", "USA SPORTS"), Channel(1, "US| ESPN", "Sports")))
    }

    @Test fun copiesOfOneChannelAreNotAsked() {
        assertEquals("qualities", Verdict.SURE to listOf(2, 1), match(Channel(9, "US| ESPN HD", "Sports"), Channel(1, "US| ESPN SD", "US| SPORT"), Channel(2, "US| ESPN HD", "US| SPORT")))
        assertEquals("one from each joined provider", Verdict.SURE, match(Channel(9, "US| ESPN HD", "US| SPORTS"),
            Channel(1, "US| ESPN HD", "US| SPORTS", "e1", provider = "A"), Channel(2, "US| ESPN HD", "US| SPORTS", "e2", provider = "B")).first)
    }

    @Test fun lookAlikesAreAsked() {
        assertEquals("another country", Verdict.CHECK to listOf(1), match(Channel(9, "TLC", "US| REALITY"), Channel(1, "TLC", "DE| GENERAL")))
        assertEquals("no country on one side", Verdict.CHECK to listOf(1), match(Channel(9, "US| TLC"), Channel(1, "TLC HD")))
        assertEquals("two, and nothing to tell them apart", Verdict.CHECK, match(Channel(9, "TLC"), Channel(1, "TLC", "One"), Channel(2, "TLC", "Two")).first)
        val abc = Channel(9, "US| ABC", "US| LOCALS", "abcny.us")
        assertEquals("each city's ABC", Verdict.CHECK, match(abc, Channel(1, "US| ABC", "US| CHICAGO"), Channel(2, "US| ABC", "US| BOSTON")).first)
        assertEquals("told apart only by guide", Verdict.CHECK, match(abc, Channel(1, "US| ABC", "US| LOCALS", "abcla.us"), Channel(2, "US| ABC", "US| LOCALS", "abcchi.us")).first)
        assertEquals("and this is the one", Verdict.SURE to listOf(2, 1), match(abc, Channel(1, "US| ABC", "US| LOCALS", "abcla.us"), Channel(2, "US| ABC", "US| LOCALS", "abcny.us")))
        assertEquals("only the guide says so", Verdict.CHECK to listOf(1), match(Channel(9, "Fox Sports 1", epgId = "FS1.us"), Channel(1, "FS1", epgId = "fs1.US")))
    }

    @Test fun differentChannelsAreNot() {
        for ((a, b) in listOf("US| ESPN" to "US| ESPN 2", "US| ABC East" to "US| ABC West", "HBO - East" to "CBS - East",
            "ESPN" to "ESPN+", "Film4" to "Film4 +1", "NBC: News" to "ABC: News", "新闻1" to "体育1"))
            assertEquals("$a / $b", Verdict.NONE, match(Channel(9, a), Channel(1, b)).first)
        assertNotEquals("names of signs only", FavoriteMatch.key("***"), FavoriteMatch.key("---"))
    }

    @Test fun theBestOfSeveralComesFirst() {
        val f = Channel(9, "US| ESPN FHD", "US| SPORTS", "espn.us")
        assertEquals("the old provider's own copy", listOf(3, 1, 2), match(f,
            Channel(2, "US| ESPN SD", "US| OTHER", num = 1, provider = "Beta"), Channel(1, "US| ESPN FHD", "US| SPORTS", num = 2, provider = "Beta"),
            Channel(3, "US| ESPN HD", "US| SPORTS", num = 3, provider = "Acme TV"), from = "acme tv").second)
        assertEquals("the right country before another", listOf(2, 1), match(f, Channel(1, "UK| ESPN FHD"), Channel(2, "US| ESPN")).second)
    }
}
