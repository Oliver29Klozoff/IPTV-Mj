package com.iptvapp.util

import android.app.Activity
import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher

/** Android's own file chooser. Fire TV and some boxes come without one, and asking for it there closed MKTV. */
object FilePicker {
    const val NONE = "This device has no app for choosing files."

    /** False, with a message saying so, when there is nothing to choose a file with. [instead] is what to do then. */
    fun <I> open(activity: Activity, chooser: ActivityResultLauncher<I>, input: I, instead: String = ""): Boolean = try {
        chooser.launch(input)
        true
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(activity, "$NONE $instead".trim(), Toast.LENGTH_LONG).show()
        false
    }
}
