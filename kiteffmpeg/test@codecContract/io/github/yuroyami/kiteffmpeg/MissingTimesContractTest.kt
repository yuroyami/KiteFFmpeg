package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DemuxFlag
import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

/** Files that leave out presentation times are copied whole (#396). */
internal class MissingTimesContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** Three seconds of pictures with B-frames, and sound. */
    private fun input(extension: String, vararg codecs: String): String? = path(extension).takeIf {
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=size=64x64:rate=25:duration=3", "-f", "lavfi", "-i", "sine=duration=3", "-bf", "2", *codecs), it,
        )
    }

    /** A number for each decoded picture of [path], in the order they show. */
    private fun pictures(path: String): List<Int> = MediaSource.open(path).use { source ->
        runBlocking { source.decodedFrames(source.primaryVideo!!).toList() }.map { frame -> frame.use { it.copyPlanesToByteArray().contentHashCode() } }
    }

    private fun assertCopied(input: String, extension: String) {
        val output = path(extension)
        runBlocking { Remuxer.remux(input, output) }
        for (type in listOf(MediaType.Video, MediaType.Audio)) {
            assertEquals(readPackets(input, type).size, readPackets(output, type).size, "$type packets of $extension")
        }
        assertEquals(pictures(input), pictures(output), "the pictures of $extension")
    }

    @Test
    fun anMpgWithBFramesIsCopiedWhole() {
        val input = input("mpg", "-c:v", "mpeg2video", "-c:a", "mp2") ?: return println("missing times contract degraded: no ffmpeg")
        for (extension in listOf("mkv", "ts", "mp4")) assertCopied(input, extension)
    }

    @Test
    fun anAviWithBFramesIsCopiedWhole() {
        for (codec in listOf("mpeg4", "libx264")) {
            val input = input("avi", "-c:v", codec, "-c:a", "mp2") ?: return
            for (extension in listOf("mkv", "ts")) assertCopied(input, extension)
        }
    }

    /** Copies the video of [input] packet by packet. */
    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun copyByHand(input: String, output: String, options: DemuxOptions) {
        MediaSource.open(input, options).use { source ->
            val video = source.primaryVideo!!
            MediaSink.open(output).use { sink ->
                val copy = sink.addCopyStream(source, video)
                source.openPacketReader(listOf(video)).use { reader ->
                    while (true) (reader.read() ?: break).use(copy::write)
                }
            }
        }
    }

    @Test
    fun aCopyLoopIsToldWhichOptionFillsTheTimes() {
        val input = input("avi", "-c:v", "mpeg4", "-c:a", "mp2") ?: return
        val failure = assertFailsWith<FFmpegException> { copyByHand(input, path("mkv"), DemuxOptions()) }
        assertTrue("DemuxFlag.GeneratePts" in failure.message.orEmpty(), failure.message)
        val output = path("mkv")
        copyByHand(input, output, DemuxOptions(flags = setOf(DemuxFlag.GeneratePts)))
        assertEquals(75, readPackets(output, MediaType.Video).size)
    }
}
