package io.github.yuroyami.kiteffmpeg

import cnames.structs.kc_interrupt
import cnames.structs.kc_io_tags
import cnames.structs.kc_subtitle_converter
import ffmpeg.ffkmp_fmt_index_count
import ffmpeg.ffkmp_fmt_protection_info
import ffmpeg.ffkmp_fmt_size
import ffmpeg.ffkmp_fmt_next_keyframe
import ffmpeg.ffkmp_fmt_read_at
import ffmpeg.ffkmp_subtitle_converter_open
import ffmpeg.ffkmp_subtitle_decoder_open3
import ffmpeg.ffkmp_codec_id_name
import ffmpeg.ffkmp_codec_id
import ffmpeg.ffkmp_codecctx_alloc
import ffmpeg.ffkmp_codecctx_free
import ffmpeg.ffkmp_codecctx_from_par
import ffmpeg.ffkmp_codecctx_is_damage
import ffmpeg.ffkmp_codecctx_route_state
import ffmpeg.ffkmp_codecctx_set_opt
import ffmpeg.ffkmp_codecctx_limit_pictures
import ffmpeg.ffkmp_codecctx_set_threads
import ffmpeg.ffkmp_codecctx_open
import ffmpeg.ffkmp_codecctx_receive_frame
import ffmpeg.ffkmp_codecctx_send_packet
import ffmpeg.ffkmp_codecpar_bit_rate
import ffmpeg.ffkmp_fmt_bit_rate
import ffmpeg.ffkmp_codecpar_field_order
import ffmpeg.ffkmp_codecpar_bit_depth
import ffmpeg.ffkmp_codecpar_ch_layout_mask
import ffmpeg.ffkmp_codecpar_ch_layout_text
import ffmpeg.ffkmp_codecpar_content_light
import ffmpeg.ffkmp_codecpar_mastering_display
import ffmpeg.ffkmp_codecpar_alpha_mode
import ffmpeg.ffkmp_codecpar_chroma_location
import ffmpeg.ffkmp_codecpar_chroma_subsampling
import ffmpeg.ffkmp_codecpar_channels
import ffmpeg.ffkmp_codecpar_codec_id
import ffmpeg.ffkmp_codecpar_codec_type
import ffmpeg.ffkmp_codecpar_color_primaries
import ffmpeg.ffkmp_codecpar_color_range
import ffmpeg.ffkmp_codecpar_color_space
import ffmpeg.ffkmp_codecpar_color_transfer
import ffmpeg.ffkmp_codecpar_extradata
import ffmpeg.ffkmp_codecpar_format
import ffmpeg.ffkmp_codecpar_height
import ffmpeg.ffkmp_codecpar_level
import ffmpeg.ffkmp_codecpar_bits_per_sample
import ffmpeg.ffkmp_codecpar_initial_padding
import ffmpeg.ffkmp_codecpar_profile
import ffmpeg.ffkmp_codecpar_profile_name
import ffmpeg.ffkmp_codecpar_seek_preroll
import ffmpeg.ffkmp_codecpar_sample_aspect_ratio
import ffmpeg.ffkmp_codecpar_sample_rate
import ffmpeg.ffkmp_codecpar_width
import ffmpeg.ffkmp_find_decoder_by_id
import ffmpeg.ffkmp_find_decoder_by_name
import ffmpeg.ffkmp_frame_is_damaged
import ffmpeg.ffkmp_frame_set_pts
import ffmpeg.ffkmp_frame_set_sample_aspect_ratio
import ffmpeg.ffkmp_frame_use_best_effort_ts
import ffmpeg.ffkmp_media_type_attachment
import ffmpeg.ffkmp_media_type_audio
import ffmpeg.ffkmp_media_type_data
import ffmpeg.ffkmp_media_type_subtitle
import ffmpeg.ffkmp_media_type_video
import ffmpeg.ffkmp_packet_alloc
import ffmpeg.ffkmp_packet_dts
import ffmpeg.ffkmp_packet_duration
import ffmpeg.ffkmp_packet_free
import ffmpeg.ffkmp_packet_move_ref
import ffmpeg.ffkmp_packet_pos
import ffmpeg.ffkmp_packet_pts
import ffmpeg.ffkmp_packet_set_dts
import ffmpeg.ffkmp_packet_set_pts
import ffmpeg.ffkmp_packet_size
import ffmpeg.ffkmp_packet_stream_index
import ffmpeg.ffkmp_packet_unref
import ffmpeg.ffkmp_rescale_q
import ffmpeg.ffkmp_fmt_close_input
import ffmpeg.ffkmp_fmt_close_input_io
import ffmpeg.ffkmp_fmt_nested_io_available
import ffmpeg.ffkmp_fmt_open_input_io2
import ffmpeg.ffkmp_io_tag
import ffmpeg.ffkmp_fmt_duration
import ffmpeg.ffkmp_fmt_duration_origin
import ffmpeg.ffkmp_fmt_exported_bytes
import ffmpeg.ffkmp_fmt_find_stream_info2
import ffmpeg.ffkmp_fmt_iformat_name
import ffmpeg.ffkmp_fmt_is_seekable
import ffmpeg.ffkmp_dict_free
import ffmpeg.ffkmp_dict_get
import ffmpeg.ffkmp_dict_entry_key
import ffmpeg.ffkmp_fmt_chapter_count
import ffmpeg.ffkmp_fmt_chapter_get
import ffmpeg.ffkmp_fmt_chapter_metadata
import ffmpeg.ffkmp_fmt_program_count
import ffmpeg.ffkmp_fmt_program_get
import ffmpeg.ffkmp_fmt_program_metadata
import ffmpeg.ffkmp_fmt_program_stream
import ffmpeg.ffkmp_fmt_open_input2
import ffmpeg.ffkmp_interrupt_free
import ffmpeg.ffkmp_interrupt_new
import ffmpeg.ffkmp_interrupt_raise
import ffmpeg.ffkmp_fmt_metadata
import ffmpeg.ffkmp_fmt_nb_streams
import ffmpeg.ffkmp_fmt_open_input
import ffmpeg.ffkmp_fmt_interrupt
import ffmpeg.ffkmp_fmt_cut
import ffmpeg.ffkmp_fmt_read_state
import ffmpeg.ffkmp_fmt_read_frame
import ffmpeg.ffkmp_fmt_seek_file
import ffmpeg.ffkmp_fmt_take_tag_changes
import ffmpeg.ffkmp_fmt_layout_stamp
import ffmpeg.KC_LAYOUT_TEXT_SIZE
import ffmpeg.KC_OPTION_NOT_FOUND
import ffmpeg.KC_TAGS_CONTAINER
import ffmpeg.KC_TAGS_STREAM
import ffmpeg.ffkmp_fmt_read_pause
import ffmpeg.ffkmp_fmt_read_play
import ffmpeg.ffkmp_fmt_read_progress
import ffmpeg.ffkmp_fmt_seek_micros
import ffmpeg.ffkmp_fmt_clock_restarts
import ffmpeg.ffkmp_fmt_generate_pts
import ffmpeg.ffkmp_fmt_start_time
import ffmpeg.ffkmp_fmt_stream
import ffmpeg.ffkmp_stream_avg_frame_rate
import ffmpeg.ffkmp_stream_codecpar
import ffmpeg.ffkmp_stream_duration_micros
import ffmpeg.ffkmp_stream_index
import ffmpeg.ffkmp_stream_guess_frame_rate
import ffmpeg.ffkmp_stream_has_alpha
import ffmpeg.ffkmp_stream_metadata
import ffmpeg.ffkmp_stream_discard_all
import ffmpeg.ffkmp_stream_discard_none
import ffmpeg.ffkmp_stream_disposition
import ffmpeg.ffkmp_stream_id
import ffmpeg.ffkmp_stream_mirrored
import ffmpeg.ffkmp_stream_nb_frames
import ffmpeg.ffkmp_stream_rotation_degrees
import ffmpeg.ffkmp_stream_start_time
import ffmpeg.ffkmp_stream_sample_aspect_ratio
import ffmpeg.ffkmp_stream_time_base
import ffmpeg.ffkmp_dict_entry_key
import ffmpeg.ffkmp_dict_entry_value
import ffmpeg.ffkmp_dict_get
import ffmpeg.kc_codec_ctx
import ffmpeg.kc_codec_par
import ffmpeg.kc_dict
import ffmpeg.kc_fmt_ctx
import ffmpeg.kc_io_opener
import ffmpeg.kc_packet
import ffmpeg.kc_stream
import io.github.yuroyami.kiteffmpeg.dsl.pairsFor
import io.github.yuroyami.kiteffmpeg.dsl.refuseSeekBreakingOptions
import io.github.yuroyami.kiteffmpeg.dsl.unusedOptions
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.get
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.cstr
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.Arena
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocPointerTo
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.pointed
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.staticCFunction
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException

public actual class MediaSource internal constructor(
    private val ctx: CPointer<kc_fmt_ctx>,
    openStreams: List<StreamInfo>,
    public actual val formatName: String,
    metadata: Map<String, String>,
    // toRelativeMicros, toAbsoluteMicros and seekWindow are the only places that apply this offset.
    public actual val startTimeMicros: Long,
    public actual val chapters: List<Chapter> = emptyList(),
    public actual val streamGroups: List<StreamGroup> = emptyList(),
    public actual val matroska: MatroskaSegment? = null,
    openPrograms: List<Program> = emptyList(),
    public actual val unusedOpenOptions: List<String> = emptyList(),
    /**
     * Non-null exactly for custom-io opens: close then uses ffkmp_fmt_close_input_io,
     * and this runs AFTER it to dispose the StableRef and close the caller's byte source.
     */
    private val ioCleanup: (() -> Unit)? = null,
    /** The bridge state of a custom-io open, whose parked exception explains a failed read. */
    private val ioState: ByteSourceState? = null,
    /** The path or address this source was opened from, or null for a byte source; a sink compares it (#146). */
    internal val inputPath: String? = null,
    internal val tagDecoder: TagDecoder? = null,
    /** What the caller set for the pixels of a picture, or 0 for the defaults. */
    private val maxPicturePixels: Int = 0,
) : AutoCloseable {

    /** The stream and programme lists as reads change them (#151). */
    internal val table: StreamTable = StreamTable(
        openStreams,
        openPrograms,
        readStamp = { ffkmp_fmt_layout_stamp(ctx) },
        readCount = { ffkmp_fmt_nb_streams(ctx).toInt() },
        readEntry = { index -> readStreamEntry(ctx, index, tagDecoder) },
        readPrograms = { streams -> readPrograms(ctx, streams, tagDecoder) },
    )

    /** The length as reads change it (#471). Read only while the source is open. */
    internal val duration = LiveDuration({ ffkmp_fmt_duration(ctx) }, { ffkmp_fmt_duration_origin(ctx) })

    public actual val durationMicros: Long? get() = duration.micros
    public actual val durationOrigin: DurationOrigin? get() = duration.origin
    public actual val streams: List<StreamInfo> get() = table.streams
    public actual val programs: List<Program> get() = table.programs

    /**
     * Starts one demuxer call. What a call that FFmpeg recovered from threw belongs to that call, so
     * it is no cause of a failure of this one (#535).
     */
    internal fun beginDemuxOperation() {
        ioState?.forgetFailures()
    }

    /**
     * The exception for a read, seek or probe on this source that failed with [code]. When the
     * source reads a [MediaByteSource], the exception that source threw becomes the cause, because
     * FFmpeg itself only received an error code.
     */
    internal fun demuxFailure(code: Int): FFmpegException =
        FFmpegException(avError(code), ioState?.takeFailure())

    /** Media-relative microseconds → the absolute microsecond timestamp the demuxer speaks. */
    internal fun toAbsoluteMicros(relativeMicros: Long): Long = relativeMicros.onClockFrom(startTimeMicros)

    /**
     * Guards the {closed, demuxing} state machine. The demuxer is a single cursor, so exactly
     * one decode pass may run at a time. Seek is rejected while a pass runs. Close is rejected
     * until the pass ends. These checks turn native crashes into [IllegalStateException]s.
     */
    private val stateLock = SynchronizedObject()
    private var closed = false
    private var demuxing = false
    private var readerActive = false

    /** The open reader, which [close] closes first (#448). Null while [openPacketReader] still makes it. */
    @KiteFFmpegLowLevelApi
    private var openReader: PacketReader? = null

    /** Whether a [pause] is in effect, so that [resume] reaches FFmpeg only to lift one. */
    private var paused = false

    /** What the open read, replaced by each read that brings new container tags (#135). */
    @Volatile
    private var tags: Map<String, String> = metadata

    public actual val metadata: Map<String, String> get() = tags

    /**
     * Lowers the tag changes the read just made raised, for the context and for stream
     * [streamIndex], replaces [metadata] when the container's changed, and answers the new sets, or
     * null when nothing changed (#135). An index of -1 lowers every stream's change and answers
     * none of them, which is how a decode flow, which hands out no packet to carry them, drops them.
     */
    internal fun takeTagChanges(streamIndex: Int): TagChanges? {
        val changes = ffkmp_fmt_take_tag_changes(ctx, streamIndex)
        if (changes == 0) return null
        val container = if (changes and KC_TAGS_CONTAINER != 0) {
            readMetadata(ffkmp_fmt_metadata(ctx), tagDecoder).also { tags = it }
        } else null
        val stream = if (changes and KC_TAGS_STREAM != 0 && streamIndex >= 0) {
            readMetadata(ffkmp_fmt_stream(ctx, streamIndex.toUInt())?.let { ffkmp_stream_metadata(it) }, tagDecoder)
        } else null
        return TagChanges(container, stream)
    }

    /** Where the demuxer stands, for the times of a stream that states none (#362). */
    private val cursor = CursorTime()

    private fun beginDemux() = synchronized(stateLock) {
        check(!closed) { "MediaSource is closed" }
        check(!demuxing) {
            "Another decode flow is already collecting on this MediaSource. The demuxer is a " +
                "single cursor. Use decodeStreams(listOf(a, b)) to read several streams in one pass."
        }
        check(!readerActive) {
            "A PacketReader is open on this MediaSource and owns the demuxer cursor. Close it " +
                "before using the batch decode API."
        }
        demuxing = true
        mender.startRead()
    }

    private fun endDemux() = synchronized(stateLock) {
        demuxing = false
        cursor.moved()
    }

    @OptIn(KiteFFmpegLowLevelApi::class)
    internal fun endPacketReader() = synchronized(stateLock) {
        readerActive = false
        openReader = null
        cursor.moved()
    }

    /** Applies a new live-reader selection and restores [previous] if any backend step fails. */
    internal fun applyPacketReaderSelection(selected: Set<Int>, previous: Set<Int>): Unit =
        synchronized(stateLock) {
            check(!closed) { "MediaSource is closed" }
            check(readerActive) { "This MediaSource has no active PacketReader" }
            try {
                setStreamDiscardSelection(selected)
            } catch (failure: Throwable) {
                try {
                    setStreamDiscardSelection(previous)
                } catch (rollback: Throwable) {
                    failure.addSuppressed(rollback)
                }
                throw failure
            }
        }

    private fun setStreamDiscardSelection(selected: Set<Int>) {
        val wanted = selected + mender.streams
        for (info in streams) {
            val stream = ffkmp_fmt_stream(ctx, info.index.toUInt())
                ?: throw FFmpegException(
                    FFmpegError.Internal("FFmpeg lost stream index ${info.index} from this MediaSource"),
                )
            if (info.index in wanted) {
                ffkmp_stream_discard_none(stream)
            } else {
                ffkmp_stream_discard_all(stream)
            }
        }
    }

    /**
     * Undoes the stream selection [openPacketReader] applied, putting every stream back on
     * AVDISCARD_DEFAULT.
     *
     * The discard flags live on the demuxer, not on the reader, so a reader that did not restore
     * them would leave the source permanently unable to read the streams it had not selected: the
     * batch decode API would return zero frames for them and report no error, because a discarded
     * packet is skipped inside libavformat and looks exactly like a stream with nothing in it.
     */
    internal fun restoreStreamDiscardDefaults(): Unit = synchronized(stateLock) {
        check(!closed) { "MediaSource is closed" }
        setStreamDiscardSelection(streams.mapTo(HashSet()) { it.index })
    }


    /**
     * Read once at open, because it cannot change afterwards and because reading it lazily would
     * mean touching the format context, which [close] frees.
     */
    public actual val bitrateBps: Long? = ffkmp_fmt_bit_rate(ctx).takeIf { it > 0L }

    public actual val isSeekable: Boolean = ffkmp_fmt_is_seekable(ctx) != 0

    public actual val primaryVideo: StreamInfo? get() = TrackSelector.Default.selectVideo(streams)
    public actual val primaryAudio: StreamInfo? get() = TrackSelector.Default.selectAudio(streams, programs, primaryVideo)

    public actual var corruptData: CorruptData = CorruptData.Skip

    public actual var corruptDataSkipped: Long = 0L
        internal set

    /** The one place the batch flows decide about damaged data. */
    private val divergences = DivergenceRecorder()

    public actual val streamDivergences: List<StreamDivergence> get() = divergences.found

    /** Compares the first frame of [stream] with what the container declared. */
    internal actual fun noteDecoded(stream: StreamInfo, info: () -> FrameInfo): Unit = divergences.observe(stream, info)

    internal fun noteCorruptData(failure: () -> FFmpegException) {
        if (corruptData == CorruptData.Fail) throw failure()
        corruptDataSkipped++
    }

    /** The streams whose decoder refused something as damaged. */
    internal val refused: MutableSet<Int> = mutableSetOf()

    /** For [soundLayouts]. */
    internal var layoutsAtStart: LatestSoundLayouts? = null

    private val damaged = DamagedStretch()

    /** Whether the read that answered [code] is made again, after a damaged stretch that is then counted (#328). */
    internal fun readsOnAfter(code: Int): Boolean =
        damaged.readsOn(code, corruptData) { ffkmp_fmt_read_progress(ctx) }.also { if (it) corruptDataSkipped++ }

    /** A read gave [packet]. */
    internal fun packetRead(packet: CPointer<kc_packet>) = damaged.passed {
        listOf(ffkmp_packet_stream_index(packet).toLong(), ffkmp_packet_dts(packet), ffkmp_packet_pos(packet), ffkmp_packet_size(packet).toLong())
    }

    /** The input was sought. */
    internal fun sought() {
        damaged.sought()
        mender.startRead()
        dropEarly()
    }

    /** How [mendClock] moves the times (#361). */
    private val mender = ClockMender()

    public actual fun decodedFrames(stream: StreamInfo, threadCount: Int): Flow<Frame> = decodeStreams(listOf(stream), threadCount)

    @Deprecated("Kept for callers compiled before threadCount existed.", level = DeprecationLevel.HIDDEN)
    public actual fun decodedFrames(stream: StreamInfo): Flow<Frame> = decodedFrames(stream, 0)

    @Deprecated("Kept for callers compiled before threadCount existed.", level = DeprecationLevel.HIDDEN)
    public actual fun decodeStreams(streams: List<StreamInfo>): Flow<Frame> = decodeStreams(streams, 0)

    public actual fun decodedFrames(stream: StreamInfo, decode: DecodeOptions): Flow<Frame> = decodeStreams(listOf(stream), decode)

    public actual fun decodeStreams(streams: List<StreamInfo>, threadCount: Int): Flow<Frame> =
        decodeFlow(streams) { DecodeOptions(threadCount = threadCount) }

    public actual fun decodeStreams(streams: List<StreamInfo>, decode: DecodeOptions): Flow<Frame> = decodeFlow(streams) { decode }

    private fun decodeFlow(streams: List<StreamInfo>, how: () -> DecodeOptions): Flow<Frame> = frameFlow {
        // Emit OWNED clones (O(1) refcount bumps): collectors may buffer or hold frames and
        // must close each one. The internal reusable landing frame never escapes this call, and a
        // clone a cancelled collector cannot receive is closed by handOver (#199).
        demuxRouted(decode = streams, copy = emptyList(), onFrame = { handOver(it.copy()) }, onPacket = { _, _ -> }, how = how())
    }

    /**
     * The one demuxer pass everything builds on. Packets for [decode] streams go through a
     * decoder and surface as [onFrame] callbacks. Packets for [copy] streams surface raw via
     * [onPacket] for stream-copy and remux, and are valid only during the callback.
     * Decoders are flushed at container EOF.
     */
    internal suspend fun demuxRouted(
        decode: List<StreamInfo>,
        copy: List<StreamInfo>,
        onFrame: suspend (Frame) -> Unit,
        onPacket: suspend (PacketHandle, StreamInfo) -> Unit,
        /** How the streams of [decode] decode (#514). */
        how: DecodeOptions = DecodeOptions(),
        /** Whether the time goes on where the input's clock starts again (#361), for a run that writes one output. */
        mendsClock: Boolean = false,
        /** Whether FFmpeg works out the presentation times that the container leaves out (#396). */
        fillsTimes: Boolean = false,
        /** Where the frames that the caller needs end, from the start of the content. A packet from there on may lack its key. */
        neededUntil: Long = Long.MAX_VALUE,
        onDecoding: (PacketHandle, StreamInfo) -> Unit = { _, _ -> },
    ) {
        val all = decode + copy
        require(all.isNotEmpty()) { "Need at least one stream to demux" }
        require(decode.all { it.type.isAv }) { "Only video/audio streams can be decoded" }
        // A stream can be decoded for one output and copied into another.
        for (streams in listOf(decode, copy)) require(streams.distinctBy { it.index }.size == streams.size) { "Duplicate stream indices" }
        all.forEach(::requireOwnStream)

        beginDemux()
        val decoders = mutableListOf<DecoderState>()
        try {
            val copyByIndex = copy.associateBy { it.index }
            decode.forEach { stream ->
                decoders += DecoderState.open(ctx, stream, how.forOne(stream, decode), maxPicturePixels).also {
                    it.clock = cursor.clockFor(stream, startTimeMicros)
                    it.clearStart = ClearStart(neededUntil)
                }
            }
            // Frame first, packet second: if the second alloc throws, the frame remains visible
            // to this try/finally and is released.
            val frame = FrameOps.acquire()
            if (fillsTimes) ffkmp_fmt_generate_pts(ctx)
            val clock = if (mendsClock && ffkmp_fmt_clock_restarts(ctx) == 1) ContinuousClock() else null
            val ahead = WaitingPackets(clock)
            try {
                withPacket { packet ->
                    try {
                        pump(decoders, copyByIndex, packet, frame, clock, ahead, onDecoding, onFrame, onPacket)
                    } catch (_: StopDemux) {
                        // A callback decided it has everything it needs (trim end bound,
                        // frame found). Buffered decoder frames sit after the stop point,
                        // so they are deliberately not flushed. Continue to normal teardown.
                    }
                }
            } finally {
                ahead.free()
                frame.close()
            }
        } finally {
            // Preserve already-opened contexts when a later decoder fails to construct. This
            // single cleanup also owns the normal path; native decoder frees are not repeated.
            decoders.forEach { it.free() }
            endDemux()
        }
    }

    /** What [lookAhead] read, which the next reads give first. */
    private val early = ArrayDeque<PacketHandle>()

    private fun dropEarly() {
        while (early.isNotEmpty()) early.removeFirst().free()
    }

    /** The read of [lookAhead]. */
    internal suspend fun readEarly(isDone: (PacketHandle, StreamInfo) -> Boolean) {
        beginDemux()
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                beginDemuxOperation()
                val packet = allocatePacket().also(early::addLast)
                val rc = ffkmp_fmt_read_frame(ctx, packet.pointer)
                if (rc < 0) early.removeLast().free()
                if (rc == FFErrors.EOF) return
                if (readsOnAfter(rc)) continue
                if (rc < 0) throw demuxFailure(rc)
                packetRead(packet.pointer)
                val index = ffkmp_packet_stream_index(packet.pointer)
                table.afterRead(index)
                if (isDone(packet, streams[index])) return
            }
        } finally {
            // The cursor stays, because the next reads start with these packets.
            synchronized(stateLock) { demuxing = false }
        }
    }

    /** FFmpeg's answer to the next read into [packet]. */
    internal fun readFrame(packet: CPointer<kc_packet>): Int {
        val first = early.removeFirstOrNull() ?: return ffkmp_fmt_read_frame(ctx, packet)
        ffkmp_packet_move_ref(packet, first.pointer)
        first.free()
        return 0
    }

    private suspend fun pump(
        decoders: List<DecoderState>,
        copyByIndex: Map<Int, StreamInfo>,
        scratch: PacketHandle,
        frame: Frame,
        clock: ContinuousClock?,
        ahead: WaitingPackets,
        onDecoding: (PacketHandle, StreamInfo) -> Unit,
        onFrame: suspend (Frame) -> Unit,
        onPacket: suspend (PacketHandle, StreamInfo) -> Unit,
    ) {
        val decoderByIndex = decoders.associateBy { it.stream.index }
        val eof = FFErrors.EOF
        // Set when a callback has all it needs but a decoder can still hold some of it.
        var stopped: StopDemux? = null
        while (stopped == null) {
            // Honor cancellation between packets: copy-only pipelines (Remuxer) otherwise
            // never hit a suspension point and would run to completion after cancel.
            currentCoroutineContext().ensureActive()
            // A packet that waited goes first, and is freed here. Any other one is read into [scratch].
            val waited = ahead.next()
            val handle = waited ?: scratch
            val packet = handle.pointer
            if (waited == null) {
                beginDemuxOperation()
                val readRc = readFrame(packet)
                duration.refresh()
                if (readRc == eof) if (ahead.end()) continue else break
                if (readsOnAfter(readRc)) continue
                if (readRc < 0) throw demuxFailure(readRc)
                packetRead(packet)
                try {
                    // A stream FFmpeg adds here joins the list and is not decoded; the first packet a
                    // reader hands out later carries the news.
                    table.afterRead(ffkmp_packet_stream_index(packet))
                    mendTimes(packet)
                    takeTagChanges(-1)
                } catch (failure: Throwable) {
                    ffkmp_packet_unref(packet)
                    throw failure
                }
            }
            val index = ffkmp_packet_stream_index(packet)
            val decoder = decoderByIndex[index]
            val copyInfo = copyByIndex[index]
            try {
                if (waited == null && (decoder?.stream ?: copyInfo)?.let { ahead.takes(handle, it) } == true) continue
                if (decoder != null) onDecoding(handle, decoder.stream)
                if (clock != null) (decoder?.stream ?: copyInfo)?.let { handle.shift(clock.shiftFor(it, handle.dts, handle.duration)) }
                if (copyInfo != null) onPacket(handle, copyInfo)
                if (decoder != null) {
                    (clock ?: mender.clock)?.let { if (it.misplaces(decoder.stream, handle.pts, handle.dts)) handle.pts = FrameInfo.NOPTS }
                    val damaged = handle.isDamaged
                    if (damaged) noteCorruptData { damagedPacket(index) }
                    val start = decoder.clearStart
                    if (start.refusal == null) sendAndDrain(decoder, packet, damaged, frame, onFrame)
                    // A cover picture is one packet, and the PNG decoder gives it only at the end (#588).
                    if (decoder.stream.disposition.attachedPicture) sendAndDrain(decoder, null, false, frame, onFrame)
                    decoder.reportRoute()
                    if (start.refusal != null) {
                        start.leaveOut(this, handle, decoder.stream)
                        if (start.missed != null) break
                        // Nothing before the end is missing, so the caller can have the frames that the decoder still holds.
                        if (start.isOver) sendAndDrain(decoder, null, false, frame, onFrame)
                        if (copyByIndex.isEmpty() && decoders.all { it.clearStart.isOver }) break
                    }
                }
            } catch (stop: StopDemux) {
                if (!stop.drainsDecoders) throw stop
                stopped = stop
            } finally {
                if (waited == null) ffkmp_packet_unref(packet) else waited.free()
            }
        }
        // EOF on the container, or a stop that wants them. Flush each decoder's buffered frames.
        val missed = decoders.firstNotNullOfOrNull { it.clearStart.missed }
        for (decoder in decoders) {
            try {
                sendAndDrain(decoder, null, false, frame, onFrame)
            } catch (stop: StopDemux) {
                if (stopped == null && missed == null) throw stop
            }
            decoder.reportRoute()
        }
        missed?.let { throw it }
    }

    /**
     * Correct send/receive interleaving: `avcodec_send_packet` returning EAGAIN means the
     * decoder's output queue is full. Drain the queue, then retry the same packet. The previous
     * implementation dropped the packet on EAGAIN, silently losing frames.
     *
     * [counted] is true when the damage of this packet is in the count already, so a packet that its
     * reader marked and its decoder refused counts once.
     */
    private suspend fun sendAndDrain(
        decoder: DecoderState,
        packet: CPointer<kc_packet>?,
        counted: Boolean,
        frame: Frame,
        onFrame: suspend (Frame) -> Unit,
    ) {
        val eagain = FFErrors.EAGAIN
        val eof = FFErrors.EOF
        while (true) {
            val sendRc = ffkmp_codecctx_send_packet(decoder.codecCtx, packet)
            when {
                sendRc == 0 || sendRc == eof -> { drain(decoder, frame, onFrame); return }
                sendRc == eagain -> drain(decoder, frame, onFrame)  // output full → drain, then resend
                sendRc == FFmpegError.KC_STILL_ENCRYPTED -> {
                    decoder.clearStart.refusal = FFmpegException(avError(sendRc))
                    return
                }
                // A packet the decoder cannot use is not a reason to abandon the file. Every seek
                // into a stream that carries its parameter sets in band (MPEG-TS above all) lands
                // before the next SPS/PPS, so the first packets after it decode to nothing:
                // "non-existing PPS 0 referenced". Aborting there would make trimming a broadcast
                // capture impossible. Skip the packet and continue, which is what ffmpeg's own
                // CLI does. If the stream is genuinely broken, no frames arrive and the callers
                // that need output report it.
                ffkmp_codecctx_is_damage(decoder.codecCtx, sendRc) != 0 -> {
                    refused += decoder.stream.index
                    if (!counted) noteCorruptData { damagedData(avError(sendRc)) }
                    drain(decoder, frame, onFrame)
                    return
                }
                else -> throw FFmpegException(avError(sendRc))
            }
        }
    }

    private suspend fun drain(decoder: DecoderState, frame: Frame, onFrame: suspend (Frame) -> Unit) {
        val eagain = FFErrors.EAGAIN
        val eof = FFErrors.EOF
        while (true) {
            val rc = ffkmp_codecctx_receive_frame(decoder.codecCtx, frame.nativeFrame)
            if (rc == eagain || rc == eof) return
            // Same tolerance as the send side: a frame that could not be reconstructed from the
            // packets seen so far is skipped, not fatal. More pictures can wait behind it (#376).
            if (rc < 0) {
                if (ffkmp_codecctx_is_damage(decoder.codecCtx, rc) == 0) throw FFmpegException(avError(rc))
                refused += decoder.stream.index
                noteCorruptData { damagedData(avError(rc)) }
                continue
            }
            if (ffkmp_frame_is_damaged(frame.nativeFrame) != 0) noteCorruptData { damagedFrame(decoder.stream.index) }
            // Decoders fill best_effort_timestamp even for files with missing pts. Promote it
            // so everything downstream (filters, encoders) sees a usable timestamp.
            ffkmp_frame_use_best_effort_ts(frame.nativeFrame)
            decoder.stream.video?.containerPixelShape?.let {
                check0(ffkmp_frame_set_sample_aspect_ratio(frame.nativeFrame, it.num, it.den), "the sample aspect ratio of a frame")
            }
            // The wrap'd Frame is reference-only; the callback reads info / pixels and a consumer
            // that needs the data afterwards takes a copy(). The underlying AVFrame pointer is
            // reused for the next iteration, so the wrapper is force-closed here (idempotently):
            // a callback that retained it without closing must never see it as still open.
            fun wrapped(): Frame =
                FrameOps.wrap(frame.nativeFrame, decoder.stream.index, decoder.stream.type, decoder.stream.timeBase)
            var view = wrapped()
            decoder.clock?.timeFor(view.info)?.let { time ->
                // A second view of the same frame: a view keeps the info it read, and closing it
                // would drop the pixels.
                ffkmp_frame_set_pts(frame.nativeFrame, time)
                view = wrapped()
            }
            // First frame of this stream only; the recorder short-circuits before info is read.
            divergences.observe(decoder.stream) { view.info }
            try {
                onFrame(view)
            } finally {
                view.close()
            }
        }
    }

    @Deprecated("Kept for callers compiled before dispatcher existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public actual suspend fun seekMicros(micros: Long): Unit = seekMicros(micros, null)

    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public actual suspend fun seekMicros(micros: Long, dispatcher: CoroutineDispatcher?): Unit = offload(dispatcher, this) {
        val rc = seekResult(micros)
        if (rc < 0) throw demuxFailure(rc)
    }

    /** Moves the cursor to the stream's first byte (#253): FFmpeg's answer, negative when it cannot. */
    private fun rewindToFirstByte(): Int = whileOpen {
        beginDemuxOperation()
        ffkmp_fmt_seek_file(ctx, -1, 0L, 0L, 0L, AVSEEK_FLAG_BYTE).also {
            damaged.sought()
            if (it >= 0) {
                cursor.rewound()
                dropEarly()
            }
        }
    }

    internal actual fun indexCount(streamIndex: Int): Int = whileOpen { ffkmp_fmt_index_count(ctx, streamIndex) }

    internal actual fun protectionInfo(streamIndex: Int): ByteArray? = whileOpen {
        val size = ffkmp_fmt_protection_info(ctx, streamIndex, null, 0)
        check0(size, "the encryption of stream $streamIndex")
        if (size == 0) return@whileOpen null
        ByteArray(size).also { bytes ->
            check0(bytes.usePinned { ffkmp_fmt_protection_info(ctx, streamIndex, it.addressOf(0).reinterpret(), size) }, "the encryption of stream $streamIndex")
        }
    }

    /** The bytes of the input, or null when it does not say. */
    internal fun size(): Long? = whileOpen { ffkmp_fmt_size(ctx) }.takeIf { it >= 0 }

    internal actual fun nextKeyframe(streamIndex: Int, from: Int, into: LongArray): Int = whileOpen {
        into.usePinned { ffkmp_fmt_next_keyframe(ctx, streamIndex, from, it.addressOf(0), it.addressOf(1)) }
    }

    internal actual fun readAt(position: Long, size: Int): ByteArray = whileOpen {
        val room = ByteArray(maxOf(size, 1))
        val count = room.usePinned { ffkmp_fmt_read_at(ctx, position, it.addressOf(0).reinterpret(), size) }
        if (count < 0) throw demuxFailure(count)
        room.copyOf(count)
    }

    internal fun generatePts(): Unit = synchronized(stateLock) {
        check(!closed) { "MediaSource is closed" }
        ffkmp_fmt_generate_pts(ctx)
    }

    /**
     * [seekMicros], or a return to the first byte when the stream has no way to seek by time, as raw
     * H.264 has none (#362). Answers whether it landed by time.
     */
    internal fun seekOrRewind(micros: Long, reference: Int = -1): Boolean {
        val rc = seekResult(micros, reference)
        if (rc == FFmpegError.KC_SEEK_REFUSED && rewindToFirstByte() >= 0) return false
        if (rc < 0) throw demuxFailure(rc)
        // The seek read packets, which can tell what a stream is that said nothing at the open (#590).
        synchronized(stateLock) {
            check(!closed) { "MediaSource is closed" }
            table.settleRead()
        }
        return true
    }

    /** [seekMicros] without the throw: FFmpeg's answer, negative on a failure. */
    private fun seekResult(micros: Long, reference: Int = -1): Int {
        synchronized(stateLock) {
            check(!closed) { "MediaSource is closed" }
            // A batch decode flow owns the cursor for its whole run, so seeking under it would make
            // the frames it is emitting come from somewhere else half way through. A PacketReader is
            // different: seeking is part of how a player uses it, and the caller serialises reads and
            // seeks itself, which is stated in PacketReader's own contract.
            check(!demuxing) { "Cannot seek while a decode flow is collecting: the demuxer cursor is shared" }
            // A PacketReader owns the cursor too, and it reads through its own scratch packet. A
            // seek behind its back would move the cursor while its caller believes it is reading
            // forward from where it left off, and nothing would tell the caller the packets after
            // it belong to another position. PacketReader.seek exists so the caller can seek and
            // know it happened, at the point where it also drops the packets it had queued.
            check(!readerActive) {
                "Cannot seek this MediaSource while a PacketReader is open: the reader owns the " +
                    "demuxer cursor. Use PacketReader.seek instead."
            }
            // The seek runs while stateLock is held, as on the JVM: released after the checks, a
            // close on another thread freed the format context under a seek blocked on the
            // network (#256). A close arriving now waits for the seek, which is the safe order.
            // [micros] is media-relative; av_seek_frame with stream_index = -1 wants an absolute
            // AV_TIME_BASE timestamp. On a container that starts at a nonzero time (MPEG-TS) the
            // two differ by exactly startTimeMicros.
            beginDemuxOperation()
            return ffkmp_fmt_seek_micros(ctx, reference, toAbsoluteMicros(micros)).also {
                damaged.sought()
                if (it >= 0) dropEarly()
                cursor.sought(micros)
                duration.refresh()
            }
        }
    }

    /**
     * Runs [block] with [stream] and its codec parameters, under stateLock until [block] ends, so a
     * close on another thread waits rather than freeing what [block] reads (#492).
     */
    internal fun <T> withCodecParameters(stream: StreamInfo, block: (CPointer<kc_stream>, CPointer<kc_codec_par>) -> T): T = whileOpen {
        requireOwnStream(stream)
        val pointer = ffkmp_fmt_stream(ctx, stream.index.toUInt())
        val parameters = pointer?.let { ffkmp_stream_codecpar(it) }
            ?: throw FFmpegException(FFmpegError.Internal("Stream ${stream.index} has no codec parameters"))
        block(pointer, parameters)
    }

    /**
     * Runs [block], which touches the format context, under stateLock and only while the source
     * is open, so a close on another thread waits for it rather than freeing the context under
     * it (#256). The lock is reentrant.
     */
    private inline fun <T> whileOpen(block: () -> T): T = synchronized(stateLock) {
        check(!closed) { "MediaSource is closed" }
        block()
    }

    /**
     * A converter from the text subtitle [stream] into [codec], which writes the output stream's
     * parameters into [outPar]; see [MediaSink.addSubtitleConversion].
     */
    internal fun openSubtitleConverter(
        stream: StreamInfo,
        codec: CodecId,
        characterSet: String?,
        outPar: CPointer<kc_codec_par>,
    ): CPointer<kc_subtitle_converter> = whileOpen {
        requireOwnStream(stream)
        withLoggedReason {
            memScoped {
                val slot = alloc<CPointerVar<kc_subtitle_converter>>()
                val rc = ffkmp_subtitle_converter_open(ctx, stream.index, codec.name.forCArgument(), characterSet?.forCArgument(), outPar, slot.ptr)
                if (rc < 0) throw subtitleConversionFailure(rc, stream, codec, characterSet, ::avError)
                slot.value ?: throw FFmpegException(FFmpegError.Internal("the subtitle converter open returned no converter"))
            }
        }
    }

    @Deprecated("Kept for callers compiled before pick, decode and dispatcher existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public actual suspend fun extractFrame(atMicros: Long, stream: StreamInfo?): Frame =
        extractFrame(atMicros, stream, FramePick.AtOrAfter, DecodeOptions(), null)

    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public actual suspend fun extractFrame(
        atMicros: Long,
        stream: StreamInfo?,
        pick: FramePick,
        decode: DecodeOptions,
        dispatcher: CoroutineDispatcher?,
    ): Frame = extractOnce(atMicros, stream, pick, decode, dispatcher)

    /**
     * Opens a reader that hands out owned packets, one at a time, under your control.
     *
     * This is the demuxing half of a player. The batch API fuses demuxing and decoding, which is
     * right for transcoding and wrong for playback: a player needs audio and video to decode
     * independently, so a slow video decoder cannot stop the audio clock, and it needs to seek while
     * all of that runs.
     *
     * Streams outside [streams] are marked for the demuxer to discard, so their packets are skipped
     * inside libavformat instead of being read and thrown away here. On a file with ten audio tracks
     * that is most of the read work. Closing the reader puts every stream back, so a later reader or
     * decode pass over a stream this one skipped still sees its packets.
     *
     * One reader at a time, and it excludes the batch decode API for as long as it is open. Close it
     * when done.
     */
    @KiteFFmpegLowLevelApi
    @Throws(IllegalArgumentException::class, IllegalStateException::class)
    public actual fun mendClock(streams: List<StreamInfo>): Unit = synchronized(stateLock) {
        check(!closed) { "MediaSource is closed" }
        check(!demuxing && !readerActive) { "mendClock comes before a read of this MediaSource, and one is going on" }
        val chosen = if (streams.isEmpty()) emptySet() else canonicalPacketSelection(table, streams).keys
        mender.choose(if (ffkmp_fmt_clock_restarts(ctx) == 1) chosen else emptySet())
    }

    /** Moves the packet that a read gave, of a stream that the table lists by now, as [mendClock] asked. */
    internal fun mendTimes(packet: CPointer<kc_packet>) {
        if (!mender.isOn) return
        val by = mender.shiftFor(this.streams.getOrNull(ffkmp_packet_stream_index(packet)), ffkmp_packet_dts(packet), ffkmp_packet_duration(packet))
        if (by == 0L) return
        val pts = ffkmp_packet_pts(packet)
        val dts = ffkmp_packet_dts(packet)
        if (pts != FrameInfo.NOPTS) ffkmp_packet_set_pts(packet, pts + by)
        if (dts != FrameInfo.NOPTS) ffkmp_packet_set_dts(packet, dts + by)
    }

    @KiteFFmpegLowLevelApi
    @Throws(IllegalArgumentException::class, IllegalStateException::class)
    public actual fun openPacketReader(streams: List<StreamInfo>): PacketReader {
        val selection = canonicalPacketSelection(table, streams)

        synchronized(stateLock) {
            check(!closed) { "MediaSource is closed" }
            check(!demuxing) { "A decode flow is collecting on this MediaSource" }
            check(!readerActive) { "A PacketReader is already open on this MediaSource" }
            readerActive = true
            mender.startRead()
        }
        try {
            applyPacketReaderSelection(
                selected = selection.keys,
                previous = this.streams.mapTo(HashSet()) { it.index },
            )
            return PacketReader(this, ctx, selection).also { reader -> synchronized(stateLock) { openReader = reader } }
        } catch (t: Throwable) {
            // Same reason close() restores them: a half-opened reader must not leave the demuxer
            // skipping streams nobody selected.
            try {
                restoreStreamDiscardDefaults()
            } catch (cleanup: Throwable) {
                t.addSuppressed(cleanup)
            } finally {
                endPacketReader()
            }
            throw t
        }
    }

    /**
     * Opens one decoder for one stream, for you to drive.
     *
     * Independent of every other decoder and of the reader, which is the point: this is what lets a
     * player decode audio and video at their own rates.
     *
     * @param threadCount 0 lets libavcodec choose, which is usually the core count. Video gets
     *        frame-level threading, without which real-time 4K is not possible.
     * @param lowDelay stops the decoder holding frames back for reordering. Right for audio in a
     *        player, wrong for video, where it costs decode efficiency.
    */
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun openDecoder(
        stream: StreamInfo,
        threadCount: Int,
        lowDelay: Boolean,
        decoder: DecoderId?,
        options: io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions?,
        hardware: HardwareAccel?,
        corruptData: CorruptData,
        hardwareDevice: String?,
    ): StreamDecoder = whileOpen {
        require(stream.type.isAv) { "Only video and audio streams can be decoded, got ${stream.type}" }
        requireHardwareFor(hardwareDevice, hardware)
        requireOwnStream(stream)
        withLoggedReason {
            StreamDecoder.open(ctx, stream, threadCount, lowDelay, decoder, options, hardware, corruptData, hardwareDevice, maxPicturePixels)
        }
    }

    /**
     * Canonicalizes a caller-supplied [StreamInfo] against this source's own table. StreamInfo has
     * a public constructor and is therefore forgeable: stream zero of another source has a valid index
     * here but foreign timing and type metadata, and accepting it would interpret this source's
     * packets with another file's time base. Structural equality against an entry this source
     * itself published is the check, the stream's entry now or one it replaced (#151).
     */
    private fun requireOwnStream(supplied: StreamInfo) = table.requireOwn(supplied)

    @Deprecated("Kept for callers compiled before realTime existed.", level = DeprecationLevel.HIDDEN)
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun openSubtitleDecoder(stream: StreamInfo): SubtitleDecoder = openSubtitleDecoder(stream, false, null)

    @Deprecated("Kept for callers compiled before characterSet existed.", level = DeprecationLevel.HIDDEN)
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun openSubtitleDecoder(stream: StreamInfo, realTime: Boolean): SubtitleDecoder =
        openSubtitleDecoder(stream, realTime, null)

    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun openSubtitleDecoder(stream: StreamInfo, realTime: Boolean, characterSet: String?): SubtitleDecoder = whileOpen {
        require(stream.type == MediaType.Subtitle) { "Only subtitle streams can be decoded here, got ${stream.type}" }
        requireOwnStream(stream)
        val codecCtx = withLoggedReason {
            memScoped {
                val slot = alloc<CPointerVar<kc_codec_ctx>>()
                val rc = ffkmp_subtitle_decoder_open3(ctx, stream.index, if (realTime) 1 else 0, characterSet?.forCArgument(), maxPicturePixels, slot.ptr)
                if (rc < 0) throw FFmpegException(avError(rc).about(characterSet))
                slot.value ?: throw FFmpegException(FFmpegError.Internal("the subtitle decoder open returned no context"))
            }
        }
        SubtitleDecoder(stream, codecCtx)
    }


    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun pause(): Boolean = synchronized(stateLock) {
        check(!closed) { "MediaSource is closed" }
        beginDemuxOperation()
        val rc = ffkmp_fmt_read_pause(ctx)
        if (rc < 0) throw demuxFailure(rc)
        if (rc == 1) paused = true
        rc == 1
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun resume(): Boolean = synchronized(stateLock) {
        check(!closed) { "MediaSource is closed" }
        if (!paused) return@synchronized false
        beginDemuxOperation()
        val rc = ffkmp_fmt_read_play(ctx)
        if (rc < 0) throw demuxFailure(rc)
        paused = false
        true
    }

    /**
     * Guards [contextLive] alone. Never stateLock: the whole point of [interrupt] is reaching a
     * context another thread is blocked on while holding stateLock.
     */
    private val interruptLock = SynchronizedObject()
    private var contextLive = true

    public actual fun interrupt() {
        /* A close takes interruptLock before it frees the context, so it waits for an interrupt
           in flight, and an interrupt after close does nothing instead of reading freed memory
           (#255). */
        synchronized(interruptLock) {
            if (contextLive) ffkmp_fmt_interrupt(ctx)
        }
        // The flag first, so the read or the open that the byte source then lets go finds it (#380).
        ioState?.waits?.cancel()
    }

    public actual val readState: ReadState
        get() = synchronized(interruptLock) {
            if (contextLive) readStateOf(ffkmp_fmt_read_state(ctx)) else ReadState.Stopped
        }

    public actual val recoversFromCancel: Boolean = recoversFromCancel(formatName, isSeekable, durationMicros)

    public actual fun cancelRead() {
        if (recoversFromCancel) cutRead() else interrupt()
    }

    /* The cut, whatever the demuxer (#284). The cell moves first, so the read the byte source
       then lets go finds it cut. */
    internal actual fun cutRead() {
        synchronized(interruptLock) {
            if (contextLive) ffkmp_fmt_cut(ctx)
        }
        ioState?.waits?.cancel()
    }

    init {
        ioState?.waits?.opened { readState != ReadState.Ready }
    }

    /** What [releaseAtClose] registered, run after [close] frees the context. */
    private var releases: List<() -> Unit> = emptyList()

    internal actual fun releaseAtClose(release: () -> Unit) {
        releases = releases + release
    }

    @OptIn(KiteFFmpegLowLevelApi::class)
    actual override fun close() {
        // Every step runs whichever one throws: a throwing byte source close used to skip the
        // releases after it, such as the open's interrupt cell (#112).
        val failures = CloseFailures()
        // The reader goes first, and without stateLock, which its own close takes.
        failures.run { synchronized(stateLock) { openReader }?.close() }
        synchronized(stateLock) {
            if (closed) return
            check(!readerActive) {
                "Cannot close MediaSource while another thread opens a PacketReader on it: " +
                    "freeing the demuxer under it would leave a dangling cursor."
            }
            check(!demuxing) {
                "Cannot close MediaSource while a decode flow is collecting. Cancel or finish " +
                    "collection first (freeing the demuxer under an active decode would crash)."
            }
            closed = true
        }
        synchronized(interruptLock) { contextLive = false }
        dropEarly()
        ioState?.waits?.close()
        failures.run {
            memScoped {
                val pp = alloc<CPointerVar<kc_fmt_ctx>>()
                pp.value = ctx
                if (ioCleanup != null) ffkmp_fmt_close_input_io(pp.ptr) else ffkmp_fmt_close_input(pp.ptr)
            }
        }
        ioCleanup?.let { cleanup -> failures.run(cleanup) }
        releases.forEach { release -> failures.run(release) }
        failures.rethrow()
    }

    public actual companion object {
        @Throws(FFmpegException::class)
        public actual fun open(path: String): MediaSource {
            // The FFmpeg identity gate. First statement, before anything
            // allocates: an incompatible runtime is rejected here rather than corrupting memory
            // through a struct field offset that moved.
            requireCompatibleFFmpeg()
            return withLoggedReason { openMediaSource(path) }
        }

        @Throws(FFmpegException::class)
        public actual fun open(
            path: String,
            options: Map<String, String>,
            interrupt: OpenInterrupt?,
        ): MediaSource {
            requireCompatibleFFmpeg()
            refuseSeekBreakingOptions(options)
            return openUnder(interrupt, ::newInterruptCell, { ffkmp_interrupt_raise(it) }, ::freeInterruptCell) { cell ->
                withLoggedReason { openMediaSource(path, options, cell) }
            }
        }

        @Throws(FFmpegException::class)
        public actual fun open(
            io: MediaByteSource,
            options: Map<String, String>,
            interrupt: OpenInterrupt?,
            url: String?,
            mimeType: String?,
            nestedOpener: MediaByteOpener?,
        ): MediaSource = openOwning(io) { handOver ->
            requireCompatibleFFmpeg()
            refuseSeekBreakingOptions(options)
            val waits = ByteWaits(io, nestedOpener) { interrupt?.isInterrupted == true }
            openUnder(interrupt, ::newInterruptCell, { ffkmp_interrupt_raise(it) }, ::freeInterruptCell, waits) { cell ->
                withLoggedReason { openMediaSourceIo(handOver(), options, cell, url, mimeType, nestedOpener != null, waits) }
            }
        }

        @Deprecated("Use the overload with url, mimeType and nestedOpener.", level = DeprecationLevel.HIDDEN)
        @Throws(FFmpegException::class)
        public actual fun open(
            io: MediaByteSource,
            options: Map<String, String>,
            interrupt: OpenInterrupt?,
        ): MediaSource = open(io, options, interrupt, url = null, mimeType = null, nestedOpener = null)
    }
}

/** One opened decoder bound to one input stream. */
private class DecoderState(
    val stream: StreamInfo,
    val codecCtx: CPointer<kc_codec_ctx>,
    private val report: RouteReport? = null,
) {
    /** What dates the frames that state no time, or null when nothing does. */
    var clock: UntimedClock? = null

    /** What is missing of this stream when a packet of it needs a key that nobody gave. */
    lateinit var clearStart: ClearStart

    fun free() = ffkmp_codecctx_free(codecCtx)

    /** Logs which decoder of the AV1 route runs, once it is known (#288). */
    fun reportRoute() {
        report?.observe(ffkmp_codecctx_route_state(codecCtx))
    }

    companion object {
        /**
         * Opens the decoder of [stream] as [decode] says; see [openByRoute]. An AV1 stream takes the AV1
         * route, which falls back when no hardware picture comes (#288).
         */
        fun open(ctx: CPointer<kc_fmt_ctx>, stream: StreamInfo, decode: DecodeOptions, maxPixels: Int): DecoderState =
            openByRoute(stream, decode) { route -> withLoggedReason { openLogged(ctx, stream, decode, route, maxPixels) } }

        private fun openLogged(ctx: CPointer<kc_fmt_ctx>, stream: StreamInfo, decode: DecodeOptions, route: HardwareVideoRoute?, maxPixels: Int): DecoderState {
            val streamPtr = ffkmp_fmt_stream(ctx, stream.index.toUInt())
                ?: throw FFmpegException(FFmpegError.Internal("Stream ${stream.index} disappeared"))
            val codecpar = ffkmp_stream_codecpar(streamPtr)
                ?: throw FFmpegException(FFmpegError.Internal("Stream ${stream.index} missing codecpar"))
            val configure: (CPointer<kc_codec_ctx>) -> Unit = { codecCtx ->
                check0(ffkmp_codecctx_from_par(codecCtx, codecpar), "avcodec_parameters_to_context")
                check0(ffkmp_codecctx_limit_pictures(codecCtx, maxPixels), "the limit of a picture")
                stream.packetTimeBaseOption?.let { check0(ffkmp_codecctx_set_opt(codecCtx, "pkt_timebase", it), "av_opt_set ('pkt_timebase')") }
                ffkmp_codecctx_set_threads(codecCtx, decode.threadCount, if (stream.type == MediaType.Video) 1 else 0)
                decode.options.pairsFor(stream, (route as? HardwareVideoRoute.Accel)?.accel, (route as? HardwareVideoRoute.Named)?.decoder ?: decode.decoder).forEach { (key, value) ->
                    check0(ffkmp_codecctx_set_opt(codecCtx, key.forCArgument(), value.forCArgument()), "av_opt_set ('$key')")
                }
            }
            val accel = (route as? HardwareVideoRoute.Accel)?.accel
            if (accel != null && Av1Route.applies(stream, accel, decoder = null)) {
                openAv1Route(accel, decode.hardwareDevice, configure)?.let { routed -> return DecoderState(stream, routed, RouteReport(stream, accel)) }
            }
            val codecId = ffkmp_codecpar_codec_id(codecpar)
            val named = (route as? HardwareVideoRoute.Named)?.decoder ?: decode.decoder
            val codec = (if (named == null) ffkmp_find_decoder_by_id(codecId) else ffkmp_find_decoder_by_name(named.name.forCArgument()))
                ?: throw FFmpegException(
                    FFmpegError.DecoderNotFound(0, decoderNotFoundMessage(stream.codec, requested = named)),
                )
            if (named != null && ffkmp_codec_id(codec) != codecId) throw wrongCodecDecoder(stream.codec, named)

            val codecCtx = ffkmp_codecctx_alloc(codec)
                ?: throw FFmpegException(FFmpegError.OutOfMemory(0, "avcodec_alloc_context3 returned NULL"))
            try {
                configure(codecCtx)
                accel?.let { attachHardware(codecCtx, it, decode.hardwareDevice) }
                check0(ffkmp_codecctx_open(codecCtx, codec), "avcodec_open2")
            } catch (t: Throwable) {
                ffkmp_codecctx_free(codecCtx)
                throw t
            }
            return DecoderState(stream, codecCtx)
        }
    }
}

/** A new interrupt cell; the caller frees it with [freeInterruptCell]. */
internal fun newInterruptCell(): CPointer<kc_interrupt> =
    ffkmp_interrupt_new() ?: throw FFmpegException(FFmpegError.OutOfMemory(0, "interrupt cell allocation failed"))

internal fun freeInterruptCell(cell: CPointer<kc_interrupt>) = memScoped {
    val slot = alloc<CPointerVar<kc_interrupt>>()
    slot.value = cell
    ffkmp_interrupt_free(slot.ptr)
}

internal fun openMediaSource(
    path: String,
    options: Map<String, String> = emptyMap(),
    interrupt: CPointer<kc_interrupt>? = null,
): MediaSource {
    val cPath = path.forCArgument()
    val pairs = options.entries.map { (key, value) -> key.forCArgument() to value.forCArgument() }
    val arena = Arena()
    val ctxVar = arena.allocPointerTo<kc_fmt_ctx>()
    var unusedKeys: List<String> = emptyList()
    val openRc = if (options.isEmpty() && interrupt == null) {
        ffkmp_fmt_open_input(ctxVar.ptr, cPath)
    } else {
        // Pairs applied between allocation and open; the unconsumed remainder comes back
        // as an OWNED dictionary this block walks and frees before anything can throw past it.
        memScoped {
            val keys = allocArray<CPointerVar<ByteVar>>(options.size)
            val values = allocArray<CPointerVar<ByteVar>>(options.size)
            pairs.forEachIndexed { index, (key, value) ->
                keys[index] = key.cstr.ptr
                values[index] = value.cstr.ptr
            }
            val unusedVar = allocPointerTo<ffmpeg.kc_dict>()
            val rc = ffkmp_fmt_open_input2(ctxVar.ptr, cPath, keys, values, options.size, unusedVar.ptr, interrupt)
            if (rc >= 0) {
                val dict = unusedVar.value
                if (dict != null) {
                    unusedKeys = buildList {
                        var entry = ffkmp_dict_get(dict, null)
                        while (entry != null) {
                            ffkmp_dict_entry_key(entry)?.toKString()?.let(::add)
                            entry = ffkmp_dict_get(dict, entry)
                        }
                    }
                    ffkmp_dict_free(unusedVar.ptr)
                }
            }
            rc
        }
    }
    if (openRc < 0) { arena.clear(); throw FFmpegException(avError(openRc)) }
    val ctx = ctxVar.value
        ?: run { arena.clear(); throw FFmpegException(FFmpegError.Internal("open_input returned NULL")) }
    arena.clear()  // ctxVar was just used to read out the ctx; the ctx pointer is now standalone.

    return assembleMediaSource(ctx, unusedOptions(options, unusedKeys), ioCleanup = null, ioState = null, inputPath = path, tagDecoder = options.tagDecoder, maxPicturePixels = options.maxPicturePixels)
}

/** Everything between a successfully opened ctx and a constructed MediaSource, shared by the
 *  path open and the custom-io open. On failure the ctx is closed with the RIGHT close. */
private fun assembleMediaSource(
    ctx: CPointer<kc_fmt_ctx>,
    unusedKeys: List<String>,
    ioCleanup: (() -> Unit)?,
    ioState: ByteSourceState?,
    inputPath: String? = null,
    tagDecoder: TagDecoder? = null,
    maxPicturePixels: Int = 0,
): MediaSource {
    /** Closes the container and the caller's byte source, in that order. */
    fun unwind() {
        memScoped {
            val pp = alloc<CPointerVar<kc_fmt_ctx>>().also { it.value = ctx }
            if (ioCleanup != null) ffkmp_fmt_close_input_io(pp.ptr) else ffkmp_fmt_close_input(pp.ptr)
        }
        ioCleanup?.invoke()
    }

    /**
     * [unwind], then throws [failure]. The failure stays the one the caller sees, and a byte source
     * close that throws too rides on it as suppressed, as in the open above (#243).
     */
    fun unwindAndThrow(failure: Throwable): Nothing {
        try {
            unwind()
        } catch (closeFailure: Throwable) {
            failure.addSuppressed(closeFailure)
        }
        throw failure
    }

    val infoRc = ffkmp_fmt_find_stream_info2(ctx, maxPicturePixels)
    if (infoRc < 0) unwindAndThrow(FFmpegException(avError(infoRc), ioState?.takeFailure()))

    // Everything from here to the constructor can throw, and until it was wrapped a probe that had
    // ALREADY succeeded left the format context and the caller's byte source stranded when reading
    // the streams, the metadata or the chapters failed.
    val streams: List<StreamInfo>
    val formatName: String
    val metadata: Map<String, String>
    val startTime: Long
    val chapters: List<Chapter>
    val matroska: MatroskaSegment?
    val programs: List<Program>
    val streamGroups: List<StreamGroup>
    try {
        // The streams' and the source's metadata below already hold what the probe's reads applied,
        // so only a change after the open reaches a packet (#135).
        ffkmp_fmt_take_tag_changes(ctx, -1)
        streams = buildStreams(ctx, tagDecoder)
        formatName = ffkmp_fmt_iformat_name(ctx)?.toKString() ?: "unknown"
        metadata = readMetadata(ffkmp_fmt_metadata(ctx), tagDecoder)
        startTime = ffkmp_fmt_start_time(ctx)
        chapters = readChapters(ctx, tagDecoder)
        matroska = MatroskaReader.read(formatName) { readExportedBytes(ctx, it) }
        programs = readPrograms(ctx, streams, tagDecoder)
        streamGroups = readStreamGroups(ctx)
    } catch (failure: Throwable) {
        unwindAndThrow(failure)
    }

    return MediaSource(
        ctx, streams, formatName, metadata, startTime,
        chapters = chapters,
        streamGroups = streamGroups,
        matroska = matroska,
        openPrograms = programs,
        unusedOpenOptions = unusedKeys,
        ioCleanup = ioCleanup,
        ioState = ioState,
        inputPath = inputPath,
        tagDecoder = tagDecoder,
        maxPicturePixels = maxPicturePixels,
    )
}

/** The per-open state the AVIO trampolines reach through the C bridge's opaque. */
internal class ByteSourceState(
    val io: MediaByteSource,
    /** The nested opener of a top-level open, whose failures this reports too. Null for a nested source. */
    val nested: NestedOpenerState? = null,
    /** A nested source's [MediaByteSource.location] in UTF-8, read as it opened, or null. */
    val location: ByteArray? = null,
    /** What a cut or a stop of a top-level open calls. Null for a nested source, which its parent's covers. */
    val waits: ByteWaits? = null,
) {
    var position: Long = 0
    val scratch = ByteArray(64 * 1024)

    /**
     * The exception the last read or seek swallowed, kept for the error it causes. A good read after
     * it clears nothing: the demuxer can read on past a failure, and its call still answers the
     * failure (#535). [forgetFailures] clears it when the next call starts.
     */
    var failure: Throwable? = null

    /** The parked exception, once; when this source parked none, the nested opener's. */
    fun takeFailure(): Throwable? = failure?.also { failure = null } ?: nested?.takeFailure()

    /** Drops what an earlier demuxer call left parked, by this source or by the nested opener (#392). */
    fun forgetFailures() {
        failure = null
        nested?.takeFailure()
    }
}

/**
 * The Kotlin half of a nested opener, reached through the opener's opaque StableRef. Each source
 * the caller's [opener] returns gets a [ByteSourceState] of its own, read by the same trampolines
 * as the top-level source.
 */
internal class NestedOpenerState(val waits: ByteWaits) {
    /** The exception the last failed open or nested read swallowed, kept for the error it causes. */
    var failure: Throwable? = null

    /** Every exception a nested close threw. FFmpeg closed those where no caller could hear it. */
    val closeFailures = mutableListOf<Throwable>()

    fun takeFailure(): Throwable? = failure.also { failure = null }
}

/* The C-callable trampolines. Non-capturing by staticCFunction's rule: all state arrives
 * through the opaque StableRef. Contract with the C side (kitecodec_helpers.h): read returns
 * bytes read > 0, KC_IO_EOF (-1) at end, KC_IO_ERR (-2) on failure; seek returns the new
 * absolute position or KC_IO_ERR. Exceptions must NEVER unwind into C. */
private val byteSourceRead = staticCFunction { opaque: COpaquePointer?, buf: CPointer<UByteVar>?, len: Int ->
    val state = opaque!!.asStableRef<ByteSourceState>().get()
    try {
        // FFmpeg always asks for at least one byte into a real buffer; anything else is refused,
        // as the JNI bridge does.
        if (len <= 0 || buf == null) return@staticCFunction -2
        val want = minOf(len, state.scratch.size)
        val r = state.io.read(state.scratch, 0, want)
        when {
            // Checked before the copy: FFmpeg's buffer holds len bytes and the scratch holds want.
            r > want -> {
                state.failure = byteSourceOverCount(r, want)
                -2
            }
            r > 0 -> {
                // One C copy. posix memcpy cannot be called here: its size_t is 32-bit on
                // androidNativeArm32 and 64-bit elsewhere, and the shared-native metadata compile
                // refuses a commonized declaration whose widths differ.
                copyInto(buf, state.scratch, 0, r)
                state.position += r
                r
            }
            r < 0 -> -1
            else -> {
                state.failure = byteSourceZeroCount()
                -2
            }
        }
    } catch (failure: Throwable) {
        state.failure = failure
        -2
    }
}

/**
 * Asked after every read of the input that returned bytes: hands FFmpeg the tags those bytes brought
 * (#168). An exception from [MediaByteSource.takeTags], parked for the error it causes, and a tag
 * FFmpeg refuses fail the read it followed. Never asked for a nested source, because FFmpeg reads
 * no tags from one.
 */
private val byteSourceTags = staticCFunction { opaque: COpaquePointer?, tags: CPointer<kc_io_tags>? ->
    val state = opaque!!.asStableRef<ByteSourceState>().get()
    try {
        val pairs = state.io.takeTags()?.ffmpegTagPairs() ?: return@staticCFunction 0
        var index = 0
        while (index + 1 < pairs.size) {
            if (ffkmp_io_tag(tags, pairs[index], pairs[index + 1]) < 0) return@staticCFunction -2
            index += 2
        }
        0
    } catch (failure: Throwable) {
        state.failure = failure
        -2
    }
}

private val byteSourceSeek = staticCFunction { opaque: COpaquePointer?, offset: Long, whence: Int ->
    val state = opaque!!.asStableRef<ByteSourceState>().get()
    try {
        val target = when (whence) {
            // FFmpeg's size probe: the current size, without moving, so a source that grows answers
            // what it holds now (#177).
            0x10000 -> return@staticCFunction state.io.size ?: -1L
            0 -> offset                                       // SEEK_SET
            1 -> state.position + offset                      // SEEK_CUR
            2 -> (state.io.size ?: -1L).let { if (it < 0) return@staticCFunction -2L else it + offset }
            else -> return@staticCFunction -2L
        }
        if (target < 0) return@staticCFunction -2L
        state.io.seek(target)
        state.position = target
        target
    } catch (failure: Throwable) {
        state.failure = failure
        -2L
    }
}

/* The nested opener's trampolines, contract as kc_io_opener in kitecodec_helpers.h: open returns 0
 * with the new source's StableRef, size and seekability written out, KC_IO_REFUSED (-3) for a
 * declined address and KC_IO_ERR (-2) for a failure; close releases one source exactly once. */
private val nestedOpen = staticCFunction {
        opaque: COpaquePointer?, url: CPointer<ByteVar>?, source: CPointer<COpaquePointerVar>?,
        size: CPointer<LongVar>?, seekable: CPointer<IntVar>? ->
    answerNested(opaque, source, size, seekable) { opener -> opener.open(url!!.toKString()) }
}

/* open_range_fn: the same open, with the byte range FFmpeg reads of the URL; -1 is no end (#282). */
private val nestedOpenRange = staticCFunction {
        opaque: COpaquePointer?, url: CPointer<ByteVar>?, offset: Long, length: Long,
        source: CPointer<COpaquePointerVar>?, size: CPointer<LongVar>?, seekable: CPointer<IntVar>? ->
    answerNested(opaque, source, size, seekable) { opener ->
        opener.open(url!!.toKString(), offset, length.takeIf { it >= 0 })
    }
}

private inline fun answerNested(
    opaque: COpaquePointer?,
    source: CPointer<COpaquePointerVar>?,
    size: CPointer<LongVar>?,
    seekable: CPointer<IntVar>?,
    open: (MediaByteOpener) -> MediaByteSource?,
): Int {
    val nested = opaque!!.asStableRef<NestedOpenerState>().get()
    var io: MediaByteSource? = null
    return try {
        io = nested.waits.openNested(open) ?: return -3
        val total = io.size ?: -1L
        val canSeek = io.seekable
        // Read once, here, and a getter that throws fails the address like a failed open, because
        // resolving its playlist against the address it was asked for would be wrong.
        val location = io.openedLocation()?.encodeToByteArray()
        source!!.pointed.value = StableRef.create(ByteSourceState(io, location = location)).asCPointer()
        size!!.pointed.value = total
        seekable!!.pointed.value = if (canSeek) 1 else 0
        0
    } catch (failure: Throwable) {
        nested.failure = failure
        // A source the opener returned but this could not hand over is still the caller's to close.
        io?.let { opened ->
            nested.waits.remove(opened)
            runCatching { opened.close() }.exceptionOrNull()?.let { nested.closeFailures += it }
        }
        -2
    }
}

/* A nested source's location, contract as kc_io_opener's location_fn: the length without the NUL,
 * 0 for none, and the address written with its NUL only when it fits [cap]. */
private val nestedLocation = staticCFunction {
        _: COpaquePointer?, source: COpaquePointer?, buf: CPointer<ByteVar>?, cap: Int ->
    val location = source!!.asStableRef<ByteSourceState>().get().location ?: return@staticCFunction 0
    if (location.size < cap && buf != null) {
        copyInto(buf, location, 0, location.size)
        buf[location.size] = 0
    }
    location.size
}

private val nestedClose = staticCFunction { opaque: COpaquePointer?, source: COpaquePointer? ->
    val nested = opaque!!.asStableRef<NestedOpenerState>().get()
    val ref = source!!.asStableRef<ByteSourceState>()
    val state = ref.get()
    ref.dispose()
    nested.waits.remove(state.io)
    state.failure?.let { nested.failure = it }
    try {
        state.io.close()
    } catch (failure: Throwable) {
        nested.closeFailures += failure
    }
}

internal fun openMediaSourceIo(
    io: MediaByteSource,
    options: Map<String, String> = emptyMap(),
    interrupt: CPointer<kc_interrupt>? = null,
    url: String? = null,
    mimeType: String? = null,
    hasOpener: Boolean = false,
    waits: ByteWaits = ByteWaits(io),
): MediaSource {
    val nested = if (hasOpener) NestedOpenerState(waits) else null
    val nestedRef = nested?.let { StableRef.create(it) }
    val state = ByteSourceState(io, nested, waits = waits)
    val stableRef = StableRef.create(state)
    val cleanup: () -> Unit = {
        waits.close()
        // Disposed first, so a throwing close cannot keep the references alive.
        stableRef.dispose()
        nestedRef?.dispose()
        var primary: Throwable? = null
        try {
            io.close()
        } catch (failure: Throwable) {
            primary = failure
        }
        nested?.closeFailures?.forEach { failure -> primary?.addSuppressed(failure) ?: run { primary = failure } }
        primary?.let { throw it }
    }
    // Ownership of the byte source transfers here, with the two references, so everything up to
    // the context sits inside one scope that releases them: the caller's own size and seekable
    // getters, the option strings and the C call. A getter that threw used to leave both references,
    // the scratch buffer and the source alive for ever (#131).
    var unusedKeys: List<String> = emptyList()
    val ctx: CPointer<kc_fmt_ctx> = try {
        if (nested != null && ffkmp_fmt_nested_io_available() == 0) throw nestedOpenerNeedsPatchedFFmpeg()
        val canSeek = io.seekable
        val total = io.size ?: -1L
        val location = io.openedLocation()
        memScoped {
            val ctxVar = allocPointerTo<kc_fmt_ctx>()
            val n = options.size
            val keys = allocArray<CPointerVar<ByteVar>>(n)
            val values = allocArray<CPointerVar<ByteVar>>(n)
            options.entries.forEachIndexed { index, (key, value) ->
                keys[index] = key.forCArgument().cstr.ptr
                values[index] = value.forCArgument().cstr.ptr
            }
            val unusedVar = allocPointerTo<ffmpeg.kc_dict>()
            // Copied by the C side, so it may live in this scope; the StableRef behind it may not.
            val opener = nestedRef?.let { ref ->
                alloc<kc_io_opener>().apply {
                    opaque = ref.asCPointer()
                    open_fn = nestedOpen
                    read_fn = byteSourceRead
                    seek_fn = byteSourceSeek
                    close_fn = nestedClose
                    location_fn = nestedLocation
                    open_range_fn = nestedOpenRange
                }
            }
            val rc = ffkmp_fmt_open_input_io2(
                ctxVar.ptr,
                stableRef.asCPointer(),
                byteSourceRead,
                if (canSeek) byteSourceSeek else null,
                byteSourceTags,
                total,
                url?.forCArgument(),
                location,
                mimeType?.forCArgument(),
                opener?.ptr,
                keys, values, n, unusedVar.ptr, interrupt,
            )
            // The byte source's own exception is the cause, because FFmpeg only saw an error code.
            if (rc < 0) throw FFmpegException(avError(rc), state.takeFailure())
            val dict = unusedVar.value
            if (dict != null) {
                unusedKeys = buildList {
                    var entry = ffkmp_dict_get(dict, null)
                    while (entry != null) {
                        ffkmp_dict_entry_key(entry)?.toKString()?.let(::add)
                        entry = ffkmp_dict_get(dict, entry)
                    }
                }
                ffkmp_dict_free(unusedVar.ptr)
            }
            ctxVar.value ?: throw FFmpegException(FFmpegError.Internal("open_input_io returned NULL"))
        }
    } catch (failure: Throwable) {
        // The FULL cleanup, not just the references: an open that fails still owes the caller a
        // close. The failure stays the one the caller sees, and a close that fails too rides on it.
        try {
            cleanup()
        } catch (closeFailure: Throwable) {
            failure.addSuppressed(closeFailure)
        }
        throw failure
    }
    return assembleMediaSource(ctx, unusedOptions(options, unusedKeys), ioCleanup = cleanup, ioState = state, tagDecoder = options.tagDecoder, maxPicturePixels = options.maxPicturePixels)
}

/** The chapter table, bounds already in microseconds from the C side. */
private fun readChapters(ctx: CPointer<kc_fmt_ctx>, tagDecoder: TagDecoder?): List<Chapter> {
    val count = ffkmp_fmt_chapter_count(ctx)
    if (count <= 0) return emptyList()
    return memScoped {
        val id = alloc<LongVar>()
        val start = alloc<LongVar>()
        val end = alloc<LongVar>()
        buildList {
            for (index in 0 until count) {
                if (ffkmp_fmt_chapter_get(ctx, index, id.ptr, start.ptr, end.ptr) < 0) continue
                val metadata = readMetadata(ffkmp_fmt_chapter_metadata(ctx, index), tagDecoder)
                add(Chapter(id.value, start.value, end.value, metadata))
            }
        }
    }
}

/** The programme table (#148), against the [streams] this source lists. */
private fun readPrograms(ctx: CPointer<kc_fmt_ctx>, streams: List<StreamInfo>, tagDecoder: TagDecoder?): List<Program> {
    val count = ffkmp_fmt_program_count(ctx)
    if (count <= 0) return emptyList()
    val known = streams.mapTo(HashSet()) { it.index }
    return memScoped {
        val id = alloc<IntVar>()
        val number = alloc<IntVar>()
        val streamCount = alloc<IntVar>()
        buildList {
            for (index in 0 until count) {
                if (ffkmp_fmt_program_get(ctx, index, id.ptr, number.ptr, streamCount.ptr) < 0) continue
                val indexes = (0 until streamCount.value).map { ffkmp_fmt_program_stream(ctx, index, it) }.filter { it >= 0 }
                add(programOf(id.value, number.value, indexes, readMetadata(ffkmp_fmt_program_metadata(ctx, index), tagDecoder), known))
            }
        }
    }
}

private fun buildStreams(ctx: CPointer<kc_fmt_ctx>, tagDecoder: TagDecoder?): List<StreamInfo> =
    List(ffkmp_fmt_nb_streams(ctx).toInt()) { index -> readStreamEntry(ctx, index, tagDecoder) }

/** The entry of the stream at [i], as the open reads it and as a read reads a stream it added (#151). */
internal fun readStreamEntry(ctx: CPointer<kc_fmt_ctx>, i: Int, tagDecoder: TagDecoder?): StreamInfo {
    val s = ffkmp_fmt_stream(ctx, i.toUInt())
        ?: throw FFmpegException(FFmpegError.Internal("FFmpeg lost stream index $i from this MediaSource"))
    val par = ffkmp_stream_codecpar(s)
        ?: throw FFmpegException(FFmpegError.Internal("Stream $i has no codec parameters"))

    val typeRaw = ffkmp_codecpar_codec_type(par)
    val type = when (typeRaw) {
        ffkmp_media_type_video() -> MediaType.Video
        ffkmp_media_type_audio() -> MediaType.Audio
        ffkmp_media_type_subtitle() -> MediaType.Subtitle
        ffkmp_media_type_data() -> MediaType.Data
        ffkmp_media_type_attachment() -> MediaType.Attachment
        else -> MediaType.Unknown
    }

    val codecId = ffkmp_codecpar_codec_id(par)
    // The CODEC's canonical name, not whichever decoder this build registers for it: an AV1
    // stream must read "av1" whether or not libdav1d is compiled in, and a subtitle or
    // attachment stream with no decoder at all must still name its codec.
    val codecName = ffkmp_codec_id_name(codecId)?.toKString() ?: "codec_$codecId"

    val timeBase = readRational { num, den -> ffkmp_stream_time_base(s, num, den) }
    val avgFr    = readRational { num, den -> ffkmp_stream_avg_frame_rate(s, num, den) }
    val containerShape = readRational { num, den -> ffkmp_stream_sample_aspect_ratio(s, num, den) }.takeIf { it.num > 0 }
    val sar      = containerShape ?: readRational { num, den -> ffkmp_codecpar_sample_aspect_ratio(par, num, den) }
        .let { if (it.num == 0) Rational(1, 1) else it }

    return StreamInfo(
        index = ffkmp_stream_index(s),
        type = type,
        codec = CodecId(codecName),
        timeBase = timeBase,
        durationMicros = ffkmp_stream_duration_micros(s).takeIf { it > 0L },
        bitrateBps = ffkmp_codecpar_bit_rate(par).takeIf { it > 0L },
        video = if (type == MediaType.Video) VideoStreamInfo(
            width = ffkmp_codecpar_width(par),
            height = ffkmp_codecpar_height(par),
            pixelFormat = pixelFormatFromAv(ffkmp_codecpar_format(par)),
            frameRate = avgFr,
            sampleAspectRatio = sar,
            color = readCodecParameterColor(par),
            vp9 = if (codecName == "vp9") readVp9CodecInfo(par) else null,
            fieldOrder = FieldOrder.ofCode(ffkmp_codecpar_field_order(par)),
            hdr = readHdr(
                display = { q, flags -> ffkmp_codecpar_mastering_display(par, q, flags) },
                light = { maxCll, maxFall -> ffkmp_codecpar_content_light(par, maxCll, maxFall) },
            ),
            dolbyVision = readDolbyVisionConfig(par),
            crop = readVideoCrop(par),
            spherical = readSphericalMapping(par),
            stereo3d = readStereo3d(par),
            views = readViews(par),
            hasAlpha = ffkmp_stream_has_alpha(s) != 0,
            baseFrameRate = baseRate(readRational { num, den -> ffkmp_stream_guess_frame_rate(s, num, den) }, avgFr),
        ).also { it.containerPixelShape = containerShape } else null,
        audio = if (type == MediaType.Audio) AudioStreamInfo(
            sampleRate = ffkmp_codecpar_sample_rate(par),
            channels = ffkmp_codecpar_channels(par),
            sampleFormat = sampleFormatFromAv(ffkmp_codecpar_format(par)),
            // 0 from the helper means there is no mask to report, which is what null says here.
            channelLayoutMask = ffkmp_codecpar_ch_layout_mask(par).takeIf { it != 0L },
            channelLayout = readLayoutText { buffer, size -> ffkmp_codecpar_ch_layout_text(par, buffer, size) },
            replayGain = readReplayGain(par),
            bitsPerSample = ffkmp_codecpar_bits_per_sample(par).takeIf { it > 0 },
            seekPrerollMicros = prerollMicros(ffkmp_codecpar_seek_preroll(par), ffkmp_codecpar_sample_rate(par)),
            initialPaddingSamples = ffkmp_codecpar_initial_padding(par),
        ) else null,
        metadata = readMetadata(ffkmp_stream_metadata(s), tagDecoder),
        disposition = dispositionOf(ffkmp_stream_disposition(s)),
        rotationDegrees = ffkmp_stream_rotation_degrees(s),
        startTimeMicros = ffkmp_stream_start_time(s)
            .takeIf { it != Long.MIN_VALUE }
            ?.let { ffkmp_rescale_q(it, timeBase.num, timeBase.den, 1, 1_000_000) }
            ?: 0L,
        codecExtradata = readCodecExtradata(par),
        codecProfile = knownProfile(ffkmp_codecpar_profile(par)),
        codecProfileName = ffkmp_codecpar_profile_name(par)?.toKString(),
        mirrored = ffkmp_stream_mirrored(s) != 0,
        containerId = ffkmp_stream_id(s).takeIf { it != 0 },
        declaredFrameCount = ffkmp_stream_nb_frames(s).takeIf { it > 0L },
    )
}

private fun readCodecParameterColor(parameters: CPointer<kc_codec_par>): ColorInfo = declaredColor(
    matrix = ffkmp_codecpar_color_space(parameters),
    primaries = ffkmp_codecpar_color_primaries(parameters),
    transfer = ffkmp_codecpar_color_transfer(parameters),
    range = ffkmp_codecpar_color_range(parameters),
    chromaLocation = ffkmp_codecpar_chroma_location(parameters),
    alphaMode = ffkmp_codecpar_alpha_mode(parameters),
    width = ffkmp_codecpar_width(parameters),
    height = ffkmp_codecpar_height(parameters),
)

private fun readVp9CodecInfo(parameters: CPointer<kc_codec_par>): Vp9CodecInfo = Vp9CodecInfo(
    profile = Vp9Profile.fromNumber(ffkmp_codecpar_profile(parameters)),
    level = Vp9Level.fromCode(ffkmp_codecpar_level(parameters)),
    bitDepth = Vp9BitDepth.fromBits(ffkmp_codecpar_bit_depth(parameters)),
    chromaSubsampling = Vp9ChromaSubsampling.fromCode(ffkmp_codecpar_chroma_subsampling(parameters)),
)

internal fun readCodecExtradata(parameters: CPointer<kc_codec_par>): ByteArray? {
    val size = ffkmp_codecpar_extradata(parameters, null, 0)
    check0(size, "codec parameter extradata size")
    if (size == 0) return null

    val bytes = ByteArray(size)
    val copied = bytes.usePinned { pinned ->
        ffkmp_codecpar_extradata(parameters, pinned.addressOf(0).reinterpret(), size)
    }
    check0(copied, "codec parameter extradata copy")
    check(copied == size) { "Codec extradata changed while stream metadata was being copied" }
    return bytes
}

/** The bytes of the demuxer's exported binary option [name], or null when it exports no such option. */
private fun readExportedBytes(ctx: CPointer<kc_fmt_ctx>, name: String): ByteArray? {
    val size = ffkmp_fmt_exported_bytes(ctx, name, null, 0)
    if (size == KC_OPTION_NOT_FOUND) return null
    check0(size, "exported demuxer option size")
    if (size == 0) return ByteArray(0)

    val bytes = ByteArray(size)
    val copied = bytes.usePinned { pinned ->
        ffkmp_fmt_exported_bytes(ctx, name, pinned.addressOf(0).reinterpret(), size)
    }
    check0(copied, "exported demuxer option copy")
    check(copied == size) { "An exported demuxer option changed while it was being copied" }
    return bytes
}

/** Call [block] with two IntVar out-params, return the resulting [Rational]. */
private inline fun readRational(block: (CPointer<IntVar>, CPointer<IntVar>) -> Unit): Rational = memScoped {
    val n = alloc<IntVar>(); val d = alloc<IntVar>()
    block(n.ptr, d.ptr)
    Rational(n.value, d.value.takeIf { it != 0 } ?: 1)
}

/** The tag sets one read changed, either of them null when it did not change (#135). */
internal class TagChanges(val container: Map<String, String>?, val stream: Map<String, String>?)

/** The bytes of a C string, without the 0 at its end. */
private fun CPointer<ByteVar>.bytesToZero(): ByteArray {
    var size = 0
    while (this[size] != 0.toByte()) size++
    return readBytes(size)
}

internal fun readMetadata(dict: CPointer<kc_dict>?, tagDecoder: TagDecoder? = null): Map<String, String> {
    if (dict == null) return emptyMap()
    val out = LinkedHashMap<String, String>()
    var entry = ffkmp_dict_get(dict, null)
    while (entry != null) {
        val k = ffkmp_dict_entry_key(entry)?.toKString()
        val v = ffkmp_dict_entry_value(entry)
        if (k != null) out[k] = if (tagDecoder != null && v != null) tagDecoder.textOf(k, v.bytesToZero()) else v?.toKString().orEmpty()
        entry = ffkmp_dict_get(dict, entry)
    }
    return out
}

/**
 * The system whose hardware decoders [VideoDecoding.Hardware] tries: VideoToolbox on Apple
 * platforms, Direct3D 11 on Windows, NVDEC and VA-API on Linux. A native Android program has no
 * Java VM for MediaCodec, so it has none.
 */
@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
internal actual fun platformHardwareHost(): HardwareHost = when (kotlin.native.Platform.osFamily) {
    kotlin.native.OsFamily.MACOSX, kotlin.native.OsFamily.IOS, kotlin.native.OsFamily.TVOS -> HardwareHost.Apple
    kotlin.native.OsFamily.WINDOWS -> HardwareHost.Windows
    kotlin.native.OsFamily.LINUX -> HardwareHost.Linux
    else -> HardwareHost.Other
}

/** The channel layout that [read] writes into a buffer of the given size, or null when it answers that there is none. */
internal inline fun readLayoutText(read: (CPointer<ByteVar>, Int) -> Int): String? = memScoped {
    val text = allocArray<ByteVar>(KC_LAYOUT_TEXT_SIZE)
    if (read(text, KC_LAYOUT_TEXT_SIZE) == 1) text.toKString() else null
}

/** The hardware decoders of [stream] on this system: a device context behind the ordinary decoder. */
internal actual fun platformVideoRoutes(stream: StreamInfo, device: String?): List<HardwareVideoRoute> {
    val host = platformHardwareHost()
    return (if (device == null) hardwareDecodeOrder(host) else listOf(namedDeviceType(host, device))).map(HardwareVideoRoute::Accel)
}
