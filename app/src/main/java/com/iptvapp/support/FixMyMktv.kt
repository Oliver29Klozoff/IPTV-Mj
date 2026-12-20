package com.iptvapp.support

import org.json.JSONArray
import org.json.JSONObject

/**
 * Fix My MKTV: what's wrong, which safe repair fits, and whether it worked. Pure: the Android side
 * ([FixMyMktvRunner]) collects [Facts] from the same report Family Support sends, and runs repairs
 * through the same [SupportAction]s, so there is one diagnosis and one set of repairs in MKTV.
 *
 * Nothing here deletes, logs out, changes a setting or an account, or switches what's playing.
 */
object FixMyMktv {
    enum class Status(val label: String, val rank: Int) {
        PROBLEM("Not working", 0), WARN("Needs attention", 1), UNKNOWN("Couldn't check", 2), OK("Working", 3)
    }

    enum class Area(val label: String) {
        INTERNET("Internet"), PROVIDER("TV service"), CHANNELS("Channel list"), GUIDE("TV guide"),
        PLAYBACK("Playback"), STORAGE("Storage"),
    }

    /** The safe repairs. [automatic]: may run by itself when the person turned that on. */
    enum class Repair(val wire: String, val label: String, val doing: String, val automatic: Boolean) {
        RECONNECT_STREAM("reconnect", "Reconnect the channel", "Reconnecting the channel on screen…", false),
        REFRESH_CHANNELS("channels", "Refresh the channel list", "Downloading the channel list again…", true),
        REFRESH_GUIDE("guide", "Refresh the TV guide", "Downloading the TV guide again. This can take a few minutes…", true),
        APPLY_GUIDE_MATCHES("matches", "Fix missing guide listings", "Matching channels to their guide listings…", false);

        companion object { fun fromWire(s: String?) = entries.firstOrNull { it.wire == s } }
    }

    enum class Outcome(val label: String) {
        QUEUED("Waiting to start"), RUNNING("Still working"), SUCCEEDED("Fixed"), FAILED("Didn't fix it"), UNKNOWN("Couldn't tell if it worked")
    }

    /** A provider as checked: [ok] null when it couldn't be checked (a playlist, or no recent playback). */
    data class Provider(val label: String, val ok: Boolean?, val status: String)

    data class Facts(
        val nowMs: Long,
        val internetOk: Boolean,
        val internet: String,
        val providers: List<Provider>,
        /** -1 when the count couldn't be read. */
        val channels: Int,
        /** The main provider's last channel-list download; 0 when unknown. */
        val channelsUpdatedAt: Long,
        val guideRefreshedAt: Long,
        /** When the guide's listings run out; 0 when there are none, -1 when they couldn't be read. */
        val guideUntil: Long,
        /** The full-screen or a home-screen player is showing (see [SupportPlayer]). */
        val playerOnScreen: Boolean,
        val playback: String,
        val playbackOk: Boolean,
        val stalls24h: Int,
        val retries24h: Int,
        /** -1 when unknown. */
        val storageFreeBytes: Long,
        /** Missing guide listings with a safe match ready (EPG Health); -1 when not checked. */
        val safeGuideMatches: Int,
    )

    data class Finding(val area: Area, val status: Status, val title: String, val detail: String, val repair: Repair? = null)

    const val GUIDE_SHORT_MS = 3 * 3_600_000L
    const val GUIDE_OLD_MS = 48 * 3_600_000L
    const val CHANNELS_OLD_MS = 7 * 86_400_000L
    const val STORAGE_LOW = 500_000_000L
    const val STORAGE_WARN = 1_500_000_000L
    const val STALLS_WARN = 5

    /** The provider answered but refused the account (expired, disabled), as opposed to not answering. */
    private fun accountProblem(p: Provider) = p.status.startsWith("Answering")

    fun diagnose(f: Facts): List<Finding> {
        val out = mutableListOf<Finding>()
        val online = f.internetOk
        // Repairs that download need the internet; without it they'd only fail.
        fun net(r: Repair) = if (online) r else null

        out += if (online) Finding(Area.INTERNET, Status.OK, "Connected", f.internet)
        else Finding(Area.INTERNET, Status.PROBLEM, "Not connected to the internet",
            "${f.internet}. Check the Wi-Fi or cable, or restart your router. MKTV can't fix this by itself.")

        if (!online) {
            out += Finding(Area.PROVIDER, Status.UNKNOWN, "Couldn't be checked", "There's no internet, so your TV service can't be reached.")
        } else if (f.providers.isEmpty()) {
            out += Finding(Area.PROVIDER, Status.UNKNOWN, "Couldn't be checked", "No TV service answered the check.")
        } else for (p in f.providers) out += when (p.ok) {
            true -> Finding(Area.PROVIDER, Status.OK, "${p.label}: answering", p.status)
            false -> if (accountProblem(p)) Finding(Area.PROVIDER, Status.PROBLEM, "${p.label}: account problem",
                "${p.status}. Contact whoever sold you the service. MKTV keeps your channels and guide meanwhile.")
            else Finding(Area.PROVIDER, Status.PROBLEM, "${p.label} isn't answering",
                "${p.status}. This is usually on your TV service's side, not your device. MKTV keeps your channels and guide " +
                    "until it answers again.")
            null -> Finding(Area.PROVIDER, Status.UNKNOWN, "${p.label}: couldn't be checked", p.status)
        }
        val accountIssue = f.providers.any { it.ok == false && accountProblem(it) }
        val serviceDown = f.providers.any { it.ok == false && !accountProblem(it) }
        val mayFail = when {
            serviceDown -> " It may not work until your TV service answers again."
            accountIssue -> " It may not work until the TV service account problem is sorted out."
            else -> ""
        }

        out += when {
            f.channels < 0 -> Finding(Area.CHANNELS, Status.UNKNOWN, "Couldn't be read", "The channel list couldn't be read on this device.")
            f.channels == 0 -> Finding(Area.CHANNELS, Status.PROBLEM, "No channels",
                "MKTV has no channels saved. Downloading the list again usually fixes this.$mayFail", net(Repair.REFRESH_CHANNELS))
            f.channelsUpdatedAt > 0 && f.nowMs - f.channelsUpdatedAt > CHANNELS_OLD_MS -> Finding(Area.CHANNELS, Status.WARN,
                "Channel list is ${days(f.nowMs - f.channelsUpdatedAt)} old",
                "${f.channels} channels. New or moved channels show after the list is downloaded again.$mayFail", net(Repair.REFRESH_CHANNELS))
            else -> Finding(Area.CHANNELS, Status.OK, "${f.channels} channels", "The channel list is up to date.")
        }

        out += when {
            f.guideUntil < 0L -> Finding(Area.GUIDE, Status.UNKNOWN, "Couldn't be read", "The TV guide couldn't be read on this device.")
            f.guideUntil == 0L -> Finding(Area.GUIDE, Status.PROBLEM, "No TV guide listings",
                "The guide has nothing to show. Downloading it again usually fixes this.$mayFail", net(Repair.REFRESH_GUIDE))
            f.guideUntil < f.nowMs -> Finding(Area.GUIDE, Status.PROBLEM, "The TV guide has run out",
                "Its listings ended ${ago(f.nowMs - f.guideUntil)} ago. Downloading it again usually fixes this.$mayFail", net(Repair.REFRESH_GUIDE))
            f.guideUntil < f.nowMs + GUIDE_SHORT_MS -> Finding(Area.GUIDE, Status.PROBLEM, "The TV guide runs out soon",
                "Listings end in ${ago(f.guideUntil - f.nowMs)}. Downloading it again adds the next days.$mayFail", net(Repair.REFRESH_GUIDE))
            f.guideRefreshedAt > 0 && f.nowMs - f.guideRefreshedAt > GUIDE_OLD_MS -> Finding(Area.GUIDE, Status.WARN,
                "Guide last refreshed ${days(f.nowMs - f.guideRefreshedAt)} ago",
                "Programme changes since then aren't shown.$mayFail", net(Repair.REFRESH_GUIDE))
            f.safeGuideMatches > 0 -> Finding(Area.GUIDE, Status.WARN,
                "${f.safeGuideMatches} ${if (f.safeGuideMatches == 1) "channel is" else "channels are"} missing listings",
                "MKTV found an exact guide match for ${if (f.safeGuideMatches == 1) "it" else "them"}. Only exact matches are used; " +
                    "you can undo this in Guide Health.", Repair.APPLY_GUIDE_MATCHES)
            else -> Finding(Area.GUIDE, Status.OK, "Listings available", "The guide has listings for the coming hours.")
        }

        out += when {
            f.playerOnScreen && !f.playbackOk -> Finding(Area.PLAYBACK, Status.PROBLEM, "The channel on screen isn't playing",
                "${f.playback}. Reconnecting starts the same channel again.$mayFail", net(Repair.RECONNECT_STREAM))
            f.playerOnScreen -> Finding(Area.PLAYBACK, Status.OK, f.playback,
                "Nothing to fix. A paused or finished video is left as it is.")
            f.stalls24h >= STALLS_WARN -> Finding(Area.PLAYBACK, Status.WARN, "Playback stopped ${f.stalls24h} times in the last day",
                "Usually a slow or busy internet connection, or your TV service. MKTV already reconnects by itself when a " +
                    "channel stops. If only one channel keeps failing, that channel is usually down at the TV service.")
            else -> Finding(Area.PLAYBACK, Status.OK, "No recent problems", "Nothing is playing right now.")
        }

        out += when {
            f.storageFreeBytes < 0 -> Finding(Area.STORAGE, Status.UNKNOWN, "Couldn't be read", "Free space couldn't be read.")
            f.storageFreeBytes < STORAGE_LOW -> Finding(Area.STORAGE, Status.PROBLEM, "Almost out of space",
                "${gb(f.storageFreeBytes)} free. The guide and recordings need space. Delete recordings you've watched, or free " +
                    "space in Android's settings. MKTV never deletes anything by itself.")
            f.storageFreeBytes < STORAGE_WARN -> Finding(Area.STORAGE, Status.WARN, "Space is getting low",
                "${gb(f.storageFreeBytes)} free. Delete recordings you've watched to make room.")
            else -> Finding(Area.STORAGE, Status.OK, "${gb(f.storageFreeBytes)} free", "Enough space.")
        }
        return out
    }

    /** Problems first, then warnings, then what couldn't be checked, then what works. Stable within a level. */
    fun sorted(findings: List<Finding>) = findings.sortedBy { it.status.rank }

    /** The repairs on offer, each once, in the order they should run (channels before the guide). */
    fun repairs(findings: List<Finding>): List<Repair> =
        findings.mapNotNull { it.repair }.distinct().sortedBy { it.ordinal }

    /**
     * Whether [repair] worked, judged on a fresh check ([after]), not on the repair's own word.
     * [actionOk]: what the repair reported (null when it couldn't say). [stillRunning]: it's still going.
     */
    fun verify(repair: Repair, actionOk: Boolean?, stillRunning: Boolean, after: Facts?): Outcome {
        if (stillRunning) return Outcome.RUNNING
        if (after == null) return Outcome.UNKNOWN
        val now = diagnose(after).firstOrNull { it.area == areaOf(repair) }
        return when (repair) {
            Repair.RECONNECT_STREAM -> when {
                actionOk == false -> Outcome.FAILED
                !after.playerOnScreen -> Outcome.UNKNOWN
                after.playback.startsWith("Loading") || after.playback.startsWith("Trying") -> Outcome.RUNNING
                after.playbackOk -> Outcome.SUCCEEDED
                else -> Outcome.FAILED
            }
            Repair.REFRESH_CHANNELS -> when {
                actionOk == false -> Outcome.FAILED
                after.channels > 0 && now?.status != Status.PROBLEM -> if (actionOk == true) Outcome.SUCCEEDED else Outcome.UNKNOWN
                else -> Outcome.FAILED
            }
            Repair.REFRESH_GUIDE -> when {
                actionOk == false -> Outcome.FAILED
                now?.status == Status.PROBLEM -> Outcome.FAILED
                now?.status == Status.UNKNOWN -> Outcome.UNKNOWN
                else -> if (actionOk == true) Outcome.SUCCEEDED else Outcome.UNKNOWN
            }
            Repair.APPLY_GUIDE_MATCHES -> when {
                actionOk == false -> Outcome.FAILED
                after.safeGuideMatches == 0 -> Outcome.SUCCEEDED
                after.safeGuideMatches < 0 -> if (actionOk == true) Outcome.SUCCEEDED else Outcome.UNKNOWN
                else -> Outcome.FAILED
            }
        }
    }

    fun areaOf(r: Repair) = when (r) {
        Repair.RECONNECT_STREAM -> Area.PLAYBACK
        Repair.REFRESH_CHANNELS -> Area.CHANNELS
        Repair.REFRESH_GUIDE, Repair.APPLY_GUIDE_MATCHES -> Area.GUIDE
    }

    /** What to try next when something is still wrong. The last step is always a person. */
    fun nextSteps(findings: List<Finding>): List<String> {
        val bad = findings.filter { it.status == Status.PROBLEM || it.status == Status.WARN }
        val steps = mutableListOf<String>()
        if (bad.any { it.area == Area.INTERNET }) {
            steps += "Restart your router: unplug it for 30 seconds, plug it back in, and wait two minutes."
            steps += "Check that other devices in the house can use the internet."
        }
        val provider = bad.filter { it.area == Area.PROVIDER }
        if (provider.any { it.title.endsWith("isn't answering") }) {
            steps += "Your TV service isn't answering. Wait 30 minutes and try again: it's often busy or down for a while."
        }
        if (provider.isNotEmpty()) {
            steps += "Check that your TV service subscription is paid up. If it keeps happening, contact whoever sold it to you."
        }
        if (bad.any { it.area == Area.PLAYBACK }) steps += "Try another channel. If only one channel fails, that channel is usually down at the TV service."
        if (bad.any { it.area == Area.STORAGE }) steps += "Free some space: delete recordings you've watched."
        steps += "Restart this device: unplug it for 10 seconds, then open MKTV again."
        steps += "Still stuck? Ask ${SupportSession.HELPER_NAME} for help: they can look at MKTV with you."
        return steps
    }

    // ── automatic repairs (opt-in) ───────────────────────────────────────────

    data class Attempt(val lastAt: Long, val failures: Int)

    const val AUTO_BASE_MS = 6 * 3_600_000L
    const val AUTO_MAX_MS = 48 * 3_600_000L
    /** At most one automatic check per this long, whatever happens. */
    const val AUTO_CHECK_GAP_MS = 60 * 60_000L

    /** Waits 6 h after a try, doubling for each one that didn't work, up to 48 h. */
    fun cooldown(failures: Int): Long = (AUTO_BASE_MS shl failures.coerceIn(0, 4)).coerceAtMost(AUTO_MAX_MS)

    /**
     * The one repair to run by itself now, or null. Only clear problems (never a warning), only
     * downloads that keep the old data if they fail, never while recording or while the TV
     * service is known to be failing (it wouldn't work), and each one rests after trying.
     */
    fun autoRepair(findings: List<Finding>, attempts: Map<Repair, Attempt>, nowMs: Long, recording: Boolean): Repair? {
        if (recording) return null
        if (findings.any { it.area == Area.INTERNET && it.status != Status.OK }) return null
        if (findings.any { it.area == Area.PROVIDER && it.status == Status.PROBLEM }) return null
        return findings
            .filter { it.status == Status.PROBLEM }
            .mapNotNull { it.repair }
            .filter { it.automatic }
            .distinct()
            .sortedBy { it.ordinal }
            .firstOrNull { r -> attempts[r].let { a -> a == null || nowMs - a.lastAt >= cooldown(a.failures) } }
    }

    /** After a try: a fix clears the count; a miss adds one (so the next try waits longer). */
    fun record(attempts: Map<Repair, Attempt>, r: Repair, nowMs: Long, outcome: Outcome): Map<Repair, Attempt> {
        val before = attempts[r]?.failures ?: 0
        val failures = when (outcome) {
            Outcome.SUCCEEDED -> 0
            Outcome.FAILED -> before + 1
            else -> before
        }
        return attempts + (r to Attempt(nowMs, failures))
    }

    fun attemptsToJson(a: Map<Repair, Attempt>): String = JSONObject().apply {
        a.forEach { (r, v) -> put(r.wire, JSONObject().put("at", v.lastAt).put("f", v.failures)) }
    }.toString()

    fun attemptsFromJson(s: String?): Map<Repair, Attempt> = try {
        val o = JSONObject(s ?: "{}")
        o.keys().asSequence().mapNotNull { k ->
            val r = Repair.fromWire(k) ?: return@mapNotNull null
            val v = o.getJSONObject(k)
            r to Attempt(v.optLong("at"), v.optInt("f").coerceAtLeast(0))
        }.toMap()
    } catch (_: Exception) { emptyMap() }

    /** A line of "what MKTV fixed by itself", kept on this device only. */
    data class AutoLog(val atMs: Long, val repair: Repair, val outcome: Outcome)

    const val AUTO_LOG_MAX = 10

    fun logToJson(list: List<AutoLog>): String = JSONArray().apply {
        list.takeLast(AUTO_LOG_MAX).forEach { put(JSONObject().put("at", it.atMs).put("r", it.repair.wire).put("o", it.outcome.name)) }
    }.toString()

    fun logFromJson(s: String?): List<AutoLog> = try {
        val a = JSONArray(s ?: "[]")
        (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            val r = Repair.fromWire(o.optString("r")) ?: return@mapNotNull null
            val out = Outcome.entries.firstOrNull { it.name == o.optString("o") } ?: return@mapNotNull null
            AutoLog(o.optLong("at"), r, out)
        }
    } catch (_: Exception) { emptyList() }

    // ── words ────────────────────────────────────────────────────────────────

    private fun days(ms: Long): String = (ms / 86_400_000L).let { if (it <= 1) "1 day" else "$it days" }

    private fun ago(ms: Long): String = when {
        ms < 3_600_000L -> "${(ms / 60_000L).coerceAtLeast(1)} min"
        ms < 48 * 3_600_000L -> "${ms / 3_600_000L} h"
        else -> days(ms)
    }

    private fun gb(bytes: Long) = "%.1f GB".format(java.util.Locale.US, bytes / 1e9)
}
