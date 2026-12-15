package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The MediaCodecList checks of a 10-bit HEVC encode (#274) and of the input format (#304), against a fake codec list. */
class DeviceEncodersTest {
    private val main = 0x1
    private val nv12 = 0x15

    private fun encoder(name: String, profiles: IntArray, formats: IntArray, types: List<String> = listOf("video/hevc")) =
        ListedEncoder(name, types) { ListedCapabilities(profiles, formats) }

    private fun spec(format: PixelFormat, options: Map<String, String> = emptyMap()) =
        VideoEncoderSpec(CodecId.Hevc, width = 1920, height = 1080, pixelFormat = format, frameRate = Rational(30, 1), options = options)

    @Test
    fun onlyAP010SpecOnTheMediaCodecHevcEncoderIsChecked() {
        assertTrue(needsMain10Check("hevc_mediacodec", spec(PixelFormat.P010le)))
        assertFalse(needsMain10Check("hevc_mediacodec", spec(PixelFormat.Nv12)))
        assertFalse(needsMain10Check("hevc_videotoolbox", spec(PixelFormat.P010le)))
    }

    @Test
    fun anEncoderThatListsMain10AndP010Passes() {
        val list = listOf(encoder("c2.qti.hevc.encoder", intArrayOf(main, HEVC_PROFILE_MAIN10), intArrayOf(nv12, COLOR_FORMAT_YUV_P010)))
        assertNull(main10Refusal(list, requestedName = null))
    }

    @Test
    fun anEncoderWithoutMain10IsRefusedByName() {
        // An encoder that lists Main only, with no P010 input, which Android 13 added.
        val list = listOf(encoder("OMX.qcom.video.encoder.hevc", intArrayOf(main), intArrayOf(nv12)))
        val refusal = assertNotNull(main10Refusal(list, requestedName = null))
        assertEquals("OMX.qcom.video.encoder.hevc", refusal.encoder)
        assertEquals("main10", refusal.profile)
        assertEquals(0, refusal.code)
        assertTrue("lists no Main10 profile and no P010 input" in refusal.message, refusal.message)
    }

    @Test
    fun main10WithoutP010InputIsRefusedToo() {
        val list = listOf(encoder("c2.exynos.hevc.encoder", intArrayOf(main, HEVC_PROFILE_MAIN10), intArrayOf(nv12)))
        val refusal = assertNotNull(main10Refusal(list, requestedName = null))
        assertTrue("lists no P010 input" in refusal.message, refusal.message)
    }

    @Test
    fun theFirstHevcEncoderIsTheOneCheckedAsCreateEncoderByTypePicksIt() {
        val list = listOf(
            encoder("c2.android.avc.encoder", intArrayOf(main), intArrayOf(nv12), types = listOf("video/avc")),
            encoder("c2.hw.hevc.encoder", intArrayOf(main), intArrayOf(nv12)),
            encoder("c2.android.hevc.encoder", intArrayOf(HEVC_PROFILE_MAIN10), intArrayOf(COLOR_FORMAT_YUV_P010)),
        )
        assertEquals("c2.hw.hevc.encoder", main10Refusal(list, requestedName = null)?.encoder)
        assertNull(main10Refusal(list, requestedName = "c2.android.hevc.encoder"), "the encoder that codec_name picks")
    }

    @Test
    fun aMissingEncoderIsRefused() {
        assertEquals("hevc_mediacodec", main10Refusal(emptyList(), requestedName = null)?.encoder)
        assertEquals("c2.none", main10Refusal(emptyList(), requestedName = "c2.none")?.encoder)
    }

    // The input formats that OMX.qcom.video.encoder.avc lists on a Redmi Note 8 (Android 11): no planar form.
    private val qcomOmxFormats = intArrayOf(
        0x7fa30c06, 0x7fa30c04, 0x7fa30c00, 0x7fa30c09, 0x7fa30c0a, 0x7fa30c08, 0x7fa30c07,
        0x7f000789, 0x7f420888, COLOR_FORMAT_YUV420_SEMI_PLANAR,
    )

    @Test
    fun anEncoderThatListsOnlyNv12OpensWithNv12() {
        val list = listOf(encoder("OMX.qcom.video.encoder.avc", intArrayOf(main), qcomOmxFormats, types = listOf("video/avc")))
        assertEquals(PixelFormat.Nv12, mediaCodecInputFormat(list, "video/avc", requestedName = null, PixelFormat.Yuv420p))
    }

    @Test
    fun anEncoderThatListsPlanarInputKeepsYuv420p() {
        val formats = intArrayOf(0x7f420888, COLOR_FORMAT_YUV420_PLANAR, COLOR_FORMAT_YUV420_SEMI_PLANAR)
        val list = listOf(encoder("c2.qti.avc.encoder", intArrayOf(main), formats, types = listOf("video/avc")))
        assertEquals(PixelFormat.Yuv420p, mediaCodecInputFormat(list, "video/avc", requestedName = null, PixelFormat.Yuv420p))
    }

    @Test
    fun anotherSpecFormatOrAMissingEncoderIsKept() {
        val list = listOf(encoder("OMX.qcom.video.encoder.hevc", intArrayOf(main), qcomOmxFormats))
        assertEquals(PixelFormat.P010le, mediaCodecInputFormat(list, "video/hevc", requestedName = null, PixelFormat.P010le))
        assertEquals(PixelFormat.Yuv420p, mediaCodecInputFormat(list, "video/avc", requestedName = null, PixelFormat.Yuv420p))
        assertEquals(PixelFormat.Yuv420p, mediaCodecInputFormat(list, "video/hevc", requestedName = "c2.none", PixelFormat.Yuv420p))
    }

    @Test
    fun theInputFormatFollowsTheEncoderThatCodecNamePicks() {
        val list = listOf(
            encoder("OMX.qcom.video.encoder.hevc", intArrayOf(main), qcomOmxFormats),
            encoder("c2.android.hevc.encoder", intArrayOf(main), intArrayOf(COLOR_FORMAT_YUV420_PLANAR, COLOR_FORMAT_YUV420_SEMI_PLANAR)),
        )
        assertEquals(PixelFormat.Nv12, mediaCodecInputFormat(list, "video/hevc", requestedName = null, PixelFormat.Yuv420p))
        assertEquals(PixelFormat.Yuv420p, mediaCodecInputFormat(list, "video/hevc", requestedName = "c2.android.hevc.encoder", PixelFormat.Yuv420p))
    }

    @Test
    fun onlyTheMediaCodecEncodersHaveAType() {
        assertEquals("video/avc", mediaCodecType("h264_mediacodec"))
        assertEquals("video/hevc", mediaCodecType("hevc_mediacodec"))
        assertNull(mediaCodecType("libx264"))
    }
}
