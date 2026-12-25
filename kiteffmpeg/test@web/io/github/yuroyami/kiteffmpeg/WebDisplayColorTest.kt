@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_convert_pixfmt
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_copy_to_buffer
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_free
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_pix_fmt_from_name
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.js.JsAny
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [WebRgbaConverter] against the linked codec module: an SDR clip draws within 3 of the plain
 * conversion, a YCgCo clip with the YCgCo matrix, and a PQ clip tone mapped. The canvas takes
 * swscale's fast conversion and the plain one is exact, so the two differ by up to 3, and by more
 * where chroma changes between two pixels of a pair (#164). The YCgCo and PQ clips are 16x16 H.264
 * made with ffmpeg, a flat colour and testsrc2, with the colour tags written into the bitstream by
 * h264_metadata.
 */
class WebDisplayColorTest {

    @BeforeTest fun start() = forgetCodecModule()

    @AfterTest fun finish() = forgetCodecModule()

    private class BytesSource(private val bytes: ByteArray) : MediaByteSource {
        private var position = 0
        override val size: Long get() = bytes.size.toLong()
        override val seekable: Boolean = true

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return -1
            val count = minOf(length, bytes.size - position)
            bytes.copyInto(into, offset, position, position + count)
            position += count
            return count
        }

        override fun seek(position: Long) {
            this.position = position.toInt()
        }

        override fun close(): Unit = Unit
    }

    private suspend fun withFirstFrame(clip: ByteArray, block: (Frame) -> Unit) {
        MediaSource.open(BytesSource(clip), emptyMap()).use { source ->
            val frames = source.decodedFrames(source.streams.single()).toList()
            try {
                block(frames.first())
            } finally {
                frames.forEach(Frame::close)
            }
        }
    }

    /** What the canvas receives: the converter's bytes, read back out of the JS array. */
    private fun drawn(frame: Frame): IntArray {
        val size = frame.info.width * frame.info.height * 4
        val canvas = newCanvasBytes(size)
        WebRgbaConverter().use { assertTrue(it.copyInto(frame, canvas), "copyInto refused the frame") }
        return IntArray(size) { byteAt(canvas, it) }
    }

    /** The plain conversion to rgba, which changes the encoding and nothing else, exactly. */
    private fun plain(frame: Frame): IntArray {
        val module = requireModule()
        val size = frame.info.width * frame.info.height * 4
        val rgba = withCString("rgba") { ffkmp_pix_fmt_from_name(module, it) }
        val converted = ffkmp_frame_convert_pixfmt(module, frame.pointer, rgba)
        assertTrue(converted != 0, "the plain conversion failed")
        val buffer = wasmAlloc(module, size)
        try {
            assertEquals(size, ffkmp_frame_copy_to_buffer(module, converted, buffer, size))
            return readBytes(module, buffer, size).map { it.toInt() and 0xFF }.toIntArray()
        } finally {
            wasmFree(module, buffer)
            ffkmp_frame_free(module, converted)
        }
    }

    /** Measured 2 at most on this clip with swscale's plain C code, which is what the web runs. */
    @Test
    fun anSdrClipDrawsWithinThreeOfThePlainConversion() = runTest {
        if (!useLinkedCodecModule()) return@runTest
        withFirstFrame(RealCodecModuleTest.CLIP) { frame ->
            val canvas = drawn(frame)
            val exact = plain(frame)
            val worst = canvas.indices.maxOf { abs(canvas[it] - exact[it]) }
            assertTrue(worst <= 3, "the canvas is $worst off the plain conversion")
        }
    }

    @Test
    fun aYCgCoClipDrawsWithTheYCgCoMatrix() = runTest {
        if (!useLinkedCodecModule()) return@runTest
        withFirstFrame(DisplayColorMedia.YCGCO_CLIP) { frame ->
            assertEquals(ColorMatrix.YCgCo, frame.info.color.matrix)
            assertTrue(frame.info.color.fullRange)
            val planes = frame.copyPlanesToByteArray().map { it.toInt() and 0xFF }
            // A flat colour, so every pixel reads the same luma and chroma pair.
            val y = planes[0]
            val cg = planes[16 * 16] - 128
            val co = planes[16 * 16 + 8 * 8] - 128
            val expected = listOf(y - cg + co, y + cg, y - cg - co).map { it.coerceIn(0, 255) }
            val canvas = drawn(frame)
            for (pixel in 0 until 16 * 16) {
                val actual = (0..2).map { canvas[pixel * 4 + it] }
                assertTrue(
                    actual.zip(expected).all { (a, e) -> abs(a - e) <= 1 },
                    "pixel $pixel is $actual, the YCgCo matrix gives $expected from Y $y, Cg $cg, Co $co",
                )
                assertEquals(255, canvas[pixel * 4 + 3])
            }
        }
    }

    /**
     * The tone map runs on the bytes the canvas would get without it, which are what the same
     * pictures tagged SDR draw as. testsrc2's chroma changes inside pairs of pixels, where the plain
     * conversion lands far from the canvas's, so it cannot stand in for them.
     */
    @Test
    fun aPqClipIsToneMappedOnTheCanvas() = runTest {
        if (!useLinkedCodecModule()) return@runTest
        var before = IntArray(0)
        withFirstFrame(DisplayColorMedia.PQ_CLIP_AS_SDR) { frame ->
            assertEquals(ColorTransfer.Bt709, frame.info.color.transfer)
            before = drawn(frame)
        }
        withFirstFrame(DisplayColorMedia.PQ_CLIP) { frame ->
            assertEquals(ColorTransfer.SmpteSt2084, frame.info.color.transfer)
            val canvas = drawn(frame)
            var changed = 0
            for (pixel in 0 until 16 * 16) {
                val at = pixel * 4
                val expected = ToneLaw.pqBt2020(before[at], before[at + 1], before[at + 2])
                val actual = intArrayOf(canvas[at], canvas[at + 1], canvas[at + 2])
                assertTrue(
                    (0..2).all { abs(actual[it] - expected[it]) <= 1 },
                    "pixel $pixel: PQ (${before[at]}, ${before[at + 1]}, ${before[at + 2]}) drew as " +
                        "${actual.toList()}, the tone map gives ${expected.toList()}",
                )
                if (!actual.contentEquals(intArrayOf(before[at], before[at + 1], before[at + 2]))) changed++
            }
            assertTrue(changed > 16 * 16 / 2, "only $changed of 256 pixels changed, so the tone map did not run")
        }
    }
}

private fun newCanvasBytes(length: Int): JsAny = js("((n) => new Uint8ClampedArray(n))(length)")

private fun byteAt(array: JsAny, index: Int): Int = js("((a, i) => a[i])(array, index)")
