package io.github.yuroyami.kiteffmpeg

/** Why the web refuses an operation: it decodes, and writes no files. */
internal val unavailableReason: String =
    "Decoding works on the web, but the web build of KiteFFmpeg writes no files: it carries no encoder and no muxer."

internal fun placeholderBackendUnavailable(operation: String): Nothing {
    throw FFmpegException(
        FFmpegError.Unsupported(
            FFmpegError.AVERROR_PATCHWELCOME,
            "$operation is unavailable. $unavailableReason",
        ),
    )
}
