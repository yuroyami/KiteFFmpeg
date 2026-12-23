package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The colour numbers of a real bitstream, read from the stream and from its frames (#415). */
internal class DeclaredColorContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @Test
    fun aRareColourIsDeclaredAndSurvivesATranscode() {
        val plain = path("mkv")
        val source = listOf("-f", "lavfi", "-i", "testsrc=size=64x48:rate=5:duration=1", "-c:v", "libx264", "-pix_fmt", "yuv420p")
        if (!MediaOracle.generate(source, plain)) return println("declared colour contract degraded: no ffmpeg with libx264")
        val tagged = path("mkv")
        val tags = "h264_metadata=colour_primaries=22:transfer_characteristics=12:matrix_coefficients=12"
        if (!MediaOracle.generate(listOf("-i", plain, "-c", "copy", "-bsf:v", tags), tagged)) {
            return println("declared colour contract degraded: no h264_metadata")
        }
        val expected = listOf(ColorMatrix.ChromaDerivedNcl, ColorPrimaries.Ebu3213, ColorTransfer.Bt1361Ecg, true, true, true)
        fun fields(color: ColorInfo) =
            listOf(color.matrix, color.primaries, color.transfer, color.matrixSpecified, color.primariesSpecified, color.transferSpecified)

        fun check(file: String, what: String) = MediaSource.open(file).use { opened ->
            assertEquals(expected, fields(checkNotNull(opened.primaryVideo?.video).color), "the stream of $what")
            val frame = runBlocking { opened.extractFrame(0L) }.use { it.info.color }
            assertEquals(expected, fields(frame), "a frame of $what")
        }
        check(tagged, "the source")
        val output = path("mkv")
        val spec = VideoEncoderSpec(CodecId.Mpeg4, 64, 48, frameRate = Rational(5, 1), bitrateBps = 1_000_000L)
        runBlocking { Transcoder.transcode(input = tagged, output = output, spec = spec) }
        check(output, "the transcode")
    }
}
