package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * A frame built from bytes is read in the colour that its caller states (#491). Without one, a copy of
 * a decoded frame gave another picture as soon as the guess for its size was wrong.
 */
internal class FrameColorContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** One colour of the issue: the size, the matrix and the range the file declares, and the source colour. */
    private class Row(val size: String, val matrix: String, val range: String, val colour: String, val tags: String)

    private val rows = listOf(
        Row("640x360", "bt709", "tv", "0x00FF00", "bt709"),
        Row("1280x720", "bt709", "pc", "0x181818", "bt709"),
        Row("1280x720", "bt709", "pc", "0xEBEBEB", "bt709"),
        Row("1280x720", "bt601", "tv", "0xFF0000", "smpte170m"),
        Row("3840x2160", "bt2020", "tv", "0xFF0000", "bt2020nc"),
    )

    private fun clip(row: Row): String? {
        val out = contractOutputPath("mkv").also(paths::add)
        val filter = "scale=out_color_matrix=${row.matrix}:out_range=${row.range},format=yuv420p,setsar=4/3"
        val made = MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "color=${row.colour}:s=${row.size}:r=1:d=1", "-vf", filter,
                "-c:v", "libx264", "-preset", "ultrafast", "-qp", "4", "-colorspace", row.tags, "-color_range", row.range,
            ),
            out,
        )
        return out.takeIf { made }
    }

    @Test
    fun aCopyWithItsColourIsTheSamePicture() {
        for (row in rows) {
            val path = clip(row) ?: return println("frame colour contract degraded: no ffmpeg with libx264")
            val name = "${row.size} ${row.matrix} ${row.range} ${row.colour}"
            MediaSource.open(path).use { source ->
                runBlocking { source.extractFrame(0L) }.use { decoded ->
                    val info = decoded.info
                    assertTrue(info.color.matrixSpecified && info.color.rangeSpecified, "$name declares ${info.color}")
                    val copy = Frame.ofVideo(
                        decoded.copyPlanesToByteArray(), info.width, info.height, info.pixelFormat, info.color, info.sampleAspectRatio, ptsMicros = 40L,
                    )
                    copy.use {
                        assertEquals(info.color, it.info.color, name)
                        assertEquals(Rational(4, 3), it.info.sampleAspectRatio, name)
                        assertEquals(40L, it.info.pts, name)
                        assertContentEquals(decoded.encodeImage(CodecId.Png), it.encodeImage(CodecId.Png), "the PNG of $name")
                    }
                }
            }
        }
    }

    @Test
    fun aGuessIsNotWrittenIntoTheFrame() {
        val guessed = ColorInfo(ColorMatrix.Bt2020Ncl, ColorPrimaries.Bt2020, ColorTransfer.SmpteSt2084, fullRange = true)
        Frame.ofVideo(ByteArray(64 * 48 * 3 / 2) { 90 }, 64, 48, PixelFormat.Yuv420p, guessed).use { frame ->
            assertEquals(ColorInfo.guessFor(64, 48), frame.info.color)
            assertEquals(false, frame.info.hasPts)
        }
    }

    /** A flat 4:2:0 picture of 10-bit samples. */
    private fun tenBit(y: Int, u: Int, v: Int, color: ColorInfo): Frame {
        val samples = List(64 * 48) { y } + List(32 * 24) { u } + List(32 * 24) { v }
        val bytes = ByteArray(samples.size * 2) { (samples[it / 2] ushr (it % 2 * 8)).toByte() }
        return Frame.ofVideo(bytes, 64, 48, PixelFormat.Yuv420p10le, color)
    }

    @Test
    fun theJpegOfAnHdrPictureIsToneMapped() {
        // 203 nits in PQ, the white of a page. Its samples as they are would be a mid grey of about 148.
        val pq = ColorInfo(
            ColorMatrix.Bt2020Ncl, ColorPrimaries.Bt2020, ColorTransfer.SmpteSt2084,
            rangeSpecified = true, matrixSpecified = true, primariesSpecified = true, transferSpecified = true,
        )
        val jpeg = tenBit(573, 512, 512, pq).use { frame ->
            assertEquals(pq, frame.info.color)
            frame.encodeImage(CodecId.Mjpeg)
        }
        val path = materializeContractMedia(jpeg, sha256Hex(jpeg)).also(paths::add)
        val luma = MediaSource.open(path).use { source ->
            runBlocking { source.extractFrame(0L) }.use { it.copyPlanesToByteArray()[64 * 24 + 32].toInt() and 0xFF }
        }
        assertTrue(abs(luma - 229) <= 3, "PQ white is $luma in the JPEG")
    }

    @Test
    fun aMatrixThatNothingConvertsIsNamed() {
        val ictcp = ColorInfo(matrix = ColorMatrix.ICtCp, matrixSpecified = true)
        tenBit(500, 400, 600, ictcp).use { frame ->
            val failure = assertFailsWith<FFmpegException> { frame.encodeImage(CodecId.Png) }
            assertTrue(failure.error is FFmpegError.Unsupported, "the error is ${failure.error}")
            assertTrue("ictcp" in failure.message.orEmpty().lowercase(), "the message is ${failure.message}")
        }
    }
}
