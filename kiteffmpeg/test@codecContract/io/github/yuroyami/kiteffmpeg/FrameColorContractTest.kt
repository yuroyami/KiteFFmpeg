package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.flowOf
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

    private fun clip(row: Row): String {
        val out = contractOutputPath("mkv").also(paths::add)
        val filter = "scale=out_color_matrix=${row.matrix}:out_range=${row.range},format=yuv420p,setsar=4/3"
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "color=${row.colour}:s=${row.size}:r=1:d=1", "-vf", filter,
                "-c:v", "libx264", "-preset", "ultrafast", "-qp", "4", "-colorspace", row.tags, "-color_range", row.range,
            ),
            out,
        )
        return out
    }

    @Test
    fun aCopyWithItsColourIsTheSamePicture() {
        for (row in rows) {
            val path = clip(row)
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

    /** H.273 can add a number that nothing here names, and a frame keeps it (#527). */
    @Test
    fun aNumberWithoutANameIsKept() {
        val color = ColorInfo(
            ColorMatrix(200), ColorPrimaries(201), ColorTransfer(202),
            matrixSpecified = true, primariesSpecified = true, transferSpecified = true,
        )
        fun numbers(color: ColorInfo) = listOf(color.matrix.avValue, color.primaries.avValue, color.transfer.avValue)
        Frame.ofVideo(ByteArray(64 * 48 * 3 / 2) { 90 }, 64, 48, PixelFormat.Yuv420p, color).use { frame ->
            assertEquals(listOf(200, 201, 202), numbers(frame.info.color))
        }
        assertFailsWith<FFmpegException> {
            Frame.ofVideo(ByteArray(64 * 48 * 3 / 2), 64, 48, PixelFormat.Yuv420p, color.copy(matrix = ColorMatrix(-7)))
        }
        // FFmpeg's Matroska writer leaves out a number without a name, so the test puts them into the file itself.
        val named = ColorInfo(
            ColorMatrix.Bt2020Ncl, ColorPrimaries.Bt2020, ColorTransfer.SmpteSt2084,
            matrixSpecified = true, primariesSpecified = true, transferSpecified = true,
        )
        val written = contractOutputPath("mkv").also(paths::add)
        MediaSink.open(written).use { sink ->
            val encoder = sink.addVideoEncoder(
                VideoEncoderSpec(CodecId.Mpeg4, 64, 48, frameRate = Rational(5, 1), bitrateBps = 1_000_000L, color = named),
            )
            runBlocking {
                encoder.drive(flowOf(Frame.ofVideo(ByteArray(64 * 48 * 3 / 2) { 90 }, 64, 48, PixelFormat.Yuv420p, named)))
            }
        }
        val bytes = readContractBytes(written)
        fun put(element: Int, from: Int, to: Int) {
            val at = (0..bytes.size - 4).single {
                bytes[it] == 0x55.toByte() && bytes[it + 1] == element.toByte() && bytes[it + 2] == 0x81.toByte() && bytes[it + 3] == from.toByte()
            }
            bytes[at + 3] = to.toByte()
        }
        put(0xB1, 9, 200)
        put(0xBB, 9, 201)
        put(0xBA, 16, 202)
        val path = materializeContractMedia(bytes, sha256Hex(bytes)).also(paths::add)
        MediaSource.open(path).use { source ->
            assertEquals(listOf(200, 201, 202), numbers(checkNotNull(source.primaryVideo?.video).color))
            runBlocking { source.extractFrame(0L) }.use { assertEquals(listOf(200, 201, 202), numbers(it.info.color)) }
        }
        // The numbers go on into an encoder and a muxer without a refusal.
        val copy = contractOutputPath("mp4").also(paths::add)
        val again = contractOutputPath("mp4").also(paths::add)
        runBlocking {
            Remuxer.remux(path, copy)
            Transcoder.transcode(path, again, spec = VideoEncoderSpec(CodecId.Mpeg4))
        }
        for (file in listOf(copy, again)) {
            // MP4 stores primaries, transfer and matrix in this order, with two bytes each.
            val nclx = "colrnclx".encodeToByteArray() + byteArrayOf(0, 201.toByte(), 0, 202.toByte(), 0, 200.toByte())
            val out = readContractBytes(file)
            assertTrue((0..out.size - nclx.size).any { at -> nclx.indices.all { out[at + it] == nclx[it] } }, file)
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
