package io.github.yuroyami.kiteffmpeg

/**
 * Where a transcode or a remux reads. [open] is called once for each open, because a transcode
 * opens its input a second time when the encoder must see the first frame. [name] is how an error
 * names the input, and [path] is set only for a path, which the same-file check needs.
 *
 * Every open shares [interrupt], which a cancel of the call raises, so an open or a read blocked
 * on a server that stopped answering returns instead of waiting for FFmpeg's own timeout (#250).
 * The inputs of a run that has several share one (#529).
 */
internal class InputEnd(
    val name: String,
    val path: String?,
    val interrupt: OpenInterrupt = OpenInterrupt(),
    private val opener: (OpenInterrupt) -> MediaSource,
) {
    /**
     * False for a descriptor or a pipe. FFmpeg's `fd` and `pipe` protocols duplicate the
     * descriptor and never rewind it, and a duplicate shares the file offset, so a second open
     * reads from wherever the first left it and moves the first one's reads: a Matroska peek then
     * failed with invalid data, and an MP4 transcode wrote a short file (#197).
     */
    val reopensSafely: Boolean = path == null || !(path == "fd:" || path.startsWith("pipe:") || path == "pipe")

    fun open(): MediaSource = opener(interrupt)
}

/**
 * Where a transcode or a remux writes. [path] is set only for a path, and [sink], [format] and
 * [options] only for a caller's byte sink.
 *
 * A caller's byte sink is the call's from the moment the call starts, but a [MediaSink] owns it
 * only once [open] has made one, after the input has been opened, its streams chosen and the seek
 * done. [owning] closes it once on every exit before that: a failed input open, a refused stream
 * selection, a failed seek, a cancel, and an [open] that fails itself (#85).
 */
internal class OutputEnd(
    val path: String?,
    private val opener: (OpenInterrupt) -> MediaSink,
    val sink: MediaByteSink? = null,
    val format: String? = null,
    val options: Map<String, String> = emptyMap(),
    /** The stream that this output is, when it is many files and not one. */
    val stream: SegmentedStream? = null,
) {
    /** Set once [open] was called or [sink] was closed; either way, never again. */
    private var settled = false

    /**
     * Opens the output. From here a [MediaSink] owns it, or, when the open fails, that open closed it (#479).
     * [interrupt] ends its wait for a receiver that stopped reading (#440).
     */
    fun open(interrupt: OpenInterrupt): MediaSink {
        check(!settled) { "the output was already opened or released" }
        settled = true
        return opener(interrupt)
    }

    /**
     * Runs [block], the whole call, owning the output until [open] hands it over. A failure stays
     * the one the caller sees, and a close that fails too rides on it as suppressed.
     */
    suspend fun <R> owning(block: suspend () -> R): R {
        val result = try {
            block()
        } catch (failure: Throwable) {
            if (!settled) {
                settled = true
                closeOnto(failure)
            }
            throw failure
        }
        if (!settled) {
            settled = true
            sink?.close()
        }
        return result
    }

    private fun closeOnto(failure: Throwable) {
        try {
            sink?.close()
        } catch (closeFailure: Throwable) {
            failure.addSuppressed(closeFailure)
        }
    }
}

internal fun inputAt(path: String, options: Map<String, String>, interrupt: OpenInterrupt = OpenInterrupt()): InputEnd =
    InputEnd(addressForMessage(path), path, interrupt) { interrupt -> MediaSource.open(path, options, interrupt) }

internal fun inputFrom(
    source: () -> MediaByteSource,
    options: Map<String, String> = emptyMap(),
    url: String? = null,
    mimeType: String? = null,
    nestedOpener: MediaByteOpener? = null,
    interrupt: OpenInterrupt = OpenInterrupt(),
): InputEnd = InputEnd(url?.let { addressForMessage(it, isPath = false) } ?: "the caller's byte source", null, interrupt) { interrupt ->
    MediaSource.open(source(), options, interrupt, url, mimeType, nestedOpener)
}

/** The output of a run at [path]. A cancel of the run ends a write that waits for its receiver. */
internal expect fun outputAt(path: String, format: String?, options: Map<String, String>): OutputEnd

internal fun outputInto(sink: MediaByteSink, format: String, options: Map<String, String>): OutputEnd =
    OutputEnd(null, opener = { MediaSink.open(sink, format, options) }, sink, format, options)

internal fun streamAt(folder: String, stream: SegmentedStream): OutputEnd =
    OutputEnd(streamPath(folder, stream), opener = { MediaSink.openStream(folder, stream) }, stream = stream)

internal fun streamInto(files: MediaFileSink, stream: SegmentedStream): OutputEnd =
    OutputEnd(null, opener = { MediaSink.openStream(files, stream) }, stream = stream)

/** The main file of [stream] in [folder]. */
internal fun streamPath(folder: String, stream: SegmentedStream): String =
    if (folder.isEmpty() || folder.endsWith('/') || folder.endsWith('\\')) folder + stream.mainFile else folder + "/" + stream.mainFile

/** Refuses an [output] path that names the file at [input], which opening the output would empty. */
internal expect fun refuseSameFile(input: String, output: String)
