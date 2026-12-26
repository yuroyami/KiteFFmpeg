package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DnxhrTuning
import io.github.yuroyami.kiteffmpeg.dsl.ProResTuning
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** AIFF, CAF, AVI, MXF, Wave64 and AU files (#565). */
class SoundFileFormatsContractTest : ContractFiles() {

    /** What the table in the guide says that each container holds: the ending, the pictures and the sounds. */
    private val held = listOf(
        Triple("aiff", emptyList(), listOf("pcm_s16be", "pcm_s24be", "pcm_s16le")),
        Triple("caf", emptyList(), listOf("pcm_s16le", "pcm_s24le", "pcm_f32le", "pcm_s16be", "pcm_s24be", "alac", "flac", "mp3", "ac3")),
        Triple("w64", emptyList(), listOf("pcm_s16le", "pcm_s24le", "pcm_f32le", "mp3", "ac3", "eac3", "flac")),
        Triple("au", emptyList(), listOf("pcm_s16be", "pcm_s24be")),
        Triple("avi", listOf("mpeg4", "mjpeg", "ffv1", "png"), listOf("pcm_s16le", "pcm_s24le", "pcm_f32le", "mp3", "ac3", "eac3", "aac")),
        Triple("mxf", listOf("prores", "dnxhd", "ffv1"), listOf("pcm_s16le", "pcm_s24le")),
    )

    private fun film(): String = contractOutput("mkv").also {
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25:duration=1", "-f", "lavfi", "-i", "sine=frequency=700:duration=1:sample_rate=48000",
                "-c:v", "ffv1", "-c:a", "pcm_s24le", "-ac", "2", "-shortest",
            ),
            it,
        )
    }

    private fun probe(path: String): List<String> =
        runMediaOracle("ffprobe", listOf("-v", "error", "-show_entries", "stream=codec_name", "-of", "csv=p=0", path)).lines().map { it.trim() }.filter { it.isNotEmpty() }

    private fun samples(path: String): String = runMediaOracle("ffmpeg", listOf("-v", "error", "-i", path, "-map", "0:a", "-c:a", "pcm_s16le", "-f", "md5", "-"))

    @Test
    fun eachContainerHoldsWhatTheGuideSays() {
        val film = film()
        for ((ending, pictures, sounds) in held) {
            for (sound in sounds) {
                val output = contractOutput(ending)
                val picture = pictures.firstOrNull()?.let { spec(it) }
                assertEquals(true.takeIf { ending != "mxf" }, FFmpeg.canStore(CodecId(sound), ending).takeIf { ending != "mxf" }, "$sound in $ending")
                runBlocking { Transcoder.transcode(film, output, picture, audioSpec = AudioEncoderSpec(CodecId(sound))) }
                assertEquals(listOfNotNull(pictures.firstOrNull(), sound), probe(output), "$sound in $ending")
                runBlocking {
                    MediaSource.open(output).use { source ->
                        val length = source.decodedFrames(source.primaryAudio!!).toList().sumOf { frame -> frame.use { it.info.sampleCount } }
                        // FFmpeg's CAF reader cuts the padding of the last ALAC block, which is not there, up to 4096 samples.
                        val shortest = if (ending == "caf" && sound == "alac") 43_904 else 47_000
                        assertTrue(length in shortest..50_500, "$sound in $ending has $length samples")
                    }
                }
            }
            for (picture in pictures) {
                val output = contractOutput(ending)
                runBlocking { Transcoder.transcode(film, output, spec(picture)) }
                assertEquals(listOf(picture), probe(output), ending)
                assertEquals(25, MediaOracle.videoFrameCount(output), "$picture in $ending")
            }
        }
    }

    private fun spec(picture: String): VideoEncoderSpec {
        val spec = VideoEncoderSpec(CodecId(picture))
        return when (picture) {
            "prores" -> ProResTuning().applyTo(spec)
            "dnxhd" -> DnxhrTuning().applyTo(spec)
            "png" -> spec.copy(pixelFormat = PixelFormat.Rgb24)
            "mjpeg" -> spec.copy(pixelFormat = PixelFormat("yuvj420p"))
            else -> spec
        }
    }

    /** The bytes of a sample turn around on the way, and its value stays. */
    @Test
    fun soundWithoutLossStaysTheSame() {
        val film = film()
        for ((ending, codec) in listOf("aiff" to CodecId.PcmS24Be, "au" to CodecId.PcmS24Be, "caf" to CodecId.PcmS24, "w64" to CodecId.PcmS24, "avi" to CodecId.PcmS24)) {
            val output = contractOutput(ending)
            runBlocking { Transcoder.transcode(film, output, audioSpec = AudioEncoderSpec(codec)) }
            assertEquals(samples(film), samples(output), ending)
        }
    }

    /** The copy of a file for one container into another one, by the ending of its name alone. */
    @Test
    fun aRemuxTakesTheContainerFromTheEnding() {
        val film = film()
        for ((from, to) in listOf("aiff" to "caf", "w64" to "wav", "avi" to "mkv", "mxf" to "mov", "caf" to "aiff")) {
            val first = contractOutput(from)
            val second = contractOutput(to)
            val sound = if (from == "aiff" || from == "caf") CodecId.PcmS16Be else CodecId.PcmS16
            val picture = VideoEncoderSpec(CodecId.Ffv1).takeIf { from == "avi" || from == "mxf" }
            runBlocking {
                Transcoder.transcode(film, first, picture, audioSpec = AudioEncoderSpec(sound))
                Remuxer.remux(first, second)
            }
            assertEquals(probe(first), probe(second), "$from to $to")
            assertEquals(samples(first), samples(second), "$from to $to")
        }
    }

    @Test
    fun aFormatThatTheContainerCannotHoldIsRefusedByName() {
        for ((ending, sound) in listOf("aiff" to "opus", "au" to "aac", "mxf" to "pcm_s16le", "caf" to "opus", "w64" to "alac", "avi" to "alac")) {
            val failure = assertFailsWith<FFmpegException>("$sound in $ending") {
                runBlocking { Transcoder.transcode(film(), contractOutput(ending), audioSpec = AudioEncoderSpec(CodecId(sound))) }
            }
            assertIs<FFmpegError.MuxerNotFound>(failure.error, "$sound in $ending: ${failure.error}")
        }
    }

    @Test
    fun anMxfSaysWhichRateItsSoundNeeds() {
        val failure = assertFailsWith<FFmpegException> {
            runBlocking { Transcoder.transcode(film(), contractOutput("mxf"), spec("ffv1"), audioSpec = AudioEncoderSpec(CodecId.PcmS16, sampleRate = 44_100)) }
        }
        assertIs<FFmpegError.InvalidArgument>(failure.error, failure.error.toString())
        assertTrue("48khz" in failure.error.message, failure.error.message)
    }

    /** FFmpeg writes these without a name, and a reader takes them for pictures that nothing compressed. */
    @Test
    fun anAviIsNotWrittenWithPicturesThatItHasNoNameFor() {
        for ((picture, format) in listOf("gif" to "rgb8", "apng" to "rgba", "prores" to "yuv422p10le")) {
            val failure = assertFailsWith<FFmpegException>(picture) {
                runBlocking { Transcoder.transcode(film(), contractOutput("avi"), VideoEncoderSpec(CodecId(picture), pixelFormat = PixelFormat(format))) }
            }
            assertIs<FFmpegError.MuxerNotFound>(failure.error, "$picture: ${failure.error}")
        }
    }
}
