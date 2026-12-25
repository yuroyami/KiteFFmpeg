package io.github.yuroyami.kiteffmpeg

import kotlin.js.JsAny

/** One plane in codec memory: [rows] rows of [rowBytes] bytes, [stride] bytes apart. */
internal class WebPlane(val pointer: Int, val stride: Int, val rowBytes: Int, val rows: Int)

/** The planes of one frame, in the order a packed copy writes them. */
internal class WebPlaneLayout(val planes: List<WebPlane>) {
    val byteCount: Int = planes.sumOf { it.rowBytes * it.rows }
}

/**
 * A frame's planes read straight from [module]'s memory (#183). It calls no export, so it runs while
 * a demux call of the module is parked. The frame's handle keeps the memory alive until its close.
 */
internal class WebFramePlanes(private val module: JsAny, private val layout: WebPlaneLayout) : FramePlanes {
    override val byteCount: Int get() = layout.byteCount

    override fun copyInto(destination: ByteArray) {
        var at = 0
        for (plane in layout.planes) {
            if (plane.stride == plane.rowBytes) {
                readBytesInto(module, plane.pointer, destination, plane.rowBytes * plane.rows, at)
                at += plane.rowBytes * plane.rows
            } else {
                for (row in 0 until plane.rows) {
                    readBytesInto(module, plane.pointer + row * plane.stride, destination, plane.rowBytes, at)
                    at += plane.rowBytes
                }
            }
        }
    }
}
