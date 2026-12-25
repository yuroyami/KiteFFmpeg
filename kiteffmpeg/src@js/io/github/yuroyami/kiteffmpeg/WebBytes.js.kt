@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import kotlin.js.JsAny

// A ByteArray of Kotlin/JS is an Int8Array, so the engine copies the bytes and no loop runs.

internal actual fun readBytesInto(module: JsAny, pointer: Int, destination: ByteArray, length: Int, destinationOffset: Int): Unit =
    js("{ destination.set(new Int8Array(module.HEAPU8.buffer, pointer, length), destinationOffset); }")

internal actual fun writeBytes(module: JsAny, pointer: Int, bytes: ByteArray, length: Int): Unit =
    js("{ module.HEAPU8.set(new Uint8Array(bytes.buffer, bytes.byteOffset, length), pointer); }")
