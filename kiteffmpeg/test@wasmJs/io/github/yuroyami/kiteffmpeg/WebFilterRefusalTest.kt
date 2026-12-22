package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.FilterChain
import io.github.yuroyami.kiteffmpeg.dsl.Scale
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The web builds no filter graph. It says so the same way on every route, and it does not claim to
 * have a filter a caller cannot use.
 */
class WebFilterRefusalTest {

    @BeforeTest fun start() = forgetCodecModule()

    @AfterTest fun finish() = forgetCodecModule()

    @Test
    fun noFilterIsUsableOnTheWeb() {
        useCodecModule(fakeCodecModule())
        assertFalse(FFmpeg.hasFilter("scale"))
        assertFalse(FFmpeg.hasFilter("aresample"))
    }

    @Test
    fun aStringBuildSaysFilteringIsNotOfferedOnTheWeb() {
        val failure = assertFailsWith<FFmpegException> {
            FilterGraph.buildVideo("scale=16:16", 32, 32, PixelFormat.Yuv420p, Rational(1, 25), Rational(25, 1))
        }
        assertIs<FFmpegError.Unsupported>(failure.error)
        val message = failure.message.orEmpty()
        assertTrue("no filter graph on the web" in message, message)
        assertFalse("not implemented" in message, "decoding does work on the web: $message")
    }

    @Test
    fun aTypedChainSaysTheSameRatherThanNamingMissingFilters() {
        useCodecModule(fakeCodecModule())
        val failure = assertFailsWith<FFmpegException> { FilterChain(listOf(Scale(16, 16))).requireAvailable() }
        assertIs<FFmpegError.Unsupported>(failure.error)
        assertTrue("no filter graph on the web" in failure.message.orEmpty(), failure.message.orEmpty())
    }

    /** Decoding works on the web, so no refusal may say that nothing does (#350). */
    @Test
    fun everyRefusalOfAnOutputSaysThatDecodingWorks() = runTest {
        val refused = mapOf<String, suspend () -> Unit>(
            "Transcoder.transcode" to { Transcoder.transcode(input = "in.mp4", output = "out.mp4") },
            "Remuxer.remux" to { Remuxer.remux(input = "in.mp4", output = "out.mkv") },
            "MediaSink.open" to { MediaSink.open("out.mp4").close() },
            "Resampler" to { Resampler(AudioSpec(48_000, 2, SampleFormat.FltP), AudioSpec(44_100, 2, SampleFormat.S16)).close() },
        )
        for ((name, call) in refused) {
            val failure = assertFailsWith<FFmpegException>(name) { call() }
            assertIs<FFmpegError.Unsupported>(failure.error, name)
            val message = failure.message.orEmpty()
            assertFalse("not implemented" in message, "$name: $message")
            assertTrue("Decoding works on the web" in message, "$name: $message")
        }
    }
}
