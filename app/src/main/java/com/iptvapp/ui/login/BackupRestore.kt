package com.iptvapp.ui.login

import android.content.Context
import android.net.Uri
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.repository.XtreamRepository
import org.json.JSONObject

/**
 * The login screen's "Restore from a backup file": its login, settings and favorites. Favorites
 * and custom channel numbers are stored as pending and given out when this login's channels load.
 */
object BackupRestore {

    /** The login saved in a backup, or null when it has none (an old backup, or not an MKTV file). */
    data class SavedLogin(val serverUrl: String, val username: String, val password: String) {
        override fun toString() = "SavedLogin(…)"
    }

    /** A backup waiting for its account's sign-in to work. */
    class Pending(val uri: Uri, private val server: String, private val username: String) {
        /** Whether a sign-in with [server] / [username] is the backup's own account (http/https and case of the host aside). */
        fun isFor(server: String, username: String): Boolean = sameAccount(this.server, this.username, server, username)
        override fun toString() = "Pending(…)"
    }

    fun sameAccount(serverA: String, userA: String, serverB: String, userB: String): Boolean {
        val a = com.iptvapp.util.ServerAddress.sameServerKey(serverA) ?: return false
        val b = com.iptvapp.util.ServerAddress.sameServerKey(serverB) ?: return false
        return a == b && userA.trim() == userB.trim()
    }

    fun savedLogin(json: JSONObject): SavedLogin? {
        val serverUrl = json.optString("serverUrl", "")
        val username = json.optString("username", "")
        if (serverUrl.isEmpty() || username.isEmpty()) return null
        return SavedLogin(serverUrl, username, json.optString("password", ""))
    }

    fun read(context: Context, uri: Uri): JSONObject? {
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return null
        return JSONObject(text)
    }

    suspend fun restore(context: Context, prefs: PreferencesManager, repository: XtreamRepository, uri: Uri) {
        val json = read(context, uri) ?: return
        android.util.Log.d("RESTORE", "Restoring from backup")

        // Prefs
        json.optString("epgUrl", "").takeIf { it.isNotEmpty() }?.let { prefs.setEpgUrl(it) }
        json.optString("preferredFormat", "").takeIf { it.isNotEmpty() }?.let { prefs.setPreferredFormat(it) }
        if (json.has("epgAutoRefreshHours")) prefs.setEpgAutoRefreshHours(json.optInt("epgAutoRefreshHours", 0))
        if (json.has("epgRefreshMissingOnly")) prefs.setEpgRefreshMissingOnly(json.optBoolean("epgRefreshMissingOnly", false))
        if (json.has("usaOnlyChannels")) prefs.setUsaOnlyChannels(json.optBoolean("usaOnlyChannels", true))
        if (json.has("showMovies")) prefs.setShowMovies(json.optBoolean("showMovies", true))
        if (json.has("showSeries")) prefs.setShowSeries(json.optBoolean("showSeries", true))

        // Favorite categories
        val favCatArray = json.optJSONArray("favoriteCategoryIds")
        if (favCatArray != null) {
            val ids = (0 until favCatArray.length()).map { favCatArray.getString(it) }.toSet()
            android.util.Log.d("RESTORE", "Restoring ${ids.size} favorite categories")
            prefs.setFavoriteLiveCategoryIds(ids)
        }

        // Favorite channels - store for later since channels may not be in DB yet
        val favChanArray = json.optJSONArray("favoriteChannelIds")
        if (favChanArray != null) {
            val ids = (0 until favChanArray.length()).map { favChanArray.getInt(it) }
            android.util.Log.d("RESTORE", "Saving ${ids.size} favorite channel IDs for later restore")
            prefs.setPendingFavoriteChannelIds(ids.toSet())
        }

        // Settings → Channel Numbers, and your own channel numbers: given out once this login's
        // channels load (the same wait as the favorites above).
        json.optString("lcnMode", "").takeIf { it.isNotEmpty() }?.let {
            prefs.setLcnMode(com.iptvapp.data.channel.LcnMode.fromId(it))
        }
        if (json.has("directNumberTuning")) prefs.setDirectNumberTuning(json.optBoolean("directNumberTuning", true))
        json.optJSONObject("customChannelNumbers")?.let { obj ->
            val numbers = obj.keys().asSequence().mapNotNull { key: String ->
                val id = key.toIntOrNull() ?: return@mapNotNull null
                val n = obj.optInt(key, 0)
                if (n > 0) id to n else null
            }.toList()
            repository.setPendingCustomChannelNumbers(numbers)
        }

        // App start already scheduled background work from the settings it had then (none, on a
        // fresh install); bring it in line with the restored ones now, not at the next start.
        com.iptvapp.worker.BackgroundWork.syncAll(context.applicationContext, prefs)

        android.util.Log.d("RESTORE", "Restore complete")
    }
}
