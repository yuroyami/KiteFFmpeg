package io.github.yuroyami.kiteffmpeg

import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.windows.BY_HANDLE_FILE_INFORMATION
import platform.windows.CloseHandle
import platform.windows.CreateFileW
import platform.windows.FILE_FLAG_BACKUP_SEMANTICS
import platform.windows.FILE_SHARE_DELETE
import platform.windows.FILE_SHARE_READ
import platform.windows.FILE_SHARE_WRITE
import platform.windows.GetFileInformationByHandle
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.OPEN_EXISTING

/**
 * [path]'s volume serial number and file index, which Windows gives in place of a device and an
 * inode. `stat` reports an inode of zero there, so two spellings of one path looked like two files.
 * The handle asks for no access, so a file that another reader holds open still answers.
 */
internal actual fun fileIdentity(path: String): FileIdentity? = memScoped {
    val handle = CreateFileW(
        path,
        0u,
        (FILE_SHARE_READ or FILE_SHARE_WRITE or FILE_SHARE_DELETE).toUInt(),
        null,
        OPEN_EXISTING.toUInt(),
        FILE_FLAG_BACKUP_SEMANTICS.toUInt(),
        null,
    )
    if (handle == null || handle == INVALID_HANDLE_VALUE) return@memScoped null
    try {
        val info = alloc<BY_HANDLE_FILE_INFORMATION>()
        if (GetFileInformationByHandle(handle, info.ptr) == 0) return@memScoped null
        val index = (info.nFileIndexHigh.toLong() shl 32) or info.nFileIndexLow.toLong()
        FileIdentity(info.dwVolumeSerialNumber.toLong(), index)
    } finally {
        CloseHandle(handle)
    }
}
