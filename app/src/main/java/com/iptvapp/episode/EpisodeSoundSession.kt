package com.iptvapp.episode

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * Listens to one episode while it plays: recognizes the season's opening and ending themes, and
 * remembers what it heard for next time. It uses only the sound already being decoded for the
 * speakers, so there is no extra download, connection or waiting; when it can't keep up it skips.
 *
 * [onPcm] is called on the player's own thread and only copies. Everything else happens one step
 * at a time on [worker], shared by every session, so one episode's lesson is saved before the next
 * one reads it.
 */
class EpisodeSoundSession(
    private val store: SeasonSoundStore,
    private val key: String,
    private val episode: Long,
    /** On [worker]; the times are in the episode. Called again when something changes. */
    private val onOpening: (startMs: Long, endMs: Long) -> Unit,
    private val onOpeningLost: () -> Unit,
    private val onEnding: (startMs: Long, endMs: Long) -> Unit,
    private val scope: CoroutineScope = shared,
) {
    private class Chunk(var bytes: ByteArray) { var size = 0; var rate = 0; var channels = 0; var float = false; var positionUs = 0L }

    @Volatile private var headUntilMs = HEAD_MS
    @Volatile private var tailFromMs = Long.MAX_VALUE
    @Volatile private var closed = false
    private var toldMs = 0L
    private val waiting = AtomicInteger(0)
    private val spare = ArrayBlockingQueue<Chunk>(QUEUE)

    // On the worker only.
    private var durationMs = 0L
    private var head = SoundPrintBuilder(0, SoundPrint.framesIn(HEAD_MS))
    private var tail: SoundPrintBuilder? = null
    private var openings: ThemeListener? = null
    private var endings: ThemeListener? = null
    private var mono = FloatArray(4096)
    private var heardNew = false
    private val printer = SoundPrinter(::frame)

    init {
        scope.launch {
            val season = store.load(key)
            openings = ThemeListener(season.openings.themes, { s, e -> onOpening(SoundPrint.msAt(s).coerceAtLeast(0L), SoundPrint.msAt(e)) }, { onOpeningLost() })
                .takeIf { it.listening }
            endings = ThemeListener(season.endings.themes, { s, e -> onEnding(SoundPrint.msAt(s), SoundPrint.msAt(e)) }, {})
                .takeIf { it.listening }
        }
    }

    /** How long the episode is, once known: its beginning and end are the parts that matter. */
    fun setDuration(ms: Long) {
        if (ms <= 0L || ms == toldMs) return
        toldMs = ms
        headUntilMs = minOf(HEAD_MS, ms / 2)
        val from = maxOf(ms - TAIL_MS, ms * 6 / 10)
        tailFromMs = from
        scope.launch {
            if (durationMs != 0L) return@launch
            durationMs = ms
            tail = SoundPrintBuilder(SoundPrint.frameAt(from), SoundPrint.framesIn(ms - from) + 1)
        }
    }

    /** Whether sound at [positionMs] is worth listening to. */
    fun wants(positionMs: Long) = !closed && (positionMs < headUntilMs || positionMs >= tailFromMs)

    /** 16-bit or float samples starting at [positionUs]. The buffer is left as it was. */
    fun onPcm(buffer: ByteBuffer, sampleRate: Int, channels: Int, float: Boolean, positionUs: Long) {
        if (!wants(positionUs / 1000) || buffer.remaining() == 0) return
        // Behind: this piece is skipped, and the printer sees a gap.
        if (waiting.get() >= QUEUE) return
        val c = spare.poll() ?: Chunk(ByteArray(0))
        val n = buffer.remaining()
        if (c.bytes.size < n) c.bytes = ByteArray(n)
        buffer.duplicate().get(c.bytes, 0, n)
        c.size = n; c.rate = sampleRate; c.channels = channels; c.float = float; c.positionUs = positionUs
        waiting.incrementAndGet()
        scope.launch {
            waiting.decrementAndGet()
            val count = toMono(c)
            printer.feed(mono, count, c.rate, c.positionUs)
            spare.offer(c)
        }
    }

    private fun toMono(c: Chunk): Int {
        val b = ByteBuffer.wrap(c.bytes, 0, c.size).order(ByteOrder.nativeOrder())
        val ch = c.channels
        val frames = c.size / ((if (c.float) 4 else 2) * ch)
        if (mono.size < frames) mono = FloatArray(frames)
        val width = if (c.float) 4 else 2
        for (i in 0 until frames) {
            fun at(k: Int): Float { val p = (i * ch + k) * width; return if (c.float) b.getFloat(p) else b.getShort(p) / 32768f }
            // Surround: left, right and center, which is where a theme is in a stereo copy too.
            mono[i] = when { ch == 1 -> at(0); ch == 2 -> (at(0) + at(1)) * 0.5f; else -> (at(0) + at(1)) * 0.35f + at(2) * 0.5f }
        }
        return frames
    }

    private fun frame(n: Int, bits: Int, quiet: Boolean) {
        val at = SoundPrint.msAt(n)
        if (at < headUntilMs) { head.put(n, bits, quiet); openings?.onFrame(n, bits, quiet); heardNew = true }
        else if (at >= tailFromMs) { tail?.put(n, bits, quiet); endings?.onFrame(n, bits, quiet); heardNew = true }
    }

    /** Adds what was heard so far to what is known about the season. Safe to call again. */
    fun save(): Job = scope.launch {
        if (!heardNew || durationMs < MIN_EPISODE_MS) return@launch
        heardNew = false
        val heard = EpisodeSound(episode, durationMs, head.build().slice(0, SoundPrint.framesIn(minOf(HEAD_MS, durationMs / 2))),
            tail?.build() ?: SoundPrint(IntArray(0), ByteArray(0)))
        store.save(key, store.load(key).learn(heard))
    }

    /** No more sound; [save] first to keep what was heard. */
    fun close() { closed = true }

    companion object {
        /** An opening after a cold open this long is rare. */
        const val HEAD_MS = 12 * 60_000L
        const val TAIL_MS = 7 * 60_000L
        /** Clips and trailers have nothing to learn from. */
        const val MIN_EPISODE_MS = 5 * 60_000L
        /** About 2 s of sound waiting. */
        private const val QUEUE = 96

        @OptIn(ExperimentalCoroutinesApi::class)
        val worker = Dispatchers.Default.limitedParallelism(1)
        private val shared = CoroutineScope(SupervisorJob() + worker + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> })
    }
}
