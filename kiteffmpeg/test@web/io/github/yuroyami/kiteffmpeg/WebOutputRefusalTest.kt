package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The web writes no file, and every call that would says so. */
class WebOutputRefusalTest {

    @BeforeTest fun start() = forgetCodecModule()

    @AfterTest fun finish() = forgetCodecModule()

    /** Decoding works on the web, so no refusal may say that nothing does (#350). */
    @Test
    fun everyRefusalOfAnOutputSaysThatDecodingWorks() = runTest {
        val refused = mapOf<String, suspend () -> Unit>(
            "Transcoder.transcode" to { Transcoder.transcode(input = "in.mp4", output = "out.mp4") },
            "Remuxer.remux" to { Remuxer.remux(input = "in.mp4", output = "out.mkv") },
            "MediaSink.open" to { MediaSink.open("out.mp4").close() },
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
