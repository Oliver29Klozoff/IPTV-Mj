package com.iptvapp.support

import android.app.Application
import com.iptvapp.support.DeviceHealth.Kind
import com.iptvapp.support.DeviceHealth.Level
import com.iptvapp.support.DeviceHealth.VersionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Device Center: honest health (never stale as live), quiet alerts, locked mail per purpose. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DeviceHealthTest {
    private val now = 1_800_000_000_000L
    private val h = 3_600_000L
    private val secret = TrustedHelp.newSecret()

    companion object {
        fun report(at: Long, stalls: Int = 0, guideUntil: Long = at + 48 * 3_600_000L, guideAt: Long = at - 3_600_000L,
                   storage: String = "12.0 GB", providerOk: Boolean? = true, channels: Int = 900, internet: Boolean = true) = SupportReport(
            app = "8.48 (686)", device = "NVIDIA SHIELD Android TV", android = "11 (API 30)",
            internet = if (internet) "Wi-Fi, online" else "Wi-Fi, but no internet", internetOk = internet,
            providers = listOf(SupportReport.Provider("Main provider", if (providerOk == false) "20% of channel starts played, 6 channels failed in 24 h" else "98% of channel starts played",
                providerOk, at - 5 * 3_600_000L, guideUntil)),
            channels = channels, guideRefreshedAt = guideAt, guideAutoRefresh = "Every 12 h", guideUntil = guideUntil,
            playback = "Nothing playing", playbackOk = true, stalls24h = stalls, retries24h = 0, storageFree = storage, collectedAt = at)

        fun summary(at: Long, vc: Int = 686, sharing: Boolean = true, r: SupportReport? = report(at)) =
            DeviceHealth.Summary(sharing, vc, if (vc == 686) "8.48" else "8.${vc - 638}", "TV", "NVIDIA SHIELD Android TV", if (sharing) r else null, at)
    }

    @Test
    fun versionStatusComparesWithTheLatestRelease() {
        assertEquals(VersionStatus.UP_TO_DATE, DeviceHealth.versionStatus(686, 686))
        assertEquals(VersionStatus.UPDATE_AVAILABLE, DeviceHealth.versionStatus(680, 686))
        assertEquals(VersionStatus.UNSUPPORTED, DeviceHealth.versionStatus(660, 686))
        assertEquals(VersionStatus.UNKNOWN, DeviceHealth.versionStatus(0, 686))
        assertEquals(VersionStatus.UNKNOWN, DeviceHealth.versionStatus(686, 0))
    }

    @Test
    fun noReportOrSharingOffIsGreyNotHealthy() {
        val none = DeviceHealth.assess(null, now, 686, knownVersionCode = 685)
        assertEquals(Level.GRAY, none.level)
        assertEquals(VersionStatus.UPDATE_AVAILABLE, none.version)
        val off = DeviceHealth.assess(summary(now - h, sharing = false), now, 686)
        assertEquals(Level.GRAY, off.level)
        assertEquals(false, off.sharing)
        assertTrue(off.problems.isEmpty())
    }

    @Test
    fun aReportThatCouldNotBeCollectedIsGreyNotHealthy() {
        val a = DeviceHealth.assess(summary(now - h, r = null), now, 686)
        assertEquals(Level.GRAY, a.level)
        assertFalse(a.fresh)
        assertEquals("Health details couldn't be collected", a.headline)
    }

    @Test
    fun anOldReportIsGreyWithItsAgeAndNeverLive() {
        val at = now - 5 * 24 * h
        val a = DeviceHealth.assess(summary(at, r = report(at, stalls = 30)), now, 686)
        assertEquals(Level.GRAY, a.level)
        assertFalse(a.fresh)
        assertTrue(a.headline.contains("5 days ago"))
        assertTrue(a.problems.any { it.kind == Kind.PLAYBACK })
    }

    @Test
    fun aSleepingTvDoesNotTurnIntoAFault() {
        // Fine when it reported; asleep for two days since: still green, judged at report time.
        val at = now - 47 * h
        val a = DeviceHealth.assess(summary(at, r = report(at, guideUntil = at + 30 * h)), now, 686)
        assertEquals(Level.GREEN, a.level)
        assertEquals("No problems reported", a.headline)
    }

    @Test
    fun problemsAreRedOrAmber() {
        val at = now - h
        assertEquals(Level.RED, DeviceHealth.assess(summary(at, r = report(at, stalls = 25)), now, 686).level)
        assertEquals(Level.AMBER, DeviceHealth.assess(summary(at, r = report(at, stalls = 12)), now, 686).level)
        assertEquals(Level.RED, DeviceHealth.assess(summary(at, r = report(at, guideUntil = at - h)), now, 686).level)
        assertEquals(Level.RED, DeviceHealth.assess(summary(at, r = report(at, storage = "0.3 GB")), now, 686).level)
        assertEquals(Level.AMBER, DeviceHealth.assess(summary(at, r = report(at, storage = "1.2 GB")), now, 686).level)
        assertEquals(Level.RED, DeviceHealth.assess(summary(at, r = report(at, providerOk = false)), now, 686).level)
        assertEquals(Level.AMBER, DeviceHealth.assess(summary(at, vc = 683), now, 686).level)
        assertEquals(Level.RED, DeviceHealth.assess(summary(at, vc = 660), now, 686).level)
        assertEquals(Level.GREEN, DeviceHealth.assess(summary(at, r = report(at, providerOk = null)), now, 686).level)
        assertEquals(Level.GREEN, DeviceHealth.assess(summary(at), now, 686).level)
    }

    @Test
    fun aSummaryKeepsOnlyTheReportAndSharingOffSendsNone() {
        val s = summary(now)
        val back = DeviceHealth.Summary.fromJson(s.toJson(), now)
        assertEquals(s, back)
        val off = DeviceHealth.Summary(false, 0, "", "", "", null, now)
        assertFalse(off.toJson().contains("report"))
        assertFalse(off.toJson().contains("SHIELD"))
        assertNull(DeviceHealth.Summary.fromJson("""{"v":2}""", now))
        assertNull(DeviceHealth.Summary.fromJson("nope", now))
    }

    @Test
    fun onlySignificantChangesAreSentEarly() {
        val a = summary(now, r = report(now, stalls = 21, storage = "2.4 GB"))
        assertEquals(DeviceHealth.digest(a), DeviceHealth.digest(summary(now, r = report(now, stalls = 25, storage = "2.9 GB"))))
        assertNotEquals(DeviceHealth.digest(a), DeviceHealth.digest(summary(now, r = report(now, stalls = 45, storage = "2.4 GB"))))
        assertNotEquals(DeviceHealth.digest(a), DeviceHealth.digest(summary(now, r = report(now, stalls = 21, storage = "1.8 GB"))))
        assertNotEquals(DeviceHealth.digest(a), DeviceHealth.digest(summary(now, vc = 687, r = report(now, stalls = 21, storage = "2.4 GB"))))
    }

    // ── alerts ───────────────────────────────────────────────────────────────

    private fun fresh(r: SupportReport, vc: Int = 686) = DeviceHealth.assess(summary(r.collectedAt, vc = vc, r = r), now, 686)

    @Test
    fun aProblemIsToldOnceUntilItClearsOrGetsWorse() {
        val p = DeviceHealth.AlertPrefs()
        val bad = fresh(report(now - h, guideUntil = now - 2 * h))
        val (first, keep) = DeviceHealth.alerts(emptySet(), bad, p, 12)
        assertEquals(listOf(Kind.GUIDE), first.map { it.kind })
        val (again, keep2) = DeviceHealth.alerts(keep, bad, p, 13)
        assertTrue(again.isEmpty())
        val (_, cleared) = DeviceHealth.alerts(keep2, fresh(report(now - h)), p, 14)
        assertTrue(cleared.isEmpty())
        assertEquals(1, DeviceHealth.alerts(cleared, bad, p, 15).first.size)
        // Amber to red is worse: told again.
        val amber = fresh(report(now - h, stalls = 12))
        val (warnTold, k) = DeviceHealth.alerts(emptySet(), amber, p.copy(problemsOnly = false), 12)
        assertEquals(1, warnTold.size)
        assertEquals(1, DeviceHealth.alerts(k, fresh(report(now - h, stalls = 30)), p, 12).first.size)
    }

    @Test
    fun aProblemThatEasesIsNotToldAgain() {
        val p = DeviceHealth.AlertPrefs(problemsOnly = false)
        val (_, keep) = DeviceHealth.alerts(emptySet(), fresh(report(now - h, stalls = 30)), p, 12)
        val (eased, keep2) = DeviceHealth.alerts(keep, fresh(report(now - h, stalls = 12)), p, 13)
        assertTrue(eased.isEmpty())
        assertEquals(setOf("PLAYBACK:A"), keep2)
        assertEquals(1, DeviceHealth.alerts(keep2, fresh(report(now - h, stalls = 30)), p, 14).first.size)
    }

    @Test
    fun warningsWaitUnlessAskedForAndOffKindsStaySilent() {
        val amber = fresh(report(now - h, stalls = 12))
        assertTrue(DeviceHealth.alerts(emptySet(), amber, DeviceHealth.AlertPrefs(), 12).first.isEmpty())
        val red = fresh(report(now - h, storage = "0.2 GB"))
        assertTrue(DeviceHealth.alerts(emptySet(), red, DeviceHealth.AlertPrefs(kinds = setOf(Kind.GUIDE)), 12).first.isEmpty())
        assertTrue(DeviceHealth.alerts(emptySet(), fresh(report(now - h), vc = 683), DeviceHealth.AlertPrefs(problemsOnly = false), 12).first.isEmpty())
        assertEquals(1, DeviceHealth.alerts(emptySet(), fresh(report(now - h), vc = 683),
            DeviceHealth.AlertPrefs(kinds = setOf(Kind.VERSION), problemsOnly = false), 12).first.size)
    }

    @Test
    fun quietHoursHoldAlertsUntilTheyEnd() {
        val p = DeviceHealth.AlertPrefs(quietStart = 22, quietEnd = 7)
        assertTrue(DeviceHealth.inQuietHours(p, 23))
        assertTrue(DeviceHealth.inQuietHours(p, 3))
        assertFalse(DeviceHealth.inQuietHours(p, 7))
        assertFalse(DeviceHealth.inQuietHours(DeviceHealth.AlertPrefs(), 3))
        val bad = fresh(report(now - h, stalls = 30))
        val (held, keep) = DeviceHealth.alerts(emptySet(), bad, p, 2)
        assertTrue(held.isEmpty())
        assertTrue(keep.isEmpty())
        assertEquals(1, DeviceHealth.alerts(keep, bad, p, 8).first.size)
    }

    @Test
    fun aStaleOrSharingOffReportNeverAlerts() {
        val old = now - 2 * 24 * h
        val stale = DeviceHealth.assess(summary(old, r = report(old, stalls = 30)), now, 686)
        assertFalse(stale.fresh)
        val (tell, keep) = DeviceHealth.alerts(setOf("PLAYBACK:R"), stale, DeviceHealth.AlertPrefs(), 12)
        assertTrue(tell.isEmpty())
        assertEquals(setOf("PLAYBACK:R"), keep)
        val off = DeviceHealth.assess(summary(now - h, sharing = false), now, 686)
        assertTrue(DeviceHealth.alerts(emptySet(), off, DeviceHealth.AlertPrefs(), 12).first.isEmpty())
    }

    @Test
    fun alertChoicesSurviveSaving() {
        val p = DeviceHealth.AlertPrefs(kinds = setOf(Kind.GUIDE, Kind.VERSION), problemsOnly = false, quietStart = 23, quietEnd = 6)
        assertEquals(p, DeviceHealth.AlertPrefs.fromJson(p.toJson()))
        assertEquals(DeviceHealth.AlertPrefs(), DeviceHealth.AlertPrefs.fromJson("garbage"))
    }

    // ── mail ─────────────────────────────────────────────────────────────────

    @Test
    fun mailOpensOnlyForItsOwnPurposeAndPairing() {
        val m = TrustedHelp.sealMail(secret, TrustedHelp.Purpose.HEALTH, "hello", now)
        assertEquals("hello", TrustedHelp.openMail(secret, TrustedHelp.Purpose.HEALTH, m, now, h))
        assertNull(TrustedHelp.openMail(secret, TrustedHelp.Purpose.TO_PERSON, m, now, h))
        assertNull(TrustedHelp.openMail(secret, TrustedHelp.Purpose.TO_HELPER, m.copy(box = TrustedHelp.box(secret, TrustedHelp.Purpose.TO_HELPER)), now, h))
        assertNull(TrustedHelp.openMail(TrustedHelp.newSecret(), TrustedHelp.Purpose.HEALTH, m, now, h))
    }

    @Test
    fun changedOldOrFutureMailIsRefused() {
        val m = TrustedHelp.sealMail(secret, TrustedHelp.Purpose.HEALTH, "hello", now)
        assertNull(TrustedHelp.openMail(secret, TrustedHelp.Purpose.HEALTH, m.copy(sentAtMs = now + 1), now, h))
        assertNull(TrustedHelp.openMail(secret, TrustedHelp.Purpose.HEALTH, m.copy(id = "ab".repeat(16)), now, h))
        assertNull(TrustedHelp.openMail(secret, TrustedHelp.Purpose.HEALTH, m, now + h + 1, h))
        assertNull(TrustedHelp.openMail(secret, TrustedHelp.Purpose.HEALTH, m, now - 11 * 60_000L, h))
        val flipped = (if (m.cipherHex[0] == '0') "1" else "0") + m.cipherHex.substring(1)
        assertNull(TrustedHelp.openMail(secret, TrustedHelp.Purpose.HEALTH, m.copy(cipherHex = flipped), now, h))
    }

    @Test
    fun boxNamesFitTheRulesAndDifferByPurpose() {
        val hex64 = Regex("^[0-9a-f]{64}$")
        val boxes = TrustedHelp.Purpose.entries.map { TrustedHelp.box(secret, it) } + TrustedHelp.inbox(secret)
        boxes.forEach { assertTrue(it.matches(hex64)) }
        assertEquals(boxes.size, boxes.toSet().size)
        assertTrue(TrustedHelp.healthItemId(secret).matches(Regex("^[0-9a-f]{32}$")))
        assertEquals(TrustedHelp.healthItemId(secret), TrustedHelp.healthItemId(secret))
        assertNotEquals(TrustedHelp.healthItemId(secret), TrustedHelp.healthItemId(TrustedHelp.newSecret()))
    }

    @Test
    fun messagesOnlyTravelTheirOwnWay() {
        val help = DeviceHealth.Message(DeviceHealth.MessageKind.HELP, "", "ab".repeat(8))
        assertEquals(help, DeviceHealth.Message.fromJson(help.toJson(), toPerson = true))
        assertNull(DeviceHealth.Message.fromJson(help.toJson(), toPerson = false))
        val no = DeviceHealth.Message(DeviceHealth.MessageKind.DECLINED, "", "cd".repeat(8))
        assertNull(DeviceHealth.Message.fromJson(no.toJson(), toPerson = true))
        assertEquals(no, DeviceHealth.Message.fromJson(no.toJson(), toPerson = false))
        assertNull(DeviceHealth.Message.fromJson(DeviceHealth.Message(DeviceHealth.MessageKind.TIP, "x", "not-hex").toJson(), toPerson = true))
        val long = DeviceHealth.Message(DeviceHealth.MessageKind.TIP, "y".repeat(1000), "ef".repeat(8))
        assertTrue(DeviceHealth.Message.fromJson(long.toJson(), toPerson = true)!!.text.length <= DeviceHealth.MAX_TIP)
        assertEquals(DeviceHealth.HELP_REQUEST_MS, DeviceHealth.lifetime(DeviceHealth.MessageKind.HELP))
    }

    // ── list, pairs and history ──────────────────────────────────────────────

    private fun pair(label: String, group: String = "", fav: Boolean = false, vc: Int = 686) =
        TrustedHelp.Pair(TrustedHelp.newSecret(), label, true, now, model = "Model", deviceType = "TV", versionCode = vc, group = group, favorite = fav)

    @Test
    fun devicesSortFilterAndSearch() {
        val ok = DeviceHealth.Row(pair("Bravo", "Family"), DeviceHealth.assess(summary(now - h), now, 686))
        val bad = DeviceHealth.Row(pair("Charlie", "Friends", vc = 680), DeviceHealth.assess(summary(now - 2 * h, vc = 680, r = report(now - 2 * h, stalls = 30)), now, 686))
        val gone = DeviceHealth.Row(pair("Alpha"), DeviceHealth.assess(null, now, 686))
        val fav = DeviceHealth.Row(pair("Zulu", fav = true), DeviceHealth.assess(summary(now - 3 * h), now, 686), pendingHelpAtMs = now - 60_000L)
        val all = listOf(ok, bad, gone, fav)
        assertEquals(listOf("Zulu", "Alpha", "Bravo", "Charlie"), DeviceHealth.arrange(all, "", DeviceHealth.Show.ALL, null, DeviceHealth.Sort.NAME).map { it.pair.label })
        assertEquals(listOf("Zulu", "Charlie", "Alpha", "Bravo"), DeviceHealth.arrange(all, "", DeviceHealth.Show.ALL, null, DeviceHealth.Sort.HEALTH).map { it.pair.label })
        assertEquals(listOf("Zulu", "Charlie"), DeviceHealth.arrange(all, "", DeviceHealth.Show.ATTENTION, null, DeviceHealth.Sort.NAME).map { it.pair.label })
        assertEquals(listOf("Charlie"), DeviceHealth.arrange(all, "friend", DeviceHealth.Show.ALL, null, DeviceHealth.Sort.NAME).map { it.pair.label })
        assertEquals(listOf("Bravo"), DeviceHealth.arrange(all, "", DeviceHealth.Show.ALL, "Family", DeviceHealth.Sort.NAME).map { it.pair.label })
        assertEquals(listOf("Zulu"), DeviceHealth.arrange(all, "", DeviceHealth.Show.FAVORITES, null, DeviceHealth.Sort.NAME).map { it.pair.label })
        assertEquals(listOf("Zulu", "Bravo", "Charlie", "Alpha"), DeviceHealth.arrange(all, "", DeviceHealth.Show.ALL, null, DeviceHealth.Sort.REPORT).map { it.pair.label })
        val c = DeviceHealth.counts(all)
        assertEquals(DeviceHealth.Counts(total = 4, healthy = 2, attention = 1, updates = 1, pendingHelp = 1), c)
    }

    @Test
    fun oldSavedPairingsStillLoadAndNewFieldsStayLocal() {
        val old = """[{"s":"${secret}","l":"Grandma","h":true,"at":5}]"""
        val p = TrustedHelp.fromJson(old).single()
        assertEquals("", p.group)
        assertFalse(p.favorite)
        assertFalse(p.shareHealth)
        val full = p.copy(group = "Dad's House", favorite = true, model = "AFTKA", deviceType = "TV", versionCode = 686)
        assertEquals(full, TrustedHelp.fromJson(TrustedHelp.toJson(listOf(full))).single())
    }

    @Test
    fun historyKeepsWordsOnlyAndIsCapped() {
        var list = emptyList<DeviceHealth.HistoryEntry>()
        repeat(DeviceHealth.MAX_HISTORY + 5) { i ->
            list = DeviceHealth.addHistory(list, DeviceHealth.HistoryEntry("id$i", "TV", now + i, "Guide problems", listOf("Guide refreshed"), "Ended"))
        }
        assertEquals(DeviceHealth.MAX_HISTORY, list.size)
        assertEquals("id${DeviceHealth.MAX_HISTORY + 4}", list.first().id)
        val back = DeviceHealth.historyFromJson(DeviceHealth.historyToJson(list.take(2)))
        assertEquals(list.take(2), back)
        val tied = list.first().copy(inbox = TrustedHelp.inbox(secret))
        assertEquals(tied, DeviceHealth.historyFromJson(DeviceHealth.historyToJson(listOf(tied))).single())
        assertTrue(DeviceHealth.historyFromJson("[{}]").isEmpty())
        assertEquals("Guide problems", DeviceHealth.category(report(now, guideUntil = now - h), now))
        assertEquals("General help", DeviceHealth.category(null, now))
    }
}
