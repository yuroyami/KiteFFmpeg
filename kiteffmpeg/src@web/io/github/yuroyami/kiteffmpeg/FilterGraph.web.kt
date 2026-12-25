@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_averror_eagain
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_averror_eof
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_buffersink_set_frame_size
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_buffersink_frame_rate
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_buffersink_time_base
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_alloc
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_free
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_graph_build_audio
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_graph_build_audio_multi
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_graph_build_video_color
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_graph_build_video_multi_color
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_graph_failed_requests
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_graph_free
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_graph_receive
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_graph_send
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_pix_fmt_from_name
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_sample_fmt_from_name
import kotlin.js.JsAny

/**
 * The web half of a [FilterGraph] (#349): the graph's own calls over handles into [module], the codec
 * module that built it. A graph works on frames in memory, so it needs no thread and no file.
 */
private class WebFilterBackend(
    private val module: JsAny,
    private val graph: Int,
    private val sources: List<Int>,
    private val sink: Int,
    private val inputType: MediaType,
) : FilterBackend {

    private val eagain = ffkmp_averror_eagain(module)
    private val eof = ffkmp_averror_eof(module)

    init {
        countOpen(module, 1)
    }

    override val inputCount: Int get() = sources.size

    override val outputTimeBase: Rational =
        readRational(module, fallbackNum = 0, fallbackDen = 1) { n, d -> ffkmp_buffersink_time_base(module, sink, n, d) }

    override val outputFrameRate: Rational =
        readRational(module, fallbackNum = 0, fallbackDen = 1) { n, d -> ffkmp_buffersink_frame_rate(module, sink, n, d) }

    override fun setOutputFrameSize(samples: Int) {
        ffkmp_buffersink_set_frame_size(module, sink, samples)
    }

    override fun send(index: Int, frame: Frame?): Int {
        if (frame == null) return ffkmp_graph_send(module, sources[index], 0)
        return ffkmp_graph_send(module, sources[index], frame.pointerIn(module))
    }

    override var hasEnded: Boolean = false
        private set

    /** Each output lands in a frame of its own, which the caller then owns, so nothing is copied. */
    override fun receive(): Frame? {
        val into = allocated(ffkmp_frame_alloc(module), "a filtered frame")
        val rc = ffkmp_graph_receive(module, sink, into)
        if (rc >= 0) return Frame(into, streamIndex = -1, inputType, outputTimeBase)
        ffkmp_frame_free(module, into)
        if (rc == eof) hasEnded = true
        if (rc == eagain || rc == eof) return null
        throw FFmpegException(error(rc))
    }

    override fun failedRequests(index: Int): Int = ffkmp_graph_failed_requests(module, sources[index])

    override fun isAgain(rc: Int): Boolean = rc == eagain
    override fun isEof(rc: Int): Boolean = rc == eof
    override fun error(rc: Int): FFmpegError = webAvError(module, rc, "filtering")

    override fun free() {
        countOpen(module, -1)
        val slot = wasmAlloc(module, 4)
        try {
            writeInt32(module, slot, graph)
            ffkmp_graph_free(module, slot)
        } finally {
            wasmFree(module, slot)
        }
    }
}

internal actual val filterGraphRefusal: String? = null

/** FFmpeg's number for a format in the build of [module], or -1 (none) for a name it does not know. */
internal fun pixelFormatId(module: JsAny, format: PixelFormat): Int =
    withCString(module, format.name) { ffkmp_pix_fmt_from_name(module, it) }

internal fun sampleFormatId(module: JsAny, format: SampleFormat): Int =
    if (format == SampleFormat.None) -1 else withCString(module, format.name) { ffkmp_sample_fmt_from_name(module, it) }

/**
 * Runs [build] over a block of 32-bit slots in the module's memory, and frees it on every way out. The
 * graph comes back in the first slot, its sink in the second and its [inputs] sources in the ones after
 * them. [arrays] more slots follow for what the call reads.
 */
private inline fun builtGraph(
    module: JsAny,
    inputs: Int,
    type: MediaType,
    arrays: Int,
    build: (slots: Int) -> Int,
): FilterBackend {
    val sourcesAt = 2
    val block = wasmAlloc(module, (sourcesAt + inputs + arrays) * 4)
    try {
        repeat(sourcesAt + inputs) { writeInt32(module, block + it * 4, 0) }
        val rc = build(block)
        if (rc < 0) throw FFmpegException(webAvError(module, rc, "building a filter graph"))
        return WebFilterBackend(
            module,
            graph = readInt32(module, block),
            sources = List(inputs) { readInt32(module, block + (sourcesAt + it) * 4) },
            sink = readInt32(module, block + 4),
            inputType = type,
        )
    } finally {
        wasmFree(module, block)
    }
}

internal actual fun buildVideoBackend(
    description: String,
    width: Int,
    height: Int,
    pixelFormat: PixelFormat,
    timeBase: Rational,
    frameRate: Rational,
    sampleAspectRatio: Rational,
    color: GraphColor,
): FilterBackend {
    val m = requireModule()
    val format = pixelFormatId(m, pixelFormat)
    return withCString(m, description) { text ->
        builtGraph(m, inputs = 1, MediaType.Video, arrays = 0) { slots ->
            ffkmp_graph_build_video_color(
                m, slots, slots + 8, slots + 4, text,
                width, height, format,
                timeBase.num, timeBase.den,
                frameRate.num, frameRate.den,
                sampleAspectRatio.num, sampleAspectRatio.den,
                color.matrix, color.range, color.chroma, color.alpha,
            )
        }
    }
}

internal actual fun buildAudioBackend(
    description: String,
    sampleRate: Int,
    sampleFormat: SampleFormat,
    channels: Int,
    timeBase: Rational,
    outputSampleRate: Int,
    outputSampleFormat: SampleFormat,
    outputChannels: Int,
    channelLayout: String,
    outputChannelLayoutMask: Long?,
): FilterBackend {
    val m = requireModule()
    val inFormat = sampleFormatId(m, sampleFormat)
    val outFormat = sampleFormatId(m, outputSampleFormat)
    return withCString(m, description) { text ->
        withCString(m, channelLayout) { layout ->
            builtGraph(m, inputs = 1, MediaType.Audio, arrays = 0) { slots ->
                ffkmp_graph_build_audio(
                    m, slots, slots + 8, slots + 4, text,
                    sampleRate, inFormat, channels,
                    timeBase.num, timeBase.den,
                    outFormat, outputSampleRate, outputChannels,
                    layout, outputChannelLayoutMask ?: 0L,
                )
            }
        }
    }
}

internal actual fun buildVideoMultiBackend(description: String, inputs: List<VideoInput>): FilterBackend {
    val m = requireModule()
    val columns: List<List<Int>> = inputs.map { input ->
        val color = GraphColor.of(input.color)
        listOf(
            input.width, input.height, pixelFormatId(m, input.pixelFormat),
            input.timeBase.num, input.timeBase.den,
            input.frameRate.num, input.frameRate.den,
            input.sampleAspectRatio.num, input.sampleAspectRatio.den,
            color.matrix, color.range, color.chroma, color.alpha,
        )
    }
    val n = inputs.size
    return withCString(m, description) { text ->
        builtGraph(m, inputs = n, MediaType.Video, arrays = VIDEO_ARRAYS * n) { slots ->
            // One array of n values for each argument, one after the other behind the results.
            fun array(index: Int): Int = slots + (2 + n + index * n) * 4
            columns.forEachIndexed { i, values ->
                values.forEachIndexed { index, value -> writeInt32(m, array(index) + i * 4, value) }
            }
            ffkmp_graph_build_video_multi_color(
                m, slots, slots + 8, slots + 4, text, n,
                array(0), array(1), array(2), array(3), array(4), array(5), array(6), array(7), array(8), array(9), array(10),
                array(11), array(12),
            )
        }
    }
}

internal actual fun buildAudioMultiBackend(
    description: String,
    inputs: List<AudioInput>,
    outputSampleRate: Int,
    outputSampleFormat: SampleFormat,
    outputChannels: Int,
    outputChannelLayoutMask: Long?,
): FilterBackend {
    val m = requireModule()
    val columns: List<List<Int>> = inputs.map { input ->
        listOf(
            input.sampleRate, sampleFormatId(m, input.sampleFormat), input.channels, input.timeBase.num, input.timeBase.den,
        )
    }
    val outFormat = sampleFormatId(m, outputSampleFormat)
    val n = inputs.size
    return withCString(m, description) { text ->
        withCString(m, layoutLines(inputs)) { layouts ->
            builtGraph(m, inputs = n, MediaType.Audio, arrays = AUDIO_ARRAYS * n) { slots ->
                fun array(index: Int): Int = slots + (2 + n + index * n) * 4
                columns.forEachIndexed { i, values ->
                    values.forEachIndexed { index, value -> writeInt32(m, array(index) + i * 4, value) }
                }
                ffkmp_graph_build_audio_multi(
                    m, slots, slots + 8, slots + 4, text, n,
                    array(0), array(1), array(2), array(3), array(4),
                    outFormat, outputSampleRate, outputChannels,
                    layouts, outputChannelLayoutMask ?: 0L,
                )
            }
        }
    }
}

/** The arrays of one value for each input that ffkmp_graph_build_video_multi_color reads. */
private const val VIDEO_ARRAYS = 13

/** The ones that ffkmp_graph_build_audio_multi reads. */
private const val AUDIO_ARRAYS = 5
