package io.github.yuroyami.kiteffmpeg

private const val DECLARED = "Declared, and written by the next commit"

/** What [MediaByteSource.of] makes. */
internal fun byteArraySource(bytes: ByteArray): MediaByteSource = TODO(DECLARED)

/**
 * A [MediaByteSink] that keeps the output in memory, for a clip that an app sends or stores itself:
 *
 * ```kotlin
 * val sink = MediaByteArraySink()
 * Remuxer.remux({ MediaByteSource.of(clip) }, sink, format = "mp4")
 * val mp4 = sink.toByteArray()
 * ```
 *
 * It seeks, so every container that takes a byte sink can go into it, a plain MP4 included. It holds
 * the whole output, 2 GB at most, so a long film belongs in a file. One sink takes one output.
 */
public class MediaByteArraySink : MediaByteSink {
    /** How many bytes the output has so far. */
    public val size: Int get() = TODO(DECLARED)

    override val seekable: Boolean get() = true

    override fun write(bytes: ByteArray, offset: Int, length: Int): Unit = TODO(DECLARED)

    override fun seek(position: Long): Unit = TODO(DECLARED)

    /**
     * A copy of the output. Take it once the call that wrote has returned, or once the [MediaSink] is
     * closed: a container is complete only then. It still works after [close].
     */
    public fun toByteArray(): ByteArray = TODO(DECLARED)

    override fun close(): Unit = TODO(DECLARED)
}
