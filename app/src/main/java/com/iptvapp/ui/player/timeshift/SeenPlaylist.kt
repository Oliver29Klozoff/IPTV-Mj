package com.iptvapp.ui.player.timeshift

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.ByteArrayInputStream

/**
 * A channel's list that the rewind buffer has read and left to the player, because it can be
 * rewound as it is (or can't be copied). The player asked the provider for the same list again
 * before it could begin; its first request is answered with this one. Held in memory, once, and only
 * for a moment: a live list is soon old.
 */
@UnstableApi
class SeenPlaylist(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private class Seen(val url: String, val finalUrl: String, val text: ByteArray, val atMs: Long)
    private var seen: Seen? = null

    /** [finalUrl]: where the provider sent the request for [url]. The pieces' names are read from there. */
    @Synchronized fun put(url: String, finalUrl: String, text: String) { seen = Seen(url, finalUrl, text.toByteArray(), clock()) }

    @Synchronized private fun take(spec: DataSpec): Seen? {
        val s = seen ?: return null
        if (spec.uri.toString() != s.url || spec.position != 0L || spec.length != C.LENGTH_UNSET.toLong()) return null
        seen = null
        return s.takeIf { clock() - it.atMs < FRESH_MS }
    }

    fun over(upstream: DataSource.Factory): DataSource.Factory = DataSource.Factory { Source(upstream.createDataSource()) }

    private inner class Source(private val upstream: DataSource) : DataSource {
        private var here: Seen? = null
        private var text: ByteArrayInputStream? = null

        override fun open(dataSpec: DataSpec): Long {
            here = take(dataSpec)
            val s = here ?: return upstream.open(dataSpec)
            text = ByteArrayInputStream(s.text)
            return s.text.size.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val from = text ?: return upstream.read(buffer, offset, length)
            if (length == 0) return 0
            return from.read(buffer, offset, length).let { if (it < 0) C.RESULT_END_OF_INPUT else it }
        }

        override fun getUri(): Uri? = here?.let { Uri.parse(it.finalUrl) } ?: upstream.uri
        override fun getResponseHeaders(): Map<String, List<String>> = if (here != null) emptyMap() else upstream.responseHeaders
        override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)
        override fun close() {
            if (here == null) upstream.close()
            here = null
            text = null
        }
    }

    companion object { const val FRESH_MS = 3_000L }
}
