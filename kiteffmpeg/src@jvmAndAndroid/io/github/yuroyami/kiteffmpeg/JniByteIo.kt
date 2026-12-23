package io.github.yuroyami.kiteffmpeg

/**
 * The JNI face of one [MediaByteSource], through the custom AVIO bridge. The C side holds a
 * global ref to this object and calls [read], [seek] and [tags] BY NAME through cached jmethodIDs,
 * from whatever thread drives the demuxer. The names and signatures are pinned in
 * native/kitecodec-jni/kj_format.c and the consumer keep rules; renaming either side alone
 * breaks the bridge at open time, loudly.
 *
 * Error contract, mirroring kitecodec_helpers.h: [read] returns bytes read > 0, -1 at end of
 * stream, -2 on failure; [seek] returns the new absolute position or -2. Exceptions never
 * cross into C: they are caught here, parked, and reported as -2. [explain] then attaches the
 * parked exception to the error FFmpeg reports, so the caller sees what the source threw.
 */
internal class JniByteIo(
    private val io: MediaByteSource,
    /** The nested opener of a top-level open, whose failures this reports too. Null for a nested source. */
    private val nested: JniByteOpener? = null,
    /** What a cut or a stop of a top-level open calls. Null for a nested source, which its parent's covers. */
    private val waits: ByteWaits? = null,
) {

    private var position = 0L

    /** The byte source this reads. */
    val source: MediaByteSource get() = io

    /**
     * The exception the last [read] or [seek] swallowed, kept for the error it causes. A good read
     * after it clears nothing: the demuxer can read on past a failure, and its call still answers
     * the failure (#535). [forgetFailures] clears it when the next call starts.
     */
    @Volatile
    private var failure: Throwable? = null

    /** Called from C. Fills [into] from the source, returns count, -1 EOF, -2 error. */
    @Suppress("unused")
    fun read(into: ByteArray, length: Int): Int = try {
        val want = minOf(length, into.size)
        val r = io.read(into, 0, want)
        when {
            // The C side refuses this count too; checking here keeps the position true and names
            // the cause.
            r > want -> {
                failure = byteSourceOverCount(r, want)
                -2
            }
            r > 0 -> {
                position += r
                r
            }
            r < 0 -> -1
            else -> {
                failure = byteSourceZeroCount()
                -2
            }
        }
    } catch (t: Throwable) {
        failure = t
        -2
    }

    /**
     * Called from C. whence is SEEK_SET(0)/SEEK_CUR(1)/SEEK_END(2), or FFmpeg's size probe
     * (0x10000), which asks for the current size without moving, so a source that grows answers
     * what it holds now (#177).
     */
    @Suppress("unused")
    fun seek(offset: Long, whence: Int): Long = try {
        val target = when (whence) {
            SIZE_PROBE -> return io.size ?: -1L
            0 -> offset
            1 -> position + offset
            2 -> (io.size ?: -1L).let { if (it < 0) return -2L else it + offset }
            else -> return -2L
        }
        if (target < 0) {
            -2L
        } else {
            io.seek(target)
            position = target
            target
        }
    } catch (t: Throwable) {
        failure = t
        -2L
    }

    /**
     * Called from C for a nested source, once, as it opens: the total size, or -1 when it is unknown.
     * This getter and the two below let an exception through, parked first, because C then fails the
     * address rather than reading a source that has already failed.
     */
    @Suppress("unused")
    fun size(): Long = parked { io.size ?: -1L }

    /** Called from C for a nested source, once, as it opens. */
    @Suppress("unused")
    fun seekable(): Boolean = parked { io.seekable }

    /** The [MediaByteSource.location] of a nested source, called as [size] is: null when it has none or names an empty one. */
    @Suppress("unused")
    fun location(): String? = parked { io.openedLocation() }

    /**
     * Called from C after every read of the input that returned bytes: the tags those bytes brought,
     * as keys and values in turn, or null (#168). The exception from [MediaByteSource.takeTags] goes
     * through, parked first, because C then fails the read it followed, as one from [read] does.
     * Never called for a nested source, because FFmpeg reads no tags from one.
     */
    @Suppress("unused")
    fun tags(): Array<String>? = parked { io.takeTags()?.ffmpegTagPairs() }

    private inline fun <T> parked(read: () -> T): T = try {
        read()
    } catch (t: Throwable) {
        failure = t
        throw t
    }

    /**
     * Attaches the swallowed exception to [error] as its cause, once. [error] is what FFmpeg's error
     * code became, and without the cause it only says that an I/O operation failed. When this source
     * swallowed nothing, a failure of the nested opener explains the error instead.
     */
    fun explain(error: FFmpegException) {
        val swallowed = takeFailure() ?: nested?.takeFailure() ?: return
        if (error.cause == null) error.initCause(swallowed)
    }

    /** Drops what an earlier demuxer call left parked, by this source or by the nested opener (#392). */
    fun forgetFailures() {
        failure = null
        nested?.takeFailure()
    }

    /** The swallowed exception, once. */
    fun takeFailure(): Throwable? = failure.also { failure = null }

    /** Ends a wait in the caller's code: this source's read, a nested source's, or an open of the opener. */
    fun cancelWaits() {
        waits?.cancel()
    }

    /** The open returned a source, whose state [isCut] reads. */
    fun opened(isCut: () -> Boolean) {
        waits?.opened(isCut)
    }

    /** The source closes, so no later [cancelWaits] calls the caller's code. */
    fun closing() {
        waits?.close()
    }

    /**
     * Runs on MediaSource.close, after the C side dropped its refs. A nested source that failed to
     * close is reported here too, because FFmpeg closed it where no caller could hear it.
     */
    fun closeSource() {
        closing()
        var primary: Throwable? = null
        try {
            io.close()
        } catch (t: Throwable) {
            primary = t
        }
        nested?.takeCloseFailures()?.forEach { failure ->
            primary?.addSuppressed(failure) ?: run { primary = failure }
        }
        primary?.let { throw it }
    }
}

/** FFmpeg's `AVSEEK_SIZE`: asks for the size and moves nothing. */
private const val SIZE_PROBE = 0x10000
