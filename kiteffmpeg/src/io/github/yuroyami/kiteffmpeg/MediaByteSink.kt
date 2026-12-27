package io.github.yuroyami.kiteffmpeg

/**
 * Where an output's bytes go instead of a path: the custom I/O door for writing, and the output
 * half of [MediaByteSource]. An in-memory buffer, encrypted storage, a virtual file system or an
 * upload stream takes the bytes a muxer writes, through [MediaSink.open].
 *
 * Threading and blocking. Every call arrives on the thread that writes the output, one call at a
 * time, never concurrently. A call that blocks holds the muxer, and that is how a slow consumer
 * bounds the buffering: the muxer holds at most 64 KiB it has not handed over. Failures are
 * thrown, not encoded: an exception fails the write that triggered it with an
 * [FFmpegException] whose cause is that exception, and the sink cannot write again after it.
 *
 * Lifetime. The [MediaSink] opened over this owns it: after the last byte it calls [flush] once,
 * then [close] once, and the instance must stay valid until then. Closing that [MediaSink] from
 * inside [write] or [seek] is refused, because the muxer is still using it.
 *
 * [MediaByteArraySink] keeps an output in memory, and the JVM and Android have a sink over a
 * `FileChannel`.
 */
public interface MediaByteSink : AutoCloseable {

    /**
     * False when the sink cannot go back, and then [seek] is never called. A container that has to
     * seek, such as MP4 without fragments, is refused when its header is written; pass
     * `"movflags" to "frag_keyframe+empty_moov"` to write fragmented MP4 instead.
     */
    public val seekable: Boolean

    /** Takes all [length] bytes of [bytes] from [offset] at the current position, and moves past them. */
    public fun write(bytes: ByteArray, offset: Int, length: Int)

    /** Moves the position to [position] bytes from the start. Only called when [seekable]. */
    public fun seek(position: Long)

    /** Hands on whatever the sink still buffers. Called once, after the last write. */
    public fun flush() {}

    /**
     * Releases what the sink writes to. The library calls it once: after [flush] when the
     * [MediaSink] closes, or without a flush when [MediaSink.open] itself fails. A second call must
     * do nothing, because a caller may close its own sink after a failure too.
     */
    override fun close()

    /** Makes sinks. The JVM and Android have one over a `FileChannel`. */
    public companion object
}

/**
 * Runs [open], which hands this byte sink over to a [MediaSink]. A failure closes it, because no
 * [MediaSink] will, and an error of that close is suppressed into the failure (#479).
 */
internal inline fun MediaByteSink.closedOnFailure(open: () -> MediaSink): MediaSink = try {
    open()
} catch (failure: Throwable) {
    try {
        close()
    } catch (closing: Throwable) {
        if (closing !== failure) failure.addSuppressed(closing)
    }
    throw failure
}

/** FFmpeg's AVERROR(EINVAL), the same on every target this library builds for. */
private const val AVERROR_EINVAL = -22

/** What the muxers of AVI, MXF and Wave64 answer for a stream that they cannot hold (#565). */
private const val AVERROR_EPERM = -1

/** What the CAF muxer answers for AAC and Opus. */
private const val AVERROR_PATCHWELCOME = -1163346256

/** What the C layer refuses a stream with that no player could read back. */
private const val AVERROR_INVALIDDATA = -1094995529

/**
 * The error for an output that could not be set up for [format], or, with no format, for the
 * extension of [path]. Once its arguments are checked, FFmpeg's output allocation fails with
 * EINVAL only when no muxer in the build writes that format, so that case is
 * [FFmpegError.MuxerNotFound], as the docs promise (#200), and names the formats that the build
 * writes (#410). Every other failure is [failure].
 */
internal fun outputAllocFailure(failure: FFmpegException, format: String?, path: String?): FFmpegException {
    if (failure.code != AVERROR_EINVAL) return failure
    val what = when {
        format != null -> "the output format \"$format\""
        path != null && '.' in path.substringAfterLast('/') -> "the extension \".${path.substringAfterLast('.')}\""
        else -> "an output with no format and no extension"
    }
    return retyped(failure, FFmpegError.MuxerNotFound(failure.code, "This build has no muxer for $what. It writes ${FFmpeg.components(FFmpegComponent.Muxers).joinToString()}"))
}

/**
 * The error for a header that failed, [failure], with FFmpeg's log lines attached. FFmpeg answers
 * EINVAL and EPERM for several causes, so [refused] first names the streams that the container cannot hold, or
 * answers null (#446). FFmpeg does not know that for every container, and then only its log says
 * it, so this reads the lines too (#200). Both are [FFmpegError.MuxerNotFound]. A container that has to seek back to finish its header, on a byte sink that cannot seek, gets a
 * message naming the cause and the way out. Every other failure is [failure].
 */
internal fun headerFailure(failure: FFmpegException, sinkSeekable: Boolean?, muxer: String, refused: () -> String? = { null }): FFmpegException {
    if (muxer == RTSP) return publishFailure(failure)
    if (failure.code !in setOf(AVERROR_EINVAL, AVERROR_INVALIDDATA, AVERROR_EPERM, AVERROR_PATCHWELCOME)) return failure
    val lines = failure.logged.map { it.message.trim() }
    refused()?.let { streams ->
        val reason = lines.lastOrNull()?.let { ": $it" }.orEmpty()
        return retyped(failure, FFmpegError.MuxerNotFound(failure.code, "The container cannot hold $streams$reason"))
    }
    lines.firstOrNull(::refusesCodec)?.let { line ->
        return retyped(failure, FFmpegError.MuxerNotFound(failure.code, "The container cannot hold one of the streams: $line"))
    }
    // A header is invalid data only for what a stream is. Inside another call the lines come later, with the failure.
    if (failure.code == AVERROR_INVALIDDATA) {
        return retyped(failure, FFmpegError.MuxerNotFound(failure.code, "The container cannot hold one of the streams"))
    }
    // MXF says so for sound of another rate than 48 kHz, and nothing here is about the rights of a file.
    if (failure.code == AVERROR_EPERM && lines.isNotEmpty()) {
        return retyped(failure, FFmpegError.InvalidArgument(failure.code, "The container refuses one of the streams: ${lines.last()}"))
    }
    if (sinkSeekable == false && lines.any { "seekable" in it.lowercase() }) {
        return retyped(failure, sinkHasToSeek(failure.code))
    }
    return failure
}

/** What a container answers that writes a part of its start at the end, on a sink that cannot seek. */
internal fun sinkHasToSeek(code: Int): FFmpegError = FFmpegError.InvalidArgument(
    code,
    "This container has to seek back to finish its header, and the MediaByteSink cannot " +
        "seek. Use a seekable sink, or a streamable form of the container, such as " +
        "\"movflags\" to \"frag_keyframe+empty_moov\" for MP4.",
)

/** FFmpeg's name of the muxer that publishes to an RTSP server. */
internal const val RTSP = "rtsp"

/**
 * The error of an RTSP server that did not take a stream (#543). FFmpeg calls it invalid data when the server says no to the
 * recording, when the connection ends in the middle, and when it cannot describe a stream, and says in its log which of them it was.
 */
private fun publishFailure(failure: FFmpegException): FFmpegException {
    val lines = failure.logged.map { it.message.trim() }
    lines.firstOrNull { refusesCodec(it) || lacksDescription(it) }?.let { line ->
        return retyped(failure, FFmpegError.MuxerNotFound(failure.code, "RTSP cannot carry one of the streams: $line"))
    }
    if (failure.code != AVERROR_INVALIDDATA) return failure
    val refusal = lines.lastOrNull { it.startsWith("method ") && " failed: " in it }
    val status = refusal?.substringAfter(" failed: ")?.takeWhile { it in '0'..'9' }?.toIntOrNull()
    if (status != null && status >= 300) return retyped(failure, FFmpegError.HttpStatus(failure.code, "The RTSP server refused the stream: $refusal", status))
    return retyped(failure, FFmpegError.ConnectionReset(failure.code, "The RTSP server ended the connection before it took the stream"))
}

/** Whether [line] says that FFmpeg cannot tell a server what a stream is, such as "AAC with no global headers is currently not supported" (sdp.c). */
private fun lacksDescription(line: String): Boolean =
    listOf("global headers", "configuration info missing", "too much extradata", "cannot base64", "unsupported pixel format").any { it in line.lowercase() }

/** Whether [path] is the address of an RTSP server. */
internal fun isRtsp(path: String): Boolean = path.startsWith("rtsp://", ignoreCase = true) || path.startsWith("rtsps://", ignoreCase = true)

/** [address] without the user and the password that it can carry, for a message. */
internal fun withoutPassword(address: String): String {
    val start = address.indexOf("://").let { if (it < 0) return address else it + 3 }
    val end = address.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) address.length else it }
    val at = address.lastIndexOf('@', end - 1)
    return if (at < start) address else address.substring(0, start) + address.substring(at + 1)
}

/**
 * Whether [line] is a muxer refusing a stream's codec: the generic "codec not currently supported
 * in container" of FFmpeg's muxer setup, a muxer's own "codec not supported" kind of line, or the
 * line of a muxer for one kind of sound, "Exactly one FLAC audio stream is required", or for one picture,
 * "there must be exactly one video stream and it must be the first one".
 */
private fun refusesCodec(line: String): Boolean {
    val lower = line.lowercase()
    return "not currently supported in container" in lower || "codec" in lower && "supported" in lower ||
        "no player could read" in lower || "does not say which" in lower ||
        "exactly one" in lower && ("stream is required" in lower || "video stream" in lower)
}

/** [failure] as [error], with its cause and its log lines kept. */
private fun retyped(failure: FFmpegException, error: FFmpegError): FFmpegException =
    FFmpegException(error, failure.cause).also { it.attachLogged(failure.logged) }
