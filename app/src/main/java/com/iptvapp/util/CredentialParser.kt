package com.iptvapp.util

import java.net.URLDecoder

/**
 * Smart Paste: finds the server address, username and password in whatever someone pasted — a
 * provider's welcome email or WhatsApp message, "Server: … Username: … Password: …" lines, a
 * playlist link with the login in it (`…/get.php?username=…&password=…`), or an MKTV login share
 * code. Used by the login screen's Paste button and the phone setup page (which sends the paste to
 * this device to read, so both understand exactly the same things).
 *
 * It never guesses: a field is filled only when the paste says what it is (a label, or its place
 * in a login link), and a field the paste gives two different values for is left empty and
 * reported in [Result.ambiguous]. A plain playlist link without a login is reported as [Kind.M3U]
 * instead of being mistaken for a server address. Nothing here is stored or logged; [Result]
 * prints no values.
 */
object CredentialParser {

    /** Longer pastes are refused, not read in part: a welcome message is never this long. */
    const val MAX_INPUT_CHARS = 16 * 1024

    enum class Kind {
        /** A server / username / password login (some fields may be missing; see [Result.missing]). */
        LOGIN,
        /** A playlist link with no login in it. */
        M3U,
        /** An MKTV login share code (mktv://restore?d=…). */
        SHARE_CODE,
        /** Nothing recognisable. */
        NOTHING,
        /** Over [MAX_INPUT_CHARS]. */
        TOO_LONG,
    }

    enum class Field { SERVER, USERNAME, PASSWORD }

    class Result(
        val kind: Kind,
        val server: String? = null,
        val username: String? = null,
        val password: String? = null,
        val m3uUrl: String? = null,
        /** Fields the paste gave conflicting values for (left empty). */
        val ambiguous: Set<Field> = emptySet(),
    ) {
        /** Login fields still to fill in by hand. */
        val missing: Set<Field>
            get() = if (kind != Kind.LOGIN && kind != Kind.SHARE_CODE) emptySet() else buildSet {
                if (server.isNullOrEmpty()) add(Field.SERVER)
                if (username.isNullOrEmpty()) add(Field.USERNAME)
                if (password.isNullOrEmpty()) add(Field.PASSWORD)
            }

        // Never print a login by accident (logs, crash reports).
        override fun toString() = "CredentialParser.Result($kind, found=${Field.values().filter { it !in missing }}, ambiguous=$ambiguous)"
    }

    /** A share code's login, as [LoginShareCode.decode] gives it; injected so this stays testable on the JVM. */
    data class ShareLogin(val server: String, val username: String, val password: String) {
        override fun toString() = "ShareLogin(…)"
    }

    private const val SERVER_LABELS = "server\\s*(?:url|address|addr|link|host)?|host(?:\\s*name)?|portal(?:\\s*(?:url|address|link))?|dns|url|panel(?:\\s*url)?|xtream(?:\\s*codes)?(?:\\s*(?:url|server|host|link))?|domain"
    private const val USER_LABELS = "user\\s*name|username|user(?:\\s*id)?|login(?:\\s*(?:name|id))?"
    private const val PASS_LABELS = "pass\\s*word|password|pass(?:\\s*code)?|pwd|pw"
    private const val M3U_LABELS = "m3u(?:\\s*(?:url|link|playlist|plus))?|playlist(?:\\s*(?:url|link))?"

    private val ANY_LABEL = "(?:$SERVER_LABELS|$USER_LABELS|$PASS_LABELS|$M3U_LABELS)"

    // A label at the start of a line, after bullets/emoji/markdown ("🌐 URL:", "• Username =", "*Password*:").
    private val LABELED = Regex(
        // A closing "*"/"_" right after the separator ("*Password:* x") goes only when a space follows,
        // so a password that starts with one keeps it.
        "^[^\\p{L}\\p{N}]*($ANY_LABEL)[*_]*\\s*(?:[:=]|\\s[-–—>]+\\s|\\s[-–—>]+$)(?:[*_]+(?=\\s))?\\s*(.*)$",
        RegexOption.IGNORE_CASE,
    )
    private val SERVER_RE = Regex("^(?:$SERVER_LABELS)$", RegexOption.IGNORE_CASE)
    private val USER_RE = Regex("^(?:$USER_LABELS)$", RegexOption.IGNORE_CASE)
    private val PASS_RE = Regex("^(?:$PASS_LABELS)$", RegexOption.IGNORE_CASE)
    private val M3U_RE = Regex("^(?:$M3U_LABELS)$", RegexOption.IGNORE_CASE)

    // "Username: a Password: b" on one line: split before each later "label:".
    private val INLINE_SPLIT = Regex("\\s+(?=(?:$ANY_LABEL)\\s*[:=])", RegexOption.IGNORE_CASE)

    // Apostrophes are allowed inside (a password may have one); a link quoted in '…' loses the closing one (see [linkText]).
    private val URL_RE = Regex("https?://[^\\s\"<>`]+", RegexOption.IGNORE_CASE)

    private val LOGIN_FILES = setOf("get.php", "player_api.php", "xmltv.php", "panel_api.php")

    fun parse(text: String, decodeShare: (String) -> ShareLogin? = { null }): Result {
        if (text.length > MAX_INPUT_CHARS) return Result(Kind.TOO_LONG)
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Result(Kind.NOTHING)

        // An MKTV share code: the whole paste is the code.
        if (!trimmed.any { it.isWhitespace() } &&
            (trimmed.startsWith("mktv://", ignoreCase = true) || !trimmed.contains("://") && !trimmed.contains('.') && trimmed.length >= 24)
        ) {
            decodeShare(trimmed)?.let { return Result(Kind.SHARE_CODE, it.server, it.username, it.password) }
            if (trimmed.startsWith("mktv://", ignoreCase = true)) return Result(Kind.NOTHING)
        }

        val servers = LinkedHashMap<String, String>()   // same-server key → value as written
        val usernames = LinkedHashSet<String>()
        val passwords = LinkedHashSet<String>()
        val m3uUrls = LinkedHashSet<String>()
        var sawLoginLink = false

        fun addServer(raw: String) {
            val cleaned = ServerAddress.clean(raw)
            val key = ServerAddress.sameServerKey(cleaned) ?: return
            val existing = servers[key]
            // Same server written with and without http(s)://: keep the fuller spelling.
            if (existing == null || !existing.contains("://") && cleaned.contains("://")) servers[key] = cleaned
            else if (existing.contains("://") && cleaned.contains("://") &&
                !existing.substringBefore("://").equals(cleaned.substringBefore("://"), ignoreCase = true)
            ) servers["$key#${cleaned.substringBefore("://").lowercase()}"] = cleaned
        }

        // Login links anywhere in the paste.
        for (match in URL_RE.findAll(trimmed)) {
            // A login link is read exactly as written: "!" or "." at its end can be part of the
            // password. Only other links lose sentence punctuation after them.
            val raw = linkText(trimmed, match)
            val login = loginLink(raw)
            val url = if (login != null) raw else raw.trimEnd('.', ',', ';', ')', ']', '*', '!')
            if (login != null) {
                sawLoginLink = true
                addServer(login.first)
                usernames += login.second
                passwords += login.third
            } else if (isPlaylistLink(url)) {
                m3uUrls += url
            }
        }

        // Labeled lines.
        val lines = trimmed.lines().toMutableList()
        var i = 0
        var sawLabel = false
        while (i < lines.size) {
            val m = LABELED.find(lines[i].trim())
            if (m == null) { i++; continue }
            val label = m.groupValues[1].replace(Regex("\\s+"), " ").trim()
            var value = m.groupValues[2]
            // "Username: a  Password: b" on one line: the rest is read as the next line.
            val split = value.split(INLINE_SPLIT, limit = 2)
            if (split.size == 2) { value = split[0]; lines.add(i + 1, split[1]) }
            // "Password:" on its own line, the value on the next (unless that is another label).
            if (value.isBlank() && i + 1 < lines.size && lines[i + 1].isNotBlank() && LABELED.find(lines[i + 1].trim()) == null) {
                value = lines[i + 1]
                i++
            }
            i++
            val kind = when {
                PASS_RE.matches(label) -> Field.PASSWORD
                USER_RE.matches(label) -> Field.USERNAME
                SERVER_RE.matches(label) -> Field.SERVER
                M3U_RE.matches(label) -> null
                else -> continue
            }
            sawLabel = true
            when (kind) {
                Field.PASSWORD -> cleanSecret(value)?.let { passwords += it }
                Field.USERNAME -> cleanSecret(stripMarkdown(value))?.let { usernames += it }
                Field.SERVER -> {
                    val v = stripMarkdown(value).trim()
                    if (v.isEmpty()) continue
                    // Read the same way as the scan of the whole paste above, so one link gives one login.
                    val login = URL_RE.find(v)?.let { linkText(v, it) }?.let(::loginLink)
                    when {
                        login != null -> { sawLoginLink = true; addServer(login.first); usernames += login.second; passwords += login.third }
                        isPlaylistLink(v) -> m3uUrls += ServerAddress.clean(v)
                        else -> addServer(v)
                    }
                }
                null -> {
                    val v = ServerAddress.clean(stripMarkdown(value))
                    if (v.startsWith("http://", true) || v.startsWith("https://", true)) {
                        if (loginLink(v) == null) m3uUrls += v
                    }
                }
            }
        }

        val loginFound = sawLoginLink || servers.isNotEmpty() || usernames.isNotEmpty() || passwords.isNotEmpty()
        if (!loginFound) {
            if (m3uUrls.size == 1) return Result(Kind.M3U, m3uUrl = m3uUrls.first())
            if (m3uUrls.size > 1) return Result(Kind.NOTHING)
            // Just an address on its own (no labels, nothing else): that's the server.
            if (!sawLabel && !trimmed.any { it.isWhitespace() } && !trimmed.contains('?') &&
                ServerAddress.normalize(trimmed) is ServerAddress.Result.Ok &&
                looksLikeAddress(trimmed)
            ) {
                return Result(Kind.LOGIN, server = ServerAddress.clean(trimmed))
            }
            return Result(Kind.NOTHING)
        }

        val ambiguous = buildSet {
            if (servers.size > 1) add(Field.SERVER)
            if (usernames.size > 1) add(Field.USERNAME)
            if (passwords.size > 1) add(Field.PASSWORD)
        }
        return Result(
            Kind.LOGIN,
            server = servers.values.singleOrNull(),
            username = usernames.singleOrNull(),
            password = passwords.singleOrNull(),
            ambiguous = ambiguous,
        )
    }

    /**
     * What a paste gave, in words (never the values themselves). [confirmAction] is what to do
     * after checking the fields ("tap Connect", "tap Send to TV").
     */
    fun describe(found: Result, confirmAction: String): String = when (found.kind) {
        Kind.TOO_LONG -> "That's too long to be a login message. Paste just the part with the server, username and password."
        Kind.NOTHING -> "No login details found in that. Type them in, or copy your provider's whole message and paste again."
        Kind.M3U -> "That's a playlist (M3U) link, not a login."
        Kind.LOGIN, Kind.SHARE_CODE -> {
            val missing = found.missing
            val names = mapOf(Field.SERVER to "server address", Field.USERNAME to "username", Field.PASSWORD to "password")
            val two = found.ambiguous.map { names.getValue(it) }
            val gaps = (missing - found.ambiguous).map { names.getValue(it) }
            buildString {
                append(if (missing.isEmpty()) "Found all three. Check them, then $confirmAction." else "Filled in what was found. Check it.")
                if (two.isNotEmpty()) append(" Your message has more than one ").append(two.joinToString(" and ")).append(", so type the right one in.")
                if (gaps.isNotEmpty()) append(" Not found: ").append(gaps.joinToString(", ")).append('.')
            }
        }
    }

    /** A found link as written; when the paste wrapped it in '…', the closing quote isn't part of it. */
    private fun linkText(text: String, match: MatchResult): String {
        val v = match.value
        val quoted = match.range.first > 0 && text[match.range.first - 1] == '\''
        return if (quoted && v.endsWith('\'')) v.dropLast(1) else v
    }

    /** (server, username, password) from a `…/get.php?username=…&password=…` style link, or null. */
    fun loginLink(url: String): Triple<String, String, String>? {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        val path = url.substringBefore('#').substringBefore('?')
        val file = path.substringAfterLast('/').lowercase()
        if (file !in LOGIN_FILES) return null
        val query = url.substringBefore('#').substringAfter('?', "")
        if (query.isEmpty()) return null
        val params = query.split('&').mapNotNull {
            val k = it.substringBefore('=', "")
            if (k.isEmpty()) null else decode(k).lowercase() to decode(it.substringAfter('='))
        }.toMap()
        val user = params["username"]?.takeIf { it.isNotEmpty() } ?: return null
        val pass = params["password"]?.takeIf { it.isNotEmpty() } ?: return null
        val server = path.substring(0, path.length - file.length).trimEnd('/')
        if (ServerAddress.normalize(server) !is ServerAddress.Result.Ok) return null
        return Triple(server, user, pass)
    }

    private fun isPlaylistLink(url: String): Boolean {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        val path = lower.substringBefore('?').substringBefore('#')
        return path.endsWith(".m3u") || path.endsWith(".m3u8") ||
            lower.contains("type=m3u") || lower.contains("output=m3u")
    }

    private fun looksLikeAddress(s: String): Boolean {
        if (s.contains("://")) return true
        val host = s.substringBefore('/').substringBefore(':')
        return host.contains('.') || host.equals("localhost", ignoreCase = true)
    }

    private fun decode(s: String) = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }

    // WhatsApp/markdown emphasis around a non-secret value: *value*, _value_, `value`.
    private fun stripMarkdown(v: String): String {
        val t = v.trim()
        for (c in charArrayOf('*', '_', '`')) {
            if (t.length >= 2 && t.first() == c && t.last() == c) return t.trim(c).trim()
        }
        return t
    }

    /**
     * A username or password as pasted: surrounding spaces and a matching pair of quotes or
     * backticks go; everything inside — symbols, inner spaces, capitals — stays exactly.
     */
    private fun cleanSecret(v: String): String? {
        var t = v.trim()
        for (q in charArrayOf('"', '\'', '`')) {
            if (t.length >= 2 && t.first() == q && t.last() == q) { t = t.substring(1, t.length - 1); break }
        }
        return t.takeIf { it.isNotEmpty() }
    }
}
