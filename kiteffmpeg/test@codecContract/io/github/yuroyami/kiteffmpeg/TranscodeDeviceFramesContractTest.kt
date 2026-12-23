package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.log10
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pictures that stay on the device from the VideoToolbox decoder to the VideoToolbox encoder
 * (#273). The device path must give the same pictures as the path that downloads each picture into
 * main memory, within the loss of two hardware encodes. A software picture in the middle of the
 * hardware stream, as a decoder that falls back hands it over, is uploaded and encoded too. A build
 * or a machine without the VideoToolbox encoder skips these tests.
 */
class TranscodeDeviceFramesContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        DeviceFaults.disarm()
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private val hasVideoToolboxEncoder: Boolean
        get() = FFmpeg.hasEncoder(EncoderId.H264VideoToolbox.name)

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

    /** Transcodes [input] to H.264 on VideoToolbox and answers the output with the path it reported. */
    private fun transcode(input: String, width: Int, height: Int, videoFilter: String?): Pair<String, VideoFramePath?> {
        val output = path("mkv")
        var last: TranscodeProgress? = null
        runBlocking {
            Transcoder.transcode(
                input = input,
                output = output,
                spec = VideoEncoderSpec(
                    CodecId.H264,
                    width = width,
                    height = height,
                    frameRate = Rational(25, 1),
                    bitrateBps = 8_000_000L,
                    encoder = EncoderId.H264VideoToolbox,
                ),
                videoFilter = videoFilter,
                videoDecoding = VideoDecoding.Hardware,
                onProgress = { last = it },
            )
        }
        return output to last?.videoFramePath
    }

    /** The peak signal-to-noise ratio of two pictures of one size, over every byte, in decibels. */
    private fun psnr(a: ByteArray, b: ByteArray): Double {
        assertEquals(a.size, b.size, "the sizes of two pictures")
        var squares = 0.0
        for (i in a.indices) {
            val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            squares += d * d
        }
        val mse = squares / a.size
        return if (mse == 0.0) 99.0 else 10 * log10(255.0 * 255.0 / mse)
    }

    private fun assertClose(expected: String, actual: String, minimumDb: Double) {
        val reference = pictures(expected)
        val device = pictures(actual)
        assertEquals(50, reference.size, "frames of the path through main memory")
        assertEquals(reference.map { it.first }, device.map { it.first }, "the times of the device path")
        reference.indices.forEach { index ->
            val db = psnr(reference[index].second, device[index].second)
            assertTrue(db >= minimumDb, "picture $index is $db dB from the path through main memory, below $minimumDb dB")
        }
    }

    @Test
    fun theDevicePathEncodesThePicturesOfTheDownloadPath() {
        if (!hasVideoToolboxEncoder) return skipped("no h264_videotoolbox encoder in this build")
        val input = h264Clip()
        // `null` is not a device filter, so it sends each hardware picture through main memory.
        val (download, downloadPath) = transcode(input, 320, 240, videoFilter = "null")
        val (device, devicePath) = transcode(input, 320, 240, videoFilter = null)
        assertEquals(VideoFramePath.Memory, downloadPath, "the path of the transcode with a CPU filter")
        assertEquals(VideoFramePath.Device, devicePath, "the path of the transcode without a filter")
        assertClose(download, device, minimumDb = 35.0)
    }

    @Test
    fun aSoftwarePictureInTheHardwareStreamIsUploaded() {
        if (!hasVideoToolboxEncoder) return skipped("no h264_videotoolbox encoder in this build")
        val input = h264Clip()
        val (download, _) = transcode(input, 320, 240, videoFilter = "null")
        DeviceFaults.armSoftwareFrame(10)
        val (device, devicePath) = transcode(input, 320, 240, videoFilter = null)
        assertEquals(VideoFramePath.Device, devicePath, "the path of the transcode with a software picture in it")
        assertClose(download, device, minimumDb = 35.0)
    }

    @Test
    fun scaleVtKeepsThePicturesOnTheDevice() {
        if (!hasVideoToolboxEncoder) return skipped("no h264_videotoolbox encoder in this build")
        if (!FFmpeg.hasFilter("scale_vt")) return skipped("no scale_vt filter in this build")
        val input = h264Clip()
        val (download, downloadPath) = transcode(input, 160, 120, videoFilter = "scale=160:120")
        DeviceFaults.armSoftwareFrame(7)
        val (device, devicePath) = transcode(input, 160, 120, videoFilter = "scale_vt=w=160:h=120")
        assertEquals(VideoFramePath.Memory, downloadPath, "the path of the transcode with scale")
        assertEquals(VideoFramePath.Device, devicePath, "the path of the transcode with scale_vt")
        // Two scalers of their own, so the bound is looser than for the same pictures.
        assertClose(download, device, minimumDb = 28.0)
    }

    @Test
    fun aSoftwareDecodeTakesThePathThroughMainMemory() {
        val input = h264Clip()
        val output = path("mkv")
        var last: TranscodeProgress? = null
        runBlocking {
            Transcoder.transcode(
                input = input,
                output = output,
                spec = VideoEncoderSpec(CodecId.Mpeg4, width = 320, height = 240, frameRate = Rational(25, 1)),
                videoDecoding = VideoDecoding.Hardware,
                onProgress = { last = it },
            )
        }
        assertEquals(VideoFramePath.Memory, last?.videoFramePath, "the path of an encode that is not VideoToolbox")
    }
}
