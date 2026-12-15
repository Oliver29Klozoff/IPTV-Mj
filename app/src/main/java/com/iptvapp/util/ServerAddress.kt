package com.iptvapp.util

import java.net.URI

/**
 * The server address someone typed or pasted on the login screen (or the phone page), turned into
 * the address(es) to try. Providers send it in many shapes — "provider.tv:8080",
 * "http://provider.tv:8080/", a whole "…/get.php?username=…" link — and all of them should work.
 *
 * Rules:
 * - Spaces, line breaks and quotes or angle brackets pasted around it are dropped.
 * - The port and any base path ("/iptv") are kept exactly; a pasted API file name
 *   (`player_api.php`, `get.php`, `xmltv.php`, `panel_api.php`), the query and trailing slashes go.
 * - A typed `http://` or `https://` is used as typed — nothing else is tried.
 * - Without one: port 443 means https; any other port means http (providers' :8080, :80, :25461
 *   are plain http); no port means https first, then http if the secure address can't be reached.
 *   [LoginProblem.allowsHttpFallback] decides when that second try is allowed: never after a
 *   certificate or other secure-connection error.
 */
object ServerAddress {

    enum class Invalid { EMPTY, UNSUPPORTED_SCHEME, NO_HOST, BAD_PORT }

    sealed class Result {
        /** [candidates] in the order to try; [schemeTyped] when the person chose http/https themselves. */
        data class Ok(val candidates: List<String>, val schemeTyped: Boolean) : Result() {
            val primary: String get() = candidates.first()
        }
        data class Error(val reason: Invalid) : Result()
    }

    private val API_FILES = setOf("player_api.php", "get.php", "xmltv.php", "panel_api.php")

    /** The input with pasted wrapping removed (quotes, brackets, spaces, line breaks). */
    fun clean(input: String): String =
        input.trim().trim('"', '\'', '`', '<', '>', '(', ')').replace(Regex("\\s+"), "")

    fun normalize(input: String): Result {
        val s = clean(input)
        if (s.isEmpty()) return Result.Error(Invalid.EMPTY)
        val schemeEnd = s.indexOf("://")
        val scheme: String?
        var rest: String
        if (schemeEnd >= 0) {
            scheme = s.substring(0, schemeEnd).lowercase()
            if (scheme != "http" && scheme != "https") return Result.Error(Invalid.UNSUPPORTED_SCHEME)
            rest = s.substring(schemeEnd + 3)
        } else {
            // "ftp:host" / "rtmp:…" style without slashes: not a web address either.
            val colon = s.indexOf(':')
            if (colon > 0 && s.substring(0, colon).lowercase() in setOf("ftp", "rtmp", "rtsp", "udp", "file", "mailto", "javascript", "data")) {
                return Result.Error(Invalid.UNSUPPORTED_SCHEME)
            }
            scheme = null
            rest = s
        }
        rest = rest.substringBefore('?').substringBefore('#').trimEnd('/')
        // A pasted API link: keep what's before the file name (the base path stays).
        val lastSlash = rest.lastIndexOf('/')
        if (lastSlash > 0 && rest.substring(lastSlash + 1).lowercase() in API_FILES) {
            rest = rest.substring(0, lastSlash).trimEnd('/')
        }
        if (rest.isEmpty()) return Result.Error(Invalid.NO_HOST)
        val authority = rest.substringBefore('/')
        if (authority.isEmpty() || authority.contains('@')) return Result.Error(Invalid.NO_HOST)
        val uri = try { URI("http://$rest") } catch (_: Exception) { null }
        val host = uri?.host
        if (host.isNullOrBlank()) {
            // URI leaves host null for a port that isn't a number ("provider.tv:80a").
            val hostPart = authority.substringBeforeLast(':', authority)
            return if (authority.contains(':') && hostPart.isNotEmpty() && !hostPart.contains('[')) Result.Error(Invalid.BAD_PORT)
            else Result.Error(Invalid.NO_HOST)
        }
        val port = uri.port
        if (authority.endsWith(":")) return Result.Error(Invalid.BAD_PORT)
        if (port != -1 && port !in 1..65535) return Result.Error(Invalid.BAD_PORT)
        if (scheme != null) return Result.Ok(listOf("$scheme://$rest"), schemeTyped = true)
        val candidates = when (port) {
            443 -> listOf("https://$rest")
            -1 -> listOf("https://$rest", "http://$rest")
            else -> listOf("http://$rest")
        }
        return Result.Ok(candidates, schemeTyped = false)
    }

    /** Plain-language problem with an address, for the field's error line. */
    fun message(reason: Invalid): String = when (reason) {
        Invalid.EMPTY -> "Enter the server address from your provider."
        Invalid.UNSUPPORTED_SCHEME -> "The server address should be a web address, like provider.tv:8080 or http://provider.tv:8080."
        Invalid.NO_HOST -> "That doesn't look like a server address. It looks like provider.tv:8080 or http://provider.tv:8080."
        Invalid.BAD_PORT -> "The number after the colon (the port) isn't right. It should be like :8080."
    }

    /** Address with scheme dropped and the host lowercased, for telling two spellings of one server apart. */
    internal fun sameServerKey(input: String): String? {
        val ok = normalize(input) as? Result.Ok ?: return null
        val rest = ok.primary.substringAfter("://")
        val authority = rest.substringBefore('/')
        return authority.lowercase() + rest.removePrefix(authority)
    }
}
