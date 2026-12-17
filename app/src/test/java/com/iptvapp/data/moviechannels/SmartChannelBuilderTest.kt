package com.iptvapp.data.moviechannels

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Smart Channel Builder 2.0 (v8.36): rules, the description parser, the details cache and saved channels. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SmartChannelBuilderTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun facts(
        title: String = "Some Movie",
        year: Int? = 1985,
        rating: Double? = 7.0,
        cats: Set<String> = emptySet(),
        genres: Set<String>? = null,
        actors: List<String>? = null,
        directors: List<String>? = null,
        checked: Boolean = actors != null || directors != null || genres != null,
        provider: String = SmartRules.MAIN,
        key: String = "v1",
    ) = SmartRules.Facts(key, title, provider, year, rating, cats, genres, actors?.map { SmartNames.key(it) }, directors?.map { SmartNames.key(it) }, checked)

    private val M = SmartRules.Verdict.MATCH
    private val NO = SmartRules.Verdict.NO

    @Test
    fun actorsMatchAnyOrAllWithNamesNormalized() {
        val r = SmartRules(actors = listOf("Sylvester Stallone", "Arnold Schwarzenegger"))
        assertEquals(M, r.verdict(facts(actors = listOf("SYLVESTER  STALLONE.", "Talia Shire"))))
        assertEquals(M, r.verdict(facts(actors = listOf("Arnold Schwarzenegger"))))
        assertEquals(NO, r.verdict(facts(actors = listOf("Tom Hanks"))))
        val both = r.copy(allActors = true)
        assertEquals(NO, both.verdict(facts(actors = listOf("Sylvester Stallone"))))
        assertEquals(M, both.verdict(facts(actors = listOf("Arnold Schwarzenegger", "Sylvester Stallone"))))
        // Accents and a known alternative spelling agree; a surname alone matches by last name.
        assertEquals(M, SmartRules(actors = listOf("Renee Zellweger")).verdict(facts(actors = listOf("Renée Zellweger"))))
        assertEquals(M, SmartRules(actors = listOf("Sly Stallone")).verdict(facts(actors = listOf("Sylvester Stallone"))))
        assertEquals(M, SmartRules(actors = listOf("Stallone")).verdict(facts(actors = listOf("Sylvester Stallone"))))
        // A full name never matches someone else with the same surname.
        assertEquals(NO, SmartRules(actors = listOf("Tom Hanks")).verdict(facts(actors = listOf("Colin Hanks"))))
    }

    @Test
    fun unknownIsNotTheSameAsNo() {
        val r = SmartRules(actors = listOf("Tom Hanks"))
        // Not looked up yet: pending. Looked up, provider lists no cast: missing. Neither plays.
        assertEquals(SmartRules.Verdict.PENDING, r.verdict(facts(actors = null, checked = false)))
        assertEquals(SmartRules.Verdict.MISSING, r.verdict(facts(actors = null, checked = true)))
        // A rule that fails for sure wins over an unknown one.
        assertEquals(NO, r.copy(minRating = 8.0).verdict(facts(rating = 6.0, actors = null)))
        // The year comes from details when the title has none.
        val y = SmartRules(decades = listOf(1980))
        assertEquals(SmartRules.Verdict.PENDING, y.verdict(facts(year = null)))
        assertEquals(SmartRules.Verdict.MISSING, y.verdict(facts(year = null, checked = true)))
        // Never infers cast from a title.
        assertEquals(SmartRules.Verdict.PENDING, r.verdict(facts(title = "Tom Hanks Collection: Big", actors = null)))
    }

    @Test
    fun groupsAreOrInsideAndAcross() {
        // Action AND 1980–1999 AND (Stallone OR Schwarzenegger) AND rating >= 6.0
        val r = SmartRules(actors = listOf("Stallone", "Schwarzenegger"), genres = listOf("action"), minYear = 1980, maxYear = 1999, minRating = 6.0)
        val rambo = facts(year = 1982, rating = 6.5, cats = setOf("action"), actors = listOf("Sylvester Stallone"))
        assertEquals(M, r.verdict(rambo))
        assertEquals(NO, r.verdict(rambo.copy(year = 2008)))
        assertEquals(NO, r.verdict(rambo.copy(rating = 5.9)))
        assertEquals(NO, r.verdict(rambo.copy(categoryGenres = setOf("comedy"), detailGenres = setOf("comedy"))))
        assertEquals(M, r.verdict(rambo.copy(categoryGenres = emptySet(), detailGenres = setOf("action", "thriller"))))
        // Two decades: either is enough; a decade or a range: either is enough.
        val eras = SmartRules(decades = listOf(1980, 1990))
        assertTrue(eras.yearAllowed(1984) && eras.yearAllowed(1999))
        assertFalse(eras.yearAllowed(2000))
        assertTrue(SmartRules(decades = listOf(1970), minYear = 2010).yearAllowed(2015))
        assertTrue(SmartRules(maxYear = 1979).yearAllowed(1950))
        assertFalse(SmartRules(maxYear = 1979).yearAllowed(1980))
    }

    @Test
    fun directorsTitleWordsExcludesAndProviders() {
        val r = SmartRules(directors = listOf("Steven Spielberg"), minRating = 7.0)
        assertEquals(M, r.verdict(facts(rating = 8.0, directors = listOf("Steven Spielberg"), actors = listOf("Roy Scheider"))))
        // An actor named like the director isn't the director.
        assertEquals(NO, r.verdict(facts(rating = 8.0, directors = listOf("Ron Howard"), actors = listOf("Steven Spielberg"))))
        val words = SmartRules(keywords = listOf("star wars", "Indiana Jones"))
        assertEquals(M, words.verdict(facts(title = "Star Wars: Return of the Jedi")))
        assertEquals(M, words.verdict(facts(title = "Indiana Jones and the Last Crusade")))
        assertEquals(NO, words.verdict(facts(title = "Starship Troopers")))
        val out = SmartRules(genres = listOf("comedy"), excludeGenres = listOf("horror"), excludeKeywords = listOf("parody"),
            excludeActors = listOf("Adam Sandler"))
        assertEquals(NO, out.verdict(facts(cats = setOf("comedy", "horror"))))
        assertEquals(NO, out.verdict(facts(title = "A Parody Movie", cats = setOf("comedy"))))
        assertEquals(NO, out.verdict(facts(cats = setOf("comedy"), actors = listOf("Adam Sandler"))))
        assertEquals(M, out.verdict(facts(cats = setOf("comedy"), actors = listOf("Steve Martin"))))
        val trex = SmartRules(genres = listOf("comedy"), providers = listOf("abc123"))
        assertEquals(NO, trex.verdict(facts(cats = setOf("comedy"))))
        assertEquals(M, trex.verdict(facts(cats = setOf("comedy"), provider = "abc123", key = "xabc123:4")))
        // Left out of this channel by hand: its own verdict, so the preview can offer it back.
        assertEquals(SmartRules.Verdict.EXCLUDED, trex.withExcluded("xabc123:4", true).verdict(facts(cats = setOf("comedy"), provider = "abc123", key = "xabc123:4")))
        assertEquals(M, trex.withExcluded("xabc123:4", true).withExcluded("xabc123:4", false).verdict(facts(cats = setOf("comedy"), provider = "abc123", key = "xabc123:4")))
    }

    @Test
    fun rulesSaveAndTravelAndANewerVersionPlaysNothing() {
        val r = SmartRules(actors = listOf("Tom Hanks"), genres = listOf("drama"), decades = listOf(1990), minRating = 7.0,
            excluded = listOf("v5", "xabc123:7"), providers = listOf(SmartRules.MAIN), preset = "actor")
        assertEquals(r, SmartRules.fromJson(JSONObject(r.toJson().toString())))
        // Exclusions aren't part of what it plays (an exclusion doesn't restart the channel).
        assertEquals(r.matchSignature, r.copy(excluded = emptyList()).matchSignature)
        assertNotEquals(r.matchSignature, r.copy(minRating = 6.0).matchSignature)
        val newer = JSONObject(r.toJson().toString()).put("v", SmartRules.VERSION + 1).put("mood", "cozy")
        val u = SmartRules.fromJson(newer)!!
        assertTrue(u.unsupported)
        assertEquals(SmartRules.Verdict.NO, u.verdict(facts(actors = listOf("Tom Hanks"))))
        assertFalse(u.isEmpty)
        // Passed on unchanged, so the newer device gets its rules back.
        assertEquals("cozy", u.toJson().optString("mood"))
        // Junk is dropped, not trusted.
        val dirty = SmartRules.fromJson(JSONObject("""{"v":1,"genres":["action","nope"],"decades":[1985,1990],"minRating":42,"excluded":["v1","http://x/y"],"minYear":2005,"maxYear":1990}"""))!!
        assertEquals(listOf("action"), dirty.genres)
        assertEquals(listOf(1990), dirty.decades)
        assertNull(dirty.minRating)
        assertEquals(listOf("v1"), dirty.excluded)
        assertEquals(1990, dirty.minYear)
        assertEquals(2005, dirty.maxYear)
    }

    @Test
    fun smartChannelsInMyChannelsAndOlderApps() {
        val rules = SmartRules(actors = listOf("Tom Hanks"))
        val c = CustomChannel(id = CustomChannel.newId(), name = "Hanks Movies", rules = rules, createdDay = 100)
        assertFalse(c.hasNoSources)
        assertTrue(c.isSmart)
        val back = CustomChannel.fromJson(JSONObject(c.toJson().toString()))!!
        assertEquals(c, back)
        // Changing what it matches starts it over; renaming doesn't.
        assertNotEquals(c.contentKey, c.copy(rules = rules.copy(actors = listOf("Meg Ryan"))).contentKey)
        assertEquals(c.contentKey, c.copy(name = "Tom").contentKey)
        assertEquals(c.contentKey, c.copy(rules = rules.withExcluded("v9", true)).contentKey)
        // An older MKTV reads the same JSON without rules: nothing to play, never everything.
        val old = JSONObject(c.toJson().toString()).apply { remove("rules") }
        val asOld = CustomChannel.fromJson(old)!!
        assertTrue(asOld.hasNoSources)
        // ...and if it sends that back, the rules here stay.
        val merged = CustomChannelStore.upsertFromSync(listOf(c), asOld.copy(name = "Renamed", revision = 5), preferNewer = true)
        assertEquals(rules, merged.single().rules)
        assertEquals("Renamed", merged.single().name)
        // Empty rules can't make a channel.
        assertTrue(c.copy(rules = SmartRules()).hasNoSources)
    }

    @Test
    fun describedInPlainWordsWithASuggestedName() {
        val r = SmartRules(actors = listOf("Sylvester Stallone", "Arnold Schwarzenegger"), genres = listOf("action"),
            decades = listOf(1980, 1990), minRating = 6.0, excludeGenres = listOf("horror"))
        val text = r.describe()
        assertTrue(text, text.startsWith("Movies starring Sylvester Stallone or Arnold Schwarzenegger, in Action, from the 80s or the 90s, rated 6.0 or higher."))
        assertEquals("Movies starring Sylvester Stallone or Arnold Schwarzenegger, in Action, from the 80s or the 90s, rated 6.0 or higher. Leaves out movies Horror.", text)
        assertEquals("Stallone & Schwarzenegger", SmartRules.suggestName(r))
        assertEquals("Spielberg Films", SmartRules.suggestName(SmartRules(directors = listOf("Steven Spielberg"))))
        assertEquals("80s Action", SmartRules.suggestName(SmartRules(genres = listOf("action"), decades = listOf(1980))))
        assertEquals("Highly Rated Movies", SmartRules.suggestName(SmartRules(minRating = 7.5)))
        assertTrue(SmartRules.suggestName(SmartRules(actors = listOf("A Very Long Actor Name Indeed", "Another Long Name Here"))).length <= CustomChannel.MAX_NAME)
        // Every preset is a starting point, never a fixed list.
        for (p in SmartPresets.ALL) assertTrue(p.id, p.rules(2026).excluded.isEmpty())
        assertEquals(2024, SmartPresets.byId("recent")!!.rules(2026).minYear)
    }

    @Test
    fun descriptionsAreReadIntoRules() {
        val y = 2026
        val a = SmartRuleParser.parse("80s and 90s action movies", y)
        assertEquals(listOf(1980, 1990), a.rules.decades)
        assertEquals(listOf("action"), a.rules.genres)
        assertTrue(a.rules.actors.isEmpty())
        val b = SmartRuleParser.parse("Movies starring Tom Hanks", y)
        assertEquals(listOf("Tom Hanks"), b.rules.actors)
        val c = SmartRuleParser.parse("Spielberg movies rated 7 or higher", y) { if (it == "spielberg") MovieDetailsStore.Role.DIRECTOR else null }
        assertEquals(listOf("Spielberg"), c.rules.directors)
        assertEquals(7.0, c.rules.minRating!!, 0.001)
        // Not known yet: read as an actor, and said so.
        val c2 = SmartRuleParser.parse("Spielberg movies", y)
        assertEquals(listOf("Spielberg"), c2.rules.actors)
        assertTrue(c2.notes.isNotEmpty())
        val d = SmartRuleParser.parse("Action movies starring Stallone or Schwarzenegger", y)
        assertEquals(listOf("Stallone", "Schwarzenegger"), d.rules.actors)
        assertFalse(d.rules.allActors)
        assertEquals(listOf("action"), d.rules.genres)
        val e = SmartRuleParser.parse("movies starring tom hanks and meg ryan", y)
        assertEquals(listOf("Tom Hanks", "Meg Ryan"), e.rules.actors)
        assertTrue(e.rules.allActors)
        val f = SmartRuleParser.parse("comedies from 1980 to 1999 rated 6.5+", y)
        assertEquals(1980, f.rules.minYear); assertEquals(1999, f.rules.maxYear)
        assertEquals(6.5, f.rules.minRating!!, 0.001)
        assertEquals(listOf("comedy"), f.rules.genres)
        val g = SmartRuleParser.parse("highly rated horror since 2015", y)
        assertEquals(7.0, g.rules.minRating!!, 0.001)
        assertEquals(2015, g.rules.minYear)
        // Words it can't place are listed, not guessed.
        val h = SmartRuleParser.parse("classic movies with dinosaurs", y)
        assertTrue(h.notes.any { "Classic" in it })
        val i = SmartRuleParser.parse("cozy rainy day films", y)
        assertTrue(i.isEmpty)
        assertTrue(i.notUnderstood.containsAll(listOf("cozy", "rainy", "day")))
        val j = SmartRuleParser.parse("directed by Christopher Nolan", y)
        assertEquals(listOf("Christopher Nolan"), j.rules.directors)
    }

    @Test
    fun detailsAreKeptPerLoginAndLookedUpOnce() {
        val dir = tmp.newFolder()
        val s = MovieDetailsStore(dir)
        s.use("login-a")
        val d = MovieDetailsStore.fromInfo("Sylvester Stallone, Talia Shire, Burt Young", "John G. Avildsen", "Drama / Sport",
            "1976-11-21", "8.1", 500, 2026)
        assertEquals(listOf("Sylvester Stallone", "Talia Shire", "Burt Young"), d.actors)
        assertEquals(setOf("drama"), d.genres)
        assertEquals(1976, d.year)
        s.put("login-a", "v1", d)
        s.put("login-b", "v2", d)
        assertNull("an answer for another login is dropped", s.get("v2"))
        s.put("login-a", "v3", MovieDetailsStore.failed(500))
        assertFalse(s.needsLookup("v1", 500))
        assertFalse("a failure is tried again tomorrow, not today", s.needsLookup("v3", 500))
        assertTrue(s.needsLookup("v3", 501))
        assertTrue(s.needsLookup("v4", 500))
        // A failure never replaces what's known.
        s.put("login-a", "v1", MovieDetailsStore.failed(501))
        assertFalse(s.get("v1")!!.failed)
        s.save()
        val again = MovieDetailsStore(dir).apply { use("login-a") }
        assertEquals(d.copy(rating = 8.1), again.get("v1")!!.copy(rating = 8.1))
        assertEquals(listOf("Sylvester Stallone"), again.searchNames("stal", actors = true, limit = 5).map { it.name })
        assertEquals(listOf("John G. Avildsen"), again.searchNames("avildsen", actors = false, limit = 5).map { it.name })
        assertEquals(MovieDetailsStore.Role.DIRECTOR, again.roleOf("avildsen"))
        assertEquals(MovieDetailsStore.Role.ACTOR, again.roleOf("stallone"))
        assertNull(again.roleOf("nobody"))
        assertTrue(MovieDetailsStore(dir).apply { use("login-b") }.size() == 0)
        // Placeholder cast text is nothing, not a person called "N/A".
        assertTrue(SmartNames.split("N/A").isEmpty())
        assertEquals(listOf("Tom Hanks", "Meg Ryan"), SmartNames.split("Tom Hanks; Meg Ryan | tom hanks"))
    }

    @Test
    fun theCacheStaysBounded() {
        val s = MovieDetailsStore(tmp.newFolder()).apply { use("p") }
        val d = MovieDetailsStore.fromInfo("A B", null, null, null, null, 1, 2026)
        for (i in 0 until MovieDetailsStore.MAX_ENTRIES + 50) s.put("p", "v$i", d)
        assertEquals(MovieDetailsStore.MAX_ENTRIES, s.size())
        assertNull("the oldest go first", s.get("v0"))
        assertNotNull(s.get("v${MovieDetailsStore.MAX_ENTRIES + 49}"))
    }

    @Test
    fun matchListsCountFromTheirDay() {
        val prefs = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSharedPreferences("smart-test", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = CustomChannelStore(prefs)
        val def = CustomChannel(id = CustomChannel.newId(), name = "S", rules = SmartRules(genres = listOf("action")))
        store.saveSmartMatches("p", "1", def, SmartMatches(100, def.contentKey, listOf("v1", "v2"), 2, 0, 0, 0), today = 100)
        store.saveSmartMatches("p", "1", def, SmartMatches(101, def.contentKey, listOf("v1", "v2", "v3"), 3, 0, 0, 0), today = 100)
        val v = store.smartMatches("p", "1", def)
        assertEquals(listOf("v1", "v2"), SmartMatches.on(v, 100)!!.keys)
        assertEquals(listOf("v1", "v2", "v3"), SmartMatches.on(v, 101)!!.keys)
        assertNull(SmartMatches.on(v, 99))
        assertNotEquals(SmartMatches.on(v, 100)!!.token, SmartMatches.on(v, 101)!!.token)
        // Another profile, login or content sees none of it.
        assertTrue(store.smartMatches("p", "2", def).isEmpty())
        assertTrue(store.smartMatches("q", "1", def).isEmpty())
        assertTrue(store.smartMatches("p", "1", def.copy(rules = SmartRules(genres = listOf("comedy")))).isEmpty())
        // Old lists are let go once a newer one has counted for a while.
        for (d in 102L..130L) store.saveSmartMatches("p", "1", def, SmartMatches(d, def.contentKey, listOf("v$d"), 1, 0, 0, 0), today = d)
        assertTrue(store.smartMatches("p", "1", def).size <= 6)
        // Deleting the channel forgets them.
        store.forgetProgress(def.id)
        assertTrue(store.smartMatches("p", "1", def).isEmpty())
    }

    @Test
    fun aLeftOutGenreWaitsForDetails() {
        val r = SmartRules(keywords = listOf("night"), excludeGenres = listOf("horror"))
        fun f(cat: Set<String>, detail: Set<String>?, checked: Boolean) = SmartRules.Facts("v1", "Night Moves", "main", 1975, 7.0, cat, detail, null, null, checked)
        assertEquals(SmartRules.Verdict.PENDING, r.verdict(f(emptySet(), null, false)))
        // Even a genre category isn't enough: it may be a horror film too.
        assertEquals(SmartRules.Verdict.PENDING, r.verdict(f(setOf("thriller"), null, false)))
        assertEquals(SmartRules.Verdict.MATCH, r.verdict(f(setOf("thriller"), setOf("thriller", "drama"), true)))
        assertEquals(SmartRules.Verdict.NO, r.verdict(f(emptySet(), setOf("horror"), true)))
        assertEquals(SmartRules.Verdict.MATCH, r.verdict(f(emptySet(), setOf("drama"), true)))
        // Looked up, and the provider names no genre: nothing to leave it out for.
        assertEquals(SmartRules.Verdict.MATCH, r.verdict(f(emptySet(), null, true)))
    }

    @Test
    fun deselectAllThenTickPlaysOnlyTheTickedOnes() {
        fun f(key: String) = SmartRules.Facts(key, "Night Moves", "main", 1975, 7.0, setOf("thriller"), null, null, null, false)
        val base = SmartRules(genres = listOf("thriller"))
        assertEquals(SmartRules.Verdict.MATCH, base.verdict(f("v1")))
        var r = base.deselectAll()
        assertEquals(SmartRules.Verdict.EXCLUDED, r.verdict(f("v1")))
        r = r.withExcluded("v1", false)
        assertEquals(SmartRules.Verdict.MATCH, r.verdict(f("v1")))
        assertEquals(SmartRules.Verdict.EXCLUDED, r.verdict(f("v2")))
        // Ticking a non-match does not make it match.
        assertEquals(SmartRules.Verdict.NO, r.verdict(f("v1").copy(categoryGenres = setOf("comedy"), detailGenres = setOf("comedy"), detailsChecked = true)))
        // Sent as version 2 (MKTV 8.36/8.37 then play nothing rather than every match), and read back.
        val json = r.toJson()
        assertEquals(2, json.getInt("v"))
        assertEquals(listOf("v1"), SmartRules.fromJson(json)!!.picked)
        assertEquals(emptyList<String>(), SmartRules.fromJson(base.deselectAll().toJson())!!.picked)
        // Picks are hand choices, not content: the schedule start day stays.
        assertEquals(base.matchSignature, r.matchSignature)
        // Without picks it stays version 1.
        assertEquals(1, base.withExcluded("v9", true).toJson().getInt("v"))
        assertEquals(null, r.selectAll().picked)
        assertTrue(r.selectAll().excluded.isEmpty())
        assertTrue(SmartRules.fromJson(JSONObject().put("v", 3))!!.unsupported)
    }
}
