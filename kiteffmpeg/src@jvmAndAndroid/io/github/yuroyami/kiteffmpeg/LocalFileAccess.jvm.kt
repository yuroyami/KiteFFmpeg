package io.github.yuroyami.kiteffmpeg

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** A `FileChannel` closes itself when its thread is interrupted, in the middle of a change, and this class does not. */
private class RandomFile(private val path: String, private val file: RandomAccessFile) : LocalFile {
    override val size: Long get() = fileCall(path) { file.length() }

    override fun read(at: Long, length: Int): ByteArray {
        val bytes = ByteArray(length)
        var done = 0
        fileCall(path) {
            file.seek(at)
            while (done < length) {
                val count = file.read(bytes, done, length - done)
                if (count < 0) throw damagedTags("$path ends inside its header")
                done += count
            }
        }
        return bytes
    }

    override fun write(at: Long, bytes: ByteArray): Unit = fileCall(path) {
        file.seek(at)
        file.write(bytes)
    }

    override fun truncate(size: Long): Unit = fileCall(path) { file.setLength(size) }

    override fun sync(): Unit = fileCall(path) { file.fd.sync() }

    override fun close(): Unit = fileCall(path) { file.close() }
}

internal actual fun openLocalFile(path: String, writes: Boolean, creates: Boolean): LocalFile = fileCall(path) {
    val file = File(path)
    if (creates) Files.createFile(file.toPath())
    // The class below makes a file that is missing, and says the same for one that it may not open.
    else if (!file.exists()) throw NoSuchFileException(path)
    try {
        RandomFile(path, RandomAccessFile(file, if (writes) "rw" else "r"))
    } catch (failure: FileNotFoundException) {
        if (file.exists()) throw AccessDeniedException(path, null, failure.message) else throw failure
    }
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
    val file = File(path)
    if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.delete()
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
