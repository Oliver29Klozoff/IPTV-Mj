package com.iptvapp.ui.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * Keeps a high-bitrate stream from filling all the memory MKTV may use.
 *
 * The full player holds 50 to 90 seconds ahead and two minutes behind, however much that weighs.
 * At a 4K channel's 25 Mbps that is some 650 MB, more than a TV stick or a Shield gives an app:
 * Media3 stops loading ahead only with 4% left, never lets go of what is behind, and MKTV closed
 * out of memory (v7.85, a Fire TV Stick 4K). While there is room, nothing changes. When it gets
 * tight, less is held ahead ([HeadroomLoadControl]) and what was watched goes sooner
 * ([TrimmedSourceFactory]): going back further than that is loaded again.
 */
@UnstableApi
class PlaybackMemory(
    /** Memory the player has set aside but isn't using: as good as free. */
    private val spareBytes: () -> Long = { 0L },
    /** Hands what is set aside back to the rest of MKTV. */
    val giveBack: () -> Unit = {},
    /** Bytes in use, and the most there can be. */
    private val heap: () -> Pair<Long, Long> = { heapNow() },
) {
    enum class State(val aheadUs: Long, val behindUs: Long) {
        ROOMY(Long.MAX_VALUE, Long.MAX_VALUE),
        /** Still more ahead than the 15 seconds playing on after a stall waits for. */
        TIGHT(20 * C.MICROS_PER_SECOND, 10 * C.MICROS_PER_SECOND),
        VERY_TIGHT(5 * C.MICROS_PER_SECOND, 0L),
    }

    fun state(): State {
        val (used, most) = heap()
        val share = (used - spareBytes()).toDouble() / most.coerceAtLeast(1L)
        return if (share >= VERY_TIGHT_SHARE) State.VERY_TIGHT else if (share >= TIGHT_SHARE) State.TIGHT else State.ROOMY
    }

    companion object {
        /** This process's. Tests of other things set it: theirs is filled by the tests before. */
        @androidx.annotation.VisibleForTesting
        var heapNow: () -> Pair<Long, Long> = ::processHeap
        fun processHeap(): Pair<Long, Long> = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() to it.maxMemory() }

        const val TIGHT_SHARE = 0.70
        const val VERY_TIGHT_SHARE = 0.85
    }
}

/** [inner], except that it holds less ahead while memory is tight. */
@UnstableApi
class HeadroomLoadControl(private val inner: LoadControl, private val memory: PlaybackMemory) : LoadControl {
    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        // Asked every time: it keeps its own count of whether it is loading.
        val more = inner.shouldContinueLoading(parameters)
        if (!more || parameters.playerId == PlayerId.PRELOAD) return more
        val state = memory.state()
        return state == PlaybackMemory.State.ROOMY || parameters.bufferedDurationUs < state.aheadUs * parameters.speed()
    }

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (inner.shouldStartPlayback(parameters)) return true
        // It isn't getting any more than this: waiting for more would be waiting for ever.
        val state = memory.state()
        return state != PlaybackMemory.State.ROOMY && parameters.bufferedDurationUs >= state.aheadUs * parameters.speed()
    }

    private fun LoadControl.Parameters.speed() = playbackSpeed.coerceAtLeast(1f).toDouble()

    override fun onPrepared(playerId: PlayerId) = inner.onPrepared(playerId)
    override fun onTracksSelected(parameters: LoadControl.Parameters, trackGroups: TrackGroupArray, trackSelections: Array<out ExoTrackSelection?>) =
        inner.onTracksSelected(parameters, trackGroups, trackSelections)
    override fun onStopped(playerId: PlayerId) = inner.onStopped(playerId)
    override fun onReleased(playerId: PlayerId) = inner.onReleased(playerId)
    override fun getAllocator(playerId: PlayerId): Allocator = inner.getAllocator(playerId)
    override fun getBackBufferDurationUs(playerId: PlayerId): Long = inner.getBackBufferDurationUs(playerId)
    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean = inner.retainBackBufferFromKeyframe(playerId)
    override fun shouldContinuePreloading(playerId: PlayerId, timeline: androidx.media3.common.Timeline, mediaPeriodId: MediaSource.MediaPeriodId, bufferedDurationUs: Long): Boolean =
        inner.shouldContinuePreloading(playerId, timeline, mediaPeriodId, bufferedDurationUs)
}

/** [inner]'s sources, except that they let go of what was already watched while memory is tight. */
@UnstableApi
class TrimmedSourceFactory(private val inner: MediaSource.Factory, private val memory: PlaybackMemory, private val behindUs: Long) : MediaSource.Factory {
    fun trimmed(source: MediaSource): MediaSource = TrimmedSource(source, memory, behindUs)

    override fun createMediaSource(mediaItem: MediaItem): MediaSource = trimmed(inner.createMediaSource(mediaItem))
    override fun getSupportedTypes(): IntArray = inner.supportedTypes
    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory = apply { inner.setDrmSessionManagerProvider(provider) }
    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory = apply { inner.setLoadErrorHandlingPolicy(policy) }
    override fun setCmcdConfigurationFactory(factory: androidx.media3.exoplayer.upstream.CmcdConfiguration.Factory): MediaSource.Factory = apply { inner.setCmcdConfigurationFactory(factory) }
    @Deprecated("Deprecated in Media3")
    override fun experimentalParseSubtitlesDuringExtraction(parse: Boolean): MediaSource.Factory = apply { @Suppress("DEPRECATION") inner.experimentalParseSubtitlesDuringExtraction(parse) }
    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecs: Int): MediaSource.Factory = apply { inner.experimentalSetCodecsToParseWithinGopSampleDependencies(codecs) }
    override fun setDownloadExecutor(executor: com.google.common.base.Supplier<androidx.media3.exoplayer.util.ReleasableExecutor>): MediaSource.Factory = apply { inner.setDownloadExecutor(executor) }
    override fun setSubtitleParserFactory(factory: androidx.media3.extractor.text.SubtitleParser.Factory): MediaSource.Factory = apply { inner.setSubtitleParserFactory(factory) }
}

@UnstableApi
private class TrimmedSource(source: MediaSource, private val memory: PlaybackMemory, private val behindUs: Long) : WrappingMediaSource(source) {
    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        TrimmedPeriod(super.createPeriod(id, allocator, startPositionUs), memory, behindUs)

    override fun releasePeriod(mediaPeriod: MediaPeriod) = super.releasePeriod((mediaPeriod as TrimmedPeriod).inner)
}

/** Everything goes to [inner] as it is, but [discardBuffer]. */
@UnstableApi
internal class TrimmedPeriod(val inner: MediaPeriod, private val memory: PlaybackMemory, private val behindUs: Long) : MediaPeriod, MediaPeriod.Callback {
    private var callback: MediaPeriod.Callback? = null

    /** The player asks for everything before [positionUs] to go: two minutes behind what is playing. */
    override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) {
        val keepUs = memory.state().behindUs
        if (keepUs >= behindUs) return inner.discardBuffer(positionUs, toKeyframe)
        inner.discardBuffer(positionUs + behindUs - keepUs, toKeyframe)
        memory.giveBack()
    }

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        this.callback = callback
        inner.prepare(this, positionUs)
    }

    // The player knows this period, not the one inside it.
    override fun onPrepared(mediaPeriod: MediaPeriod) { callback?.onPrepared(this) }
    override fun onContinueLoadingRequested(source: MediaPeriod) { callback?.onContinueLoadingRequested(this) }

    override fun maybeThrowPrepareError() = inner.maybeThrowPrepareError()
    override fun getTrackGroups(): TrackGroupArray = inner.trackGroups
    override fun getStreamKeys(trackSelections: MutableList<ExoTrackSelection>): MutableList<androidx.media3.common.StreamKey> = inner.getStreamKeys(trackSelections)
    override fun selectTracks(
        selections: Array<out ExoTrackSelection?>, mayRetainStreamFlags: BooleanArray,
        streams: Array<androidx.media3.exoplayer.source.SampleStream?>, streamResetFlags: BooleanArray, positionUs: Long,
    ): Long = inner.selectTracks(selections, mayRetainStreamFlags, streams, streamResetFlags, positionUs)
    override fun readDiscontinuity(): Long = inner.readDiscontinuity()
    override fun setUsesStreamPrerollFlags() = inner.setUsesStreamPrerollFlags()
    override fun seekToUs(positionUs: Long): Long = inner.seekToUs(positionUs)
    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: androidx.media3.exoplayer.SeekParameters): Long = inner.getAdjustedSeekPositionUs(positionUs, seekParameters)
    override fun getBufferedPositionUs(): Long = inner.bufferedPositionUs
    override fun getNextLoadPositionUs(): Long = inner.nextLoadPositionUs
    override fun continueLoading(loadingInfo: LoadingInfo): Boolean = inner.continueLoading(loadingInfo)
    override fun isLoading(): Boolean = inner.isLoading
    override fun reevaluateBuffer(positionUs: Long) = inner.reevaluateBuffer(positionUs)
    override fun setEndPositionUs(endPositionUs: Long): Long = inner.setEndPositionUs(endPositionUs)
}
