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
import kotlin.test.assertFalse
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

    /**
     * The film grain of a 10-bit HEVC picture takes 68 KB of the C stack, more than any other decode known, and a stack of 64 KB
     * let it write over the static data. The tables of the tone map or the masks of AV1 lie there, as the link orders them, so
     * this sees the damage in some links only. The tests of the link commands hold the size of the stack.
     */
    @Test
    fun aClipWithFilmGrainDecodesAndLeavesTheToneMapAlone() = runTest {
        for (file in listOf("kite.mjs", "kite-full.mjs")) {
            forgetCodecModule()
            if (!useLinkedCodecModule(file)) return@runTest
            val before = drawnHdr()
            var plain = ByteArray(0)
            var grained = ByteArray(0)
            withFirstFrame(FILM_GRAIN_CLIP.copyOf().also { it[GRAIN_MESSAGE_AT] = 0 }) { plain = it.copyPlanesToByteArray() }
            withFirstFrame(FILM_GRAIN_CLIP) { grained = it.copyPlanesToByteArray() }
            assertFalse(plain.contentEquals(grained), "$file made no film grain, so this test shows nothing")
            assertEquals(before, drawnHdr(), "$file draws the same pictures in another way now")
        }
    }

    /** A picture with 256 levels of luma in PQ and in HLG, each with 8 and with 10 bits, as the canvas gets it. */
    private fun drawnHdr(): List<List<Int>> = listOf(ColorTransfer.SmpteSt2084, ColorTransfer.AribStdB67).flatMap { transfer ->
        val color = ColorInfo(ColorMatrix.Bt2020Ncl, ColorPrimaries.Bt2020, transfer, fullRange = false)
        val eight = ByteArray(16 * 16 * 3 / 2) { if (it < 16 * 16) it.toByte() else 128.toByte() }
        val ten = ByteArray(16 * 16 * 3) { at ->
            val value = if (at / 2 < 16 * 16) at / 2 * 4 else 512
            (if (at % 2 == 0) value else value shr 8).toByte()
        }
        listOf(eight to PixelFormat.Yuv420p, ten to PixelFormat.Yuv420p10le).map { (bytes, format) ->
            Frame.ofVideo(bytes, 16, 16, format, color, ptsMicros = 0L).use { drawn(it).toList() }
        }
    }

    private companion object {
        /** Where the film grain message begins with its country code. Without that byte, nobody reads the message. */
        const val GRAIN_MESSAGE_AT = 661

        /** One 32x32 picture of testsrc2 from x265 in Matroska, with a film grain message (AFGS1) that was put in by hand. */
        val FILM_GRAIN_CLIP: ByteArray by lazy {
            (
            "1a45dfa3a34286810142f7810142f2810442f381084282886d6174726f736b61428781044285810218538067010000000000046b114d9b74c0bf8414" +
            "81b04b4dbb8b53ab841549a96653ac81a14dbb8b53ab841654ae6b53ac81cc4dbb8c53ab841254c36753ac8201b04dbb8c53ab841c53bb6b53ac8204" +
            "4fec01000000000000530000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000001549a966a6bf84474b26f42ad7b1830f42404d80844c6176665741" +
            "844c61766644898840440000000000001654ae6b40debf84622943ccae01000000000000cfd7810173c58800000000000000019c810022b59c83756e" +
            "648881008690565f4d504547482f49534f2f4845564383810123e3838402625a00e095b08120ba812055b08c55b9810155b7810155b8810255ee8100" +
            "ec0100000000000002000063a2ee0102200000009000000000001ef000fcfdfafa00000f03200001001840010c01ffff022000000300900000030000" +
            "03001e959809210001002942010102200000030090000003000003001ea042084d96566b932bc05a02000003000200000300321022000100074401c1" +
            "73d089001254c367bbbf845d7b672c7373b263c08b63c588000000000000000167c8a145a3884455524154494f4e44879330303a30303a30302e3034" +
            "30303030303030001f43b6754259bf84564d525fe78100a3424d810000800000001840010c01ffff02200000030090000003000003001e9598090000" +
            "002942010102200000030090000003000003001ea042084d96566b932bc05a020000030002000003003210000000064401c173d089000000644e0104" +
            "5fb5589001802d0891a4008008185f00ffffff9efef9070ef4f10f00fefd0f0f08f8fef91108f0f4faf302f1c043c242c2433e41bdbcbe43bf4042c0" +
            "c2c44241c2bfc13c406fb04f6fd0102f6f50f0ef506f50af8f1030b0af6f2f3090500900800000018a2801af780abff67c1d0d7daf64792d4ae8c838" +
            "7f58df10e0aae90c53a39fbc727e3d2b923f940d79f63026ae78695d4e144324f27b7cd609a07e754f4268bee4423a89c098bd19ef6fe338ad16ff17" +
            "d1283ffcfaa85ffc21a282ec86376a9c83eddbcb1150db1bc8b21e1a6c039cbe9fbbbde59fa1e00060f56fae21a2a22870ec05b25f81545d09cb45ab" +
            "9942bdebb23ba465ab28a7c7d270a7426a26973cf1541ed37762c84f99b8c6f0507fa643a16b61608b7cef8540645806469cca443591e5b6cd943b74" +
            "b49410f4d5c205e83cbaffc1d3c28841d51d011baa4ed44ca4d2093527d309a9852ba58733efda694cebdddd85bae49f9b0834ee72069014ba5186e9" +
            "0f926349a2bc827901077dd74d17d0c90e06b8726298c3e8b786decda4734a47dbb4c0fdf10673d28c11afa8fca48eab250f7a79b2deff3fdfd20973" +
            "811943febb56d6434295437b74ce9d087199a4ddc2d2430977ea7b48419ca78b380119e57ca37da1e4cff1c4257b7ac8f57c55770a509448cd0f5fc0" +
            "5d5c89cb081e185c62ac3cbed13dc01c53bb6b97bf8454bdf6bebb8fb38100b78af78101f18201f0f08109"
            ).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        }
    }
}

private fun newCanvasBytes(length: Int): JsAny = js("((n) => new Uint8ClampedArray(n))(length)")

private fun byteAt(array: JsAny, index: Int): Int = js("((a, i) => a[i])(array, index)")
