package io.github.yuroyami.kiteffmpeg

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.errno
import platform.posix.strerror

/** Each answers -1 after a failure, with the reason in `errno`. The types of these calls differ between the systems. */
internal expect fun openDescriptor(path: String, writes: Boolean, creates: Boolean): Int

internal expect fun readAt(descriptor: Int, into: CPointer<ByteVar>, length: Int, at: Long): Int

internal expect fun writeAt(descriptor: Int, from: CPointer<ByteVar>, length: Int, at: Long): Int

internal expect fun sizeOf(descriptor: Int): Long

internal expect fun cutTo(descriptor: Int, size: Long): Int

internal expect fun syncToDisk(descriptor: Int): Int

internal expect fun closeDescriptor(descriptor: Int): Int

internal expect fun moveOver(from: String, to: String): Int

private class DescriptorFile(private val path: String, private val descriptor: Int) : LocalFile {
    private var isClosed = false

    override val size: Long get() = sizeOf(descriptor).also { if (it < 0) throw lastFailure(path) }

    override fun read(at: Long, length: Int): ByteArray {
        val bytes = ByteArray(length)
        var done = 0
        if (length > 0) bytes.usePinned { pinned ->
            while (done < length) {
                val count = readAt(descriptor, pinned.addressOf(done), length - done, at + done)
                if (count < 0) throw lastFailure(path)
                if (count == 0) throw damagedTags("$path ends inside its header")
                done += count
            }
        }
        return bytes
    }

    override fun write(at: Long, bytes: ByteArray) {
        var done = 0
        if (bytes.isNotEmpty()) bytes.usePinned { pinned ->
            while (done < bytes.size) {
                val count = writeAt(descriptor, pinned.addressOf(done), bytes.size - done, at + done)
                if (count <= 0) throw lastFailure(path)
                done += count
            }
        }
    }

    override fun truncate(size: Long) {
        if (cutTo(descriptor, size) != 0) throw lastFailure(path)
    }

    override fun sync() {
        if (syncToDisk(descriptor) != 0) throw lastFailure(path)
    }

    override fun close() {
        if (isClosed) return
        isClosed = true
        if (closeDescriptor(descriptor) != 0) throw lastFailure(path)
    }
}

/** The error for the reason in `errno`, which FFmpeg gives as the same number below zero. */
private fun lastFailure(path: String): FFmpegException {
    val reason = errno
    return FFmpegException(FFmpegError.fromCode(-reason, "$path: ${strerror(reason)?.toKString()}"))
}

internal actual fun openLocalFile(path: String, writes: Boolean, creates: Boolean): LocalFile {
    val descriptor = openDescriptor(path, writes, creates)
    if (descriptor < 0) throw lastFailure(path)
    return DescriptorFile(path, descriptor)
}

internal actual fun replaceLocalFile(from: String, to: String) {
    if (moveOver(from, to) != 0) throw lastFailure(to)
}
