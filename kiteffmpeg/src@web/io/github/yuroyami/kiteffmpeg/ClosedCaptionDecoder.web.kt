package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_caption_decode
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_caption_decoder_open2
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecctx_flush
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecctx_free
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_subtitle_decode
import kotlin.js.JsAny

@KiteFFmpegLowLevelApi
public actual class ClosedCaptionDecoder private constructor(private val context: Int) : AutoCloseable {

    /** The codec module that holds this decoder, also after the page loaded another one. */
    private val owner: JsAny? = moduleInUseOrNull()

    private fun module(): JsAny = owner ?: requireModule()

    init {
        owner?.let { countOpen(it, 1) }
    }
    private var closed = false

    private fun alive() = check(!closed) { "ClosedCaptionDecoder is closed" }

    public actual fun decode(captions: ByteArray, ptsMicros: Long): Subtitle? {
        alive()
        if (captions.isEmpty()) return null
        val m = module()
        // The bytes cross once, as one chunk, rather than one call per byte.
        val bytes = wasmAlloc(m, captions.size)
        try {
            writeBytes(m, bytes, captions, captions.size)
            return decodeSubtitleInto(m, context) { module, slot ->
                ffkmp_caption_decode(module, context, bytes, captions.size, ptsMicros, slot)
            }
        } finally {
            wasmFree(m, bytes)
        }
    }

    // A NULL packet is the C layer's drain.
    public actual fun drain(): Subtitle? {
        alive()
        return decodeSubtitleInto(module(), context) { module, slot -> ffkmp_subtitle_decode(module, context, 0, slot) }
    }

    public actual fun flush() {
        alive()
        ffkmp_codecctx_flush(module(), context)
    }

    actual override fun close() {
        if (closed) return
        closed = true
        owner?.let { countOpen(it, -1) }
        ffkmp_codecctx_free(module(), context)
    }

    public actual companion object {
        public actual fun open(realTime: Boolean): ClosedCaptionDecoder = open(CaptionChannel.CC1, realTime)

        public actual fun open(channel: CaptionChannel, realTime: Boolean): ClosedCaptionDecoder {
            val m = requireModule()
            val slot = wasmAlloc(m, 4)
            try {
                val rc = ffkmp_caption_decoder_open2(m, slot, captionChannelNumber(channel), if (realTime) 1 else 0)
                if (rc < 0) throw FFmpegException(webAvError(m, rc, "opening the closed caption decoder"))
                return ClosedCaptionDecoder(readInt32(m, slot))
            } finally {
                wasmFree(m, slot)
            }
        }
    }
}
