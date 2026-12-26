package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.pairsFor
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_averror_eagain
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_averror_eof
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_avseek_flag_any
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_avseek_flag_backward
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codec_id
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codec_id_by_name
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecctx_alloc
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecctx_describe
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecctx_flush
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecctx_free
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecctx_is_damage
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecctx_open
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecctx_receive_frame
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecctx_send_packet
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecctx_set_low_delay
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecctx_set_opt
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecctx_set_threads
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_find_decoder_by_id
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_find_decoder_by_name
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_can_seek_to_byte
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_read_frame
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_seek_file
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_alloc
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_free
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_is_damaged
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_sample_aspect_ratio
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_use_best_effort_ts
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_alloc
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_clone
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_data
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_dts
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_duration
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_free
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_is_damaged
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_is_keyframe
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_pos
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_pts
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_set_data
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_set_dts
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_set_duration
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_set_keyframe
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_set_pts
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_set_stream_index
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_side_data
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_size
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_stream_index
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_unref
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_pix_fmt_from_name
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_sample_fmt_from_name
import kotlin.js.JsAny

/** FFmpeg's AV_NOPTS_VALUE, the sentinel a stream without timestamps carries. */
private const val NOPTS: Long = Long.MIN_VALUE

private fun Long.microsOrNull(timeBase: Rational): Long? =
    if (this == NOPTS) null else rescaleQ(this, timeBase, MICRO)

private val MICRO = Rational.of(1L, 1_000_000L)

public actual class Packet internal constructor(
    internal var pointer: Int,
    private val base: Rational,
    public actual val newContainerTags: Map<String, String>? = null,
    public actual val newStreamTags: Map<String, String>? = null,
    public actual val newStreams: List<StreamInfo>? = null,
    public actual val newPrograms: List<Program>? = null,
) : AutoCloseable {

    /** The codec module that holds this packet, also after the page loaded another one. */
    private val owner: JsAny? = moduleInUseOrNull()

    private fun module(): JsAny = owner ?: requireModule()

    /** True while [NativeLedger] counts this packet as live. */
    private val counted: Boolean = WebReaper.watch(this, owner, pointer, WebReaper.PACKET)

    /** A closed packet throws IllegalStateException, with the message the other backends use. */
    private fun alive(): Int {
        check(pointer != 0) { "Packet is closed" }
        return pointer
    }

    /** Reads an IAMF parameter for [sceneParameter]. */
    internal inline fun <R> scene(read: (JsAny, Int) -> R): R = read(module(), alive())

    public actual val timeBase: Rational get() = base
    public actual val streamIndex: Int get() = ffkmp_packet_stream_index(module(), alive())
    public actual val pts: Long get() = ffkmp_packet_pts(module(), alive())
    public actual val dts: Long get() = ffkmp_packet_dts(module(), alive())
    public actual val duration: Long get() = ffkmp_packet_duration(module(), alive())
    public actual val isKeyframe: Boolean get() = ffkmp_packet_is_keyframe(module(), alive()) != 0
    public actual val isDamaged: Boolean get() = ffkmp_packet_is_damaged(module(), alive()) != 0
    public actual val sizeBytes: Int get() = ffkmp_packet_size(module(), alive())
    public actual val bytePosition: Long get() = ffkmp_packet_pos(module(), alive())
    public actual val captureTimeMicros: Long?
        get() {
            alive()
            return null // A codec module has no RTP.
        }
    public actual val hasPts: Boolean get() = pts != NOPTS
    public actual val ptsMicros: Long? get() = pts.microsOrNull(base)
    public actual val dtsMicros: Long? get() = dts.microsOrNull(base)
    // Not positive means none, as on the JVM and native backends: FFmpeg uses 0 for unknown, and a
    // negative duration from a broken container is no duration either.
    public actual val durationMicros: Long? get() = if (duration <= 0L) null else rescaleQ(duration, base, MICRO)

    public actual fun copy(): Packet {
        val cloned = allocated(ffkmp_packet_clone(module(), alive()), "a copy of a packet")
        return Packet(cloned, base, newContainerTags, newStreamTags, newStreams, newPrograms)
    }

    public actual fun copyBytes(): ByteArray {
        val m = module()
        val p = alive()
        val size = ffkmp_packet_size(m, p)
        if (size <= 0) return ByteArray(0)
        return readBytes(m, ffkmp_packet_data(m, p), size)
    }

    public actual fun copyInto(destination: ByteArray, destinationOffset: Int, offset: Int, length: Int): Int {
        val m = module()
        val p = alive()
        checkPacketCopyRange(ffkmp_packet_size(m, p), destination, destinationOffset, offset, length)
        if (length == 0) return 0
        // The address is read after the check and used at once, so heap growth cannot move it.
        readBytesInto(m, ffkmp_packet_data(m, p) + offset, destination, length, destinationOffset)
        return length
    }

    public actual fun sideData(type: PacketSideDataType): ByteArray? {
        val m = module()
        val p = alive()
        val code = type.avValue
        val size = ffkmp_packet_side_data(m, p, code, 0, 0)
        if (size == NO_SIDE_DATA) return null
        if (size < 0) throw FFmpegException(webAvError(m, size, "reading packet side data"))
        if (size == 0) return ByteArray(0)
        val buffer = wasmAlloc(m, size)
        try {
            val copied = ffkmp_packet_side_data(m, p, code, buffer, size)
            if (copied < 0) throw FFmpegException(webAvError(m, copied, "reading packet side data"))
            return readBytes(m, buffer, copied)
        } finally {
            wasmFree(m, buffer)
        }
    }

    actual override fun close() {
        val p = pointer
        if (p != 0) {
            pointer = 0
            WebReaper.forget(this, owner, WebReaper.PACKET, counted)
            val m = module()
            ffkmp_packet_unref(m, p)
            ffkmp_packet_free(m, p)
        }
    }

    public actual companion object {
        public actual fun of(
            bytes: ByteArray,
            timeBase: Rational,
            pts: Long,
            dts: Long,
            isKeyframe: Boolean,
            duration: Long,
            streamIndex: Int,
        ): Packet {
            requirePacketParts(bytes, timeBase, duration, streamIndex)
            val m = requireModule()
            val made = allocated(ffkmp_packet_alloc(m), "a packet")
            try {
                val rc = withBytes(m, bytes) { ffkmp_packet_set_data(m, made, it, bytes.size) }
                if (rc < 0) throw FFmpegException(webAvError(m, rc, "a packet of ${bytes.size} bytes"))
                ffkmp_packet_set_pts(m, made, pts)
                ffkmp_packet_set_dts(m, made, dts)
                ffkmp_packet_set_duration(m, made, duration)
                ffkmp_packet_set_keyframe(m, made, if (isKeyframe) 1 else 0)
                ffkmp_packet_set_stream_index(m, made, streamIndex)
                return Packet(made, timeBase)
            } catch (failure: Throwable) {
                ffkmp_packet_free(m, made)
                throw failure
            }
        }
    }
}

public actual enum class SeekDirection {
    Backward,
    Forward,
    Any,
}

public actual class PacketReader internal constructor(
    private val source: MediaSource,
    private val context: Int,
    private var wanted: Set<Int>,
    /** The container's own origin, so [seek] can convert the public timeline onto it. */
    private val startTimeMicros: Long,
    private val lifetime: SourceLifetime,
    /** Returns the source's demux-cursor lease. Called exactly once, from [close]. */
    private val onClosed: () -> Unit = {},
) : AutoCloseable {

    /** The codec module that holds this reader's container, also after the page loaded another one. */
    private val owner: JsAny? = moduleInUseOrNull()

    private fun module(): JsAny = owner ?: requireModule()

    private var closed = false

    /** The packets of the streams FFmpeg added while this reader read, until the caller chooses (#151). */
    private val held = HeldPackets<Int>(
        sizeOf = { ffkmp_packet_size(module(), it) },
        free = { packet -> module().let { ffkmp_packet_unref(it, packet); ffkmp_packet_free(it, packet) } },
    )

    public actual fun read(): Packet? = readUsing { m, context, packet -> ffkmp_fmt_read_frame(m, context, packet) }

    /** [read] with FFmpeg's read call given by the caller, which an asynchronous runtime waits for. */
    internal inline fun readUsing(readFrame: (JsAny, Int, Int) -> Int): Packet? {
        check(!closed) { "PacketReader is closed" }
        lifetime.check("packet reader")
        val m = module()
        settleWaiting(seeking = false)
        held.next(wanted)?.let { (index, packet) -> return deliver(m, index, packet) }
        val eof = ffkmp_averror_eof(m)
        while (true) {
            val packet = allocated(ffkmp_packet_alloc(m), "a packet")
            source.beginDemuxOperation()
            val rc = readFrame(m, context, packet)
            if (rc < 0) {
                ffkmp_packet_free(m, packet)
                if (rc == eof) return null
                if (source.readsOnAfter(rc)) continue
                throw source.demuxFailure(rc, "reading a packet")
            }
            source.packetRead(m, packet)
            val index = ffkmp_packet_stream_index(m, packet)
            try {
                held.added(source.table.afterRead(index))
                source.mendTimes(m, packet)
            } catch (failure: Throwable) {
                ffkmp_packet_unref(m, packet)
                ffkmp_packet_free(m, packet)
                throw failure
            }
            if (index in wanted) return deliver(m, index, packet)
            if (held.isWaiting(index)) {
                held.hold(index, packet)
                continue
            }
            // Not a stream this reader was opened for: drop it and keep going rather than hand the
            // caller a packet it would have to filter itself.
            ffkmp_packet_unref(m, packet)
            ffkmp_packet_free(m, packet)
        }
    }

    /** Hands out [packet], with the changes it is the first packet after. */
    private fun deliver(m: JsAny, index: Int, packet: Int): Packet {
        // A change a skipped packet's read made waits, raised, for the next packet handed out.
        val changes = try {
            source.takeTagChanges(index)
        } catch (failure: Throwable) {
            ffkmp_packet_unref(m, packet)
            ffkmp_packet_free(m, packet)
            throw failure
        }
        val newStreams = source.table.takeStreamsChange()
        if (newStreams != null) held.announce()
        // The stream's entry as it stands, which an entry read again at its first packet updates.
        val timeBase = source.table.streams.getOrNull(index)?.timeBase ?: MICRO
        return Packet(packet, timeBase, changes?.container, changes?.stream, newStreams, source.table.takeProgramsChange())
    }

    /**
     * Settles the streams a packet announced, at a read or a seek: the ones the caller did not
     * select are skipped from now on, and their held packets, and at a seek every held packet, go.
     */
    private fun settleWaiting(seeking: Boolean) {
        if (seeking) source.sought()
        if (!held.hasDecisions) return
        val before = wanted + held.waitingStreams
        if (held.decide(wanted, seeking)) {
            source.applyPacketReaderSelection(wanted + held.waitingStreams, before)
        }
    }

    public actual fun seek(micros: Long, direction: SeekDirection, notEarlierThan: Long?) {
        seekUsing(micros, direction, notEarlierThan) { m, context, min, target, max, flags ->
            ffkmp_fmt_seek_file(m, context, -1, min, target, max, flags)
        }
    }

    /** [seek] with FFmpeg's seek call given by the caller, which an asynchronous runtime waits for. */
    internal inline fun seekUsing(
        micros: Long,
        direction: SeekDirection,
        notEarlierThan: Long?,
        seekFile: (JsAny, Int, Long, Long, Long, Int) -> Int,
    ) {
        check(!closed) { "PacketReader is closed" }
        lifetime.check("packet reader")
        val m = module()
        // Content-relative in, container-absolute out. The public timeline starts at zero and the
        // container's may not, so a file whose first timestamp is not zero was seeking to the wrong
        // place by exactly its start time: MPEG-TS captures above all.
        val (min, target, max) = seekWindow(micros, direction, notEarlierThan, startTimeMicros)
        settleWaiting(seeking = true)
        val flags = when (direction) {
            SeekDirection.Backward -> ffkmp_avseek_flag_backward(m)
            SeekDirection.Any -> ffkmp_avseek_flag_any(m)
            SeekDirection.Forward -> 0
        }
        source.beginDemuxOperation()
        val rc = seekFile(m, context, min, target, max, flags)
        if (rc < 0) throw source.demuxFailure(rc, "seeking to ${micros}us")
    }

    public actual val canSeekToByte: Boolean = ffkmp_fmt_can_seek_to_byte(module(), context) != 0

    public actual fun seekToByte(position: Long) {
        seekToByteUsing(position) { m, context, min, target, max, flags ->
            ffkmp_fmt_seek_file(m, context, -1, min, target, max, flags)
        }
    }

    /** [seekToByte] with FFmpeg's seek call given by the caller, which an asynchronous runtime waits for. */
    internal inline fun seekToByteUsing(position: Long, seekFile: (JsAny, Int, Long, Long, Long, Int) -> Int) {
        check(!closed) { "PacketReader is closed" }
        lifetime.check("packet reader")
        checkByteSeek(position, canSeekToByte)
        val m = module()
        settleWaiting(seeking = true)
        source.beginDemuxOperation()
        val rc = seekFile(m, context, position, position, position, AVSEEK_FLAG_BYTE)
        if (rc < 0) throw source.demuxFailure(rc, "seeking to byte $position")
    }

    internal actual fun rewindToFirstByte(): Int =
        rewindUsing { m, context, min, target, max, flags -> ffkmp_fmt_seek_file(m, context, -1, min, target, max, flags) }

    /** [rewindToFirstByte] with FFmpeg's seek call given by the caller, which an asynchronous runtime waits for. */
    internal inline fun rewindUsing(seekFile: (JsAny, Int, Long, Long, Long, Int) -> Int): Int {
        check(!closed) { "PacketReader is closed" }
        lifetime.check("packet reader")
        val m = module()
        settleWaiting(seeking = true)
        source.beginDemuxOperation()
        return seekFile(m, context, 0L, 0L, 0L, AVSEEK_FLAG_BYTE)
    }

    public actual fun reselect(streams: List<StreamInfo>) {
        check(!closed) { "PacketReader is closed" }
        lifetime.check("packet reader")
        val next = canonicalPacketSelection(source.table, streams)
        val previous = wanted
        // A stream FFmpeg added keeps coming through until a read settles it, selected or not.
        val waiting = held.waitingStreams
        source.applyPacketReaderSelection(next.keys + waiting, previous + waiting)
        // The set remains the exact delivery gate even for demuxers that ignore discard hints.
        wanted = next.keys
    }

    actual override fun close() {
        if (closed) return
        closed = true
        // Exactly once, and even if the source is already gone: the lease lives on the source
        // object, not in the container, so returning it is always safe and always owed.
        try {
            held.clear()
        } finally {
            onClosed()
        }
    }
}

public actual class StreamDecoder internal constructor(
    private val context: Int,
    public actual val stream: StreamInfo,
    private val lifetime: SourceLifetime,
    /** The frame [receive] decodes into. This decoder frees it. */
    private val frame: Int,
    private val corruptData: CorruptData = CorruptData.Skip,
    /** The time base that packets must have, for a stream that the caller described. */
    private val described: Rational? = null,
) : AutoCloseable {

    /** The codec module that holds this decoder, also after the page loaded another one. */
    private val owner: JsAny? = moduleInUseOrNull()

    private fun module(): JsAny = owner ?: requireModule()

    init {
        owner?.let { countOpen(it, 1) }
    }

    /** The web build carries no hardware decoder, so it has no route. */
    internal actual val hardwareRoute: Int get() = HardwareRouteState.NONE

    public actual var isDrained: Boolean = false
        private set

    public actual var corruptDataSkipped: Long = 0L
        private set

    /**
     * The one place damaged data is decided about.
     *
     * This backend used to map damage to `Internal` in some paths and swallow it in others, which
     * was a third behaviour on top of the two the other backends had. All three now agree.
     */
    private inline fun noteCorruptData(failure: () -> FFmpegException) {
        if (corruptData == CorruptData.Fail) throw failure()
        corruptDataSkipped++
    }

    private var closed = false

    private fun alive() {
        check(!closed) { "StreamDecoder is closed" }
        lifetime.check("decoder")
    }

    public actual fun send(packet: Packet?): Boolean {
        alive()
        val m = module()
        // A null packet is the drain signal. A CLOSED packet is a caller mistake, and reading its
        // raw pointer turned the second into the first: closing a packet and sending it began the
        // drain instead of failing, so a stream could end early and silently.
        val pointer = if (packet == null) {
            0
        } else {
            check(packet.pointer != 0) { "Packet is closed" }
            packet.pointer
        }
        // After the liveness check, because reading the index of a closed packet is the worse
        // failure of the two and deserves its own message.
        requireOwnStream(packet, stream, described)
        val damaged = packet?.isDamaged == true
        if (damaged && corruptData == CorruptData.Fail) throw damagedPacket(stream.index)
        val rc = ffkmp_codecctx_send_packet(m, context, pointer)
        return when {
            rc == 0 -> {
                if (damaged) corruptDataSkipped++
                true
            }
            // Not consumed. The caller must drain and offer this SAME input again, which is why
            // nothing here may record progress: marking the decoder drained on an EAGAIN drain
            // signal ended the stream while the decoder still held frames.
            rc == ffkmp_averror_eagain(m) -> false
            // Already drained. A second drain signal asks for nothing, but a real packet would
            // vanish, so it is refused until flush (#259).
            rc == ffkmp_averror_eof(m) -> {
                check(packet == null) { DRAINED_DECODER_SEND }
                true
            }
            // Same tolerance the JVM and Native backends apply: a packet the decoder cannot use is
            // not a reason to abandon the file, and refusing it here would strand the caller.
            ffkmp_codecctx_is_damage(m, context, rc) != 0 -> {
                noteCorruptData { damagedData(webAvError(m, rc, "decoding")) }
                true
            }
            // Typed from FFmpeg's code, as on the JVM and native backends (#244).
            else -> throw FFmpegException(webAvError(m, rc, "sending a packet"))
        }
    }

    public actual fun receive(): Frame? {
        alive()
        val m = module()
        while (true) {
            val rc = ffkmp_codecctx_receive_frame(m, context, frame)
            // Only the codec's own EOF ends the stream, and only here. EAGAIN means "not yet", which
            // is the opposite answer and used to be indistinguishable from it.
            if (rc == ffkmp_averror_eof(m)) {
                isDrained = true
                return null
            }
            if (rc == ffkmp_averror_eagain(m)) return null
            // More pictures can wait behind a damaged one, and null would say there are none (#376).
            if (rc >= 0) break
            if (ffkmp_codecctx_is_damage(m, context, rc) == 0) throw FFmpegException(webAvError(m, rc, "receiving a frame"))
            noteCorruptData { damagedData(webAvError(m, rc, "decoding")) }
        }
        if (ffkmp_frame_is_damaged(m, frame) != 0) noteCorruptData { damagedFrame(stream.index) }
        // A file with no presentation times, such as AVI, has the time of a frame only here (#335).
        ffkmp_frame_use_best_effort_ts(m, frame)
        // The decoder reuses its frame, so the caller gets a clone it owns outright. Handing out
        // the shared one would make the next receive() mutate a frame the caller still holds.
        val owned = allocated(io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_clone(m, frame), "a decoded frame")
        stream.video?.containerPixelShape?.let { ffkmp_frame_set_sample_aspect_ratio(m, owned, it.num, it.den) }
        return Frame(owned, stream.index, stream.type, stream.timeBase)
    }

    public actual fun flush() {
        alive()
        ffkmp_codecctx_flush(module(), context)
        corruptDataSkipped = 0L
        isDrained = false
    }

    public actual fun setSkipFrame(skip: io.github.yuroyami.kiteffmpeg.dsl.DecoderSkip) {
        alive()
        requireSkippableStream(stream)
        val m = module()
        val rc = withCString(m, "skip_frame") { k -> withCString(m, skip.ff) { v -> ffkmp_codecctx_set_opt(m, context, k, v) } }
        if (rc < 0) throw FFmpegException(webAvError(m, rc, "av_opt_set ('skip_frame')"))
    }

    actual override fun close() {
        if (closed) return
        closed = true
        owner?.let { countOpen(it, -1) }
        val m = module()
        ffkmp_frame_free(m, frame)
        // Unconditional: this context was allocated here with avcodec_alloc_context3, and closing
        // the container frees the format context and its streams, never a caller's codec context.
        // Skipping it when the source went first leaked one context per decoder.
        ffkmp_codecctx_free(m, context)
    }

    public actual companion object {
        public actual fun open(
            codec: CodecId,
            codecExtradata: ByteArray?,
            video: VideoStreamInfo?,
            audio: AudioStreamInfo?,
            timeBase: Rational,
            streamIndex: Int,
            threadCount: Int,
            lowDelay: Boolean,
            decoder: DecoderId?,
            options: io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions?,
            hardware: HardwareAccel?,
            corruptData: CorruptData,
            hardwareDevice: String?,
        ): StreamDecoder {
            refuseHardware(hardware)
            requireHardwareFor(hardwareDevice, hardware)
            val stream = describedStream(codec, codecExtradata, video, audio, timeBase, streamIndex)
            val m = requireModule()
            val facts = stream.describedFacts(
                pixelFormat = { format -> withCString(m, format.name) { ffkmp_pix_fmt_from_name(m, it) } },
                sampleFormat = { format -> withCString(m, format.name) { ffkmp_sample_fmt_from_name(m, it) } },
            )
            val codecId = withCString(m, codec.name) { ffkmp_codec_id_by_name(m, it) }
            // No container stands behind this decoder, so its lifetime never ends before its own close.
            return openStreamDecoder(
                m, codecId, stream, threadCount, lowDelay, decoder, options, SourceLifetime(), corruptData, described = timeBase,
            ) { context ->
                val known = wasmAlloc(m, facts.size * 4)
                val code = try {
                    facts.forEachIndexed { place, fact -> writeInt32(m, known + place * 4, fact) }
                    val extradata = stream.codecExtradata ?: ByteArray(0)
                    withCString(m, codec.name) { name ->
                        withBytes(m, extradata) { ffkmp_codecctx_describe(m, context, name, it, extradata.size, known) }
                    }
                } finally {
                    wasmFree(m, known)
                }
                if (code < 0) throw refusedDescription(stream, code)
            }
        }
    }
}

/** Refuses [hardware], because the browser gives the module no hardware decoder. */
internal fun refuseHardware(hardware: HardwareAccel?) {
    if (hardware != null) {
        throw FFmpegException(
            FFmpegError.Unsupported(
                0,
                "the web backend has no hardware decoding, so ${hardware.name} cannot be honoured. " +
                    "Open the decoder without one, or ask the browser to decode instead.",
            ),
        )
    }
}

/** Opens a decoder of [codecId] in the module [m], whose parameters [describe] gives to its context. */
internal fun openStreamDecoder(
    m: JsAny,
    codecId: Int,
    stream: StreamInfo,
    threadCount: Int,
    lowDelay: Boolean,
    decoder: DecoderId?,
    options: io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions?,
    lifetime: SourceLifetime,
    corruptData: CorruptData,
    described: Rational? = null,
    describe: (Int) -> Unit,
): StreamDecoder {
    // The exact decoder seam the common contract describes, implemented rather than skipped.
    val codec = if (decoder == null) {
        ffkmp_find_decoder_by_id(m, codecId)
    } else {
        val named = withCString(m, decoder.name) { ffkmp_find_decoder_by_name(m, it) }
        if (named == 0) {
            throw FFmpegException(
                FFmpegError.DecoderNotFound(0, decoderNotFoundMessage(stream.codec, requested = decoder)),
            )
        }
        if (ffkmp_codec_id(m, named) != codecId) {
            throw wrongCodecDecoder(stream.codec, decoder)
        }
        named
    }
    if (codec == 0) {
        throw FFmpegException(
            FFmpegError.DecoderNotFound(0, decoderNotFoundMessage(stream.codec, requested = null)),
        )
    }
    val ctx = allocated(ffkmp_codecctx_alloc(m, codec), "a decoder")
    val frame = try {
        // What FFmpeg logged while it refused rides on the exception (#170).
        withLoggedReason {
            describe(ctx)
            stream.packetTimeBaseOption?.let { base ->
                val rc = withCString(m, "pkt_timebase") { k -> withCString(m, base) { v -> ffkmp_codecctx_set_opt(m, ctx, k, v) } }
                if (rc < 0) throw FFmpegException(webAvError(m, rc, "av_opt_set ('pkt_timebase')"))
            }
            if (lowDelay) ffkmp_codecctx_set_low_delay(m, ctx, 1)
            if (threadCount >= 1) ffkmp_codecctx_set_threads(m, ctx, 1, 0)
            // Typed options through the same av_opt_set funnel the other backends use, between
            // context creation and open, which is where FFmpeg wants them.
            options.pairsFor(stream, null, decoder).forEach { (key, value) ->
                val rc = withCString(m, key) { k -> withCString(m, value) { v -> ffkmp_codecctx_set_opt(m, ctx, k, v) } }
                if (rc < 0) {
                    throw FFmpegException(
                        FFmpegError.InvalidArgument(rc, "av_opt_set ('$key') was refused with $rc"),
                    )
                }
            }
            val openRc = ffkmp_codecctx_open(m, ctx, codec)
            if (openRc < 0) throw FFmpegException(webAvError(m, openRc, "avcodec_open2"))
        }
        // Inside the try, so that a module with no room for the frame gives the context back.
        allocated(ffkmp_frame_alloc(m), "the frame of a decoder")
    } catch (failure: Throwable) {
        ffkmp_codecctx_free(m, ctx)
        throw failure
    }
    return StreamDecoder(ctx, stream, lifetime, frame, corruptData, described)
}

/**
 * The lifetime of the container every reader and decoder borrows from.
 *
 * These hold the `AVFormatContext` as a raw address, and `MediaSource.close()` frees it. Without
 * this, a reader used after its source was closed would read freed memory and answer plausible
 * nonsense, which is exactly the failure the generation-tagged handle table exists to prevent on
 * the JNI side. The web backend does not route through that table, so it owes the
 * same guarantee in Kotlin: one flag the parent clears and every child checks first.
 */
internal class SourceLifetime {
    var isOpen: Boolean = true
        private set

    fun closed() {
        isOpen = false
    }

    /** Throws IllegalStateException, like every other use of a closed object on every backend. */
    fun check(what: String) {
        check(isOpen) {
            "this $what outlived the MediaSource it came from. The container was closed, " +
                "so its context is freed and using it would read released memory."
        }
    }
}
