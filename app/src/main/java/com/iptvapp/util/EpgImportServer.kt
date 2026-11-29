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
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom

/**
 * "Send a guide link from your phone": while the dialog is open, a tiny page on this device's
 * LAN address takes one pasted EPG / XMLTV link and hands it to [start]'s callback. The QR code
 * carries a one-time random path, so only the phone that scanned it can send a link (someone else
 * on the Wi-Fi who guesses the port gets a 404). The link may hold a login, so it is never logged.
 * Lives only as long as the dialog; [stop] closes the socket.
 */
class EpgImportServer(private val preferredPort: Int = 9481) {

    private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    // The connection being served, so Cancel cuts off a send that's still arriving.
    @Volatile private var client: Socket? = null
    private val token: String = newToken()

    /** The page's address (for the QR code), or null when there's no LAN address or no free port. */
    fun start(context: Context, onUrlReceived: (String) -> Unit): String? {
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
                    handleClient(accepted, onUrlReceived)
                    client = null
                } catch (e: Exception) {
                    if (running) Log.w(TAG, "request failed: ${e.javaClass.simpleName}")
                }
            }
        }.apply { isDaemon = true; name = "EpgImportServer"; start() }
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

    private fun handleClient(client: Socket, onUrlReceived: (String) -> Unit) {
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
                // Too long, or cut short: never save part of a link (it may hold the login).
                val body = if (contentLength in 1..MAX_BODY_BYTES) readBody(input, contentLength) else null
                val url = body?.let(::extractUrl)
                if (body == null) {
                    writeResponse(out, "400 Bad Request", "text/html; charset=utf-8",
                        page(sent = false, error = "That link didn't arrive in one piece. Paste it again and tap Send."))
                } else if (url != null && running) {
                    // Answer the phone first: saving closes the dialog, and that closes this socket.
                    writeResponse(out, "200 OK", "text/html; charset=utf-8", page(sent = true, error = null))
                    out.flush()
                    onUrlReceived(url)
                } else {
                    writeResponse(out, "400 Bad Request", "text/html; charset=utf-8",
                        page(sent = false, error = "That doesn't look like a web link. It should start with http:// or https://"))
                }
            } else {
                writeResponse(out, "200 OK", "text/html; charset=utf-8", page(sent = false, error = null))
            }
            out.flush()
        }
    }

    private fun page(sent: Boolean, error: String?): ByteArray {
        val content = if (sent) """
            <div class="icon">✓</div>
            <h2>Sent to your TV</h2>
            <p>MKTV saved the link and is downloading the guide. You can close this page.</p>
        """ else """
            <h2>Send a guide link to your TV</h2>
            <p>Paste the EPG or XMLTV link your provider sent you (email, WhatsApp or text).</p>
            ${if (error != null) "<p class=\"err\">${escape(error)}</p>" else ""}
            <form method="POST" action="/$token">
              <input type="url" name="url" inputmode="url" autocapitalize="off" autocorrect="off" spellcheck="false"
                placeholder="http://… or https://…" required autofocus>
              <button type="submit">Send to TV</button>
            </form>
        """
        return """
            <!DOCTYPE html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>MKTV · Send guide link</title>
            <style>
              body{background:#0e121a;color:#f1f4f8;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;margin:0;padding:32px 16px}
              .card{max-width:420px;margin:0 auto;background:#161d2b;border:1px solid #2a3445;border-radius:16px;padding:28px 20px}
              h2{margin:0 0 8px;font-size:22px}
              p{color:#a3adbd;font-size:15px;line-height:1.45;margin:0 0 18px}
              .err{color:#ffb4a8}
              .icon{font-size:44px;color:#06B6D4;margin-bottom:10px}
              input{width:100%;box-sizing:border-box;padding:14px 12px;background:#0b0f19;border:1.5px solid #334155;border-radius:10px;color:#fff;font-size:16px;margin-bottom:16px}
              input:focus{border-color:#06B6D4;outline:none}
              button{width:100%;padding:15px;background:#06B6D4;color:#061016;font-weight:700;font-size:17px;border:0;border-radius:10px}
              button:active{background:#0891b2}
            </style></head>
            <body><div class="card">$content</div></body></html>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
    }

    private fun writeResponse(out: OutputStream, status: String, contentType: String, body: ByteArray) {
        val header = "HTTP/1.1 $status\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
        out.write(header.toByteArray(StandardCharsets.UTF_8))
        out.write(body)
    }

    companion object {
        private const val TAG = "EpgImportServer"
        internal const val MAX_BODY_BYTES = 8 * 1024
        private const val MAX_LINE = 8 * 1024

        private fun newToken(): String {
            val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            return bytes.joinToString("") { "%02x".format(it) }
        }

        /**
         * The link from a form post (`url=…`) or a plain-text body, or null when it isn't an
         * http(s) link with a host. Quotes, spaces and line breaks pasted around it are dropped.
         */
        fun extractUrl(body: String): String? {
            val field = body.split('&').firstOrNull { it.startsWith("url=") }
            val raw = if (field != null) {
                try { URLDecoder.decode(field.removePrefix("url="), "UTF-8") } catch (_: Exception) { return null }
            } else body
            val url = raw.trim().trim('"', '\'', '<', '>').trim().replace(Regex("\\s+"), "")
            if (url.isEmpty() || url.length > MAX_BODY_BYTES) return null
            val scheme = url.substringBefore("://", "").lowercase()
            if (scheme != "http" && scheme != "https") return null
            val host = try { java.net.URI(url).host } catch (_: Exception) { null }
            return if (host.isNullOrBlank()) null else url
        }

        private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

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
