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
}
