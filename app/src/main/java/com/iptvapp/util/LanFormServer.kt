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
import java.nio.charset.StandardCharsets
import java.security.SecureRandom

/**
 * "Send it from your phone": while a dialog shows a QR code, a tiny page on this device's LAN
 * address takes one form from the phone and hands the parsed result to [start]'s callback. The QR
 * code carries a one-time random path, so only the phone that scanned it can send (someone else on
 * the Wi-Fi who guesses the port gets a 404). What's sent may hold a login, so it is never logged.
 * Lives only as long as the dialog; [stop] closes the socket.
 *
 * Subclasses give the page ([page]) and turn the posted body into a result ([parse]).
 */
abstract class LanFormServer<T : Any>(private val preferredPort: Int) {

    private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    // The connection being served, so Cancel cuts off a send that's still arriving.
    @Volatile private var client: Socket? = null
    protected val token: String = newToken()

    /** The posted body as a result, or null with [rejection] saying why. */
    protected abstract fun parse(body: String): T?

    /** Shown when [parse] returns null. */
    protected abstract val rejection: String

    /** The page's card content: the form ([sent] false, with [error] if any) or the thank-you. */
    protected abstract fun content(sent: Boolean, error: String?): String

    protected abstract val title: String

    /** The page's address (for the QR code), or null when there's no LAN address or no free port. */
    fun start(context: Context, onReceived: (T) -> Unit): String? {
        if (running) return null
        val ip = findLanIpv4(context) ?: return null
        val socket = bind() ?: return null
        serverSocket = socket
        running = true
        Thread {
            while (running) {
                try {
                    val accepted = socket.accept()
                    client = accepted
                    handleClient(accepted, onReceived)
                    client = null
                } catch (e: Exception) {
                    if (running) Log.w(TAG, "request failed: ${e.javaClass.simpleName}")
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
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0).orEmpty()
            val path = parts.getOrNull(1).orEmpty().substringBefore('?')
            val out = sock.getOutputStream()
            if (path.trimEnd('/') != "/$token") {
                writeResponse(out, "404 Not Found", "text/plain; charset=utf-8", "Not found. Scan the code on the TV again.".toByteArray())
                return
            }
            if (method.equals("POST", ignoreCase = true)) {
                // Too long, or cut short: never use part of it (it may hold a login).
                val body = if (contentLength in 1..MAX_BODY_BYTES) readBody(input, contentLength) else null
                val result = body?.let(::parse)
                if (body == null) {
                    writeResponse(out, "400 Bad Request", HTML, page(sent = false, error = "That didn't arrive in one piece. Try again and tap Send."))
                } else if (result != null && running) {
                    // Answer the phone first: using the result closes the dialog, and that closes this socket.
                    writeResponse(out, "200 OK", HTML, page(sent = true, error = null))
                    out.flush()
                    onReceived(result)
                } else {
                    writeResponse(out, "400 Bad Request", HTML, page(sent = false, error = rejection))
                }
            } else {
                writeResponse(out, "200 OK", HTML, page(sent = false, error = null))
            }
            out.flush()
        }
    }

    private fun page(sent: Boolean, error: String?): ByteArray = """
        <!DOCTYPE html><html><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <title>MKTV · ${escape(title)}</title>
        <style>
          body{background:#0e121a;color:#f1f4f8;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;margin:0;padding:32px 16px}
          .card{max-width:420px;margin:0 auto;background:#161d2b;border:1px solid #2a3445;border-radius:16px;padding:28px 20px}
          h2{margin:0 0 8px;font-size:22px}
          p{color:#a3adbd;font-size:15px;line-height:1.45;margin:0 0 18px}
          label{display:block;color:#c9d1dc;font-size:14px;margin:0 0 6px}
          .err{color:#ffb4a8}
          .icon{font-size:44px;color:#06B6D4;margin-bottom:10px}
          input{width:100%;box-sizing:border-box;padding:14px 12px;background:#0b0f19;border:1.5px solid #334155;border-radius:10px;color:#fff;font-size:16px;margin-bottom:16px}
          input:focus{border-color:#06B6D4;outline:none}
          button{width:100%;padding:15px;background:#06B6D4;color:#061016;font-weight:700;font-size:17px;border:0;border-radius:10px}
          button:active{background:#0891b2}
        </style></head>
        <body><div class="card">${content(sent, error)}</div></body></html>
    """.trimIndent().toByteArray(StandardCharsets.UTF_8)

    private fun writeResponse(out: OutputStream, status: String, contentType: String, body: ByteArray) {
        val header = "HTTP/1.1 $status\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
        out.write(header.toByteArray(StandardCharsets.UTF_8))
        out.write(body)
    }

    companion object {
        private const val TAG = "LanFormServer"
        private const val HTML = "text/html; charset=utf-8"
        const val MAX_BODY_BYTES = 8 * 1024
        private const val MAX_LINE = 8 * 1024

        private fun newToken(): String {
            val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            return bytes.joinToString("") { "%02x".format(it) }
        }

        fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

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
