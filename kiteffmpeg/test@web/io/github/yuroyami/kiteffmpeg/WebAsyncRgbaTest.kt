@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.js.JsAny
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [WebAsyncRgbaConverter] against the linked modules (#303): every frame that an asynchronous
 * runtime decodes paints to an `ImageData` the same pixels as the page's [WebRgbaConverter] paints
 * for the same frame decoded on the page's module. Once on `kite-jspi`, when the engine has
 * Promise Integration, and once on `kite-asyncify`.
 *
 * In Node, which has no `ImageData`, the destination is a `Uint8ClampedArray`, which is what an
 * `ImageData.data` is.
 */
class WebAsyncRgbaTest {

    @BeforeTest fun start() = forgetCodecModule()

    @AfterTest fun finish() = forgetCodecModule()

    private val clip get() = DecodeContractMedia.bytes

    private fun loaders(): List<Pair<String, suspend () -> AsyncMediaRuntime>> {
        val jspi = asyncModuleUrl("kite-jspi.mjs")
        val asyncify = asyncModuleUrl("kite-asyncify.mjs")
        if (jspi == null || asyncify == null) {
            check(!asyncModulesRequired()) {
                "KITEFFMPEG_WEB_MODULE_REQUIRED is true, and KITEFFMPEG_WEB_ASYNC_MODULES holds no kite-jspi.mjs " +
                    "and kite-asyncify.mjs. Run ./kotlin do linkKiteFFmpegAsyncWasmModules first."
            }
            skipped("no linked asynchronous modules")
            return emptyList()
        }
        val list = ArrayList<Pair<String, suspend () -> AsyncMediaRuntime>>()
        if (hasPromiseIntegration()) {
            list += "jspi" to { KiteFFmpegWeb.loadAsyncRuntime(WebAsyncCodecArtifacts(jspiUrl = jspi)) }
        } else {
            skipped("this engine has no WebAssembly.Suspending, so kite-jspi cannot run")
        }
        list += "asyncify" to { KiteFFmpegWeb.loadAsyncRuntime(WebAsyncCodecArtifacts(asyncifyUrl = asyncify)) }
        return list
    }

    private fun eachRuntime(body: suspend (name: String, runtime: AsyncMediaRuntime) -> Unit) = runTest {
        if (!useLinkedCodecModule()) return@runTest
        withContext(Dispatchers.Default) {
            for ((name, load) in loaders()) {
                val runtime = load()
                try {
                    withTimeout(30_000) { body(name, runtime) }
                } finally {
                    runtime.close()
                }
            }
        }
    }

    /** What the page's painter draws for each frame of the clip, decoded on the page's module. */
    private suspend fun pagePictures(): List<IntArray> {
        val source = MediaSource.open(SyncBytes(clip))
        try {
            val frames = source.decodedFrames(source.primaryVideo!!).toList()
            try {
                return WebRgbaConverter().use { converter ->
                    frames.map { frame ->
                        val picture = newPicture(frame.info.width, frame.info.height)
                        assertTrue(converter.copyInto(frame, picture), "the page's painter refused a frame")
                        readAll(picture)
                    }
                }
            } finally {
                frames.forEach(Frame::close)
            }
        } finally {
            source.close()
        }
    }

    @Test
    fun everyFramePaintsThePixelsOfThePagePainter() = eachRuntime { name, runtime ->
        val expected = pagePictures()
        assertEquals(15, expected.size, "frames of the clip")
        val painted = WebAsyncRgbaConverter(runtime).useAsync { converter ->
            runtime.open(AsyncBytes(clip, chunk = 512)).useAsync { source ->
                source.decodedFrames(source.info.primaryVideo!!).toList().map { frame ->
                    frame.useAsync {
                        val picture = newPicture(it.info.width, it.info.height)
                        assertTrue(converter.copyInto(it, picture), "$name: the converter refused a frame")
                        readAll(picture)
                    }
                }
            }
        }
        assertEquals(expected.size, painted.size, "$name: frames painted")
        for (index in expected.indices) {
            assertTrue(expected[index].any { it != 0 }, "frame $index of the page is blank")
            val first = expected[index].indices.firstOrNull { expected[index][it] != painted[index][it] }
            assertEquals(
                null, first,
                "$name: frame $index differs from the page's painter at byte $first " +
                    "(${first?.let { expected[index][it] }} on the page, ${first?.let { painted[index][it] }} here)",
            )
        }
    }

    /** The mean of each of the four channels, which a scale keeps to within a step or two. */
    private fun means(picture: IntArray): List<Double> =
        List(4) { channel -> (channel until picture.size step 4).sumOf { picture[it].toDouble() } * 4 / picture.size }

    @Test
    fun aPictureIsPaintedAtTheSizeOfTheCanvas() = eachRuntime { name, runtime ->
        val source = MediaSource.open(SyncBytes(clip))
        val (full, small) = try {
            source.decodedFrames(source.primaryVideo!!).first().use { frame ->
                WebRgbaConverter().use { converter ->
                    val full = newPicture(frame.info.width, frame.info.height)
                    val small = newPicture(32, 16)
                    assertTrue(converter.copyInto(frame, full), "the whole picture")
                    assertTrue(converter.copyInto(frame, small, 32, 16), "the small picture")
                    assertFailsWith<IllegalArgumentException>("a destination of another size") { converter.copyInto(frame, small, 16, 16) }
                    assertFailsWith<IllegalArgumentException> { converter.copyInto(frame, small, 0, 16) }
                    readAll(full) to readAll(small)
                }
            }
        } finally {
            source.close()
        }
        val (whole, scaled) = means(full) to means(small)
        for (channel in 0 until 4) {
            assertTrue(abs(whole[channel] - scaled[channel]) < 4.0, "the colours moved: $whole at full size, $scaled at 32x16")
        }
        runtime.open(AsyncBytes(clip)).useAsync { opened ->
            opened.decodedFrames(opened.info.primaryVideo!!).first().useAsync { frame ->
                WebAsyncRgbaConverter(runtime).useAsync { converter ->
                    val picture = newPicture(32, 16)
                    assertTrue(converter.copyInto(frame, picture, 32, 16), "$name: the small picture")
                    assertEquals(small.toList(), readAll(picture).toList(), "$name: the page's painter gave other pixels")
                    assertFailsWith<IllegalArgumentException>(name) { converter.copyInto(frame, picture, 32, -1) }
                }
            }
        }
    }

    @Test
    fun aWrongSizeAndAClosedConverterAreRefused() = eachRuntime { name, runtime ->
        val converter = WebAsyncRgbaConverter(runtime)
        runtime.open(AsyncBytes(clip)).useAsync { source ->
            source.decodedFrames(source.info.primaryVideo!!).first().useAsync { frame ->
                val width = frame.info.width
                val height = frame.info.height
                assertFailsWith<IllegalArgumentException>("$name: a short destination") {
                    converter.copyInto(frame, newBytes(width * height * 4 - 1))
                }
                assertTrue(converter.copyInto(frame, newBytes(width * height * 4)), "$name: the right size")
                converter.close()
                converter.close()
                assertFailsWith<IllegalStateException>("$name: a closed converter") {
                    converter.copyInto(frame, newBytes(width * height * 4))
                }
            }
        }
    }

    @Test
    fun aFrameOfAnotherRuntimeIsRefused() = eachRuntime { name, runtime ->
        val other = KiteFFmpegWeb.loadAsyncRuntime(WebAsyncCodecArtifacts(asyncifyUrl = asyncModuleUrl("kite-asyncify.mjs")!!))
        try {
            other.open(AsyncBytes(clip)).useAsync { source ->
                source.decodedFrames(source.info.primaryVideo!!).first().useAsync { frame ->
                    WebAsyncRgbaConverter(runtime).useAsync { converter ->
                        assertFailsWith<IllegalArgumentException>("$name: a frame of another runtime") {
                            converter.copyInto(frame, newBytes(frame.info.width * frame.info.height * 4))
                        }
                    }
                }
            }
        } finally {
            other.close()
        }
    }

    @Test
    fun aClosedFrameIsRefusedAndAConverterClosesAfterItsRuntime() = eachRuntime { name, runtime ->
        val converter = WebAsyncRgbaConverter(runtime)
        val source = runtime.open(AsyncBytes(clip))
        val frame = source.decodedFrames(source.info.primaryVideo!!).first()
        val size = frame.info.width * frame.info.height * 4
        assertTrue(converter.copyInto(frame, newBytes(size)), "$name: the first paint")
        frame.close()
        assertFailsWith<IllegalStateException>("$name: a closed frame") { converter.copyInto(frame, newBytes(size)) }
        source.close()
        runtime.close()
        // The runtime freed its module, and the converter's scratch memory with it.
        converter.close()
    }
}

/** An `ImageData`'s pixels in a browser, and a `Uint8ClampedArray` of the same size in Node. */
internal fun newPicture(width: Int, height: Int): JsAny =
    js("((w, h) => typeof ImageData === 'function' ? new ImageData(w, h).data : new Uint8ClampedArray(w * h * 4))(width, height)")

private fun newBytes(length: Int): JsAny = js("((n) => new Uint8ClampedArray(n))(length)")

private fun lengthOf(array: JsAny): Int = js("((a) => a.length)(array)")

private fun valueAt(array: JsAny, index: Int): Int = js("((a, i) => a[i])(array, index)")

/** Reads the bytes back one at a time. Slow, and fine for a 64x64 test picture. */
private fun readAll(array: JsAny): IntArray = IntArray(lengthOf(array)) { valueAt(array, it) }
