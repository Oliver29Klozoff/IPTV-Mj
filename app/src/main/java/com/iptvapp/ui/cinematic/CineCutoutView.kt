package com.iptvapp.ui.cinematic

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/** The screen's background, all of it except a rounded opening the picture under this screen shows through. */
class CineCutoutView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x33FFFFFF }
    private val path = Path()
    private val radius = 10 * resources.displayMetrics.density

    /** In this view's own coordinates; null: no opening. */
    var opening: RectF? = null
        set(value) { if (field != value) { field = value; rebuild() } }

    fun setColor(color: Int) { fill.color = color; invalidate() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = rebuild()

    private fun rebuild() {
        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        path.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        opening?.let { path.addRoundRect(it, radius, radius, Path.Direction.CW) }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(path, fill)
        opening?.let {
            line.strokeWidth = resources.displayMetrics.density
            canvas.drawRoundRect(it, radius, radius, line)
        }
    }
}
