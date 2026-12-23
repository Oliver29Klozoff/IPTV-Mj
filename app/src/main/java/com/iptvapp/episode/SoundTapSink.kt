package com.iptvapp.episode

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/** Where the sound going to the speakers can be listened to. Null [listener]: nobody is, and nothing is done. */
class SoundTap {
    fun interface Listener { fun onPcm(buffer: ByteBuffer, sampleRate: Int, channels: Int, float: Boolean, positionUs: Long) }

    @Volatile var listener: Listener? = null

    /** Whether the sound arrives decoded. False when a receiver decodes it (Dolby or DTS passed through): nothing to hear. Null: no sound yet. */
    @Volatile var decoded: Boolean? = null
        internal set
}

/**
 * The player's own sound output, with [tap] shown each piece of decoded sound on its way through.
 * The sound itself, its timing and every setting pass through unchanged.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class SoundTapSink(sink: AudioSink, private val tap: SoundTap) : ForwardingAudioSink(sink) {
    private var rate = 0
    private var channels = 0
    private var float = false
    private var offsetUs = 0L
    /** The output takes a full buffer in several goes, and is given the same one again each time. */
    private var again = false

    override fun configure(config: AudioSink.AudioSinkConfig) {
        super.configure(config)
        val f: Format = config.format
        val pcm = f.sampleMimeType == MimeTypes.AUDIO_RAW && (f.pcmEncoding == C.ENCODING_PCM_16BIT || f.pcmEncoding == C.ENCODING_PCM_FLOAT)
        rate = if (pcm) f.sampleRate else 0
        channels = f.channelCount
        float = f.pcmEncoding == C.ENCODING_PCM_FLOAT
        tap.decoded = pcm
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        offsetUs = outputStreamOffsetUs
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (!again && rate > 0 && channels > 0) {
            tap.listener?.let { try { it.onPcm(buffer, rate, channels, float, presentationTimeUs - offsetUs) } catch (_: RuntimeException) { /* never the sound's problem */ } }
        }
        val done = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        again = !done
        return done
    }

    override fun flush() { again = false; super.flush() }
    override fun reset() { again = false; super.reset() }
}
