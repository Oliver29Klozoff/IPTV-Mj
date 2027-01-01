package com.iptvapp.util

import com.iptvapp.data.api.ChannelCount
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * How far one refresh of a provider's channels and groups is, in words and, where the total is
 * known, in percent. A provider doesn't say how long its list is, so a download shows how many
 * channels have come in so far; saving them shows how many of them all.
 */
class RefreshProgress {
    /** [percent] null: under way, but nobody can say how far. */
    data class Step(val text: String, val percent: Int? = null)

    /** Goes with the request for the channels. */
    val count = ChannelCount()

    private val step = MutableStateFlow(Step(DOWNLOADING))

    val now: Step get() = step.value

    fun downloading() {
        count.read.value = 0
        step.value = Step(DOWNLOADING)
    }

    fun saved(saved: Int, total: Int) {
        if (total > 0) step.value = Step("Saving channels… ${number(saved)} of ${number(total)}", (saved * 100L / total).toInt())
    }

    /** One of the short lists, like "movie groups". */
    fun loading(what: String) { step.value = Step("Loading $what…") }

    /** Does [work] and calls [show], on the caller's thread, for every step of it until it is done. */
    suspend fun <T> showing(show: (Step) -> Unit, work: suspend () -> T): T = coroutineScope {
        show(step.value)
        val following = launch {
            combine(step, count.read) { s, read ->
                if (s.text == DOWNLOADING && read > 0) Step("$DOWNLOADING ${number(read)} so far") else s
            }.distinctUntilChanged().collect { show(it) }
        }
        try { work() } finally { following.cancel() }
    }

    private companion object {
        const val DOWNLOADING = "Downloading channels…"
        fun number(n: Int) = "%,d".format(Locale.US, n)
    }
}
