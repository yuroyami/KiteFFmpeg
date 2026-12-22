package io.github.yuroyami.kiteffmpeg

/** FFmpeg's return codes that are an answer and not a failure. */
internal expect object FFErrors {
    /** The codec has nothing to give, or takes no more before it is drained. */
    val EAGAIN: Int

    /** The input or the codec has ended. */
    val EOF: Int
}

/** FFmpeg's return code [code] as a typed error, with FFmpeg's own text. */
internal expect fun avError(code: Int): FFmpegError

/** Throws when the return code [rc] is a failure, naming the call as [label]. */
internal fun check0(rc: Int, label: String) {
    if (rc < 0) throw FFmpegException(FFmpegError.fromCode(rc, "$label: ${avError(rc).message}"))
}
