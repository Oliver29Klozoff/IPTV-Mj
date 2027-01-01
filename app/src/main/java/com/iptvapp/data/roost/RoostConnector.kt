package com.iptvapp.data.roost

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.iptvapp.data.api.XtreamAuthResponse
import com.iptvapp.data.api.XtreamUrlBuilder
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.util.LoginProblem
import com.iptvapp.util.ProviderLoginException
import com.iptvapp.util.ServerAddress
import com.iptvapp.util.checkLoginAnswer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/** Settings → Connect to Roost: tries both addresses with one login, then saves them as one provider. */
class RoostConnector @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: PreferencesManager,
    private val repository: XtreamRepository,
    client: OkHttpClient,
) {
    // Each address as typed, not through the routes saved before.
    private val client = client.newBuilder().apply { interceptors().remove(ServerRoutes.interceptor) }
        .connectTimeout(6, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()

    /** Through the saved routes: whichever address works where this device is. [client] is the app's own here, not the one above. */
    private val routed = client.newBuilder().callTimeout(12, TimeUnit.SECONDS).build()

    enum class Answer { OK, WRONG_LOGIN, ACCOUNT_OFF, NOT_HOME, NOT_ROOST, NO_ANSWER }

    /** [url]: the address that answered, or the one to save. [full]: it said what Roost only says to its own network. */
    data class Checked(val url: String, val answer: Answer, val full: Boolean = false)

    data class Tested(val home: Checked, val away: Checked?) {
        val works get() = home.answer == Answer.OK || away?.answer == Answer.OK
        val refused get() = listOfNotNull(home, away).any { it.answer == Answer.WRONG_LOGIN || it.answer == Answer.ACCOUNT_OFF }
        val allWell get() = home.answer == Answer.OK && (away == null || away.answer == Answer.OK)
    }

    /** What the screen starts with: the Roost already here, if there is one. [index] as everywhere (-1: the main provider). */
    data class Existing(val index: Int, val home: String, val away: String, val username: String, val password: String)

    suspend fun existing(): Existing? = withContext(Dispatchers.IO) {
        val main = prefs.credentials.first()
        val all = listOfNotNull(Existing(-1, main.serverUrl, "", main.username, main.password).takeIf { main.isLoggedIn && main.serverUrl.isNotBlank() }) +
            prefs.getExtraServersWithNick().mapIndexedNotNull { i, s -> Existing(i, s[0], "", s[1], s[2]).takeIf { s.getOrElse(6) { "xtream" } != "m3u" && s[0].isNotBlank() } }
        val roost = all.firstOrNull { ServerRoutes.routeFor(it.home) != null }
            ?: all.firstOrNull { prefs.groupProviders(com.iptvapp.data.local.ServerCredentials(it.home, it.username, it.password, true), "live").isNotEmpty() }
        roost?.copy(away = ServerRoutes.routeFor(roost.home)?.away.orEmpty())
    }

    suspend fun test(home: String, away: String, username: String, password: String): Tested = coroutineScope {
        val h = async(Dispatchers.IO) { check(candidates(home, atHome = true), username, password, isHome = true) }
        val a = async(Dispatchers.IO) { if (away.isBlank()) null else check(candidates(away, atHome = false), username, password, isHome = false) }
        Tested(h.await(), a.await())
    }

    /** What the saved Roost says now. Signs in anew, as the number of streams changes by the minute. */
    suspend fun status(roost: Existing): RoostStatus = withContext(Dispatchers.IO) {
        val (answer, login, from) = signIn(routed, roost.home, roost.username, roost.password)
        if (login == null) return@withContext RoostStatus(answer)
        val home = roost.home.toHttpUrlOrNull()
        RoostStatus.of(login, away = if (roost.away.isBlank()) null else from?.host != home?.host || from?.port != home?.port)
    }

    private fun check(urls: List<String>, username: String, password: String, isHome: Boolean): Checked {
        var last: Checked? = null
        for (url in urls) {
            val now = checkOne(url, username, password, isHome)
            if (now.answer == Answer.OK) return now
            // One that said something tells more than one that didn't answer.
            if (last == null || last.answer == Answer.NO_ANSWER) last = now
        }
        return last ?: Checked("", Answer.NO_ANSWER)
    }

    private fun checkOne(url: String, username: String, password: String, isHome: Boolean): Checked {
        // The login is only sent home once it's known that Roost is there.
        if (isHome && !ServerRoutes.isRoost(url)) return Checked(url, notRoost(url))
        val (answer, login) = signIn(client, url, username, password)
        return Checked(url, answer, full = login != null && listsEverything(login))
    }

    /** [login]: the whole answer, only when it's [Answer.OK]. [from]: the address that gave it. */
    private data class SignedIn(val answer: Answer, val login: JsonObject? = null, val from: okhttp3.HttpUrl? = null)

    private fun signIn(client: OkHttpClient, url: String, username: String, password: String): SignedIn {
        val api = XtreamUrlBuilder(url, username, password).apiUrl().toHttpUrlOrNull() ?: return SignedIn(Answer.NO_ANSWER)
        val request = Request.Builder().url(api.newBuilder().addQueryParameter("username", username).addQueryParameter("password", password).build()).build()
        return try {
            client.newCall(request).execute().use { r ->
                if (r.code == 401) return SignedIn(Answer.WRONG_LOGIN)
                if (r.code == 403) return SignedIn(if (r.peekBody(1024).string().contains("home network")) Answer.NOT_HOME else Answer.ACCOUNT_OFF)
                if (!r.isSuccessful) return SignedIn(Answer.NO_ANSWER)
                val json = try { Gson().fromJson(r.peekBody(256 * 1024).string(), JsonObject::class.java) } catch (_: Exception) { null } ?: return SignedIn(Answer.NOT_ROOST)
                checkLoginAnswer(Gson().fromJson(json, XtreamAuthResponse::class.java))
                SignedIn(Answer.OK, json, r.request.url)
            }
        } catch (e: ProviderLoginException) {
            SignedIn(when (e.problem) {
                LoginProblem.BAD_CREDENTIALS -> Answer.WRONG_LOGIN
                LoginProblem.ACCOUNT_INACTIVE -> Answer.ACCOUNT_OFF
                else -> Answer.NOT_ROOST
            })
        } catch (_: IOException) {
            SignedIn(Answer.NO_ANSWER)
        } catch (_: RuntimeException) {
            SignedIn(Answer.NOT_ROOST)
        }
    }

    private fun notRoost(url: String): Answer = try {
        client.newCall(Request.Builder().url("$url/").build()).execute().use { r ->
            if (r.code == 403 && r.peekBody(1024).string().contains("home network")) Answer.NOT_HOME else Answer.NOT_ROOST
        }
    } catch (_: Exception) { Answer.NO_ANSWER }

    /** Saves the tested addresses. Returns the provider's index, for downloading its channels; [isNew] when it was added. */
    data class Saved(val index: Int, val isNew: Boolean, val reloadMain: Boolean)

    suspend fun save(tested: Tested, username: String, password: String): Saved {
        val home = tested.home.url
        val extras = prefs.getExtraServersWithNick()
        val main = prefs.credentials.first()
        val here = existing()
        // The one already here, by its address or, after a move, by what the screen started with. Another person's login is another provider.
        fun mine(url: String, user: String) = user == username && (ServerRoutes.sameServer(url, home) || here?.home == url)
        val index = if (main.isLoggedIn && mine(main.serverUrl, main.username)) -1
            else extras.indexOfFirst { it.getOrElse(6) { "xtream" } != "m3u" && mine(it[0], it[1]) }.takeIf { it >= 0 }
        val old = when (index) { null -> null; -1 -> main.serverUrl; else -> extras[index][0] }
        // Before the edit, which would take the old away address along.
        if (old != null && !ServerRoutes.sameServer(old, home)) ServerRoutes.save(context, old, null, false)
        saveRoute(tested)
        return when (index) {
            null -> {
                prefs.saveExtraServersWithNick(extras + listOf(listOf(home, username, password, "Roost", "")))
                Saved(extras.size, isNew = true, reloadMain = false)
            }
            -1 -> Saved(-1, isNew = false, reloadMain = repository.applyPrimaryProviderEdit(home, username, password))
            else -> {
                val s = extras[index]
                repository.applyExtraProviderEdit(index, home, username, password, s[3], s[4])
                Saved(index, isNew = false, reloadMain = false)
            }
        }
    }

    /** Only the addresses: the login screen signs in itself. */
    fun saveRoute(tested: Tested) = ServerRoutes.save(context, tested.home.url, tested.away?.url, tested.away?.full == true)

    companion object {
        /**
         * Whether the lists at this address are complete. Roost itself says "roost"; its service for away from home does
         * too since it offers searching, but there it can't tell devices apart and says so.
         */
        internal fun listsEverything(login: JsonObject): Boolean {
            val roost = login.get("roost")?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
            return !roost.has("library") || roost.get("device")?.toString() == "true"
        }

        const val PORT = 8180

        /** Why an address can't be used, for under its field; null when it can. */
        fun problem(typed: String): String? = (ServerAddress.normalize(typed) as? ServerAddress.Result.Error)?.let {
            if (it.reason == ServerAddress.Invalid.BAD_PORT) "The number after the colon isn't right. Roost's is usually :$PORT."
            else "That doesn't look like an address."
        }

        /** What to try for a typed address, in order. Roost at home is plain http on its own port unless typed otherwise. */
        fun candidates(typed: String, atHome: Boolean): List<String> {
            val ok = ServerAddress.normalize(typed) as? ServerAddress.Result.Ok ?: return emptyList()
            if (ok.schemeTyped) return ok.candidates
            val rest = ok.primary.substringAfter("://")
            val hasPort = rest.substringBefore('/').contains(Regex(":\\d+$"))
            // A VPN home (Tailscale) ends at Roost itself, as at home.
            val direct = atHome || rest.substringBefore('/').substringBefore(':').let { it.matches(Regex("100\\.\\d+\\.\\d+\\.\\d+")) || it.endsWith(".ts.net", true) }
            return when {
                !direct -> ok.candidates.filter { it.startsWith("https") }.ifEmpty { ok.candidates }
                hasPort -> ok.candidates
                else -> listOf("http://" + rest.substringBefore('/') + ":$PORT" + rest.removePrefix(rest.substringBefore('/')))
            }
        }
    }
}
