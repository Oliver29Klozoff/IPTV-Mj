package com.iptvapp.ui.login

import com.iptvapp.util.LoginProblem
import com.iptvapp.util.Resource
import com.iptvapp.util.ServerAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

/**
 * First-time sign-in, start to "ready to watch", kept out of the Activity so it survives rotation
 * and is testable. One sign-in at a time ([start] is ignored while one runs, so a double tap or a
 * phone send during a typed sign-in never logs in twice). The stages are the real ones:
 *
 * 1. [Stage.CONNECTING] — the sign-in request is on its way (each address [ServerAddress] gives,
 *    in order; https → http only when [LoginProblem.allowsHttpFallback] says so).
 * 2. [Stage.VERIFYING] — the server answered; the answer is being checked.
 * 3. [Stage.LOADING_CHANNELS] — signed in (the login is saved now, never before); live channels
 *    load. [beforeCatalog] runs first (backup restore puts favorites in place for this load).
 * 4. Done: [State.Ready]. The TV guide, movies and series carry on loading in the background on
 *    Home; nothing waits for them.
 *
 * A failure before step 3 leaves the saved login untouched and keeps what was typed ([State.Failed]).
 */
class LoginFlow(
    private val scope: CoroutineScope,
    /** Signs in to one address; calls the callback once the server answers. Saves the login on success. */
    private val authenticate: suspend (url: String, username: String, password: String, onResponse: () -> Unit) -> Resource<*>,
    /** Loads live channels; returns how many there are now, or the failure. */
    private val loadChannels: suspend () -> Result<Int>,
    private val isOnline: () -> Boolean,
    /** Speculative https try on an address typed without one: give up on it after this long. */
    private val httpsProbeTimeoutMs: Long = 15_000L,
) {

    enum class Stage { CONNECTING, VERIFYING, LOADING_CHANNELS }

    enum class Field { SERVER, USERNAME, PASSWORD }

    sealed class State {
        object Idle : State()
        data class Working(val stage: Stage) : State()
        /** Nothing was saved; the form keeps its values. [fieldErrors] point at what to fix. */
        data class Failed(
            val problem: LoginProblem?,
            val detail: String? = null,
            val fieldErrors: Map<Field, String> = emptyMap(),
        ) : State()
        /**
         * Signed in and saved. [liveChannels] is how many live channels there are; 0 with no
         * [catalogProblem] means the provider sent none ([LoginProblem.EMPTY_CATALOG]).
         * [catalogProblem] is a failed channel load (Home tries again).
         */
        data class Ready(val serverUrl: String, val liveChannels: Int, val catalogProblem: LoginProblem? = null) : State()
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private var job: Job? = null

    val isBusy: Boolean get() = job?.isActive == true

    /**
     * Starts signing in, or returns false (doing nothing) when a sign-in is already running or the
     * form has problems (then [state] is [State.Failed] with [State.Failed.fieldErrors]).
     */
    fun start(server: String, username: String, password: String, beforeCatalog: (suspend () -> Unit)? = null): Boolean {
        if (isBusy) return false
        val errors = validate(server, username, password)
        if (errors.isNotEmpty()) {
            _state.value = State.Failed(null, fieldErrors = errors)
            return false
        }
        val address = ServerAddress.normalize(server) as ServerAddress.Result.Ok
        val u = username.trim()
        val p = password.trim()
        _state.value = State.Working(Stage.CONNECTING)
        job = scope.launch {
            val signedInAt = signIn(address, u, p) ?: return@launch
            _state.value = State.Working(Stage.LOADING_CHANNELS)
            try { beforeCatalog?.invoke() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            val loaded = try { loadChannels() } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
            _state.value = loaded.fold(
                onSuccess = { n -> State.Ready(signedInAt, n) },
                onFailure = { e -> State.Ready(signedInAt, 0, LoginProblem.classify(e, isOnline())) },
            )
        }
        return true
    }

    /**
     * Stops a sign-in the provider hasn't answered yet. Once it has (checking, saving, loading
     * channels) setup runs to the end, so a cancel can never land between saving the login and
     * reporting it.
     */
    fun cancel(): Boolean {
        val s = _state.value
        if (s !is State.Working || s.stage != Stage.CONNECTING) return false
        job?.cancel()
        job = null
        _state.value = State.Idle
        return true
    }

    /** Back to the form (after a failure was shown, or after Ready was used). */
    fun reset() {
        if (!isBusy) _state.value = State.Idle
    }

    /** The address it signed in with, or null after a failure (already reported in [state]). */
    private suspend fun signIn(address: ServerAddress.Result.Ok, username: String, password: String): String? {
        var last: State.Failed? = null
        for ((i, url) in address.candidates.withIndex()) {
            val speculative = !address.schemeTyped && address.candidates.size > 1 && i == 0
            _state.value = State.Working(Stage.CONNECTING)
            var answered = false
            val onResponse = { answered = true; _state.value = State.Working(Stage.VERIFYING) }
            val result = if (speculative) {
                // The time limit only covers waiting for an answer: once the server has answered,
                // checking and saving the login are never cut off (and never retried over http).
                coroutineScope {
                    var timedOut = false
                    val call = async { authenticate(url, username, password, onResponse) }
                    val timer = launch {
                        delay(httpsProbeTimeoutMs)
                        if (!answered) { timedOut = true; call.cancel() }
                    }
                    try {
                        call.await()
                    } catch (e: CancellationException) {
                        if (!timedOut) throw e
                        Resource.Error("timeout", java.net.SocketTimeoutException("secure address didn't answer in time"))
                    } finally {
                        timer.cancel()
                    }
                }
            } else {
                authenticate(url, username, password, onResponse)
            }
            if (result is Resource.Success<*>) return url
            val error = result as? Resource.Error
            val problem = LoginProblem.classify(error?.cause, isOnline())
            val detail = (error?.cause as? com.iptvapp.util.ProviderLoginException)?.detail
            last = State.Failed(problem, detail, fieldErrorsFor(problem))
            // Only an address typed without https:// or http:// gets a second try, and never after
            // a secure-connection (certificate) failure.
            if (!speculative || !problem.allowsHttpFallback) break
        }
        _state.value = last ?: State.Failed(LoginProblem.UNKNOWN)
        return null
    }

    /** How one row of the setup checklist looks. */
    enum class Mark { PENDING, ACTIVE, DONE, BACKGROUND, FAILED }

    companion object {
        /**
         * Someone already signed in goes straight to Home — unless first-time setup is on screen
         * (the login is saved part-way through it, e.g. when the screen is rotated while loading).
         */
        fun skipLogin(loggedIn: Boolean, state: State): Boolean =
            loggedIn && state !is State.Working && state !is State.Ready

        /** Rows: connecting, checking the account, loading channels, preparing the guide, ready. */
        const val STAGE_ROWS = 5

        /** The checklist for [state] — only what has really happened is ticked. */
        fun marks(state: State): List<Mark> = when (state) {
            is State.Idle, is State.Failed -> List(STAGE_ROWS) { Mark.PENDING }
            is State.Working -> when (state.stage) {
                Stage.CONNECTING -> listOf(Mark.ACTIVE, Mark.PENDING, Mark.PENDING, Mark.PENDING, Mark.PENDING)
                Stage.VERIFYING -> listOf(Mark.DONE, Mark.ACTIVE, Mark.PENDING, Mark.PENDING, Mark.PENDING)
                Stage.LOADING_CHANNELS -> listOf(Mark.DONE, Mark.DONE, Mark.ACTIVE, Mark.PENDING, Mark.PENDING)
            }
            is State.Ready -> when {
                state.catalogProblem != null -> listOf(Mark.DONE, Mark.DONE, Mark.FAILED, Mark.PENDING, Mark.PENDING)
                state.liveChannels == 0 -> listOf(Mark.DONE, Mark.DONE, Mark.FAILED, Mark.PENDING, Mark.PENDING)
                // The guide fills in on Home as channels are shown: it is under way, not finished.
                else -> listOf(Mark.DONE, Mark.DONE, Mark.DONE, Mark.BACKGROUND, Mark.DONE)
            }
        }

        /** The failure in words for the screen, TalkBack and the phone page (never holds the login). */
        fun describe(failed: State.Failed): String? {
            val p = failed.problem ?: return null
            val detail = failed.detail
            return when {
                p == LoginProblem.ACCOUNT_INACTIVE && detail != null ->
                    "${p.title}. Your provider says this account is \"$detail\". Contact your provider to renew it."
                detail != null && detail.startsWith("HTTP ") -> "${p.title}. ${p.message} ($detail)"
                else -> "${p.title}. ${p.message}"
            }
        }

        /** Problems with the form itself, field by field (empty when it can be sent). */
        fun validate(server: String, username: String, password: String): Map<Field, String> = buildMap {
            val address = ServerAddress.normalize(server)
            if (address is ServerAddress.Result.Error) put(Field.SERVER, ServerAddress.message(address.reason))
            if (username.isBlank()) put(Field.USERNAME, "Enter the username from your provider.")
            if (password.isBlank()) put(Field.PASSWORD, "Enter the password from your provider.")
        }

        /** Which field a sign-in failure points at, for the field's error line. */
        fun fieldErrorsFor(problem: LoginProblem): Map<Field, String> = when (problem) {
            LoginProblem.DNS, LoginProblem.INVALID_ADDRESS, LoginProblem.CONNECTION_FAILED ->
                mapOf(Field.SERVER to "Check this address.")
            LoginProblem.BAD_CREDENTIALS ->
                mapOf(Field.USERNAME to "Check your username.", Field.PASSWORD to "Check your password.")
            else -> emptyMap()
        }
    }
}
