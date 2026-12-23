package io.github.yuroyami.kiteffmpeg

@KiteFFmpegLowLevelApi
public actual class ClosedCaptionDecoder private constructor(
    private var codecContext: Long,
) : AutoCloseable {
    // Excludes close() while a decode is inside native code.
    private val lock = Any()

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun decode(captions: ByteArray, ptsMicros: Long): Subtitle? = synchronized(lock) {
        check(codecContext != 0L) { "ClosedCaptionDecoder is closed" }
        if (captions.isEmpty()) return null
        takeSubtitle(codecContext, Internals.captionDecode(codecContext, captions, ptsMicros))
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun drain(): Subtitle? = synchronized(lock) {
        check(codecContext != 0L) { "ClosedCaptionDecoder is closed" }
        // A packet token of 0 is the C layer's drain.
        takeSubtitle(codecContext, Internals.subtitleDecode(codecContext, 0L))
    }

    @Throws(IllegalStateException::class)
    public actual fun flush(): Unit = synchronized(lock) {
        check(codecContext != 0L) { "ClosedCaptionDecoder is closed" }
        Internals.codecCtxFlush(codecContext)
    }

    actual override fun close() {
        synchronized(lock) {
            val owned = codecContext
            if (owned == 0L) return
            codecContext = 0L
            Internals.codecCtxFree(owned)
        }
    }

    public actual companion object {
        @Throws(FFmpegException::class)
        public actual fun open(realTime: Boolean): ClosedCaptionDecoder =
            open(CaptionChannel.CC1, realTime)

        @Throws(FFmpegException::class)
        public actual fun open(channel: CaptionChannel, realTime: Boolean): ClosedCaptionDecoder =
            ClosedCaptionDecoder(Internals.captionDecoderOpen(captionChannelNumber(channel), realTime))
    }
}
