package com.iptvapp.util

import java.net.URLDecoder

/**
 * "Send a guide link from your phone" (Settings → EPG URL): the phone pastes one EPG / XMLTV link
 * and it arrives here. The server plumbing (one-time path, LAN only, never logged) is
 * [LanFormServer]'s.
 */
class EpgImportServer(preferredPort: Int = 9481) : LanFormServer<String>(preferredPort) {

    override val title = "Send guide link"

    override val rejection = "That doesn't look like a web link. It should start with http:// or https://"

    override fun parse(body: String): String? = extractUrl(body)

    override fun content(sent: Boolean, error: String?): String = if (sent) """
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

    companion object {
        internal const val MAX_BODY_BYTES = LanFormServer.MAX_BODY_BYTES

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
    }
}
