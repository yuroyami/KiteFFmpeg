package io.github.yuroyami.kiteffmpeg

import kotlin.concurrent.Volatile

/**
 * A source's [MediaSource.durationMicros] and [MediaSource.durationOrigin] as its reads change them:
 * FFmpeg measures a growing HLS event playlist again at each load of it (#471).
 *
 * [refresh] runs on the thread that reads the source, after a call that may have loaded a playlist.
 * The two values change together, and any thread may read them.
 */
internal class LiveDuration(
    /** The context's duration now, zero or less when it has none. */
    private val readMicros: () -> Long,
    /** FFmpeg's number for where the duration came from. */
    private val readOrigin: () -> Int,
) {
    private class Known(val micros: Long?, val origin: DurationOrigin?)

    @Volatile
    private var known: Known = read(readMicros())

    val micros: Long? get() = known.micros
    val origin: DurationOrigin? get() = known.origin

    fun refresh() {
        val now = readMicros()
        if (now.takeIf { it > 0L } != known.micros) known = read(now)
    }

    private fun read(micros: Long): Known =
        if (micros > 0L) Known(micros, DurationOrigin.ofCode(readOrigin())) else Known(null, null)
}
