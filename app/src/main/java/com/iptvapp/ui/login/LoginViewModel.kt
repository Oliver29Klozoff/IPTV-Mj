package com.iptvapp.ui.login

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.util.Resource
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * The login screen's sign-in ([LoginFlow]), owned here so it carries on through rotation and the
 * screen picks up where it was. Nickname and guide link are saved only once the sign-in works.
 */
@HiltViewModel
class LoginViewModel @Inject constructor(
    private val repository: XtreamRepository,
    private val prefs: PreferencesManager,
    @ApplicationContext private val appContext: Context,
) : ViewModel() {

    private val flow = LoginFlow(
        scope = viewModelScope,
        authenticate = { url, u, p, onResponse -> repository.authenticate(url, u, p, onResponse) },
        loadChannels = { loadLiveChannels() },
        isOnline = { isOnline(appContext) },
    )

    val state: StateFlow<LoginFlow.State> = flow.state

    val isBusy: Boolean get() = flow.isBusy

    /**
     * A backup chosen on the login screen, restored by the next sign-in that works for the backup's
     * own account (a retry after a failed one included). Never into another account: its favorites
     * and channel numbers are that provider's ids. Cleared once restored, or when the person backs
     * out of the form.
     */
    var pendingBackup: BackupRestore.Pending? = null

    /**
     * Signs in (see [LoginFlow.start]); false when one is already running or the form has problems.
     * [pendingBackup] is restored once signed in (if it's this account's), before the channels
     * load, so its favorites land on them.
     */
    fun login(
        server: String,
        username: String,
        password: String,
        nickname: String = "",
        epgUrl: String = "",
    ): Boolean {
        val backup = pendingBackup?.takeIf { it.isFor(server, username) }
        return flow.start(server, username, password) { afterSignIn(nickname, epgUrl, backup) }
    }

    private suspend fun afterSignIn(nickname: String, epgUrl: String, backup: BackupRestore.Pending?) {
        // Always, empty too: a new login must not keep the last provider's name.
        prefs.setServerNickname(nickname.trim())
        if (epgUrl.isNotBlank()) prefs.setEpgUrl(epgUrl.trim())
        if (backup != null) {
            try {
                BackupRestore.restore(appContext, prefs, repository, backup.uri)
                if (pendingBackup === backup) pendingBackup = null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("RESTORE", "Restore failed: ${e.javaClass.simpleName}")
            }
        }
    }

    fun cancel(): Boolean = flow.cancel()

    fun reset() = flow.reset()

    // Live channels now, so there's something to watch at once; Home loads movies, series and the
    // guide in the background after (firstSetupCatalogPending).
    private suspend fun loadLiveChannels(): Result<Int> = coroutineScope {
        val categories = async { repository.fetchLiveCategories() }
        val streams = async { repository.fetchLiveStreams() }
        categories.await()
        val result = streams.await()
        prefs.setFirstSetupCatalogPending(true)
        if (result is Resource.Error) Result.failure(result.cause ?: Exception("channels didn't load"))
        else Result.success(repository.getChannelCount())
    }

    companion object {
        fun isOnline(context: Context): Boolean = try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true // Can't tell: don't blame the connection.
        }
    }
}
