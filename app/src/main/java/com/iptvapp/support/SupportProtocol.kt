package com.iptvapp.support

import org.json.JSONArray
import org.json.JSONObject

/**
 * What a helper may ask for. Nothing else exists on the wire: no deleting, no resetting, no
 * logins, no free-form commands. The person being helped is asked about every one of these on
 * their own screen, and nothing happens until they say yes.
 */
enum class SupportAction(
    val wire: String,
    /** The helper's button. */
    val button: String,
    /** The question the person being helped sees, after "<name> would like to:". */
    val question: String,
    /** One line under the question saying what it does. */
    val detail: String,
    /**
     * With Remote Control on, this runs at once without asking. Logins stay hidden on every
     * screen it opens; only turning Remote Control on is always asked.
     */
    val simpleFix: Boolean = true,
) {
    REFRESH_GUIDE("refresh_guide", "Refresh TV guide", "Refresh your TV guide",
        "MKTV downloads the guide again. It takes a few minutes; you can keep watching."),
    RETRY_PLAYBACK("retry_playback", "Retry playback", "Try playing the channel again",
        "The channel you're watching starts again."),
    RECONNECT_STREAM("reconnect_stream", "Reconnect stream", "Reconnect the channel you're watching",
        "MKTV opens a fresh connection to the channel. The picture may pause for a moment."),
    REFRESH_CHANNELS("refresh_channels", "Refresh channel list", "Refresh your channel list",
        "MKTV downloads your channel list again. Your favorites stay."),
    CONNECTION_TEST("connection_test", "Run connection test", "Check your internet and TV service",
        "MKTV checks the internet and asks your TV service if it is answering. Nothing is changed."),
    OPEN_GUIDE_HELP("open_guide_help", "Open Guide Health", "Open the Guide Health screen",
        "Shows which channels are missing guide information."),
    OPEN_PROVIDER_SETTINGS("open_provider_settings", "Open provider settings", "Open your TV service settings",
        "Opens Settings at your TV service. Nothing is changed."),
    OPEN_PLAYBACK_SETTINGS("open_playback_settings", "Open playback settings", "Open your playback settings",
        "Opens Settings at Playback. Nothing is changed."),
    /** Not run by the executor: a yes saves this helper as trusted (SupportSession, TrustedHelp). */
    REMEMBER_HELPER("remember_helper", "Save as trusted device", "Let MKTV rep connect faster next time",
        "Next time you need help, press \u201cGet help from MKTV rep\u201d and they're called straight away, no code to read out. " +
            "You still choose Allow Help every time, and you can remove them in Family Support.", simpleFix = false),
    /** Not run by the executor: a yes turns Remote Control on (SupportSession). */
    REMOTE_CONTROL("remote_control", "Ask for remote control", "Move around MKTV for you",
        "They can go through MKTV's menus, change channels, adjust playback and run fixes like refreshing the guide or opening " +
            "settings without asking you, until you turn it off. They see a picture of MKTV's screen (only MKTV, never other apps or the " +
            "video itself) with text boxes, logins and passwords covered. Logging out, deleting and MKTV's pop-up questions still need your yes.", simpleFix = false);

    companion object {
        fun fromWire(s: String?): SupportAction? = entries.firstOrNull { it.wire == s }
    }
}

/** The messages inside a session's locked envelopes. */
sealed class SupportMessage {
    /** Helper → person: please send what you see. */
    data object DiagRequest : SupportMessage()
    /** Person → helper: the sanitized report. */
    data class Diag(val report: SupportReport) : SupportMessage()
    /** Helper → person: please do [action]. [id] matches the answer to the ask. */
    data class Ask(val id: String, val action: SupportAction) : SupportMessage()
    /** Helper → person: a short instruction to read. */
    data class Note(val text: String) : SupportMessage()
    /** Person → helper: what happened to ask [id]. */
    data class Result(val id: String, val outcome: Outcome, val text: String) : SupportMessage()
    /** Either way: still here. */
    data object Ping : SupportMessage()
    /** Helper → person: press a key (Remote Control only). */
    data class Key(val key: SupportKey) : SupportMessage()
    /** Helper → person: select item [index] of screen [screenId] (Remote Control only). */
    data class Tap(val screenId: Int, val index: Int) : SupportMessage()
    /** Person → helper: what MKTV is showing, as text. */
    data class Screen(val screen: SupportScreen) : SupportMessage()
    /** Person → helper: Remote Control on or off. Helper → person: off only. */
    data class Control(val on: Boolean) : SupportMessage()
    /** Person → helper: why a key or tap wasn't used. */
    data class Refused(val text: String) : SupportMessage()
    /** Person → helper: the secret of a new trusted pairing (only after the person said yes). */
    data class Pair(val secret: String) : SupportMessage()

    enum class Outcome(val wire: String) {
        DONE("done"), FAILED("failed"), DECLINED("declined"), BUSY("busy"), WORKING("working"), UNANSWERED("unanswered");
        companion object { fun fromWire(s: String?) = entries.firstOrNull { it.wire == s } }
    }

    fun toJson(): String = JSONObject().apply {
        when (val m = this@SupportMessage) {
            DiagRequest -> put("t", "diag_request")
            is Diag -> put("t", "diag").put("report", m.report.toJson())
            is Ask -> put("t", "ask").put("id", m.id).put("a", m.action.wire)
            is Note -> put("t", "note").put("text", m.text)
            is Result -> put("t", "result").put("id", m.id).put("o", m.outcome.wire).put("text", m.text)
            Ping -> put("t", "ping")
            is Key -> put("t", "key").put("k", m.key.wire)
            is Tap -> put("t", "tap").put("s", m.screenId).put("i", m.index)
            is Screen -> put("t", "screen").put("screen", m.screen.toJson())
            is Control -> put("t", "control").put("on", m.on)
            is Refused -> put("t", "refused").put("text", m.text)
            is Pair -> put("t", "pair").put("s", m.secret)
        }
    }.toString()

    companion object {
        const val MAX_NOTE = 300
        const val MAX_RESULT = 400
        private val ID = Regex("^[0-9a-f]{8,32}$")

        /**
         * A message [from] the other side, or null when it doesn't parse or isn't one that side
         * may send ('h' helper, 'r' the person). Every text is cleaned again here.
         */
        fun parse(body: String, from: Char): SupportMessage? = try {
            val o = JSONObject(body)
            when (o.optString("t")) {
                "diag_request" -> DiagRequest.takeIf { from == 'h' }
                "ask" -> if (from != 'h') null else {
                    val id = o.optString("id")
                    val action = SupportAction.fromWire(o.optString("a"))
                    if (ID.matches(id) && action != null) Ask(id, action) else null
                }
                "note" -> if (from != 'h') null else
                    SupportText.clean(o.optString("text"), MAX_NOTE).takeIf { it.isNotEmpty() }?.let { Note(it) }
                "diag" -> if (from != 'r') null else o.optJSONObject("report")?.let { Diag(SupportReport.fromJson(it)) }
                "result" -> if (from != 'r') null else {
                    val id = o.optString("id")
                    val outcome = Outcome.fromWire(o.optString("o"))
                    if (ID.matches(id) && outcome != null) Result(id, outcome, SupportText.clean(o.optString("text"), MAX_RESULT)) else null
                }
                "ping" -> Ping
                "key" -> if (from != 'h') null else SupportKey.fromWire(o.optString("k"))?.let { Key(it) }
                "tap" -> if (from != 'h') null else {
                    val sId = o.optInt("s", -1)
                    val i = o.optInt("i", -1)
                    if (sId >= 0 && i in 0 until SupportScreen.MAX_ITEMS) Tap(sId, i) else null
                }
                "screen" -> if (from != 'r') null else o.optJSONObject("screen")?.let { Screen(SupportScreen.fromJson(it)) }
                // A helper can only turn it off; only the person can turn it on.
                "control" -> when {
                    !o.has("on") -> null
                    from == 'r' -> Control(o.optBoolean("on"))
                    !o.optBoolean("on", true) -> Control(false)
                    else -> null
                }
                "refused" -> if (from != 'r') null else Refused(SupportText.clean(o.optString("text"), MAX_RESULT))
                "pair" -> if (from != 'r') null else o.optString("s").takeIf { TrustedHelp.isSecret(it) }?.let { Pair(it) }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }
}

/** Cleaning for anything shown on the other device, or sent to it. */
object SupportText {
    private val url = Regex("""(?i)\b[a-z][a-z0-9+.-]*://\S+""")
    private val email = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val ipv4 = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?\b""")
    private val hostPort = Regex("""(?i)\b(?:[a-z0-9-]+\.)+[a-z]{2,}(?::\d+)?(?:/\S*)?""")
    private val secretPair = Regex("""(?i)\b(user(?:name)?|pass(?:word)?|pwd|token|key|apikey|api_key|auth|sig|signature|secret)\s*[=:]\s*\S+""")
    private val longToken = Regex("""\b[A-Za-z0-9_\-+/=]{24,}\b""")
    private val control = Regex("""[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f\u200b-\u200f\u202a-\u202e\u2066-\u2069]""")

    /**
     * [text] with web addresses, server names, IP addresses, e-mail addresses, logins, keys and
     * long tokens taken out, invisible characters removed, and cut to [max] characters.
     */
    fun clean(text: String, max: Int): String {
        var t = com.iptvapp.util.LogSanitizer.redactCredentials(text)
        t = url.replace(t, "[address]")
        t = email.replace(t, "[e-mail]")
        t = secretPair.replace(t) { m -> m.groupValues[1] + "=[hidden]" }
        t = ipv4.replace(t, "[address]")
        t = hostPort.replace(t, "[address]")
        t = longToken.replace(t, "[hidden]")
        t = control.replace(t, "")
        t = t.replace(Regex("""[ \t]+"""), " ").replace(Regex("""\n{3,}"""), "\n\n").trim()
        return if (t.length <= max) t else t.take(max - 1).trimEnd() + "…"
    }

    /**
     * True when [text] holds something [clean] would take out (an address, e-mail, login, key or
     * long token): on a picture of the screen it's covered instead.
     */
    fun hasPrivate(text: String): Boolean =
        com.iptvapp.util.LogSanitizer.redactCredentials(text) != text ||
            listOf(url, email, secretPair, ipv4, hostPort, longToken).any { it.containsMatchIn(text) }

    /** A helper's name: letters, digits, spaces, ' - . only, at most 24 characters. */
    fun name(input: String): String {
        val kept = input.filter { it.isLetterOrDigit() || it == ' ' || it == '\'' || it == '-' || it == '.' }
            .replace(Regex(" +"), " ").trim()
        return kept.take(24).trim()
    }
}

/**
 * What the helper sees about the other device. Only these fields exist: no server addresses,
 * logins, playlist links, channel or programme names, or watch history.
 */
data class SupportReport(
    val app: String,
    val device: String,
    val android: String,
    val internet: String,
    val internetOk: Boolean,
    val providers: List<Provider>,
    val channels: Int,
    val guideRefreshedAt: Long,
    val guideAutoRefresh: String,
    val guideUntil: Long,
    val playback: String,
    val playbackOk: Boolean,
    val stalls24h: Int,
    val retries24h: Int,
    val storageFree: String,
    val collectedAt: Long,
) {
    data class Provider(val label: String, val status: String, val ok: Boolean?, val channelsUpdatedAt: Long, val guideUntil: Long)

    /** One row of the helper's dashboard. [warn] is shown in amber. */
    data class Line(val label: String, val value: String, val warn: Boolean = false)

    fun lines(nowMs: Long, formatTime: (Long) -> String): List<Line> {
        fun ago(t: Long): String = when {
            t <= 0L -> "never"
            nowMs - t < 60_000L -> "just now"
            nowMs - t < 3_600_000L -> "${(nowMs - t) / 60_000L} min ago"
            nowMs - t < 48 * 3_600_000L -> "${(nowMs - t) / 3_600_000L} h ago (${formatTime(t)})"
            else -> "${(nowMs - t) / 86_400_000L} days ago (${formatTime(t)})"
        }
        val out = mutableListOf(
            Line("MKTV", app),
            Line("Device", device),
            Line("Android", android),
            Line("Internet", internet, warn = !internetOk),
        )
        for (p in providers) {
            out += Line(p.label, p.status, warn = p.ok == false)
            out += Line("${p.label} channels updated", ago(p.channelsUpdatedAt), warn = p.channelsUpdatedAt <= 0L)
        }
        out += Line("Channels", if (channels >= 0) channels.toString() else "unknown", warn = channels == 0)
        out += Line("Guide last refreshed", ago(guideRefreshedAt), warn = guideRefreshedAt <= 0L || nowMs - guideRefreshedAt > 3 * 86_400_000L)
        out += Line("Guide automatic refresh", guideAutoRefresh)
        out += Line("Guide runs until", when {
            guideUntil > 0 -> formatTime(guideUntil)
            guideUntil < 0 -> "couldn't be read"
            else -> "no guide"
        }, warn = guideUntil < nowMs + 2 * 3_600_000L)
        out += Line("Playing now", playback, warn = !playbackOk)
        out += Line("Playback problems (24 h)", "$stalls24h stalls, $retries24h automatic retries", warn = stalls24h >= 10)
        out += Line("Free storage", storageFree)
        return out
    }

    fun toJson(): JSONObject = JSONObject()
        .put("app", app).put("device", device).put("android", android)
        .put("internet", internet).put("internetOk", internetOk)
        .put("providers", JSONArray().apply {
            providers.forEach { p ->
                put(JSONObject().put("label", p.label).put("status", p.status)
                    .put("ok", p.ok ?: JSONObject.NULL).put("channelsUpdatedAt", p.channelsUpdatedAt).put("guideUntil", p.guideUntil))
            }
        })
        .put("channels", channels).put("guideRefreshedAt", guideRefreshedAt).put("guideAutoRefresh", guideAutoRefresh)
        .put("guideUntil", guideUntil).put("playback", playback).put("playbackOk", playbackOk)
        .put("stalls24h", stalls24h).put("retries24h", retries24h).put("storageFree", storageFree)
        .put("collectedAt", collectedAt)

    /** The report with every text cleaned for display (the sender cleans too). */
    fun cleaned(): SupportReport = copy(
        app = SupportText.clean(app, 40), device = SupportText.clean(device, 60), android = SupportText.clean(android, 40),
        internet = SupportText.clean(internet, 60),
        providers = providers.take(MAX_PROVIDERS).map {
            it.copy(label = SupportText.clean(it.label, 40), status = SupportText.clean(it.status, 80))
        },
        guideAutoRefresh = SupportText.clean(guideAutoRefresh, 40), playback = SupportText.clean(playback, 80),
        storageFree = SupportText.clean(storageFree, 20),
    )

    companion object {
        const val MAX_PROVIDERS = 8

        fun fromJson(o: JSONObject): SupportReport {
            val list = o.optJSONArray("providers") ?: JSONArray()
            val providers = (0 until minOf(list.length(), MAX_PROVIDERS)).mapNotNull { i ->
                list.optJSONObject(i)?.let { p ->
                    Provider(p.optString("label"), p.optString("status"),
                        if (p.isNull("ok") || !p.has("ok")) null else p.optBoolean("ok"),
                        p.optLong("channelsUpdatedAt"), p.optLong("guideUntil"))
                }
            }
            return SupportReport(
                app = o.optString("app"), device = o.optString("device"), android = o.optString("android"),
                internet = o.optString("internet"), internetOk = o.optBoolean("internetOk"),
                providers = providers, channels = o.optInt("channels", -1),
                guideRefreshedAt = o.optLong("guideRefreshedAt"), guideAutoRefresh = o.optString("guideAutoRefresh"),
                guideUntil = o.optLong("guideUntil"), playback = o.optString("playback"), playbackOk = o.optBoolean("playbackOk", true),
                stalls24h = o.optInt("stalls24h"), retries24h = o.optInt("retries24h"),
                storageFree = o.optString("storageFree"), collectedAt = o.optLong("collectedAt"),
            ).cleaned()
        }
    }
}

/** The keys a helper can press in Remote Control. Nothing types text, and Home leaves no app. */
enum class SupportKey(val wire: String, val label: String) {
    UP("up", "▲"), DOWN("down", "▼"), LEFT("left", "◀"), RIGHT("right", "▶"), OK("ok", "OK"),
    BACK("back", "Back"), MENU("menu", "Menu / Guide"), CH_UP("ch_up", "Channel +"), CH_DOWN("ch_down", "Channel −"),
    PLAY_PAUSE("play_pause", "Play / Pause"),
    D0("0", "0"), D1("1", "1"), D2("2", "2"), D3("3", "3"), D4("4", "4"),
    D5("5", "5"), D6("6", "6"), D7("7", "7"), D8("8", "8"), D9("9", "9");

    companion object {
        fun fromWire(s: String?): SupportKey? = entries.firstOrNull { it.wire == s }
    }
}

/**
 * What MKTV is showing on the person's device, as text: the screen's name and the items on it
 * that can be selected, in reading order. [lock] says why the helper can't use this screen
 * (a login, a password, a question only the person may answer); then [items] is empty.
 */
data class SupportScreen(val id: Int, val name: String, val items: List<Item>, val lock: String?) {
    /**
     * [box] is where the item sits on the picture of the screen, in ten-thousandths of its width
     * and height (left, top, right, bottom); null from older versions, which send no picture.
     */
    data class Item(val label: String, val focused: Boolean, val box: Box? = null)

    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
        val area: Long get() = (right - left).toLong() * (bottom - top)

        companion object {
            const val SCALE = 10_000

            /** A box from the wire, or null when it isn't a real one inside the picture. */
            fun of(l: Int, t: Int, r: Int, b: Int): Box? =
                if (l in 0..SCALE && t in 0..SCALE && r in 0..SCALE && b in 0..SCALE && r > l && b > t) Box(l, t, r, b) else null
        }
    }

    /**
     * The item at ([x], [y]) on the picture (0..[Box.SCALE] each), the smallest box when several
     * overlap; null when nothing selectable is there.
     */
    fun itemAt(x: Int, y: Int): Int? =
        items.indices.filter { items[it].box?.contains(x, y) == true }.minByOrNull { items[it].box!!.area }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("lock", lock ?: JSONObject.NULL)
        .put("items", JSONArray().apply {
            items.forEach { item ->
                put(JSONObject().put("l", item.label).put("f", item.focused).apply {
                    item.box?.let { b -> put("b", JSONArray().put(b.left).put(b.top).put(b.right).put(b.bottom)) }
                })
            }
        })

    /** The same screen, ignoring the id (for "has it changed?"). */
    fun sameAs(other: SupportScreen?): Boolean = other != null && name == other.name && items == other.items && lock == other.lock

    companion object {
        const val MAX_ITEMS = 40
        const val MAX_LABEL = 80

        fun fromJson(o: JSONObject): SupportScreen {
            val list = o.optJSONArray("items") ?: JSONArray()
            val items = (0 until minOf(list.length(), MAX_ITEMS)).mapNotNull { i ->
                list.optJSONObject(i)?.let {
                    val b = it.optJSONArray("b")
                    val box = if (b != null && b.length() == 4) Box.of(b.optInt(0, -1), b.optInt(1, -1), b.optInt(2, -1), b.optInt(3, -1)) else null
                    Item(SupportText.clean(it.optString("l"), MAX_LABEL), it.optBoolean("f"), box)
                }
            }
            val lock = if (o.isNull("lock")) null else SupportText.clean(o.optString("lock"), 160).ifEmpty { null }
            return SupportScreen(o.optInt("id"), SupportText.clean(o.optString("name"), 40), if (lock != null) emptyList() else items, lock)
        }
    }
}
