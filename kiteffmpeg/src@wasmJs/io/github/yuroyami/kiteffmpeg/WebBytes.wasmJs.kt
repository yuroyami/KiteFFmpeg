@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import kotlin.js.JsAny

/**
 * Copies [length] bytes out of codec memory into [destination] from [destinationOffset], one
 * crossing per [READ_CHUNK] bytes (#209).
 *
 * This used to cross once per BYTE, so one plane of a 1080p frame made about 3.1 million calls.
 * The bytes now travel as the mirror of [writeBytes]: a string of code units 0..255 that a tight
 * JavaScript loop builds from the heap, unpacked on the Kotlin side. Latin-1 by construction, so
 * no code unit is ever in the surrogate range and no encoding step can reinterpret one.
 */
internal actual fun readBytesInto(module: JsAny, pointer: Int, destination: ByteArray, length: Int, destinationOffset: Int) {
    var done = 0
    while (done < length) {
        val n = minOf(READ_CHUNK, length - done)
        val packed = readChunk(module, pointer + done, n)
        for (i in 0 until n) destination[destinationOffset + done + i] = packed[i].code.toByte()
        done += n
    }
}

/** Bytes per crossing of [readBytesInto]: a megabyte string is cheap for every engine to build. */
private const val READ_CHUNK: Int = 1 shl 20

private fun readChunk(module: JsAny, pointer: Int, length: Int): String =
    js("""{
        const b = module.HEAPU8.subarray(pointer, pointer + length);
        let s = '';
        for (let i = 0; i < length; i += 8192) s += String.fromCharCode.apply(null, b.subarray(i, Math.min(i + 8192, length)));
        return s;
    }""")

/**
 * Copies [length] bytes of [bytes] into codec memory at [pointer], in ONE crossing.
 *
 * This used to cross into JavaScript once per BYTE, so staging a 200 MB file made 200 million
 * calls. Kotlin/Wasm and the codec are separate modules with separate memories, so the bytes have
 * to travel as a JS value; they travel as a string of code units 0..255, and the loop that writes
 * them into the heap runs JS-side where it is one tight loop over a typed array.
 *
 * Latin-1 by construction, never text: every byte becomes exactly one code unit below 0x100, so
 * nothing is ever in the surrogate range and no encoding step can be tempted to reinterpret it.
 * `WebIoBridgeTest` stages a 0..255 ramp across a chunk boundary precisely to hold this true; an
 * ASCII fixture would pass while the high half of every byte value was mangled.
 */
internal actual fun writeBytes(module: JsAny, pointer: Int, bytes: ByteArray, length: Int) {
    if (length <= 0) return
    val packed = CharArray(length) { (bytes[it].toInt() and 0xFF).toChar() }
    writeChunk(module, pointer, packed.concatToString())
}

private fun writeChunk(module: JsAny, pointer: Int, packed: String): Unit =
    js("{ const n = packed.length; const heap = module.HEAPU8; for (let i = 0; i < n; i++) heap[pointer + i] = packed.charCodeAt(i); }")
