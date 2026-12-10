@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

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
 * The conversion calls into the module, and the module takes no call while a demux call of the
 * runtime waits for bytes. So [copyInto] waits for the runtime's lane, as decoding does: paint the
 * frames you hold before a read that may wait, as for every other operation of the runtime.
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
     * Converts [frame] to RGBA inside the runtime's codec module and copies it into [destination].
     *
     * @param frame a frame of the runtime this converter was made from. A frame of another runtime
     *        is refused with [IllegalArgumentException], and a closed frame with
     *        [IllegalStateException].
     * @param destination a JS `Uint8ClampedArray` or `Uint8Array` whose length is exactly width
     *        times height times four. An `ImageData.data` is the intended argument.
     * @return false when this frame cannot be drawn: it carries no picture, the RGBA format is not
     *         in the module, the conversion failed, or [destination] is the wrong size. False is
     *         not an error here, as with [WebRgbaConverter.copyInto].
     * @throws IllegalStateException when this converter or the runtime is closed.
     */
    public suspend fun copyInto(frame: AsyncFrame, destination: JsAny): Boolean {
        // Declared ahead of its conversion (#303): until that lands, no frame can be drawn.
        return false
    }

    /** Frees the scratch memory. A second call does nothing. */
    override suspend fun close() {
    }
}
