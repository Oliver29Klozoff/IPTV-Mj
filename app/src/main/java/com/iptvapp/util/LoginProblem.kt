package com.iptvapp.util

import java.io.EOFException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException

/**
 * Why a sign-in failed, in words someone without IPTV know-how can act on. Each reason is only
 * picked when the actual error says so (see [LoginProblem.classify]); anything else is [UNKNOWN].
 * Messages never contain the address, username, password or the raw error text, so they are
 * safe to show, speak (TalkBack) and send to the phone page.
 */
enum class LoginProblem(val title: String, val message: String) {
    BAD_CREDENTIALS(
        "Username or password not accepted",
        "Your provider didn't accept this username and password. Check them against your provider's message — capital letters matter.",
    ),
    ACCOUNT_INACTIVE(
        "Account not active",
        "Your provider says this account isn't active (it may have expired or been paused). Contact your provider to renew it.",
    ),
    ACCESS_DENIED(
        "Provider refused the connection",
        "The provider's server refused this sign-in. Check your details; if they're right, your provider may be blocking this device or network.",
    ),
    INVALID_ADDRESS(
        "Server address not recognised",
        "That address answered, but not like a TV service sign-in. Check the server address — it usually looks like provider.tv:8080.",
    ),
    UNEXPECTED_RESPONSE(
        "Couldn't confirm the login",
        "The server answered without confirming the login. Check the server address, username and password.",
    ),
    DNS(
        "Server not found",
        "No server was found at that address. Check the spelling of the server address.",
    ),
    TIMEOUT(
        "Server took too long",
        "The server didn't answer in time. It may be busy or the address may be wrong. Try again in a moment.",
    ),
    TLS(
        "Secure connection failed",
        "A secure (https) connection to this server couldn't be made safely. If your provider gave you an address starting with http://, type it exactly like that.",
    ),
    NO_INTERNET(
        "No internet connection",
        "This device isn't connected to the internet. Check Wi-Fi or the network cable, then try again.",
    ),
    CONNECTION_FAILED(
        "Couldn't reach the server",
        "The server didn't accept a connection. Check the server address and port (the number after the colon).",
    ),
    SERVER_ERROR(
        "Provider's server had a problem",
        "Your provider's server had a problem answering. Try again in a few minutes.",
    ),
    EMPTY_CATALOG(
        "No live channels yet",
        "You're signed in, but your provider hasn't sent any live channels for this account.",
    ),
    UNKNOWN(
        "Couldn't sign in",
        "Something went wrong while signing in. Check your details and try again.",
    );

    /**
     * Whether trying the plain http address after this failure on the https one is allowed. Only
     * for failures that say nothing about the secure connection being unsafe: never after a
     * certificate or handshake error ([TLS]), and not when the answer was about the account.
     */
    val allowsHttpFallback: Boolean
        get() = this == CONNECTION_FAILED || this == TIMEOUT || this == INVALID_ADDRESS || this == UNEXPECTED_RESPONSE

    companion object {
        /**
         * The reason for [error] (any exception from the sign-in request, possibly wrapped).
         * [online] is whether the device has a working network at all; it turns "can't resolve"
         * and "can't connect" into [NO_INTERNET] instead of blaming the address.
         */
        fun classify(error: Throwable?, online: Boolean): LoginProblem {
            if (error == null) return if (online) UNKNOWN else NO_INTERNET
            // Network-level failures are blamed on the connection when there's no network at all;
            // an answer from the provider (ProviderLoginException) proves there is one.
            fun net(p: LoginProblem) = if (online) p else NO_INTERNET
            var e: Throwable? = error
            var depth = 0
            while (e != null && depth < 8) {
                when (e) {
                    is ProviderLoginException -> return e.problem
                    is UnknownHostException -> return net(DNS)
                    is SocketTimeoutException -> return net(TIMEOUT)
                    is kotlinx.coroutines.TimeoutCancellationException -> return net(TIMEOUT)
                    is SSLException, is CertificateException -> return TLS
                    is ConnectException, is NoRouteToHostException, is PortUnreachableException -> return net(CONNECTION_FAILED)
                    // OkHttp's call timeout.
                    is InterruptedIOException -> if (e.message?.contains("timeout", ignoreCase = true) == true) return net(TIMEOUT)
                    // Not JSON (a web page, a login portal, nothing): not a TV service sign-in address.
                    is com.google.gson.JsonParseException, is EOFException -> return INVALID_ADDRESS
                    is IllegalStateException -> if (e.message?.startsWith("Expected ") == true) return INVALID_ADDRESS
                    // OkHttp/Retrofit refusing to build a request for the address.
                    is IllegalArgumentException -> if (e.message?.contains("url", ignoreCase = true) == true) return INVALID_ADDRESS
                }
                e = e.cause
                depth++
            }
            return net(UNKNOWN)
        }

        /** The reason for an HTTP status the sign-in request got back. */
        fun forHttpStatus(code: Int): LoginProblem = when (code) {
            // Xtream panels refuse a wrong login with auth:0, not 401: a 401/403 usually comes from
            // something in front of the panel (proxy, CDN, block), so it's not blamed on the password.
            401, 403, 451 -> ACCESS_DENIED
            404, 405, 410 -> INVALID_ADDRESS
            in 500..599 -> SERVER_ERROR
            else -> UNEXPECTED_RESPONSE
        }

        /** The provider's own short status word ("Expired", "Banned"), cleaned for display, or null. */
        fun statusWord(raw: String?): String? =
            raw?.filter { it.isLetter() || it == ' ' }?.trim()?.take(24)?.takeIf { it.isNotEmpty() }
    }
}

/** A sign-in the provider answered but refused, with the reason. Its message never holds the login. */
class ProviderLoginException(val problem: LoginProblem, val detail: String? = null) :
    Exception(problem.title + (detail?.let { " ($it)" } ?: ""))

/**
 * Throws a [ProviderLoginException] unless the provider's sign-in answer accepts the login.
 * `auth: 0` (or no account details at all) is a refused username/password; an account the
 * provider marks anything but Active ("Expired", "Banned", "Disabled") is [LoginProblem.ACCOUNT_INACTIVE].
 */
fun checkLoginAnswer(body: com.iptvapp.data.api.XtreamAuthResponse) {
    // Gson leaves fields null when the server leaves them out, whatever the Kotlin types say.
    // Read through Any? with a type check, so the compiler can't drop the null test.
    val rawInfo: Any? = body.userInfo
    val info = rawInfo as? com.iptvapp.data.api.UserInfo
        ?: throw ProviderLoginException(LoginProblem.UNEXPECTED_RESPONSE)
    val auth = authFlag(info.auth)
    if (auth == 0) throw ProviderLoginException(LoginProblem.BAD_CREDENTIALS)
    val rawStatus: Any? = info.status
    val status = rawStatus as? String
    if (status == null) {
        // Signed-in answers always carry a status; without one it's the refusal shape.
        throw ProviderLoginException(if (auth == null) LoginProblem.UNEXPECTED_RESPONSE else LoginProblem.BAD_CREDENTIALS)
    }
    if (!status.trim().equals("Active", ignoreCase = true)) {
        throw ProviderLoginException(LoginProblem.ACCOUNT_INACTIVE, LoginProblem.statusWord(status))
    }
}

/** The `auth` flag as 1/0, or null when missing or unreadable. */
internal fun authFlag(e: com.google.gson.JsonElement?): Int? {
    if (e == null || !e.isJsonPrimitive) return null
    val p = e.asJsonPrimitive
    return when {
        p.isBoolean -> if (p.asBoolean) 1 else 0
        p.isNumber -> p.asInt
        p.isString -> p.asString.trim().toIntOrNull()
        else -> null
    }
}
