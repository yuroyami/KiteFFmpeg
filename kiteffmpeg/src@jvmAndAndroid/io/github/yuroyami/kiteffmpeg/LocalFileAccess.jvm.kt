package io.github.yuroyami.kiteffmpeg

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

private class ChannelFile(private val path: String, private val channel: FileChannel) : LocalFile {
    override val size: Long get() = fileCall(path) { channel.size() }

    override fun read(at: Long, length: Int): ByteArray {
        val bytes = ByteBuffer.allocate(length)
        fileCall(path) {
            while (bytes.hasRemaining()) if (channel.read(bytes, at + bytes.position()) < 0) throw damagedTags("$path ends inside its header")
        }
        return bytes.array()
    }

    override fun write(at: Long, bytes: ByteArray) {
        val left = ByteBuffer.wrap(bytes)
        fileCall(path) { while (left.hasRemaining()) channel.write(left, at + left.position()) }
    }

    override fun truncate(size: Long): Unit = fileCall(path) { channel.truncate(size) }

    override fun sync(): Unit = fileCall(path) { channel.force(true) }

    override fun close(): Unit = fileCall(path) { channel.close() }
}

internal actual fun openLocalFile(path: String, writes: Boolean, creates: Boolean): LocalFile = fileCall(path) {
    val options = buildSet {
        add(StandardOpenOption.READ)
        if (writes) add(StandardOpenOption.WRITE)
        if (creates) add(StandardOpenOption.CREATE_NEW)
    }
    ChannelFile(path, FileChannel.open(File(path).toPath(), options))
}

internal actual fun replaceLocalFile(from: String, to: String): Unit = fileCall(to) {
    val new = File(from).toPath()
    val old = File(to).toPath()
    copyRights(old, new)
    try {
        Files.move(new, old, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(new, old, StandardCopyOption.REPLACE_EXISTING)
    }
    Unit
}

/** Windows has no such rights, and there the file gets those of its folder. */
private fun copyRights(from: Path, to: Path) {
    try {
        Files.setPosixFilePermissions(to, Files.getPosixFilePermissions(from))
    } catch (_: UnsupportedOperationException) {
    } catch (_: IOException) {
    }
}

internal actual fun resolvedPath(path: String): String = fileCall(path) { File(path).canonicalPath }

internal actual fun deleteLocalFile(path: String) {
    File(path).delete()
}

private inline fun <T> fileCall(path: String, call: () -> T): T = try {
    call()
} catch (failure: IOException) {
    val message = "$path: ${failure.message ?: failure}"
    throw FFmpegException(
        when {
            failure is NoSuchFileException || failure is FileNotFoundException -> FFmpegError.FileNotFound(0, message)
            failure is AccessDeniedException -> FFmpegError.PermissionDenied(0, message)
            failure.message.orEmpty().contains("No space left") -> FFmpegError.StorageFull(0, message)
            else -> FFmpegError.Io(0, message)
        },
        failure,
    )
}
