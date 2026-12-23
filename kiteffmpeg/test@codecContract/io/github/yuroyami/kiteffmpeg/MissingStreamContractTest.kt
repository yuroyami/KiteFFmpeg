package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Input that lacks what a call needs is a fact about the file, so an app can tell it from a fault of
 * the library (#464). [DecodeContract] has the cases that the web can run too.
 */
class MissingStreamContractTest {
    private val sound = materializeContractMedia(ContractMedia.bytes, ContractMedia.sha256).let { media ->
        val wav = contractOutputPath("wav")
        runBlocking { Transcoder.transcode(media, wav, spec = null, audioSpec = AudioEncoderSpec(CodecId("pcm_s16le"))) }
        deleteContractPath(media)
        wav
    }
    private val output = contractOutputPath("mp4")

    @AfterTest
    fun cleanup() {
        deleteContractPath(sound)
        deleteContractPath(output)
    }

    private inline fun <reified E : FFmpegError> refusal(crossinline call: suspend () -> Unit) {
        val failure = assertFailsWith<FFmpegException> { runBlocking { call() } }
        assertIs<E>(failure.error, failure.toString())
    }

    @Test
    fun aTranscodeOfSoundToVideoFindsNoStream() {
        val spec = VideoEncoderSpec(CodecId.Mpeg4, 320, 240, frameRate = Rational.Fps25)
        refusal<FFmpegError.StreamNotFound> { Transcoder.transcode(sound, output, spec = spec) }
        refusal<FFmpegError.StreamNotFound> { Transcoder.transcode(sound, output, spec = null, subtitleCopy = true) }
    }

    @Test
    fun aRemuxOfAnIndexThatNoStreamHasFindsNoStream() {
        refusal<FFmpegError.StreamNotFound> { Remuxer.remux(sound, output, streamIndices = listOf(7)) }
        refusal<FFmpegError.StreamNotFound> { Remuxer.remux(sound, output, streamIndices = emptyList()) }
    }

    @Test
    fun aFrameThatHoldsSoundIsNoPictureToEncode() {
        MediaSource.open(sound).use { source ->
            val frame = runBlocking { source.decodedFrames(assertNotNull(source.primaryAudio)).first() }
            frame.use { refusal<FFmpegError.InvalidArgument> { it.encodeImage() } }
        }
    }
}
