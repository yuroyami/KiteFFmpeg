package io.github.yuroyami.kiteffmpeg.check

import io.github.yuroyami.kiteffmpeg.FFmpegLogLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The result logic of the device transcode check (#293), on the host. */
class CheckReportTest {
    private fun outcome(
        encoder: String? = "h264_mediacodec",
        framesEncoded: Long = 30,
        framesDecodedBack: Int = 30,
        fallbacks: List<String> = emptyList(),
    ) = TranscodeOutcome("h264_mediacodec", encoder, "Memory", framesEncoded, framesDecodedBack, fallbacks)

    @Test
    fun aHardwareTranscodeNamesItsDecoderAndEncoder() {
        assertEquals(
            "transcode=PASS frames=30 decoder=h264_mediacodec encoder=h264_mediacodec framePath=Memory " +
                "decodeBack=h264_mediacodec",
            transcodeResult(outcome(), expectedFrames = 30),
        )
    }

    @Test
    fun theWatchKeepsOnlyTheFallbackWarningsOfKiteFFmpeg() {
        val watch = DecoderFallbackWatch()
        val fallback = "The hardware decoder did not open for video stream 0 (h264): no device. " +
            "The transcode decodes it in software."
        watch.log(FFmpegLogLevel.Warning, "kiteffmpeg", fallback)
        watch.log(FFmpegLogLevel.Warning, "h264", "The hardware decoder of FFmpeg says something else")
        watch.log(FFmpegLogLevel.Warning, "kiteffmpeg", "Another warning of KiteFFmpeg")
        watch.log(FFmpegLogLevel.Info, "kiteffmpeg", "The hardware decoder runs.")
        assertEquals(listOf(fallback), watch.fallbacks)
    }

    @Test
    fun aSoftwareFallbackFailsTheCheck() {
        val error = assertFailsWith<IllegalStateException> {
            transcodeResult(outcome(fallbacks = listOf("The hardware decoder did not open")), expectedFrames = 30)
        }
        assertTrue("did not decode with h264_mediacodec" in error.message.orEmpty(), error.message)
    }

    @Test
    fun aMissingEncoderOrAWrongFrameCountFailsTheCheck() {
        assertFailsWith<IllegalStateException> { transcodeResult(outcome(encoder = null), expectedFrames = 30) }
        assertFailsWith<IllegalStateException> { transcodeResult(outcome(framesEncoded = 29), expectedFrames = 30) }
        assertFailsWith<IllegalStateException> { transcodeResult(outcome(framesDecodedBack = 31), expectedFrames = 30) }
    }

    @Test
    fun theProcessLineNamesTheAbiOfTheNativeLibraryFolder() {
        val app = "/data/app/~~a1/io.github.yuroyami.kiteffmpeg.check-b2/lib"
        assertEquals("process=32-bit abi=armeabi-v7a", processResult(is64Bit = false, "$app/arm"))
        assertEquals("process=64-bit abi=arm64-v8a", processResult(is64Bit = true, "$app/arm64/"))
        assertEquals("process=64-bit abi=x86_64", processResult(is64Bit = true, "$app/x86_64"))
        assertEquals("process=32-bit abi=x86", processResult(is64Bit = false, "$app/x86"))
    }

    @Test
    fun aBitnessThatDoesNotMatchTheAbiOrAnUnknownFolderFailsTheCheck() {
        val app = "/data/app/~~a1/io.github.yuroyami.kiteffmpeg.check-b2/lib"
        assertFailsWith<IllegalStateException> { processResult(is64Bit = true, "$app/arm") }
        assertFailsWith<IllegalStateException> { processResult(is64Bit = false, "$app/arm64") }
        assertFailsWith<IllegalStateException> { processResult(is64Bit = true, "$app/mips") }
    }

    private fun measurement(
        wallNanos: Long = 12_500_000_000L,
        cpuMillis: Long = 20_000L,
        framesEncoded: Long = 300,
        encoder: String? = "hevc_mediacodec",
        fallbacks: List<String> = emptyList(),
    ) = Measurement(
        "measure.mp4", 10_000_000L, wallNanos, cpuMillis, framesEncoded, "hevc_mediacodec", encoder, "Memory", fallbacks,
    )

    @Test
    fun theMeasureLineGivesTheTimesTheCoresAndTheSpeed() {
        assertEquals(
            "measure=PASS clip=measure.mp4 frames=300 clipSeconds=10.000 wallSeconds=12.500 cpuSeconds=20.000 " +
                "cores=1.60 speed=0.80x decoder=hevc_mediacodec encoder=hevc_mediacodec framePath=Memory",
            measureResult(measurement()),
        )
    }

    @Test
    fun theMeasureLineUsesADotInEveryLocale() {
        val saved = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.GERMANY)
        try {
            assertTrue("cores=1.60 speed=0.80x" in measureResult(measurement()))
        } finally {
            java.util.Locale.setDefault(saved)
        }
    }

    @Test
    fun aFallbackOrAnEmptyRunFailsTheMeasurement() {
        assertFailsWith<IllegalStateException> { measureResult(measurement(fallbacks = listOf("The hardware decoder"))) }
        assertFailsWith<IllegalStateException> { measureResult(measurement(encoder = null)) }
        assertFailsWith<IllegalStateException> { measureResult(measurement(framesEncoded = 0)) }
        assertFailsWith<IllegalStateException> { measureResult(measurement(wallNanos = 0)) }
    }

    @Test
    fun anEightBitClipNamesItsMediaCodecDecoderAndATenBitClipFails() {
        assertEquals("hevc_mediacodec", measureDecoder("hevc", "yuv420p"))
        assertEquals("h264_mediacodec", measureDecoder("h264", "nv12"))
        assertFailsWith<IllegalStateException> { measureDecoder("hevc", "yuv420p10le") }
        assertFailsWith<IllegalStateException> { measureDecoder("hevc", "p010le") }
    }
}
