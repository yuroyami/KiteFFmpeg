package io.github.yuroyami.kiteffmpeg

import kotlin.jvm.JvmInline
import io.github.yuroyami.kiteffmpeg.dsl.DecoderSkip

/**
 * A demuxed packet the caller owns.
 *
 * A player queues packets independently of its decoders, so a packet must outlive the read that
 * produced it. The compressed payload remains reference counted; taking or copying ownership is an
 * O(1) reference operation, not a copy of the compressed bytes.
 *
 * Close every packet. One collected without close is freed late, with a warning, on the JVM,
 * Android and Kotlin/Native, and leaks on the web. Reading any property, copying it or sending it after close throws
 * rather than resolving memory or a token that the allocator is free to reuse.
 */
@KiteFFmpegLowLevelApi
public expect class Packet : AutoCloseable {
    /** The stream's time base, used by the raw timestamp properties below. */
    public val timeBase: Rational

    /** The [StreamInfo.index] of the stream that the packet belongs to. */
    public val streamIndex: Int

    /** Presentation timestamp in [timeBase] units, or [FrameInfo.NOPTS] when absent. */
    public val pts: Long

    /** Decode timestamp in [timeBase] units, or [FrameInfo.NOPTS] when absent. */
    public val dts: Long

    /** Duration in [timeBase] units. Zero means unknown. */
    public val duration: Long

    /** True when a decoder can start at this packet. */
    public val isKeyframe: Boolean

    /**
     * True when the reader says that part of this packet is missing: an MPEG-TS packet that lost network
     * packets, or the last packet of a file that ends too early. A decoder may still give a picture for
     * it. [CorruptData] says what a decode does with it.
     */
    public val isDamaged: Boolean
    /** The size of the compressed payload in bytes. */
    public val sizeBytes: Int

    /** Byte offset in the container, or -1 when unknown. */
    public val bytePosition: Long

    /** False when [pts] is [FrameInfo.NOPTS]. */
    public val hasPts: Boolean

    /** [pts] converted to microseconds on the stream's own timeline, or null when absent. */
    public val ptsMicros: Long?

    /** [dts] converted to microseconds on the stream's own timeline, or null when absent. */
    public val dtsMicros: Long?

    /** [duration] converted to microseconds, or null when the container supplied none or one that is not positive. */
    public val durationMicros: Long?

    /**
     * When the sender captured this packet, in microseconds since 1970 by the sender's clock, for an app that
     * shows the time of a camera or lines up two of them. [ptsMicros] cannot do that, because it counts from
     * the moment the app joined.
     *
     * Null while the sender has not stated a time, which can take the first seconds, and for every input but
     * RTP and RTSP. So the web always answers null. The clock of a camera can be wrong, and nothing here
     * corrects it. A [copy] carries the time too.
     */
    public val captureTimeMicros: Long?

    /**
     * The container's tags as they stand from this packet on, present only on the first packet a
     * read hands out after FFmpeg applied new container tags during playback, and null on every
     * other packet. A station's ICY title through FFmpeg's own `http`, an ID3 tag between ADTS
     * frames and an FLV `onMetaData` arrive this way. It is the whole new set, which
     * [MediaSource.metadata] holds from the same read on. A [copy] carries it too.
     */
    public val newContainerTags: Map<String, String>?

    /**
     * This packet's stream's tags as they stand from this packet on, present only on the first
     * packet of that stream a read hands out after FFmpeg applied new tags to it during playback,
     * and null on every other packet. The next song of a chained Ogg brings its comments this way,
     * as the whole set, without the keys of the song before it, and a timed ID3 packet of an
     * MPEG-TS or HLS data stream carries what it states on itself, so read that data stream to
     * receive them. [StreamInfo.metadata] keeps what the stream said at open. A [copy] carries it too.
     */
    public val newStreamTags: Map<String, String>?

    /**
     * The source's [MediaSource.streams] as they stand from this packet on, present only on the first
     * packet a read hands out after FFmpeg added a stream or an entry was read again at its stream's
     * first packet, and null on every other packet (#151). It is the whole list, so a stream is new
     * when its index is past the end of the list before, and corrected when its entry differs. A
     * change that a decode flow read, or that the reader before this one read and never handed a
     * packet out after, rides this reader's first packet.
     *
     * The packets FFmpeg handed out, before this one, of a stream that is new in this list are held:
     * add the stream with [PacketReader.reselect] before the next [PacketReader.read], and that read
     * hands them out first, so the stream arrives from its first packet. They come after this packet,
     * although FFmpeg read them before it, which a player that queues each stream apart does not
     * notice. Read on or seek without the stream and they are dropped, and the stream is skipped as
     * any stream the reader does not select is. At most 16 MB of them are held, the oldest going
     * first, which matters only when the selected streams fall silent for long enough that no packet
     * announces the new one. A [copy] carries it too.
     */
    public val newStreams: List<StreamInfo>?

    /**
     * The source's [MediaSource.programs] as they stand from this packet on, present only on the
     * first packet a read hands out after FFmpeg changed them, and null on every other packet (#151).
     * A stream the container stopped carrying has left its programme here. A [copy] carries it too.
     */
    public val newPrograms: List<Program>?

    /**
     * Returns a separately owned O(1) reference to this packet's compressed payload and metadata.
     * The two packets may be closed independently, in either order.
     */
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun copy(): Packet

    /**
     * The packet's compressed payload, copied. For TEXT subtitle streams this is the cue
     * body itself, which is why a subtitle decoder can be pure Kotlin. A copy per call: subtitle
     * packets are tiny and rare; never call this per video packet.
     */
    @Throws(IllegalStateException::class)
    public fun copyBytes(): ByteArray

    /**
     * Copies [length] bytes of the payload, from [offset], into [destination] at
     * [destinationOffset], and returns [length] (#286). Use it to read part of a packet, such as
     * the NAL headers at its start, without a new array for the whole payload.
     *
     * The packet and [destination] stay independent: no view of the packet's memory is handed
     * out, because on the web a view of linear memory goes stale when the heap grows.
     *
     * @param offset the first payload byte to copy. [offset] and [length] follow the order of
     *        [MediaByteSource.read].
     * @param length how many bytes to copy, by default the rest of the payload from [offset].
     * @throws IndexOutOfBoundsException when the range is not inside the payload or not inside
     *         [destination]. The check runs before any byte is copied, so [destination] is
     *         unchanged.
     * @throws IllegalStateException when the packet is closed.
     */
    @Throws(IllegalStateException::class, IndexOutOfBoundsException::class)
    public fun copyInto(
        destination: ByteArray,
        destinationOffset: Int = 0,
        offset: Int = 0,
        length: Int = sizeBytes - offset,
    ): Int

    /**
     * A copy of the side data of [type] that this packet carries, or null when it carries none of
     * that type (#260). FFmpeg keeps some facts about a packet beside its payload rather than in
     * it, such as the settings of a WebVTT cue. A copy per call.
     */
    @Throws(IllegalStateException::class)
    public fun sideData(type: PacketSideDataType): ByteArray?

    override fun close()

    /** Makes a packet of bytes that no demuxer read. */
    public companion object {
        /**
         * A packet around a copy of [bytes], one whole access unit: the picture that a platform encoder
         * or a camera hands over, or one packet of sound from the network. Send it to a decoder from
         * [StreamDecoder.open], or write it to a stream from [MediaSink.addPacketStream].
         *
         * The packet carries the bytes and the times below, and no side data, so what a container states
         * beside a packet is not in it, such as samples to skip at the start.
         *
         * @param timeBase the unit of [pts], [dts] and [duration], such as `1/1000000` for microseconds.
         * @param pts when the packet shows, or [FrameInfo.NOPTS].
         * @param dts when the packet decodes, or [FrameInfo.NOPTS]. It differs from [pts] only for video
         *        whose pictures decode in another order than they show.
         * @param isKeyframe whether decoding can start here. Every packet of sound says true.
         * @param duration how long the packet shows, or 0 when it is unknown.
         * @param streamIndex the stream the packet belongs to, for an app that holds several.
         * @throws FFmpegException with [FFmpegError.InvalidArgument] when [bytes] is empty, [timeBase] is
         *         not positive, or [duration] or [streamIndex] is negative.
         */
        @Throws(FFmpegException::class)
        public fun of(
            bytes: ByteArray,
            timeBase: Rational,
            pts: Long,
            dts: Long = pts,
            isKeyframe: Boolean,
            duration: Long = 0L,
            streamIndex: Int = 0,
        ): Packet
    }
}

/**
 * A kind of side data that a [Packet] can carry beside its payload, as [Packet.sideData] reads it
 * (#260). A value is the number of one of FFmpeg's `AV_PKT_DATA_*` types, so a type without a name here can be
 * read too. The bytes are FFmpeg's own. For many types they are a C structure and not a format of
 * a file, and a later FFmpeg can lay it out in another way or give the type another number.
 *
 * @property avValue the number of FFmpeg
 */
@JvmInline
public value class PacketSideDataType(public val avValue: Int) {
    override fun toString(): String = when (this) {
        WebVttSettings -> "WebVttSettings"
        WebVttIdentifier -> "WebVttIdentifier"
        else -> "PacketSideDataType($avValue)"
    }

    public companion object {
        /** The identifier of a WebVTT cue, the line before its times (`AV_PKT_DATA_WEBVTT_IDENTIFIER`). */
        public val WebVttIdentifier: PacketSideDataType = PacketSideDataType(16)

        /**
         * The settings of a WebVTT cue, as the text after its times, such as
         * `align:start position:10% line:10%` (`AV_PKT_DATA_WEBVTT_SETTINGS`). FFmpeg's WebVTT and
         * Matroska readers put them here rather than in the cue text.
         */
        public val WebVttSettings: PacketSideDataType = PacketSideDataType(17)
    }
}

/**
 * Refuses a [Packet.copyInto] range that is not inside a payload of [size] bytes or not inside
 * [destination], before any backend copies a byte. The sums are widened, so a range whose end
 * passes [Int.MAX_VALUE] is refused rather than wrapped.
 */
internal fun checkPacketCopyRange(size: Int, destination: ByteArray, destinationOffset: Int, offset: Int, length: Int) {
    if (offset < 0 || length < 0 || offset.toLong() + length > size) {
        throw IndexOutOfBoundsException("cannot copy $length bytes from offset $offset of a $size byte packet")
    }
    if (destinationOffset < 0 || destinationOffset.toLong() + length > destination.size) {
        throw IndexOutOfBoundsException(
            "cannot copy $length bytes to offset $destinationOffset of a ${destination.size} byte array",
        )
    }
}

/**
 * What ffkmp_packet_side_data answers for a packet with no side data of the type asked:
 * KC_PACKET_NO_SIDE_DATA, the same number on every platform.
 */
internal const val NO_SIDE_DATA: Int = -1

/** Refuses a [PacketReader.seekToByte] that cannot work, before anything moves. */
internal fun checkByteSeek(position: Long, canSeekToByte: Boolean) {
    require(position >= 0) { "a byte position is 0 or more, not $position" }
    if (!canSeekToByte) {
        throw FFmpegException(
            FFmpegError.fromCode(FFmpegError.KC_SEEK_REFUSED, "this input cannot go on from a byte position"),
        )
    }
}

/** Which way a seek may land relative to the target. */
@KiteFFmpegLowLevelApi
public expect enum class SeekDirection {
    /** At or before the target, on a keyframe. */
    Backward,

    /** At or after the target. */
    Forward,

    /**
     * The nearest indexed frame, whether or not it is a keyframe. A demuxer without its own
     * two-sided seek, which includes MP4, Matroska, MPEG-TS, AVI and FLV, looks backward from the
     * target only.
     */
    Any,
}

/** What `avformat_seek_file` takes: the wanted container-absolute time, between the lowest and the highest one allowed. */
internal data class SeekWindow(val min: Long, val target: Long, val max: Long)

/**
 * The window of a seek to [micros] in [direction], no earlier than [notEarlierThan]. Both are on the
 * content's timeline, and the window is on the container's, which begins at [origin].
 *
 * A demuxer without its own two-sided seek, which includes MP4, Matroska, MPEG-TS, AVI and FLV,
 * picks its direction from which side of this window is nearer the target, so an unbounded floor
 * turned every Forward seek backward. Forward is floored at the target itself.
 *
 * FFmpeg refuses a window that does not hold its target, so a floor after [micros] becomes the target
 * of a Forward seek, and no other direction can answer it (#462).
 */
@OptIn(KiteFFmpegLowLevelApi::class)
internal fun seekWindow(micros: Long, direction: SeekDirection, notEarlierThan: Long?, origin: Long): SeekWindow {
    val target = micros.onClockFrom(origin)
    val floor = notEarlierThan?.onClockFrom(origin)
    if (direction == SeekDirection.Forward) {
        val wanted = maxOf(target, floor ?: target)
        return SeekWindow(wanted, wanted, Long.MAX_VALUE)
    }
    require(floor == null || floor <= target) {
        "notEarlierThan is $notEarlierThan and lies after the target $micros, so a $direction seek has no place to land"
    }
    return SeekWindow(floor ?: Long.MIN_VALUE, target, if (direction == SeekDirection.Backward) target else Long.MAX_VALUE)
}

/** This time of the content on a clock that starts at [origin], where a time beyond every content stays beyond it. */
internal fun Long.onClockFrom(origin: Long): Long {
    val sum = this + origin
    return if ((this xor sum) and (origin xor sum) >= 0L) sum else if (this < 0L) Long.MIN_VALUE + 1 else Long.MAX_VALUE
}

/**
 * Reads owned packets from one [MediaSource] cursor under the caller's control. This is the
 * demuxing half of a player, kept separate from decoding so audio and video decoding can proceed
 * independently and a seek can replace the caller's queued generation explicitly.
 *
 * Reading, seeking and closing must be serialized by the caller. One reader may be open for a
 * source at a time, and while it is open the source's batch decode and direct seek APIs are refused.
 * Closing restores the source's default stream selection.
 */
@KiteFFmpegLowLevelApi
public expect class PacketReader : AutoCloseable {
    /**
     * Returns the next selected-stream packet, or null at container EOF. The returned packet is
     * owned by the caller. Null is the signal to begin decoder drain by sending a null packet.
     *
     * After [reselect] added a stream that [Packet.newStreams] announced, the packets of it that
     * were held for that come first.
     *
     * A damaged stretch in the container is passed over as [MediaSource.corruptData] says: counted
     * in [MediaSource.corruptDataSkipped], or thrown as [FFmpegError.InvalidData]. A stretch that
     * MPEG-TS searches through without an error of its own is not counted. The reader stays usable
     * after such a failure, and the next read goes on after the damage where the format can.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun read(): Packet?

    /**
     * Moves the demuxer cursor without flushing decoders or clearing caller-owned queues. The
     * caller must discard the old packet/frame generation and flush every decoder itself.
     *
     * A backward seek on an indexless container may otherwise land arbitrarily early, so
     * [notEarlierThan] can bound that search.
     *
     * A backward seek lands on the last keyframe that shows at or before [micros], and no earlier
     * than [notEarlierThan], in the source's first video stream that is not a cover picture, when
     * this reader selects it; the first packet of that stream it reads is that keyframe. FFmpeg
     * finds a keyframe by when it decodes, which with B-frames is earlier than when it shows, so the
     * seek reads on to the keyframe it landed on and aims earlier when that one shows too late, and
     * [read] then hands out what the seek read before it reads anything new. Keyframes more than
     * 32 MB of input apart are not checked. The other selected streams start where the container
     * puts them beside that keyframe. A [SeekDirection.Forward] or [SeekDirection.Any] seek is
     * FFmpeg's own and is not checked. Check the first decoded timestamp when the exact landing
     * matters.
     *
     * An MPEG-TS can have the last pictures of a clip near the end of a longer song, as FFmpeg writes
     * them. A backward seek to a time in that song lands on its sound, and [read] passes over those
     * pictures.
     *
     * @param micros target on the content-relative timeline
     * @param notEarlierThan optional lower bound on where the seek lands, on the same timeline. A
     *   [SeekDirection.Forward] seek with a bound after [micros] lands on the first keyframe at or
     *   after the bound.
     * @throws IllegalArgumentException when [notEarlierThan] lies after [micros] and [direction] is
     *   [SeekDirection.Backward] or [SeekDirection.Any], because no place answers that. Nothing moves.
     * @throws FFmpegException when the seek fails, with [FFmpegError.SeekRefused] when the input
     *   cannot make it: a [SeekDirection.Forward] seek with no keyframe left after its target, or any
     *   seek by time in a format that has none, such as raw H.264.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun seek(
        micros: Long,
        direction: SeekDirection = SeekDirection.Backward,
        notEarlierThan: Long? = null,
    )

    /**
     * Whether [seekToByte] can work: the input can move, and it is MPEG-TS or MPEG-PS, the two formats that a reader
     * can enter at any byte. False for everything else. It is read when this reader opens.
     */
    public val canSeekToByte: Boolean

    /**
     * Moves the cursor to a place in the file rather than to a time, for a file that holds one time twice, such as
     * two recordings in one transport stream (#583). [Packet.bytePosition] says where a packet stands.
     *
     * The next [read] gives the first whole packet FFmpeg finds at or after [position], of any selected stream and
     * not always a keyframe. A position after the last packet leads to the end. As with [seek], the caller
     * discards what it has queued and flushes every decoder.
     *
     * In MPEG-TS the exact place of a packet leads to it, and a search from another place can now and then pass over
     * one packet. MPEG-PS does not mark where a packet starts, so the first one after the seek can be the rest of the
     * one before, which then carries the time and the place of the wanted one, and that one comes next with neither.
     * Expect packets without a time there, and decode from a keyframe that says its own.
     *
     * @param position a byte offset in the container, 0 or more
     * @throws IllegalArgumentException when [position] is negative
     * @throws FFmpegException with [FFmpegError.SeekRefused] when [canSeekToByte] is false. The reader stays where
     *   it was, and the next [read] gives the packet that would have come anyway.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun seekToByte(position: Long)

    /**
     * Moves the cursor back to the stream's first byte, for a stream that refuses a seek by time
     * (#253). FFmpeg's answer, negative when the stream cannot go back either, as a pipe cannot.
     */
    internal fun rewindToFirstByte(): Int

    /**
     * Changes which streams [read] delivers without reopening this reader or moving its demuxer
     * cursor.
     *
     * Every entry must name a stream of the source that opened this reader, by its entry in
     * [MediaSource.streams] or by an entry that one replaced. The list must be non-empty and contain
     * no duplicate indices. Invalid requests leave the previous selection unchanged. A stream FFmpeg
     * added while reading can be selected as soon as it is listed; [Packet.newStreams] says which of
     * its packets wait for that.
     *
     * This operation changes delivery from the demuxer's *current* cursor onward. It does not seek
     * backwards to recover packets from a newly selected stream, clear caller-owned queues or flush
     * decoders. A player that has read ahead and needs the new stream at its presentation position
     * must perform its own seek/cache refresh.
     *
     * Between a [seek] and the first [read] after it, a newly selected stream starts where that
     * seek would have landed it had the stream been selected for it. After a read, the cursor a
     * newly selected stream joins at can be ahead of the last packet read by what the seek read to
     * check its keyframe.
     *
     * Reading, seeking, reselecting and closing must be serialized by the caller. On JVM/Android
     * they are additionally mutually excluded inside the reader; callers must not rely on that
     * implementation detail for portable code.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun reselect(streams: List<StreamInfo>)

    override fun close()
}

/**
 * Canonicalizes a packet-reader selection against the stream table of its source. StreamInfo has a
 * public constructor and can be forged, so an index alone is not enough: accepting foreign timing
 * metadata would stamp this source's packets with another source's time base. An entry that a later
 * reading of its stream replaced still names it (#151), and the time base is the stream's own as the
 * table lists it now.
 */
internal fun canonicalPacketSelection(
    table: StreamTable,
    requestedStreams: List<StreamInfo>,
): Map<Int, Rational> {
    require(requestedStreams.isNotEmpty()) { "Need at least one stream to read" }
    require(requestedStreams.distinctBy { it.index }.size == requestedStreams.size) {
        "Duplicate stream indices"
    }
    requestedStreams.forEach(table::requireOwn)
    val current = table.streams
    return requestedStreams.associate { it.index to (current.getOrNull(it.index)?.timeBase ?: it.timeBase) }
}

/**
 * One decoder driven explicitly by the caller.
 *
 * The send/receive shape preserves FFmpeg's state machine: one packet can produce no frames or
 * several frames, and the decoder may need its output queue drained before accepting more input.
 *
 * A false [send] means the packet was not consumed: drain [receive], then retry the same packet.
 * Send null at input EOF, receive until [isDrained], and call [flush] after every seek only after
 * discarding packets and frames from the old position. Sending a closed packet is rejected at the
 * call site rather than allowing a dangling payload to reach the decoder.
 */
@KiteFFmpegLowLevelApi
public expect class StreamDecoder : AutoCloseable {
    /** The stream that this decoder was opened for. */
    public val stream: StreamInfo

    /** True after the decoder reports EOF, until [flush]. */
    public var isDrained: Boolean
        private set

    /**
     * How many damaged packets and frames this decoder met since it was opened, or since [flush].
     *
     * Zero for healthy input. Non-zero means that frames are missing, or that the decoder repaired
     * them and [FrameInfo.isDamaged] says so. [CorruptData.Skip], which is the default, goes on past
     * both. Under [CorruptData.Fail] the first damage throws instead, so this stays zero.
     */
    public var corruptDataSkipped: Long
        private set

    /**
     * Offers [packet], or null to start the decoder drain.
     *
     * A packet of another stream is refused. The check compares the stream index, so it cannot tell a packet of
     * another source that has the same index. Keep the packets of two sources apart.
     *
     * After the drain signal the decoder takes no packet until [flush], as libavcodec does. A
     * second null packet is harmless and returns true, and a real packet is refused then.
     *
     * @return true when consumed; false when output must be drained before retrying the same packet
     * @throws FFmpegException when [packet] belongs to another stream, needs a key that its input does not have, or is
     *         damaged and the decoder was opened with [CorruptData.Fail]. After a packet without its key the decoder still
     *         gives the frames from before it
     * @throws IllegalStateException when [packet] or the decoder is closed, or when [packet] is not null
     *         and the decoder was drained and not flushed since
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun send(packet: Packet?): Boolean

    /**
     * Returns one owned frame, or null when more input is needed or the decoder is drained. Inspect
     * [isDrained] to distinguish those two null cases. The frame is an O(1) owned clone and may be
     * queued independently of later decoder calls.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun receive(): Frame?

    /**
     * Discards buffered decode state and makes the decoder accept a new seek generation. Call this
     * after clearing old caller-owned queues; doing it first would let an old packet enter a freshly
     * reset decoder. Clears [isDrained].
     */
    @Throws(IllegalStateException::class)
    public fun flush()

    /**
     * Sets which frames this video decoder skips, from the next packet [send] offers.
     *
     * This is FFmpeg's `skip_frame`, the setting
     * [DecoderOptions.skipFrame][io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions.skipFrame] gives
     * a decoder when it opens. A decoder reads it as it decodes each packet, so a caller can raise
     * it for a stretch of a stream and lower it again with no [flush], for example to skip the
     * frames nothing will show on the way to a precise seek target. [DecoderSkip.None] decodes
     * every frame, as a decoder opened without the setting does.
     *
     * Each decoder decides which frames a level covers, and a decoder that does not read the setting
     * decodes every frame whatever it holds. [DecoderSkip.NonReference] skips frames no other frame
     * predicts from, so an H.264 decode lowered from it at any packet goes on exactly as one that
     * never skipped. A level that skips frames others predict from, such as [DecoderSkip.NonKey],
     * leaves the frames decoded after it is lowered damaged until the next keyframe.
     *
     * @throws FFmpegException with [FFmpegError.InvalidArgument] when [stream] is not video,
     *         because only video decoders read this setting
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun setSkipFrame(skip: DecoderSkip)

    /** Which decoder of the AV1 hardware route runs, as a [HardwareRouteState] code (#288). */
    internal val hardwareRoute: Int

    override fun close()

    /** Opens a decoder without a [MediaSource]. */
    public companion object {
        /**
         * Opens a decoder for packets that the app holds itself, made with [Packet.of]. No container is
         * read and nothing is probed, so a live picture comes as soon as its packet does.
         *
         * [MediaSource.openDecoder] describes the parameters that both have. The hardware decoders of a
         * platform need [video] with its size, and [codecExtradata] where the codec has one.
         *
         * @param codecExtradata the headers of the codec, as [StreamInfo.codecExtradata] gives them, or null
         *        when the packets carry them, as an H.264 stream in Annex B form does.
         * @param video what is known of the pictures. A video codec needs it, with the coded size.
         * @param audio what is known of the sound. An audio codec needs it, with the sample rate and the
         *        channel count.
         * @param timeBase the time base of the packets. [Frame] times count on it.
         * @param streamIndex the stream index of the packets.
         * @throws FFmpegException with [FFmpegError.InvalidArgument] when the description does not fit
         *         [codec], and with [FFmpegError.DecoderNotFound] when this build has no decoder for it.
         *         A packet with another [Packet.timeBase] or [Packet.streamIndex] is refused by [send].
         */
        @Throws(FFmpegException::class)
        public fun open(
            codec: CodecId,
            codecExtradata: ByteArray? = null,
            video: VideoStreamInfo? = null,
            audio: AudioStreamInfo? = null,
            timeBase: Rational,
            streamIndex: Int = 0,
            threadCount: Int = 0,
            lowDelay: Boolean = false,
            decoder: DecoderId? = null,
            options: io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions? = null,
            hardware: HardwareAccel? = null,
            corruptData: CorruptData = CorruptData.Skip,
            hardwareDevice: String? = null,
        ): StreamDecoder
    }
}

/**
 * Refuses [StreamDecoder.setSkipFrame] on a stream that is not video, for every backend.
 *
 * Only video decoders read FFmpeg's `skip_frame`, so on any other stream the call would set a field
 * nothing reads and the caller would never learn that nothing was skipped.
 */
internal fun requireSkippableStream(stream: StreamInfo) {
    if (stream.type != MediaType.Video) {
        throw FFmpegException(
            FFmpegError.InvalidArgument(
                0,
                "stream ${stream.index} is ${stream.type.name.lowercase()}, and only a video decoder " +
                    "reads frame skipping.",
            ),
        )
    }
}

/**
 * Refuses a packet that does not belong to [stream], for every backend's [StreamDecoder.send].
 *
 * Null is the drain signal and always belongs. Everything else is checked by stream index: a packet
 * routed to the wrong decoder used to reach FFmpeg, come back as INVALIDDATA, and be swallowed as
 * consumed, so the input disappeared silently.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
internal fun requireOwnStream(packet: Packet?, stream: StreamInfo, described: Rational? = null) {
    requirePacketTimeBase(packet, described)
    if (packet == null || packet.streamIndex == stream.index) return
    throw foreignPacket(
        "this packet belongs to stream ${packet.streamIndex} and this decoder decodes stream " +
            "${stream.index}. Route packets to the decoder for their own stream.",
    )
}

/**
 * Refuses a packet that does not belong to the copy of stream [index], for [CopyStream.write]. The
 * muxer takes it without a word, and the sound then lies in the picture track (#427).
 */
@OptIn(KiteFFmpegLowLevelApi::class)
internal fun requireCopiedStream(packet: Packet, index: Int) {
    if (packet.streamIndex == index) return
    throw foreignPacket(
        "this packet belongs to stream ${packet.streamIndex} and this copy writes stream $index. " +
            "Write packets to the copy of their own stream.",
    )
}

private fun foreignPacket(message: String): FFmpegException = FFmpegException(FFmpegError.InvalidArgument(0, message))

/** The refusal of a packet sent after the drain signal and before a flush, on every backend. */
internal const val DRAINED_DECODER_SEND: String =
    "A packet was sent to a drained decoder. After send(null) the decoder takes no packet until flush()."
