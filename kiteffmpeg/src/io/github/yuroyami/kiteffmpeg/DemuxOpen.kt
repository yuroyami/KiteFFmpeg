package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions

/**
 * [MediaSource.open] with typed [DemuxOptions] instead of raw option pairs. [interrupt] behaves as
 * it does on the raw overload; see [OpenInterrupt].
 */
@Throws(FFmpegException::class)
public fun MediaSource.Companion.open(
    path: String,
    options: DemuxOptions,
    interrupt: OpenInterrupt? = null,
): MediaSource {
    // The read timeout goes under the name the address's protocol reads, which for rtp is the
    // address itself (#241).
    val (address, compiled) = options.compileFor(path)
    return open(address, compiled.toMap(), interrupt)
}

/** [MediaSource.open] over caller-supplied bytes, with typed [DemuxOptions]. */
@Throws(FFmpegException::class)
public fun MediaSource.Companion.open(
    io: MediaByteSource,
    options: DemuxOptions,
    interrupt: OpenInterrupt? = null,
): MediaSource = open(io, options.compile().toMap(), interrupt)

/** [MediaSource.Companion.probe] with typed [DemuxOptions], as the typed [open] takes them. */
@Throws(FFmpegException::class)
public fun MediaSource.Companion.probe(
    path: String,
    options: DemuxOptions,
    interrupt: OpenInterrupt? = null,
): MediaProbe {
    val (address, compiled) = options.compileFor(path)
    return probe(address, compiled.toMap(), interrupt)
}

/** [MediaSource.Companion.probe] over caller-supplied bytes, with typed [DemuxOptions]. */
@Throws(FFmpegException::class)
public fun MediaSource.Companion.probe(
    io: MediaByteSource,
    options: DemuxOptions,
    interrupt: OpenInterrupt? = null,
): MediaProbe = probe(io, options.compile().toMap(), interrupt)
