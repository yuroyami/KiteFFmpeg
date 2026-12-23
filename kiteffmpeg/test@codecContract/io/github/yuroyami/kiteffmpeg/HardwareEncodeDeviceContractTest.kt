package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The open of a transcode's encoder on a device's frames, and in main memory when the device refuses
 * (#439). It looks FFmpeg's encoder up first, so it runs on the backends that have one.
 */
class HardwareEncodeDeviceContractTest {
    private val spec = VideoEncoderSpec(CodecId.H264, width = 160, height = 120, frameRate = Rational(25, 1))

    private fun unavailable(name: String) = FFmpegException(FFmpegError.Unsupported(-40, "no device for $name"))

    private class FakeDevice : DeviceFrames {
        var closes = 0
        override val softwareFormat: PixelFormat = PixelFormat.Nv12
        override fun upload(frame: Frame): Frame = error("nothing is uploaded here")
        override fun graph(description: String, like: Frame, timeBase: Rational, frameRate: Rational): FilterGraph =
            error("nothing is filtered here")
        override fun close() {
            closes++
        }
    }

    /** FFmpeg's own MPEG-4 encoder, so the lookup in front of the open finds it in every build (#439). */
    private val software = spec.copy(codec = CodecId.Mpeg4, encoder = EncoderId("mpeg4"))

    @Test
    fun anEncoderThatRefusesTheDeviceAndMainMemoryIsUnavailableAsWithoutADevice() {
        val device = FakeDevice()
        val tried = mutableListOf<String>()
        val onDevice = assertFailsWith<FFmpegException> {
            openTranscodeVideoEncoder(
                software, HardwareHost.Apple, device,
                openOnDevice = { _, _ -> tried += "device"; throw unavailable("the device") },
                openInMemory = { tried += "memory"; throw unavailable("main memory") },
            )
        }
        val inMemory = assertFailsWith<FFmpegException> {
            openTranscodeVideoEncoder(
                software, HardwareHost.Apple, null,
                openOnDevice = { _, _ -> error("there is no device") },
                openInMemory = { throw unavailable("main memory") },
            )
        }
        assertEquals(listOf("device", "memory"), tried)
        assertEquals(1, device.closes, "the frame pool is closed before main memory is tried")
        assertEquals(inMemory.error.message, onDevice.error.message)
        assertEquals(listOf(EncoderId("mpeg4")), assertIs<FFmpegError.EncoderUnavailable>(onDevice.error).encoders)
        val refusal = assertIs<FFmpegException>(onDevice.suppressedExceptions.single())
        assertTrue("the device" in refusal.error.message, refusal.error.message)
    }

    @Test
    fun anEncoderThatRefusesOnlyTheDeviceOpensInMainMemory() {
        val device = FakeDevice()
        val opened = openTranscodeVideoEncoder(
            software, HardwareHost.Apple, device,
            openOnDevice = { _, _ -> throw unavailable("the device") },
            openInMemory = { "in memory" },
        )
        assertEquals("in memory", opened.encoder)
        assertEquals(EncoderId("mpeg4"), opened.id)
        assertNull(opened.device)
        assertEquals(1, device.closes)
    }

    @Test
    fun anEncoderThatTakesTheDeviceKeepsIt() {
        val device = FakeDevice()
        val opened = openTranscodeVideoEncoder(
            software, HardwareHost.Apple, device,
            openOnDevice = { _, frames -> frames },
            openInMemory = { error("main memory is not tried") },
        )
        assertEquals<Any?>(device, opened.encoder)
        assertEquals(device, opened.device)
        assertEquals(0, device.closes)
    }
}
