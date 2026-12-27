package io.github.yuroyami.kiteffmpeg

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A stream at a plain path, `.m3u8` or `.mpd`, whose files FFmpeg opens itself (#540). */
class PlainStreamPathTest {
    private val folder: File = Files.createTempDirectory("kiteffmpeg-plain-stream").toFile()

    @AfterTest
    fun cleanup() {
        folder.deleteRecursively()
    }

    private val film: String by lazy {
        File(folder, "film.mp4").path.also {
            MediaOracle.generate(
                listOf("-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=4", "-f", "lavfi", "-i", "sine=r=48000:d=4", "-c:v", "mpeg4", "-g", "25", "-c:a", "aac"), it,
            )
        }
    }

    private fun copy(path: String, options: Map<String, String> = emptyMap()) =
        runBlocking { Remuxer.remux(MediaInput.path(film), MediaOutput.path(path, options = options)) }

    /** FFmpeg writes each segment and each manifest to a name of its own first, and a link gives that one to a full disk. */
    @Test
    fun everyFileOfAStreamFailsItOnAFullDisk() {
        if (!System.getProperty("os.name").lowercase().contains("linux")) return skipped("a check for Linux only", System.getProperty("os.name"))
        val fmp4 = mapOf("hls_segment_type" to "fmp4", "hls_time" to "1")
        val cases = listOf(
            Triple("m3u8", mapOf("hls_time" to "1"), "s_00002.ts"),
            Triple("m3u8", fmp4, "s_00001.m4s"),
            Triple("m3u8", fmp4, "s_init.mp4"),
            Triple("m3u8", emptyMap(), "s.m3u8"),
            Triple("mpd", mapOf("seg_duration" to "1"), "s_0_00002.m4s.tmp"),
            Triple("mpd", emptyMap(), "s_0_init.m4s"),
            Triple("mpd", emptyMap(), "s.mpd.tmp"),
            Triple("m3u8", mapOf("hls_flags" to "single_file"), "s.ts"),
            // FFmpeg takes an ending in any case.
            Triple("M3U8", mapOf("hls_time" to "1"), "s_00002.ts"),
            Triple("Mpd", mapOf("seg_duration" to "1"), "s_0_00002.m4s.tmp"),
            Triple("mpd", mapOf("single_file" to "1"), "s-stream0.mp4"),
        )
        for ((number, case) in cases.withIndex()) {
            val (extension, options, name) = case
            val place = File(folder, "$number").apply { mkdir() }
            Files.createSymbolicLink(File(place, name).toPath(), Path.of("/dev/full"))
            val failure = assertFailsWith<FFmpegException>("$name") { copy(File(place, "s.$extension").path, options) }
            assertIs<FFmpegError.StorageFull>(failure.error, "$name: $failure")
        }
    }

    @Test
    fun everyWayToNameAPlaceStillWorks() {
        val here = File("").absoluteFile.toPath()
        for (extension in listOf("m3u8", "mpd")) {
            val names = listOf("absolute", "file", "relative", "single", "own")
            val whole = names.associateWith { name ->
                val place = File(folder, "$extension-$name").apply { mkdir() }
                val target = File(place, "s.$extension")
                val path = when (name) {
                    "file" -> "file:" + target.path
                    // A test folder on another drive of Windows has no relative path.
                    "relative" -> runCatching { here.relativize(target.toPath()).toString() }.getOrDefault(target.path)
                    else -> target.path
                }
                val options = when (name) {
                    "single" -> if (extension == "m3u8") mapOf("hls_flags" to "single_file") else mapOf("single_file" to "1")
                    "own" -> if (extension == "m3u8") mapOf("hls_segment_filename" to File(place, "mine%03d.ts").path.replace('\\', '/'))
                        else mapOf("media_seg_name" to "mine-\$RepresentationID$-\$Number$.m4s")
                    else -> emptyMap()
                }
                copy(path, options)
                place.list().orEmpty().sorted()
            }
            for ((name, files) in whole) {
                assertTrue("s.$extension" in files && files.none { it.endsWith(".tmp") }, "$extension $name: $files")
                assertTrue(files.size > 1, "$extension $name: $files")
            }
            assertEquals(whole["absolute"], whole["file"])
            assertEquals(whole["absolute"], whole["relative"])
            assertTrue(whole.getValue("own").any { it.startsWith("mine") }, "${whole["own"]}")
        }
    }

    /**
     * FFmpeg goes on without the one file that it could not open, and ends the process at the next write to it. The files here do
     * open, so a missing refusal fails this test and does not end it.
     */
    @Test
    fun oneFileForAllSegmentsIsRefusedWhereFFmpegWouldCrash() {
        val path = File(folder, "s.m3u8").path
        for (flags in listOf("single_file", "+single_file", "independent_segments+single_file", "0x1")) {
            for ((option, value) in listOf("ignore_io_errors" to "1", "ignore_io_errors" to "TRUE", "http_persistent" to "1", "http_persistent" to "on")) {
                val failure = assertFailsWith<FFmpegException>("$flags $option=$value") { copy(path, mapOf("hls_flags" to flags, option to value)) }
                assertTrue(failure.error is FFmpegError.InvalidArgument && option in failure.message.orEmpty(), "$flags $option=$value: $failure")
            }
        }
        copy(path, mapOf("hls_flags" to "single_file", "ignore_io_errors" to "0", "http_persistent" to "no"))
        copy(path, mapOf("hls_flags" to "+single_file-single_file", "ignore_io_errors" to "1"))
    }

    /** Someone who asks FFmpeg to go on when a file fails gets that. */
    @Test
    fun errorsThatAreToBeIgnoredAre() {
        if (!System.getProperty("os.name").lowercase().contains("linux")) return skipped("a check for Linux only", System.getProperty("os.name"))
        Files.createSymbolicLink(File(folder, "s_00000.ts").toPath(), Path.of("/dev/full"))
        copy(File(folder, "s.m3u8").path, mapOf("ignore_io_errors" to "1"))
    }
}
