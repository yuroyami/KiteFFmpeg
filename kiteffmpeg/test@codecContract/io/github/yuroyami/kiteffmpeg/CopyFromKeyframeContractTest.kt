package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A copy begins on the first keyframe that it gets (#395). */
internal class CopyFromKeyframeContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** 100 pictures with a keyframe each 25, with [bFrames] B-frames between the others. */
    private fun input(extension: String, bFrames: Int, vararg options: String): String? = path(extension).takeIf {
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=size=64x64:rate=25:duration=4", "-c:v", "mpeg4", "-g", "25", "-bf", "$bFrames", *options), it,
        )
    }

    /** Copies the video of [input] as a recorder that comes [late] packets after the start. */
    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun record(input: String, output: String, late: Int) {
        MediaSource.open(input).use { source ->
            val video = source.streams.first { it.type == MediaType.Video }
            MediaSink.open(output).use { sink ->
                val copy = sink.addCopyStream(source, video)
                source.openPacketReader(listOf(video)).use { reader ->
                    repeat(late) { reader.read()!!.close() }
                    while (true) (reader.read() ?: break).use(copy::write)
                }
            }
        }
    }

    @Test
    fun aRecordingStartsOnTheNextKeyframe() {
        val input = input("mp4", bFrames = 0) ?: return println("copy from keyframe contract degraded: no ffmpeg")
        val output = path("mp4")
        record(input, output, late = 5)
        val packets = readPackets(output, MediaType.Video)
        assertEquals(75, packets.size)
        assertTrue(packets.first().isKeyframe)
        val times = TranscodeFixtures.decodedFrameTimes(output)
        assertEquals(75, times.size)
        assertEquals(0L, times.first())
    }

    @Test
    fun aRecordingWithBFramesHoldsOnlyPicturesThatDecode() {
        val input = input("mp4", bFrames = 2) ?: return
        val output = path("mp4")
        record(input, output, late = 5)
        val packets = readPackets(output, MediaType.Video)
        assertTrue(packets.first().isKeyframe)
        val times = TranscodeFixtures.decodedFrameTimes(output)
        assertEquals(packets.size, times.size)
        assertEquals(0L, times.first())
    }

    @Test
    fun aCopyFromTheStartKeepsEveryPicture() {
        val input = input("mp4", bFrames = 2) ?: return
        val output = path("mp4")
        record(input, output, late = 0)
        assertEquals(100, readPackets(output, MediaType.Video).size)
    }
}
