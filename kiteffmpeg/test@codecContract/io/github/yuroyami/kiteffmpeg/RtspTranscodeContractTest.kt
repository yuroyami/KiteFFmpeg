package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Transcodes from a camera that takes one connection. A device cannot listen on the loopback from this suite, so the cases skip there. */
internal class RtspTranscodeContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private val pictures = VideoEncoderSpec(CodecId.Mpeg4, bitrateBps = 100_000)

    /** A transcode reads the first picture of a film with a second open, which most cameras refuse. */
    @Test
    fun aCameraWithOneReaderIsTranscoded() {
        for ((filter, shape) in listOf(null to "64x48 1", "scale=64:24" to "64x24 1/2")) {
            val listener = listenOnLoopback() ?: return skipped("cannot listen on the loopback")
            val output = path("mp4")
            RtspTestServer(listener, timeoutSeconds = 30, recording = RtspRecording.tenSeconds).use { server ->
                val options = TranscodeOptions(spec = pictures, videoFilter = filter?.let { videoFilters { raw(it) } }, endMicros = 2_000_000)
                runBlocking { Transcoder.transcode(MediaInput.path(server.url, RtspTestServer.OPTIONS), MediaOutput.path(output), options) }
            }
            val made = MediaSource.open(output).use { checkNotNull(it.primaryVideo?.video) }
            assertEquals(shape, "${made.width}x${made.height} ${made.sampleAspectRatio}")
            assertEquals(20, TranscodeFixtures.decodedFrameTimes(output).size, "$filter")
        }
    }
}
