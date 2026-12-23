package com.iptvapp.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/** A trailer is YouTube's own page or app: providers only send its id. */
object Trailers {
    fun open(context: Context, id: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=" + Uri.encode(id)))) }
            .onFailure { Toast.makeText(context, "No app available to open this link", Toast.LENGTH_SHORT).show() }
    }
}
