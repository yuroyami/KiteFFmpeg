package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * A frame has the size of its stream when the bitstream crops at the left and the top (#401). The
 * frames held some of the cropped columns, because a left crop was rounded down to keep the planes
 * aligned, and a transcode at the size of the stream was refused.
 */
internal class BitstreamCropContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** A 336x188 clip and its copy whose bitstream crops [left] columns and 8 rows, or null without an oracle. */
    private fun clips(left: Int): Pair<String, String>? {
        val full = path("mp4")
        val source = listOf("-f", "lavfi", "-i", "testsrc2=s=336x188:r=5:d=1", "-c:v", "libx264", "-pix_fmt", "yuv420p")
        if (!MediaOracle.generate(source, full)) return null
        val cropped = path("mp4")
        val crop = listOf("-i", full, "-c", "copy", "-bsf:v", "h264_metadata=crop_left=$left:crop_top=8")
        return if (MediaOracle.generate(crop, cropped)) full to cropped else null
    }

    private fun <T> decoded(path: String, read: (Frame) -> T): List<T> = runBlocking {
        MediaSource.open(path).use { source ->
            source.decodedFrames(checkNotNull(source.primaryVideo)).toList().map { frame -> frame.use(read) }
        }
    }

    @Test
    fun aFrameIsThePictureThatTheStreamDeclares() {
        for (left in listOf(2, 16, 32, 64)) {
            val (full, cropped) = clips(left) ?: return println("bitstream crop contract degraded: no ffmpeg with libx264")
            val declared = MediaSource.open(cropped).use { source -> checkNotNull(source.primaryVideo?.video).let { it.width to it.height } }
            assertEquals(336 - left to 180, declared, "the stream with a left crop of $left")
            val whole = decoded(full) { it.copyPlanesToByteArray() }
            val pictures = decoded(cropped) { it.info to it.copyPlanesToByteArray() }
            assertEquals(whole.size, pictures.size)
            pictures.forEachIndexed { index, (info, bytes) ->
                assertEquals(declared, info.width to info.height, "frame $index with a left crop of $left")
                assertEquals(0 to 0, info.cropLeft to info.cropTop)
                assertContentEquals(window(whole[index], left), bytes, "the samples of frame $index with a left crop of $left")
            }
        }
    }

    /** The samples of a packed 336x188 4:2:0 picture without [left] columns and 8 rows. */
    private fun window(picture: ByteArray, left: Int): ByteArray {
        val rows = mutableListOf<ByteArray>()
        fun plane(at: Int, width: Int, height: Int, x: Int, y: Int) {
            for (row in y until height) rows += picture.copyOfRange(at + row * width + x, at + (row + 1) * width)
        }
        plane(0, 336, 188, left, 8)
        plane(336 * 188, 168, 94, left / 2, 4)
        plane(336 * 188 * 5 / 4, 168, 94, left / 2, 4)
        return ByteArray(rows.sumOf { it.size }).also { out ->
            rows.fold(0) { at, row -> row.copyInto(out, at); at + row.size }
        }
    }

    @Test
    fun aTranscodeAtTheSizeOfTheStreamWorks() {
        val (_, cropped) = clips(16) ?: return println("bitstream crop contract degraded: no ffmpeg with libx264")
        val output = path("mkv")
        val spec = VideoEncoderSpec(CodecId.Mpeg4, width = 320, height = 180, frameRate = Rational(5, 1), bitrateBps = 1_000_000L)
        runBlocking { Transcoder.transcode(input = cropped, output = output, spec = spec) }
        assertEquals(List(5) { 320 to 180 }, decoded(output) { it.info.width to it.info.height })
    }
}
