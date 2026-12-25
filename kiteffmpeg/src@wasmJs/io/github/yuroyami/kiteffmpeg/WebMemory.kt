package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_dovi_config
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_replay_gain
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_frame_cropping
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_spherical
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_stereo3d
import kotlin.js.JsAny

/*
 * The four things Kotlin needs to do to the codec module's memory, and nothing more.
 *
 * Kotlin/Wasm and the codec are separate wasm modules with separate linear memories, so every one
 * of these crosses through JS. They are small on purpose: the binding stays a set of calls over
 * opaque Int addresses, and this file is the only place that treats an address as memory.
 */

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@JsFun("(m, n) => { try { return m._malloc(n); } catch (e) { throw m.kiteFault ? m.kiteFault(e) : e; } }")
private external fun malloc(module: JsAny, bytes: Int): Int

/**
 * [bytes] of codec memory, at an address that is never zero (#142).
 *
 * The module is linked to grow its memory, and a module built that way answers an allocation it
 * cannot satisfy with zero instead of aborting. Zero is a real address in wasm memory, so writing a
 * string or an out-slot there corrupts the module's low memory without a fault, and reading there
 * returns unrelated bytes as if they were the answer. Every allocation therefore comes through here
 * and a zero becomes [FFmpegError.OutOfMemory] before anything touches it. A request for nothing asks
 * for one byte, so that zero always means failure; a negative request is a size that overflowed.
 */
internal fun wasmAlloc(module: JsAny, bytes: Int): Int {
    val pointer = wasmAllocOrZero(module, bytes)
    if (pointer == 0) throw outOfCodecMemory("$bytes bytes")
    return pointer
}

/** [wasmAlloc] for the one caller that answers a failure without throwing: zero when it failed. */
internal fun wasmAllocOrZero(module: JsAny, bytes: Int): Int = if (bytes < 0) 0 else malloc(module, maxOf(bytes, 1))

/**
 * [pointer], which one of FFmpeg's own allocators answered for [what]. Those answer zero too when the
 * module is out of memory, and the failure is the same [FFmpegError.OutOfMemory] (#341).
 */
internal fun allocated(pointer: Int, what: String): Int {
    if (pointer == 0) throw outOfCodecMemory(what)
    return pointer
}

/** The failure of an allocation in the codec module, naming what it was for. */
internal fun outOfCodecMemory(what: String): FFmpegException =
    FFmpegException(FFmpegError.OutOfMemory(0, "the codec module could not allocate $what"))

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@JsFun("(m, p) => { try { m._free(p); } catch (e) { throw m.kiteFault ? m.kiteFault(e) : e; } }")
internal external fun wasmFree(module: JsAny, pointer: Int)

/** One 32-bit signed value at [pointer], which must be 4-byte aligned as every struct field is. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@JsFun("(m, p) => m.HEAP32[p >> 2]")
internal external fun readInt32(module: JsAny, pointer: Int): Int

/**
 * A NUL-terminated string at [pointer], bounded by [limit] bytes.
 *
 * Bounded because these read fixed-size `char[]` fields: an unterminated field would otherwise run
 * into the next one and return it as part of the value.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@JsFun("(m, p, n) => { const b = m.HEAPU8.subarray(p, p + n); const z = b.indexOf(0); return new TextDecoder('utf-8', { ignoreBOM: true }).decode(z < 0 ? b : b.subarray(0, z)); }")
internal external fun readFixedString(module: JsAny, pointer: Int, limit: Int): String

/** Copies [text] into codec memory as a NUL-terminated C string, runs [body], then frees it. */
internal fun <R> withCString(text: String, body: (Int) -> R): R = withCString(requireModule(), text, body)

/** [withCString] on a module the caller already holds. */
internal inline fun <R> withCString(module: JsAny, text: String, body: (Int) -> R): R {
    val pointer = allocCString(module, text)
    try {
        return body(pointer)
    } finally {
        wasmFree(module, pointer)
    }
}

/** [withCString], with a null pointer for a null [text]. */
internal inline fun <R> withCStringOrNull(module: JsAny, text: String?, body: (Int) -> R): R =
    if (text == null) body(0) else withCString(module, text, body)

/**
 * [text] as a NUL-terminated C string in codec memory, which the caller frees. Every text that this
 * backend hands the C side goes through here, so [forCArgument] does too.
 */
internal fun allocCString(module: JsAny, text: String): Int {
    val pointer = stageCString(module, text.forCArgument())
    if (pointer == 0) throw outOfCodecMemory("a string of ${text.length} characters")
    return pointer
}

/** Writes nothing when the allocation fails, because zero is an address the string would land on. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@JsFun(
    """(m, s) => {
        const n = m.lengthBytesUTF8(s) + 1;
        let p;
        try { p = m._malloc(n); } catch (e) { throw m.kiteFault ? m.kiteFault(e) : e; }
        if (p !== 0) m.stringToUTF8(s, p, n);
        return p;
    }""",
)
private external fun stageCString(module: JsAny, text: String): Int

/** Copies [bytes] into codec memory, runs [body] with their address, then frees them. */
internal inline fun <R> withBytes(module: JsAny, bytes: ByteArray, body: (Int) -> R): R {
    val pointer = wasmAlloc(module, bytes.size)
    try {
        writeBytes(module, pointer, bytes, bytes.size)
        return body(pointer)
    } finally {
        wasmFree(module, pointer)
    }
}

/** Copies [length] bytes out of codec memory into a Kotlin array. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun readBytes(module: JsAny, pointer: Int, length: Int): ByteArray =
    ByteArray(length).also { readBytesInto(module, pointer, it, length) }

/**
 * Copies [length] bytes out of codec memory into [destination] from [destinationOffset], one
 * crossing per [READ_CHUNK] bytes (#209).
 *
 * This used to cross once per BYTE, so one plane of a 1080p frame made about 3.1 million calls.
 * The bytes now travel as the mirror of [writeBytes]: a string of code units 0..255 that a tight
 * JavaScript loop builds from the heap, unpacked on the Kotlin side. Latin-1 by construction, so
 * no code unit is ever in the surrogate range and no encoding step can reinterpret one.
 */
internal fun readBytesInto(module: JsAny, pointer: Int, destination: ByteArray, length: Int, destinationOffset: Int = 0) {
    var done = 0
    while (done < length) {
        val n = minOf(READ_CHUNK, length - done)
        val packed = readChunk(module, pointer + done, n)
        for (i in 0 until n) destination[destinationOffset + done + i] = packed[i].code.toByte()
        done += n
    }
}

/** Bytes per crossing of [readBytesInto]: a megabyte string is cheap for every engine to build. */
internal const val READ_CHUNK: Int = 1 shl 20

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@JsFun(
    """(m, p, n) => {
        const b = m.HEAPU8.subarray(p, p + n);
        let s = '';
        for (let i = 0; i < n; i += 8192) s += String.fromCharCode.apply(null, b.subarray(i, Math.min(i + 8192, n)));
        return s;
    }""",
)
private external fun readChunk(module: JsAny, pointer: Int, length: Int): String

/** The FFmpeg name of a pixel or sample format, which is what the Kotlin value classes hold. */
internal fun pixelFormatOf(module: JsAny, id: Int): PixelFormat =
    utf8OrNull(module, io.github.yuroyami.kiteffmpeg.wasm.ffkmp_pix_fmt_name(module, id))
        ?.let { PixelFormat(it) } ?: PixelFormat.None

internal fun sampleFormatOf(module: JsAny, id: Int): SampleFormat =
    utf8OrNull(module, io.github.yuroyami.kiteffmpeg.wasm.ffkmp_sample_fmt_name(module, id))
        ?.let { SampleFormat(it) } ?: SampleFormat.None

/** Writes one 32-bit value at [pointer], which must be 4-byte aligned. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@JsFun("(m, p, v) => { m.HEAP32[p >> 2] = v; }")
internal external fun writeInt32(module: JsAny, pointer: Int, value: Int)

/**
 * One 64-bit signed value at [pointer], for the out-slots the C side fills with timestamps.
 *
 * A `DataView` rather than a `BigInt64Array` view: the typed array constructor demands 8-byte
 * alignment and throws when it does not get it, while a DataView reads any offset. The values here
 * come from FFmpeg structs that are aligned in practice, and paying nothing to stop caring is the
 * better trade.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@JsFun("(m, p) => new DataView(m.HEAPU8.buffer).getBigInt64(p, true)")
internal external fun readInt64(module: JsAny, pointer: Int): Long

/**
 * The HDR metadata a pair of C readers reports through the codec module's memory, or null:
 * [display] fills a mastering display and its flags, [light] a content light level, and each
 * answers 1 when there is one.
 */
internal inline fun readHdr(
    module: JsAny,
    display: (q: Int, flags: Int) -> Int,
    light: (maxCll: Int, maxFall: Int) -> Int,
): HdrMetadata? {
    val scratch = wasmAlloc(module, (HDR_MASTERING_INTS + 3) * 4)
    try {
        val flags = scratch + HDR_MASTERING_INTS * 4
        val maxCll = flags + 4
        val maxFall = maxCll + 4
        val masteringDisplay = if (display(scratch, flags) > 0) {
            masteringDisplayOf(IntArray(HDR_MASTERING_INTS) { readInt32(module, scratch + it * 4) }, 0, readInt32(module, flags))
        } else null
        val contentLight = if (light(maxCll, maxFall) > 0) {
            ContentLightLevel(readInt32(module, maxCll), readInt32(module, maxFall))
        } else null
        return hdrMetadataOf(masteringDisplay, contentLight)
    } finally {
        wasmFree(module, scratch)
    }
}

/** The container's crop of [par]'s pictures, or null when it has none (#147). */
internal fun readVideoCrop(module: JsAny, par: Int): VideoCrop? {
    val ints = wasmAlloc(module, VIDEO_CROP_INTS * 4)
    try {
        if (ffkmp_codecpar_frame_cropping(module, par, ints) <= 0) return null
        return videoCropOf(IntArray(VIDEO_CROP_INTS) { readInt32(module, ints + it * 4) })
    } finally {
        wasmFree(module, ints)
    }
}

/** How [par]'s pictures map onto a sphere, or null when the container says nothing (#139). */
internal fun readSphericalMapping(module: JsAny, par: Int): SphericalMapping? {
    val ints = wasmAlloc(module, SPHERICAL_INTS * 4)
    try {
        if (ffkmp_codecpar_spherical(module, par, ints) <= 0) return null
        return sphericalMappingOf(IntArray(SPHERICAL_INTS) { readInt32(module, ints + it * 4) })
    } finally {
        wasmFree(module, ints)
    }
}

/** How [par]'s pictures hold two eyes' views, or null when the container says nothing (#139). */
internal fun readStereo3d(module: JsAny, par: Int): Stereo3D? {
    val ints = wasmAlloc(module, STEREO3D_INTS * 4)
    try {
        if (ffkmp_codecpar_stereo3d(module, par, ints) <= 0) return null
        return stereo3dOf(IntArray(STEREO3D_INTS) { readInt32(module, ints + it * 4) })
    } finally {
        wasmFree(module, ints)
    }
}

/** The Dolby Vision configuration a stream's codec parameters carry, or null when they carry none. */
internal fun readDolbyVisionConfig(module: JsAny, par: Int): DolbyVisionConfig? {
    val ints = wasmAlloc(module, DOLBY_VISION_INTS * 4)
    try {
        if (ffkmp_codecpar_dovi_config(module, par, ints) <= 0) return null
        return dolbyVisionConfigOf(IntArray(DOLBY_VISION_INTS) { readInt32(module, ints + it * 4) })
    } finally {
        wasmFree(module, ints)
    }
}

/** What the file states about its loudness, or null when it states nothing. */
internal fun readReplayGain(module: JsAny, par: Int): ReplayGain? {
    val ints = wasmAlloc(module, REPLAY_GAIN_INTS * 4)
    try {
        if (ffkmp_codecpar_replay_gain(module, par, ints) <= 0) return null
        return replayGainOf(IntArray(REPLAY_GAIN_INTS) { readInt32(module, ints + it * 4) })
    } finally {
        wasmFree(module, ints)
    }
}

/** `KC_LAYOUT_TEXT_SIZE` of `kitecodec_helpers.h`. */
private const val LAYOUT_TEXT_SIZE = 2048

/** The channel layout that [read] writes into a buffer of the given size, or null when it answers that there is none. */
internal fun readLayoutText(module: JsAny, read: (Int, Int) -> Int): String? {
    val text = wasmAlloc(module, LAYOUT_TEXT_SIZE)
    try {
        return if (read(text, LAYOUT_TEXT_SIZE) == 1) utf8OrNull(module, text) else null
    } finally {
        wasmFree(module, text)
    }
}
