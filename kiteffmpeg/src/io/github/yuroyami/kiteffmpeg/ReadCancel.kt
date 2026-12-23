package io.github.yuroyami.kiteffmpeg

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * The demuxers, by [MediaSource.formatName], whose packets after a cancel and a seek equal the
 * packets after a plain seek on the same source. ReadCancelContractTest checks each one (#284).
 * Every other demuxer makes [MediaSource.cancelRead] act as [MediaSource.interrupt].
 */
internal val demuxersRecoveringFromCancel: Set<String> = setOf(
    "mov,mp4,m4a,3gp,3g2,mj2",
    "matroska,webm",
    "mpegts",
    "hls",
    "ogg",
    "wav",
    "mp3",
    "flac",
)

/**
 * The demuxers of a live input, whose length is unknown, that recover in the same way (#299).
 * AsyncRuntimeContract checks a live HLS playlist, with a cut in the wait for the next playlist and
 * a cut in a segment read.
 */
internal val liveDemuxersRecoveringFromCancel: Set<String> = setOf("hls")

/**
 * True when a source of [formatName] reads again after a cancel and a seek. An input of a known
 * length recovers with a demuxer of [demuxersRecoveringFromCancel], and a live input with one of
 * [liveDemuxersRecoveringFromCancel].
 */
internal fun recoversFromCancel(formatName: String, seekable: Boolean, durationMicros: Long?): Boolean =
    seekable && formatName in (if (durationMicros != null) demuxersRecoveringFromCancel else liveDemuxersRecoveringFromCancel)

/** The state of the C read cell: 0 ready, 1 cut, 2 stop. */
internal fun readStateOf(cell: Int): ReadState = when (cell) {
    0 -> ReadState.Ready
    1 -> ReadState.NeedsSeek
    else -> ReadState.Stopped
}

/**
 * The caller's code that one input can wait in: a read of [input], a read of a source that [opener]
 * returned, and an open of [opener]. [cancel] ends such a wait, for every cut and every stop of the
 * source (#284, #380, #381). Safe from any thread.
 *
 * Raise the native cell before [cancel]. A read that then returns finds the cell raised, and
 * FFmpeg does not go on to the next segment.
 *
 * @param isCut whether the open that this input starts with was stopped; [opened] replaces it
 */
internal class ByteWaits(
    private val input: MediaByteSource,
    private val opener: MediaByteOpener? = null,
    private var isCut: () -> Boolean = { false },
) {
    private val lock = SynchronizedObject()
    private val nested = ArrayList<MediaByteSource>()
    private var opening = false
    private var closed = false

    /** The open returned a source, whose own state [isCut] reads from now on. */
    fun opened(isCut: () -> Boolean): Unit = synchronized(lock) { this.isCut = isCut }

    /**
     * Runs [open], which asks [opener] for one address, so that [cancel] calls
     * [MediaByteOpener.cancelOpen] while it runs. A cut that came just before answers null instead:
     * its [cancel] ran when nothing was open, and FFmpeg throws the answer away.
     */
    inline fun openNested(open: (MediaByteOpener) -> MediaByteSource?): MediaByteSource? {
        val ready = opener ?: return null
        val cut = beginOpen()
        var source: MediaByteSource? = null
        try {
            if (!cut()) source = open(ready)
        } finally {
            endOpen(source)
        }
        return source
    }

    private fun beginOpen(): () -> Boolean = synchronized(lock) {
        opening = true
        isCut
    }

    private fun endOpen(source: MediaByteSource?): Unit = synchronized(lock) {
        opening = false
        if (source != null) nested += source
    }

    /** FFmpeg is done with [source], which the opener returned. */
    fun remove(source: MediaByteSource) {
        synchronized(lock) { nested.remove(source) }
    }

    /** The input closes its byte source, so no later [cancel] calls the caller's code. */
    fun close(): Unit = synchronized(lock) { closed = true }

    /** Calls the caller's code outside the lock. A throw from one call does not stop the rest. */
    fun cancel() {
        var waitsForOpen = false
        val sources = synchronized(lock) {
            if (closed) return
            waitsForOpen = opening
            listOf(input) + nested
        }
        sources.forEach { source -> quietly { source.cancelRead() } }
        if (waitsForOpen) quietly { opener?.cancelOpen() }
    }

    /** Keeps what [call] threw from the caller, who only asked to stop. The read it cut reports its own failure. */
    private inline fun quietly(call: () -> Unit) {
        try {
            call()
        } catch (ignored: Throwable) {
        }
    }
}
