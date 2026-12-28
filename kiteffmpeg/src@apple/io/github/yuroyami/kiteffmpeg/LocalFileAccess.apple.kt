@file:OptIn(UnsafeNumber::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.posix.O_CLOEXEC
import platform.posix.O_CREAT
import platform.posix.O_EXCL
import platform.posix.O_RDONLY
import platform.posix.O_RDWR
import platform.posix.SEEK_END
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.chmod
import platform.posix.close
import platform.posix.free
import platform.posix.fsync
import platform.posix.ftruncate
import platform.posix.lseek
import platform.posix.lstat
import platform.posix.open
import platform.posix.pread
import platform.posix.pwrite
import platform.posix.realpath
import platform.posix.rename
import platform.posix.stat
import platform.posix.unlink

internal actual fun openDescriptor(path: String, writes: Boolean, creates: Boolean): Int =
    open(path, (if (writes) O_RDWR else O_RDONLY) or O_CLOEXEC or (if (creates) O_CREAT or O_EXCL else 0), 0x180)

internal actual fun readAt(descriptor: Int, into: CPointer<ByteVar>, length: Int, at: Long): Int =
    pread(descriptor, into, length.convert(), at.convert()).toInt()

internal actual fun writeAt(descriptor: Int, from: CPointer<ByteVar>, length: Int, at: Long): Int =
    pwrite(descriptor, from, length.convert(), at.convert()).toInt()

internal actual fun sizeOf(descriptor: Int): Long = lseek(descriptor, 0, SEEK_END)

internal actual fun cutTo(descriptor: Int, size: Long): Int = ftruncate(descriptor, size.convert())

internal actual fun syncToDisk(descriptor: Int): Int = fsync(descriptor)

internal actual fun closeDescriptor(descriptor: Int): Int = close(descriptor)

internal actual fun moveOver(from: String, to: String): Int = memScoped {
    // The new file gets the rights of the old one. A file system without rights refuses that, and it is no harm.
    val old = alloc<stat>()
    if (stat(to, old.ptr) == 0) chmod(from, (old.st_mode.toInt() and 0xFFF).convert())
    rename(from, to)
}

internal actual fun resolvedPath(path: String): String {
    val found = realpath(path, null) ?: return path
    return found.toKString().also { free(found) }
}

internal actual fun deleteLocalFile(path: String): Unit = memScoped {
    val file = alloc<stat>()
    if (lstat(path, file.ptr) == 0 && file.st_mode.toInt() and S_IFMT == S_IFREG) unlink(path)
}
