package io.github.yuroyami.kiteffmpeg

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import platform.windows.CloseHandle
import platform.windows.CreateFileW
import platform.windows.CreateNamedPipeW
import platform.windows.GENERIC_READ
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.OPEN_EXISTING
import platform.windows.PIPE_ACCESS_OUTBOUND
import platform.windows.PIPE_TYPE_BYTE
import platform.windows.PIPE_WAIT
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class SameFilePipeTest {

    /**
     * A pipe with one instance must still take its reader after the same-file check. Red when the
     * check opens the pipe: that open is the pipe's one client, and the reader then fails, as the
     * remux of a paused input did on Windows.
     */
    @Test
    fun theSameFileCheckLeavesAPipeForItsReader() {
        val path = "\\\\.\\pipe\\kiteffmpeg-samefile-" + Random.nextLong().toULong().toString(16)
        val pipe = CreateNamedPipeW(
            path, PIPE_ACCESS_OUTBOUND.convert(), (PIPE_TYPE_BYTE or PIPE_WAIT).convert(), 1u, 4_096u, 4_096u, 0u, null,
        )
        check(pipe != null && pipe != INVALID_HANDLE_VALUE) { "CreateNamedPipe failed for $path" }
        try {
            assertNull(fileIdentity(path), "a pipe has no file identity")
            refuseSameFile(path, contractOutputPath("mkv"))
            val reader = CreateFileW(path, GENERIC_READ, 0u, null, OPEN_EXISTING.toUInt(), 0u, null)
            assertTrue(reader != null && reader != INVALID_HANDLE_VALUE, "the reader could not open the pipe after the check")
            CloseHandle(reader)
        } finally {
            CloseHandle(pipe)
        }
    }

    @Test
    fun everyPipeSpellingReadsAsAPipe() {
        for (path in listOf("\\\\.\\pipe\\a", "\\\\?\\PIPE\\a", "\\\\server\\pipe\\a", "//./pipe/a")) {
            assertTrue(isNamedPipe(path), path)
        }
        for (path in listOf("C:\\pipe\\a", "\\\\server\\share\\pipe\\a", "\\\\?\\C:\\media\\clip.mkv")) {
            assertFalse(isNamedPipe(path), path)
        }
    }
}
