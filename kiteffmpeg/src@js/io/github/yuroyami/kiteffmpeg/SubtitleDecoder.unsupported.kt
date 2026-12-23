package io.github.yuroyami.kiteffmpeg

public actual class SubtitleDecoder private constructor() : AutoCloseable {
    public actual val stream: StreamInfo
        get() = placeholderBackendUnavailable("Reading a subtitle decoder stream")

    public actual val header: String?
        get() = placeholderBackendUnavailable("Reading a subtitle header")

    public actual fun decode(packet: Packet): Subtitle? = placeholderBackendUnavailable("Decoding a subtitle")

    public actual fun drain(): Subtitle? = placeholderBackendUnavailable("Draining a subtitle decoder")

    public actual fun flush(): Unit = placeholderBackendUnavailable("Flushing a subtitle decoder")

    actual override fun close(): Unit = Unit
}
