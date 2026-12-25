package io.github.yuroyami.kiteffmpeg

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import kotlinx.cinterop.wcstr
import platform.posix.EACCES
import platform.posix.O_BINARY
import platform.posix.O_CREAT
import platform.posix.O_EXCL
import platform.posix.O_RDONLY
import platform.posix.O_RDWR
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix._chsize_s
import platform.posix._commit
import platform.posix._lseeki64
import platform.posix._wfullpath
import platform.posix._wopen
import platform.posix._wunlink
import platform.posix.close
import platform.posix.free
import platform.posix.read
import platform.posix.set_posix_errno
import platform.posix.write
import platform.windows.MOVEFILE_REPLACE_EXISTING
import platform.windows.MOVEFILE_WRITE_THROUGH
import platform.windows.MoveFileExW

// The names with a W and a w take the text of Windows, which holds every letter that a path can have.
internal actual fun openDescriptor(path: String, writes: Boolean, creates: Boolean): Int = memScoped {
    _wopen(path.wcstr, (if (writes) O_RDWR else O_RDONLY) or O_BINARY or (if (creates) O_CREAT or O_EXCL else 0), 0x180)
}

internal actual fun readAt(descriptor: Int, into: CPointer<ByteVar>, length: Int, at: Long): Int =
    if (_lseeki64(descriptor, at, SEEK_SET) < 0) -1 else read(descriptor, into, length.convert())

internal actual fun writeAt(descriptor: Int, from: CPointer<ByteVar>, length: Int, at: Long): Int =
    if (_lseeki64(descriptor, at, SEEK_SET) < 0) -1 else write(descriptor, from, length.convert())

internal actual fun sizeOf(descriptor: Int): Long = _lseeki64(descriptor, 0, SEEK_END)

internal actual fun cutTo(descriptor: Int, size: Long): Int = _chsize_s(descriptor, size)

internal actual fun syncToDisk(descriptor: Int): Int = _commit(descriptor)

internal actual fun closeDescriptor(descriptor: Int): Int = close(descriptor)

internal actual fun moveOver(from: String, to: String): Int {
    if (MoveFileExW(from, to, (MOVEFILE_REPLACE_EXISTING or MOVEFILE_WRITE_THROUGH).toUInt()) != 0) return 0
    // Windows refuses it while another program has the file open.
    set_posix_errno(EACCES)
    return -1
}

internal actual fun resolvedPath(path: String): String = memScoped {
    val found = _wfullpath(null, path.wcstr, 0u) ?: return path
    return found.toKString().also { free(found) }
}

internal actual fun deleteLocalFile(path: String) {
    _wunlink(path.wcstr)
}
