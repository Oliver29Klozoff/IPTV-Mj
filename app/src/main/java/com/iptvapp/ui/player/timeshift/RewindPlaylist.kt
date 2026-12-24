package com.iptvapp.ui.player.timeshift

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistTracker
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistTracker
import androidx.media3.exoplayer.upstream.ParsingLoadable
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * How often the player looks at the rewind buffer's list for new pieces.
 *
 * Media3 waits a list's TARGETDURATION before reading it again. That is good manners towards a
 * provider's server, but this list is a file on this device, and its TARGETDURATION is 8 s: after
 * the first piece nothing else was seen for 8 s, however much had arrived, so a channel started 8
 * to 12 s after its first picture. The file keeps its own numbers. Only the player's copy says half
 * a second, and [STUCK_MS] keeps how long the list may stay the same before it counts as stuck.
 */
@UnstableApi
object RewindPlaylist {
    /** After a new piece; half as long when there was none. */
    const val LOOK_AGAIN_MS = 500L
    /** A little longer than the 28 s it was for the usual 8 s pieces. */
    const val STUCK_MS = 35_000L

    val TRACKER = HlsPlaylistTracker.Factory { source, errors, parsers, cmcd, executor ->
        DefaultHlsPlaylistTracker(source, errors, parsers(parsers), cmcd, STUCK_MS.toDouble() / LOOK_AGAIN_MS, executor)
    }

    fun parsers(inner: HlsPlaylistParserFactory): HlsPlaylistParserFactory = Parsers(inner)

    private class Parsers(private val inner: HlsPlaylistParserFactory) : HlsPlaylistParserFactory {
        private val last = Last()
        override fun createPlaylistParser() = Parser(inner.createPlaylistParser(), last)
        override fun createPlaylistParser(multivariantPlaylist: HlsMultivariantPlaylist, previousMediaPlaylist: HlsMediaPlaylist?) =
            Parser(inner.createPlaylistParser(multivariantPlaylist, previousMediaPlaylist), last)
    }

    /** What was read last: a list with half an hour in it isn't worked through again for nothing. */
    private class Last {
        var text: ByteArray? = null
        var list: HlsPlaylist? = null
    }

    private class Parser(private val inner: ParsingLoadable.Parser<HlsPlaylist>, private val last: Last) : ParsingLoadable.Parser<HlsPlaylist> {
        override fun parse(uri: Uri, inputStream: InputStream): HlsPlaylist {
            val text = inputStream.readBytes()
            synchronized(last) { last.list?.takeIf { text.contentEquals(last.text) } }?.let { return it }
            val list = inner.parse(uri, ByteArrayInputStream(text))
            return (if (list is HlsMediaPlaylist) lookingSoon(list) else list).also { synchronized(last) { last.text = text; last.list = it } }
        }
    }

    private fun lookingSoon(p: HlsMediaPlaylist) = HlsMediaPlaylist(
        p.playlistType, p.baseUri, p.tags, p.startOffsetUs, p.preciseStart, p.startTimeUs, p.hasDiscontinuitySequence,
        p.discontinuitySequence, p.mediaSequence, p.version, LOOK_AGAIN_MS * 1_000L, p.partTargetDurationUs,
        p.hasIndependentSegments, p.hasEndTag, p.hasProgramDateTime, p.protectionSchemes, p.segments, p.trailingParts,
        p.serverControl, p.renditionReports, p.interstitials, p.lastSeenInitSegment,
    )
}
