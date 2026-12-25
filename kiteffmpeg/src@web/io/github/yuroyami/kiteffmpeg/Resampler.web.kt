@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_ch_layout_default_mask
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_alloc
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_free
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_nb_samples
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_pts
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_swr_convert_frame
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_swr_create
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_swr_free
import kotlin.js.JsAny

@OptIn(KiteFFmpegLowLevelApi::class)
public actual class Resampler actual constructor(
    public actual val input: AudioSpec,
    public actual val output: AudioSpec,
) : AutoCloseable {

    /** The codec module that holds this resampler, also after the page loaded another one. */
    private val module: JsAny = requireModule()

    /** The address of the resampler's own address, which is what the free takes. */
    private val slot: Int = wasmAlloc(module, 4)
    private var closed = false

    /** Where the output timeline starts and the gaps in the input it keeps (#201). */
    private val timeline = ResampleTimeline(input.sampleRate, output.sampleRate)

    init {
        try {
            writeInt32(module, slot, 0)
            val rc = withCString(module, input.layoutText()) { from ->
                withCString(module, output.layoutText()) { to ->
                    ffkmp_swr_create(
                        module, slot,
                        input.sampleRate, input.channels, sampleFormatId(module, input.sampleFormat),
                        output.sampleRate, output.channels, sampleFormatId(module, output.sampleFormat),
                        from, to,
                    )
                }
            }
            if (rc < 0) throw FFmpegException(mixFailure(webAvError(module, rc, "creating a resampler"), input.channelLayout))
        } catch (failure: Throwable) {
            wasmFree(module, slot)
            throw failure
        }
        countOpen(module, 1)
    }

    public actual fun convert(frame: Frame): Frame? {
        check(!closed) { "Resampler is closed" }
        requireAudioSpec(frame, input)
        val source = frame.pointerIn(module)
        timeline.input(frame.ptsMicros, frame.info.sampleCount)
        return run(source)
    }

    public actual fun flush(): Frame? {
        check(!closed) { "Resampler is closed" }
        return run(0)
    }

    private fun run(source: Int): Frame? {
        val out = allocated(ffkmp_frame_alloc(module), "a resampled frame")
        val rc = ffkmp_swr_convert_frame(module, readInt32(module, slot), out, source)
        val samples = if (rc < 0) 0 else ffkmp_frame_nb_samples(module, out)
        if (samples <= 0) {
            ffkmp_frame_free(module, out)
            if (rc < 0) throw FFmpegException(webAvError(module, rc, "resampling audio"))
            return null
        }
        ffkmp_frame_set_pts(module, out, timeline.stamp(samples))
        return Frame(out, streamIndex = -1, MediaType.Audio, Rational.Microseconds)
    }

    actual override fun close() {
        if (closed) return
        closed = true
        countOpen(module, -1)
        ffkmp_swr_free(module, slot)
        wasmFree(module, slot)
    }
}

internal actual fun defaultLayoutMask(channels: Int): Long = ffkmp_ch_layout_default_mask(requireModule(), channels)
