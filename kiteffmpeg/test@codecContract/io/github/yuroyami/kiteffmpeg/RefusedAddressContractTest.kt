package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/** Our own refusals name an input by its address, which can hold a login and a signature. */
class RefusedAddressContractTest {

    private fun film() = MediaInput.bytes(url = "https://user:hunter2@media.example/film.mp4?X-Amz-Signature=s3cret") {
        SyncBytes(DecodeContractMedia.bytes)
    }

    @Test
    fun noRefusalShowsTheLoginOrTheQueryOfItsInput() = runTest {
        val path = contractOutputPath("mkv")
        val output = MediaOutput.path(path)
        val spec = VideoEncoderSpec(codec = CodecId("mpeg4"))
        try {
            for (call in listOf<suspend () -> Unit>(
                { Remuxer.remux(RemuxInput(film(), streamIndices = listOf(9)), output, RemuxOptions()) },
                { Remuxer.remux(RemuxInput(film(), startMicros = 99_000_000), output, RemuxOptions()) },
                { Transcoder.transcode(film(), output, TranscodeOptions(spec = spec, startMicros = 99_000_000)) },
                { Transcoder.transcode(film(), output, TranscodeOptions(spec = spec, streamIndices = listOf(9))) },
                { Transcoder.join(listOf(RemuxInput(film()), RemuxInput(film(), streamIndices = listOf(9))), output, JoinOptions(spec = spec)) },
            )) {
                val message = assertFailsWith<FFmpegException> { call() }.message.orEmpty()
                assertContains(message, "https://media.example/film.mp4")
                assertFalse("hunter2" in message || "s3cret" in message, message)
            }
        } finally {
            deleteContractPath(path)
        }
    }

    @Test
    fun noRefusalShowsTheLoginOrTheQueryOfItsOutput() = runTest {
        val address = "https://user:hunter2@media.example/a b/50%/film.zzz?X-Amz-Signature=s3.cret"
        for (call in listOf<suspend () -> Unit>(
            { Transcoder.transcodeToSize(film(), MediaOutput.path(address), 100_000L, TranscodeOptions(spec = VideoEncoderSpec(codec = CodecId("mpeg4")))) },
            { Remuxer.remux(film(), MediaOutput.path(address)) },
            { Remuxer.remux(film(), MediaOutput.stream(address, SegmentedStream(StreamFormat.Hls))) },
            { val _ = TagEditor.write(address, TagUpdate()) },
        )) {
            val message = assertFailsWith<FFmpegException> { call() }.message.orEmpty()
            assertFalse("hunter2" in message || "cret" in message, message)
        }
    }
}
