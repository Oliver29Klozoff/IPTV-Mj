package com.iptvapp.data.setup

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Easy Transfer's format, preview and apply/undo, without a device (cells are a map here). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SetupEngineTest {

    @get:Rule val tmp = TemporaryFolder()

    private val tagA = "a".repeat(64)
    private val tagB = "b".repeat(64)

    private fun pkg(
        kind: SetupKind = SetupKind.PERSONAL,
        sections: Set<SetupSection> = SetupSection.entries.toSet(),
        settings: Map<String, Any> = emptyMap(),
        favorites: List<FavItem> = emptyList(),
        sourceTv: Boolean = false,
        progress: List<ProgressItem> = emptyList(),
    ) = SetupPackage(
        id = SetupFiles.newId(), kind = kind, name = "Test", createdAtMs = 1L, sourceName = "Phone", sourceTv = sourceTv,
        appVersion = 692, sections = sections, tagKey = if (kind == SetupKind.PERSONAL) SetupTags.FILE else "",
        providers = if (kind == SetupKind.PERSONAL) mapOf(-1 to tagA) else emptyMap(),
        settings = settings, favorites = favorites, progress = progress,
    )

    private fun roundTrip(p: SetupPackage) = SetupCodec.decode(SetupCodec.encode(p).toString())

    private val target = TargetInfo("TV", isTv = false, profileName = "Primary", isPrimaryProfile = true, isKidsProfile = false, hasProvider = true)

    // ── Format ──────────────────────────────────────────────────────────────────

    @Test fun onlyAllowlistedSettingsAreEverRead() {
        val raw = SetupCodec.encode(pkg(settings = mapOf("show_movies" to false))).apply {
            getJSONObject("settings")
                .put("password", "hunter2")
                .put("server_url", "http://provider.example:8080")
                .put("epg_url", "http://guide.example/xmltv.xml")
                .put("trakt_access_token", "tok")
                .put("opensubtitles_api_key", "key")
                .put("community_health_sharing_enabled", true)
                .put("silent_self_update_enabled", true)
                .put("crash_reporting_enabled", true)
                .put("auto_backup_enabled", true)
        }
        val p = SetupCodec.decode(raw.toString())
        assertEquals(mapOf("show_movies" to false), p.settings)
        val again = SetupCodec.encode(p).toString()
        listOf("hunter2", "provider.example", "guide.example", "tok", "key", "health", "silent").forEach {
            assertFalse("$it never written", again.contains(it))
        }
    }

    @Test fun linksHiddenInsideValuesAreRefused() {
        val raw = SetupCodec.encode(pkg()).apply {
            getJSONObject("settings")
                .put("favorite_other_genre_label", "http://evil.example/x")
                .put("home_layout_tv", JSONObject().put("rows", JSONArray().put(JSONObject().put("art", "https://cdn.example/a.png"))).toString())
                .put("preferred_audio_language", "en")
                .put("accent_color", "#FF0000")
                .put("timeshift_minutes", 99_999)
        }
        val p = SetupCodec.decode(raw.toString())
        assertEquals(mapOf("preferred_audio_language" to "en", "accent_color" to "#FF0000"), p.settings)
        assertEquals(3, p.droppedOnRead)
    }

    @Test fun badFilesAreRefusedWhole() {
        fun refused(text: String) = try { SetupCodec.decode(text); false } catch (_: SetupRejected) { true }
        assertTrue(refused("not json"))
        assertTrue(refused("{\"format\":\"something-else\"}"))
        assertTrue(refused(SetupCodec.encode(pkg()).put("minReader", 99).toString()))
        assertTrue(refused(SetupCodec.encode(pkg()).put("id", "../../etc").toString()))
        assertTrue(refused("x".repeat(SetupCodec.MAX_BYTES + 1)))
        val tooMany = SetupCodec.encode(pkg()).put("favorites", JSONArray().apply {
            repeat(SetupCodec.MAX_FAVORITES + 1) { put(JSONObject().put("k", "ch").put("i", it).put("n", "C$it")) }
        })
        assertTrue(refused(tooMany.toString()))
        // A template can't carry anyone's viewing.
        val template = SetupCodec.encode(pkg(kind = SetupKind.TEMPLATE, sections = setOf(SetupSection.APPEARANCE)))
            .put("sections", JSONArray().put("appearance").put("progress"))
        assertTrue(refused(template.toString()))
    }

    @Test fun aTemplateCarriesNoProviderTagsOrProgress() {
        val p = pkg(favorites = listOf(FavItem(FavKind.CHANNEL, tagA, "12", "ESPN")),
            progress = listOf(ProgressItem(ProgressKind.MOVIE, tagA, 5, "Heat", 10_000, 20_000)))
        val t = asTemplate(p)
        assertEquals(SetupKind.TEMPLATE, t.kind)
        assertTrue(t.providers.isEmpty())
        assertTrue(t.favorites.all { it.provider.isEmpty() })
        assertTrue(t.progress.isEmpty())
        assertFalse(SetupSection.PROGRESS in t.sections)
        assertFalse(SetupCodec.encode(t).toString().contains(tagA))
    }

    @Test fun badItemsAreLeftOutAndCounted() {
        val raw = SetupCodec.encode(pkg(favorites = listOf(FavItem(FavKind.CHANNEL, tagA, "1", "Good")))).apply {
            getJSONArray("favorites")
                .put(JSONObject().put("k", "ch").put("i", -5).put("n", "Negative"))
                .put(JSONObject().put("k", "zz").put("i", 1).put("n", "Kind"))
                .put(JSONObject().put("k", "ch").put("i", 2).put("n", "Visit www.evil.example"))
                .put(JSONObject().put("k", "ch").put("i", 3).put("n", "Folder").put("f", "C:\\Users"))
        }
        val p = SetupCodec.decode(raw.toString())
        assertEquals(listOf("Good"), p.favorites.map { it.name })
        assertEquals(4, p.droppedOnRead)
    }

    @Test fun aFileFromAnOlderMktvStillOpens() {
        // An older setup: schema 1 without the fields added later (none yet) and no "app".
        val raw = SetupCodec.encode(pkg(settings = mapOf("show_series" to true))).apply { remove("app"); remove("source") }
        val p = SetupCodec.decode(raw.toString())
        assertEquals(true, p.settings["show_series"])
        assertEquals("another device", p.sourceName)
    }

    // ── Preview ─────────────────────────────────────────────────────────────────

    private fun fav(cell: String, item: FavItem, byName: Boolean = false) = Resolved(item, cell, byName)

    @Test fun favoritesMergeKeepsWhatsHereAndReplaceClearsTheRest() {
        val espn = FavItem(FavKind.CHANNEL, tagA, "12", "ESPN", folder = "Sports", order = 0)
        val cnn = FavItem(FavKind.CHANNEL, tagA, "13", "CNN", order = 1)
        val gone = FavItem(FavKind.CHANNEL, tagB, "99", "Old Channel")
        val r = Resolution(
            favorites = listOf(fav("f:ch:-1:12", espn), fav("f:ch:-1:13", cnn), Resolved(gone, null, why = "no single match by name")),
            currentFavorites = setOf("f:ch:-1:13", "f:ch:-1:50"),
            currentFolders = setOf("Kids"),
        )
        val current = mapOf("f:ch:-1:13" to Cells.favState(null, 4), "f:ch:-1:50" to Cells.favState("Kids", 2), "f:ch:-1:12" to null)
        val p = pkg(sections = setOf(SetupSection.FAVORITES), favorites = listOf(espn, cnn, gone))
        val merge = SetupPlanner.plan(p, target, r, current)
        assertEquals(setOf("f:ch:-1:12", "d:Sports"), merge.changes.keys)
        assertTrue("goes after the favorites here", (merge.changes["f:ch:-1:12"] as JSONObject).optInt("o") > 4)
        val notes = merge.previews.single().notes.joinToString(" ")
        assertTrue(notes.contains("Old Channel"))
        assertTrue(notes.contains("already favorites"))

        val replace = SetupPlanner.plan(p, target, r, current, mapOf(SetupSection.FAVORITES to ImportMode.REPLACE))
        assertTrue("f:ch:-1:50" in replace.changes && replace.changes["f:ch:-1:50"] == null)
        assertEquals(listOf(SetupSection.FAVORITES), replace.replaces)

        val skip = SetupPlanner.plan(p, target, r, current, mapOf(SetupSection.FAVORITES to ImportMode.SKIP))
        assertTrue(skip.changes.isEmpty())
    }

    @Test fun duplicateIdsInASetupLandOnce() {
        val a = FavItem(FavKind.CHANNEL, tagA, "12", "ESPN", order = 0)
        val r = Resolution(favorites = listOf(fav("f:ch:-1:12", a), fav("f:ch:-1:12", a.copy(order = 5))))
        val plan = SetupPlanner.plan(pkg(sections = setOf(SetupSection.FAVORITES)), target, r, mapOf("f:ch:-1:12" to null))
        assertEquals(1, plan.changes.size)
    }

    @Test fun hardwareSettingsStayOnTheirKindOfDevice() {
        val p = pkg(sections = setOf(SetupSection.PLAYBACK), sourceTv = true,
            settings = mapOf("tunneled_playback_enabled" to true, "frame_rate_match" to 2, "subtitles_enabled" to true))
        val plan = SetupPlanner.plan(p, target, Resolution(), emptyMap())
        assertEquals(setOf("p:subtitles_enabled"), plan.changes.keys)
        assertEquals(2, plan.previews.single().notes.size)
        val onTv = SetupPlanner.plan(p, target.copy(isTv = true), Resolution(), emptyMap())
        assertEquals(3, onTv.changes.size)
    }

    @Test fun kidsProfilesAndMissingLoginsAreProtected() {
        val p = pkg(settings = mapOf("show_movies" to true))
        val kids = SetupPlanner.plan(p, target.copy(isKidsProfile = true), Resolution(), emptyMap())
        assertTrue(kids.changes.isEmpty())
        assertTrue(kids.previews.all { it.blocked != null })
        val noLogin = SetupPlanner.plan(p, target.copy(hasProvider = false), Resolution(), emptyMap())
        assertNotNull(noLogin.previews.first { it.section == SetupSection.FAVORITES }.blocked)
        assertNull(noLogin.previews.first { it.section == SetupSection.HOME }.blocked)
        assertTrue("settings still come in", "p:show_movies" in noLogin.changes)
        val notPrimary = SetupPlanner.plan(p, target.copy(isPrimaryProfile = false), Resolution(), emptyMap())
        assertNotNull(notPrimary.previews.first { it.section == SetupSection.NUMBERS }.blocked)
    }

    @Test fun numbersNeverTakeAnotherChannelsNumberUnlessReplacing() {
        val r = Resolution(
            numbers = listOf(Resolved(NumberItem(tagA, 12, "ESPN", 206), "n:12"), Resolved(NumberItem(tagA, 13, "CNN", 300), "n:13")),
            currentNumbers = mapOf(77 to 206, 88 to 500),
        )
        val p = pkg(sections = setOf(SetupSection.NUMBERS))
        val merge = SetupPlanner.plan(p, target, r, emptyMap())
        assertEquals(mapOf<String, Any?>("n:13" to 300), merge.changes)
        val replace = SetupPlanner.plan(p, target, r, emptyMap(), mapOf(SetupSection.NUMBERS to ImportMode.REPLACE))
        assertEquals(206, replace.changes["n:12"])
        assertTrue("n:77" in replace.changes && replace.changes["n:77"] == null)
        // A number the setup doesn't give out goes too: Replace is the whole numbering.
        assertTrue("n:88" in replace.changes && replace.changes["n:88"] == null)
        // Nothing in the setup matched here: Replace leaves this device's numbers alone.
        val none = Resolution(numbers = listOf(Resolved(NumberItem(tagA, 12, "ESPN", 206), null)), currentNumbers = mapOf(88 to 500))
        assertTrue(SetupPlanner.plan(p, target, none, emptyMap(), mapOf(SetupSection.NUMBERS to ImportMode.REPLACE)).changes.isEmpty())
    }

    @Test fun theScreensaverNeverBringsPhotosOrATemplatesPlace() {
        val incoming = com.iptvapp.screensaver.ScreensaverSettings(
            enabled = true, photoSource = com.iptvapp.screensaver.PhotoSource.PERSONAL, channels = listOf(1, 2),
            weatherPlace = com.iptvapp.screensaver.WeatherPlace("Springfield", 40.0, -75.0),
        ).toJson().toString()
        val out = com.iptvapp.screensaver.ScreensaverSettings.fromJson(SetupPlanner.screensaverOut(incoming, SetupKind.TEMPLATE))
        assertEquals(com.iptvapp.screensaver.PhotoSource.ARTWORK, out.photoSource)
        assertNull(out.weatherPlace)
        assertTrue(out.channels.isEmpty())
        val mine = com.iptvapp.screensaver.ScreensaverSettings(photoSource = com.iptvapp.screensaver.PhotoSource.SCENIC, channels = listOf(9),
            weatherPlace = com.iptvapp.screensaver.WeatherPlace("Home", 1.0, 2.0)).toJson().toString()
        val merged = com.iptvapp.screensaver.ScreensaverSettings.fromJson(SetupPlanner.mergeScreensaver(mine, incoming, SetupKind.TEMPLATE))
        assertTrue(merged.enabled)
        assertEquals(com.iptvapp.screensaver.PhotoSource.SCENIC, merged.photoSource)
        assertEquals(listOf(9), merged.channels)
        assertEquals("Home", merged.weatherPlace?.name)
    }

    @Test fun aNumberGivenTwiceInASetupGoesToTheFirstChannelOnly() {
        val r = Resolution(numbers = listOf(Resolved(NumberItem(tagA, 12, "ESPN", 206), "n:12"), Resolved(NumberItem(tagA, 13, "CNN", 206), "n:13")))
        val p = pkg(sections = setOf(SetupSection.NUMBERS))
        for (mode in listOf(ImportMode.MERGE, ImportMode.REPLACE)) {
            val plan = SetupPlanner.plan(p, target, r, emptyMap(), mapOf(SetupSection.NUMBERS to mode))
            assertEquals(mapOf<String, Any?>("n:12" to 206), plan.changes)
            assertTrue(plan.previews.single().notes.any { it.contains("more than one channel") })
        }
    }

    @Test fun replaceRecordsAChannelWhoseNumberGoesToAnother() {
        // CNN (13) has 206 here; the setup gives 206 to ESPN (12) and also, a second time, to CNN.
        val r = Resolution(
            numbers = listOf(Resolved(NumberItem(tagA, 12, "ESPN", 206), "n:12"), Resolved(NumberItem(tagA, 13, "CNN", 206), "n:13")),
            currentNumbers = mapOf(13 to 206),
        )
        val plan = SetupPlanner.plan(pkg(sections = setOf(SetupSection.NUMBERS)), target, r, emptyMap(), mapOf(SetupSection.NUMBERS to ImportMode.REPLACE))
        assertEquals(206, plan.changes["n:12"])
        assertTrue("n:13" in plan.changes && plan.changes["n:13"] == null)
    }

    @Test fun replaceWithNothingMatchedHereEmptiesNothing() {
        fun ch(id: String) = JSONObject().put("id", "c:$id").put("name", id)
        val gone = FavItem(FavKind.CHANNEL, tagB, "99", "Old Channel")
        val r = Resolution(
            favorites = listOf(Resolved(gone, null, why = "no single match by name")),
            currentFavorites = setOf("f:ch:-1:50"),
            myChannels = emptyList(), currentMyChannels = listOf(ch("h1"), ch("h2")), myChannelsLeftOut = listOf("Westerns"),
        )
        val current = mapOf<String, Any?>("f:ch:-1:50" to Cells.favState(null, 2))
        val p = pkg(sections = setOf(SetupSection.FAVORITES, SetupSection.MY_CHANNELS), favorites = listOf(gone)).copy(folders = listOf("Sports"))
        val replace = SetupPlanner.plan(p, target, r, current, mapOf(SetupSection.FAVORITES to ImportMode.REPLACE, SetupSection.MY_CHANNELS to ImportMode.REPLACE))
        assertFalse("f:ch:-1:50" in replace.changes)
        assertFalse("d:Sports" in replace.changes)
        assertFalse("d:Sports" in SetupPlanner.plan(p, target, r, current).changes)
        val mine = replace.changes[Cells.MY_CHANNELS] as? String
        assertTrue(mine == null || JSONArray(mine).length() == 2)
        val notes = replace.previews.flatMap { it.notes }.joinToString(" ")
        assertTrue(notes.contains("favorites were kept"))
        assertTrue(notes.contains("My Channels were kept"))
    }

    @Test fun myChannelsMergeKeepsTheirsAndReplaceAndOverflowAreSaid() {
        fun ch(id: String) = JSONObject().put("id", "c:$id").put("name", id)
        val here = (1..48).map { ch("h$it") }
        val r = Resolution(myChannels = listOf(ch("h1"), ch("n1"), ch("n2"), ch("n3")), currentMyChannels = here, myChannelsLeftOut = listOf("Westerns"))
        val p = pkg(sections = setOf(SetupSection.MY_CHANNELS))
        val merge = SetupPlanner.plan(p, target, r, emptyMap())
        val list = JSONArray(merge.changes[Cells.MY_CHANNELS] as String)
        assertEquals(50, list.length())
        val notes = merge.previews.single().notes.joinToString(" ")
        assertTrue(notes.contains("Westerns"))
        assertTrue(notes.contains("1 didn't fit"))
        assertTrue(notes.contains("already here"))
        val replace = SetupPlanner.plan(p, target, r, emptyMap(), mapOf(SetupSection.MY_CHANNELS to ImportMode.REPLACE))
        assertEquals(4, JSONArray(replace.changes[Cells.MY_CHANNELS] as String).length())
    }

    @Test fun progressOnlyMovesForward() {
        val g = ProgressItem(ProgressKind.MOVIE, tagA, 5, "Heat", 60_000, 120_000, watchedAt = 100)
        val r = Resolution(progress = listOf(Resolved(g, "g:vod:5"), Resolved(g.copy(id = 6), "g:vod:6"), Resolved(g.copy(id = 7), null)))
        val current = mapOf("g:vod:5" to JSONObject().put("w", 90_000).put("d", 120_000).put("at", 200), "g:vod:6" to null)
        val plan = SetupPlanner.plan(pkg(sections = setOf(SetupSection.PROGRESS)), target, r, current)
        assertEquals(setOf("g:vod:6"), plan.changes.keys)
        val template = SetupPlanner.plan(pkg(kind = SetupKind.TEMPLATE, sections = setOf(SetupSection.PROGRESS)), target, r, current)
        assertTrue(template.changes.isEmpty())
    }

    @Test fun aNewerButShorterRecordNeverSetsProgressBack() {
        // Watched further here, but longer ago than the incoming record.
        val g = ProgressItem(ProgressKind.MOVIE, tagA, 5, "Heat", 30_000, 120_000, watchedAt = 900)
        val current = mapOf<String, Any?>("g:vod:5" to JSONObject().put("w", 90_000).put("d", 120_000).put("at", 100))
        val plan = SetupPlanner.plan(pkg(sections = setOf(SetupSection.PROGRESS)), target, Resolution(progress = listOf(Resolved(g, "g:vod:5"))), current)
        assertTrue(plan.changes.isEmpty())
        // Further on but older: it moves forward and keeps the newer time.
        val ahead = g.copy(watchedMs = 100_000, watchedAt = 50)
        val moved = SetupPlanner.plan(pkg(sections = setOf(SetupSection.PROGRESS)), target, Resolution(progress = listOf(Resolved(ahead, "g:vod:5"))), current)
        val w = moved.changes["g:vod:5"] as JSONObject
        assertEquals(100_000L, w.getLong("w"))
        assertEquals(100L, w.getLong("at"))
    }

    @Test fun aCopyNeverUndoesARestartAndANewerOneComesIn() {
        val W = com.iptvapp.data.watch.WatchCodec
        val M = com.iptvapp.data.watch.WatchMerge
        val start = com.iptvapp.data.watch.WatchState.unstamped(90_000, 120_000)
        val restarted = M.viewed(start, 8_000, 120_000, 2_000, "tv")
        val current = mapOf<String, Any?>("g:vod:5" to JSONObject().put("w", 8_000).put("d", 120_000).put("at", 2_000).put("x", W.encode(restarted)))
        fun planned(g: ProgressItem) = SetupPlanner.plan(pkg(sections = setOf(SetupSection.PROGRESS)), target,
            Resolution(progress = listOf(Resolved(g, "g:vod:5"))), current).changes["g:vod:5"] as JSONObject?
        // From before v8.61, or an older viewing: the restart stays, however far along the copy is.
        val old = ProgressItem(ProgressKind.MOVIE, tagA, 5, "Heat", 90_000, 120_000, watchedAt = 9_000)
        assertNull(planned(old))
        assertNull(planned(old.copy(mark = W.encode(M.viewed(start, 110_000, 120_000, 1_000, "phone")))))
        // Watched again since, elsewhere: that comes in, with its record.
        val newer = M.viewed(restarted, 30_000, 120_000, 3_000, "phone")
        val w = planned(old.copy(watchedMs = 30_000, mark = W.encode(newer)))!!
        assertEquals(30_000L, w.getLong("w"))
        assertEquals(newer, W.decode(w.getString("x")))
        // And the mark travels in a setup file, or is dropped when it can't be read.
        val kept = SetupCodec.decode(SetupCodec.encode(pkg(sections = setOf(SetupSection.PROGRESS), progress = listOf(old.copy(mark = W.encode(newer)), old.copy(id = 6, mark = "junk"))))).progress
        assertEquals(listOf(W.encode(newer), null), kept.map { it.mark })
    }

    @Test fun aCombinedListFavoriteRemembersItsList() {
        val p = roundTrip(pkg(favorites = listOf(
            FavItem(FavKind.CHANNEL, tagA, "12", "ESPN"),
            FavItem(FavKind.CHANNEL, tagA, "12", "ESPN", combined = true),
        )))
        assertEquals(listOf(false, true), p.favorites.map { it.combined })
    }

    // ── Apply, undo, recovery ───────────────────────────────────────────────────

    private class MapCells(val m: MutableMap<String, Any?> = HashMap(), var failOn: Set<String> = emptySet(), var crashAfter: Int = -1) : SetupCells {
        var writes = 0
        var fingerprint = "login-1"
        override suspend fun providerFingerprint() = fingerprint
        override suspend fun read(cells: Collection<String>): Map<String, Any?> = cells.associateWith { m[it] }
        override suspend fun write(values: Map<String, Any?>): Set<String> {
            writes++
            var n = 0
            for ((k, v) in values) {
                if (crashAfter >= 0 && n++ >= crashAfter) throw IllegalStateException("app stopped")
                if (k !in failOn) m[k] = v
            }
            return values.keys.filter { it in failOn }.toSet()
        }
    }

    private fun planOf(vararg changes: Pair<String, Any?>) = SetupPlan(
        emptyList(), linkedMapOf(*changes), changes.associate { it.first to SetupSection.HOME },
    )

    private fun store() = RestoreStore(tmp.newFolder())

    @Test fun applyThenUndoPutsBackOnlyWhatItChanged() = runBlocking {
        val cells = MapCells(mutableMapOf("p:show_movies" to true, "p:show_series" to true))
        val store = store()
        val applier = SetupApplier(cells, store)
        val out = applier.apply(planOf("p:show_movies" to false, "p:show_series" to true, "p:show_watching" to false), "Test", "Phone", "pkg1")
        assertEquals("an equal value isn't a change", 2, out.changedCount)
        val point = store.get(out.restoreId!!)!!
        assertEquals(RestorePoint.Status.DONE, point.status)
        assertNotNull(store.appliedBefore("pkg1"))
        // The person changes one of them afterwards.
        cells.m["p:show_watching"] = true
        val first = applier.undo(point.id)!!
        assertEquals(1, first.reverted)
        assertEquals(listOf("p:show_watching"), first.changedSince)
        assertEquals(true, cells.m["p:show_movies"])
        assertEquals("a later edit is kept without a second OK", true, cells.m["p:show_watching"])
        val second = applier.undo(point.id, alsoChangedSince = true)!!
        assertEquals(1, second.reverted)
        assertNull(cells.m["p:show_watching"])
        assertEquals(RestorePoint.Status.UNDONE, store.get(point.id)!!.status)
    }

    @Test fun undoAfterAProviderLoginChangeLeavesProviderItemsAlone() = runBlocking {
        val cells = MapCells(mutableMapOf("p:show_movies" to true))
        val store = store()
        val applier = SetupApplier(cells, store)
        val fav = Cells.favState(null, 0)
        val out = applier.apply(planOf("p:show_movies" to false, "f:ch:-1:12" to fav, "n:12" to 206, "g:vod:5" to JSONObject().put("w", 1)), "Test", "Phone", "pkg9")
        val point = store.get(out.restoreId!!)!!
        assertEquals("login-1", RestorePoint.fromJson(point.toJson())!!.providers)
        // Another provider login: channel 12 there is something else.
        cells.fingerprint = "login-2"
        assertTrue(applier.changedSince(point).isEmpty())
        val r = applier.undo(point.id)!!
        assertEquals(1, r.reverted)
        assertEquals(3, r.providerChanged)
        assertEquals(true, cells.m["p:show_movies"])
        assertNotNull(cells.m["f:ch:-1:12"])
        assertEquals(206, cells.m["n:12"])
        assertEquals(RestorePoint.Status.PARTLY_UNDONE, store.get(point.id)!!.status)
        // Back on the first login, the rest can be undone.
        cells.fingerprint = "login-1"
        assertEquals(3, applier.undo(point.id)!!.reverted)
        assertNull(cells.m["n:12"])
        // An import cut short isn't finished onto another login's channels.
        store.save(point.copy(status = RestorePoint.Status.APPLYING, changes = point.changes.map { RestorePoint.Change(it.cell, it.before, it.wanted) }))
        cells.fingerprint = "login-2"
        applier.resume(point.id)
        assertNull(cells.m["n:12"])
        assertEquals(false, cells.m["p:show_movies"])
    }

    @Test fun aPartialImportSaysWhatFailed() = runBlocking {
        val cells = MapCells(failOn = setOf("p:b"))
        val store = store()
        val out = SetupApplier(cells, store).apply(planOf("p:a" to 1, "p:b" to 2), "Test", "Phone", "pkg2")
        assertEquals(1, out.changedCount)
        assertEquals(1, out.failedCount)
        assertEquals(RestorePoint.Status.PARTIAL, store.get(out.restoreId!!)!!.status)
    }

    @Test fun nothingLandedKeepsNoRestorePoint() = runBlocking {
        val cells = MapCells(failOn = setOf("p:a"))
        val store = store()
        val out = SetupApplier(cells, store).apply(planOf("p:a" to 1), "Test", "Phone", "pkg3")
        assertNull(out.restoreId)
        assertTrue(store.all().isEmpty())
    }

    @Test fun anImportCutShortCanBeRolledBackOrFinished() = runBlocking {
        val cells = MapCells(mutableMapOf("p:a" to 0, "p:b" to 0), crashAfter = 1)
        val store = store()
        val applier = SetupApplier(cells, store)
        try {
            // The write throws half way; reading back still works, as after a restart.
            cells.crashAfter = 1
            applier.apply(planOf("p:a" to 1, "p:b" to 2), "Test", "Phone", "pkg4")
        } catch (_: Exception) {
            fail("apply reports, it doesn't throw")
        }
        // Simulate the process dying before the final save: the restore point says APPLYING.
        val point = store.all().single()
        store.save(point.copy(status = RestorePoint.Status.APPLYING, changes = point.changes.map { RestorePoint.Change(it.cell, it.before, it.wanted) }))
        assertNotNull(store.interrupted())
        cells.crashAfter = -1
        val back = applier.rollBack(point.id)!!
        assertEquals(1, back.reverted)
        assertEquals(0, cells.m["p:a"])
        assertEquals(0, cells.m["p:b"])

        // Again, finished instead.
        store.save(point.copy(status = RestorePoint.Status.APPLYING, changes = point.changes.map { RestorePoint.Change(it.cell, it.before, it.wanted) }))
        val done = applier.resume(point.id)!!
        assertEquals(2, done.changedCount)
        assertEquals(2, cells.m["p:b"])
        assertNull(store.interrupted())
    }

    @Test fun restorePointsAreBounded() = runBlocking {
        val cells = MapCells()
        var now = 1_000_000L
        val store = RestoreStore(tmp.newFolder()) { now }
        val applier = SetupApplier(cells, store) { now }
        repeat(RestoreStore.KEEP + 3) { i -> now += 1_000; applier.apply(planOf("p:x" to i + 1), "Test $i", "Phone", "pkg$i") }
        assertEquals(RestoreStore.KEEP, store.all().size)
        now += RestoreStore.MAX_AGE_MS + 1
        store.prune()
        assertTrue(store.all().isEmpty())
    }

    @Test fun valuesCompareTheWayTheyAreStored() {
        assertTrue(Cells.same(1, 1L))
        assertTrue(Cells.same(1.0, 1))
        assertTrue(Cells.same(JSONObject().put("a", 1).put("b", 2), JSONObject().put("b", 2L).put("a", 1)))
        assertFalse(Cells.same(null, false))
        assertEquals(1.3, SetupBridge.normalize(1.3f))
    }

    @Test fun presetsUseOnlyAllowlistedSettings() {
        for (p in SetupPresets.Preset.entries) {
            val t = SetupPresets.build(p, "MKTV", 692)
            assertEquals(SetupKind.TEMPLATE, t.kind)
            assertTrue(t.settings.isNotEmpty())
            assertTrue(t.settings.keys.all { it in SetupSettings.byKey })
            assertTrue("persona layouts come along", "home_layout_tv" in t.settings)
        }
    }

    @Test fun templatesCanBeRenamedNarrowedDuplicatedAndDeleted() {
        val s = SetupTemplateStore(tmp.newFolder())
        val t = SetupPresets.build(SetupPresets.Preset.SIMPLE_TV, "MKTV", 692)
        assertTrue(s.save(t))
        assertEquals("Grandma's TV", s.rename(t.id, "Grandma's TV")!!.name)
        assertNull("a link isn't a name", s.rename(t.id, "http://x.example"))
        val narrowed = s.keepSections(t.id, setOf(SetupSection.ACCESSIBILITY))!!
        assertEquals(setOf(SetupSection.ACCESSIBILITY), narrowed.sections)
        assertTrue(narrowed.settings.keys.all { SetupSettings.byKey[it]!!.section == SetupSection.ACCESSIBILITY })
        val copy = s.duplicate(t.id)!!
        assertEquals(2, s.all().size)
        assertTrue(s.delete(copy.id))
        assertEquals(1, s.all().size)
        // A personal copy saved as a template loses its tags and progress.
        assertTrue(s.save(pkg(progress = listOf(ProgressItem(ProgressKind.MOVIE, tagA, 1, "X", 1, 2)))))
        assertTrue(s.all().all { it.kind == SetupKind.TEMPLATE && it.progress.isEmpty() && it.providers.isEmpty() })
    }
}
