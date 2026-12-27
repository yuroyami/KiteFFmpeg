package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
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

    /**
     * FFmpeg starts the sound and the pictures at zero, so a sound that began before the pictures is late until the camera reports, in
     * the third second, when each of them began.
     */
    @Test
    fun theSoundIsWithThePicturesFromTheReportOn() {
        for ((extension, options) in listOf(
            "mp4" to TranscodeOptions(spec = pictures, audioSpec = AudioEncoderSpec(CodecId.Aac)),
            "mp4" to TranscodeOptions(videoCopy = true, audioSpec = AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000)),
            "mkv" to TranscodeOptions(spec = pictures, audioSpec = AudioEncoderSpec(CodecId.PcmS16)),
        )) {
            val output = path(extension)
            if (!withCamera(soundAheadMillis = 420) { Transcoder.transcode(it, MediaOutput.path(output), options) }) return
            val beats = beats(output).filter { it > 2.7 }
            assertEquals(7, beats.size, "$options: $beats")
            beats.forEachIndexed { index, at -> assertEquals(index + 3.0, at, 0.05, "$options: $beats") }
        }
    }

    /** Nobody hears that a sound is 60 ms late, but a hole in it. Without pictures it is late beside nothing. */
    @Test
    fun aSoundThatNobodyHearsLateIsWhole() {
        val sound = AudioEncoderSpec(CodecId.PcmS16)
        for ((ahead, options) in listOf(60 to TranscodeOptions(spec = pictures, audioSpec = sound), 420 to TranscodeOptions(audioSpec = sound))) {
            val output = path("mkv")
            if (!withCamera(ahead) { Transcoder.transcode(it, MediaOutput.path(output), options) }) return
            assertEquals((10_000L + ahead) * 8, TranscodeFixtures.decodedSampleCount(output), "$ahead ms")
        }
    }

    /** When the beats in the sound of [path] begin, in seconds. */
    private fun beats(path: String): List<Double> = MediaSource.open(path).use { source ->
        val beats = mutableListOf<Double>()
        runBlocking {
            source.decodedFrames(checkNotNull(source.primaryAudio)).collect { frame ->
                frame.use {
                    val samples = FloatArray(it.info.sampleCount * it.info.channelCount)
                    it.copySamplesInto(samples)
                    val loud = samples.indexOfFirst { value -> abs(value) > 0.4f }
                    val at = checkNotNull(it.ptsMicros) / 1e6 + loud.toDouble() / it.info.channelCount / it.info.sampleRate
                    if (loud >= 0 && at - (beats.lastOrNull() ?: -1.0) > 0.5) beats += at
                }
            }
        }
        beats
    }
}
