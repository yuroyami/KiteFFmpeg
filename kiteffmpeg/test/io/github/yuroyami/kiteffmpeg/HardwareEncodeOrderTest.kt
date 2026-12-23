package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The encoders a transcode tries when its spec names none (#218), and its typed refusals. */
class HardwareEncodeOrderTest {
    private val spec = VideoEncoderSpec(CodecId.H264, width = 160, height = 120, frameRate = Rational(25, 1))

    private fun unavailable(name: String) = FFmpegException(FFmpegError.Unsupported(-40, "no device for $name"))

    @Test
    fun windowsTriesNvencThenAmfThenMediaFoundationInHardwareThenInSoftware() {
        val candidates = encoderCandidates(HardwareHost.Windows, CodecId.H264)
        assertEquals(
            listOf(EncoderId.H264Nvenc, EncoderId.H264Amf, EncoderId.H264Mf, EncoderId.H264Mf),
            candidates.map { it.encoder },
        )
        assertEquals(mapOf("hw_encoding" to "1"), candidates[2].options)
        assertEquals(emptyMap(), candidates[3].options)
        assertEquals(listOf(EncoderId.HevcNvenc, EncoderId.HevcAmf, EncoderId.HevcMf, EncoderId.HevcMf), encoderCandidates(HardwareHost.Windows, CodecId.Hevc).map { it.encoder })
        assertEquals(listOf(EncoderId.Av1Nvenc, EncoderId.Av1Amf, EncoderId.Av1Mf, EncoderId.Av1Mf), encoderCandidates(HardwareHost.Windows, CodecId.Av1).map { it.encoder })
    }

    @Test
    fun linuxTriesNvencThenVaapi() {
        assertEquals(listOf(EncoderId.H264Nvenc, EncoderId.H264Vaapi), encoderCandidates(HardwareHost.Linux, CodecId.H264).map { it.encoder })
        assertEquals(listOf(EncoderId.HevcNvenc, EncoderId.HevcVaapi), encoderCandidates(HardwareHost.Linux, CodecId.Hevc).map { it.encoder })
        assertEquals(listOf(EncoderId.Av1Nvenc, EncoderId.Av1Vaapi), encoderCandidates(HardwareHost.Linux, CodecId.Av1).map { it.encoder })
    }

    @Test
    fun otherSystemsAndOtherCodecsKeepFFmpegsOwnEncoder() {
        listOf(HardwareHost.Apple, HardwareHost.Other).forEach { host ->
            assertEquals(emptyList(), encoderCandidates(host, CodecId.H264), host.name)
        }
        listOf(HardwareHost.Windows, HardwareHost.Linux).forEach { host ->
            listOf(CodecId.Mpeg4, CodecId.Vp9).forEach { codec ->
                assertEquals(emptyList(), encoderCandidates(host, codec), "${host.name} ${codec.name}")
            }
        }
    }

    @Test
    fun theWalkOpensTheFirstEncoderThatOpensAndReportsIt() {
        val tried = mutableListOf<String>()
        val (opened, encoder) = openVideoEncoder(
            spec,
            encoderCandidates(HardwareHost.Windows, CodecId.H264),
            open = { candidate ->
                tried += candidate.encoder!!.name + candidate.options.entries.joinToString("") { " ${it.key}=${it.value}" }
                if (candidate.encoder != EncoderId.H264Mf || candidate.options.isNotEmpty()) throw unavailable(candidate.encoder.name)
                "opened ${candidate.encoder.name}"
            },
        )
        assertEquals(listOf("h264_nvenc", "h264_amf", "h264_mf hw_encoding=1", "h264_mf"), tried)
        assertEquals("opened h264_mf", opened)
        assertEquals(EncoderId.H264Mf, encoder)
    }

    @Test
    fun theWalkKeepsTheCallersOptions() {
        val withPreset = spec.copy(options = mapOf("b_strategy" to "0"))
        val (seen, _) = openVideoEncoder(withPreset, encoderCandidates(HardwareHost.Windows, CodecId.H264).drop(2), open = { it.options })
        assertEquals(mapOf("b_strategy" to "0", "hw_encoding" to "1"), seen)
    }

    @Test
    fun aWalkWithNoEncoderThatOpensFailsTypedNamingEveryEncoder() {
        val failure = assertFailsWith<FFmpegException> {
            openVideoEncoder(spec, encoderCandidates(HardwareHost.Linux, CodecId.H264), open = { throw unavailable(it.encoder!!.name) })
        }
        val error = assertIs<FFmpegError.EncoderUnavailable>(failure.error)
        assertEquals(listOf(EncoderId.H264Nvenc, EncoderId.H264Vaapi), error.encoders)
        assertEquals(-40, error.code)
        listOf("h264_nvenc", "h264_vaapi").forEach { assertTrue(it in error.message, error.message) }
    }

    @Test
    fun aNamedEncoderThatFailsGivesATypedErrorThatNamesIt() {
        val named = spec.copy(encoder = EncoderId.HevcAmf)
        var opens = 0
        val failure = assertFailsWith<FFmpegException> {
            openVideoEncoder(named, encoderCandidates(HardwareHost.Windows, CodecId.H264), open = {
                opens += 1
                throw unavailable("hevc_amf")
            })
        }
        val error = assertIs<FFmpegError.EncoderUnavailable>(failure.error)
        assertEquals(listOf(EncoderId.HevcAmf), error.encoders)
        assertTrue("hevc_amf" in error.message, error.message)
        assertEquals(1, opens, "a named encoder is the only one tried")
    }

    @Test
    fun aNamedEncoderThatTheBuildLacksKeepsItsOwnError() {
        val named = spec.copy(encoder = EncoderId.Libx264)
        val failure = assertFailsWith<FFmpegException> {
            openVideoEncoder(named, emptyList(), open = { throw FFmpegException(FFmpegError.EncoderNotFound(0, "No encoder named 'libx264'.")) })
        }
        assertIs<FFmpegError.EncoderNotFound>(failure.error)
    }

    @Test
    fun withNoListTheSpecOpensAsItIs() {
        val (opened, encoder) = openVideoEncoder(spec, emptyList(), open = { it })
        assertEquals(spec, opened)
        assertNull(encoder, "FFmpeg's own choice is read back from the opened encoder")
    }

    @Test
    fun anErrorThatIsNotARefusalIsNotSwallowed() {
        assertFailsWith<IllegalStateException> {
            openVideoEncoder(spec, encoderCandidates(HardwareHost.Linux, CodecId.H264), open = { error("a bug, not a refusal") })
        }
    }

    @Test
    fun theVaapiEncodersTakeTheirPicturesFromAVaapiPool() {
        assertEquals("vaapi", hardwareFramesType("h264_vaapi"))
        assertEquals("vaapi", hardwareFramesType("av1_vaapi"))
        assertNull(hardwareFramesType("h264_nvenc"))
        assertNull(hardwareFramesType("h264_videotoolbox"))
        assertEquals(PixelFormat.Nv12, hardwareFramesFormat(PixelFormat.Yuv420p))
        assertEquals(PixelFormat.Nv12, hardwareFramesFormat(PixelFormat.Nv12))
        assertEquals(PixelFormat.P010le, hardwareFramesFormat(PixelFormat.Yuv420p10le))
        assertEquals(PixelFormat.P010le, hardwareFramesFormat(PixelFormat.P010le))
        assertNull(hardwareFramesFormat(PixelFormat.Rgba))
    }
}
