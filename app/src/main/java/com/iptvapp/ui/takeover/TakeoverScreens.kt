package com.iptvapp.ui.takeover

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.iptvapp.screensaver.ScreensaverGate
import com.iptvapp.takeover.Takeover
import com.iptvapp.ui.MktvActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * "Pixel wants to watch", over whatever plays here, with the seconds left to say no. The time runs
 * in Takeover: leaving this screen without an answer changes nothing.
 */
class TakeoverAskActivity : MktvActivity(), ScreensaverGate.Never {
    private var dialog: AlertDialog? = null
    private var ticking: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch { Takeover.ask.collect { if (it == null) finish() else show(it) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        Takeover.ask.value?.let(::show)
    }

    private fun show(ask: Takeover.Ask) {
        if (intent.getBooleanExtra(EXTRA_KEEP, false)) return stay(ask)
        dialog?.dismiss()
        fun left() = ((ask.endsAtMs - SystemClock.elapsedRealtime() + 999) / 1000).coerceAtLeast(0)
        fun message() = "Your provider won't allow another stream right now. MKTV stops here in ${left()} seconds."
        val d = AlertDialog.Builder(this)
            .setTitle("${ask.name} wants to watch")
            .setMessage(message())
            .setPositiveButton("Keep watching") { _, _ -> stay(ask) }
            .setNegativeButton("Let them watch") { _, _ -> ask.answer(stay = false) }
            // Back: somebody is here, and didn't say yes.
            .setOnCancelListener { stay(ask) }
            .show()
        d.setCanceledOnTouchOutside(false)
        // Once the window is up: OK on the remote keeps it.
        d.getButton(AlertDialog.BUTTON_POSITIVE)?.let { it.post { it.requestFocus() } }
        dialog = d
        ticking?.cancel()
        ticking = lifecycleScope.launch { while (left() > 0) { delay(250); d.setMessage(message()) } }
    }

    private fun stay(ask: Takeover.Ask) {
        ask.answer(stay = true)
        finish()
    }

    override fun onDestroy() {
        dialog?.dismiss()
        super.onDestroy()
    }

    companion object {
        /** From the notification's own button: no question on screen. */
        const val EXTRA_KEEP = "keep"
    }
}

/** What was playing here has stopped, because another device took over. Closing this carries on here. */
class WatchingElsewhereActivity : MktvActivity(), ScreensaverGate.Never {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { "Another device" }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        column.addView(words("$name is watching now", 26f, Color.WHITE))
        column.addView(words("MKTV stopped here so they could, because your provider doesn't allow both at once.", 16f, MUTED), row(12))
        val again = button("Watch here again", ACCENT) { finish() }
        column.addView(again, row(28))
        column.addView(button("Close MKTV", BUTTON) { moveTaskToBack(true) }, row(12))
        setContentView(ScrollView(this).apply { isFillViewport = true; isFocusable = false; setBackgroundColor(BG); addView(column) })
        again.requestFocus()
        again.post { again.requestFocus() }
    }

    /** Back in MKTV later, it goes on as if this had never been here. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) finish()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun row(top: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }

    private fun words(t: String, size: Float, color: Int) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); gravity = Gravity.CENTER; maxWidth = dp(560)
    }

    private fun button(label: String, color: Int, onClick: () -> Unit) = MaterialButton(this).apply {
        text = label; isAllCaps = false; textSize = 17f; minHeight = dp(56); minWidth = dp(260)
        setTextColor(Color.WHITE)
        backgroundTintList = ColorStateList.valueOf(color)
        strokeWidth = dp(3)
        // Which one the remote is on.
        strokeColor = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Color.WHITE, Color.TRANSPARENT))
        setOnClickListener { onClick() }
    }

    companion object {
        private const val EXTRA_NAME = "name"
        private val BG = Color.parseColor("#0B0F14")
        private val MUTED = Color.parseColor("#B8C1CC")
        private val ACCENT = Color.parseColor("#0A66C2")
        private val BUTTON = Color.parseColor("#1E2630")

        fun intent(c: Context, name: String): Intent = Intent(c, WatchingElsewhereActivity::class.java).putExtra(EXTRA_NAME, name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
    }
}
