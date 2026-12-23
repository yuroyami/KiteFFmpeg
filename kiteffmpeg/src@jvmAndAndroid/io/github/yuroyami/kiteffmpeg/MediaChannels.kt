package io.github.yuroyami.kiteffmpeg

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * The bytes of the file behind [channel], from its first one on. The source owns the channel and closes
 * it, and with it the stream or the descriptor that the channel came from.
 *
 * On Android it reads a document that the user picked:
 *
 * ```kotlin
 * val descriptor = contentResolver.openFileDescriptor(uri, "r")!!
 * val source = MediaByteSource.of(ParcelFileDescriptor.AutoCloseInputStream(descriptor).channel)
 * ```
 *
 * It keeps a place of its own and neither uses nor moves the one of the channel, so two sources over
 * one descriptor do not disturb each other. A channel over a pipe cannot seek, and is then read from
 * where it stands. Some document providers give one.
 */
public fun MediaByteSource.Companion.of(channel: FileChannel): MediaByteSource =
    if (channel.canSeek()) ChannelSource(channel) else PipeSource(channel)

/**
 * Writes the output into the file behind [channel], which must be open for writing. The sink owns the
 * channel and closes it, and with it the stream or the descriptor that the channel came from.
 *
 * On Android it writes a document that the user picked:
 *
 * ```kotlin
 * val descriptor = contentResolver.openFileDescriptor(uri, "wt")!!
 * val sink = MediaByteSink.of(ParcelFileDescriptor.AutoCloseOutputStream(descriptor).channel)
 * ```
 *
 * The output replaces what the file held. That happens at the first write, so a call that fails before
 * it leaves the file as it was. A channel that appends does not work, because a container goes back to
 * finish its header. A channel over a pipe cannot seek, so [MediaByteSink.seekable] is false for it.
 */
public fun MediaByteSink.Companion.of(channel: FileChannel): MediaByteSink = ChannelSink(channel)

/** Whether [this] is a file. Asking a pipe for its position fails, which is how the system says so. */
private fun FileChannel.canSeek(): Boolean = try {
    position()
    true
} catch (failure: IOException) {
    // A closed channel is no answer. The caller gets that failure.
    if (!isOpen) throw failure
    false
}

private class ChannelSource(private val channel: FileChannel) : MediaByteSource {
    private var position = 0L

    override val size: Long get() = channel.size()
    override val seekable: Boolean get() = true

    override fun read(into: ByteArray, offset: Int, length: Int): Int {
        val count = channel.read(ByteBuffer.wrap(into, offset, length), position)
        if (count > 0) position += count
        return count
    }

    override fun seek(position: Long) {
        require(position >= 0) { "No byte has the position $position" }
        this.position = position
    }

    override fun close(): Unit = channel.close()
}

private class PipeSource(private val channel: FileChannel) : MediaByteSource {
    override val size: Long? get() = null
    override val seekable: Boolean get() = false
    override fun read(into: ByteArray, offset: Int, length: Int): Int = channel.read(ByteBuffer.wrap(into, offset, length))
    override fun seek(position: Long): Unit = throw UnsupportedOperationException("This channel cannot seek")
    override fun close(): Unit = channel.close()
}

private class ChannelSink(private val channel: FileChannel) : MediaByteSink {
    override val seekable: Boolean = channel.canSeek()
    private var position = 0L
    private var started = false

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (!started) {
            started = true
            // The rest of a longer old file would otherwise stay behind the output.
            if (seekable) channel.truncate(0L)
        }
        val rest = ByteBuffer.wrap(bytes, offset, length)
        while (rest.hasRemaining()) {
            position += if (seekable) channel.write(rest, position) else channel.write(rest)
        }
    }

    override fun seek(position: Long) {
        require(position >= 0) { "No byte has the position $position" }
        this.position = position
    }

    override fun close(): Unit = channel.close()
}
