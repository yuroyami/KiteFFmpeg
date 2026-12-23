package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The mapping between a format and the implementations that write or read it, against the linked FFmpeg. */
internal class CodecMappingContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    @Test
    fun anEncoderMapsToTheFormatItWrites() {
        assertEquals(CodecId.Mpeg4, FFmpeg.codecOf(EncoderId.Mpeg4))
        assertEquals(CodecId.Aac, FFmpeg.codecOf(EncoderId.Aac))
        assertEquals(CodecId.Png, FFmpeg.codecOf(EncoderId.Png))
        assertNull(FFmpeg.codecOf(EncoderId("no_such_encoder")))
        // Present only in a GPL build, and then it writes H.264.
        FFmpeg.codecOf(EncoderId.Libx264)?.let { assertEquals(CodecId.H264, it) }
        if (FFmpeg.hasEncoder(EncoderId.H264VideoToolbox.name)) {
            assertEquals(CodecId.H264, FFmpeg.codecOf(EncoderId.H264VideoToolbox))
        }
    }

    @Test
    fun aFormatListsItsEncodersWithFfmpegsDefaultFirst() {
        assertEquals(EncoderId.Mpeg4, FFmpeg.encodersFor(CodecId.Mpeg4).first())
        assertEquals(emptyList(), FFmpeg.encodersFor(CodecId("not_a_format")))
        // An encoder name is not a format, which is the confusion the split removes.
        assertEquals(emptyList(), FFmpeg.encodersFor(CodecId("libx264")))
        for (encoder in FFmpeg.encodersFor(CodecId.H264)) {
            assertEquals(CodecId.H264, FFmpeg.codecOf(encoder), "${encoder.name} is listed for H.264")
        }
    }

    @Test
    fun aDecoderMapsToTheFormatItReads() {
        assertEquals(CodecId.Av1, FFmpeg.codecOf(DecoderId.LibDav1d), "dav1d ships in every build")
        assertTrue(DecoderId.LibDav1d in FFmpeg.decodersFor(CodecId.Av1))
        assertEquals(DecoderId("h264"), FFmpeg.decodersFor(CodecId.H264).first())
        assertNull(FFmpeg.codecOf(DecoderId("no_such_decoder")))
    }

    /** The device types that this build carries are asked of FFmpeg by an open, so the two answers must agree (#523). */
    @Test
    fun aDecoderTellsWhichAccelerationsItTakes() {
        val h264 = FFmpeg.hardwareAccelsFor(DecoderId("h264"))
        assertTrue(ATTACHABLE_HARDWARE.containsAll(h264))
        assertEquals(h264, FFmpeg.hardwareAccelsFor(DecoderId("hevc")))
        assertEquals(h264, FFmpeg.hardwareAccelsFor(DecoderId("av1")), "the native decoder of the AV1 route")
        assertTrue(h264.isNotEmpty(), "every desktop build decodes H.264 in hardware")
        assertEquals(emptyList(), FFmpeg.hardwareAccelsFor(DecoderId.LibDav1d))
        assertEquals(emptyList(), FFmpeg.hardwareAccelsFor(DecoderId("aac")))
        assertEquals(emptyList(), FFmpeg.hardwareAccelsFor(DecoderId("no_such_decoder")))
    }

    @Test
    fun theMachineAnswersWhetherItDecodesInHardware() {
        for (accel in ATTACHABLE_HARDWARE) {
            for (codec in listOf(CodecId.H264, CodecId.Hevc, CodecId.Av1)) {
                val lines = mutableListOf<String>()
                val answer = FFmpeg.addLogListener(FFmpegLogLevel.Error) { _, _, message -> lines += message }
                    .use { FFmpeg.hardwareDecodeSupport(codec, accel, 1920, 1080) }
                assertEquals(emptyList<String>(), lines, "asking ${accel.name} about ${codec.name}")
                if (accel !in FFmpeg.hardwareAccelsFor(DecoderId("h264"))) assertEquals(HardwareSupport.No, answer)
            }
            assertEquals(HardwareSupport.No, FFmpeg.hardwareDecodeSupport(CodecId.Aac, accel, 1920, 1080))
            assertEquals(HardwareSupport.No, FFmpeg.hardwareDecodeSupport(CodecId("not_a_format"), accel, 1920, 1080))
            // No driver takes a picture this large.
            assertTrue(FFmpeg.hardwareDecodeSupport(CodecId.H264, accel, 1_000_000, 1_000_000) != HardwareSupport.Yes || accel == HardwareAccel.VideoToolbox)
            val empty = assertFailsWith<FFmpegException> { FFmpeg.hardwareDecodeSupport(CodecId.H264, accel, 0, 1080) }
            assertIs<FFmpegError.InvalidArgument>(empty.error)
        }
        assertEquals(HardwareSupport.No, FFmpeg.hardwareDecodeSupport(CodecId.H264, HardwareAccel("vulkan"), 1920, 1080))
    }

    private fun spec(codec: CodecId, encoder: EncoderId? = null) =
        VideoEncoderSpec(codec = codec, encoder = encoder, width = 64, height = 48, frameRate = Rational(25, 1))

    @Test
    fun aSpecOpensTheFormatsDefaultEncoderOrTheOneItNamesAndRefusesAMismatch() {
        val path = contractOutputPath("mkv").also(paths::add)
        MediaSink.open(path).use { sink ->
            sink.addVideoEncoder(spec(CodecId.Mpeg4))
            val mismatch = assertFailsWith<FFmpegException> { sink.addVideoEncoder(spec(CodecId.H264, EncoderId.Mpeg4)) }
            assertIs<FFmpegError.InvalidArgument>(mismatch.error)
            assertTrue("writes 'mpeg4'" in (mismatch.message ?: ""), "the refusal says what it writes: ${mismatch.message}")
        }
    }

    @Test
    fun anEncoderNameInTheFormatFieldIsRefusedWithTheWayOut() {
        val path = contractOutputPath("mkv").also(paths::add)
        MediaSink.open(path).use { sink ->
            val failure = assertFailsWith<FFmpegException> { sink.addVideoEncoder(spec(CodecId("libx264"))) }
            assertIs<FFmpegError.InvalidArgument>(failure.error)
            assertTrue("EncoderId(\"libx264\")" in (failure.message ?: ""), "the refusal names the fix: ${failure.message}")
            val missing = assertFailsWith<FFmpegException> { sink.addVideoEncoder(spec(CodecId.Mpeg4, EncoderId("no_such_encoder"))) }
            assertIs<FFmpegError.EncoderNotFound>(missing.error)
        }
    }
}
