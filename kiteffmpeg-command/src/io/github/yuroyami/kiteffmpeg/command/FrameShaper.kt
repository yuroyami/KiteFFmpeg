package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.AudioInput
import io.github.yuroyami.kiteffmpeg.FFmpegError
import io.github.yuroyami.kiteffmpeg.FFmpegException
import io.github.yuroyami.kiteffmpeg.FilterGraph
import io.github.yuroyami.kiteffmpeg.Frame
import io.github.yuroyami.kiteffmpeg.FrameInfo
import io.github.yuroyami.kiteffmpeg.VideoInput

/** This input with the shape of the frame [info]. The clock, the rate and the colours stay as the stream declares them. */
internal fun VideoInput.like(info: FrameInfo): VideoInput = copy(width = info.width, height = info.height, pixelFormat = info.pixelFormat)

/** This input with the shape of the frame [info]. */
internal fun AudioInput.like(info: FrameInfo): AudioInput = copy(
    sampleRate = info.sampleRate, sampleFormat = info.sampleFormat, channels = info.channelCount,
    channelLayoutMask = info.channelLayoutMask, channelLayout = info.channelLayout,
)

/**
 * Brings the frames of one input of a graph into the shape that the graph was built for, because a stream can change its shape on the
 * way. FFmpeg's program builds the whole graph again instead, and loses what the filters hold and a logo that had only one picture.
 */
internal sealed class Shaper(private val name: String) : AutoCloseable {
    private var graph: FilterGraph? = null
    private var shapeOfGraph: Any? = null

    /** Whether the graph takes a frame like [info] as it is. */
    protected abstract fun fits(info: FrameInfo): Boolean

    /** What frames like [info] have in common. */
    protected abstract fun shapeOf(info: FrameInfo): Any

    /** The shape of [info] for a reader. */
    protected abstract fun said(info: FrameInfo): String

    protected abstract fun converterFor(info: FrameInfo): FilterGraph

    /** Hands [give] the frame, or what becomes of it, which is the callee's. */
    suspend fun feed(frame: Frame, give: suspend (Frame) -> Unit) {
        val converter = try {
            val info = frame.info
            if (fits(info)) {
                finish(give)
                null
            } else {
                val shape = shapeOf(info)
                graph?.takeIf { shapeOfGraph == shape } ?: run {
                    finish(give)
                    try {
                        converterFor(info)
                    } catch (failure: FFmpegException) {
                        throw FFmpegException(FFmpegError.InvalidArgument(failure.code, "The frames of $name change to ${said(info)} on the way, which cannot be converted back: ${failure.message}")).apply { addSuppressed(failure) }
                    }.also {
                        graph = it
                        shapeOfGraph = shape
                    }
                }
            }
        } catch (failure: Throwable) {
            frame.close()
            throw failure
        }
        if (converter == null) give(frame) else converter.feed(0, frame, give)
    }

    /** Hands [give] what a conversion still holds. */
    suspend fun finish(give: suspend (Frame) -> Unit) {
        val done = graph ?: return
        graph = null
        done.use { it.feed(0, null, give) }
    }

    override fun close() {
        graph?.close()
        graph = null
    }
}

/** For the pictures of a graph that takes [shape]. With [takesAnySize] its first filter scales to one size, and does better with the picture as it is. */
internal class PictureShaper(name: String, val shape: VideoInput, private val takesAnySize: Boolean) : Shaper(name) {
    override fun fits(info: FrameInfo): Boolean = info.pixelFormat == shape.pixelFormat && (takesAnySize || info.width == shape.width && info.height == shape.height)

    override fun shapeOf(info: FrameInfo): Any = shape.like(info)

    override fun said(info: FrameInfo): String = "${info.width}x${info.height} ${info.pixelFormat.name}"

    override fun converterFor(info: FrameInfo): FilterGraph {
        val size = if (takesAnySize) "${info.width}:${info.height}" else "${shape.width}:${shape.height}"
        return FilterGraph.buildVideo("scale=$size,format=${shape.pixelFormat.name}", shape.like(info))
    }
}

/** For the sound of a graph that takes [shape]. */
internal class SoundShaper(name: String, val shape: AudioInput) : Shaper(name) {
    override fun fits(info: FrameInfo): Boolean = info.sampleRate == shape.sampleRate && info.sampleFormat == shape.sampleFormat &&
        info.channelCount == shape.channels && info.channelLayoutMask == shape.channelLayoutMask && info.channelLayout == shape.channelLayout

    override fun shapeOf(info: FrameInfo): Any = shape.like(info)

    override fun said(info: FrameInfo): String = "${info.sampleRate} Hz ${info.sampleFormat.name} with ${info.channelCount} channels"

    override fun converterFor(info: FrameInfo): FilterGraph = FilterGraph.buildAudio(
        "anull", shape.like(info), outputSampleRate = shape.sampleRate, outputSampleFormat = shape.sampleFormat,
        outputChannels = shape.channels, outputChannelLayoutMask = shape.channelLayoutMask,
    )
}
