package com.iptvapp.util

import android.net.Uri
import android.util.Base64
import org.json.JSONObject

/**
 * The login QR code: Settings → Share login shows it, and the login screen's "Scan a login QR"
 * reads it. `mktv://restore?d=<base64url JSON {s, u, p}>`, the format the login screen has always
 * read (a bare payload without the link part is accepted too). It is the login itself, not a
 * pointer to it, so whoever scans it can sign in: the Share screen says so.
 */
object LoginShareCode {

    data class Login(val serverUrl: String, val username: String, val password: String) {
        override fun toString() = "Login(…)"
    }

    fun encode(serverUrl: String, username: String, password: String): String {
        val json = JSONObject().put("s", serverUrl).put("u", username).put("p", password).toString()
        val payload = Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return "mktv://restore?d=$payload"
    }

    /** The login in a scanned code or link, or null when it isn't one (or has no server/username). */
    fun decode(raw: String): Login? {
        val text = raw.trim()
        val encoded = try {
            val uri = Uri.parse(text)
            if (uri.scheme == "mktv" && uri.host == "restore") uri.getQueryParameter("d") ?: return null else text
        } catch (_: Exception) { text }
        val json = try {
            JSONObject(String(Base64.decode(encoded, Base64.URL_SAFE), Charsets.UTF_8))
        } catch (_: Exception) { return null }
        val server = json.optString("s").trim()
        val username = json.optString("u").trim()
        if (server.isEmpty() || username.isEmpty()) return null
        return Login(server, username, json.optString("p"))
    }
}
