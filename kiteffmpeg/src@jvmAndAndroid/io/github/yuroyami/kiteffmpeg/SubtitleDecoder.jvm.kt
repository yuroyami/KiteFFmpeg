package io.github.yuroyami.kiteffmpeg

@KiteFFmpegLowLevelApi
public actual class SubtitleDecoder internal constructor(
    public actual val stream: StreamInfo,
    private var codecContext: Long,
) : AutoCloseable {
    public actual val header: String? = Internals.subtitleHeader(codecContext)

    // Excludes close() while a decode is inside native code; lock order is decoder → packet.
    private val lock = Any()

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun decode(packet: Packet): Subtitle? = synchronized(lock) {
        check(codecContext != 0L) { "SubtitleDecoder is closed" }
        requireOwnStream(packet, stream)
        takeSubtitle(codecContext, packet.locked { Internals.subtitleDecode(codecContext, it) })
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun drain(): Subtitle? = synchronized(lock) {
        check(codecContext != 0L) { "SubtitleDecoder is closed" }
        // A packet token of 0 is the C layer's drain (#149).
        takeSubtitle(codecContext, Internals.subtitleDecode(codecContext, 0L))
    }

    @Throws(IllegalStateException::class)
    public actual fun flush(): Unit = synchronized(lock) {
        check(codecContext != 0L) { "SubtitleDecoder is closed" }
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
}

/** The subtitle behind the token [subtitle] of the decoder [codecContext], which this frees, or null for no subtitle. */
internal fun takeSubtitle(codecContext: Long, subtitle: Long): Subtitle? {
    if (subtitle == 0L) return null
    try {
        val (start, end, count) = Internals.subtitleInfo(subtitle)
        return assembleSubtitle(
            start, end,
            Internals.codecCtxWidth(codecContext), Internals.codecCtxHeight(codecContext),
            count.toInt(),
            rect = { Internals.subtitleRect(subtitle, it) },
            rgba = { Internals.subtitleRectRgba(subtitle, it) },
            text = { Internals.subtitleRectText(subtitle, it) },
        )
    } finally {
        Internals.subtitleFree(subtitle)
    }
}
