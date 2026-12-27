package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector

/**
 * [input] with every frame converted to what the encoder takes, through a [Resampler], and cut to
 * [frameSize] samples when the codec takes blocks of one size (#373).
 *
 * This is also what keeps FFmpeg from reading past the end of a frame: `avcodec_send_frame` counts
 * the bytes of a frame with the ENCODER's channel count and sample format, so a frame of another
 * shape crashed the process, and one at another rate was encoded at the wrong speed. Frames that
 * declare nothing (rate 0, no channels, [SampleFormat.None]) are passed through rather than guessed
 * at, the way the video encoder treats a frame with no dimensions.
 *
 * A frame that names no layout is taken to have the encoder's. A rate change holds some samples back,
 * and they are emitted before the next frame that takes another path, whether that frame needs
 * another converter or none, and when [input] ends, so the encoder gets every sample in the order it
 * came (#128). Only the last block can be shorter than [frameSize].
 *
 * ### Who closes a frame
 *
 * `drive` consumes every frame it is handed. A frame of [input] is this function's from the moment
 * it is collected until the collector's `emit` is called with it, and it is closed on every failure
 * before that: a refusal, a converter that cannot be built, a conversion that fails, and a
 * collector that fails while it takes the samples an old converter still held (#127). A frame
 * that is converted is closed as soon as its conversion is made. A frame that reaches the
 * collector is the collector's, and `EncoderCore.encode` closes it.
 *
 * With a [filler] silence goes where a stream needs it. This closes it.
 *
 * This implements [Flow] directly rather than through the `flow` builder, for the reason
 * [bufferFrames] does: the builder's `emit` checks for cancellation before it passes the value on,
 * so a frame could be refused there and reach no one.
 */
internal fun audioForEncoder(
    input: Flow<Frame>,
    sampleFormat: SampleFormat,
    sampleRate: Int,
    channels: Int,
    frameSize: Int,
    channelLayoutMask: Long?,
    filler: SilenceFiller? = null,
): Flow<Frame> = object : Flow<Frame> {
    override suspend fun collect(collector: FlowCollector<Frame>) {
        val converter = AudioEncoderInput(sampleFormat, sampleRate, channels, frameSize, channelLayoutMask)
        try {
            input.collect { frame ->
                if (filler == null) return@collect deliverAll(converter.accept(frame)) { collector.emit(it) }
                filler.offer(frame)
                filler.empty { next -> deliverAll(converter.accept(next)) { collector.emit(it) } }
            }
            filler?.end()
            filler?.empty { next -> deliverAll(converter.accept(next)) { collector.emit(it) } }
            deliverAll(converter.drain()) { collector.emit(it) }
        } finally {
            filler?.close()
            converter.close()
        }
    }
}

/** Hands [deliver] every frame that this has for now, and sees a cancel before each silent one. */
private suspend inline fun SilenceFiller.empty(deliver: (Frame) -> Unit) {
    while (true) {
        if (isFilling) currentCoroutineContext().ensureActive()
        deliver(poll() ?: return)
    }
}

/**
 * The conversion of [audioForEncoder] one frame at a time, for a caller that pushes frames rather
 * than handing over a flow: `AudioEncoder.encode` and the flow above both use it (#198).
 *
 * Each call answers the frames to encode, in order. The caller owns them and must close every one
 * it does not hand to the encoder; [deliverAll] does that.
 */
internal class AudioEncoderInput(
    private val sampleFormat: SampleFormat,
    private val sampleRate: Int,
    private val channels: Int,
    private val frameSize: Int,
    private val channelLayoutMask: Long?,
) : AutoCloseable {
    private val target = AudioSpec(sampleRate, channels, sampleFormat, channelLayoutMask)
    private var resampler: Resampler? = null
    private val blocks = if (frameSize > 0) AudioBlocks(target, frameSize) else null

    /**
     * The frames to encode for [frame]: first what an old converter still held, then [frame] or
     * its conversion, in blocks of the encoder's size. Takes [frame] on every path, a failure included.
     */
    fun accept(frame: Frame): List<Frame> {
        val converted = convert(frame)
        return if (blocks == null) converted else cut(converted, blocks::push)
    }

    /** What the current converter still holds, after which it is closed, and the last short block. */
    fun drain(): List<Frame> {
        val held = ArrayList<Frame>()
        try {
            retire(held)
        } catch (failure: Throwable) {
            held.forEach { it.close() }
            throw failure
        }
        return if (blocks == null) held else cut(held, blocks::push, blocks::drain)
    }

    /** What [push] and then [end] hand over for [frames], which are taken on every path. */
    private inline fun cut(frames: List<Frame>, push: (Frame, MutableList<Frame>) -> Unit, end: (MutableList<Frame>) -> Unit = {}): List<Frame> {
        val out = ArrayList<Frame>()
        try {
            deliverAll(frames) { push(it, out) }
            end(out)
        } catch (failure: Throwable) {
            out.forEach { it.close() }
            throw failure
        }
        return out
    }

    private fun convert(frame: Frame): List<Frame> {
        val out = ArrayList<Frame>(2)
        var taken = false
        try {
            val info = frame.info
            require(info.type == MediaType.Audio) { "this encoder encodes ${MediaType.Audio} and was given a ${info.type} frame" }
            val declaresNothing = info.sampleRate <= 0 || info.channelCount <= 0 || info.sampleFormat == SampleFormat.None
            // A layout that no mask describes is declared too, and is another one (#412).
            val undeclared = info.channelLayoutMask == null && info.channelLayout == null
            // Channels without names go over one by one. FFmpeg's usual names for them would mix them into other speakers.
            val mask = info.channelLayoutMask ?: channelLayoutMask.takeIf { undeclared && info.channelCount == channels }
            val source = AudioSpec(info.sampleRate, info.channelCount, info.sampleFormat, mask, info.channelLayout)
            val sameLayout = undeclared || channelLayoutMask == null || info.channelLayoutMask == channelLayoutMask
            val matches = info.sampleRate == sampleRate && info.channelCount == channels &&
                info.sampleFormat == sampleFormat && sameLayout
            if (declaresNothing || matches) {
                // The samples an earlier converter still holds came before this frame, and a
                // converter kept across a direct stretch would date what it converts next from
                // before the stretch.
                retire(out)
                out += frame
                taken = true
                return out
            }
            val current = resampler?.takeIf { it.input == source } ?: run {
                retire(out)
                Resampler(source, target).also { resampler = it }
            }
            val converted = current.convert(frame)
            frame.close()
            taken = true
            if (converted != null) out += converted
            return out
        } catch (failure: Throwable) {
            if (!taken) frame.close()
            out.forEach { if (it !== frame) it.close() }
            throw failure
        }
    }

    private fun retire(out: MutableList<Frame>) {
        val done = resampler ?: return
        while (true) out += done.flush() ?: break
        done.close()
        resampler = null
    }

    override fun close() {
        resampler?.close()
        resampler = null
        blocks?.close()
    }
}

/**
 * Cuts frames of [spec] into blocks of exactly [size] samples, as FFmpeg's command line does for AAC,
 * MP3, Opus and AC-3: an encoder refuses a longer block, and takes a shorter one for the last. Each
 * block has the time of its first sample, so a gap in the input stays a gap (#373).
 */
private class AudioBlocks(private val spec: AudioSpec, private val size: Int) : AutoCloseable {
    private val timeBase = Rational(1, spec.sampleRate)

    /** A filter graph that does nothing, whose sink joins and cuts. Made for the first frame that needs it. It closes each output after the callback, so a copy leaves. */
    private var queue: FilterGraph? = null

    /** How many samples the queue holds. */
    private var held = 0

    /** Adds the blocks that [frame] completes to [out]. Takes [frame] on every path. */
    fun push(frame: Frame, out: MutableList<Frame>) {
        val count = try {
            frame.info.sampleCount
        } catch (failure: Throwable) {
            frame.close()
            throw failure
        }
        if (held == 0 && count == size) {
            out += frame
            return
        }
        // Counted in samples, so the time of a block that starts inside a frame is exact.
        val stamped = frame.use {
            val pts = if (it.info.pts == FrameInfo.NOPTS) FrameInfo.NOPTS else rescaleQ(it.info.pts, it.info.timeBase, timeBase)
            it.copyAt(pts, timeBase)
        }
        val queue = try {
            queue ?: open().also { queue = it }
        } catch (failure: Throwable) {
            stamped.close()
            throw failure
        }
        queue.feedFrame(stamped) { out += it.copy() }
        held = (held + count) % size
    }

    /** Adds the last block, which is shorter than the others, to [out]. */
    fun drain(out: MutableList<Frame>) {
        if (held > 0) queue?.flushInto { out += it.copy() }
        held = 0
        close()
    }

    private fun open(): FilterGraph {
        val graph = FilterGraph.buildAudio(
            description = "anull",
            sampleRate = spec.sampleRate,
            sampleFormat = spec.sampleFormat,
            channels = spec.channels,
            timeBase = timeBase,
            channelLayoutMask = spec.channelLayoutMask,
        )
        try {
            graph.setOutputFrameSize(size)
        } catch (failure: Throwable) {
            graph.close()
            throw failure
        }
        return graph
    }

    override fun close() {
        queue?.close()
        queue = null
    }
}

/** Runs [block], which goes before [frame] is handed on, and closes [frame] when it throws. */
internal inline fun closingOnFailure(frame: Frame, block: () -> Unit) {
    try {
        block()
    } catch (failure: Throwable) {
        frame.close()
        throw failure
    }
}

/**
 * Hands each of [frames] to [deliver] in order. When [deliver] throws, the frames not yet handed
 * over are closed; the one it was given is its own.
 */
internal inline fun deliverAll(frames: List<Frame>, deliver: (Frame) -> Unit) {
    var next = 0
    try {
        while (next < frames.size) deliver(frames[next++])
    } finally {
        while (next < frames.size) frames[next++].close()
    }
}
