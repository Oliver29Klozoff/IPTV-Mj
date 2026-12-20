package com.iptvapp.support

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Device Center (v8.48): what a trusted device shares about its health, and how the helper's
 * phone judges it. Pure JVM apart from org.json, so all of it is unit-tested directly.
 *
 * A summary is only what the device itself observed: the same sanitized [SupportReport] Family
 * Support already shows (no channel or programme names, watch history, provider addresses,
 * usernames, passwords, tokens or stream URLs), built without testing the provider.
 */
object DeviceHealth {
    /** A report older than this is shown grey ("last report …") and never raises an alert. */
    const val STALE_MS = 3 * 24 * 3_600_000L
    /** A report is only fresh enough to notify about for this long. */
    const val ALERT_FRESH_MS = 36 * 3_600_000L
    /** Summaries are kept and accepted for at most this long (the mailbox keeps items 8 days). */
    const val MAX_AGE_MS = 8 * 24 * 3_600_000L
    /** More than this many releases behind is called unsupported. */
    const val SUPPORTED_RELEASES = 10

    enum class Level(val label: String) { GREEN("Healthy"), AMBER("Attention recommended"), RED("Problem reported"), GRAY("No current report") }

    enum class VersionStatus(val label: String) {
        UP_TO_DATE("Up to date"), UPDATE_AVAILABLE("Update available"), UNSUPPORTED("Unsupported older version"), UNKNOWN("Version unknown")
    }

    fun versionStatus(code: Int, latest: Int): VersionStatus = when {
        code <= 0 || latest <= 0 -> VersionStatus.UNKNOWN
        code >= latest -> VersionStatus.UP_TO_DATE
        latest - code > SUPPORTED_RELEASES -> VersionStatus.UNSUPPORTED
        else -> VersionStatus.UPDATE_AVAILABLE
    }

    /** What a device shares. [sharing] false: the person turned sharing off (nothing else is sent). */
    data class Summary(
        val sharing: Boolean,
        val versionCode: Int,
        val versionName: String,
        val deviceType: String,
        val model: String,
        val report: SupportReport?,
        val sentAtMs: Long,
    ) {
        fun toJson(): String = JSONObject().put("v", 1).put("sharing", sharing).put("vc", versionCode)
            .put("vn", versionName).put("type", deviceType).put("model", model).put("at", sentAtMs)
            .apply { if (sharing && report != null) put("report", report.toJson()) }.toString()

        companion object {
            /** Null when it isn't a summary. The sent time comes from the sealed mail, not the body. */
            fun fromJson(json: String, sentAtMs: Long): Summary? = try {
                val o = JSONObject(json)
                if (o.optInt("v") != 1) null else {
                    val sharing = o.optBoolean("sharing")
                    Summary(
                        sharing = sharing,
                        versionCode = o.optInt("vc"),
                        versionName = SupportText.clean(o.optString("vn"), 20),
                        deviceType = SupportText.clean(o.optString("type"), 20),
                        model = SupportText.clean(o.optString("model"), 60),
                        report = if (sharing) o.optJSONObject("report")?.let { SupportReport.fromJson(it) } else null,
                        sentAtMs = sentAtMs,
                    )
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    /** A problem the device reported. [kind] groups them for alerts; [red] is a problem, else a warning. */
    data class Problem(val kind: Kind, val red: Boolean, val text: String) {
        val key: String get() = "${kind.name}:${if (red) "R" else "A"}"
    }

    enum class Kind(val label: String) {
        PLAYBACK("Repeated playback problems"),
        PROVIDER("TV provider connection"),
        GUIDE("Guide problems"),
        CHANNELS("Channel list"),
        INTERNET("Internet"),
        STORAGE("Low storage"),
        VERSION("Older MKTV version"),
    }

    data class Assessment(
        val level: Level,
        val problems: List<Problem>,
        /** Report time, or 0 with none. */
        val reportAtMs: Long,
        val sharing: Boolean?,
        val version: VersionStatus,
        /** Recent enough to notify about. */
        val fresh: Boolean,
        /** One line for the card. */
        val headline: String,
    ) {
        val needsAttention: Boolean get() = level == Level.RED || level == Level.AMBER
    }

    /** "just now", "12 min ago", "5 h ago", "3 days ago"; "never" for 0. */
    fun ago(thenMs: Long, nowMs: Long): String {
        if (thenMs <= 0L) return "never"
        val d = (nowMs - thenMs).coerceAtLeast(0L)
        return when {
            d < 60_000L -> "just now"
            d < 3_600_000L -> "${d / 60_000L} min ago"
            d < 48 * 3_600_000L -> "${d / 3_600_000L} h ago"
            else -> "${d / 86_400_000L} days ago"
        }
    }

    /** Free gigabytes in a report's "12.3 GB", or null. */
    fun freeGb(text: String): Double? = Regex("""([0-9]+(?:\.[0-9]+)?)\s*GB""").find(text)?.groupValues?.get(1)?.toDoubleOrNull()

    /** The problems in [s], judged at the time it was sent (a sleeping TV doesn't get worse). */
    fun problems(s: Summary, latestCode: Int): List<Problem> {
        val out = mutableListOf<Problem>()
        val r = s.report
        val at = s.sentAtMs
        if (r != null) {
            when {
                r.stalls24h >= 20 || r.retries24h >= 20 -> out += Problem(Kind.PLAYBACK, true, "Repeated playback problems: ${r.stalls24h} stalls, ${r.retries24h} retries in 24 h")
                r.stalls24h >= 10 || r.retries24h >= 10 -> out += Problem(Kind.PLAYBACK, false, "Some playback problems: ${r.stalls24h} stalls, ${r.retries24h} retries in 24 h")
            }
            val failing = r.providers.filter { it.ok == false }
            if (failing.isNotEmpty()) out += Problem(Kind.PROVIDER, true, "${failing.joinToString { it.label }}: ${failing.first().status}")
            val guideOut = r.guideUntil in 1 until at
            when {
                r.channels > 0 && r.guideUntil == 0L -> out += Problem(Kind.GUIDE, true, "No guide")
                guideOut -> out += Problem(Kind.GUIDE, true, "The guide had run out")
                r.guideRefreshedAt > 0L && at - r.guideRefreshedAt > 3 * 86_400_000L ->
                    out += Problem(Kind.GUIDE, false, "Guide not refreshed for ${(at - r.guideRefreshedAt) / 86_400_000L} days")
                r.guideUntil > 0L && r.guideUntil < at + 2 * 3_600_000L -> out += Problem(Kind.GUIDE, false, "The guide was about to run out")
            }
            when {
                r.channels == 0 -> out += Problem(Kind.CHANNELS, true, "No channels")
                r.providers.any { it.channelsUpdatedAt in 1 until at - 7 * 86_400_000L } ->
                    out += Problem(Kind.CHANNELS, false, "Channel list not refreshed for over a week")
            }
            if (!r.internetOk) out += Problem(Kind.INTERNET, false, "No internet when it last reported")
            freeGb(r.storageFree)?.let { gb ->
                when {
                    gb < 0.5 -> out += Problem(Kind.STORAGE, true, "Critically low storage: ${r.storageFree} free")
                    gb < 1.5 -> out += Problem(Kind.STORAGE, false, "Storage is getting low: ${r.storageFree} free")
                }
            }
        }
        when (versionStatus(s.versionCode, latestCode)) {
            VersionStatus.UNSUPPORTED -> out += Problem(Kind.VERSION, true, "MKTV ${s.versionName} is a lot older than the latest")
            VersionStatus.UPDATE_AVAILABLE -> out += Problem(Kind.VERSION, false, "MKTV update available")
            else -> {}
        }
        return out
    }

    /**
     * How a device looks right now. No summary, sharing off or a report older than [STALE_MS] is
     * grey; the problems of a stale report are still listed, with its age, never as live.
     */
    fun assess(s: Summary?, nowMs: Long, latestCode: Int, knownVersionCode: Int = 0): Assessment {
        if (s == null) {
            return Assessment(Level.GRAY, emptyList(), 0L, null, versionStatus(knownVersionCode, latestCode), false,
                "Health sharing off or not available")
        }
        if (!s.sharing) {
            return Assessment(Level.GRAY, emptyList(), s.sentAtMs, false, versionStatus(knownVersionCode, latestCode), false,
                "Health sharing is off on this device")
        }
        if (s.report == null) {
            // Sharing is on but the device couldn't gather its details: unknown, never "healthy".
            return Assessment(Level.GRAY, problems(s, latestCode), s.sentAtMs, true, versionStatus(s.versionCode, latestCode), false,
                "Health details couldn't be collected")
        }
        val age = nowMs - s.sentAtMs
        val problems = problems(s, latestCode)
        val version = versionStatus(s.versionCode, latestCode)
        if (age > STALE_MS) {
            return Assessment(Level.GRAY, problems, s.sentAtMs, true, version, false,
                "Offline or asleep: last report ${ago(s.sentAtMs, nowMs)}")
        }
        val level = when {
            problems.any { it.red } -> Level.RED
            problems.isNotEmpty() -> Level.AMBER
            else -> Level.GREEN
        }
        val headline = problems.sortedByDescending { it.red }.firstOrNull()?.text ?: "No problems reported"
        return Assessment(level, problems, s.sentAtMs, true, version, age <= ALERT_FRESH_MS, headline)
    }

    /**
     * What makes a summary worth sending before its 12 hours are up: the version, the problems,
     * and coarse steps of the numbers behind them (stalls and retries 0/10/20/40/80+, whole GB
     * free under 4 GB, channels present, internet). Small wobbles don't count: they would only
     * add writes without telling the helper anything new.
     */
    fun digest(s: Summary): String {
        val r = s.report
        fun step(n: Int) = listOf(80, 40, 20, 10).firstOrNull { n >= it } ?: 0
        val parts = mutableListOf("v${s.versionCode}")
        parts += problems(s, 0).map { it.key }.sorted()
        if (r != null) {
            parts += "st${step(r.stalls24h)}"
            parts += "re${step(r.retries24h)}"
            parts += "gb${freeGb(r.storageFree)?.let { if (it < 4) it.toInt().toString() else "4+" } ?: "?"}"
            parts += "ch${r.channels > 0}"
            parts += "net${r.internetOk}"
            parts += "pr" + r.providers.joinToString("") { if (it.ok == false) "x" else "o" }
        }
        return parts.joinToString(",")
    }

    // ── alerts ───────────────────────────────────────────────────────────────

    /** The helper's notification choices. Quiet hours hold health alerts back (help requests still ring). */
    data class AlertPrefs(
        val kinds: Set<Kind> = setOf(Kind.PLAYBACK, Kind.PROVIDER, Kind.GUIDE, Kind.STORAGE),
        val problemsOnly: Boolean = true,
        /** Hour of day quiet hours start, or -1 for none. */
        val quietStart: Int = -1,
        val quietEnd: Int = 7,
    ) {
        fun toJson(): String = JSONObject().put("k", JSONArray(kinds.map { it.name })).put("p", problemsOnly)
            .put("qs", quietStart).put("qe", quietEnd).toString()

        companion object {
            fun fromJson(json: String?): AlertPrefs = try {
                if (json == null) AlertPrefs() else {
                    val o = JSONObject(json)
                    val a = o.optJSONArray("k") ?: JSONArray()
                    AlertPrefs(
                        kinds = (0 until a.length()).mapNotNull { i -> Kind.entries.firstOrNull { it.name == a.optString(i) } }.toSet(),
                        problemsOnly = o.optBoolean("p", true),
                        quietStart = o.optInt("qs", -1).takeIf { it in 0..23 } ?: -1,
                        quietEnd = o.optInt("qe", 7).coerceIn(0, 23),
                    )
                }
            } catch (_: Exception) {
                AlertPrefs()
            }
        }
    }

    fun inQuietHours(p: AlertPrefs, hour: Int): Boolean = when {
        p.quietStart < 0 || p.quietStart == p.quietEnd -> false
        p.quietStart < p.quietEnd -> hour >= p.quietStart && hour < p.quietEnd
        else -> hour >= p.quietStart || hour < p.quietEnd
    }

    /**
     * Which of [a]'s problems to notify about, and the problem keys to remember for next time.
     * A problem is told once; it can come back only after it has cleared or got worse. A stale
     * report (a sleeping TV) changes nothing. Problems held back by quiet hours are not
     * remembered, so they're told when quiet hours end if they're still there.
     */
    fun alerts(previous: Set<String>, a: Assessment, prefs: AlertPrefs, hour: Int): Pair<List<Problem>, Set<String>> {
        if (!a.fresh || a.sharing != true) return emptyList<Problem>() to previous
        // A problem easing from red to amber was already told: remember it at its new level.
        fun told(p: Problem) = p.key in previous || (!p.red && "${p.kind.name}:R" in previous)
        val kept = a.problems.filter { told(it) }.map { it.key }.toSet()
        if (inQuietHours(prefs, hour)) return emptyList<Problem>() to kept
        val tell = a.problems.filter { !told(it) && it.kind in prefs.kinds && (it.red || !prefs.problemsOnly) }
        return tell to (kept + tell.map { it.key })
    }

    // ── helper ⇄ person messages ─────────────────────────────────────────────

    enum class MessageKind(val wire: String) { HELP("help"), TIP("tip"), UPDATE("update"), ACCEPTED("accepted"), DECLINED("declined") }

    /** A support request is only good while a code would be; tips and update suggestions wait a week. */
    const val HELP_REQUEST_MS = 15 * 60_000L
    const val SUGGESTION_MS = 7 * 24 * 3_600_000L
    const val MAX_TIP = 240

    data class Message(val kind: MessageKind, val text: String, val requestId: String) {
        fun toJson(): String = JSONObject().put("v", 1).put("k", kind.wire).put("text", text).put("rid", requestId).toString()

        companion object {
            /** Null for anything else. [toPerson] says which way it travelled: each way has its own kinds. */
            fun fromJson(json: String, toPerson: Boolean): Message? = try {
                val o = JSONObject(json)
                val kind = MessageKind.entries.firstOrNull { it.wire == o.optString("k") }
                val allowed = if (toPerson) setOf(MessageKind.HELP, MessageKind.TIP, MessageKind.UPDATE)
                    else setOf(MessageKind.ACCEPTED, MessageKind.DECLINED)
                val rid = o.optString("rid")
                if (o.optInt("v") != 1 || kind == null || kind !in allowed || !rid.matches(Regex("^[0-9a-f]{16,32}$"))) null
                else Message(kind, SupportText.clean(o.optString("text"), MAX_TIP), rid)
            } catch (_: Exception) {
                null
            }
        }
    }

    /** How long a message to the person stays good. */
    fun lifetime(kind: MessageKind): Long = if (kind == MessageKind.HELP) HELP_REQUEST_MS else SUGGESTION_MS

    val TIPS = listOf(
        "Please restart MKTV: close it fully, then open it again.",
        "Please refresh the guide: Settings, then Guide, then Refresh now.",
        "Please check your internet: open another app and see if it loads.",
        "Please restart your TV box: unplug it for 30 seconds, then plug it back in.",
        "Please free up some storage: remove apps or recordings you don't need.",
    )

    // ── Device Center list ───────────────────────────────────────────────────

    data class Row(val pair: TrustedHelp.Pair, val a: Assessment, val pendingHelpAtMs: Long = 0L, val inSession: Boolean = false)

    enum class Sort(val label: String) { NAME("Name"), HEALTH("Health"), VERSION("Version"), REPORT("Last report") }
    enum class Show(val label: String) { ALL("All devices"), ATTENTION("Needs attention"), FAVORITES("Favorites") }

    private fun severity(l: Level) = when (l) { Level.RED -> 0; Level.AMBER -> 1; Level.GRAY -> 2; Level.GREEN -> 3 }

    /** Favorites first within each sort, then the chosen order. */
    fun arrange(rows: List<Row>, query: String, show: Show, group: String?, sort: Sort): List<Row> {
        val q = query.trim().lowercase(Locale.ROOT)
        return rows.filter { r ->
            (q.isEmpty() || listOf(r.pair.label, r.pair.model, r.pair.group, r.pair.deviceType).any { it.lowercase(Locale.ROOT).contains(q) }) &&
                (group == null || r.pair.group == group) &&
                when (show) {
                    Show.ALL -> true
                    Show.ATTENTION -> r.a.needsAttention || r.pendingHelpAtMs > 0L
                    Show.FAVORITES -> r.pair.favorite
                }
        }.sortedWith(compareBy<Row> { !it.pair.favorite }.then(
            when (sort) {
                Sort.NAME -> compareBy { it.pair.label.lowercase(Locale.ROOT) }
                Sort.HEALTH -> compareBy<Row> { if (it.pendingHelpAtMs > 0L) -1 else severity(it.a.level) }.thenBy { it.pair.label.lowercase(Locale.ROOT) }
                Sort.VERSION -> compareBy<Row> { it.pair.versionCode }.thenBy { it.pair.label.lowercase(Locale.ROOT) }
                Sort.REPORT -> compareByDescending<Row> { it.a.reportAtMs }.thenBy { it.pair.label.lowercase(Locale.ROOT) }
            }
        ))
    }

    data class Counts(val total: Int, val healthy: Int, val attention: Int, val updates: Int, val pendingHelp: Int)

    fun counts(rows: List<Row>) = Counts(
        total = rows.size,
        healthy = rows.count { it.a.level == Level.GREEN },
        attention = rows.count { it.a.needsAttention },
        updates = rows.count { it.a.version == VersionStatus.UPDATE_AVAILABLE || it.a.version == VersionStatus.UNSUPPORTED },
        pendingHelp = rows.count { it.pendingHelpAtMs > 0L },
    )

    // ── support history (helper's phone only) ────────────────────────────────

    const val MAX_HISTORY = 100

    /** One finished session. No screen pictures, logs, logins or watching: just these words. */
    data class HistoryEntry(
        val id: String, val device: String, val atMs: Long, val category: String,
        val actions: List<String>, val outcome: String, val note: String = "",
        /** The saved device's call inbox (a stable id that survives renaming), or "" if not saved. */
        val inbox: String = "",
    )

    /** The kind of problem a session was about, from what the helper saw at its start. */
    fun category(report: SupportReport?, nowMs: Long): String {
        if (report == null) return "General help"
        val p = problems(Summary(true, 0, "", "", "", report, report.collectedAt.takeIf { it > 0 } ?: nowMs), 0)
            .sortedByDescending { it.red }.firstOrNull()
        return p?.kind?.label ?: "General help"
    }

    fun historyToJson(list: List<HistoryEntry>): String = JSONArray().apply {
        list.forEach { h ->
            put(JSONObject().put("id", h.id).put("d", h.device).put("at", h.atMs).put("c", h.category)
                .put("a", JSONArray(h.actions)).put("o", h.outcome).put("n", h.note).put("i", h.inbox))
        }
    }.toString()

    fun historyFromJson(json: String?): List<HistoryEntry> = try {
        val a = JSONArray(json ?: "[]")
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val acts = o.optJSONArray("a") ?: JSONArray()
            HistoryEntry(
                id = o.optString("id").ifEmpty { return@mapNotNull null },
                device = SupportText.clean(o.optString("d"), 40),
                atMs = o.optLong("at"),
                category = SupportText.clean(o.optString("c"), 40),
                actions = (0 until minOf(acts.length(), 8)).map { SupportText.clean(acts.optString(it), 80) },
                outcome = SupportText.clean(o.optString("o"), 80),
                note = SupportText.clean(o.optString("n"), 300),
                inbox = o.optString("i").takeIf { it.matches(Regex("^[0-9a-f]{64}$")) }.orEmpty(),
            )
        }.take(MAX_HISTORY)
    } catch (_: Exception) {
        emptyList()
    }

    fun addHistory(list: List<HistoryEntry>, e: HistoryEntry): List<HistoryEntry> = (listOf(e) + list.filter { it.id != e.id }).take(MAX_HISTORY)
}
