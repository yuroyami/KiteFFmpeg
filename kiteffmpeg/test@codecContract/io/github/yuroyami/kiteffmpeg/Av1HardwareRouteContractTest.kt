@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The AV1 hardware route (#288). Looked up by codec id, AV1 answers libdav1d, which has no
 * hwaccel, so a hardware request used to decode in software with no sign of it. The route opens
 * FFmpeg's native `av1` decoder with the device and falls back to libdav1d, with every picture,
 * when no hardware picture comes.
 *
 * A 4:4:4 stream forces the fallback on every machine: FFmpeg's native AV1 decoder offers no
 * hardware format for it. A 4:2:0 stream takes the hardware path on an Apple chip with AV1
 * decode and falls back on any other, an M2 among them. Both run where the build carries an
 * accelerator, VideoToolbox or Direct3D 11. The clips are embedded in [Av1RouteMedia].
 *
 * The fallback to libdav1d needs a device. On a host where the device does not open, such as a CI
 * runner with no video adapter, a decoder opened with the accelerator fails typed at open, as an
 * ordinary decoder does, and a hardware transcode logs that and decodes in software.
 */
class Av1HardwareRouteContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** The accelerator this build carries, or null where it carries none. */
    private fun accel(): HardwareAccel? = when {
        "--enable-videotoolbox" in FFmpeg.buildConfiguration -> HardwareAccel.VideoToolbox
        "--enable-d3d11va" in FFmpeg.buildConfiguration -> HardwareAccel.D3d11va
        else -> null
    }

    /** Twelve AV1 pictures of moving test pattern from [clip], written to a file. */
    private fun av1Clip(clip: Av1RouteMedia.Clip): String =
        materializeContractMedia(clip.bytes, clip.sha256).also(paths::add)

    /**
     * The refusal of [accel] on this host, from an ordinary decoder of the contract clip, or null
     * when its device opens. The device does not depend on the codec, so this says whether the
     * AV1 route can open at all.
     */
    private fun deviceRefusal(accel: HardwareAccel): FFmpegException? {
        val path = materializeContractMedia(ContractMedia.bytes, ContractMedia.sha256).also(paths::add)
        return MediaSource.open(path).use { source ->
            try {
                source.openDecoder(checkNotNull(source.primaryVideo), hardware = accel).close()
                null
            } catch (refusal: FFmpegException) {
                refusal
            }
        }
    }

    /** On a host without the device, the route refuses typed at open, with the device's own error. */
    private fun assertRouteRefusedLikeTheDevice(clip: String, accel: HardwareAccel, device: FFmpegException) {
        println("AV1 route: no ${accel.name} device on this host (${device.message})")
        val refusal = assertFailsWith<FFmpegException>("the route opened without a ${accel.name} device") {
            decode(clip, accel)
        }
        assertEquals(device.error.code, refusal.error.code, "the refusal of the route: ${refusal.message}")
    }

    private class Decoded(val route: Int, val hardware: List<Boolean>, val pictures: List<Pair<Long?, ByteArray>>)

    /** Every picture of the first video stream, through a decoder opened with [hardware]. */
    private fun decode(file: String, hardware: HardwareAccel?): Decoded = MediaSource.open(file).use { source ->
        val stream = checkNotNull(source.primaryVideo)
        source.openDecoder(stream, hardware = hardware).use { decoder ->
            val flags = mutableListOf<Boolean>()
            val pictures = mutableListOf<Pair<Long?, ByteArray>>()
            fun drain() {
                while (true) {
                    val frame = decoder.receive() ?: return
                    frame.use {
                        flags += it.info.isHardware
                        val bytes = if (it.info.isHardware) ByteArray(0) else it.copyPlanesToByteArray()
                        pictures += it.info.pts to bytes
                    }
                }
            }
            source.openPacketReader(listOf(stream)).use { reader ->
                while (true) {
                    val packet = reader.read() ?: break
                    packet.use { while (!decoder.send(it)) drain() }
                    drain()
                }
            }
            decoder.send(null)
            drain()
            Decoded(decoder.hardwareRoute, flags, pictures)
        }
    }

    private fun assertSameAsDav1d(routed: Decoded, plain: Decoded) {
        assertTrue(routed.hardware.none { it }, "a picture of the fallback is a hardware frame")
        assertEquals(plain.pictures.map { it.first }, routed.pictures.map { it.first }, "the times of the fallback")
        plain.pictures.indices.forEach { index ->
            assertContentEquals(plain.pictures[index].second, routed.pictures[index].second, "picture $index")
        }
    }

    @Test
    fun aStreamWithNoHardwareFormatFallsBackToDav1dWithEveryPicture() {
        val accel = accel() ?: return skipped("this build carries no AV1 accelerator")
        val clip = av1Clip(Av1RouteMedia.yuv444p)
        val plain = decode(clip, hardware = null)
        assertEquals(12, plain.pictures.size, "pictures of a plain dav1d decode")
        deviceRefusal(accel)?.let { return assertRouteRefusedLikeTheDevice(clip, accel, it) }
        val routed = decode(clip, accel)
        assertEquals(HardwareRouteState.SOFTWARE, routed.route, "the route of a 4:4:4 stream through ${accel.name}")
        assertSameAsDav1d(routed, plain)
    }

    @Test
    fun aMainProfileStreamDecodesInHardwareOrFallsBackWithEveryPicture() {
        val accel = accel() ?: return skipped("this build carries no AV1 accelerator")
        val clip = av1Clip(Av1RouteMedia.yuv420p)
        val plain = decode(clip, hardware = null)
        assertEquals(12, plain.pictures.size, "pictures of a plain dav1d decode")
        deviceRefusal(accel)?.let { return assertRouteRefusedLikeTheDevice(clip, accel, it) }
        val routed = decode(clip, accel)
        if (routed.route == HardwareRouteState.HARDWARE) {
            println("AV1 route: this machine decodes AV1 in hardware through ${accel.name}")
            assertEquals(plain.pictures.map { it.first }, routed.pictures.map { it.first }, "the times of the hardware decode")
            assertTrue(routed.hardware.all { it }, "a picture of the hardware path is a software frame")
        } else {
            println("AV1 route: this machine has no AV1 decode through ${accel.name}; the route fell back")
            assertEquals(HardwareRouteState.SOFTWARE, routed.route, "the route of a 4:2:0 stream through ${accel.name}")
            assertSameAsDav1d(routed, plain)
        }
    }

    @Test
    fun aHardwareTranscodeOfAnAv1StreamTheHardwareRefusesLogsTheFallback() {
        val accel = accel() ?: return skipped("this build carries no AV1 accelerator")
        val clip = av1Clip(Av1RouteMedia.yuv444p)
        val device = deviceRefusal(accel)
        val lines = mutableListOf<String>()
        val output = contractOutputPath("mkv").also(paths::add)
        FFmpeg.addLogListener(FFmpegLogLevel.Warning) { _, component, message ->
            if (component == "kiteffmpeg") lines += message
        }.use {
            runBlocking {
                Transcoder.transcode(
                    input = clip,
                    output = output,
                    spec = VideoEncoderSpec(CodecId.Mpeg4, width = 128, height = 96, frameRate = Rational(24, 1)),
                    videoDecoding = VideoDecoding.Hardware,
                )
            }
        }
        if (device == null) {
            val fallback = lines.filter { "libdav1d" in it }
            assertEquals(1, fallback.size, "fallback lines of the transcode: $lines")
            assertTrue("through ${accel.name}" in fallback.single(), fallback.single())
        } else {
            // No device: the hardware decoder does not open, and the transcode says so once.
            val refused = lines.filter { "did not open" in it }
            assertEquals(1, refused.size, "refusal lines of the transcode: $lines")
            assertTrue("${accel.name} device attach" in refused.single(), refused.single())
            assertTrue("decodes it in software" in refused.single(), refused.single())
            assertTrue(lines.none { "libdav1d" in it }, "the route opened without a device: $lines")
        }
        val pictures = MediaSource.open(output).use { source ->
            runBlocking { source.decodedFrames(checkNotNull(source.primaryVideo)).toList().onEach { it.close() }.size }
        }
        assertEquals(12, pictures, "pictures of the transcode")
    }
}
