package com.iptvapp.util

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/**
 * "Send it from your phone": while a dialog shows a QR code, a tiny page on this device's LAN
 * address takes a form from the phone and hands the parsed result to [start]'s callback.
 *
 * Safety, since what's sent may be a login:
 * - The QR code carries a random 128-bit path ([token]), compared in constant time; any other path
 *   gets a 404 and nothing of its body is read, so someone else on the Wi-Fi who finds the port
 *   can't use it.
 * - A session lasts `ttlMs` (15 minutes) from [start]; after that every request is refused with
 *   "this code has expired".
 * - At most [MAX_POSTS] sends per session, then it locks.
 * - With [tracksOutcome], one result at a time: while the device works on it ([State.WORKING])
 *   more sends are turned away, and once the owner calls [markDone] the session is used up.
 * - Bodies over [MAX_BODY_BYTES] or cut short are never read in part. Nothing sent is logged.
 * - Pages are sent with no-store, no-referrer, nosniff and a content security policy that only
 *   lets the page talk back to this address.
 * - Lives only as long as the dialog: [stop] closes the socket, and nothing arriving after that is
 *   handed on.
 *
 * Subclasses give the page ([content]) and turn the posted body into a result ([parse]).
 */
abstract class LanFormServer<T : Any>(
    private val preferredPort: Int,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    enum class State { WAITING, WORKING, FAILED, DONE }

    private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    // The connection being served, so Cancel cuts off a send that's still arriving.
    @Volatile private var client: Socket? = null
    protected val token: String = newToken()
    // The page's path, for tests.
    internal val path: String get() = "/$token"
    @Volatile private var startedAt: Long = clock()
    private val posts = AtomicInteger(0)
    @Volatile var state: State = State.WAITING
        private set
    @Volatile private var stateMessage: String? = null
    @Volatile private var expiryReported = false

    /** The posted body as a result, or null with [rejectionFor] saying why. */
    protected abstract fun parse(body: String): T?

    /** Shown when [parse] returns null. */
    protected abstract val rejection: String

    /** Why [body] was refused, in words for the phone. */
    protected open fun rejectionFor(body: String): String = rejection

    /** The page's card content: the form ([sent] false, with [error] if any) or the thank-you. */
    protected abstract fun content(sent: Boolean, error: String?): String

    protected abstract val title: String

    /**
     * True when the owner reports back how the result went ([markWorking] is automatic on
     * receipt, then [markFailed] or [markDone]); the phone page can follow along via `/status`.
     */
    protected open val tracksOutcome: Boolean = false

    /** The longest POST body read; longer ones are refused whole. */
    protected open val maxBodyBytes: Int = MAX_BODY_BYTES

    /** A POST with an `a=` action other than sending the form (e.g. reading a pasted message). */
    protected open fun handleAction(action: String, fields: Map<String, String>, js: Boolean): Reply? = null

    class Reply(val status: String, val contentType: String, val body: ByteArray, internal val deliver: Any? = null)

    /**
     * The page's address (for the QR code), or null when there's no LAN address or no free port.
     * [onExpired] runs (on a background thread) once the session's time is up.
     */
    fun start(context: Context, onExpired: (() -> Unit)? = null, onReceived: (T) -> Unit): String? {
        if (running) return null
        val ip = findLanIpv4(context) ?: return null
        val socket = bind() ?: return null
        serverSocket = socket
        startedAt = clock()
        running = true
        try { socket.soTimeout = 1000 } catch (_: Exception) {}
        Thread {
            while (running) {
                try {
                    val accepted = socket.accept()
                    client = accepted
                    handleClient(accepted, onReceived)
                    client = null
                } catch (_: SocketTimeoutException) {
                    // Wakes up each second to notice the session running out.
                } catch (e: Exception) {
                    if (running) Log.w(TAG, "request failed: ${e.javaClass.simpleName}")
                }
                if (running && isExpired() && !expiryReported) {
                    expiryReported = true
                    onExpired?.invoke()
                }
            }
        }.apply { isDaemon = true; name = javaClass.simpleName; start() }
        return "http://$ip:${socket.localPort}/$token"
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
        try { client?.close() } catch (_: Exception) {}
        serverSocket = null
        client = null
    }

    val isRunning: Boolean get() = running

    fun isExpired(): Boolean = clock() - startedAt >= ttlMs

    /** The result is being used (signing in). More sends wait until [markFailed]. */
    fun markWorking(message: String? = null) { if (state != State.DONE) { state = State.WORKING; stateMessage = message } }

    /** The result didn't work; [message] (no secrets) is shown on the phone, which can send again. */
    fun markFailed(message: String) { if (state != State.DONE) { state = State.FAILED; stateMessage = message } }

    /** Finished: the session is used up and refuses further sends. */
    fun markDone(message: String? = null) { state = State.DONE; stateMessage = message }

    /**
     * A reply that carried a result couldn't be sent, so the result is never used. [respond] already
     * marked the session working; without this every later send got "already working" until a rescan.
     */
    internal fun deliveryFailed(reply: Reply) {
        if (reply.deliver != null && state == State.WORKING) { state = State.WAITING; stateMessage = null }
    }

    // The usual port first so the address looks the same each time; any free one if it's taken.
    private fun bind(): ServerSocket? {
        for (port in listOf(preferredPort, 0)) {
            try {
                return ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(port)) }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun handleClient(client: Socket, onReceived: (T) -> Unit) {
        client.use { sock ->
            sock.soTimeout = 8000
            val input = BufferedInputStream(sock.getInputStream())
            val requestLine = readLine(input) ?: return
            var contentLength = 0
            var headerCount = 0
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                if (++headerCount > MAX_HEADERS) return
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0).orEmpty()
            val path = parts.getOrNull(1).orEmpty()
            // Only read a body for the right path: a stranger's guess gets nothing read at all.
            val body = if (method.equals("POST", ignoreCase = true) && routeOf(path) != Route.NONE) {
                if (contentLength in 1..maxBodyBytes) readBody(input, contentLength) else null
            } else null
            val reply = respond(method, path, body, tooLong = contentLength > maxBodyBytes)
            try {
                val out = sock.getOutputStream()
                writeResponse(out, reply)
                out.flush()
            } catch (e: java.io.IOException) {
                // The phone went away before hearing back: nothing is handed on, so let it send again.
                deliveryFailed(reply)
                return
            }
            // Answer the phone first: using the result may close the dialog, and that closes this socket.
            // Closed while it was on its way: never hand it on.
            @Suppress("UNCHECKED_CAST")
            (reply.deliver as? T)?.let { if (running) onReceived(it) }
        }
    }

    private enum class Route { NONE, PAGE, STATUS }

    private fun routeOf(rawPath: String): Route {
        val path = rawPath.substringBefore('?').trimEnd('/')
        return when {
            tokenMatches(path, "/$token") -> Route.PAGE
            tokenMatches(path, "/$token/status") -> Route.STATUS
            else -> Route.NONE
        }
    }

    /**
     * The answer to one request. [body] is the POST body, or null when there was none or it was
     * too long / cut short. A [Reply.deliver] result is handed to the owner after the reply is sent.
     */
    internal fun respond(method: String, rawPath: String, body: String?, tooLong: Boolean = false): Reply {
        val route = routeOf(rawPath)
        if (route == Route.NONE) {
            return Reply("404 Not Found", TEXT, "Not found. Scan the code again.".toByteArray())
        }
        val expired = isExpired()
        if (route == Route.STATUS) {
            val s = when {
                state == State.DONE -> "done"
                expired -> "expired"
                posts.get() > MAX_POSTS -> "locked"
                else -> state.name.lowercase()
            }
            val msg = when (s) {
                "expired" -> EXPIRED_TEXT
                "locked" -> LOCKED_TEXT
                else -> stateMessage
            }
            return jsonReply("200 OK", "{\"state\":\"$s\",\"message\":${jsonString(msg)}}")
        }
        val isPost = method.equals("POST", ignoreCase = true)
        val fields = if (isPost && body != null) formFields(body) ?: emptyMap() else emptyMap()
        // Also in the query (`?js=1`), so a body that was too long to read still gets an answer the page understands.
        val js = fields["js"] == "1" || rawPath.substringAfter('?', "").split('&').contains("js=1")
        fun refuse(status: String, message: String): Reply =
            if (js) jsonReply(status, "{\"ok\":false,\"error\":${jsonString(message)}}")
            else htmlReply(status, notice(message))

        if (state == State.DONE) return refuse("410 Gone", stateMessage ?: DONE_TEXT)
        if (expired) return refuse("410 Gone", EXPIRED_TEXT)
        if (!isPost) return htmlReply("200 OK", content(sent = false, error = null))

        if (posts.incrementAndGet() > MAX_POSTS) return refuse("429 Too Many Requests", LOCKED_TEXT)
        if (body == null) {
            val msg = if (tooLong) "That was too long to send. Paste just the part of the message with the server, username and password."
                else "That didn't arrive in one piece. Try again and tap Send."
            return if (js) refuse("400 Bad Request", msg) else htmlReply("400 Bad Request", content(sent = false, error = msg))
        }
        val action = fields["a"].orEmpty()
        if (action.isNotEmpty()) {
            return handleAction(action, fields, js) ?: refuse("400 Bad Request", "Unknown request.")
        }
        if (tracksOutcome && state == State.WORKING) {
            return refuse("409 Conflict", "MKTV is already working on the last one you sent. Wait a moment.")
        }
        val result = parse(body)
        if (result == null) {
            val msg = rejectionFor(body)
            return if (js) refuse("400 Bad Request", msg) else htmlReply("400 Bad Request", content(sent = false, error = msg))
        }
        if (tracksOutcome) markWorking()
        return if (js) Reply("200 OK", JSON, "{\"ok\":true}".toByteArray(), deliver = result)
        else Reply("200 OK", HTML, page(content(sent = true, error = null)), deliver = result)
    }

    protected fun htmlReply(status: String, cardContent: String) = Reply(status, HTML, page(cardContent))

    protected fun jsonReply(status: String, json: String) = Reply(status, JSON, json.toByteArray(StandardCharsets.UTF_8))

    private fun notice(message: String) = "<h2>${escape(title)}</h2><p class=\"err\" role=\"alert\">${escape(message)}</p>"

    private fun page(cardContent: String): ByteArray = """
        <!DOCTYPE html><html lang="en"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <meta name="referrer" content="no-referrer">
        <title>MKTV · ${escape(title)}</title>
        <style>
          body{background:#0e121a;color:#f1f4f8;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;margin:0;padding:24px 16px}
          .card{max-width:440px;margin:0 auto;background:#161d2b;border:1px solid #2a3445;border-radius:16px;padding:24px 20px}
          h2{margin:0 0 8px;font-size:22px}
          p{color:#a3adbd;font-size:15px;line-height:1.45;margin:0 0 16px}
          label{display:block;color:#dfe5ee;font-size:15px;font-weight:600;margin:0 0 6px}
          small{display:block;color:#8d98aa;font-size:13px;margin:-10px 0 14px}
          .err{color:#ffb4a8}
          .ok{color:#86efac}
          .ferr{color:#ffb4a8;font-size:14px;margin:-10px 0 14px}
          .icon{font-size:44px;color:#06B6D4;margin-bottom:10px}
          input,textarea{width:100%;box-sizing:border-box;padding:14px 12px;background:#0b0f19;border:1.5px solid #334155;border-radius:10px;color:#fff;font-size:16px;margin-bottom:16px;font-family:inherit}
          input:focus,textarea:focus{border-color:#06B6D4;outline:none}
          input[aria-invalid=true]{border-color:#ff8a7a}
          .pw{display:flex;gap:8px;align-items:flex-start}
          .pw input{flex:1}
          button{width:100%;padding:15px;background:#06B6D4;color:#061016;font-weight:700;font-size:17px;border:0;border-radius:10px;cursor:pointer}
          button:active{background:#0891b2}
          button:focus-visible,summary:focus-visible{outline:3px solid #fff;outline-offset:2px}
          button.alt{background:#243044;color:#f1f4f8}
          .pw button{width:auto;padding:14px 14px;font-size:15px;background:#243044;color:#f1f4f8}
          details{background:#101724;border:1px solid #2a3445;border-radius:12px;padding:12px 14px;margin:0 0 18px}
          summary{cursor:pointer;font-weight:600;color:#dfe5ee}
          details p{margin:10px 0 12px}
          .status{background:#101724;border:1px solid #2a3445;border-radius:12px;padding:14px;margin:0 0 16px}
        </style></head>
        <body><main class="card">$cardContent</main></body></html>
    """.trimIndent().toByteArray(StandardCharsets.UTF_8)

    private fun writeResponse(out: OutputStream, reply: Reply) {
        val header = "HTTP/1.1 ${reply.status}\r\nContent-Type: ${reply.contentType}\r\nContent-Length: ${reply.body.size}\r\n" +
            "Cache-Control: no-store\r\nPragma: no-cache\r\nReferrer-Policy: no-referrer\r\n" +
            "X-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n" +
            "Content-Security-Policy: $CSP\r\nConnection: close\r\n\r\n"
        out.write(header.toByteArray(StandardCharsets.UTF_8))
        out.write(reply.body)
    }

    companion object {
        private const val TAG = "LanFormServer"
        const val HTML = "text/html; charset=utf-8"
        private const val JSON = "application/json; charset=utf-8"
        private const val TEXT = "text/plain; charset=utf-8"
        const val MAX_BODY_BYTES = 8 * 1024
        private const val MAX_LINE = 8 * 1024
        private const val MAX_HEADERS = 64
        /** Sends per session (a few typos are fine; a script trying passwords is not). */
        const val MAX_POSTS = 20
        const val DEFAULT_TTL_MS = 15 * 60 * 1000L
        internal const val CSP = "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; " +
            "connect-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'; img-src 'none'"
        const val EXPIRED_TEXT = "This code has expired. Close it on the screen you scanned and open it again for a new one."
        const val LOCKED_TEXT = "Too many tries with this code. Close it on the screen you scanned and open a new one."
        const val DONE_TEXT = "This code has already been used. You can close this page."

        private fun newToken(): String {
            val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            return bytes.joinToString("") { "%02x".format(it) }
        }

        /** Constant-time comparison, so response timing says nothing about how much of a guess was right. */
        internal fun tokenMatches(given: String, expected: String): Boolean =
            MessageDigest.isEqual(given.toByteArray(StandardCharsets.UTF_8), expected.toByteArray(StandardCharsets.UTF_8))

        fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&#39;")

        /** [s] as a JSON string literal (null → null), safe inside a page too. */
        fun jsonString(s: String?): String {
            if (s == null) return "null"
            val sb = StringBuilder("\"")
            for (c in s) when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' || c == '<' || c == '>' || c == '&' || c == ' ' || c == ' ' -> sb.append("\\u%04x".format(c.code))
                else -> sb.append(c)
            }
            return sb.append('"').toString()
        }

        /** The form's fields (`a=1&b=2`, URL-decoded), or null when the body can't be decoded. */
        fun formFields(body: String): Map<String, String>? = try {
            body.split('&').filter { it.contains('=') }.associate {
                java.net.URLDecoder.decode(it.substringBefore('='), "UTF-8") to
                    java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
        } catch (_: Exception) { null }

        private fun readLine(input: BufferedInputStream): String? {
            val buf = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b == -1) return if (buf.size() == 0) null else buf.toString("UTF-8")
                if (b == '\n'.code) break
                if (b != '\r'.code) buf.write(b)
                if (buf.size() > MAX_LINE) return null
            }
            return buf.toString("UTF-8")
        }

        /** Exactly [length] bytes, or null when the connection ends first. */
        private fun readBody(input: BufferedInputStream, length: Int): String? {
            val bytes = ByteArray(length)
            var read = 0
            while (read < length) {
                val r = input.read(bytes, read, length - read)
                if (r == -1) return null
                read += r
            }
            return String(bytes, 0, read, StandardCharsets.UTF_8)
        }

        /**
         * The IPv4 address a phone on the same Wi-Fi can reach: the Wi-Fi or Ethernet (Shield)
         * network's, never a VPN's tunnel address (which the default network is while one runs).
         */
        @Suppress("DEPRECATION")
        private fun findLanIpv4(context: Context): String? = try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            fun ipv4(network: android.net.Network) = cm.getLinkProperties(network)?.linkAddresses
                ?.map { it.address }
                ?.filterIsInstance<Inet4Address>()
                ?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                ?.hostAddress
            fun isLan(network: android.net.Network): Boolean {
                val caps = cm.getNetworkCapabilities(network) ?: return false
                if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) return false
                return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
            }
            val active = cm.activeNetwork
            val lan = listOfNotNull(active?.takeIf(::isLan)) + cm.allNetworks.filter(::isLan)
            lan.firstNotNullOfOrNull(::ipv4)
        } catch (_: Exception) {
            null
        }
    }
}
