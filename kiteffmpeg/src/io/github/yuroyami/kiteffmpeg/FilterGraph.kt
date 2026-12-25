package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.AudioStep
import io.github.yuroyami.kiteffmpeg.dsl.FilterChain
import io.github.yuroyami.kiteffmpeg.dsl.VideoStep
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.isActive
import kotlin.coroutines.cancellation.CancellationException

/** Per-input description for [FilterGraph.buildVideoMulti]. */
public class VideoInput(
    /** The width of the frames in pixels. */
    public val width: Int,
    /** The height of the frames in pixels. */
    public val height: Int,
    /** The pixel format of the frames. */
    public val pixelFormat: PixelFormat,
    /** The unit that the graph counts the timestamps of this input in. A frame with another [Frame.timeBase] is converted. */
    public val timeBase: Rational,
    /**
     * Pictures a second, as a statement for the filters that ask for it, and for the rate that comes out. It moves no frame:
     * the timestamps alone say when a picture shows.
     */
    public val frameRate: Rational,
    /** The width of one pixel over its height. 1:1 is a square. */
    public val sampleAspectRatio: Rational = Rational(1, 1),
    /**
     * The colour the frames of this input carry (#281), read as the `inputColor` parameter of
     * [FilterGraph.buildVideo] is, which says why. The default declares nothing.
     */
    public val color: ColorInfo = ColorInfo(),
) {
    /** The constructor before [color] existed, kept for binary compatibility. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public constructor(
        width: Int,
        height: Int,
        pixelFormat: PixelFormat,
        timeBase: Rational,
        frameRate: Rational,
        sampleAspectRatio: Rational = Rational(1, 1),
    ) : this(width, height, pixelFormat, timeBase, frameRate, sampleAspectRatio, ColorInfo())

    /** The copy before [color] existed, kept for binary compatibility. It keeps [color]. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        width: Int = this.width,
        height: Int = this.height,
        pixelFormat: PixelFormat = this.pixelFormat,
        timeBase: Rational = this.timeBase,
        frameRate: Rational = this.frameRate,
        sampleAspectRatio: Rational = this.sampleAspectRatio,
    ): VideoInput = VideoInput(width, height, pixelFormat, timeBase, frameRate, sampleAspectRatio, color)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VideoInput) return false
        return width == other.width &&
            height == other.height &&
            pixelFormat == other.pixelFormat &&
            timeBase == other.timeBase &&
            frameRate == other.frameRate &&
            sampleAspectRatio == other.sampleAspectRatio &&
            color == other.color
    }

    override fun hashCode(): Int {
        var result = width.hashCode()
        result = 31 * result + height.hashCode()
        result = 31 * result + pixelFormat.hashCode()
        result = 31 * result + timeBase.hashCode()
        result = 31 * result + frameRate.hashCode()
        result = 31 * result + sampleAspectRatio.hashCode()
        result = 31 * result + color.hashCode()
        return result
    }

    override fun toString(): String =
        "VideoInput(width=$width, height=$height, pixelFormat=$pixelFormat, timeBase=$timeBase, frameRate=$frameRate, sampleAspectRatio=$sampleAspectRatio, color=$color)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        width: Int = this.width,
        height: Int = this.height,
        pixelFormat: PixelFormat = this.pixelFormat,
        timeBase: Rational = this.timeBase,
        frameRate: Rational = this.frameRate,
        sampleAspectRatio: Rational = this.sampleAspectRatio,
        color: ColorInfo = this.color,
    ): VideoInput = VideoInput(width, height, pixelFormat, timeBase, frameRate, sampleAspectRatio, color)

    /** Makes an input from what a stream declares. */
    public companion object {
        /**
         * The input for the software-decoded frames of [stream]: their size, pixel format, clock, rate, pixel
         * shape and colour. A stream with an unknown rate counts as 25 pictures a second. When the
         * decoder gives something else, as after a change of size, build the graph from the
         * [FrameInfo] of a frame instead.
         *
         * @throws IllegalArgumentException when [stream] is not a video stream
         */
        @Throws(IllegalArgumentException::class)
        public fun of(stream: StreamInfo): VideoInput {
            val video = requireNotNull(stream.video) { "stream ${stream.index} is not a video stream" }
            return VideoInput(
                video.width, video.height, stream.decodedPixelFormat(video), stream.timeBase, stream.frameRateOr25,
                video.sampleAspectRatio, video.color,
            )
        }

        /** The decoders of VP8 and VP9 add the alpha that a WebM keeps beside the picture. */
        private fun StreamInfo.decodedPixelFormat(video: VideoStreamInfo): PixelFormat =
            if (video.hasAlpha && (codec == CodecId.Vp8 || codec == CodecId.Vp9) && video.pixelFormat == PixelFormat.Yuv420p) {
                PixelFormat("yuva420p")
            } else {
                video.pixelFormat
            }
    }
}

/** Per-input description for [FilterGraph.buildAudioMulti]. */
public class AudioInput(
    /** Samples a second, for each channel. */
    public val sampleRate: Int,
    /** The sample format of the frames. */
    public val sampleFormat: SampleFormat,
    /** How many channels the frames have. */
    public val channels: Int,
    /** The unit that the timestamps of the frames count in, for most sound 1 over [sampleRate]. */
    public val timeBase: Rational,
    /**
     * Which speaker each channel belongs to, as an FFmpeg channel mask, such as a decoded frame's
     * [FrameInfo.channelLayoutMask]. Null means FFmpeg's default layout for [channels]. A frame
     * whose layout differs from the declared one is refused by the graph.
     */
    public val channelLayoutMask: Long? = null,
    /**
     * The layout as FFmpeg writes it, such as a decoded frame's [FrameInfo.channelLayout]. It can name
     * channels in any order, which [channelLayoutMask] cannot, and is used instead of it.
     */
    public val channelLayout: String? = null,
) {
    @Deprecated("Kept for callers compiled before channelLayout existed.", level = DeprecationLevel.HIDDEN)
    public constructor(
        sampleRate: Int,
        sampleFormat: SampleFormat,
        channels: Int,
        timeBase: Rational,
        channelLayoutMask: Long? = null,
    ) : this(sampleRate, sampleFormat, channels, timeBase, channelLayoutMask, null)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioInput) return false
        return sampleRate == other.sampleRate &&
            sampleFormat == other.sampleFormat &&
            channels == other.channels &&
            timeBase == other.timeBase &&
            channelLayoutMask == other.channelLayoutMask &&
            channelLayout == other.channelLayout
    }

    override fun hashCode(): Int {
        var result = sampleRate.hashCode()
        result = 31 * result + sampleFormat.hashCode()
        result = 31 * result + channels.hashCode()
        result = 31 * result + timeBase.hashCode()
        result = 31 * result + channelLayoutMask.hashCode()
        result = 31 * result + channelLayout.hashCode()
        return result
    }

    override fun toString(): String =
        "AudioInput(sampleRate=$sampleRate, sampleFormat=$sampleFormat, channels=$channels, timeBase=$timeBase, channelLayoutMask=$channelLayoutMask, channelLayout=$channelLayout)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        sampleRate: Int = this.sampleRate,
        sampleFormat: SampleFormat = this.sampleFormat,
        channels: Int = this.channels,
        timeBase: Rational = this.timeBase,
        channelLayoutMask: Long? = this.channelLayoutMask,
        channelLayout: String? = this.channelLayout,
    ): AudioInput = AudioInput(sampleRate, sampleFormat, channels, timeBase, channelLayoutMask, channelLayout)

    @Deprecated("Kept for callers compiled before channelLayout existed.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        sampleRate: Int = this.sampleRate,
        sampleFormat: SampleFormat = this.sampleFormat,
        channels: Int = this.channels,
        timeBase: Rational = this.timeBase,
        channelLayoutMask: Long? = this.channelLayoutMask,
    ): AudioInput = AudioInput(sampleRate, sampleFormat, channels, timeBase, channelLayoutMask, channelLayout)

    /** Makes an input from what a stream declares. */
    public companion object {
        /**
         * The input for the decoded frames of [stream]: their rate, sample format, channels and layout, and
         * their clock. When the decoder gives something else, build the graph from the [FrameInfo] of a
         * frame instead.
         *
         * @throws IllegalArgumentException when [stream] is not an audio stream
         */
        @Throws(IllegalArgumentException::class)
        public fun of(stream: StreamInfo): AudioInput {
            val audio = requireNotNull(stream.audio) { "stream ${stream.index} is not an audio stream" }
            return AudioInput(
                audio.sampleRate, audio.sampleFormat, audio.channels, stream.timeBase, audio.channelLayoutMask, audio.channelLayout,
            )
        }
    }
}

/** What a [FilterGraph.feedInput] or [FilterGraph.flushInput] call produced, and what the graph needs next. */
public sealed interface FeedResult {
    /** How many frames the call handed to its callback. */
    public val produced: Int

    /** The graph can take more on any input. A graph with one input always answers this. */
    public data class Ready(override val produced: Int) : FeedResult

    /**
     * The graph cannot produce more until input [index] gets a frame or a flush: a filter with
     * several inputs, such as `overlay` or `amix`, waits for every one of them. A frame the graph
     * could not take yet stays with it and goes in first on the next call for its input.
     *
     * @property index the input that comes next, counted from 0
     */
    public data class NeedsInput(val index: Int, override val produced: Int) : FeedResult
}

/**
 * A compiled `libavfilter` graph. Build with [FilterGraph.buildVideo] / [FilterGraph.buildAudio]
 * (single input) or [buildVideoMulti] / [buildAudioMulti] (N inputs: overlay, amix, …).
 * Feed frames through [process] (single input) or [feedInput] (any input). Close it when done.
 * [feedInput] and [flushInput] answer with a [FeedResult], which names the input a graph with several
 * inputs waits for.
 *
 * A graph is single-shot: once EOF has been flushed through it, it cannot accept more frames.
 * [process] closes the graph itself when its returned flow terminates; push-style users call
 * [close] (idempotent) when finished.
 *
 * Multi-input descriptions reference pads by label: inputs are `[in0]`…`[inN-1]`, the output is
 * `[out]`, e.g. `"[in0][in1]overlay=10:10[out]"` or `"[in0][in1]amix=inputs=2[out]"`.
 */
public class FilterGraph internal constructor(
    private val backend: FilterBackend,
    /** What the timestamps of each input count in, or empty when nothing says so. */
    private val clocks: List<Rational> = emptyList(),
) : AutoCloseable {

    /**
     * Serializes every native call on this graph against every other and against [close]. A
     * caller's callback never runs under it: output is taken under the lock one owned frame at a
     * time and handed over after the lock is released, so a callback that waits on another thread,
     * which itself needs this graph, cannot stop both.
     */
    private val lock = SynchronizedObject()
    private var closed = false
    private var spent = false
    private var freed = false

    /**
     * Operations in progress right now. Each call holds one from its start to its end, across the
     * callbacks and suspending emits where it cannot hold [lock], so a [close] from another thread
     * or from a callback marks the graph closed and the last operation frees it on its way out.
     */
    private var operations = 0

    /**
     * Per input, what it would not take yet, oldest first: frames, and a null for its flush. All of
     * it goes in before anything newer for the same input.
     */
    private val waiting = Array(backend.inputCount) { ArrayDeque<Frame?>() }

    /** Inputs whose flush was asked for. They take no more frames. */
    private val flushed = BooleanArray(backend.inputCount)

    /** Number of buffersrc inputs this graph was built with. */
    public val inputCount: Int get() = backend.inputCount

    /** Time-base of frames leaving the graph. Filters like `fps`/`atempo` may change it. */
    public val outputTimeBase: Rational get() = backend.outputTimeBase

    /**
     * How many pictures a second leave the graph, as its filters state it: 10 behind `fps=10`, twice the rate of the input behind
     * `yadif=1`. An encoder of those pictures takes it as its [VideoEncoderSpec.frameRate]. Null for sound, and where filters
     * join inputs of several rates. An input that states no rate counts as 30 pictures a second.
     */
    public val outputFrameRate: Rational? get() = backend.outputFrameRate.takeIf { it.num > 0 && it.den > 0 }

    /**
     * Whether the graph gives nothing more, whatever it is fed: every input was flushed, or a filter such as `trim` or
     * `overlay=shortest=1` ended it. A caller that sees it can stop reading. Frames that come later are closed and count for nothing.
     */
    public val hasEnded: Boolean get() = synchronized(lock) { backend.hasEnded }

    private inline fun <R> operation(block: () -> R): R = synchronized(lock) {
        enter()
        try {
            block()
        } finally {
            leave()
        }
    }

    private fun requireUnspent() {
        check(!spent) { SPENT_MESSAGE }
    }

    /** Why a closed graph refuses: [process] closes the graph it spends, and that is the reason to name. */
    private fun closedMessage(): String = if (spent) SPENT_MESSAGE else "FilterGraph is closed"

    /**
     * Fixed-size sample chunking for the buffersink (audio graphs only). Encoders such as AAC
     * accept exactly `frameSize` samples per call; setting this makes the graph emit that.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun setOutputFrameSize(samples: Int) {
        require(samples > 0) { "frame size must be positive" }
        operation { backend.setOutputFrameSize(samples) }
    }

    /**
     * Push one frame into input [index]; each output frame is handed to [onOutput] as it comes out,
     * before the graph is asked for the next one. Closes [frame] (the graph keeps its own
     * reference). Output frames are valid only for the duration of the callback; [Frame.copy] to
     * keep one.
     *
     * [onOutput] runs with this graph's lock released, so it may call back into the graph. Two
     * things it can do end the call: throw, and the throw comes out of this call, or [close] the
     * graph, and the call returns without asking the graph for anything more. Either one stops a
     * filter that never stops producing, such as `tpad=stop=-1` once its input has ended.
     *
     * A filter such as `trim` can end the graph by itself, once it has all it wants. [hasEnded] says so, and the graph then
     * drops the frames that come later, as the `ffmpeg` command does.
     *
     * @return how many frames came out, and whether the graph now waits for a particular input
     * @throws IllegalStateException when input [index] was flushed
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun feedInput(index: Int, frame: Frame, onOutput: (Frame) -> Unit): FeedResult {
        try {
            synchronized(lock) {
                enter()
                try {
                    requireUnspent()
                    requireInput(index)
                    check(!flushed[index]) { flushedMessage(index) }
                } catch (failure: Throwable) {
                    leave()
                    throw failure
                }
            }
        } catch (failure: Throwable) {
            frame.close()
            throw failure
        }
        val call = Call(index, frame, endsOnClose = true)
        try {
            pump(call) { out -> out.use(onOutput) }
            return finish(call)
        } finally {
            frame.close()
            synchronized(lock) { leave() }
        }
    }

    /**
     * Signal EOF on input [index] and hand over whatever the graph can produce, one frame at a
     * time as for [feedInput]. Filters like `overlay` emit their final frames only once every input
     * is flushed. Flush every input, in any order. The last call delivers the remaining frames.
     *
     * [onOutput] runs with this graph's lock released, and can end the call, as for [feedInput].
     *
     * @return how many frames came out, and whether the graph now waits for a particular input
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun flushInput(index: Int, onOutput: (Frame) -> Unit): FeedResult {
        synchronized(lock) {
            enter()
            try {
                requireUnspent()
                requireInput(index)
                // A second flush of the same input adds nothing.
                if (!flushed[index]) {
                    flushed[index] = true
                    waiting[index].addLast(null)
                }
            } catch (failure: Throwable) {
                leave()
                throw failure
            }
        }
        val call = Call(index, frame = null, endsOnClose = true)
        try {
            pump(call) { out -> out.use(onOutput) }
            return finish(call)
        } finally {
            synchronized(lock) { leave() }
        }
    }

    /**
     * [feedInput] and [flushInput] for a coroutine: [onOutput] may suspend, and the graph makes no further frame until it
     * returned. So a graph that never ends, such as one with a `color` source, holds one frame and not all of them, and a
     * cancel of the coroutine stops it.
     *
     * @param frame the next frame of input [index], which this closes, or null at the end of that input
     * @param onOutput receives each output frame, and has to close it
     * @return how many frames came out, and whether the graph now waits for a particular input
     * @throws IllegalStateException when input [index] was flushed and [frame] is not null
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun feed(index: Int, frame: Frame?, onOutput: suspend (Frame) -> Unit): FeedResult {
        try {
            synchronized(lock) {
                enter()
                try {
                    requireUnspent()
                    requireInput(index)
                    if (frame != null) {
                        check(!flushed[index]) { flushedMessage(index) }
                    } else if (!flushed[index]) {
                        flushed[index] = true
                        waiting[index].addLast(null)
                    }
                } catch (failure: Throwable) {
                    leave()
                    throw failure
                }
            }
        } catch (failure: Throwable) {
            frame?.close()
            throw failure
        }
        val call = Call(index, frame, endsOnClose = true)
        try {
            pump(call) { out ->
                val context = currentCoroutineContext()
                if (!context.isActive) {
                    out.close()
                    context.ensureActive()
                }
                onOutput(out)
            }
            return finish(call)
        } finally {
            frame?.close()
            synchronized(lock) { leave() }
        }
    }

    private fun requireInput(index: Int) {
        require(index in 0 until backend.inputCount) {
            "Input $index out of range (graph has ${backend.inputCount} inputs)"
        }
    }

    private fun flushedMessage(index: Int) = "Input $index is flushed and takes no more frames."

    /** Starts an operation, under [lock]. */
    private fun enter() {
        check(!closed) { closedMessage() }
        operations++
    }

    /** Ends an operation, under [lock]; the last one out of a closed graph frees it. */
    private fun leave() {
        operations--
        if (closed && operations == 0) freeNow()
    }

    /**
     * One call's work on input [index]: what the input has waiting goes in first, oldest first,
     * then [frame] when there is one, and then the graph is asked for output until it has none.
     */
    private class Call(val index: Int, var frame: Frame?, val endsOnClose: Boolean) {
        /** False once everything went in, or the input would not take it and it waits. */
        var sending = true
        var produced = 0
    }

    /**
     * Runs [call] to its end, handing each output frame to [handOver] with [lock] released before
     * the graph is asked for the next. The lock is held for one send or one receive at a time, so
     * a frame the graph makes is never held back behind the ones it makes after it, and nothing
     * here runs without end inside the lock (#141). The operation ledger, not the lock, is what
     * keeps a [close] in between from freeing the graph under the call.
     */
    private inline fun pump(call: Call, handOver: (Frame) -> Unit) {
        while (true) {
            val out = synchronized(lock) { step(call) } ?: return
            call.produced++
            handOver(out)
        }
    }

    /** What [call] produced, and the input the graph waits for unless the call ended it. */
    private fun finish(call: Call): FeedResult = synchronized(lock) {
        if (closed) FeedResult.Ready(call.produced) else resultOf(call.produced)
    }

    /**
     * Under [lock]: sends what [call] still has to send, and returns the next output frame, owned
     * by the caller, or null when the call is over. A send the input will not take is made again
     * after an output frame, handed over first, makes room. When the input will not take it and
     * the graph has nothing to give, a graph with several inputs waits for another one, which
     * [resultOf] names, and the frame waits with its input. A graph with one input has no other
     * input to wait for, so that is an error.
     */
    private fun step(call: Call): Frame? {
        if (call.endsOnClose && closed) return null
        val queue = waiting[call.index]
        if (backend.hasEnded) {
            // Its sink would not ask for these any more, and the graph would hold every one of them.
            queue.forEach { it?.close() }
            queue.clear()
            return null
        }
        while (call.sending) {
            val queued = queue.isNotEmpty()
            val next = if (queued) {
                queue.first()
            } else {
                val own = call.frame
                if (own == null) {
                    call.sending = false
                    break
                }
                // A flush from another thread can land between two steps of this call.
                check(!flushed[call.index]) { flushedMessage(call.index) }
                own
            }
            // An input already at its end is done, not broken. A filter such as `trim` ends it once it has all it
            // wants, and what comes later is dropped, as FFmpeg's own command line does.
            val rc = sendOnItsClock(call.index, next).let { rc -> if (backend.isEof(rc)) 0 else rc }
            if (rc >= 0) {
                if (queued) queue.removeFirst()?.close() else call.frame = null
                continue
            }
            if (!backend.isAgain(rc)) throw FFmpegException(backend.error(rc))
            backend.receive()?.let { return it }
            if (backend.inputCount < 2) {
                throw FFmpegException(
                    FFmpegError.Internal(
                        "Filter graph input ${call.index} would not take a frame and produced nothing. The " +
                            "graph has no other input to wait for, so it can never take this frame.",
                    ),
                )
            }
            call.frame?.let { queue.addLast(it.copy()) }
            call.frame = null
            call.sending = false
        }
        return backend.receive()
    }

    /** Sends [frame] with its time and its length on the clock of input [index]. A graph reads both as counts of that clock. */
    private fun sendOnItsClock(index: Int, frame: Frame?): Int {
        val clock = clocks.getOrNull(index)
        val own = frame?.info?.timeBase
        if (frame == null || own == null || clock == null || own.num <= 0 || own.den <= 0 || own.num.toLong() * clock.den == clock.num.toLong() * own.den) {
            return backend.send(index, frame)
        }
        return frame.copy().use { copy ->
            val info = frame.info
            copy.setTimes(if (info.hasPts) rescaleQ(info.pts, own, clock) else info.pts, rescaleQ(info.duration, own, clock))
            backend.send(index, copy)
        }
    }

    /**
     * [produced], and the input the graph now waits for: the one it asked most often for a frame
     * it did not have, which is how FFmpeg's own command line chose its next input. A graph with
     * one input has nothing to choose between.
     */
    private fun resultOf(produced: Int): FeedResult {
        if (backend.inputCount < 2 || backend.hasEnded) return FeedResult.Ready(produced)
        var wanted = -1
        var most = 0
        for (i in 0 until backend.inputCount) {
            val requests = backend.failedRequests(i)
            if (requests > most) {
                most = requests
                wanted = i
            }
        }
        return if (wanted < 0) FeedResult.Ready(produced) else FeedResult.NeedsInput(wanted, produced)
    }

    /** Single-input convenience used by Transcoder. */
    internal fun feedFrame(frame: Frame, onOutput: (Frame) -> Unit) {
        feedInput(0, frame, onOutput)
    }

    /** Flush every input, then drain. After this the graph cannot accept more frames. */
    internal fun flushInto(onOutput: (Frame) -> Unit) {
        for (i in 0 until backend.inputCount) flushInput(i, onOutput)
    }

    /**
     * Drive [input] through the graph (single-input graphs only), emitting each processed frame
     * owned by the collector as it comes out, before the graph is asked for the next one. Closes
     * every input frame once consumed.
     *
     * The collector ends it the way it ends any flow: `take`, `first` or cancelling its coroutine.
     * Cancellation is checked before each frame is emitted, so a collector that never suspends
     * still stops a filter that never stops producing, such as `tpad=stop=-1` once its input has
     * ended; the frame the check stops is closed, never stranded.
     *
     * One shot: the graph takes [input] to its end, or until a filter such as `trim` wants no more, and is closed when the flow ends, because a
     * graph that has seen its end of stream cannot take more. A second call, a second collection
     * of the returned flow, or a [feedInput] after it, fails with [IllegalStateException] naming
     * the graph as spent. A second collection fails before it reads [input], and leaves a first
     * one that is still running untouched. Build a new graph for another stream.
     *
     * @see Frame for the ownership rule every emitted frame is subject to
     */
    @Throws(IllegalStateException::class)
    public fun process(input: Flow<Frame>): Flow<Frame> {
        synchronized(lock) {
            requireUnspent()
            check(!closed) { "FilterGraph is closed" }
            check(backend.inputCount == 1) { "process() drives single-input graphs; use feedInput for multi-input" }
            spent = true
        }
        return ProcessFlow(input)
    }

    /**
     * Implements [Flow] directly rather than through the `flow` builder, as `bufferFrames` does:
     * the builder's `emit` checks for cancellation before it passes the value on, so a frame taken
     * from the graph could be refused there and reach no one (#115). Here the frame stays ours
     * until the collector's own `emit` is called with it.
     */
    private inner class ProcessFlow(private val input: Flow<Frame>) : Flow<Frame> {
        /** Set by the one collection this flow allows, under [lock]. */
        private var collected = false

        override suspend fun collect(collector: FlowCollector<Frame>) {
            // The ledger without the lock across emits: a lock held across a suspension is a
            // deadlock waiting for a dispatcher. The ledger is what keeps a concurrent close from
            // freeing the graph mid-collection; the free waits for the finally below.
            //
            // One collection, claimed here before the input is read: a second one, even one that
            // starts while the first is suspended, drove the same graph, flushed it at its own end
            // and closed it under the first (#22). It fails before it touches the graph.
            synchronized(lock) {
                check(!collected) { SPENT_MESSAGE }
                enter()
                collected = true
            }
            try {
                // It ends the read of the input once the graph has ended, and emits nothing itself.
                input.transformWhile<Frame, Unit> { frame ->
                    try {
                        // One input: a frame it will not take is an error, never a wait.
                        pump(Call(0, frame, endsOnClose = false)) { out -> collector.handOver(out) }
                    } finally {
                        frame.close()
                    }
                    !hasEnded
                }.collect()
                synchronized(lock) {
                    flushed[0] = true
                    waiting[0].addLast(null)
                }
                pump(Call(0, frame = null, endsOnClose = false)) { out -> collector.handOver(out) }
            } finally {
                synchronized(lock) {
                    closed = true
                    leave()
                }
            }
        }
    }

    /**
     * Emits [out], owned by the collector, unless the collector's coroutine is cancelled, which
     * closes it instead. A frame that reached emit is the collector's even when emit then throws:
     * `first` and `take` end a flow by throwing out of emit after the value was delivered.
     */
    private suspend fun FlowCollector<Frame>.handOver(out: Frame) {
        val context = currentCoroutineContext()
        if (!context.isActive) {
            out.close()
            context.ensureActive()
        }
        emit(out)
    }

    override fun close() {
        synchronized(lock) {
            if (closed && freed) return
            closed = true
            if (operations == 0) freeNow()
        }
    }

    /** The one place the graph is freed. Only under [lock], only once. */
    private fun freeNow() {
        if (freed) return
        freed = true
        for (queue in waiting) {
            queue.forEach { it?.close() }
            queue.clear()
        }
        backend.free()
    }

    /** Builds graphs. */
    public companion object {
        /**
         * Builds a single-input video graph from [description], for input frames of the given shape.
         *
         * @param description filter chain, e.g. `scale=1280:720,hue=s=1.2,format=yuv420p`
         * @param width  input frame width
         * @param height input frame height
         * @param pixelFormat input pixel format (e.g. [PixelFormat.Yuv420p])
         * @param timeBase pts time-base of input frames
         * @param frameRate frame rate of input, used by `setpts`/`fps`-style filters
         * @param sampleAspectRatio SAR of input frames; default 1:1 for square pixels
         */
        @Throws(FFmpegException::class)
        public fun buildVideo(
            description: String,
            width: Int,
            height: Int,
            pixelFormat: PixelFormat,
            timeBase: Rational,
            frameRate: Rational,
            sampleAspectRatio: Rational = Rational(1, 1),
        ): FilterGraph = FilterGraph(
            withLoggedReason {
                buildVideoBackend(description.forCArgument(), width, height, pixelFormat, timeBase, frameRate, sampleAspectRatio)
            },
            listOf(timeBase),
        )

        /**
         * [buildVideo] for frames that carry [inputColor] (#281).
         *
         * FFmpeg compares the colour tags of each frame with what the graph declared for its
         * input, so the declaration must say what the frames carry. Without it, a filter that
         * converts, such as `scale`, takes FFmpeg's default matrix and range for an unknown input,
         * and the output loses the frames' own.
         *
         * The graph reads the matrix and the range that [inputColor] declares
         * ([ColorInfo.matrixSpecified] and [ColorInfo.rangeSpecified]), its chroma location and its
         * alpha mode. A guessed matrix or range counts as undeclared. The usual argument is the
         * colour of a decoded frame, [FrameInfo.color], and FFmpeg then logs no warning about frames
         * that changed. A [ColorInfo] built by hand must set those two flags, or it declares no
         * matrix and no range.
         *
         * @param inputColor the colour the input frames carry
         */
        @Throws(FFmpegException::class)
        public fun buildVideo(
            description: String,
            width: Int,
            height: Int,
            pixelFormat: PixelFormat,
            timeBase: Rational,
            frameRate: Rational,
            sampleAspectRatio: Rational = Rational(1, 1),
            inputColor: ColorInfo,
        ): FilterGraph = buildVideo(
            description, width, height, pixelFormat, timeBase, frameRate, sampleAspectRatio, GraphColor.of(inputColor),
        )

        /**
         * [buildVideo] for the frames of [input], which [VideoInput.of] reads from a stream. [description]
         * is a plain chain, without the labels of [buildVideoMulti].
         */
        @Throws(FFmpegException::class)
        public fun buildVideo(description: String, input: VideoInput): FilterGraph = buildVideo(
            description, input.width, input.height, input.pixelFormat, input.timeBase, input.frameRate,
            input.sampleAspectRatio, input.color,
        )

        /** [buildVideo] for frames that declare [color], as a transcode's graph knows it (#214). */
        @Throws(FFmpegException::class)
        internal fun buildVideo(
            description: String,
            width: Int,
            height: Int,
            pixelFormat: PixelFormat,
            timeBase: Rational,
            frameRate: Rational,
            sampleAspectRatio: Rational,
            color: GraphColor,
        ): FilterGraph = FilterGraph(
            withLoggedReason {
                buildVideoBackend(description.forCArgument(), width, height, pixelFormat, timeBase, frameRate, sampleAspectRatio, color)
            },
            listOf(timeBase),
        )

        /**
         * Build a single-input audio graph. When the `output*` parameters are given, the output
         * of [description] goes through a conversion of the graph's own, so emitted frames arrive
         * encoder-ready (resampled / reformatted / remixed inside the graph). That holds for every
         * description that FFmpeg accepts, with or without the labels `[in]` and `[out]`. Leave the
         * parameters out for no conversion.
         *
         * @param description filter chain, e.g. `volume=0.5,atempo=1.25`. Empty or `anull`
         *                    means passthrough.
         * @param sampleRate input sample rate
         * @param sampleFormat input sample format (decoder output, e.g. fltp)
         * @param channels input channel count
         * @param timeBase pts time-base of input frames
         * @param channelLayoutMask which speaker each input channel belongs to, as an FFmpeg
         *                          channel mask; pass the decoded frame's
         *                          [FrameInfo.channelLayoutMask]. Null means FFmpeg's default
         *                          layout for [channels], and a frame with another layout, such as
         *                          5.1 with side surrounds, is refused by the graph.
         * @param outputChannelLayoutMask the exact layout the output is converted to, when
         *                                [outputChannels] alone is ambiguous. Its channel count
         *                                must equal [outputChannels].
         * @param channelLayout the input's layout as FFmpeg writes it, used instead of
         *                      [channelLayoutMask]; pass the decoded frame's [FrameInfo.channelLayout].
         *                      It can name channels in any order, which a mask cannot.
         */
        @Throws(FFmpegException::class)
        public fun buildAudio(
            description: String,
            sampleRate: Int,
            sampleFormat: SampleFormat,
            channels: Int,
            timeBase: Rational,
            outputSampleRate: Int = 0,
            outputSampleFormat: SampleFormat = SampleFormat.None,
            outputChannels: Int = 0,
            channelLayoutMask: Long? = null,
            outputChannelLayoutMask: Long? = null,
            channelLayout: String? = null,
        ): FilterGraph = FilterGraph(
            withLoggedReason {
                mixing(channelLayout) {
                    buildAudioBackend(
                        description.forCArgument(), sampleRate, sampleFormat, channels, timeBase, outputSampleRate, outputSampleFormat,
                        outputChannels, layoutText(channelLayout, channelLayoutMask), outputChannelLayoutMask,
                    )
                }
            },
            listOf(timeBase),
        )

        /** [buildAudio] for the frames of [input], which [AudioInput.of] reads from a stream. */
        @Throws(FFmpegException::class)
        public fun buildAudio(
            description: String,
            input: AudioInput,
            outputSampleRate: Int = 0,
            outputSampleFormat: SampleFormat = SampleFormat.None,
            outputChannels: Int = 0,
            outputChannelLayoutMask: Long? = null,
        ): FilterGraph = buildAudio(
            description, input.sampleRate, input.sampleFormat, input.channels, input.timeBase, outputSampleRate,
            outputSampleFormat, outputChannels, input.channelLayoutMask, outputChannelLayoutMask, input.channelLayout,
        )

        @Deprecated("Kept for callers compiled before channelLayout existed.", level = DeprecationLevel.HIDDEN)
        @Throws(FFmpegException::class)
        public fun buildAudio(
            description: String,
            sampleRate: Int,
            sampleFormat: SampleFormat,
            channels: Int,
            timeBase: Rational,
            outputSampleRate: Int = 0,
            outputSampleFormat: SampleFormat = SampleFormat.None,
            outputChannels: Int = 0,
            channelLayoutMask: Long? = null,
            outputChannelLayoutMask: Long? = null,
        ): FilterGraph = buildAudio(
            description, sampleRate, sampleFormat, channels, timeBase, outputSampleRate, outputSampleFormat,
            outputChannels, channelLayoutMask, outputChannelLayoutMask, null,
        )

        /**
         * N-input video graph for compositions. `"[in0][in1]overlay=W-w-10:H-h-10[out]"` puts
         * input 1 as a watermark in input 0's bottom-right corner. Each input declares the colour
         * of its frames in [VideoInput.color], read as the `inputColor` of [buildVideo] is.
         */
        @Throws(FFmpegException::class, IllegalArgumentException::class)
        public fun buildVideoMulti(description: String, inputs: List<VideoInput>): FilterGraph {
            require(inputs.isNotEmpty()) { "Need at least one input" }
            return FilterGraph(withLoggedReason { buildVideoMultiBackend(description.forCArgument(), inputs) }, inputs.map { it.timeBase })
        }

        /**
         * N-input audio graph. `"[in0][in1]amix=inputs=2:duration=longest[out]"` mixes two
         * tracks.
         *
         * The `output*` parameters say what the graph hands out, exactly as for [buildAudio].
         */
        @Throws(FFmpegException::class, IllegalArgumentException::class)
        public fun buildAudioMulti(
            description: String,
            inputs: List<AudioInput>,
            outputSampleRate: Int = 0,
            outputSampleFormat: SampleFormat = SampleFormat.None,
            outputChannels: Int = 0,
            outputChannelLayoutMask: Long? = null,
        ): FilterGraph {
            require(inputs.isNotEmpty()) { "Need at least one input" }
            return FilterGraph(
                withLoggedReason {
                    mixing(inputs.firstOrNull { it.channelLayout?.startsWith("ambisonic") == true }?.channelLayout) {
                        buildAudioMultiBackend(description.forCArgument(), inputs, outputSampleRate, outputSampleFormat, outputChannels, outputChannelLayoutMask)
                    }
                },
                inputs.map { it.timeBase },
            )
        }
    }
}

/** Runs [build] for a graph of sound in [layout], and says so when that is what FFmpeg cannot mix. */
private inline fun <T> mixing(layout: String?, build: () -> T): T = try {
    build()
} catch (failure: FFmpegException) {
    val error = mixFailure(failure.error, layout)
    throw if (error === failure.error) failure else FFmpegException(error, failure)
}

private const val SPENT_MESSAGE = "This FilterGraph is spent: process() took it to the end of its stream, and " +
    "a graph that has seen its end cannot take more. Build a new graph."

/** Writes the time and the length of this frame, which the caller owns, as counts of a clock that the frame does not note. */
internal expect fun Frame.setTimes(pts: Long, duration: Long)

/**
 * The native half of a [FilterGraph], one per backend: the graph's own calls and nothing that
 * decides anything. The orchestration above it is the same on every backend.
 */
internal interface FilterBackend {
    val inputCount: Int
    val outputTimeBase: Rational

    /** 0/1 when nothing states it. */
    val outputFrameRate: Rational get() = Rational(0, 1)
    fun setOutputFrameSize(samples: Int)

    /** Sends [frame] to input [index], or its end of stream when null; FFmpeg's return code. [frame] stays the caller's. */
    fun send(index: Int, frame: Frame?): Int

    /** The next output as a frame the caller owns, or null when the sink has nothing more for now, or for ever as [hasEnded] says. */
    fun receive(): Frame?

    /** Whether [receive] met the end of the sink. */
    val hasEnded: Boolean get() = false

    /** How often the graph asked input [index] for a frame it did not have, since its last frame. */
    fun failedRequests(index: Int): Int

    fun isAgain(rc: Int): Boolean
    fun isEof(rc: Int): Boolean
    fun error(rc: Int): FFmpegError

    /** Frees the graph and everything it holds. Called once, under the graph's lock. */
    fun free()
}

/** Why this backend builds no filter graph at all, or null where it builds them. */
internal expect val filterGraphRefusal: String?

@Throws(FFmpegException::class)
internal expect fun buildVideoBackend(
    description: String,
    width: Int,
    height: Int,
    pixelFormat: PixelFormat,
    timeBase: Rational,
    frameRate: Rational,
    sampleAspectRatio: Rational,
    color: GraphColor = GraphColor.Unknown,
): FilterBackend

/**
 * What a video graph's input declares beside its size and format, as FFmpeg's AVColorSpace, AVColorRange,
 * AVChromaLocation and AVAlphaMode (#214, #451). Only what the frames declare: an unknown value stays
 * unknown, so the graph never builds on a guess.
 */
internal data class GraphColor(val matrix: Int, val range: Int, val chroma: Int = 0, val alpha: Int = 0) {
    companion object {
        /** The unspecified value of each. */
        val Unknown: GraphColor = GraphColor(2, 0)

        fun of(color: ColorInfo): GraphColor {
            val declared = color.withoutGuesses()
            return GraphColor(
                matrix = declared.matrix.avValue,
                range = when {
                    !declared.rangeSpecified -> 0
                    declared.fullRange -> 2
                    else -> 1
                },
                chroma = declared.chromaLocation.avValue,
                alpha = declared.alphaMode.avValue,
            )
        }
    }
}

@Throws(FFmpegException::class)
internal expect fun buildAudioBackend(
    description: String,
    sampleRate: Int,
    sampleFormat: SampleFormat,
    channels: Int,
    timeBase: Rational,
    outputSampleRate: Int,
    outputSampleFormat: SampleFormat,
    outputChannels: Int,
    /** What [layoutText] made. */
    channelLayout: String,
    outputChannelLayoutMask: Long?,
): FilterBackend

@Throws(FFmpegException::class)
internal expect fun buildVideoMultiBackend(description: String, inputs: List<VideoInput>): FilterBackend

@Throws(FFmpegException::class)
internal expect fun buildAudioMultiBackend(
    description: String,
    inputs: List<AudioInput>,
    outputSampleRate: Int,
    outputSampleFormat: SampleFormat,
    outputChannels: Int,
    outputChannelLayoutMask: Long?,
): FilterBackend

/**
 * Builds a video graph from a typed [FilterChain], refusing before FFmpeg is asked to parse
 * anything when this build lacks one of the chain's filters.
 *
 * The refusal is [FilterChain.requireAvailable]'s: one [FFmpegError.FilterNotFound] naming every
 * missing filter. Ask [FilterChain.missingFilters] first if you would rather branch than catch.
 *
 * An extension on the companion rather than a member of it, which keeps the string overloads the
 * one set of builders every backend implements.
 */
@Throws(FFmpegException::class, IllegalArgumentException::class)
public fun FilterGraph.Companion.buildVideo(
    chain: FilterChain<VideoStep>,
    width: Int,
    height: Int,
    pixelFormat: PixelFormat,
    timeBase: Rational,
    frameRate: Rational,
    sampleAspectRatio: Rational = Rational(1, 1),
): FilterGraph {
    chain.requireAvailable()
    return buildVideo(chain.compile(), width, height, pixelFormat, timeBase, frameRate, sampleAspectRatio)
}

/**
 * [buildVideo] from a typed [FilterChain] for frames that carry [inputColor], such as the
 * [FrameInfo.color] of a decoded frame. Without it, a step that converts, such as `scale`, takes
 * FFmpeg's default matrix and range. The text overload with the same parameter says what is read
 * from it, and what a [ColorInfo] built by hand must set.
 */
@Throws(FFmpegException::class, IllegalArgumentException::class)
public fun FilterGraph.Companion.buildVideo(
    chain: FilterChain<VideoStep>,
    width: Int,
    height: Int,
    pixelFormat: PixelFormat,
    timeBase: Rational,
    frameRate: Rational,
    sampleAspectRatio: Rational = Rational(1, 1),
    inputColor: ColorInfo,
): FilterGraph {
    chain.requireAvailable()
    return buildVideo(chain.compile(), width, height, pixelFormat, timeBase, frameRate, sampleAspectRatio, inputColor)
}

/** The audio half of [buildVideo]'s chain overload, with the same refusal. */
@Throws(FFmpegException::class, IllegalArgumentException::class)
public fun FilterGraph.Companion.buildAudio(
    chain: FilterChain<AudioStep>,
    sampleRate: Int,
    sampleFormat: SampleFormat,
    channels: Int,
    timeBase: Rational,
    outputSampleRate: Int = 0,
    outputSampleFormat: SampleFormat = SampleFormat.None,
    outputChannels: Int = 0,
    channelLayoutMask: Long? = null,
    outputChannelLayoutMask: Long? = null,
    channelLayout: String? = null,
): FilterGraph {
    chain.requireAvailable()
    return buildAudio(
        chain.compile(), sampleRate, sampleFormat, channels, timeBase,
        outputSampleRate, outputSampleFormat, outputChannels, channelLayoutMask, outputChannelLayoutMask, channelLayout,
    )
}

@Deprecated("Kept for callers compiled before channelLayout existed.", level = DeprecationLevel.HIDDEN)
@Throws(FFmpegException::class, IllegalArgumentException::class)
public fun FilterGraph.Companion.buildAudio(
    chain: FilterChain<AudioStep>,
    sampleRate: Int,
    sampleFormat: SampleFormat,
    channels: Int,
    timeBase: Rational,
    outputSampleRate: Int = 0,
    outputSampleFormat: SampleFormat = SampleFormat.None,
    outputChannels: Int = 0,
    channelLayoutMask: Long? = null,
    outputChannelLayoutMask: Long? = null,
): FilterGraph = buildAudio(
    chain, sampleRate, sampleFormat, channels, timeBase, outputSampleRate, outputSampleFormat,
    outputChannels, channelLayoutMask, outputChannelLayoutMask, null,
)

/**
 * [FilterGraph.Companion.buildVideoMulti] from a typed [FilterChain], with the refusal of [buildVideo]'s chain
 * overload. A [io.github.yuroyami.kiteffmpeg.dsl.Raw] step takes the inputs by their labels, and what follows it
 * works on the picture that it makes:
 *
 * ```kotlin
 * val chain = videoFilters { raw("[in0][in1]overlay=10:10"); hflip() }
 * ```
 */
@Throws(FFmpegException::class, IllegalArgumentException::class)
public fun FilterGraph.Companion.buildVideoMulti(chain: FilterChain<VideoStep>, inputs: List<VideoInput>): FilterGraph {
    chain.requireAvailable()
    return buildVideoMulti(chain.compile(), inputs)
}

/** The audio half of [buildVideoMulti]'s chain overload. The first step is a raw one, such as `[in0][in1]amix`. */
@Throws(FFmpegException::class, IllegalArgumentException::class)
public fun FilterGraph.Companion.buildAudioMulti(
    chain: FilterChain<AudioStep>,
    inputs: List<AudioInput>,
    outputSampleRate: Int = 0,
    outputSampleFormat: SampleFormat = SampleFormat.None,
    outputChannels: Int = 0,
    outputChannelLayoutMask: Long? = null,
): FilterGraph {
    chain.requireAvailable()
    return buildAudioMulti(chain.compile(), inputs, outputSampleRate, outputSampleFormat, outputChannels, outputChannelLayoutMask)
}
