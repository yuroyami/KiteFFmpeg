package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.MuxOptions

/** [MediaSink.Companion.open] with typed [MuxOptions] instead of raw option pairs. */
@Throws(FFmpegException::class)
public fun MediaSink.Companion.open(path: String, options: MuxOptions, format: String? = null): MediaSink =
    open(path, format, options.compile().toMap())

/** [MediaSink.Companion.open] into caller-supplied bytes, with typed [MuxOptions]. It owns [sink] from the start too. */
@Throws(FFmpegException::class)
public fun MediaSink.Companion.open(sink: MediaByteSink, format: String, options: MuxOptions): MediaSink {
    val pairs = try {
        options.compile().toMap()
    } catch (failure: FFmpegException) {
        return sink.closedOnFailure { throw failure }
    }
    return open(sink, format, pairs)
}
