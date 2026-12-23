package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.math.abs

/**
 * [VideoDecoding.Hardware] in [Transcoder.transcode] (#273). The hardware decoder of the platform,
 * where there is one, decodes the input, and each picture reaches the filter and the encoder in
 * main memory. A platform without a hardware decoder, and a stream the hardware refuses, decode
 * in software. Either way the output matches a software transcode picture for picture. On an M2
 * the pictures are equal byte for byte. On the macOS CI machine VideoToolbox rounds the chroma a
 * few levels differently, so each picture must be close to its CPU picture and closer to it than
 * to the frames beside it.
 */
class TranscodeHardwareDecodeContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** Two seconds of moving H.264 at 25 fps, with B-frames, or null without a host ffmpeg. */
    private fun h264Clip(): String {
        val out = path("mp4")
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25:duration=2", "-c:v", "libx264", "-g", "25", "-bf", "2", "-pix_fmt", "yuv420p"),
            out,
        )
        return out
    }

    private fun pictures(file: String): List<Pair<Long?, ByteArray>> = runBlocking {
        MediaSource.open(file).use { source ->
            source.decodedFrames(checkNotNull(source.primaryVideo)).toList()
                .map { frame -> frame.use { it.info.pts to it.copyPlanesToByteArray() } }
        }
    }

    private fun transcode(input: String, decoding: VideoDecoding, videoFilter: String? = null): String {
        val output = path("mkv")
        runBlocking {
            Transcoder.transcode(
                input = input,
                output = output,
                spec = VideoEncoderSpec(CodecId.Mpeg4, width = 320, height = 240, frameRate = Rational(25, 1)),
                videoFilter = videoFilter,
                videoDecoding = decoding,
            )
        }
        return output
    }

    private fun assertSameOutput(input: String, videoFilter: String?) {
        val software = pictures(transcode(input, VideoDecoding.Software, videoFilter))
        val hardware = pictures(transcode(input, VideoDecoding.Hardware, videoFilter))
        assertEquals(50, software.size, "frames of the software transcode")
        assertEquals(software.map { it.first }, hardware.map { it.first }, "the times of the hardware transcode")
        software.indices.forEach { index ->
            val device = hardware[index].second
            val own = meanDifference(software[index].second, device)
            assertTrue(own < 4.0, "picture $index differs from the CPU decode by $own per byte on average")
            // Closer to its own CPU picture than to the frames beside it: the right picture, not a near one.
            listOf(index - 1, index + 1).filter { it in software.indices }.forEach { other ->
                val neighbour = meanDifference(software[other].second, device)
                assertTrue(own < neighbour, "picture $index is $own from its CPU picture and $neighbour from picture $other")
            }
        }
    }

    /** The mean absolute difference of two pictures of one size, in levels per byte. */
    private fun meanDifference(a: ByteArray, b: ByteArray): Double {
        assertEquals(a.size, b.size, "the sizes of two pictures")
        return a.indices.sumOf { abs((a[it].toInt() and 0xFF) - (b[it].toInt() and 0xFF)).toLong() }.toDouble() / a.size
    }

    @Test
    fun aHardwareDecodeEncodesTheSamePicturesAsASoftwareDecode() {
        val input = h264Clip()
        assertSameOutput(input, videoFilter = null)
    }

    @Test
    fun aHardwareDecodeFeedsACpuFilterFromMainMemory() {
        val input = h264Clip()
        assertSameOutput(input, videoFilter = "hflip")
    }

    /** A codec beside H.264 transcodes in full with hardware requested, on whichever decoder opens for it. */
    @Test
    fun anotherCodecTranscodesInFullWithHardwareRequested() {
        val input = path("mkv")
        MediaSink.open(input).use { sink ->
            val video = sink.addVideoEncoder(VideoEncoderSpec(CodecId.Mpeg4, width = 64, height = 64, frameRate = Rational(25, 1)))
            repeat(25) { index ->
                val grey = ByteArray(64 * 64 * 3 / 2) { (index * 8).toByte() }
                video.encode(Frame.ofVideo(grey, 64, 64, PixelFormat.Yuv420p, index * 40_000L))
            }
            video.finish()
        }
        val output = path("mkv")
        runBlocking {
            Transcoder.transcode(
                input = input,
                output = output,
                spec = VideoEncoderSpec(CodecId.Mpeg4, width = 64, height = 64, frameRate = Rational(25, 1)),
                videoDecoding = VideoDecoding.Hardware,
            )
        }
        assertEquals(25, pictures(output).size, "frames of the output")
    }
}
