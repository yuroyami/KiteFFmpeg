@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg.npmsample

import io.github.yuroyami.kiteffmpeg.KiteFFmpegWeb
import io.github.yuroyami.kiteffmpeg.MediaByteSource
import io.github.yuroyami.kiteffmpeg.MediaSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.await
import kotlinx.coroutines.launch
import kotlin.js.Promise

/** The default export of `kite.mjs` in the npm package. The bundler finds the file, and `kite.wasm` through it. */
@JsModule("kiteffmpeg-web/kite.mjs")
private external fun codecModule(): Promise<JsAny>

fun main() {
    CoroutineScope(KiteFFmpegWeb.dispatcher).launch {
        show(
            try {
                KiteFFmpegWeb.attach(codecModule().await())
                decode(fetchBytes("clip.mp4").await())
            } catch (failure: Throwable) {
                "failed: " + failure.stackTraceToString()
            },
        )
    }
}

private suspend fun decode(file: JsAny): String {
    val bytes = ByteArray(byteCount(file)) { byteAt(file, it) }
    return MediaSource.open(Bytes(bytes)).use { source ->
        val video = checkNotNull(source.primaryVideo) { "no picture track" }
        var frames = 0
        source.decodedFrames(video).collect {
            it.close()
            frames++
        }
        "decoded $frames frames of ${video.codec.name}"
    }
}

private class Bytes(private val bytes: ByteArray) : MediaByteSource {
    private var position = 0
    override val size: Long = bytes.size.toLong()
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

    override fun close() {}
}

private fun fetchBytes(url: String): Promise<JsAny> =
    js("fetch(url).then((response) => response.arrayBuffer()).then((buffer) => new Int8Array(buffer))")

private fun byteCount(bytes: JsAny): Int = js("bytes.length")

private fun byteAt(bytes: JsAny, index: Int): Byte = js("bytes[index]")

private fun show(line: String): Unit = js("{ document.getElementById('result').textContent = line; }")
