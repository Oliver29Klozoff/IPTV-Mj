package com.iptvapp.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/** A QR code with numbered steps under it ("Log in from your phone", "Share login"). */
object QrCodeDialog {

    fun bitmap(text: String, px: Int): Bitmap {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, px, px)
        return Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also { bmp ->
            for (x in 0 until px) for (y in 0 until px) bmp.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
        }
    }

    /**
     * Shows the dialog. [onClose] runs once when it goes away for any reason, including the
     * activity being destroyed under it (rotation, killed in the background).
     */
    fun show(
        activity: AppCompatActivity,
        title: String,
        qrText: String,
        description: String,
        steps: List<String>,
        note: String?,
        onClose: () -> Unit,
        /** Shown under the steps, e.g. a live status line the caller updates. */
        extra: android.view.View? = null,
    ): AlertDialog {
        val d = activity.resources.displayMetrics.density
        val qrPx = (220 * d).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            val pad = (20 * d).toInt()
            setPadding(pad, (8 * d).toInt(), pad, 0)
        }
        container.addView(ImageView(activity).apply {
            setImageBitmap(bitmap(qrText, qrPx))
            contentDescription = description
            layoutParams = LinearLayout.LayoutParams(qrPx, qrPx)
        })
        container.addView(TextView(activity).apply {
            text = steps.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString(System.lineSeparator())
            textSize = 16f
            setLineSpacing(0f, 1.25f)
            setPadding(0, (16 * d).toInt(), 0, 0)
        })
        if (note != null) container.addView(TextView(activity).apply {
            text = note
            textSize = 13f
            alpha = 0.7f
            setPadding(0, (10 * d).toInt(), 0, 0)
        })
        if (extra != null) container.addView(extra)

        var closed = false
        fun close() { if (!closed) { closed = true; onClose() } }
        var dialog: AlertDialog? = null
        val closer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) { close(); dialog?.dismiss() }
        }
        activity.lifecycle.addObserver(closer)
        dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(android.widget.ScrollView(activity).apply { addView(container) })
            .setNegativeButton("Close", null)
            .setOnDismissListener { close(); activity.lifecycle.removeObserver(closer) }
            .show()
        return dialog
    }
}
