package io.github.yuroyami.kiteffmpeg

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/** An interrupt of its thread must not close a file in the middle of a change (#550). */
class InterruptedFileTest {
    @Test
    fun anInterruptLeavesTheFileOpen() {
        val file = File.createTempFile("kite", ".bin")
        try {
            openLocalFile(file.path, writes = true, creates = false).use { open ->
                Thread.currentThread().interrupt()
                open.write(0, byteArrayOf(1, 2, 3))
                open.sync()
                assertContentEquals(byteArrayOf(2, 3), open.read(1, 2))
                open.truncate(1)
            }
            Thread.interrupted()
            assertContentEquals(byteArrayOf(1), file.readBytes())
            assertIs<FFmpegError.Io>(assertFailsWith<FFmpegException> { openLocalFile(file.path, writes = true, creates = true) }.error)
        } finally {
            Thread.interrupted()
            file.delete()
        }
        assertIs<FFmpegError.FileNotFound>(assertFailsWith<FFmpegException> { openLocalFile(file.path, writes = true, creates = false) }.error)
    }
}
