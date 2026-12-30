package com.iptvapp.ui.cinematic

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.iptvapp.R

/** A list to choose from, sliding up from the bottom of a phone, with a box to find one in a long list. */
object CineSheet {

    /** [marked]: kept (a favorite category). [header]: a line of text, not a choice. */
    data class Choice(val id: String, val label: String, val chosen: Boolean = false, val marked: Boolean = false, val header: Boolean = false)

    /** [choices] with a line above each that starts another provider ([above]: one entry per choice). */
    fun underHeadings(choices: List<Choice>, above: List<String?>): List<Choice> =
        choices.flatMapIndexed { i, c -> listOfNotNull(above.getOrNull(i)?.let { Choice("heading:$i", it, header = true) }, c) }

    fun show(
        activity: Activity, style: CineStyle, title: String, hint: String, choices: List<Choice>,
        onHold: ((Choice) -> Boolean)? = null, onPick: (Choice) -> Unit,
    ): BottomSheetDialog {
        val s = style
        val dialog = BottomSheetDialog(activity)
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setTag(R.id.theme_engine_skip, true)
            background = GradientDrawable().apply {
                val r = s.dp(18).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setColor(androidx.core.graphics.ColorUtils.blendARGB(s.theme.surfaceColor, 0xFFFFFFFF.toInt(), 0.04f))
            }
            setPadding(0, s.dp(10), 0, 0)
        }
        column.addView(View(activity).apply {
            background = GradientDrawable().apply { cornerRadius = s.dp(2).toFloat(); setColor(0x40FFFFFF) }
        }, LinearLayout.LayoutParams(s.dp(36), s.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = s.dp(8) })
        column.addView(TextView(activity).apply {
            text = title
            textSize = 20f
            typeface = ResourcesCompat.getFont(activity, R.font.barlow_semibold)
            setTextColor(s.text)
            setPadding(s.dp(20), 0, s.dp(20), s.dp(8))
        })
        val rows = Rows(s, choices, { c -> if (onHold?.invoke(c) == true) dialog.dismiss() }) { dialog.dismiss(); onPick(it) }
        if (choices.count { !it.header } > FIND_FROM) column.addView(EditText(activity).apply {
            this.hint = hint
            textSize = 16f
            typeface = ResourcesCompat.getFont(activity, R.font.barlow_medium)
            setTextColor(s.text)
            setHintTextColor(s.textMuted)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            maxLines = 1
            background = GradientDrawable().apply { cornerRadius = s.dp(10).toFloat(); setColor(0x1AFFFFFF) }
            setPadding(s.dp(14), 0, s.dp(14), 0)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(t: android.text.Editable?) = rows.find(t?.toString().orEmpty())
            })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, s.dp(46)).apply { setMargins(s.dp(16), 0, s.dp(16), s.dp(8)) })
        column.addView(RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = rows
            itemAnimator = null
            clipToPadding = false
            setPadding(0, 0, 0, s.dp(20))
            val at = choices.indexOfFirst { it.chosen }
            if (at > 3) scrollToPosition(at - 2)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        dialog.setContentView(column)
        (column.parent as? View)?.setBackgroundColor(0)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        // A phone on its side: as wide as is comfortable to read, not the whole screen.
        dialog.behavior.maxWidth = s.dp(560)
        dialog.show()
        return dialog
    }

    private const val FIND_FROM = 12

    private class Rows(private val s: CineStyle, private val all: List<Choice>, private val hold: (Choice) -> Unit, private val pick: (Choice) -> Unit) :
        RecyclerView.Adapter<Rows.Holder>() {
        private var shown = all
        class Holder(val root: LinearLayout, val label: TextView, val mark: ImageView) : RecyclerView.ViewHolder(root)

        @Suppress("NotifyDataSetChanged")
        fun find(text: String) {
            val words = text.trim().lowercase().split(' ').filter { it.isNotEmpty() }
            shown = if (words.isEmpty()) all else all.filter { c -> !c.header && words.all { it in c.label.lowercase() } }
            notifyDataSetChanged()
        }

        override fun getItemCount() = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val ctx = parent.context
            val label = TextView(ctx).apply {
                textSize = 16f
                typeface = ResourcesCompat.getFont(ctx, R.font.barlow_medium)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val mark = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_INSIDE }
            val root = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = s.dp(50)
                setPadding(s.dp(20), 0, s.dp(16), 0)
                addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(mark, LinearLayout.LayoutParams(s.dp(22), s.dp(22)))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                isFocusable = true
            }
            return Holder(root, label, mark)
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val c = shown[position]
            h.label.text = c.label
            h.label.textSize = if (c.header) 13f else 16f
            h.label.setTextColor(if (c.header) s.textMuted else if (c.chosen) s.accent.start else s.text)
            h.mark.setImageResource(if (c.chosen) R.drawable.ic_cp_check else R.drawable.ic_cp_star_on)
            h.mark.imageTintList = android.content.res.ColorStateList.valueOf(s.accent.start)
            h.mark.visibility = if (c.chosen || c.marked) View.VISIBLE else View.GONE
            h.root.isClickable = !c.header
            h.root.setBackgroundResource(if (c.header) 0 else R.drawable.home_tab_bg)
            h.root.setOnClickListener(if (c.header) null else View.OnClickListener { pick(c) })
            h.root.setOnLongClickListener(if (c.header) null else View.OnLongClickListener { hold(c); true })
        }
    }
}
