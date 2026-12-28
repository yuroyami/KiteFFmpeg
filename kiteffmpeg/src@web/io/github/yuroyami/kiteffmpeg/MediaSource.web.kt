package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions
import io.github.yuroyami.kiteffmpeg.dsl.refuseSeekBreakingOptions
import io.github.yuroyami.kiteffmpeg.dsl.unusedOptions
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codec_id_name
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecctx_from_par
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_alpha_mode
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_bit_depth
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_bit_rate
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_bits_per_sample
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_ch_layout_mask
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_ch_layout_text
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_channels
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_chroma_location
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_chroma_subsampling
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_codec_id
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_codec_type
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_color_primaries
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_color_range
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_color_space
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_color_transfer
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_content_light
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_extradata
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_field_order
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_format
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_height
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_initial_padding
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_level
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_mastering_display
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_profile
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_profile_name
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_sample_aspect_ratio
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_sample_rate
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_seek_preroll
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecpar_width
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_dict_entry_key
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_dict_entry_value
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_dict_free
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_dict_get
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_bit_rate
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_chapter_count
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_chapter_get
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_chapter_metadata
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_clock_restarts
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_close_input_io
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_cut
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_duration
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_duration_origin
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_exported_bytes
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_codecctx_limit_pictures
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_find_stream_info2
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_iformat_name
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_index_count
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_interrupt
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_is_seekable
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_layout_stamp
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_metadata
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_nb_streams
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_nested_io_available
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_next_keyframe
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_program_count
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_program_get
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_program_metadata
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_program_stream
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_protection_info
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_read_at
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_read_pause
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_read_play
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_read_progress
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_read_state
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_start_time
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_stream
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_take_tag_changes
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_duration
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_nb_samples
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_pts
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_sample_rate
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_pts
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_media_type_attachment
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_media_type_audio
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_media_type_data
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_media_type_subtitle
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_media_type_video
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_rescale_q
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_dts
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_duration
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_pos
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_pts
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_set_dts
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_set_pts
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_size
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_stream_index
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_avg_frame_rate
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_codecpar
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_discard_all
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_discard_none
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_disposition
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_duration_micros
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_guess_frame_rate
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_has_alpha
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_id
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_index
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_metadata
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_mirrored
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_nb_frames
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_rotation_degrees
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_sample_aspect_ratio
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_start_time
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_stream_time_base
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_strerror
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_subtitle_decoder_open3
import kotlin.js.JsAny
import kotlin.js.JsBigInt
import kotlin.js.toJsBigInt
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow

/**
 * An open container, over the codec module.
 *
 * Opened from a [MediaByteSource] only. There is no filesystem in a browser, so the `open(path)`
 * overloads refuse rather than pretending: whatever the caller has is already bytes.
 */
public actual class MediaSource internal constructor(
    private val contextSlot: Int,
    private val context: Int,
    /** Where the bytes come from: the byte source's bridge and the nested opener's, or a runtime's. */
    private val input: WebInput,
    private val unused: List<String>,
    metadata: Map<String, String>,
    private val tagDecoder: TagDecoder? = null,
    /** What the caller set for the pixels of a picture, or 0 for the defaults. */
    private val maxPicturePixels: Int = 0,
) : AutoCloseable {

    /** The codec module that holds this source, also after the page loaded another one. */
    private val owner: JsAny? = moduleInUseOrNull()

    private fun module(): JsAny = owner ?: requireModule()

    init {
        owner?.let { countOpen(it, 1) }
    }

    private var closed = false

    /** Cleared on close, checked by every reader and decoder that borrows this container. */
    private val lifetime = SourceLifetime()

    /**
     * The exception for a read, seek, pause or resume of this source that FFmpeg failed with [code],
     * typed by that code as on the JVM and native. When the source reads a [MediaByteSource], the
     * exception that source threw becomes the cause, because FFmpeg itself only received an error
     * code (#169).
     */
    internal fun demuxFailure(code: Int, what: String): FFmpegException =
        FFmpegException(webAvError(module(), code, what), input.takeFailure())

    /**
     * Starts one native demux operation. A callback failure which FFmpeg recovered from belongs
     * to that completed operation, not a later error. Successful callbacks must not clear a
     * failure here: the same operation can visit another input before returning its error.
     */
    internal fun beginDemuxOperation() = input.clearFailures()

    /** Marks this source as closed for an open that failed, which frees the context itself. */
    internal fun abandon() {
        closed = true
        lifetime.closed()
        owner?.let { countOpen(it, -1) }
    }

    /** A closed source throws IllegalStateException, with the message the other backends use. */
    private fun alive(): Int {
        check(!closed) { "MediaSource is closed" }
        return context
    }

    /**
     * The stream and programme lists as reads change them (#151), read at first use, as the lists
     * always were here, and then by every read.
     */
    internal val table: StreamTable by lazy {
        val m = module()
        val open = readStreams(m, alive(), tagDecoder)
        StreamTable(
            open,
            readPrograms(m, context, open, tagDecoder),
            readStamp = { ffkmp_fmt_layout_stamp(module(), context) },
            readCount = { ffkmp_fmt_nb_streams(module(), context) },
            readEntry = { index -> readStreamEntry(module(), context, index, tagDecoder) },
            readPrograms = { streams -> readPrograms(module(), context, streams, tagDecoder) },
        )
    }

    public actual val streams: List<StreamInfo> get() = table.streams

    public actual val durationMicros: Long?
        get() = ffkmp_fmt_duration(module(), alive()).takeIf { it > 0 }

    public actual val formatName: String
        get() = utf8OrNull(module(), ffkmp_fmt_iformat_name(module(), alive())).orEmpty()

    /** What the open read, replaced by each read that brings new container tags (#135). */
    private var tags: Map<String, String> = metadata

    public actual val metadata: Map<String, String> get() = tags

    /**
     * Lowers the tag changes the read just made raised, for the context and for stream
     * [streamIndex], replaces [metadata] when the container's changed, and answers the new sets, or
     * null when nothing changed (#135).
     */
    internal fun takeTagChanges(streamIndex: Int): TagChanges? {
        val m = module()
        val changes = ffkmp_fmt_take_tag_changes(m, context, streamIndex)
        if (changes == 0) return null
        val container = if (changes and TAGS_CONTAINER != 0) {
            readMetadata(m, ffkmp_fmt_metadata(m, context), tagDecoder).also { tags = it }
        } else null
        val stream = if (changes and TAGS_STREAM != 0 && streamIndex >= 0) {
            val native = ffkmp_fmt_stream(m, context, streamIndex)
            if (native == 0) null else readMetadata(m, ffkmp_stream_metadata(m, native), tagDecoder)
        } else null
        return TagChanges(container, stream)
    }

    public actual val chapters: List<Chapter>
        get() {
            val m = module()
            val context = alive()
            val count = ffkmp_fmt_chapter_count(m, context)
            if (count <= 0) return emptyList()
            // Three int64 out-slots in ONE allocation: the C side fills id, start and end together,
            // and three separate mallocs through a JS boundary would cost three crossings to say
            // the same thing.
            val slots = wasmAlloc(m, 24)
            try {
                return buildList {
                    for (index in 0 until count) {
                        if (ffkmp_fmt_chapter_get(m, context, index, slots, slots + 8, slots + 16) < 0) continue
                        add(
                            Chapter(
                                id = readInt64(m, slots),
                                startMicros = readInt64(m, slots + 8),
                                endMicros = readInt64(m, slots + 16),
                                metadata = readMetadata(m, ffkmp_fmt_chapter_metadata(m, context, index), tagDecoder),
                            ),
                        )
                    }
                }
            } finally {
                wasmFree(m, slots)
            }
        }

    /** Read once, at the first ask, because the payloads it comes from never change after the open. */
    public actual val matroska: MatroskaSegment? by lazy {
        val m = module()
        val context = alive()
        MatroskaReader.read(formatName) { name -> readExportedBytes(m, context, name) }
    }

    public actual val programs: List<Program> get() = table.programs

    public actual val streamGroups: List<StreamGroup> by lazy { readStreamGroups(module(), alive()) }

    public actual val unusedOpenOptions: List<String> get() = unused

    public actual val startTimeMicros: Long
        get() = ffkmp_fmt_start_time(module(), alive()).takeIf { it != Long.MIN_VALUE } ?: 0L

    public actual val bitrateBps: Long?
        get() = ffkmp_fmt_bit_rate(module(), alive()).takeIf { it > 0L }

    // Read on demand like durationMicros: FFmpeg settles it while it finds the stream info (#134).
    public actual val durationOrigin: DurationOrigin?
        get() = if (durationMicros == null) null else DurationOrigin.ofCode(ffkmp_fmt_duration_origin(module(), alive()))

    public actual val isSeekable: Boolean
        get() = ffkmp_fmt_is_seekable(module(), alive()) != 0

    public actual val primaryVideo: StreamInfo? get() = TrackSelector.Default.selectVideo(streams)
    public actual val primaryAudio: StreamInfo? get() = TrackSelector.Default.selectAudio(streams, programs, primaryVideo)

    /**
     * True while a packet reader holds the demux cursor.
     *
     * A container has ONE read position. Two readers, or a reader and a batch decode flow, moving
     * it at the same time interleave each other's packets and each other's seeks, and the caller
     * sees a stream that jumps about for no reason. The JVM and Native backends have always
     * refused the second one; this backend let them all through.
     */
    private var readerActive = false

    /** Whether a decode flow is collecting, which refuses [close] as on the other backends (#448). */
    private var demuxing = false

    internal fun beginPacketReader() {
        check(!readerActive) {
            "This MediaSource already has an open packet reader. A container has one demux cursor, " +
                "so close the first reader before opening another, or read several streams through " +
                "one reader with openPacketReader(streams)."
        }
        readerActive = true
        mender.startRead()
    }

    /** Where the demuxer stands, for the times of a stream that states none (#362). */
    private val cursor = CursorTime()

    internal fun endPacketReader() {
        cursor.moved()
        readerActive = false
    }

    /** Applies all FFmpeg discard flags, rolling back to [previous] before surfacing a failure. */
    internal fun applyPacketReaderSelection(selected: Set<Int>, previous: Set<Int>) {
        alive()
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
        val m = module()
        val live = alive()
        streams.forEach { info ->
            val stream = ffkmp_fmt_stream(m, live, info.index)
            if (stream == 0) {
                throw FFmpegException(
                    FFmpegError.Internal("FFmpeg lost stream index ${info.index} from this MediaSource"),
                )
            }
            if (info.index in wanted) {
                ffkmp_stream_discard_none(m, stream)
            } else {
                ffkmp_stream_discard_all(m, stream)
            }
        }
    }

    /** Restores defaults before returning the demux-cursor lease. Safe after source close. */
    internal fun closePacketReader() {
        try {
            if (!closed && !moduleFailed(module())) setStreamDiscardSelection(streams.mapTo(HashSet()) { it.index })
        } finally {
            endPacketReader()
        }
    }

    public actual var corruptData: CorruptData = CorruptData.Skip

    /**
     * Summed from the decoders the batch flows built, because this backend's flows drive real
     * [StreamDecoder] instances rather than a private decode loop.
     */
    private val divergences = DivergenceRecorder()

    public actual val streamDivergences: List<StreamDivergence> get() = divergences.found

    /** Compares the first frame of [stream] with what the container declared. */
    internal actual fun noteDecoded(stream: StreamInfo, info: () -> FrameInfo): Unit = divergences.observe(stream, info)

    public actual var corruptDataSkipped: Long = 0L
        internal set

    private val damaged = DamagedStretch()

    /** Whether the read that answered [code] is made again, after a damaged stretch that is then counted (#328). */
    internal fun readsOnAfter(code: Int): Boolean =
        damaged.readsOn(code, corruptData) { ffkmp_fmt_read_progress(module(), context) }.also { if (it) corruptDataSkipped++ }

    /** A read gave [packet]. */
    internal fun packetRead(m: JsAny, packet: Int) = damaged.passed {
        listOf(ffkmp_packet_stream_index(m, packet).toLong(), ffkmp_packet_dts(m, packet), ffkmp_packet_pos(m, packet), ffkmp_packet_size(m, packet).toLong())
    }

    /** The input was sought. */
    internal fun sought() {
        damaged.sought()
        mender.startRead()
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
        val decode = how()
        // Refused before any decoder exists. A duplicate index opened a second decoder over the
        // first one's map entry, and only the survivor was closed (#113).
        canonicalPacketSelection(table, streams)
        // Staged, because `associate` built them all and dropped the ones it had already built if
        // a later open threw, leaking one codec context each.
        val decoders = LinkedHashMap<Int, StreamDecoder>()
        // The counter accumulates for this source's LIFETIME, as it does on JVM and Native. It used
        // to be zeroed here and written only in the finally below, so a caller reading it mid-flow
        // always saw zero and a second pass erased the first one's total, which is not what the
        // commonMain KDoc promises.
        // Added to and never set, because the reader counts here too.
        val tally = DamageTally()
        fun countSkipped() {
            corruptDataSkipped += tally.news(decoders.values.sumOf { it.corruptDataSkipped })
        }
        val declaredByIndex = streams.associateBy { it.index }
        // Before the reader below moves the cursor.
        val clocks = streams.filter { it.type != MediaType.Subtitle }.associate { it.index to cursor.clockFor(it, startTimeMicros) }
        var busySince = TimeSource.Monotonic.markNow()
        // Every frame leaves through here so the FIRST one of each stream can be compared against
        // what the container declared. The stream comes from the loop, never from the frame: asking
        // the frame would mean reading its info on every frame, which is a dozen calls back across
        // the binding for a value most callers never look at. The recorder only runs the lambda for
        // a stream it has not seen, so info is read once per stream and never again.
        suspend fun emitObserved(streamIndex: Int, frame: Frame?): Frame? {
            if (frame == null) return null
            // A frame that states its time costs a few calls, not the dozen of its info.
            clocks[streamIndex]?.let { clock ->
                val m = frame.module()
                val pts = ffkmp_frame_pts(m, frame.pointer)
                if (pts != FrameInfo.NOPTS && declaredByIndex.getValue(streamIndex).type == MediaType.Audio) {
                    clock.nextSound(pts, ffkmp_frame_nb_samples(m, frame.pointer).toLong(), ffkmp_frame_sample_rate(m, frame.pointer))
                } else if (pts != FrameInfo.NOPTS) {
                    clock.nextPicture(pts, ffkmp_frame_duration(m, frame.pointer))
                } else {
                    clock.timeFor(frame.info)?.let { ffkmp_frame_set_pts(m, frame.pointer, it) }
                }
            }
            declaredByIndex[streamIndex]?.let { declared -> divergences.observe(declared) { frame.info } }
            // A frame a cancelled collector cannot receive is closed there (#199).
            handOver(frame)
            busySince = letEventsRun(busySince)
            return frame
        }
        suspend fun drain(decoder: StreamDecoder) {
            while (true) emitObserved(decoder.stream.index, decoder.receive()) ?: break
        }
        // Drain every decoder before finishing: frames can still be queued inside them.
        suspend fun finish() = decoders.values.forEach { decoder ->
            // The drain signal is an input like any other and can be refused. Sending it
            // once and assuming it landed ended the stream while the decoder was still
            // full, which on a buffered codec is its whole tail.
            while (!decoder.send(null)) drain(decoder)
            drain(decoder)
        }
        var reader: PacketReader? = null
        try {
            // One try owning both, because openPacketReader takes the cursor lease and can throw.
            // It used to sit BETWEEN the catch that unwound the decoders and the try that owns
            // their cleanup, so a throw there leaked every codec context just built.
            streams.forEach { decoders[it.index] = openDecoder(it, decode.forOne(it, streams), decode.threadCount, corruptData) }
            val live = openPacketReader(streams).also { reader = it }
            demuxing = true
            while (true) {
                busySince = letEventsRun(busySince)
                val packet = live.read()
                if (packet == null) {
                    finish()
                    countSkipped()
                    return@frameFlow
                }
                packet.use { p ->
                    val decoder = decoders[p.streamIndex]
                    if (decoder != null) {
                        mender.clock?.let { if (it.misplaces(decoder.stream, p.pts, p.dts)) ffkmp_packet_set_pts(module(), p.pointer, FrameInfo.NOPTS) }
                        // Send, drain, retry the SAME packet: false means the decoder did not take
                        // it, and the old code dropped it instead of offering it again. Every
                        // B-frame codec loses frames that way. FFmpeg guarantees a send is accepted
                        // once its output has been drained, which is what ends this loop.
                        do {
                            val isTaken = try {
                                decoder.send(p)
                            } catch (refusal: FFmpegException) {
                                // The decoders still hold frames from before the first packet that needs a key.
                                if (refusal.needsKey) finish()
                                throw refusal
                            }
                            drain(decoder)
                        } while (!isTaken)
                    }
                }
                // Live, per packet: a caller watching a long decode learns it is losing data while
                // it can still act on that, not only once the flow has finished.
                countSkipped()
            }
        } finally {
            // Only the flow that got the reader, so a second flow that was refused changes nothing.
            if (reader != null) demuxing = false
            // Read the decoders' counts BEFORE closing them: closed decoders answer nothing, and
            // this total is the only record that the decode was short.
            countSkipped()
            reader?.close()
            decoders.values.forEach { runCatching { it.close() } }
        }
    }

    @Deprecated("Kept for callers compiled before dispatcher existed.", level = DeprecationLevel.HIDDEN)
    public actual suspend fun seekMicros(micros: Long): Unit = seekMicros(micros, null)

    public actual suspend fun seekMicros(micros: Long, dispatcher: CoroutineDispatcher?): Unit = offload(dispatcher, this) {
        if (streams.isEmpty()) throw FFmpegException(FFmpegError.InvalidArgument(0, "cannot seek media with no streams"))
        // Every stream selected, as the other platforms seek the source: the seek checks that it
        // landed on a video keyframe in time, which it cannot with the video turned off, and the
        // packets it reads for that check are handed to the reads after it (#155).
        openPacketReader(streams).use { it.seek(micros, SeekDirection.Backward, null) }
        cursor.sought(micros)
    }

    @OptIn(KiteFFmpegLowLevelApi::class)
    @Deprecated("Kept for callers compiled before pick, decode and dispatcher existed.", level = DeprecationLevel.HIDDEN)
    public actual suspend fun extractFrame(atMicros: Long, stream: StreamInfo?): Frame =
        extractFrame(atMicros, stream, FramePick.AtOrAfter, DecodeOptions(), null)

    public actual suspend fun extractFrame(
        atMicros: Long,
        stream: StreamInfo?,
        pick: FramePick,
        decode: DecodeOptions,
        dispatcher: CoroutineDispatcher?,
    ): Frame = extractOnce(atMicros, stream, pick, decode, dispatcher)

    @KiteFFmpegLowLevelApi
    public actual fun mendClock(streams: List<StreamInfo>) {
        val live = alive()
        check(!demuxing && !readerActive) { "mendClock comes before a read of this MediaSource, and one is going on" }
        val chosen = if (streams.isEmpty()) emptySet() else canonicalPacketSelection(table, streams).keys
        mender.choose(if (ffkmp_fmt_clock_restarts(module(), live) == 1) chosen else emptySet())
    }

    /** Moves the packet that a read gave, of a stream that the table lists by now, as [mendClock] asked. */
    internal fun mendTimes(m: JsAny, packet: Int) {
        if (!mender.isOn) return
        val by = mender.shiftFor(this.streams.getOrNull(ffkmp_packet_stream_index(m, packet)), ffkmp_packet_dts(m, packet), ffkmp_packet_duration(m, packet))
        if (by == 0L) return
        val pts = ffkmp_packet_pts(m, packet)
        val dts = ffkmp_packet_dts(m, packet)
        if (pts != FrameInfo.NOPTS) ffkmp_packet_set_pts(m, packet, pts + by)
        if (dts != FrameInfo.NOPTS) ffkmp_packet_set_dts(m, packet, dts + by)
    }

    public actual fun openPacketReader(streams: List<StreamInfo>): PacketReader {
        val context = alive()
        val selection = canonicalPacketSelection(table, streams)
        beginPacketReader()
        try {
            applyPacketReaderSelection(
                selected = selection.keys,
                previous = this.streams.mapTo(HashSet()) { it.index },
            )
            return PacketReader(
                source = this,
                context = context,
                wanted = selection.keys,
                startTimeMicros = startTimeMicros,
                lifetime = lifetime,
                onClosed = ::closePacketReader,
            )
        } catch (failure: Throwable) {
            // The lease was taken and the reader that would return it never existed.
            try {
                if (!closed) setStreamDiscardSelection(this.streams.mapTo(HashSet()) { it.index })
            } catch (cleanup: Throwable) {
                failure.addSuppressed(cleanup)
            } finally {
                endPacketReader()
            }
            throw failure
        }
    }

    public actual fun openDecoder(
        stream: StreamInfo,
        threadCount: Int,
        lowDelay: Boolean,
        decoder: DecoderId?,
        options: DecoderOptions?,
        hardware: HardwareAccel?,
        corruptData: CorruptData,
        hardwareDevice: String?,
    ): StreamDecoder {
        val m = module()
        // Applied or refused, never ignored. Every parameter below used to be
        // accepted and dropped, so a caller who asked for a particular decoder, a particular
        // option, or hardware decoding ran something else and was never told.
        refuseHardware(hardware)
        requireHardwareFor(hardwareDevice, hardware)
        // Zero is FFmpeg's own "decide for me", and one is all this artifact can run: it has no
        // pthreads. A larger count is clamped to one, as FFmpeg clamps a count it cannot honour,
        // so common code that passes the core count opens on the web too (#246).
        // The identity rule the other backends apply: a StreamInfo can be forged, and a forged one
        // with a valid index would decode this source's stream as another file's.
        table.requireOwn(stream)
        val native = ffkmp_fmt_stream(m, alive(), stream.index)
        val par = ffkmp_stream_codecpar(m, native)
        return openStreamDecoder(m, ffkmp_codecpar_codec_id(m, par), stream, threadCount, lowDelay, decoder, options, lifetime, corruptData) { ctx ->
            val parRc = ffkmp_codecctx_from_par(m, ctx, par)
            if (parRc < 0) throw FFmpegException(webAvError(m, parRc, "avcodec_parameters_to_context"))
            val limitRc = ffkmp_codecctx_limit_pictures(m, ctx, maxPicturePixels)
            if (limitRc < 0) throw FFmpegException(webAvError(m, limitRc, "the limit of a picture"))
        }
    }

    @Deprecated("Kept for callers compiled before realTime existed.", level = DeprecationLevel.HIDDEN)
    @KiteFFmpegLowLevelApi
    public actual fun openSubtitleDecoder(stream: StreamInfo): SubtitleDecoder = openSubtitleDecoder(stream, false, null)

    @Deprecated("Kept for callers compiled before characterSet existed.", level = DeprecationLevel.HIDDEN)
    @KiteFFmpegLowLevelApi
    public actual fun openSubtitleDecoder(stream: StreamInfo, realTime: Boolean): SubtitleDecoder =
        openSubtitleDecoder(stream, realTime, null)

    @KiteFFmpegLowLevelApi
    public actual fun openSubtitleDecoder(stream: StreamInfo, realTime: Boolean, characterSet: String?): SubtitleDecoder {
        val m = module()
        require(stream.type == MediaType.Subtitle) { "Only subtitle streams can be decoded here, got ${stream.type}" }
        // The same identity rule the packet reader applies: a StreamInfo can be forged.
        table.requireOwn(stream)
        val slot = wasmAlloc(m, 4)
        try {
            // What FFmpeg logged while it refused rides on the exception (#170).
            return withLoggedReason {
                val context = alive()
                val rc = withCStringOrNull(m, characterSet) { ffkmp_subtitle_decoder_open3(m, context, stream.index, if (realTime) 1 else 0, it, maxPicturePixels, slot) }
                if (rc == FFmpegError.AVERROR_DECODER_NOT_FOUND) {
                    throw FFmpegException(FFmpegError.DecoderNotFound(rc, decoderNotFoundMessage(stream.codec, requested = null)))
                }
                if (rc < 0) throw FFmpegException(webAvError(m, rc, "opening the subtitle decoder").about(characterSet))
                SubtitleDecoder(readInt32(m, slot), stream, lifetime)
            }
        } finally {
            wasmFree(m, slot)
        }
    }


    /** Whether a [pause] is in effect, so that [resume] reaches FFmpeg only to lift one. */
    private var paused = false

    public actual fun pause(): Boolean = pauseUsing { m, context -> ffkmp_fmt_read_pause(m, context) }

    /** [pause] with FFmpeg's pause call given by the caller, which an asynchronous runtime waits for. */
    internal inline fun pauseUsing(readPause: (JsAny, Int) -> Int): Boolean {
        val context = alive()
        beginDemuxOperation()
        val rc = readPause(module(), context)
        if (rc < 0) throw demuxFailure(rc, "pausing the source")
        if (rc == 1) paused = true
        return rc == 1
    }

    public actual fun resume(): Boolean = resumeUsing { m, context -> ffkmp_fmt_read_play(m, context) }

    /** [resume] with FFmpeg's play call given by the caller, which an asynchronous runtime waits for. */
    internal inline fun resumeUsing(readPlay: (JsAny, Int) -> Int): Boolean {
        val context = alive()
        if (!paused) return false
        beginDemuxOperation()
        val rc = readPlay(module(), context)
        if (rc < 0) throw demuxFailure(rc, "resuming the source")
        paused = false
        return true
    }

    public actual fun interrupt() {
        /* Single-threaded runtime: nothing can be blocked while this runs, so the flag only
           makes later calls fail fast, which is still the honest half of the contract. */
        if (closed || moduleFailed(module())) return
        ffkmp_fmt_interrupt(module(), context)
    }

    // A source whose module stopped with a fault can never read again, like a closed one.
    public actual val readState: ReadState
        get() = if (closed || moduleFailed(module())) ReadState.Stopped else readStateOf(ffkmp_fmt_read_state(module(), context))

    /** What [recoversFromCancel] answered, or null while nothing asked. */
    private var recovers: Boolean? = null

    // Read at first use. An asynchronous runtime reads it in its lane, while the module is free (#284).
    // The close reads it at the latest, so that a closed source still answers (#336).
    public actual val recoversFromCancel: Boolean
        get() = recovers
            ?: recoversFromCancel(formatName, ffkmp_fmt_is_seekable(module(), alive()) != 0, durationMicros).also { recovers = it }

    public actual fun cancelRead() {
        if (closed || moduleFailed(module())) return
        if (recoversFromCancel) cutRead() else interrupt()
    }

    internal actual fun indexCount(streamIndex: Int): Int = ffkmp_fmt_index_count(module(), alive(), streamIndex)

    internal actual fun protectionInfo(streamIndex: Int): ByteArray? {
        val m = module()
        val context = alive()
        val size = ffkmp_fmt_protection_info(m, context, streamIndex, 0, 0)
        if (size < 0) throw FFmpegException(webAvError(m, size, "reading the encryption"))
        if (size == 0) return null
        val buffer = wasmAlloc(m, size)
        try {
            ffkmp_fmt_protection_info(m, context, streamIndex, buffer, size)
            return readBytes(m, buffer, size)
        } finally {
            wasmFree(m, buffer)
        }
    }

    internal actual fun nextKeyframe(streamIndex: Int, from: Int, into: LongArray): Int {
        val m = module()
        val slots = wasmAlloc(m, 16)
        try {
            return ffkmp_fmt_next_keyframe(m, alive(), streamIndex, from, slots, slots + 8).also {
                into[0] = readInt64(m, slots)
                into[1] = readInt64(m, slots + 8)
            }
        } finally {
            wasmFree(m, slots)
        }
    }

    internal actual fun readAt(position: Long, size: Int): ByteArray {
        val m = module()
        val room = wasmAlloc(m, size)
        try {
            val count = ffkmp_fmt_read_at(m, alive(), position, room, size)
            if (count < 0) throw demuxFailure(count, "reading the index")
            return readBytes(m, room, count)
        } finally {
            wasmFree(m, room)
        }
    }

    /* Single-threaded runtime: nothing reads while this runs, so the cut only marks the next read. */
    internal actual fun cutRead() {
        if (closed) return
        ffkmp_fmt_cut(module(), context)
    }

    /** What [releaseAtClose] registered, run after [close] frees the context. */
    private var releases: List<() -> Unit> = emptyList()

    internal actual fun releaseAtClose(release: () -> Unit) {
        releases = releases + release
    }

    actual override fun close() {
        check(!demuxing) {
            "Cannot close MediaSource while a decode flow is collecting. Cancel or finish collection first."
        }
        closeUsing { m, slot -> ffkmp_fmt_close_input_io(m, slot) }
    }

    /** [close] with FFmpeg's close call given by the caller, which an asynchronous runtime waits for. */
    internal inline fun closeUsing(closeInput: (JsAny, Int) -> Unit) {
        if (closed) return
        // Best effort: a failure here must not keep the source open.
        if (recovers == null) recovers = runCatching { recoversFromCancel }.getOrDefault(false)
        closed = true
        owner?.let { countOpen(it, -1) }
        // Before the context goes: every reader and decoder holding it raw must stop using it.
        lifetime.closed()
        val m = module()
        // Every step runs whichever one throws, as on the other backends (#112).
        val failures = CloseFailures()
        failures.run { closeInput(m, contextSlot) }
        failures.run { wasmFree(m, contextSlot) }
        failures.run { input.release() }
        releases.forEach { release -> failures.run(release) }
        failures.rethrow()
    }

    public actual companion object {
        public actual fun open(path: String): MediaSource = throw noFilesystem(path)

        public actual fun open(
            path: String,
            options: Map<String, String>,
            interrupt: OpenInterrupt?,
        ): MediaSource = throw noFilesystem(path)

        // Single-threaded runtime: nothing can raise the request while the open runs, so it is
        // checked before the open and bound to the source after it.
        public actual fun open(
            io: MediaByteSource,
            options: Map<String, String>,
            interrupt: OpenInterrupt?,
            url: String?,
            mimeType: String?,
            nestedOpener: MediaByteOpener?,
        ): MediaSource = openOwning(io) { handOver ->
            refuseSeekBreakingOptions(options)
            openUnderSingleThreaded(interrupt) {
                val m = requireModule()
                // What FFmpeg logged while it refused rides on the exception (#170).
                withLoggedReason { openIo(m, handOver(), options, url, mimeType, nestedOpener) }
            }
        }

        @Deprecated("Use the overload with url, mimeType and nestedOpener.", level = DeprecationLevel.HIDDEN)
        public actual fun open(
            io: MediaByteSource,
            options: Map<String, String>,
            interrupt: OpenInterrupt?,
        ): MediaSource = open(io, options, interrupt, url = null, mimeType = null, nestedOpener = null)

        /** The open behind the byte-source overload. It owns [io] from the call on. */
        private fun openIo(
            m: JsAny,
            io: MediaByteSource,
            options: Map<String, String>,
            url: String? = null,
            mimeType: String? = null,
            nestedOpener: MediaByteOpener? = null,
        ): MediaSource {
            if (nestedOpener != null && ffkmp_fmt_nested_io_available(m) == 0) {
                // A close that also fails has nothing to add to the refusal.
                runCatching { io.close() }
                throw nestedOpenerNeedsPatchedFFmpeg()
            }
            // Read before the bridge, which may stage the source whole and close it. The open owns
            // io already, so a getter that throws closes it, and a close that fails too rides on it.
            val location = try {
                io.openedLocation()
            } catch (failure: Throwable) {
                runCatching { io.close() }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
            val bridge = WebIoBridge.install(io)
            val nested = try {
                nestedOpener?.let { WebNestedOpener(m, it) }
            } catch (failure: Throwable) {
                runCatching { bridge.release() }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
            // Every failure of the open gives back the bridge and the nested callbacks. FFmpeg has
            // released each nested source by then, on a failed open and in the close alike. A source
            // read on demand is closed with the bridge, and a close that fails then has nothing to
            // add to the failure on its way up.
            val releaseIo = {
                runCatching { bridge.release() }
                nested?.let { runCatching { it.release() } }
                Unit
            }
            return openWebSource(
                m, SyncWebInput(bridge, nested), options, releaseIo,
                openInput = { slot, keys, values, unusedSlot ->
                    if (url == null && location == null && mimeType == null && nested == null && bridge.tagsPointer == 0) {
                        openInputIo(
                            m, slot, bridge.readPointer, bridge.seekPointer, bridge.size.toJsBigInt(),
                            keys, values, options.size, unusedSlot,
                        )
                    } else {
                        // Input only, copied by the C side, so all three go back right after the call.
                        var urlPointer = 0
                        var locationPointer = 0
                        var mimePointer = 0
                        // Copied by the C side as well; the callbacks it names live until the close.
                        var openerPointer = 0
                        try {
                            urlPointer = url?.let { allocCString(m, it) } ?: 0
                            locationPointer = location?.let { allocCString(m, it) } ?: 0
                            mimePointer = mimeType?.let { allocCString(m, it) } ?: 0
                            openerPointer = nested?.writeStruct() ?: 0
                            openInputIo2(
                                m, slot, bridge.readPointer, bridge.seekPointer, bridge.tagsPointer, bridge.size.toJsBigInt(),
                                urlPointer, locationPointer, mimePointer, openerPointer, keys, values,
                                options.size, unusedSlot,
                            )
                        } finally {
                            if (urlPointer != 0) wasmFree(m, urlPointer)
                            if (locationPointer != 0) wasmFree(m, locationPointer)
                            if (mimePointer != 0) wasmFree(m, mimePointer)
                            if (openerPointer != 0) wasmFree(m, openerPointer)
                        }
                    }
                },
                findStreamInfo = { context, maxPixels -> ffkmp_fmt_find_stream_info2(m, context, maxPixels) },
                closeInput = { slot -> ffkmp_fmt_close_input_io(m, slot) },
            ).also { media -> nested?.let { media.releaseAtClose(it::release) } }
        }

        private fun noFilesystem(path: String) = FFmpegException(
            FFmpegError.Unsupported(
                0,
                "A browser has no filesystem, so MediaSource.open(\"${addressForMessage(path)}\") cannot work. Open a " +
                    "MediaByteSource instead: whatever the page has is already bytes, from a File, " +
                    "a fetch response or an ArrayBuffer.",
            ),
        )
    }
}

/**
 * Where a web [MediaSource] gets its bytes, as far as the source itself needs to know: the failure
 * a byte source call left behind, and what to release at the close.
 */
internal interface WebInput {

    /** The exception a byte source threw inside the last demux call, taken once. */
    fun takeFailure(): Throwable?

    /** Forgets a failure that FFmpeg recovered from, before the next demux call. */
    fun clearFailures()

    /** Releases what the input holds in the codec module, after the context is closed. */
    fun release()
}

/** The input of the synchronous API: a byte source's bridge, and a nested opener's when there is one. */
internal class SyncWebInput(private val bridge: WebIoBridge, private val nested: WebNestedOpener?) : WebInput {
    // The opener's own exception explains an error too, because FFmpeg only saw an error code.
    override fun takeFailure(): Throwable? = bridge.takeFailure() ?: nested?.takeFailure()

    override fun clearFailures() {
        bridge.takeFailure()
        nested?.takeFailure()
    }

    override fun release() = bridge.release()
}

/**
 * Opens a container on [m] through [input] and reads its stream information. The three native
 * calls come from the caller: the synchronous API passes calls that answer at once, and an
 * asynchronous runtime passes calls that wait. [releaseIo] gives the input back when the open fails.
 */
internal inline fun openWebSource(
    m: JsAny,
    input: WebInput,
    options: Map<String, String>,
    releaseIo: () -> Unit,
    openInput: (slot: Int, keys: Int, values: Int, unusedSlot: Int) -> Int,
    findStreamInfo: (context: Int, maxPixels: Int) -> Int,
    closeInput: (slot: Int) -> Unit,
): MediaSource {
    var slot = 0
    // The unused-option dictionary FFmpeg hands back, as its own out-slot. The binding
    // used to pass a null pointer here and then guess the answer from the key array, which
    // the C side never writes to, so every option was reported unused on every open
    // Ask for the dictionary and read it instead.
    var unusedSlot = 0
    // An allocation that fails here gives back the ones before it and the input (#142).
    val opts = try {
        slot = wasmAlloc(m, 4)
        unusedSlot = wasmAlloc(m, 4)
        writeInt32(m, unusedSlot, 0)
        CStringArrays.of(m, options)
    } catch (failure: Throwable) {
        if (unusedSlot != 0) wasmFree(m, unusedSlot)
        if (slot != 0) wasmFree(m, slot)
        releaseIo()
        throw failure
    }
    input.clearFailures()
    val rc = try {
        openInput(slot, opts.keys, opts.values, unusedSlot)
    } catch (failure: Throwable) {
        // The option arrays are released by the finally below on this path too, so they
        // are deliberately absent here: freeing them twice corrupts the module's heap.
        wasmFree(m, unusedSlot); wasmFree(m, slot); releaseIo(); throw failure
    } finally {
        // Input only, and consumed by the call: FFmpeg copied what it wanted into its own
        // dictionary, so these go back whatever the outcome was.
        opts.free(m)
    }
    if (rc < 0) {
        // Nothing to release: on failure the C side frees the dictionary it built and
        // leaves the out-slot at the NULL it wrote on entry.
        wasmFree(m, unusedSlot); wasmFree(m, slot)
        // Taken before the input goes, because a byte source's exception is the cause.
        val cause = input.takeFailure()
        releaseIo()
        throw FFmpegException(webAvError(m, rc, "avformat_open_input"), cause)
    }
    val leftover = unusedOptions(options, drainUnusedKeys(m, unusedSlot))
    wasmFree(m, unusedSlot)
    val ctx = readInt32(m, slot)
    input.clearFailures()
    val infoRc = findStreamInfo(ctx, options.maxPicturePixels)
    if (infoRc < 0) {
        val cause = input.takeFailure()
        closeInput(slot)
        wasmFree(m, slot)
        releaseIo()
        throw FFmpegException(webAvError(m, infoRc, "avformat_find_stream_info"), cause)
    }
    val tags = try {
        // The streams' and the source's metadata already hold what the probe's reads
        // applied, so only a change after the open reaches a packet (#135).
        ffkmp_fmt_take_tag_changes(m, ctx, -1)
        readMetadata(m, ffkmp_fmt_metadata(m, ctx), options.tagDecoder)
    } catch (failure: Throwable) {
        closeInput(slot)
        wasmFree(m, slot)
        releaseIo()
        throw failure
    }
    val source = MediaSource(slot, ctx, input, leftover, tags, options.tagDecoder, options.maxPicturePixels)
    if (options.tagDecoder != null) {
        try {
            // Read at the first ask otherwise, where a tag decoder that throws would fail that ask and not the open.
            source.streams
            source.chapters
        } catch (failure: Throwable) {
            source.abandon()
            closeInput(slot)
            wasmFree(m, slot)
            releaseIo()
            throw failure
        }
    }
    return source
}

/** The programme table (#148), against the [streams] this source lists. */
private fun readPrograms(m: kotlin.js.JsAny, context: Int, streams: List<StreamInfo>, tagDecoder: TagDecoder?): List<Program> {
    val count = ffkmp_fmt_program_count(m, context)
    if (count <= 0) return emptyList()
    val known = streams.mapTo(HashSet()) { it.index }
    // The id, the number and the stream count in one allocation, as the chapter table reads.
    val slots = wasmAlloc(m, 12)
    try {
        return buildList {
            for (index in 0 until count) {
                if (ffkmp_fmt_program_get(m, context, index, slots, slots + 4, slots + 8) < 0) continue
                val indexes = (0 until readInt32(m, slots + 8))
                    .map { ffkmp_fmt_program_stream(m, context, index, it) }
                    .filter { it >= 0 }
                add(
                    programOf(
                        id = readInt32(m, slots),
                        number = readInt32(m, slots + 4),
                        streamIndices = indexes,
                        metadata = readMetadata(m, ffkmp_fmt_program_metadata(m, context, index), tagDecoder),
                        known = known,
                    ),
                )
            }
        }
    } finally {
        wasmFree(m, slots)
    }
}

private fun readStreams(m: kotlin.js.JsAny, context: Int, tagDecoder: TagDecoder?): List<StreamInfo> =
    List(ffkmp_fmt_nb_streams(m, context)) { index -> readStreamEntry(m, context, index, tagDecoder) }

/** The entry of the stream at [i], as the open reads it and as a read reads a stream it added (#151). */
private fun readStreamEntry(m: kotlin.js.JsAny, context: Int, i: Int, tagDecoder: TagDecoder?): StreamInfo {
    val native = ffkmp_fmt_stream(m, context, i)
    if (native == 0) {
        throw FFmpegException(FFmpegError.Internal("FFmpeg lost stream index $i from this MediaSource"))
    }
    val par = ffkmp_stream_codecpar(m, native)
    val kind = when (ffkmp_codecpar_codec_type(m, par)) {
        ffkmp_media_type_video(m) -> MediaType.Video
        ffkmp_media_type_audio(m) -> MediaType.Audio
        ffkmp_media_type_subtitle(m) -> MediaType.Subtitle
        ffkmp_media_type_data(m) -> MediaType.Data
        ffkmp_media_type_attachment(m) -> MediaType.Attachment
        // Everything else is genuinely unknown. Calling it Data erased the difference between
        // a timed-metadata stream, a font the container carries, and a type this build does
        // not know, which are three different answers to "can you play this".
        else -> MediaType.Unknown
    }
    val timeBase = readTimeBase(m, native)
    val containerShape = readRational(m) { n, d -> ffkmp_stream_sample_aspect_ratio(m, native, n, d) }.takeIf { it.num > 0 }
    val codecName = utf8OrNull(m, ffkmp_codec_id_name(m, ffkmp_codecpar_codec_id(m, par))).orEmpty()
    return StreamInfo(
        index = ffkmp_stream_index(m, native),
        type = kind,
        codec = CodecId(codecName),
        timeBase = timeBase,
        durationMicros = ffkmp_stream_duration_micros(m, native).takeIf { it > 0 },
        bitrateBps = ffkmp_codecpar_bit_rate(m, par).takeIf { it > 0 },
        video = if (kind == MediaType.Video) {
            val averageRate = readRational(m) { n, d -> ffkmp_stream_avg_frame_rate(m, native, n, d) }
            VideoStreamInfo(
                width = ffkmp_codecpar_width(m, par),
                height = ffkmp_codecpar_height(m, par),
                pixelFormat = pixelFormatOf(m, ffkmp_codecpar_format(m, par)),
                frameRate = averageRate,
                sampleAspectRatio = containerShape
                    ?: readRational(m) { n, d -> ffkmp_codecpar_sample_aspect_ratio(m, par, n, d) }.takeIf { it.num > 0 }
                    ?: Rational(1, 1),
                color = readParameterColor(m, par),
                vp9 = if (codecName == "vp9") readVp9CodecInfo(m, par) else null,
                fieldOrder = FieldOrder.ofCode(ffkmp_codecpar_field_order(m, par)),
                hdr = readHdr(
                    m,
                    display = { q, flags -> ffkmp_codecpar_mastering_display(m, par, q, flags) },
                    light = { maxCll, maxFall -> ffkmp_codecpar_content_light(m, par, maxCll, maxFall) },
                ),
                dolbyVision = readDolbyVisionConfig(m, par),
                crop = readVideoCrop(m, par),
                spherical = readSphericalMapping(m, par),
                stereo3d = readStereo3d(m, par),
                views = readViews(m, par),
                hasAlpha = ffkmp_stream_has_alpha(m, native) != 0,
                baseFrameRate = baseRate(readRational(m) { n, d -> ffkmp_stream_guess_frame_rate(m, native, n, d) }, averageRate),
            ).also { it.containerPixelShape = containerShape }
        } else {
            null
        },
        audio = if (kind == MediaType.Audio) {
            AudioStreamInfo(
                sampleRate = ffkmp_codecpar_sample_rate(m, par),
                channels = ffkmp_codecpar_channels(m, par),
                sampleFormat = sampleFormatOf(m, ffkmp_codecpar_format(m, par)),
                channelLayoutMask = ffkmp_codecpar_ch_layout_mask(m, par).takeIf { it != 0L },
                channelLayout = readLayoutText(m) { text, size -> ffkmp_codecpar_ch_layout_text(m, par, text, size) },
                replayGain = readReplayGain(m, par),
                bitsPerSample = ffkmp_codecpar_bits_per_sample(m, par).takeIf { it > 0 },
                seekPrerollMicros = prerollMicros(ffkmp_codecpar_seek_preroll(m, par), ffkmp_codecpar_sample_rate(m, par)),
                initialPaddingSamples = ffkmp_codecpar_initial_padding(m, par),
            )
        } else {
            null
        },
        rotationDegrees = ffkmp_stream_rotation_degrees(m, native),
        mirrored = ffkmp_stream_mirrored(m, native) != 0,
        containerId = ffkmp_stream_id(m, native).takeIf { it != 0 },
        declaredFrameCount = ffkmp_stream_nb_frames(m, native).takeIf { it > 0L },
        disposition = dispositionOf(ffkmp_stream_disposition(m, native)),
        metadata = readMetadata(m, ffkmp_stream_metadata(m, native), tagDecoder),
        startTimeMicros = ffkmp_stream_start_time(m, native)
            .takeIf { it != Long.MIN_VALUE }
            ?.let { ffkmp_rescale_q(m, it, timeBase.num, timeBase.den, 1, 1_000_000) }
            ?: 0L,
        codecExtradata = readCodecExtradata(m, par),
        codecProfile = knownProfile(ffkmp_codecpar_profile(m, par)),
        codecProfileName = ffkmp_codecpar_profile_name(m, par).let { if (it == 0) null else utf8OrNull(m, it) },
    )
}

private fun readTimeBase(m: kotlin.js.JsAny, stream: Int): Rational =
    readRational(m, fallbackNum = 1, fallbackDen = 1_000_000) { n, d ->
        ffkmp_stream_time_base(m, stream, n, d)
    }

/**
 * Reads any `(int *num, int *den)` pair out of the codec module.
 *
 * Several entry points answer through two out-parameters, which JavaScript cannot pass directly, so
 * each needs a scratch pair in codec memory. One helper rather than three copies of the same eight
 * lines. A zero denominator means FFmpeg declared nothing and the caller's fallback applies: an
 * undeclared frame rate is 0/1 ("unknown"), an undeclared aspect ratio is 1/1 ("square"), and an
 * undeclared time base is microseconds.
 */
internal inline fun readRational(
    m: kotlin.js.JsAny,
    fallbackNum: Long = 0,
    fallbackDen: Long = 1,
    read: (numPtr: Int, denPtr: Int) -> Unit,
): Rational {
    val scratch = wasmAlloc(m, 8)
    try {
        read(scratch, scratch + 4)
        val num = readInt32(m, scratch)
        val den = readInt32(m, scratch + 4)
        return if (den == 0) Rational.of(fallbackNum, fallbackDen) else Rational.of(num.toLong(), den.toLong())
    } finally {
        wasmFree(m, scratch)
    }
}

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun openInputIo(
    module: kotlin.js.JsAny,
    out: Int,
    readFn: Int,
    seekFn: Int,
    size: JsBigInt,
    keys: Int,
    values: Int,
    count: Int,
    unused: Int,
): Int =
    js("{ try { return module._ffkmp_fmt_open_input_io(out, 0, readFn, seekFn, size, keys, values, count, unused, 0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

/**
 * The byte-source open with a tags callback or 0, a url, the source's location, a MIME type for the
 * probe, and a nested opener or 0.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun openInputIo2(
    module: kotlin.js.JsAny,
    out: Int,
    readFn: Int,
    seekFn: Int,
    tagsFn: Int,
    size: JsBigInt,
    url: Int,
    location: Int,
    mime: Int,
    opener: Int,
    keys: Int,
    values: Int,
    count: Int,
    unused: Int,
): Int =
    js("{ try { return module._ffkmp_fmt_open_input_io2(out, 0, readFn, seekFn, tagsFn, size, url, location, mime, opener, keys, values, count, unused, 0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

/**
 * The declared colour, with FFmpeg's Unspecified values filled in by the same guess the other
 * backends make, so the three agree about a stream that declares nothing.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun readParameterColor(m: kotlin.js.JsAny, par: Int): ColorInfo = declaredColor(
    matrix = ffkmp_codecpar_color_space(m, par),
    primaries = ffkmp_codecpar_color_primaries(m, par),
    transfer = ffkmp_codecpar_color_transfer(m, par),
    range = ffkmp_codecpar_color_range(m, par),
    chromaLocation = ffkmp_codecpar_chroma_location(m, par),
    alphaMode = ffkmp_codecpar_alpha_mode(m, par),
    width = ffkmp_codecpar_width(m, par),
    height = ffkmp_codecpar_height(m, par),
)

/**
 * The VP9 profile, level, bit depth and chroma subsampling, through the same four generic
 * accessors the JVM and native backends read. A value FFmpeg does not know stays null.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun readVp9CodecInfo(m: kotlin.js.JsAny, par: Int): Vp9CodecInfo = Vp9CodecInfo(
    profile = Vp9Profile.fromNumber(ffkmp_codecpar_profile(m, par)),
    level = Vp9Level.fromCode(ffkmp_codecpar_level(m, par)),
    bitDepth = Vp9BitDepth.fromBits(ffkmp_codecpar_bit_depth(m, par)),
    chromaSubsampling = Vp9ChromaSubsampling.fromCode(ffkmp_codecpar_chroma_subsampling(m, par)),
)

/**
 * The codec's own configuration bytes (SPS/PPS and friends), asked for by size and then copied.
 *
 * Two calls, because the C side reports the size when handed a null destination. A caller that
 * decodes a raw stream elsewhere, WebCodecs above all, cannot configure its decoder without these.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun readCodecExtradata(m: kotlin.js.JsAny, par: Int): ByteArray? {
    val size = ffkmp_codecpar_extradata(m, par, 0, 0)
    if (size <= 0) return null
    val buffer = wasmAlloc(m, size)
    try {
        val copied = ffkmp_codecpar_extradata(m, par, buffer, size)
        if (copied != size) return null
        return readBytes(m, buffer, size)
    } finally {
        wasmFree(m, buffer)
    }
}

/**
 * The bytes of the demuxer's exported binary option [name], or null when it exports no such option,
 * or when the module was linked before the C layer could copy one out.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun readExportedBytes(m: kotlin.js.JsAny, context: Int, name: String): ByteArray? {
    if (!hasExportedBytes(m)) return null
    return withCString(m, name) { cName ->
        val size = ffkmp_fmt_exported_bytes(m, context, cName, 0, 0)
        if (size < 0) {
            null
        } else {
            // One byte more than the payload, so that an empty one still has a buffer to copy into.
            val buffer = wasmAlloc(m, size + 1)
            try {
                val copied = ffkmp_fmt_exported_bytes(m, context, cName, buffer, size)
                if (copied == size) readBytes(m, buffer, size) else null
            } finally {
                wasmFree(m, buffer)
            }
        }
    }
}

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun hasExportedBytes(module: kotlin.js.JsAny): Boolean = js("typeof module._ffkmp_fmt_exported_bytes === 'function'")

/** The tag sets one read changed, either of them null when it did not change (#135). */
internal class TagChanges(val container: Map<String, String>?, val stream: Map<String, String>?)

/** The two answers of `ffkmp_fmt_take_tag_changes`, `KC_TAGS_CONTAINER` and `KC_TAGS_STREAM`. */
private const val TAGS_CONTAINER = 1
private const val TAGS_STREAM = 2

/**
 * Walks an FFmpeg metadata dictionary into a map, in the order the container wrote it.
 *
 * Borrowed, not owned: these dictionaries belong to the format context or the stream, so this
 * reads and never frees. Contrast [drainUnusedKeys] below, which owns the dictionary it walks.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun readMetadata(m: kotlin.js.JsAny, dict: Int, tagDecoder: TagDecoder? = null): Map<String, String> {
    if (dict == 0) return emptyMap()
    val out = LinkedHashMap<String, String>()
    var entry = 0
    while (true) {
        entry = ffkmp_dict_get(m, dict, entry)
        if (entry == 0) break
        val key = utf8OrNull(m, ffkmp_dict_entry_key(m, entry)) ?: continue
        val value = ffkmp_dict_entry_value(m, entry)
        out[key] = if (tagDecoder != null && value != 0) tagDecoder.textOf(key, readBytes(m, value, cStringSize(m, value))) else utf8OrNull(m, value).orEmpty()
    }
    return out
}

/**
 * Walks the unused-option dictionary at [slot] into its key names, then frees it.
 *
 * The dictionary is FFmpeg's own answer about which options it did not consume, and this is the
 * only place that answer exists: the key array the caller passed in is input only. Empty when the
 * slot holds NULL, which is what an open with no options or a failed open leaves behind.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun drainUnusedKeys(m: kotlin.js.JsAny, slot: Int): List<String> {
    val dict = readInt32(m, slot)
    if (dict == 0) return emptyList()
    val keys = mutableListOf<String>()
    var entry = 0
    while (true) {
        entry = ffkmp_dict_get(m, dict, entry)
        if (entry == 0) break
        utf8OrNull(m, ffkmp_dict_entry_key(m, entry))?.let { keys += it }
    }
    // Takes the slot, not the value: the helper NULLs the caller's pointer as it frees.
    ffkmp_dict_free(m, slot)
    return keys
}

/** Two NULL-terminated `char *` arrays in codec memory, which is how the C surface takes options. */
internal class CStringArrays(val keys: Int, val values: Int, private val strings: List<Int>) {

    fun free(m: kotlin.js.JsAny) {
        strings.forEach { wasmFree(m, it) }
        if (keys != 0) wasmFree(m, keys)
        if (values != 0) wasmFree(m, values)
    }

    companion object {
        fun of(m: kotlin.js.JsAny, options: Map<String, String>): CStringArrays {
            if (options.isEmpty()) return CStringArrays(0, 0, emptyList())
            val strings = mutableListOf<Int>()
            var keys = 0
            var values = 0
            try {
                keys = wasmAlloc(m, options.size * 4)
                values = wasmAlloc(m, options.size * 4)
                options.entries.forEachIndexed { index, (key, value) ->
                    val keyPtr = allocCString(m, key).also { strings += it }
                    val valuePtr = allocCString(m, value).also { strings += it }
                    writeInt32(m, keys + index * 4, keyPtr)
                    writeInt32(m, values + index * 4, valuePtr)
                }
            } catch (failure: Throwable) {
                // A failed allocation part way gives back every one before it (#142).
                CStringArrays(keys, values, strings).free(m)
                throw failure
            }
            return CStringArrays(keys, values, strings)
        }
    }
}

/**
 * FFmpeg's failure [code] typed as the JVM and native backends type it, with FFmpeg's own text for
 * the code after [label] (#171).
 */
internal fun webAvError(m: kotlin.js.JsAny, code: Int, label: String): FFmpegError {
    val text = utf8OrNull(m, ffkmp_strerror(m, code)) ?: "AVERROR($code)"
    return webFromCode(code, "$label: $text (code=$code)")
}

/**
 * `FFmpegError.fromCode` for a code from the web codec module, which keeps [code] as it came.
 *
 * The module is built with Emscripten, whose errno numbers are WASI's, not the Linux, Apple and
 * Windows ones `FFmpegError.fromCode` reads: AVERROR(EIO) there is -29, not -5, and -2 is EACCES,
 * not ENOENT. Read with the common table, an I/O failure, an allocation failure and an invalid
 * argument all arrived as [FFmpegError.AvError] on the web (#206). An errno-range code this table
 * does not name stays [FFmpegError.AvError] rather than borrowing another platform's meaning.
 */
internal fun webFromCode(code: Int, message: String): FFmpegError = when (code) {
    -WASI_EACCES, -WASI_EPERM -> FFmpegError.PermissionDenied(code, message)
    -WASI_ENOENT -> FFmpegError.FileNotFound(code, message)
    -WASI_EIO -> FFmpegError.Io(code, message)
    -WASI_ENOMEM -> FFmpegError.OutOfMemory(code, message)
    -WASI_EINVAL -> FFmpegError.InvalidArgument(code, message)
    -WASI_ENOSPC -> FFmpegError.StorageFull(code, message)
    -platformErrno.ENOSYS -> FFmpegError.Unsupported(code, message)
    -platformErrno.ETIMEDOUT -> FFmpegError.TimedOut(code, message)
    -platformErrno.ECONNREFUSED -> FFmpegError.ConnectionRefused(code, message)
    -platformErrno.ECONNRESET -> FFmpegError.ConnectionReset(code, message)
    in -WASI_ERRNO_MAX..-1 -> FFmpegError.AvError(code, message)
    else -> FFmpegError.fromCode(code, message)
}

// Emscripten's errno numbers, from its musl bits/errno.h, which takes them from WASI.
private const val WASI_EACCES = 2
private const val WASI_EINVAL = 28
private const val WASI_EIO = 29
private const val WASI_ENOENT = 44
private const val WASI_ENOMEM = 48
private const val WASI_ENOSPC = 51
private const val WASI_EPERM = 63
/** WASI's errno numbers end below this; FFmpeg's own tags are far more negative. */
private const val WASI_ERRNO_MAX = 4095
