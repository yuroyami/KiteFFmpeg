@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.js.JsAny

/**
 * Paints the frames of one [AsyncMediaRuntime] to a canvas without the pixels entering Kotlin
 * memory. It is [WebRgbaConverter] for an [AsyncFrame].
 *
 * A runtime on the web has a codec module of its own, apart from the page's, and its frames live
 * in that module's memory. So a converter belongs to one runtime: make it from the runtime whose
 * frames it paints. The conversion runs in C inside the runtime's module, as the page's converter
 * does in the page's module, with the same colour handling for a screen (see [WebRgbaConverter]),
 * and the result reaches the caller's JS array in one copy. [AsyncFrame.copyPlanesToByteArray]
 * would bring the pixels into Kotlin instead, which costs more than the frame's time on the web.
 *
 * The conversion does not wait for a read of the runtime that waits for its bytes (#340), so frames
 * that are decoded already are painted while the next packets load.
 *
 * The scratch memory lives in the runtime's module, is reused across frames and grows only when a
 * bigger frame arrives. Own one converter per renderer and [close] it with the renderer. Closing
 * the runtime frees the module and with it the scratch memory, so a close after the runtime's is
 * harmless.
 *
 * @param runtime the runtime whose frames this converter paints.
 */
public class WebAsyncRgbaConverter(private val runtime: AsyncMediaRuntime) : AsyncCloseable {

    /**
     * The page's painter, run as codec work of the runtime, where the runtime's module is the one the
     * synchronous classes use. Its scratch buffer therefore lives in the runtime's module.
     */
    private val painter = WebRgbaConverter()

    private var closed: Boolean = false

    /**
     * Converts [frame] to RGBA inside the runtime's codec module and copies it into [destination].
     *
     * @param frame a frame of the runtime this converter was made from. A frame of another runtime
     *        is refused with [IllegalArgumentException], and a closed frame with
     *        [IllegalStateException].
     * @param destination a JS `Uint8ClampedArray` or `Uint8Array` whose length is exactly width
     *        times height times four. An `ImageData.data` is the intended argument.
     * @return false when this frame cannot be drawn: it carries no picture, the RGBA format is not
     *         in the module, or the conversion failed. False is not an error here, as with
     *         [WebRgbaConverter.copyInto].
     * @throws IllegalArgumentException when [destination] is not an array of that many bytes.
     * @throws IllegalStateException when this converter or the runtime is closed.
     */
    public suspend fun copyInto(frame: AsyncFrame, destination: JsAny): Boolean {
        return paint(frame) { painter.copyInto(it, destination) }
    }

    /**
     * Converts [frame] to an RGBA picture of [width] by [height] pixels inside the runtime's codec module
     * and copies it into [destination], as [WebRgbaConverter.copyInto] does with a size.
     *
     * @param frame a frame of the runtime this converter was made from, as in [copyInto] without a size.
     * @param destination a JS `Uint8ClampedArray` or `Uint8Array` whose length is exactly [width]
     *        times [height] times four.
     * @return false when this frame cannot be drawn.
     * @throws IllegalArgumentException when [width] or [height] is not positive, or [destination] is
     *         not an array of that many bytes.
     * @throws IllegalStateException when this converter or the runtime is closed.
     */
    public suspend fun copyInto(frame: AsyncFrame, destination: JsAny, width: Int, height: Int): Boolean {
        require(width > 0 && height > 0) { "a picture of ${width}x$height has no pixels" }
        return paint(frame) { painter.copyInto(it, destination, width, height) }
    }

    private suspend fun paint(frame: AsyncFrame, copy: (Frame) -> Boolean): Boolean {
        check(!closed) { "this WebAsyncRgbaConverter is closed" }
        // A frame's memory belongs to its runtime's module, and an address read in another module
        // names something else there.
        require(frame.lane === runtime.lane) { "this frame belongs to another AsyncMediaRuntime" }
        frame.handle.requireOpen()
        return runtime.lane.codecWork { copy(frame.frame) }
    }

    /** Frees the scratch memory. A second call does nothing. */
    override suspend fun close() {
        if (closed) return
        closed = true
        withContext(NonCancellable) {
            try {
                runtime.lane.codecWork { painter.close() }
            } catch (refused: IllegalStateException) {
                // A closed runtime freed its module, and the scratch memory with it.
                if (!runtime.lane.isClosing) throw refused
            }
        }
    }
}
