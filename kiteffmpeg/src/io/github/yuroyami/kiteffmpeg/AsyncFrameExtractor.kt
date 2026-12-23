package io.github.yuroyami.kiteffmpeg

import kotlin.coroutines.cancellation.CancellationException

/**
 * Extracts frames of one stream of an [AsyncMediaSource] at many times, with one decoder (#486). It is
 * the suspending form of [FrameExtractor]. Open one with [AsyncMediaSource.openFrameExtractor].
 */
public class AsyncFrameExtractor internal constructor(
    /** The stream this extractor decodes. */
    public val stream: StreamInfo,
) : AsyncCloseable {

    /**
     * The frame of [stream] that [pick] says for the time [atMicros], as [FrameExtractor.extract]
     * answers it. One call at a time: a second call waits for the first. The caller owns the frame and
     * closes it, and the extractor stays usable after a call that failed or was cancelled.
     */
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun extract(atMicros: Long, pick: FramePick = FramePick.AtOrAfter): AsyncFrame =
        throw FFmpegException(FFmpegError.Unsupported(0, "AsyncFrameExtractor is declared and not built yet"))

    /** Frees the decoder and the packet reader. A second call does nothing. */
    @Throws(Exception::class)
    override suspend fun close() {}
}
