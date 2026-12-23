package io.github.yuroyami.kiteffmpeg

/** What [MediaByteSource.of] makes: a cursor over [bytes], which it neither copies nor changes. */
internal class ByteArraySource(private val bytes: ByteArray) : MediaByteSource {
    private var position = 0L
    private var closed = false

    override val size: Long get() = bytes.size.toLong()
    override val seekable: Boolean get() = true

    override fun read(into: ByteArray, offset: Int, length: Int): Int {
        check(!closed) { "This byte source is closed" }
        if (position >= bytes.size) return -1
        val from = position.toInt()
        val count = minOf(length, bytes.size - from)
        bytes.copyInto(into, offset, from, from + count)
        position += count
        return count
    }

    override fun seek(position: Long) {
        check(!closed) { "This byte source is closed" }
        require(position >= 0) { "No byte has the position $position" }
        this.position = position
    }

    override fun close() {
        closed = true
    }
}

/**
 * A [MediaByteSink] that keeps the output in memory, for a clip that an app sends or stores itself:
 *
 * ```kotlin
 * val sink = MediaByteArraySink()
 * Remuxer.remux(MediaInput.bytes { MediaByteSource.of(clip) }, MediaOutput.bytes(sink, "mp4"))
 * val mp4 = sink.toByteArray()
 * ```
 *
 * It seeks, so every container that takes a byte sink can go into it, a plain MP4 included. It holds
 * the whole output, 2 GB at most, so a long film belongs in a file. One sink takes one output.
 */
public class MediaByteArraySink : MediaByteSink {
    private var buffer = ByteArray(0)
    private var position = 0L
    private var closed = false

    /** How many bytes the output has so far. */
    public var size: Int = 0
        private set

    override val seekable: Boolean get() = true

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        check(!closed) { "This byte sink is closed" }
        if (length == 0) return
        val end = position + length
        check(end <= LARGEST_ARRAY) { "The output is larger than one byte array can hold, $LARGEST_ARRAY bytes" }
        if (end > buffer.size) {
            // Bytes that a seek jumped over stay zero, as they do in a file.
            buffer = buffer.copyOf(maxOf(end, minOf(buffer.size * 2L, LARGEST_ARRAY)).toInt())
        }
        bytes.copyInto(buffer, position.toInt(), offset, offset + length)
        position = end
        size = maxOf(size, end.toInt())
    }

    override fun seek(position: Long) {
        check(!closed) { "This byte sink is closed" }
        require(position >= 0) { "No byte has the position $position" }
        this.position = position
    }

    /**
     * A copy of the output. Take it once the call that wrote has returned, or once the [MediaSink] is
     * closed: a container is complete only then. It still works after [close].
     */
    public fun toByteArray(): ByteArray = buffer.copyOf(size)

    override fun close() {
        closed = true
    }

    private companion object {
        /** What the JVM allows, which is a few bytes less than an Int counts to. */
        const val LARGEST_ARRAY = Int.MAX_VALUE - 8L
    }
}
