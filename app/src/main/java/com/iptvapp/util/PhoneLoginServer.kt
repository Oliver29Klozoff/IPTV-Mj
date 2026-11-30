package com.iptvapp.util

/**
 * "Log in from your phone" (the login screen): the phone fills in the server, username and password
 * the provider sent, and they arrive here, so nobody types a login with a TV remote. The plumbing
 * (one-time path, LAN only, nothing logged) is [LanFormServer]'s.
 */
class PhoneLoginServer(preferredPort: Int = 9482) : LanFormServer<PhoneLoginServer.Login>(preferredPort) {

    data class Login(val serverUrl: String, val username: String, val password: String) {
        // Never print a login by accident (logs, crash reports).
        override fun toString() = "Login(…)"
    }

    override val title = "Log in"

    override val rejection = "Fill in all three: the server address (like http://provider.tv:8080), your username and your password."

    override fun parse(body: String): Login? = parseLogin(body)

    override fun content(sent: Boolean, error: String?): String = if (sent) """
        <div class="icon">✓</div>
        <h2>Sent to your TV</h2>
        <p>MKTV is signing in now. You can close this page.</p>
    """ else """
        <h2>Log in to MKTV on your TV</h2>
        <p>Copy these from the message your provider sent you (email, WhatsApp or text).</p>
        ${if (error != null) "<p class=\"err\">${escape(error)}</p>" else ""}
        <form method="POST" action="/$token">
          <label for="s">Server address</label>
          <input id="s" type="text" name="s" inputmode="url" autocapitalize="off" autocorrect="off" spellcheck="false"
            placeholder="http://provider.tv:8080" required autofocus>
          <label for="u">Username</label>
          <input id="u" type="text" name="u" autocapitalize="off" autocorrect="off" spellcheck="false" autocomplete="off" required>
          <label for="p">Password</label>
          <input id="p" type="password" name="p" autocapitalize="off" autocorrect="off" spellcheck="false" autocomplete="off" required>
          <button type="submit">Send to TV</button>
        </form>
    """

    companion object {
        /**
         * The login from a form post (`s=…&u=…&p=…`), or null without a usable server or username.
         * A server pasted without http:// gets it (providers often send just "provider.tv:8080");
         * spaces, quotes and line breaks pasted around any field are dropped.
         */
        fun parseLogin(body: String): Login? {
            val fields = LanFormServer.formFields(body) ?: return null
            // Quotes and brackets pasted around a link are dropped from the server only: a password
            // may really start or end with one. Username and password are trimmed, as typed ones are.
            var server = fields["s"].orEmpty().trim().trim('"', '\'', '<', '>').replace(Regex("\\s+"), "")
            val username = fields["u"].orEmpty().trim()
            val password = fields["p"].orEmpty().trim()
            // All three, as the login screen itself requires: refused here, the phone can still fix it.
            if (server.isEmpty() || username.isEmpty() || password.isEmpty()) return null
            if (!server.contains("://")) server = "http://$server"
            val scheme = server.substringBefore("://").lowercase()
            if (scheme != "http" && scheme != "https") return null
            // The host is checked before trailing slashes go, or "http://" would pass as "http:".
            val host = try { java.net.URI(server).host } catch (_: Exception) { null }
            if (host.isNullOrBlank()) return null
            return Login(server.trimEnd('/'), username, password)
        }
    }
}
