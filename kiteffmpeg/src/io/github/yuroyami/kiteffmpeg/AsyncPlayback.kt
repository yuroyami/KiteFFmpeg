@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderSkip
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException

/**
 * Reads the packets of an [AsyncMediaSource]. It is the suspending form of [PacketReader]. A
 * source has one read position, so it has one open reader at a time.
 */
@KiteFFmpegLowLevelApi
public class AsyncPacketReader internal constructor(
    private val lane: AsyncLane,
    private val owner: AsyncMediaSource,
    private val reader: PacketReader,
) : AsyncCloseable {

    /** What the read that [read] with a count left behind gave. */
    private val ahead = ReadAhead<AsyncPacket>()

    internal val handle = AsyncHandle(lane, "AsyncPacketReader", touchesContainer = true) {
        dropAhead()
        reader.close()
    }

    init {
        // Made with the lane held. The source closes this reader before it closes itself.
        owner.input.reader = handle
    }

    /**
     * The next packet of the selected streams, or null at the end. The read may wait for the
     * byte source. The caller owns the packet and closes it.
     */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun read(): AsyncPacket? {
        handle.requireOpen()
        return lane.demux(owner.input, dispose = { it?.handle?.discard() }) {
            val waiting = ahead.take()
            if (waiting != null) waiting.getOrThrow() else readNext()
        }
    }

    private suspend fun readNext(): AsyncPacket? {
        val packet = lane.engine.readPacket(reader) ?: return null
        return lane.engine.immediate { owner.capturePacket(packet) }
    }

    /** Forgets the packet that was read ahead. Runs with the lane held. */
    private fun dropAhead() {
        ahead.take()?.getOrNull()?.handle?.discard()
    }

    /**
     * The next packets of the selected streams, at most [max] of them and in the order of [read]. The
     * caller owns each one and closes it. The list is empty only at the end.
     *
     * It may wait for the byte source for the first packet, and never for another one: it answers what
     * it has as soon as the next packet would wait. It also stops at a packet that announces a change,
     * such as [AsyncPacket.newStreams], so that a [reselect] takes effect on the packet after it.
     *
     * On the web this costs one turn of the event loop for the whole list, where [read] costs one for
     * each packet. The read that stopped the list goes on, and the next [read] takes its packet. Until
     * its bytes arrive the runtime is busy, as it is during a [read]. A [seek] cuts it short. So does
     * [close], and a source that is still used after that needs a seek first.
     *
     * On the JVM, Android and native the list holds one packet. A read that waits holds decoding up
     * there, so it must not go on behind the caller, and a call costs microseconds.
     *
     * A caller that is cancelled gets no packet, and the source is left as a cancelled [read] leaves it.
     *
     * @throws IllegalArgumentException when [max] is below 1.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun read(max: Int): List<AsyncPacket> {
        require(max >= 1) { "max must be at least 1, was $max" }
        handle.requireOpen()
        if (!lane.engine.codecWorkOffLane) return listOfNotNull(read())
        return lane.demuxAll(
            owner.input, max, ahead,
            dispose = { it.handle.discard() },
            goOn = { !it.changesContainer },
            call = ::readNext,
        )
    }

    /** Moves the read position. The parameters mean what they mean in [PacketReader.seek]. */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun seek(
        micros: Long,
        direction: SeekDirection = SeekDirection.Backward,
        notEarlierThan: Long? = null,
    ) {
        handle.requireOpen()
        // A read that waits for bytes is cut first, so the seek does not queue behind it (#284).
        if (owner.input.recovers && lane.busyWith(owner.input)) lane.cut(owner.input)
        lane.demux(owner.input, seeking = true) {
            lane.engine.immediate { dropAhead() }
            lane.engine.seek(reader, micros, direction, notEarlierThan)
            lane.engine.immediate { owner.refresh() }
        }
    }

    /** Whether [seekToByte] can work. See [PacketReader.canSeekToByte]. */
    public val canSeekToByte: Boolean get() = reader.canSeekToByte

    /** Moves the read position to a place in the file. See [PacketReader.seekToByte]. */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun seekToByte(position: Long) {
        handle.requireOpen()
        // Refused before the packets that were read ahead go, so that the next read gives them.
        checkByteSeek(position, canSeekToByte)
        if (owner.input.recovers && lane.busyWith(owner.input)) lane.cut(owner.input)
        lane.demux(owner.input, seeking = true) {
            lane.engine.immediate { dropAhead() }
            lane.engine.seekToByte(reader, position)
            lane.engine.immediate { owner.refresh() }
        }
    }

    /** Moves the read position back to the first byte (#253): FFmpeg's answer, negative when it cannot. */
    internal suspend fun rewindToFirstByte(): Int {
        handle.requireOpen()
        return lane.demux(owner.input, seeking = true) {
            lane.engine.immediate { dropAhead() }
            val rc = lane.engine.rewindToFirstByte(reader)
            lane.engine.immediate { owner.refresh() }
            rc
        }
    }

    /** Changes the streams this reader hands out. See [PacketReader.reselect]. */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun reselect(streams: List<StreamInfo>) {
        handle.requireOpen()
        lane.immediate {
            reader.reselect(streams)
            // A packet read ahead for a stream that is no longer wanted goes, unless it announces something.
            val waiting = ahead.peek() ?: return@immediate
            if (!waiting.changesContainer && streams.none { it.index == waiting.streamIndex }) dropAhead()
        }
    }

    /** Gives the read position back to the source. */
    @Throws(Exception::class)
    override suspend fun close() {
        // A read that went on behind the caller has nobody to give its packet to.
        if (lane.busyBehind(owner.input)) lane.cut(owner.input)
        handle.close()
    }
}

/**
 * One packet of an [AsyncMediaRuntime]. It is the suspending form of [Packet]. Every property
 * was read when the packet was made, so a getter never waits and never enters FFmpeg.
 */
@KiteFFmpegLowLevelApi
public class AsyncPacket internal constructor(private val lane: AsyncLane, internal val packet: Packet) : AsyncCloseable {

    // Read with the lane held, as the constructor runs there. The handle comes last, so a
    // failed read leaves nothing registered.
    private val capturedTimeBase: Rational = packet.timeBase
    private val capturedStreamIndex: Int = packet.streamIndex
    private val capturedPts: Long = packet.pts
    private val capturedDts: Long = packet.dts
    private val capturedDuration: Long = packet.duration
    private val capturedKeyframe: Boolean = packet.isKeyframe
    private val capturedDamaged: Boolean = packet.isDamaged
    private val capturedSize: Int = packet.sizeBytes
    private val capturedPosition: Long = packet.bytePosition
    private val capturedHasPts: Boolean = packet.hasPts
    private val capturedPtsMicros: Long? = packet.ptsMicros
    private val capturedDtsMicros: Long? = packet.dtsMicros
    private val capturedDurationMicros: Long? = packet.durationMicros
    private val capturedContainerTags: Map<String, String>? = packet.newContainerTags
    private val capturedStreamTags: Map<String, String>? = packet.newStreamTags
    private val capturedStreams: List<StreamInfo>? = packet.newStreams
    private val capturedPrograms: List<Program>? = packet.newPrograms

    internal val handle = AsyncHandle(lane, "AsyncPacket", hasNet = true) { packet.close() }

    /** True when the read of this packet changed what the container says about itself. */
    internal val changesContainer: Boolean
        get() = capturedContainerTags != null || capturedStreamTags != null || capturedStreams != null || capturedPrograms != null

    private inline fun <T> open(value: () -> T): T {
        handle.requireOpen()
        return value()
    }

    /** The unit of [pts], [dts] and [duration], in seconds. */
    public val timeBase: Rational get() = open { capturedTimeBase }
    /** The [StreamInfo.index] of the stream that the packet belongs to. */
    public val streamIndex: Int get() = open { capturedStreamIndex }
    /** When the content shows, in [timeBase] units, or [FrameInfo.NOPTS] when the packet has no time. */
    public val pts: Long get() = open { capturedPts }
    /** When the packet has to be decoded, in [timeBase] units, or [FrameInfo.NOPTS] when the packet has no time. */
    public val dts: Long get() = open { capturedDts }
    /** How long the content lasts, in [timeBase] units. 0 means unknown. */
    public val duration: Long get() = open { capturedDuration }
    /** True when a decoder can start at this packet. */
    public val isKeyframe: Boolean get() = open { capturedKeyframe }

    /** True when the reader says that part of this packet is missing. See [Packet.isDamaged]. */
    public val isDamaged: Boolean get() = open { capturedDamaged }
    /** The size of the compressed payload in bytes. */
    public val sizeBytes: Int get() = open { capturedSize }
    /** Where the packet lies in the container, in bytes, or -1 when unknown. */
    public val bytePosition: Long get() = open { capturedPosition }
    /** False when [pts] is [FrameInfo.NOPTS]. */
    public val hasPts: Boolean get() = open { capturedHasPts }
    /** [pts] in microseconds on the stream's own timeline, or null when absent. */
    public val ptsMicros: Long? get() = open { capturedPtsMicros }
    /** [dts] in microseconds on the stream's own timeline, or null when absent. */
    public val dtsMicros: Long? get() = open { capturedDtsMicros }
    /** [duration] in microseconds, or null when the container gave none or one that is not positive. */
    public val durationMicros: Long? get() = open { capturedDurationMicros }
    /** All tags of the container, on the first packet after they changed, and null on every other. See [Packet.newContainerTags]. */
    public val newContainerTags: Map<String, String>? get() = open { capturedContainerTags }
    /** All tags of the stream, on its first packet after they changed, and null on every other. See [Packet.newStreamTags]. */
    public val newStreamTags: Map<String, String>? get() = open { capturedStreamTags }
    /** Every stream, on the first packet after the container added one, and null on every other. See [Packet.newStreams]. */
    public val newStreams: List<StreamInfo>? get() = open { capturedStreams }
    /** Every programme, on the first packet after one changed, and null on every other. See [Packet.newPrograms]. */
    public val newPrograms: List<Program>? get() = open { capturedPrograms }

    /** A second reference to the same data, which the caller owns and closes. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun copy(): AsyncPacket {
        handle.requireOpen()
        return lane.codecWork(dispose = { it.handle.discard() }) {
            val cloned = packet.copy()
            try {
                AsyncPacket(lane, cloned)
            } catch (failure: Throwable) {
                cloned.close()
                throw failure
            }
        }
    }

    /** The packet's compressed bytes, copied out. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun copyBytes(): ByteArray {
        handle.requireOpen()
        return lane.codecWork { packet.copyBytes() }
    }

    /**
     * Copies [length] bytes of the payload, from [offset], into [destination] at
     * [destinationOffset], and returns [length]. It is the suspending form of [Packet.copyInto],
     * with the same parameters and the same refusals, which run before the copy waits for the
     * runtime.
     */
    @Throws(FFmpegException::class, IllegalStateException::class, IndexOutOfBoundsException::class, CancellationException::class)
    public suspend fun copyInto(
        destination: ByteArray,
        destinationOffset: Int = 0,
        offset: Int = 0,
        length: Int = sizeBytes - offset,
    ): Int {
        handle.requireOpen()
        checkPacketCopyRange(capturedSize, destination, destinationOffset, offset, length)
        return lane.codecWork { packet.copyInto(destination, destinationOffset, offset, length) }
    }

    /** The packet's side data of [type], copied out, or null when it has none. See [Packet.sideData]. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun sideData(type: PacketSideDataType): ByteArray? {
        handle.requireOpen()
        return lane.codecWork { packet.sideData(type) }
    }

    @Throws(Exception::class)
    override suspend fun close() {
        handle.close()
    }
}

/** Decodes the packets of one stream. It is the suspending form of [StreamDecoder]. */
@KiteFFmpegLowLevelApi
public class AsyncStreamDecoder internal constructor(private val lane: AsyncLane, private val decoder: StreamDecoder) : AsyncCloseable {

    /** The stream this decoder decodes. */
    public val stream: StreamInfo = decoder.stream

    @Volatile
    private var drained: Boolean = decoder.isDrained

    @Volatile
    private var skippedRaw: Long = decoder.corruptDataSkipped

    @Volatile
    private var skippedBase: Long = 0L

    internal val handle = AsyncHandle(lane, "AsyncStreamDecoder") { decoder.close() }

    /** True once the decoder gave its last frame after a drain. */
    public val isDrained: Boolean
        get() {
            handle.requireOpen()
            return drained
        }

    /** How many damaged packets and frames this decoder met. See [StreamDecoder.corruptDataSkipped]. */
    public val corruptDataSkipped: Long
        get() {
            handle.requireOpen()
            return skippedNow
        }

    /** [corruptDataSkipped], also after the close. */
    internal val skippedNow: Long get() = skippedRaw - skippedBase

    /** Copies the decoder's counters. Runs inside the codec work that changed them. */
    private fun sync() {
        drained = decoder.isDrained
        skippedRaw = decoder.corruptDataSkipped
    }

    /**
     * Offers [packet] to the decoder, or the drain signal when it is null. False means the
     * decoder did not take it: receive its frames and offer the same packet again. A packet of
     * another runtime is refused.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun send(packet: AsyncPacket?): Boolean {
        handle.requireOpen()
        if (packet != null) {
            require(packet.handle.lane === lane) {
                "this packet belongs to another AsyncMediaRuntime. A packet stays in the runtime that read it."
            }
            packet.handle.requireOpen()
        }
        return lane.codecWork {
            try {
                decoder.send(packet?.packet)
            } finally {
                sync()
            }
        }
    }

    /** The next decoded frame, or null when the decoder needs more input. The caller closes it. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun receive(): AsyncFrame? {
        handle.requireOpen()
        return lane.codecWork(dispose = { it?.handle?.discard() }) {
            val frame = try {
                decoder.receive()
            } finally {
                sync()
            }
            frame?.let { wrapFrame(lane, it) }
        }
    }

    /** Drops what the decoder holds, as after a seek. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun flush() {
        handle.requireOpen()
        lane.codecWork {
            decoder.flush()
            sync()
            skippedBase = 0L
        }
    }

    /** Tells a video decoder which frames to skip. See [StreamDecoder.setSkipFrame]. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun setSkipFrame(skip: DecoderSkip) {
        handle.requireOpen()
        lane.codecWork { decoder.setSkipFrame(skip) }
    }

    /** Sets [corruptDataSkipped] back to zero. */
    @Throws(IllegalStateException::class)
    public fun resetCorruptDataSkipped() {
        handle.requireOpen()
        skippedBase = skippedRaw
    }

    @Throws(Exception::class)
    override suspend fun close() {
        handle.close()
    }
}

/** Decodes subtitle packets. It is the suspending form of [SubtitleDecoder]. */
@KiteFFmpegLowLevelApi
public class AsyncSubtitleDecoder internal constructor(private val lane: AsyncLane, private val decoder: SubtitleDecoder) : AsyncCloseable {

    internal val handle = AsyncHandle(lane, "AsyncSubtitleDecoder") { decoder.close() }

    /** The ASS script header that belongs to [Subtitle.texts]. See [SubtitleDecoder.header]. */
    public val header: String? get() = decoder.header

    /** The subtitle [packet] holds, or null when it holds none. A packet of another runtime is refused. */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun decode(packet: AsyncPacket): Subtitle? {
        handle.requireOpen()
        require(packet.handle.lane === lane) {
            "this packet belongs to another AsyncMediaRuntime. A packet stays in the runtime that read it."
        }
        packet.handle.requireOpen()
        return lane.codecWork { decoder.decode(packet.packet) }
    }

    /** The subtitle the decoder still holds at the end of the stream, or null. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun drain(): Subtitle? {
        handle.requireOpen()
        return lane.codecWork { decoder.drain() }
    }

    /** Drops what the decoder holds, as after a seek. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun flush() {
        handle.requireOpen()
        lane.codecWork { decoder.flush() }
    }

    @Throws(Exception::class)
    override suspend fun close() {
        handle.close()
    }
}

/**
 * One decoded frame of an [AsyncMediaRuntime]. It is the suspending form of [Frame]. [info] was
 * read when the frame was made. A copy does not wait for a read of the runtime that waits for bytes.
 */
public class AsyncFrame internal constructor(internal val lane: AsyncLane, internal val frame: Frame) : AsyncCloseable {

    // Read with the lane held, as the constructor runs there.
    internal val capturedInfo: FrameInfo = frame.info

    internal val capturedPtsMicros: Long? =
        if (capturedInfo.hasPts) rescaleQ(capturedInfo.pts, capturedInfo.timeBase, Rational.Microseconds) else null

    private val capturedDurationMicros: Long? =
        if (capturedInfo.duration > 0L) rescaleQ(capturedInfo.duration, capturedInfo.timeBase, Rational.Microseconds) else null

    internal val handle = AsyncHandle(lane, "AsyncFrame", hasNet = true) { frame.close() }

    /** The planes as memory reads, on an engine that can read them without the codec (#183). */
    private val planes: FramePlanes? = lane.engine.directPlanes(frame)

    /** What the frame holds: its size, format, time and colour. */
    public val info: FrameInfo
        get() {
            handle.requireOpen()
            return capturedInfo
        }

    /** The frame's time in microseconds, or null when it has none. */
    @KiteFFmpegLowLevelApi
    public val ptsMicros: Long?
        get() {
            handle.requireOpen()
            return capturedPtsMicros
        }

    /** The frame's duration in microseconds, or null when it has none. */
    @KiteFFmpegLowLevelApi
    public val durationMicros: Long?
        get() {
            handle.requireOpen()
            return capturedDurationMicros
        }

    private suspend fun <T> read(block: (Frame) -> T): T {
        handle.requireOpen()
        return lane.frameWork { block(frame) }
    }

    private suspend fun derive(block: (Frame) -> Frame): AsyncFrame {
        handle.requireOpen()
        return lane.codecWork(dispose = { it.handle.discard() }) { wrapFrame(lane, block(frame)) }
    }

    /** A second reference to the same data, which the caller owns and closes. */
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun copy(): AsyncFrame = derive { it.copy() }

    /**
     * A second reference to the same picture or sound as an ordinary [Frame], which the caller owns and closes. It
     * lives on after this frame and after the runtime, so everything that takes a [Frame] works on it:
     * [Frame.encodeImage], [Frame.composeDolbyVision], a [FilterGraph], a [Resampler] and the encoders. No
     * data is copied.
     *
     * @throws FFmpegException with [FFmpegError.Unsupported] on the web, where the frame lies in the memory of the
     *         runtime's own codec module
     */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun toFrame(): Frame {
        handle.requireOpen()
        if (!lane.engine.framesOffLane) {
            throw FFmpegException(FFmpegError.Unsupported(0, "this frame lies in the memory of the runtime's own codec module, where a Frame cannot reach it"))
        }
        return read { it.copy() }
    }

    /** How many bytes [copyPlanesInto] writes. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun planesByteCount(): Int {
        planes?.let { handle.requireOpen(); return it.byteCount }
        return read { it.planesByteCount() }
    }

    /** Copies the frame's planes into [destination] and answers the count. See [Frame.copyPlanesInto]. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun copyPlanesInto(destination: ByteArray): Int {
        planes?.let { direct ->
            handle.requireOpen()
            if (destination.size < direct.byteCount) throw destinationTooShort(destination.size, direct.byteCount)
            direct.copyInto(destination)
            return direct.byteCount
        }
        return read { it.copyPlanesInto(destination) }
    }

    /** The frame's planes in a new array. See [Frame.copyPlanesToByteArray]. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun copyPlanesToByteArray(): ByteArray {
        planes?.let { direct ->
            handle.requireOpen()
            return ByteArray(direct.byteCount).also(direct::copyInto)
        }
        return read { it.copyPlanesToByteArray() }
    }

    /** Writes this picture into [destination] as a screen shows it and answers the count. See [Frame.copyPictureInto]. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun copyPictureInto(destination: ByteArray, format: PixelFormat = PixelFormat.Rgba): Int =
        read { it.copyPictureInto(destination, format) }

    /** Writes this picture into [destination], scaled to [width] by [height] pixels. See [Frame.copyPictureInto]. */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun copyPictureInto(destination: ByteArray, width: Int, height: Int, format: PixelFormat = PixelFormat.Rgba): Int =
        read { it.copyPictureInto(destination, width, height, format) }

    /** A new frame with this picture in [format], converted exactly. See [Frame.convertTo]. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun convertTo(format: PixelFormat): AsyncFrame = derive { it.convertTo(format) }

    /** Copies the sound into [destination] as interleaved floats and answers the count. See [Frame.copySamplesInto]. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun copySamplesInto(destination: FloatArray, offset: Int = 0): Int = read { it.copySamplesInto(destination, offset) }

    /** Copies the sound of one [channel] into [destination] and answers the count. See [Frame.copyChannelInto]. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun copyChannelInto(channel: Int, destination: FloatArray, offset: Int = 0): Int =
        read { it.copyChannelInto(channel, destination, offset) }

    /** The closed caption bytes the frame carries, or null. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun closedCaptions(): ByteArray? = read { it.closedCaptions() }

    /** The bytes of one kind of data that came with the frame, or null. See [Frame.sideData]. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun sideData(type: FrameSideDataType): ByteArray? = read { it.sideData(type) }

    /** Every block of one kind that came with the frame. See [Frame.allSideData]. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun allSideData(type: FrameSideDataType): List<ByteArray> = read { it.allSideData(type) }

    /** The Dolby Vision metadata the frame carries, or null. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun dolbyVision(): DolbyVisionMetadata? = read { it.dolbyVision() }

    /** The HDR10+ metadata of a video frame, or null when it carries none. See [Frame.hdr10Plus]. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun hdr10Plus(): Hdr10PlusMetadata? = read { it.hdr10Plus() }

    /** The HDR10+ metadata as the bytes of its message, or null. See [Frame.hdr10PlusMessage]. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun hdr10PlusMessage(): ByteArray? = read { it.hdr10PlusMessage() }

    /** The SMPTE ST 2094-50 metadata of a video frame, or null when it carries none. See [Frame.adaptiveHdr]. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun adaptiveHdr(): AdaptiveHdrMetadata? = read { it.adaptiveHdr() }

    /** The SMPTE ST 2094-50 metadata as the bytes of its message, or null. See [Frame.adaptiveHdrMessage]. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun adaptiveHdrMessage(): ByteArray? = read { it.adaptiveHdrMessage() }

    /** The Dolby Vision RPU the frame carries, or null. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun dolbyVisionRpu(): DolbyVisionRpu? = read { it.dolbyVisionRpu() }

    /** A copy of a hardware frame in main memory. See [Frame.downloadFromHardware]. */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun downloadFromHardware(): AsyncFrame = derive { it.downloadFromHardware() }

    @Throws(Exception::class)
    override suspend fun close() {
        handle.closeFrame()
    }
}

/** Wraps [frame] and frees it when the wrap fails. Runs inside codec work. */
internal fun wrapFrame(lane: AsyncLane, frame: Frame): AsyncFrame = try {
    AsyncFrame(lane, frame)
} catch (failure: Throwable) {
    frame.close()
    throw failure
}
