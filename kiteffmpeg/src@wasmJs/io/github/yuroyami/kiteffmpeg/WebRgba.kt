@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_convert_display_size
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_copy_to_buffer
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_free
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_height
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_width
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_image_get_buffer_size
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_pix_fmt_from_name
import kotlin.js.JsAny

/**
 * Converts video frames to RGBA without the pixels ever entering Kotlin memory.
 *
 * ### Why this exists at all, when `copyPlanesToByteArray` is right there
 *
 * Because that one is twenty times slower on the web, and the difference is not the conversion, it
 * is the crossing. Kotlin/Wasm has no bulk typed-array bridge, so a `ByteArray` of pixels is filled
 * one byte at a time through a JS call each: the web probe measured that path at 160 to 240 ms per
 * 1080p frame against a 33.3 ms budget, which is not playback. Doing the same work with the
 * conversion in C and the result handed straight to a JS array measured 8.5 to 9.7 ms.
 *
 * That was an SDR frame. An HDR one costs more, because each pixel is tone mapped. In one run of the
 * module alone, a 1080p PQ frame in 10-bit 4:2:0, the format of most HDR video, took 25 to 29 ms of CPU
 * time where an SDR frame took 4 ms, and other HDR formats take longer (#343). At 24 frames per second
 * there are 41.7 ms for a frame, which the decoder shares. When the canvas is smaller than the video,
 * use the [copyInto] that takes a size, so that only the pixels of the canvas are converted.
 *
 * So this class never returns pixels. It fills a JS array the CALLER owns, which in practice is an
 * `ImageData.data` a canvas is about to draw. The bytes go from the codec module's heap into that
 * array in one JS `set`, and Kotlin only ever passes two integers and a handle.
 *
 * ### The colour a screen needs
 *
 * The conversion is the one for a picture on a screen, not only a change of encoding. A YCgCo
 * picture uses the YCgCo matrix. A PQ or HLG picture is tone mapped to SDR in C beside the decoder:
 * BT.2020 primaries fold to BT.709, and luminance rolls off through the BT.2390 EETF from the
 * content's peak, its MaxCLL or its mastering display's peak and else 1000 nits, to 203 nit
 * reference white, encoded as gamma 2.2. A source deeper than 8 bits is mapped before the cut to
 * 8 bits, so its gradients keep their steps (#231). Because it runs for every frame drawn, the conversion
 * is swscale's fast one, up to 3 off the colour matrix with each chroma sample repeated across a
 * pair of pixels in a row, where a frame saved as an image or fed to an encoder converts exactly
 * (#164).
 *
 * ### Owning one of these
 *
 * The scratch buffer is reused across frames and grows only when a bigger frame arrives, because a
 * 4K frame is 24.9 MB and allocating that sixty times a second is the other way to lose the
 * measurement. Own one per renderer, not one per frame, and [close] it with the renderer.
 *
 * Not thread-safe, which on the web is not a constraint: there are no threads.
 */
public class WebRgbaConverter : AutoCloseable {

    /** The module that holds [buffer]. The page can load another one after a fault or an unload. */
    private var home: JsAny? = null
    private var buffer: Int = 0
    private var capacity: Int = 0
    private var rgbaFormat: Int = UNRESOLVED
    private var closed: Boolean = false

    /**
     * Converts [frame] to RGBA and copies it into [destination].
     *
     * @param destination a JS `Uint8ClampedArray` or `Uint8Array` whose length is exactly
     *        width times height times four. An `ImageData.data` is the intended argument.
     * @return false when this frame cannot be drawn: it carries no picture, the RGBA format is not
     *         in this build, the conversion failed, or [destination] is the wrong size. False is
     *         not an error here. A renderer answers the engine's `present` with it, the schedule
     *         counts a drop, and playback carries on, which is what the renderer contract asks for.
     */
    public fun copyInto(frame: Frame, destination: JsAny): Boolean {
        check(!closed) { "this WebRgbaConverter is closed" }
        val source = frame.pointer
        if (source == 0) return false
        val width = ffkmp_frame_width(frame.module(), source)
        val height = ffkmp_frame_height(frame.module(), source)
        if (width <= 0 || height <= 0) return false
        return paint(frame, destination, width, height)
    }

    /**
     * Converts [frame] to an RGBA picture of [width] by [height] pixels and copies it into [destination].
     * For a canvas smaller than the video, give the canvas's size in device pixels: the picture is scaled
     * while it is converted, so nothing is spent on pixels that the canvas does not show. That counts
     * most for HDR, where the tone map runs on the smaller picture.
     *
     * The picture fills [width] by [height] whatever the frame's shape is, so choose a size of that shape
     * (with [FrameInfo.sampleAspectRatio]) when the picture must not be stretched. The scale is
     * bilinear.
     *
     * @param destination a JS `Uint8ClampedArray` or `Uint8Array` whose length is exactly [width]
     *        times [height] times four.
     * @return false when this frame cannot be drawn, as with [copyInto] without a size.
     * @throws IllegalArgumentException when [width] or [height] is not positive.
     */
    public fun copyInto(frame: Frame, destination: JsAny, width: Int, height: Int): Boolean {
        check(!closed) { "this WebRgbaConverter is closed" }
        require(width > 0 && height > 0) { "a picture of ${width}x$height has no pixels" }
        return paint(frame, destination, width, height)
    }

    private fun paint(frame: Frame, destination: JsAny, width: Int, height: Int): Boolean {
        val module = frame.module()
        val source = frame.pointer
        if (source == 0) return false
        moveTo(module)

        val format = resolveRgba(module)
        if (format < 0) return false

        val size = ffkmp_image_get_buffer_size(module, format, width, height, 1)
        if (size <= 0) return false
        if (webByteLength(destination) != size) return false

        // The converted frame is a NEW frame owned here and freed on every path out, including the
        // failure ones. It is not the caller's to close and it must not outlive this call.
        val converted = ffkmp_frame_convert_display_size(module, source, format, width, height)
        if (converted == 0) return false
        try {
            if (!reserve(module, size)) return false
            // Through a packed buffer rather than reading plane 0 directly, because a converted
            // frame's linesize may carry row padding and a canvas will not accept a stride.
            if (ffkmp_frame_copy_to_buffer(module, converted, buffer, size) != size) return false
            webCopyHeapInto(module, buffer, size, destination)
            return true
        } finally {
            ffkmp_frame_free(module, converted)
        }
    }

    /** Gives the scratch buffer back and forgets the format when the frames come from another module. */
    private fun moveTo(module: JsAny) {
        val previous = home
        if (previous === module) return
        if (previous != null && buffer != 0) wasmFree(previous, buffer)
        buffer = 0
        capacity = 0
        rgbaFormat = UNRESOLVED
        home = module
    }

    /**
     * Grows the scratch buffer when a bigger frame arrives, and never shrinks it back. A module out of
     * memory drops this frame like any other that cannot be drawn, and the next frame asks again.
     */
    private fun reserve(module: JsAny, size: Int): Boolean {
        if (capacity >= size) return true
        if (buffer != 0) wasmFree(module, buffer)
        buffer = wasmAllocOrZero(module, size)
        capacity = if (buffer == 0) 0 else size
        return buffer != 0
    }

    /**
     * Looked up once and remembered, INCLUDING the failure.
     *
     * `rgba` is absent from a build only if someone disabled it, and re-asking per frame would
     * allocate a C string sixty times a second to learn the same thing.
     */
    private fun resolveRgba(module: JsAny): Int {
        if (rgbaFormat != UNRESOLVED) return rgbaFormat
        rgbaFormat = withCString(module, "rgba") { name -> ffkmp_pix_fmt_from_name(module, name) }
        return rgbaFormat
    }

    override fun close() {
        if (closed) return
        closed = true
        val held = buffer
        buffer = 0
        capacity = 0
        val module = home
        home = null
        if (held != 0 && module != null) wasmFree(module, held)
    }

    private companion object {
        /** Not a pixel format: AV_PIX_FMT_NONE is -1, so a sentinel has to sit outside that. */
        const val UNRESOLVED = -2
    }
}

/** One `set` over a heap view. The whole reason this path is twenty times the byte-at-a-time one. */
@JsFun("(m, p, n, dst) => { dst.set(m.HEAPU8.subarray(p, p + n)); }")
private external fun webCopyHeapInto(module: JsAny, pointer: Int, length: Int, destination: JsAny)

/** -1 for anything that is not a typed array, so a wrong argument is refused rather than trusted. */
@JsFun("(a) => (a && typeof a.length === 'number' && a.BYTES_PER_ELEMENT === 1) ? a.length : -1")
private external fun webByteLength(array: JsAny): Int
