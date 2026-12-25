package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.Mp4Layout
import io.github.yuroyami.kiteffmpeg.dsl.MuxOptions
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** What is left of an MP4 when the process that writes it is killed (#570). */
@OptIn(KiteFFmpegLowLevelApi::class)
class CrashSafeMp4Test {
    private val folder = kotlin.io.path.createTempDirectory("kite-crash").toFile()

    @AfterTest
    fun cleanup() {
        folder.deleteRecursively()
    }

    private fun packets(file: File): List<Int> = MediaSource.open(file.path).use { source ->
        source.openPacketReader(listOf(source.streams[0])).use { reader ->
            generateSequence { reader.read() }.map { it.use { p -> p.copyBytes().contentHashCode() } }.toList()
        }
    }

    /** Copies [input] into [output] in another process, which stops in the middle and is killed there. */
    private fun killAWriter(input: File, output: File, layout: Mp4Layout?) {
        val child = ProcessBuilder(
            ProcessHandle.current().info().command().orElseThrow(), "-cp", System.getProperty("java.class.path"),
            StoppedWriter::class.java.name, input.path, output.path, layout?.name.orEmpty(),
        ).redirectErrorStream(true).start()
        val watchdog = kotlin.concurrent.thread(isDaemon = true) { if (!child.waitFor(120, TimeUnit.SECONDS)) child.destroyForcibly() }
        val printed = StringBuilder()
        child.inputStream.bufferedReader().use { lines ->
            for (line in lines.lineSequence()) {
                printed.appendLine(line)
                if (line == StoppedWriter.STOPPED) break
            }
        }
        child.destroyForcibly().waitFor()
        watchdog.join()
        assertTrue(StoppedWriter.STOPPED in printed, "$printed")
    }

    @Test
    fun aKilledRecordingPlaysUpToItsLastFragment() {
        val clear = File(folder, "clear.ts")
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=8", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-g", "25", "-sc_threshold", "0"),
            clear.path,
        )
        // Through one whole copy, because an MP4 holds the packets in another form than a transport stream.
        val whole = File(folder, "whole.mp4")
        runBlocking { Remuxer.remux(clear.path, whole.path) }
        val expected = packets(whole)
        assertEquals(200, expected.size)

        for (layout in listOf(Mp4Layout.CrashSafe, Mp4Layout.Fragmented)) {
            val cut = File(folder, "$layout.mp4")
            killAWriter(clear, cut, layout)
            val left = packets(cut)
            // The seventh second was not finished, and its keyframe ended the sixth.
            assertEquals(150, left.size, "$layout")
            assertEquals(expected.take(left.size), left, "$layout")

            val repaired = File(folder, "$layout-repaired.mp4")
            runBlocking { Remuxer.remux(cut.path, repaired.path) }
            assertEquals(left, packets(repaired), "$layout")
        }

        val lost = File(folder, "lost.mp4")
        // Sound alone, and a picture with no keyframe after its first, end their fragments by time.
        val sound = File(folder, "sound.ts")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=r=48000:d=8", "-c:a", "aac"), sound.path)
        val still = File(folder, "still.ts")
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=8", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-g", "1000", "-sc_threshold", "0"),
            still.path,
        )
        for (input in listOf(sound, still)) for (layout in listOf(Mp4Layout.CrashSafe, Mp4Layout.Fragmented)) {
            val name = "${input.name}, $layout"
            val all = File(folder, "all.mp4").also { runBlocking { Remuxer.remux(input.path, it.path) } }
            val cut = File(folder, "$layout-${input.name}.mp4")
            killAWriter(input, cut, layout)
            val left = packets(cut)
            assertTrue(left.size > 80, "$name: ${left.size}")
            assertEquals(packets(all).take(left.size), left, name)
        }

        killAWriter(clear, lost, null)
        assertFailsWith<FFmpegException> { packets(lost) }
    }
}

/** Copies the picture of the first argument into the second, and waits after [WRITTEN] packets until it is killed. */
@OptIn(KiteFFmpegLowLevelApi::class)
internal object StoppedWriter {
    const val STOPPED = "the writer stopped"
    const val WRITTEN = 160

    @JvmStatic
    fun main(args: Array<String>) {
        val layout = args[2].takeIf { it.isNotEmpty() }?.let(Mp4Layout::valueOf)
        val source = MediaSource.open(args[0])
        val video = source.streams[0]
        val copy = MediaSink.open(args[1], MuxOptions(layout)).addCopyStream(source, video)
        source.openPacketReader(listOf(video)).use { reader ->
            repeat(WRITTEN) { checkNotNull(reader.read()).use(copy::write) }
        }
        println(STOPPED)
        Thread.sleep(300_000)
    }
}
