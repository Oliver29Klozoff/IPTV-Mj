package com.iptvapp.data.moviechannels

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** My Channels' rules that need no database: identity, saving, editing, order and duplicates. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CustomChannelRulesTest {

    private fun channel(vararg picks: String, order: CustomChannel.Order = CustomChannel.Order.SHUFFLE) =
        CustomChannel(id = "c:11111111-2222-3333-4444-555555555555", name = "Friday Night", picks = picks.toList(), order = order, createdDay = 20_000L)

    // ---- Identity ----

    @Test
    fun idsAreUniqueAndNeverLookLikeABuiltInKey() {
        val ids = (1..200).map { CustomChannel.newId() }
        assertEquals(200, ids.toSet().size)
        assertTrue(ids.all { CustomChannel.isCustomKey(it) })
        for (builtIn in listOf("g:action", "v:10", "s:20", MovieGenres.CHRISTMAS_CLASSICS_KEY, "g:christmas-classics-2")) {
            assertFalse(builtIn, CustomChannel.isCustomKey(builtIn))
        }
    }

    @Test
    fun myChannelsAreNumberedAfterTheBuiltInOnesWithoutMovingThem() {
        assertEquals(1001, CustomChannel.firstNumber(0))
        assertEquals(1001, CustomChannel.firstNumber(999))
        assertEquals(2001, CustomChannel.firstNumber(1000))
        val defs = listOf(channel("v1"), channel("v2").copy(id = "c:aaaaaaaa-0000-0000-0000-000000000000", name = "Two"))
        val list = MovieChannels.customChannels(defs, builtInCount = 42)
        assertEquals(listOf(1001, 1002), list.map { it.number })
        assertEquals(defs.map { it.id }, list.map { it.key })
        assertTrue(list.all { it.kind == MovieChannels.Kind.CUSTOM && it.custom != null })
    }

    // ---- Saving ----

    @Test
    fun aChannelSurvivesSavingAndReading() {
        val c = channel("v1", "s7", "v2").copy(categoryIds = listOf("10", "11"), favorites = true, titleMatch = "Star Wars",
            order = CustomChannel.Order.IN_ORDER, color = CustomChannel.COLORS[3], icon = CustomChannel.ICONS[4], enabled = false, revision = 5)
        val back = CustomChannel.listFromJson(CustomChannel.listToJson(listOf(c)))
        assertEquals(listOf(c), back)
        // Only ids and rules: no links, no logins.
        val json = c.toJson().toString()
        assertFalse(json.contains("http"))
    }

    @Test
    fun unreadableOrDuplicateEntriesAreLeftOut() {
        val good = channel("v1").toJson()
        val a = JSONArray()
            .put(good)
            .put(JSONObject(good.toString()))               // the same id again
            .put(JSONObject().put("id", "g:action").put("name", "Sneaky")) // not a custom key
            .put(JSONObject().put("id", CustomChannel.newId()).put("name", "   ")) // no name
            .put("not an object")
        val list = CustomChannel.listFromJson(a.toString())
        assertEquals(1, list.size)
        assertEquals(emptyList<CustomChannel>(), CustomChannel.listFromJson("{broken"))
        // Bad picks are dropped, the rest kept; an unknown icon falls back to the first.
        val o = JSONObject(good.toString()).put("picks", JSONArray(listOf("v5", "x9", "s", "s8", "v5"))).put("icon", "<b>")
        val c = CustomChannel.fromJson(o)!!
        assertEquals(listOf("v5", "s8"), c.picks)
        assertEquals(CustomChannel.ICONS[0], c.icon)
    }

    @Test
    fun anEditMakesANewRevisionAndKeepsWhenItWasMade() {
        val saved = listOf(channel("v1").copy(revision = 3))
        val edited = CustomChannelStore.upsert(saved, saved[0].copy(name = "Renamed", revision = 3, createdDay = 99L))
        assertEquals(4, edited[0].revision)
        assertEquals("Renamed", edited[0].name)
        assertEquals(20_000L, edited[0].createdDay)
        // An editor holding an older copy still ends up newer than what's saved.
        val late = CustomChannelStore.upsert(edited, saved[0].copy(name = "Late"))
        assertEquals(5, late[0].revision)
        // A new one goes at the end.
        val other = channel("v2").copy(id = "c:bbbbbbbb-0000-0000-0000-000000000000")
        assertEquals(listOf(saved[0].id, other.id), CustomChannelStore.upsert(saved, other).map { it.id })
    }

    @Test
    fun channelsMoveOnePlaceAndStopAtTheEnds() {
        val a = channel("v1").copy(id = "c:aaaaaaaa-0000-0000-0000-000000000001")
        val b = channel("v1").copy(id = "c:aaaaaaaa-0000-0000-0000-000000000002")
        val c = channel("v1").copy(id = "c:aaaaaaaa-0000-0000-0000-000000000003")
        val list = listOf(a, b, c)
        assertEquals(listOf(b, a, c), CustomChannelStore.move(list, b.id, -1))
        assertEquals(list, CustomChannelStore.move(list, a.id, -1))
        assertEquals(list, CustomChannelStore.move(list, c.id, 1))
        assertEquals(list, CustomChannelStore.move(list, "c:missing", 1))
    }

    // ---- Choosing content ----

    @Test
    fun tickingAddsAndUntickingRemovesWithinTheLimits() {
        var c = channel()
        c = (CustomChannelEdits.togglePick(c, "v5") as CustomChannelEdits.Result.Ok).channel
        c = (CustomChannelEdits.togglePick(c, "s7") as CustomChannelEdits.Result.Ok).channel
        assertEquals(listOf("v5", "s7"), c.picks)
        assertEquals(listOf(5), c.movieIds)
        assertEquals(listOf(7), c.seriesIds)
        c = (CustomChannelEdits.togglePick(c, "v5") as CustomChannelEdits.Result.Ok).channel
        assertEquals(listOf("s7"), c.picks)
        assertTrue(CustomChannelEdits.togglePick(c, "nonsense") is CustomChannelEdits.Result.Refused)

        val fullOfSeries = channel(*(1..CustomChannel.MAX_SERIES).map { "s$it" }.toTypedArray())
        assertTrue(CustomChannelEdits.togglePick(fullOfSeries, "s999") is CustomChannelEdits.Result.Refused)
        assertTrue(CustomChannelEdits.togglePick(fullOfSeries, "v1") is CustomChannelEdits.Result.Ok)

        var cats = channel()
        cats = (CustomChannelEdits.toggleCategory(cats, "10") as CustomChannelEdits.Result.Ok).channel
        assertEquals(listOf("10"), cats.categoryIds)
        cats = (CustomChannelEdits.toggleCategory(cats, "10") as CustomChannelEdits.Result.Ok).channel
        assertTrue(cats.categoryIds.isEmpty())
    }

    @Test
    fun anEmptyChannelCantBeMade() {
        assertTrue(channel().hasNoSources)
        assertTrue(channel().copy(titleMatch = "   ").hasNoSources)
        assertFalse(channel().copy(favorites = true).hasNoSources)
        assertFalse(channel().copy(titleMatch = "Rocky").hasNoSources)
        assertFalse(channel("v1").hasNoSources)
        assertEquals("Nothing chosen yet.", CustomChannelEdits.chosenSummary(channel()))
        assertTrue(CustomChannelEdits.previewSummary(MovieChannels.Preview(0, 0, emptyList()), CustomChannel.Order.SHUFFLE).startsWith("Nothing to play yet"))
    }

    @Test
    fun picksMoveInTheUsersOrder() {
        val c = channel("v1", "v2", "s3")
        assertEquals(listOf("v1", "s3", "v2"), CustomChannelEdits.movePick(c, "s3", -1).picks)
        assertEquals(c, CustomChannelEdits.movePick(c, "v1", -1))
        assertEquals(c, CustomChannelEdits.movePick(c, "s3", 1))
    }

    @Test
    fun namesAreTidiedAndRequired() {
        assertNull(CustomChannelEdits.nameOrNull("   "))
        assertEquals("Friday Night Action", CustomChannelEdits.nameOrNull("  Friday \n Night   Action "))
        assertEquals(CustomChannel.MAX_NAME, CustomChannel.cleanName("x".repeat(80)).length)
        assertEquals("Give your channel a name.", CustomChannelEdits.nameProblem(""))
    }

    // ---- Duplicates ----

    @Test
    fun hdAnd4kCopiesOfAFilmPlayOnce() {
        data class M(val id: Int, val name: String)
        val films = listOf(M(1, "EN - Die Hard (1988)"), M(2, "Die Hard (1988) [4K]"), M(3, "Heat"), M(1, "EN - Die Hard (1988)"), M(4, "Die Hard 2 (1990)"))
        assertEquals(listOf(1, 3, 4), CustomChannel.distinctFilms(films, { it.name }, { it.id }).map { it.id })
    }

    // ---- Order ----

    @Test
    fun aShuffledDayIsTheSameEverywhereAndChangesDaily() {
        val entries = (1..40).map { CustomChannel.Companion.Entry.Movie(it) }
        val c = channel()
        val today = CustomChannel.arrange(entries, c, 20_100L)
        assertEquals(today, CustomChannel.arrange(entries.reversed(), c, 20_100L))
        assertNotEquals(today, CustomChannel.arrange(entries, c, 20_101L))
        assertEquals(entries.toSet(), today.toSet())
        // Another channel with the same films has its own mix.
        assertNotEquals(today, CustomChannel.arrange(entries, c.copy(id = "c:99999999-0000-0000-0000-000000000000"), 20_100L))
    }

    @Test
    fun inOrderKeepsTheUsersOrderAndALongGapIsEstimated() {
        val entries = (1..30).map { CustomChannel.Companion.Entry.Movie(it) }
        val c = channel(order = CustomChannel.Order.IN_ORDER)
        // Where a day starts comes from the day before (CustomProgress), not from the arrangement.
        assertEquals(entries, CustomChannel.arrange(entries, c, c.createdDay + 5))
        // Not opened for a long while: moved on by an estimate (12 two-hour films a day).
        val p = CustomChannel.estimateProgress(CustomProgress(3, mapOf(7 to 2)), days = 2, entries = entries,
            episodeSecs = emptyMap(), marathon = 6, order = CustomChannel.Order.IN_ORDER)
        assertEquals(3 + 2 * CustomChannel.IN_ORDER_PER_DAY, p.entry)
        assertEquals(mapOf(7 to 2), p.cursors)
        assertEquals(CustomProgress.START, CustomChannel.estimateProgress(CustomProgress.START, 0, entries, emptyMap(), 6, CustomChannel.Order.IN_ORDER))
        // Saved and read back.
        assertEquals(CustomProgress(4, mapOf(7 to 9, 8 to 0)), CustomProgress.fromJson(CustomProgress(4, mapOf(7 to 9, 8 to 0)).toJson()))
    }

    @Test
    fun aNewNameKeepsWhereTheChannelIsButNewContentStartsOver() {
        val held = channel("v1", "v2").copy(createdDay = 100L)
        assertEquals(held.contentKey, held.copy(name = "Renamed", color = CustomChannel.COLORS[2]).contentKey)
        assertTrue(held.contentKey != held.copy(picks = listOf("v2", "v1")).contentKey)
        assertTrue(held.contentKey != held.copy(order = CustomChannel.Order.IN_ORDER).contentKey)
        val renamed = CustomChannelStore.upsert(listOf(held), held.copy(name = "Renamed", createdDay = 200L)).single()
        assertEquals(100L, renamed.createdDay)
        val refilled = CustomChannelStore.upsert(listOf(held), held.copy(picks = listOf("v3"), createdDay = 200L)).single()
        assertEquals(200L, refilled.createdDay)
    }

    @Test
    fun seriesPickUpWhereTheyLeftOff() {
        // A channel that is one series of 45-minute episodes: 32 a day.
        val perDay = CustomChannel.episodesPerDay(passSec = 6 * 45 * 60L, run = 6)
        assertEquals(32, perDay)
        assertEquals(0, CustomChannel.episodeStart(day = 10, createdDay = 10, episodes = 100, perDay = perDay))
        assertEquals(32, CustomChannel.episodeStart(day = 11, createdDay = 10, episodes = 100, perDay = perDay))
        assertEquals(64 % 50, CustomChannel.episodeStart(day = 12, createdDay = 10, episodes = 50, perDay = perDay))
        assertEquals(1, CustomChannel.episodesPerDay(passSec = 10 * 24 * 3600L, run = 6))
    }

    // ---- Tabs ----

    @Test
    fun myChannelsHaveTheirOwnTabAndStayOutOfGenreTabs() {
        val action = MovieChannels.Channel("g:action", 1, "Action", MovieChannels.Kind.GENRE, "action")
        val mine = MovieChannels.customChannels(listOf(channel("v1").copy(name = "Action Night")), 1).single()
        val all = listOf(action, mine)
        assertEquals(listOf(MovieChannels.MY_CHANNELS, "action"), MovieChannels.tabs(all).map { it.id })
        assertEquals(listOf(mine), MovieChannels.channelsInTab(all, MovieChannels.MY_CHANNELS))
        // Named "Action Night", but not one of the Action genre's channels.
        assertEquals(listOf(action), MovieChannels.channelsInTab(all, "action"))
        assertEquals(all, MovieChannels.channelsInTab(all, null))
        // No custom channels: no My Channels tab, the built-in tabs exactly as before.
        assertEquals(listOf("action"), MovieChannels.tabs(listOf(action)).map { it.id })
        assertEquals(listOf(null, MovieChannels.MY_CHANNELS, "action"), MovieChannelPeek.tabs(all).map { it.id })
    }
}
