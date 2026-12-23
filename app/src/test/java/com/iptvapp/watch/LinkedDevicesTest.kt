package com.iptvapp.watch

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.entities.MergedVodEntity
import com.iptvapp.data.local.entities.SeriesEntity
import com.iptvapp.data.local.entities.VodEntity
import com.iptvapp.data.profile.Profile
import com.iptvapp.data.watch.WatchOwner
import com.iptvapp.data.watch.WatchStore
import com.iptvapp.data.watch.WatchTarget
import com.iptvapp.data.watch.WatchWire
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/**
 * Linked devices with the real store, wire formats and databases, and a pretend cloud: each has its
 * own clock, providers and profile. Synthetic titles only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LinkedDevicesTest {
    private val main = "http://panel.test\nann"
    private val other = "http://other.test\nann2"

    /** users/{uid} documents: each device writes its own and reads the one it is paired with. */
    private val cloud = HashMap<String, WatchWire.Cloud>()
    private val open = ArrayList<Device>()
    @After fun close() = open.forEach { it.db.close() }

    private inner class Device(val name: String, var accounts: Map<Int, String> = mapOf(-1 to main), var clock: Long = START) : WatchOwner {
        var profile = Profile.PRIMARY_ID
        val db: IptvDatabase = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), IptvDatabase::class.java)
            .allowMainThreadQueries().build()
        var store = WatchStore(db, this)
        var writes = 0
        val carriedOn = ArrayList<Triple<Int, Int, Int>>()

        init {
            open += this
            runBlocking { catalog() }
        }

        suspend fun catalog() {
            db.vodDao().upsertVod((1..6).map { VodEntity(streamId = it, name = "Movie $it", streamIcon = null, categoryId = "1", rating = null, containerExtension = "mp4", added = null) })
            db.seriesDao().upsertSeries((1..2).map { SeriesEntity(it, "Show $it", null, null, null, null, "1") })
            accounts.keys.filter { it >= 0 }.forEach { s ->
                db.mergedVodDao().upsertAll((1..6).map { MergedVodEntity(serverIndex = s, streamId = it, name = "Other $it", streamIcon = null, serverNickname = "O",
                    categoryId = "1", categoryName = "M", rating = null, containerExtension = "mp4", added = null) })
            }
        }

        override suspend fun profileId() = profile
        override suspend fun accounts() = accounts
        override fun deviceId() = name
        override fun now() = clock
        override suspend fun carryOnWith(seriesId: Int, season: Int, episode: Int) { carriedOn += Triple(seriesId, season, episode) }

        suspend fun watch(t: WatchTarget, minutes: Long) {
            clock += 60_000
            store.saveViewing(store.begin(t), minutes * MIN, LENGTH, clock)
        }
        suspend fun minutes(id: Int) = db.vodDao().getWatchedMs(id)!! / MIN
        suspend fun row() = db.vodDao().getInProgressVodRecent(20).map { it.streamId }
        suspend fun seriesRow() = db.seriesDao().getInProgressSeries().first().map { "${it.series.seriesId}:S${it.lastSeason}E${it.lastEpisode}@${it.lastEpisodeWatchedMs / MIN}" }
        suspend fun episode(series: Int, s: Int, e: Int) = db.episodeWatchedDao().getForSeries(series).firstOrNull { it.season == s && it.episode == e }

        suspend fun push() { cloud[name] = WatchWire(store).toCloud(name) }
        suspend fun pull(from: String): WatchWire.CloudMerged {
            val doc = cloud.getValue(from)
            return WatchWire(store).fromCloud(from, doc.vodProgress, doc.seriesProgress, doc.episodesWatched)
        }

        /** Everything two linked devices must agree on. */
        suspend fun picture(): String {
            val movies = db.vodDao().getUserData().sortedBy { it.streamId }.joinToString { "${it.streamId}=${it.watchedMs}/${it.durationMs}/${it.dismissedFromContinueWatching}" }
            val episodes = db.episodeWatchedDao().getAll().sortedBy { it.seriesId * 10_000 + it.season * 100 + it.episode }
                .joinToString { "${it.seriesId}.${it.season}.${it.episode}=${it.watchedMs}/${it.watchedAt}" }
            val shows = db.seriesDao().getUserData().sortedBy { it.seriesId }.joinToString { "${it.seriesId}:${it.dismissedFromContinueWatching}" }
            return "$movies | $episodes | $shows"
        }

        /** The app was killed: only what is in the database survives. */
        fun restart() { store = WatchStore(db, this) }
    }

    private fun movie(id: Int) = WatchTarget.Movie(-1, id)
    private fun episode(s: Int, e: Int, series: Int = 1) = WatchTarget.Episode(series, s, e)
    private suspend fun sync(vararg d: Device, rounds: Int = 2) = repeat(rounds) { d.forEach { a -> a.push(); d.forEach { b -> if (a !== b) b.pull(a.name) } } }

    // ── The reported problem ─────────────────────────────────────────────────────

    @Test fun aRestartSurvivesTheCloudAndAnOldTabletComingBack() = runBlocking {
        val shield = Device("shield"); val phone = Device("phone"); val tablet = Device("tablet")
        phone.watch(movie(1), 90)
        sync(shield, phone, tablet)
        tablet.push() // goes in a drawer with 90
        shield.clock = phone.clock + 3_600_000
        shield.watch(movie(1), 8)
        repeat(4) { sync(shield, phone, rounds = 1) }
        assertEquals(8L, phone.minutes(1))
        assertEquals(8L, shield.minutes(1))
        // Its library from back then, then the tablet itself, on and pushing.
        phone.pull("tablet"); shield.pull("tablet")
        sync(tablet, phone, shield)
        for (d in listOf(shield, phone, tablet)) assertEquals(d.name, 8L, d.minutes(1))
    }

    @Test fun aClockThatIsWrongDoesntBringTheOldPlaceBack() = runBlocking {
        val phone = Device("phone")
        val box = Device("box", clock = 1_000L) // a car box that starts in 1970
        phone.watch(movie(1), 90)
        sync(phone, box)
        box.watch(movie(1), 8)
        sync(phone, box, rounds = 3)
        assertEquals(8L, phone.minutes(1))
        // A tablet years ahead counts once; the next choice anyone makes is newer again.
        val tablet = Device("tablet", clock = START + 3L * 365 * 86_400_000)
        tablet.watch(movie(1), 70)
        sync(phone, box, tablet)
        assertEquals(70L, phone.minutes(1))
        phone.watch(movie(1), 5)
        sync(phone, box, tablet)
        for (d in listOf(phone, box, tablet)) assertEquals(d.name, 5L, d.minutes(1))
    }

    // ── Rows, episodes, clearing ─────────────────────────────────────────────────

    @Test fun removingFromTheRowStaysAndWatchingAgainBringsItBackEverywhere() = runBlocking {
        val tv = Device("tv"); val phone = Device("phone")
        tv.watch(movie(1), 30); tv.watch(movie(2), 40)
        sync(tv, phone)
        assertEquals(setOf(1, 2), phone.row().toSet())
        phone.clock += 600_000
        phone.store.removeFromRow(movie(1))
        sync(tv, phone, rounds = 3)
        assertEquals(listOf(2), tv.row())
        assertEquals("the place is kept", 30L, tv.minutes(1))
        tv.clock = phone.clock + 60_000
        tv.watch(movie(1), 31)
        sync(tv, phone)
        assertEquals(setOf(1, 2), phone.row().toSet())
    }

    @Test fun aRemovedSeriesStaysOutUntilAnyEpisodeIsWatchedAgain() = runBlocking {
        val tv = Device("tv"); val phone = Device("phone")
        tv.watch(episode(1, 1), 20)
        sync(tv, phone)
        assertEquals(listOf("1:S1E1@20"), phone.seriesRow())
        phone.clock += 600_000
        phone.store.removeFromRow(WatchTarget.Series(1))
        sync(tv, phone, rounds = 3)
        assertEquals(emptyList<String>(), tv.seriesRow())
        tv.clock = phone.clock + 60_000
        tv.watch(episode(1, 2), 5)
        sync(tv, phone)
        assertEquals(listOf("1:S1E2@5"), phone.seriesRow())
        assertEquals("the TV home screen carries on there too", Triple(1, 1, 2), phone.carriedOn.last())
    }

    @Test fun goingBackToAnEarlierEpisodeIsWhereTheOtherDeviceCarriesOn() = runBlocking {
        val tv = Device("tv"); val phone = Device("phone")
        tv.watch(episode(1, 1), 50); tv.watch(episode(1, 2), 20)
        sync(tv, phone)
        tv.watch(episode(1, 1), 3)
        assertEquals(listOf("1:S1E1@3"), tv.seriesRow())
        sync(tv, phone)
        assertEquals(listOf("1:S1E1@3"), phone.seriesRow())
        assertEquals("the other one keeps its place", 20 * MIN, phone.episode(1, 1, 2)!!.watchedMs)
    }

    @Test fun markingAnEpisodeUnwatchedLeavesTheOthersAlone() = runBlocking {
        val tv = Device("tv"); val phone = Device("phone")
        for (e in 1..3) tv.watch(episode(1, e), 118)
        sync(tv, phone)
        phone.clock += 600_000
        phone.store.clear(episode(1, 2))
        sync(tv, phone, rounds = 3)
        for (d in listOf(tv, phone)) {
            assertNull(d.episode(1, 1, 2))
            assertEquals(118 * MIN, d.episode(1, 1, 1)!!.watchedMs)
            assertEquals(118 * MIN, d.episode(1, 1, 3)!!.watchedMs)
        }
    }

    @Test fun clearedProgressStaysClearedAgainstAnOldLibrary() = runBlocking {
        val tv = Device("tv"); val phone = Device("phone")
        tv.watch(movie(3), 60)
        sync(tv, phone)
        val before = cloud.getValue("phone")
        tv.clock += 60_000
        tv.store.clear(movie(3))
        sync(tv, phone)
        cloud["phone"] = before // an old copy of the library turns up again
        tv.pull("phone")
        assertEquals(0L, tv.minutes(3)); assertEquals(0L, phone.minutes(3))
        assertEquals(emptyList<Int>(), phone.row())
    }

    // ── Any order, lost and repeated messages, crashes ───────────────────────────

    @Test fun offlineEditsConvergeWhateverTheOrderAndThenStayPut() = runBlocking {
        for (seed in 0 until 25) {
            val r = Random(seed)
            val d = listOf(Device("a$seed", clock = START), Device("b$seed", clock = START - 40_000), Device("c$seed", clock = START + 5_000_000))
            // An old library on one of them, from before v8.61.
            d[2].db.vodDao().updateWatchProgress(1, 70 * MIN, LENGTH)
            repeat(40) {
                val x = d.random(r)
                val t = if (r.nextBoolean()) movie(r.nextInt(1, 4)) else episode(1, r.nextInt(1, 4))
                when (r.nextInt(10)) {
                    in 0..3 -> x.watch(t, r.nextLong(1, 119))
                    4 -> x.store.clear(t)
                    5 -> x.store.removeFromRow(if (t is WatchTarget.Episode) WatchTarget.Series(1) else t)
                    6 -> x.push()
                    // A pull of whatever is there: possibly long out of date, possibly for the third time.
                    7, 8 -> cloud.keys.filter { it.endsWith("$seed") && it != x.name }.randomOrNull(r)?.let { x.pull(it) }
                    else -> x.restart()
                }
                x.clock += r.nextLong(0, 200_000)
            }
            sync(*d.toTypedArray(), rounds = 3)
            val agreed = d[0].picture()
            for (x in d) assertEquals("seed $seed, ${x.name}", agreed, x.picture())
            // Nothing keeps moving once they agree.
            for (x in d) { x.push(); for (y in d) if (x !== y) assertEquals("seed $seed", 0, y.pull(x.name).changed) }
            assertEquals(agreed, d[1].picture())
            d.forEach { it.db.close(); open.remove(it) }
        }
    }

    // ── Older versions and old libraries ─────────────────────────────────────────

    /** What a device on v8.60 would have in the cloud: no marks, no provider. */
    private fun legacy(movies: Map<Int, Long>, episodes: List<Triple<Int, Int, Long>> = emptyList()) = WatchWire.Cloud(
        movies.entries.associate { it.key.toString() to mapOf<String, Any>("watchedMs" to it.value * MIN, "durationMs" to LENGTH) }, emptyMap(),
        episodes.map { mapOf<String, Any>("seriesId" to 1, "season" to it.first, "episode" to it.second, "watchedAt" to 0L, "watchedMs" to it.third * MIN, "durationMs" to LENGTH) })

    @Test fun aStaleFullLibraryFromAnOlderVersionCantUndoAChoice() = runBlocking {
        val tv = Device("tv")
        cloud["old"] = legacy(mapOf(1 to 90L, 2 to 50L, 3 to 20L, 4 to 60L), listOf(Triple(1, 1, 40L)))
        tv.pull("old")
        assertEquals("a plain library still comes in", listOf(90L, 50L, 20L, 60L), (1..4).map { tv.minutes(it) })
        tv.watch(movie(1), 8)
        tv.clock += 1; tv.store.removeFromRow(movie(2))
        tv.watch(movie(3), 25)
        tv.clock += 1; tv.store.clear(movie(4))
        tv.watch(episode(1, 1), 5)
        repeat(3) { tv.pull("old") }
        assertEquals("restarted", 8L, tv.minutes(1))
        assertFalse("removed", 2 in tv.row())
        assertEquals("cleared", 0L, tv.minutes(4))
        assertEquals("an episode restarted", 5 * MIN, tv.episode(1, 1, 1)!!.watchedMs)
        // Going on normally: an older device that got further still counts, as it did before.
        cloud["old"] = legacy(mapOf(3 to 45L))
        tv.pull("old")
        assertEquals(45L, tv.minutes(3))
    }

    @Test fun anOlderVersionCanStillReadWhatIsSent() = runBlocking {
        val tv = Device("tv", mapOf(-1 to main, 0 to other))
        tv.watch(movie(1), 8); tv.watch(movie(2), 30); tv.clock += 1; tv.store.clear(movie(2)); tv.watch(episode(1, 1), 20)
        tv.watch(WatchTarget.Movie(0, 5), 12)
        tv.clock += 1; tv.store.removeFromRow(WatchTarget.Series(1))
        tv.push()
        val doc = cloud.getValue("tv")
        // v8.60's own reading: numeric keys, watchedMs and durationMs, further than local wins.
        val seen = HashMap<Int, Long>()
        doc.vodProgress.forEach { (k, p) -> val id = k.toIntOrNull() ?: return@forEach
            val w = (p["watchedMs"] as? Number)?.toLong() ?: return@forEach
            if (p["durationMs"] == null) return@forEach
            if (w > 0) seen[id] = w / MIN }
        assertEquals("only the main provider's started movies", mapOf(1 to 8L), seen)
        doc.seriesProgress.forEach { (_, p) -> assertNull("skipped by an older version", p["watchedMs"]) }
        val e = doc.episodesWatched.single()
        assertEquals(20 * MIN, e["watchedMs"]); assertEquals(1, e["season"])
        // The cloud rules: these three stay a map, a map and a list, well inside their sizes.
        assertTrue(doc.vodProgress.size <= 20_000 && doc.seriesProgress.size <= 20_000 && doc.episodesWatched.size <= 20_000)
    }

    // ── Which provider, which profile ────────────────────────────────────────────

    @Test fun providersInAnotherOrderStillMeetTheRightTitles() = runBlocking {
        val tv = Device("tv", mapOf(-1 to main, 0 to other))
        val phone = Device("phone", mapOf(-1 to other, 0 to main))
        tv.watch(movie(1), 33)
        tv.watch(WatchTarget.Movie(0, 2), 44)
        tv.watch(episode(1, 1), 10)
        tv.push()
        val m = phone.pull("tv")
        assertEquals(33L, phone.db.mergedVodDao().getWatchedMs(0, 1)!! / MIN)
        assertEquals("the other provider's movie 2 is the phone's main one", 44L, phone.minutes(2))
        assertEquals("ids of one provider never land on another", 0L, phone.minutes(1))
        assertEquals(0L, phone.db.mergedVodDao().getWatchedMs(0, 2)!!)
        assertTrue("episodes only on the same main provider", phone.db.episodeWatchedDao().getAll().isEmpty())
        assertEquals(1, m.unsure)
    }

    @Test fun aMainProviderMovieInTheProvidersListShowsTheSamePlace() = runBlocking {
        val tv = Device("tv"); val phone = Device("phone")
        for (d in listOf(tv, phone)) d.db.mergedVodDao().upsertAll(listOf(MergedVodEntity(serverIndex = -1, streamId = 1, name = "Movie 1", streamIcon = null, serverNickname = "Main",
            categoryId = "1", categoryName = "M", rating = null, containerExtension = "mp4", added = null)))
        tv.watch(movie(1), 90); tv.watch(movie(1), 8)
        sync(tv, phone)
        for (d in listOf(tv, phone)) {
            assertEquals(8L, d.minutes(1))
            assertEquals(8L, d.db.mergedVodDao().getWatchedMs(-1, 1)!! / MIN)
        }
    }

    @Test fun anUnknownProviderIsLeftAloneAndAMovedOneNeedsTheSameTitle() = runBlocking {
        val tv = Device("tv")
        tv.watch(movie(1), 33); tv.watch(movie(2), 44); tv.watch(episode(1, 1), 9)
        tv.push()
        val stranger = Device("stranger", mapOf(-1 to "http://elsewhere.test\nbob"))
        assertEquals(0, stranger.pull("tv").changed)
        assertEquals(0L, stranger.minutes(1))
        // The same user name at a new address, where id 2 is another movie.
        val moved = Device("moved", mapOf(-1 to "http://new-address.test\nann"))
        moved.db.vodDao().upsertVod(listOf(VodEntity(streamId = 2, name = "Something else", streamIcon = null, categoryId = "1", rating = null, containerExtension = "mp4", added = null)))
        val m = moved.pull("tv")
        assertEquals(33L, moved.minutes(1))
        assertEquals("same id, different title: left alone", 0L, moved.minutes(2))
        assertEquals(9 * MIN, moved.episode(1, 1, 1)!!.watchedMs)
        assertEquals(1, m.unsure)
    }

    @Test fun nothingSentNamesAnAccount() = runBlocking {
        val tv = Device("tv", mapOf(-1 to main, 0 to other))
        tv.watch(movie(1), 33); tv.watch(WatchTarget.Movie(0, 5), 12)
        tv.push()
        val text = cloud.getValue("tv").toString()
        for (secret in listOf("panel.test", "other.test", "ann")) assertFalse(secret, text.contains(secret))
        assertFalse("different in every library", cloud.getValue("tv").vodProgress["_"] == WatchWire(tv.store).toCloud("someone").vodProgress["_"])
    }

    @Test fun aSaveThatLandsAfterAProfileSwitchBelongsToWhoWasWatching() = runBlocking {
        val tv = Device("tv")
        tv.watch(movie(1), 30)
        val base = tv.store.begin(movie(1))
        // Switched: the rows are now Sam's, who never started it.
        tv.profile = "sam"
        tv.db.vodDao().updateWatchProgress(1, 0, 0)
        tv.store.saveViewing(base, 50 * MIN, LENGTH, tv.clock + 60_000)
        assertEquals("Sam's rows are untouched", 0L, tv.minutes(1))
        tv.watch(movie(1), 5)
        // Primary is back with what it had when it left; the late save is shown now.
        tv.profile = Profile.PRIMARY_ID
        tv.db.vodDao().updateWatchProgress(1, 30 * MIN, LENGTH)
        tv.store.showWaiting()
        assertEquals(50L, tv.minutes(1))
    }

    @Test fun whatChangedWhileAnotherProfileWasInShowsWhenItIsBack() = runBlocking {
        val tv = Device("tv"); val phone = Device("phone")
        tv.watch(episode(1, 2), 20); tv.watch(movie(1), 30); tv.watch(movie(2), 40)
        tv.clock += 60_000; tv.store.removeFromRow(movie(1))
        sync(tv, phone)
        phone.clock = tv.clock + 3_600_000
        phone.store.clear(episode(1, 2))
        phone.watch(movie(1), 30) // the same place again, and back in the row
        // The profile was switched in the middle of a sync: it lands for Primary, whose rows are put away.
        val changed = phone.db.watchStateDao().forProfile(Profile.PRIMARY_ID).mapNotNull { r -> r.key()?.let { it to r.state() } }
        tv.profile = "sam"
        tv.store.mergeAll(Profile.PRIMARY_ID, changed)
        assertEquals("Sam's screen is untouched", 20 * MIN, tv.episode(1, 1, 2)!!.watchedMs)
        assertFalse(1 in tv.row())
        tv.profile = Profile.PRIMARY_ID
        // The automatic clean-up put this one away, with no viewing since: it stays away.
        tv.db.vodDao().dismissStaleContinueWatching(tv.clock + 1)
        tv.store.showWaiting()
        assertNull("cleared on the phone", tv.episode(1, 1, 2))
        assertTrue("watched again on the phone", 1 in tv.row())
        assertFalse(2 in tv.row())
    }

    @Test fun anotherProfilesHistoryStaysOnTheDevice() = runBlocking {
        val tv = Device("tv"); val phone = Device("phone")
        tv.profile = "kid"
        tv.watch(movie(1), 30)
        tv.push(); phone.pull("tv")
        assertEquals(0L, phone.minutes(1))
        val payload = JSONObject()
        WatchWire(tv.store).toLocal(payload, mapOf("-1" to "T"), 100_000)
        assertFalse(payload.has("watch") || payload.has("vodProgress"))
        // And a grown-up's history never lands in a profile that is watching.
        phone.watch(movie(2), 70)
        WatchWire(phone.store).toLocal(payload, mapOf("-1" to "T"), 100_000)
        assertEquals(1, payload.getJSONArray("watch").length())
        WatchWire(tv.store).fromLocal(payload, samePrimary = true) { -1 }
        assertEquals(0L, tv.minutes(2))
    }

    // ── Catalogs, accounts, backups, bounds ──────────────────────────────────────

    @Test fun progressForATitleNotInTheCatalogYetWaitsForIt() = runBlocking {
        val tv = Device("tv"); val phone = Device("phone")
        tv.db.vodDao().upsertVod(listOf(VodEntity(streamId = 77, name = "New", streamIcon = null, categoryId = "1", rating = null, containerExtension = "mp4", added = null)))
        tv.watch(movie(77), 12)
        tv.push()
        val m = phone.pull("tv")
        assertEquals(1, m.waiting); assertEquals(0, m.changed)
        phone.db.vodDao().upsertVod(listOf(VodEntity(streamId = 77, name = "New", streamIcon = null, categoryId = "1", rating = null, containerExtension = "mp4", added = null)))
        phone.store.showWaiting()
        assertEquals(12L, phone.minutes(77))
    }

    @Test fun anAccountThatMovedKeepsItsProgressAndAnotherAccountNeverSeesIt() = runBlocking {
        val tv = Device("tv")
        tv.watch(movie(1), 90); tv.watch(movie(1), 8)
        val movedTo = "http://panel2.test\nann"
        tv.store.accountMoved(main, movedTo)
        tv.accounts = mapOf(-1 to movedTo)
        assertTrue(tv.store.begin(movie(1)).state.back)
        // Someone else's login: the lists were cleared for it, and nothing of the old one shows.
        tv.accounts = mapOf(-1 to "http://panel2.test\nzed")
        tv.db.vodDao().updateWatchProgress(1, 0, 0)
        tv.store.showWaiting()
        assertEquals(0L, tv.minutes(1))
        assertTrue(tv.store.known(Profile.PRIMARY_ID).none { it.key.id == 1 })
    }

    @Test fun aBackupPutsThingsBackAndANewerChoiceElsewhereStillWins() = runBlocking {
        val tv = Device("tv"); val phone = Device("phone")
        tv.watch(movie(1), 90); tv.watch(movie(2), 40); tv.watch(episode(1, 1), 20)
        tv.clock += 1; tv.store.removeFromRow(movie(2))
        val backup = JSONObject().also { WatchWire(tv.store).toBackup(it) }
        sync(tv, phone)
        phone.clock = tv.clock + 60_000
        phone.watch(movie(1), 8)
        tv.watch(movie(2), 60)
        WatchWire(tv.store).fromBackup(JSONObject(backup.toString()))
        assertEquals(90L, tv.minutes(1)); assertEquals(40L, tv.minutes(2)); assertFalse(2 in tv.row())
        sync(tv, phone)
        assertEquals("restarted on the phone since", 8L, tv.minutes(1))
        // A backup from before v8.61 has only the plain numbers.
        val old = JSONObject("""{"vodProgress":{"3":{"watchedMs":${70 * MIN},"durationMs":$LENGTH}},"episodesWatched":[{"seriesId":1,"season":1,"episode":4,"watchedAt":9,"watchedMs":0,"durationMs":0}]}""")
        tv.watch(movie(3), 5)
        WatchWire(tv.store).fromBackup(old)
        assertEquals(70L, tv.minutes(3))
        assertEquals(9L, tv.episode(1, 1, 4)!!.watchedAt)
        assertEquals("not in it: left alone", 20 * MIN, tv.episode(1, 1, 1)!!.watchedMs)
    }

    @Test fun aLibraryTooBigForOneDocumentKeepsWhatWasWatchedLast() = runBlocking {
        val tv = Device("tv")
        tv.db.vodDao().upsertVod((1000..5500).map { VodEntity(streamId = it, name = "M$it", streamIcon = null, categoryId = "1", rating = null, containerExtension = "mp4", added = null,
            watchedMs = 10 * MIN, durationMs = LENGTH) })
        tv.watch(movie(5500), 3); tv.watch(movie(1), 8)
        tv.push()
        val doc = cloud.getValue("tv").vodProgress
        assertTrue("bounded: ${doc.size}", doc.toString().length < 700_000)
        assertTrue("1" in doc && "5500" in doc)
        val local = JSONObject()
        WatchWire(tv.store).toLocal(local, mapOf("-1" to "t".repeat(64)), 300_000)
        assertTrue(local.toString().length <= 300_100)
        assertEquals("newest first", 1, local.getJSONArray("watch").getJSONObject(0).getInt("i"))
        // What is remembered per profile is bounded too.
        val keys = (1..WatchStore.KEEP + 600).map { WatchStore.keyOf(movie(100_000 + it), tv.accounts) to com.iptvapp.data.watch.WatchState(positionMs = 1, stamp = it.toLong()) }
        tv.store.mergeAll(Profile.PRIMARY_ID, keys)
        assertEquals(WatchStore.KEEP, tv.db.watchStateDao().count(Profile.PRIMARY_ID))
        assertTrue("the newest stay", tv.store.begin(movie(1)).state.stamp > 0)
    }

    private companion object {
        const val MIN = 60_000L
        const val LENGTH = 120 * MIN
        const val START = 1_790_000_000_000L
    }
}
