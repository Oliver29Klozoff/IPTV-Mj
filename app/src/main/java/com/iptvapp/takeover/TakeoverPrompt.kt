package com.iptvapp.takeover

import android.os.SystemClock
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The pop-up of a player whose provider said that the account is busy: who has it, and "Watch here
 * instead". One question for each thing that is opened, however often its player tries meanwhile.
 */
class TakeoverPrompt(
    private val activity: AppCompatActivity,
    /** The small player on a home screen, which plays by itself too. */
    private val small: Boolean,
    /** Stop trying: the other device is being asked. */
    private val hold: () -> Unit,
    /** Try again now, with all attempts. */
    private val tryAgain: () -> Unit,
    private val say: (String) -> Unit,
    /** Busy, but there is nobody to ask. */
    private val nobody: () -> Unit = {},
) {
    private var about = ""
    private var job: Job? = null
    private var dialog: AlertDialog? = null
    private var freeUntilMs = 0L
    private var holderName = ""

    /** The other device let go, and the provider hasn't noticed yet: keep trying. */
    val freeing: Boolean get() = SystemClock.elapsedRealtime() < freeUntilMs
    /** What to say meanwhile. */
    val freeingText: String get() = "$holderName stopped. Waiting for your provider…"
    /** The other device is being asked: nothing to try until it answers. */
    var asking = false
        private set
    /** Looked, and no other MKTV has the login. */
    var nobodyAnswered = false
        private set

    /** [address] was refused. [certain]: because the account is busy, the provider says. */
    fun refused(address: String, certain: Boolean) {
        if (address.isEmpty() || address == about || freeing || asking || dialog?.isShowing == true) return
        clear()
        about = address
        job = activity.lifecycleScope.launch {
            val inquiry = Takeover.look(activity, address, certain, small)
            if (inquiry == null || inquiry.holders.isEmpty() || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                nobodyAnswered = inquiry != null && inquiry.holders.isEmpty()
                if (certain) nobody()
                return@launch
            }
            show(inquiry)
        }
    }

    /** It plays, or something else was opened. */
    fun clear() {
        job?.cancel()
        job = null
        dialog?.dismiss()
        dialog = null
        about = ""
        freeUntilMs = 0L
        asking = false
        nobodyAnswered = false
    }

    private fun show(inquiry: TakeoverAsker.Inquiry) {
        val watching = inquiry.holders.filter { it.watching }
        val b = AlertDialog.Builder(activity).setTitle("Your provider is in use")
        when {
            watching.isEmpty() -> b
                .setMessage("${inquiry.holders.first().name} is recording with this login. A recording is never stopped from another device.")
                .setPositiveButton("OK", null)
            watching.size == 1 -> b
                .setMessage("${watching[0].name} is watching with this login, and your provider won't allow another stream right now.")
                .setPositiveButton("Watch here instead") { _, _ -> take(inquiry, watching[0]) }
                .setNegativeButton("Not now") { _, _ -> Takeover.notNow(inquiry) }
            else -> b
                .setTitle("Your provider is in use. Watch here instead of:")
                .setItems(watching.map { it.name }.toTypedArray()) { _, i -> take(inquiry, watching[i]) }
                .setNegativeButton("Not now") { _, _ -> Takeover.notNow(inquiry) }
        }
        b.setOnCancelListener { Takeover.notNow(inquiry) }
        dialog = b.show()
    }

    private fun take(inquiry: TakeoverAsker.Inquiry, holder: Holder) {
        dialog = null
        asking = true
        holderName = holder.name
        hold()
        say("Asking ${holder.name}…")
        job = activity.lifecycleScope.launch {
            val answer = Takeover.take(activity, inquiry, holder)
            asking = false
            if (answer != Answer.STOPPED) Takeover.notNow(inquiry)
            when (answer) {
                Answer.STOPPED -> { freeUntilMs = SystemClock.elapsedRealtime() + FREEING_MS; say(freeingText) }
                Answer.KEPT -> tell("Someone is still watching on ${holder.name}")
                Answer.RECORDING -> tell("${holder.name} is recording, so it keeps the stream")
                Answer.NONE -> tell("${holder.name} didn't answer")
            }
            tryAgain()
        }
    }

    private fun tell(what: String) = Toast.makeText(activity, what, Toast.LENGTH_LONG).show()

    private companion object {
        /** Providers go on counting a closed stream for a while. */
        const val FREEING_MS = 60_000L
    }
}
