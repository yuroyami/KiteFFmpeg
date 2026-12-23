@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * One device named among several (#506). No machine has the devices named here, so every request must
 * fail, and none may run on the default device or on the CPU instead.
 */
class NamedHardwareDeviceContractTest : ContractFiles() {
    private val outputs = mutableListOf<String>()

    private fun outputFile(): String = contractOutputPath("mkv").also(outputs::add)

    @AfterTest
    fun deleteOutputs(): Unit = outputs.forEach(::deleteContractPath)

    private val spec = VideoEncoderSpec(CodecId.Mpeg4, width = 160, height = 120, frameRate = Rational(25, 1))

    private fun clip() = contractMedia(ContractMedia.bytes, ContractMedia.sha256)

    @Test
    fun aDecoderOnADeviceThatIsNotThereIsUnsupportedAndNamesIt() {
        MediaSource.open(clip()).use { source ->
            val stream = checkNotNull(source.primaryVideo)
            val absent = listOf(
                HardwareAccel.Vaapi to "/dev/dri/renderD999",
                HardwareAccel.Cuda to "9999",
                HardwareAccel.Cuda to "/dev/dri/renderD128",
                HardwareAccel.D3d11va to "9999",
                HardwareAccel.D3d11va to "the second one",
                HardwareAccel.VideoToolbox to "1",
            )
            absent.forEach { (hardware, device) ->
                val failure = assertFailsWith<FFmpegException>("${hardware.name} $device") {
                    source.openDecoder(stream, hardware = hardware, hardwareDevice = device).close()
                }
                val refusal = assertIs<FFmpegError.Unsupported>(failure.error, "${hardware.name} $device")
                assertTrue(device in refusal.message, refusal.message)
                assertTrue(refusal.code != 0, "the code of the device is kept: $refusal")
            }
        }
    }

    @Test
    fun aDeviceWithoutAnAccelerationIsRefused() {
        MediaSource.open(clip()).use { source ->
            val failure = assertFailsWith<FFmpegException> {
                source.openDecoder(checkNotNull(source.primaryVideo), hardwareDevice = "/dev/dri/renderD128").close()
            }
            assertIs<FFmpegError.InvalidArgument>(failure.error)
        }
    }

    @Test
    fun aTranscodeOnADeviceThatIsNotThereFailsAndDecodesNothingOnTheCpu(): Unit = runBlocking {
        listOf("/dev/dri/renderD999", "9999").forEach { device ->
            val failure = assertFailsWith<FFmpegException>(device) {
                Transcoder.transcode(
                    input = clip(), output = outputFile(), spec = spec, videoFilter = "scale=160:120",
                    videoDecoding = VideoDecoding.Hardware, hardwareDevice = device,
                )
            }
            assertTrue(device in assertIs<FFmpegError.Unsupported>(failure.error).message, "${failure.error}")
        }
    }

    @Test
    fun aTranscodeThatDecodesOnTheCpuTakesNoDevice(): Unit = runBlocking {
        assertFailsWith<IllegalArgumentException> {
            Transcoder.transcode(input = clip(), output = outputFile(), spec = spec, hardwareDevice = "1")
        }
    }

    @Test
    fun anEncoderOnADeviceThatIsNotThereIsUnsupported() {
        val absent = listOf(EncoderId.H264Vaapi to "/dev/dri/renderD999", EncoderId.H264Nvenc to "9999", EncoderId.H264Amf to "9999")
        MediaSink.open(outputFile()).use { sink ->
            absent.filter { FFmpeg.hasEncoder(it.first.name) }.forEach { (encoder, device) ->
                val named = VideoEncoderSpec(CodecId.H264, 1280, 720, frameRate = Rational(30, 1), encoder = encoder, hardwareDevice = device)
                val failure = assertFailsWith<FFmpegException>(encoder.name) { sink.addVideoEncoder(named) }
                assertTrue(device in assertIs<FFmpegError.Unsupported>(failure.error, encoder.name).message, "${failure.error}")
            }
        }
    }

    @Test
    fun anEncoderThatRunsOnNoDeviceRefusesTheName() {
        MediaSink.open(outputFile()).use { sink ->
            val failure = assertFailsWith<FFmpegException> { sink.addVideoEncoder(spec.copy(hardwareDevice = "1")) }
            val refusal = assertIs<FFmpegError.Unsupported>(failure.error)
            assertTrue("mpeg4" in refusal.message, refusal.message)
        }
        assertEquals("1", spec.copy(hardwareDevice = "1").copy(width = 320).hardwareDevice)
    }
}
