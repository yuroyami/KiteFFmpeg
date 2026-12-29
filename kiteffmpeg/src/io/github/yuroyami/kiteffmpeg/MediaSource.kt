package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlin.coroutines.cancellation.CancellationException

/**
 * An opened input: a local file or a URL. It owns the container cursor and per-stream resources,
 * and closing it releases them all.
 *
 * **Threads.** Confine a source to one coroutine context, because the underlying media objects are not
 * safe to call concurrently. Four members are safe from any thread at any time, also while another
 * thread is blocked in a read, a seek or a decode of this source:
 *
 * - [interrupt] stops the source for good.
 * - [cancelRead] stops the read or the seek in flight, and the source reads again after a seek when
 *   [recoversFromCancel] is true.
 * - [readState] and [recoversFromCancel] tell which of the two holds.
 *
 * None of them waits for the blocked call. After [close], [interrupt] and [cancelRead] do nothing.
 */
public expect class MediaSource : AutoCloseable {

    /**
     * Every stream the container has declared so far, in index order, including streams this build
     * cannot decode.
     *
     * The open lists what it found. A live source can declare more while it plays, as a transport
     * stream does when a channel's sound starts after its picture or a subtitle stream starts with
     * the next programme, and the read during which FFmpeg adds one replaces this list with a longer
     * one (#151). A list once returned never changes, a stream keeps its index, which is also its
     * place in the list, and no stream is ever taken out: FFmpeg keeps a stream the container stops
     * carrying, and that stream simply sends no more packets, as a quiet one does. Where the
     * container has [programs], such a stream leaves its programme, which is the only sign FFmpeg
     * gives.
     *
     * An entry holds what FFmpeg knew when it was read. FFmpeg adds a transport stream's stream from
     * its programme table, which names only the kind of codec, so an MP2 sound first reads as MP3 with
     * no sample rate and no channels, and FFmpeg's parser corrects that from the stream's first
     * packet. So an entry read before FFmpeg had any of its stream's packets is read again when the
     * first one comes through, and replaced when it changed: every entry of a stream added after the
     * open, and an entry from the open whose codec is unknown, whose sound has no sample rate or no
     * channel count, or whose picture has no size. The entry it replaced still names that stream to
     * [openPacketReader], [PacketReader.reselect], [openDecoder] and [openSubtitleDecoder].
     *
     * The packet reader's reads and the decode flows' reads keep this current, and the first packet a
     * reader hands out after it changed carries the new list as [Packet.newStreams].
     */
    public val streams: List<StreamInfo>
    /**
     * The container's duration in microseconds, or null when it declares none, as for a live stream.
     *
     * A growing HLS event playlist (`EXT-X-PLAYLIST-TYPE:EVENT`) has a duration, the sum of the segments
     * it lists, and it grows as the playlist does. The reads and the seeks keep this current, with the
     * length at FFmpeg's last load of the playlist. For a stream with several variants that is the
     * first variant's playlist, whichever one is read, and FFmpeg loads that one again only while it is
     * read. FFmpeg does not count the segments that arrive together with the `EXT-X-ENDLIST` tag.
     */
    public val durationMicros: Long?

    /**
     * Where [durationMicros] came from, or null when there is no duration (#134).
     *
     * [DurationOrigin.Bitrate] marks a length FFmpeg guessed from the bit rate of the first frames
     * because the input states none. For variable bit rate audio that guess can be minutes out in
     * either direction, so a caller should treat it as a hint: not cut a seek at it, and not report
     * it as the end of the media.
     */
    public val durationOrigin: DurationOrigin?
    /** FFmpeg's name for the container format, such as `mov,mp4,m4a,3gp,3g2,mj2` or `matroska,webm`. */
    public val formatName: String
    /**
     * The container-level tags, such as `title` and `artist`: what the open read, and from then on
     * the tags as of the last packet read. A live stream or a radio station can change them during
     * playback, as a station's ICY title through FFmpeg's own `http`, an ID3 tag between ADTS
     * frames or an FLV `onMetaData` does, and the read that brings such a change updates this,
     * whether it ran in [PacketReader.read] or in a batch decode flow. The first packet a reader
     * hands out after the change also carries it, as [Packet.newContainerTags], so a player can
     * show it when that packet plays rather than when it was read.
     */
    public val metadata: Map<String, String>

    /**
     * The container's chapter table. Empty when the container declares none.
     *
     * A Matroska file can hold several editions of its chapters, such as a theatrical and an
     * extended cut. This is the default edition's, as RFC 9559 defines it: the first one flagged
     * default, or the first one when none is. Of those it holds the top-level chapters a viewer is
     * meant to see, leaving out a hidden or disabled chapter, and, when the edition is ordered, a
     * chapter that plays another file. In an edition that is not ordered such a link is only
     * information and the chapter marks this file.
     */
    public val chapters: List<Chapter>

    /**
     * What a Matroska file says about its segment, its editions and their chapters, which a player
     * needs to play ordered chapters and linked segments. Null for a source that is not Matroska,
     * and for a Matroska file read through an FFmpeg that does not hand these facts out, so null
     * means unknown rather than "no editions". Read when the source opens. See [MatroskaSegment].
     */
    public val matroska: MatroskaSegment?

    /**
     * The container's programmes, each a set of [streams] that play together, such as the channels
     * of a transport stream multiplex. Empty when the container declares none, as MP4 and Matroska
     * do not. Every stream index in it names one of [streams]. See [Program].
     *
     * The open lists what it found, and a live transport stream can change them while it plays: a new
     * programme table adds a stream to a channel or takes one out, as when a channel moves its sound
     * to a new stream at a programme boundary, and a new service table renames a channel. The read
     * during which FFmpeg applies such a change replaces this list, as reads replace [streams], and
     * the first packet a reader hands out after it carries the new list as [Packet.newPrograms]
     * (#151).
     */
    public val programs: List<Program>

    /**
     * The groups of streams that belong together, such as the parts of an immersive IAMF sound track, or an empty list
     * for most files (#545). They are what the open found.
     */
    public val streamGroups: List<StreamGroup>

    /**
     * The pre-open option keys FFmpeg did NOT consume on this open. Always empty for the plain
     * [open]; a non-empty list after an options open is a caller mistake worth reading back and
     * logging.
     */
    public val unusedOpenOptions: List<String>

    /**
     * The CONTAINER's own bit rate estimate in bits per second, or null when it has none.
     *
     * Not the sum of the streams' rates and not a measurement: it is what the demuxer wrote down,
     * which for a variable-rate file is an estimate and for a live source is usually nothing. Read
     * it as a hint for a progress bar or a quality label, never as an exact figure.
     */
    public val bitrateBps: Long?

    /**
     * Where this container's timeline begins, in microseconds. It is 0 for most mp4 files, and
     * commonly around 1.4s for MPEG-TS.
     *
     * This is the offset between the two timelines KiteFFmpeg deals in. Timestamps it reports
     * ([StreamInfo], [FrameInfo.pts]) are absolute and include this value. Timestamps it accepts
     * ([seekMicros], [extractFrame]'s `atMicros`, [Transcoder.transcode] and [Remuxer.remux] trim
     * bounds) are relative to the start of the content, so `10_000_000` always means ten seconds
     * in. [positionMicros] moves the time of a frame or of a
     * chapter onto the timeline those parameters use.
     */
    public val startTimeMicros: Long

    /**
     * Whether this input can seek at all, read from the input rather than assumed.
     *
     * False for a pipe, a capture device and anything else whose bytes only move forward, and for a raw stream
     * that states no times, such as motion JPEG, H.264 or HEVC without a container. A player
     * must ask before it offers a seek bar, because on such an input every [seekMicros] and every
     * `PacketReader.seek` fails.
     *
     * An HLS stream answers by its playlist, whatever [MediaByteSource.seekable] of the playlist's
     * own bytes says, because a seek there opens another segment (#425).
     *
     * It is conservative in one direction: a demuxer that implements its own seek without a
     * seekable byte stream reports false here, because since FFmpeg 7 nothing in the public
     * headers proves otherwise. It never reports true for an input that cannot seek.
     */
    public val isSeekable: Boolean

    /**
     * The first video stream that is not cover art ([Disposition.attachedPicture]). A file whose
     * only video is its cover art returns that picture rather than null. Picked by
     * [TrackSelector.Default] from [streams] as they stand.
     */
    public val primaryVideo: StreamInfo?

    /**
     * The audio stream [TrackSelector.Default] picks beside [primaryVideo], from that picture's own
     * programme when the source has [programs], or null when there is no audio stream to pick.
     * Picked from [streams] and [programs] as they stand, so a sound that a live source starts after
     * its picture becomes this once a read has added it.
     */
    public val primaryAudio: StreamInfo?

    /**
     * What the batch decode flows, [extractFrame], a [FrameExtractor] and the reads of a
     * [PacketReader] do when FFmpeg reports damaged data. [CorruptData.Skip] by default.
     *
     * Set it before collecting, and before opening a [FrameExtractor], which keeps the choice it was
     * opened with. A change while a flow runs applies from its next packet at the earliest, and on the
     * web only to the next flow. A decoder of [openDecoder] takes its own choice as a parameter.
     */
    public var corruptData: CorruptData

    /**
     * How many damaged packets and frames this source met since it was opened, and how many damaged
     * stretches of the container a read passed over. A frame that the decoder repaired counts too.
     *
     * Zero for a healthy file. Non-zero means that frames are missing or were shown damaged. See
     * [CorruptData.Skip] for what one count stands for.
     * Meaningless under [CorruptData.Fail], which throws instead of skipping.
     */
    public var corruptDataSkipped: Long
        internal set

    /**
     * Where the container's declaration and the decoder's output disagree, one entry per field.
     *
     * Empty for an honest file, which is nearly all of them. A non-empty list means the numbers a
     * caller allocated against before decoding started were wrong, and the decoded ones are the
     * ones to trust. See [StreamDivergence].
     *
     * Filled from the FIRST decoded frame of each stream, so it is empty until decoding has
     * started and it answers "did the container lie", not "did the decoder change its mind part
     * way through". Never reset while the source is open, like [corruptDataSkipped].
     */
    public val streamDivergences: List<StreamDivergence>

    /** Compares the first frame of [stream] with what the container declared, for [streamDivergences]. */
    internal fun noteDecoded(stream: StreamInfo, info: () -> FrameInfo)

    /**
     * Decode this stream and emit each decoded frame, owned by the collector.
     *
     * Only one decode flow may collect at a time, because the demuxer is a single cursor.
     * Starting a second concurrent collection throws [IllegalStateException]; use
     * [decodeStreams] to read several streams together. The decoder is freed when collection
     * completes or is cancelled.
     *
     * A stream can state no times, as raw H.264 does. Its frames then get times counted from the
     * start of the content, at the stream's frame rate or at 25 a second when it declares none. After
     * a seek or an earlier read nobody knows where such a stream goes on, so its frames have no time
     * until one states it.
     *
     * @param threadCount how many threads the decoder may use. 0 lets FFmpeg choose, which is usually
     *        the core count. A decoder on several threads holds about one more picture for each of
     *        them, so 1 or 2 suits work that needs little memory or should leave the cores to others.
     * @see Frame for the ownership rule every collected frame is subject to
     */
    public fun decodedFrames(stream: StreamInfo, threadCount: Int = 0): Flow<Frame>

    @Deprecated("Kept for callers compiled before threadCount existed.", level = DeprecationLevel.HIDDEN)
    public fun decodedFrames(stream: StreamInfo): Flow<Frame>

    /** The frames of [stream] as the other [decodedFrames] gives them, decoded as [decode] says, for example in hardware. */
    public fun decodedFrames(stream: StreamInfo, decode: DecodeOptions): Flow<Frame>

    /**
     * Decode several streams in one demuxer pass, emitting frames interleaved in container order
     * and tagged by [FrameInfo.streamIndex]. This is the only correct way to transcode video and
     * audio together: two concurrent [decodedFrames] flows would race the underlying demuxer, so
     * that is rejected with [IllegalStateException].
     *
     * Its reads keep [metadata], [streams] and [programs] current as [PacketReader.read] does, for
     * this flow and for [decodedFrames] alike. A stream's new tags have no packet to ride here and
     * are dropped, so read packets through [openPacketReader] to receive [Packet.newStreamTags]. A
     * stream FFmpeg adds while the flow runs joins [streams] and is not decoded by it.
     *
     * @param threadCount how many threads each decoder may use, as in [decodedFrames]
     * @see Frame for the ownership rule every collected frame is subject to
     */
    public fun decodeStreams(streams: List<StreamInfo>, threadCount: Int = 0): Flow<Frame>

    @Deprecated("Kept for callers compiled before threadCount existed.", level = DeprecationLevel.HIDDEN)
    public fun decodeStreams(streams: List<StreamInfo>): Flow<Frame>

    /** The frames of [streams] as the other [decodeStreams] gives them, decoded as [decode] says, for example in hardware. */
    public fun decodeStreams(streams: List<StreamInfo>, decode: DecodeOptions): Flow<Frame>

    /**
     * Seek the demuxer to [micros], measured from the start of the content. Lands on the keyframe
     * at or before that point, so the next decode flow resumes from there. Not allowed while a
     * decode flow is collecting, since the demuxer cursor is shared.
     *
     * The keyframe is the last one that shows at or before [micros] in the first video stream that
     * is not a cover picture, or the first keyframe when [micros] comes before it. FFmpeg finds a
     * keyframe by when it decodes, which with B-frames is earlier than when it shows, and MPEG-TS
     * finds one by searching byte positions, so the seek reads on to the keyframe it landed on and
     * aims earlier when that one shows too late. In HLS, FFmpeg finds the segment and no keyframe, so
     * the seek reads that segment up to [micros]. What it read is handed to the reads after it, so a
     * seek FFmpeg landed right costs no more than before. Keyframes more than 32 MB of input apart
     * are not checked, and the seek then stays where FFmpeg put it. The other streams start where
     * the container puts them beside that keyframe, which can be a little before it. In an MPEG-TS
     * whose sound goes on long behind its last picture, a time there can lead to the sound alone.
     *
     * A keyframe is as close as a seek gets. Decode forward and check [FrameInfo.pts] to reach an
     * exact point; [extractFrame] and [Transcoder.transcode]'s trim already do this for you.
     *
     * The blocking work runs on [dispatcher], and a cancel reaches it, as in [extractFrame].
     *
     * @param micros where to seek to, relative to the start of the content (see [startTimeMicros])
     * @param dispatcher where the blocking work runs. Null runs it on `Dispatchers.IO`, and on the web on
     *   the dispatcher of the caller
     * @throws FFmpegException when the seek fails, with [FFmpegError.SeekRefused] when the input
     *   cannot seek by time, as raw H.264 cannot, or not there
     */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun seekMicros(micros: Long, dispatcher: CoroutineDispatcher? = null)

    @Deprecated("Kept for callers compiled before dispatcher existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun seekMicros(micros: Long)

    /**
     * Decode and return one frame for the time [atMicros], as [pick] says. It seeks to the keyframe
     * before that time and decodes forward from there.
     *
     * A thumbnail wants [FramePick.Shown], the picture that is on the screen at that time, or
     * [FramePick.Keyframe], a picture near that time for little work. The default, [FramePick.AtOrAfter],
     * answers the first frame that starts at or after the time. That is a later picture when the time falls inside
     * a long frame, and none after the start of the last one. Pair with [Frame.encodeImage] for
     * jpg/png bytes, and open a [FrameExtractor] for many frames.
     *
     * The blocking work runs on [dispatcher], so this is safe to call from the main thread. A cancel stops
     * the decode, and it interrupts a read that waits for the network when the source can read again after
     * [cancelRead]. With another source it takes effect when the read returns. A cancelled call hands no
     * frame out and leaves none open. Seek before the next read of the source after a cancel.
     *
     * @param atMicros where to read, relative to the start of the content (see [startTimeMicros])
     * @param stream which stream to read; default = primary video
     * @param pick which picture answers the time
     * @param decode how to decode, for example in hardware
     * @param dispatcher where the blocking work runs. Null runs it on `Dispatchers.IO`. The web has no
     *   threads, so there null stays on the dispatcher of the caller
     * @return an owned frame: hold it as long as you like, then close it
     * @throws FFmpegException when the seek or decode fails. A stream that cannot seek by time, such
     *   as raw H.264, goes back to its first byte and decodes forward to [atMicros], dating a frame
     *   that carries no time by its place and the stream's frame rate; one that cannot go back
     *   either, such as a pipe, fails with [FFmpegError.Unsupported] (#253). After a seek by
     *   time, the first frame that carries no time is the answer. Every backend follows this rule.
     *   Media with no video stream fails with [FFmpegError.StreamNotFound], and with
     *   [FramePick.AtOrAfter] a time after the last picture fails with [FFmpegError.EndOfFile].
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun extractFrame(
        atMicros: Long,
        stream: StreamInfo? = null,
        pick: FramePick = FramePick.AtOrAfter,
        decode: DecodeOptions = DecodeOptions(),
        dispatcher: CoroutineDispatcher? = null,
    ): Frame

    @Deprecated("Kept for callers compiled before pick, decode and dispatcher existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun extractFrame(atMicros: Long, stream: StreamInfo? = null): Frame

    /**
     * Lets the times of this source go on where the clock of its input starts again part way, as in two joined MPEG-TS files or
     * at a programme change of a recording. The packets and frames of every later read behind that place then show after the ones
     * in front of it, as [Transcoder] and [Remuxer] write them. Without this call they have the times that the file states.
     * A decode flow also gives a picture whose own time is damaged one that fits the pictures around it, as [Transcoder] does.
     *
     * [streams] move together: the packets of all of them say how far. While one of them rests, another one that goes on shows that
     * the clock did not start again. When no picture and no sound of them comes for more than ten seconds, the times go on without
     * that pause. So when several sources read one stream each of the same input, name the same streams on each of them, and their
     * times still fit. A read gives only the streams that it was asked for. An empty list turns this off.
     *
     * Call it before a decode flow collects and before [openPacketReader]. Every read, and every seek, starts with the times of
     * the file again. A seek takes a time of the file too. It does nothing in a container whose clock cannot start again, such as MP4.
     *
     * @throws IllegalArgumentException when a stream is not of this source, or is named twice
     * @throws IllegalStateException when this source is closed, or a read of it is going on
     */
    @KiteFFmpegLowLevelApi
    @Throws(IllegalArgumentException::class, IllegalStateException::class)
    public fun mendClock(streams: List<StreamInfo>)

    /**
     * Opens the low-level demux cursor for exactly [streams]. The returned reader owns the source's
     * cursor until it is closed; no batch decode or source-level seek may run concurrently.
     */
    @KiteFFmpegLowLevelApi
    @Throws(IllegalArgumentException::class, IllegalStateException::class)
    public fun openPacketReader(streams: List<StreamInfo>): PacketReader

    /**
     * Opens one independently driven decoder for [stream].
     *
     * A null [decoder] lets FFmpeg choose its default implementation for the stream's codec. A
     * non-null value selects that exact decoder and refuses it unless it can decode this stream's
     * codec. This is the selection seam used for FFmpeg-owned hardware decoders such as
     * [DecoderId.H264MediaCodec]; it does not call a platform decoder API directly.
     *
     * [hardware] requests an HWACCEL behind the chosen decoder ([HardwareAccel]); it is attached
     * between context creation and open and fails typed when the running FFmpeg cannot honour it.
     *
     * [hardwareDevice] names the device that [hardware] opens, on a computer with several: a render
     * node such as `/dev/dri/renderD129` for [HardwareAccel.Vaapi], or a number such as `1` for
     * [HardwareAccel.Cuda] and [HardwareAccel.D3d11va]. Null takes the default of the device type,
     * which [HardwareAccel] describes. A name that opens no device fails with
     * [FFmpegError.Unsupported], and a name without [hardware] with [FFmpegError.InvalidArgument].
     *
     * @param threadCount how many threads the decoder may use. 0 lets libavcodec choose, which is
     *        usually the core count. A count the platform cannot run is clamped, as FFmpeg clamps
     *        it: the default web artifact has no threads, so every count above 1 decodes on one
     *        there.
     */
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun openDecoder(
        stream: StreamInfo,
        threadCount: Int = 0,
        lowDelay: Boolean = false,
        decoder: DecoderId? = null,
        options: io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions? = null,
        hardware: HardwareAccel? = null,
        corruptData: CorruptData = CorruptData.Skip,
        hardwareDevice: String? = null,
    ): StreamDecoder

    /**
     * Opens a decoder for the subtitle [stream]: Blu-ray (PGS), DVB and DVD images, and the text
     * formats this build of FFmpeg decodes.
     *
     * With [realTime] the decoder answers in real time (#181). Only CEA-608 closed captions stored as
     * a stream of their own, such as a MOV `c608` track, have such a mode, which [ClosedCaptionDecoder]
     * describes: each answer is the screen as it now stands, from the packet that changed it, with no
     * end, and an empty answer clears it. Buffered, the default, gives a caption only once it leaves
     * the screen, too late for a player reading a little ahead. For every other format [realTime]
     * changes nothing.
     *
     * [characterSet] names the character set of a text format that is not UTF-8, such as
     * `windows-1251`, `GBK` or `SHIFT_JIS` (#485). Many older `.srt` and `.ass` files need it, and
     * without it a cue with a letter outside ASCII fails with [FFmpegError.InvalidData]. Null means
     * UTF-8. The Linux and Windows builds know every name that the `iconv` of the system knows. The
     * builds for Apple platforms, for Android and for the web have no `iconv` and know `ISO-8859-1` only.
     * That one turns each byte into the character with the same number, so on these builds a caller can
     * take the bytes back out of the text and convert them itself. For an image format [characterSet]
     * changes nothing.
     *
     * @throws IllegalArgumentException when [stream] is not a subtitle stream of this source
     * @throws FFmpegException with [FFmpegError.DecoderNotFound] when this build has no decoder for it,
     *   with [FFmpegError.InvalidArgument] when `iconv` does not know [characterSet], and with
     *   [FFmpegError.Unsupported] when this build has no `iconv` to ask
     */
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun openSubtitleDecoder(
        stream: StreamInfo,
        realTime: Boolean = false,
        characterSet: String? = null,
    ): SubtitleDecoder

    @Deprecated("Kept for callers compiled before realTime existed.", level = DeprecationLevel.HIDDEN)
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun openSubtitleDecoder(stream: StreamInfo): SubtitleDecoder

    @Deprecated("Kept for callers compiled before characterSet existed.", level = DeprecationLevel.HIDDEN)
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun openSubtitleDecoder(stream: StreamInfo, realTime: Boolean): SubtitleDecoder

    /**
     * Tells the server of a live source that the caller has stopped reading, and says whether the
     * source has any notion of that: true when it has and is now paused, false when it has none,
     * in which case nothing was sent and the source reads on as before.
     *
     * FFmpeg's `av_read_pause` does the work on every backend. An RTSP stream sends its server
     * PAUSE, which stops the packets, and an rtmp:// input sends RTMP's pause command. Every other
     * input has no such notion and answers false, a file and a [MediaByteSource] included.
     *
     * A server ends a session it has not heard from within its timeout, usually 60 seconds, and a
     * paused session is no exception, while FFmpeg tells an RTSP server the session is still
     * wanted only from inside a read. So while paused, call this again every second or so: on a
     * paused RTSP stream each call sends the server FFmpeg's keepalive, GET_PARAMETER or OPTIONS,
     * once half the session timeout has passed since the last request, and sends nothing before
     * then. An rtmp:// input sends its pause command again on each call. [resume] lifts the pause.
     *
     * A read while paused waits for packets the server is no longer sending, so stop reading
     * first. A seek while paused returns at once: it only notes the place, and the server starts
     * from there after [resume]. The server then picks the keyframe. Like a read or a seek, this must not run concurrently with another call on the
     * source or on its [PacketReader].
     *
     * @return true when the source is paused, false when it has no notion of pausing
     * @throws FFmpegException when the server or the connection refuses, for example after the
     *   server has ended the session
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun pause(): Boolean

    /**
     * Lifts a [pause]: an RTSP stream asks its server to play on, which for a live stream is the
     * live edge, and an rtmp:// input sends RTMP's unpause. FFmpeg's `av_read_play` does the work
     * on every backend.
     *
     * It reaches FFmpeg only while a pause is in effect, because `av_read_play` on an RTSP stream
     * that is playing asks the server to play again from the last seek target, which for an
     * on-demand stream that was never sought is its beginning. So it answers false, and sends
     * nothing, when there is no pause to lift, which includes every source whose [pause] answered
     * false. The same concurrency rule as [pause] applies.
     *
     * @return true when a pause was in effect and is now lifted, false when there was none
     * @throws FFmpegException when the server or the connection refuses, for example after the
     *   server has ended the session; the source then stays paused
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun resume(): Boolean

    /**
     * Requests that every current and future blocking call on this source return with a typed
     * [FFmpegError.Interrupted] failure.
     *
     * FFmpeg polls an interrupt seam at the top of its blocking loops, so a read or seek already
     * in flight returns promptly and later calls fail fast. One-way by design: an interrupted
     * source is being abandoned, and there is no way to clear the flag, because a cancelled read
     * resuming into freed state is the bug this exists to prevent. [close] stays both legal and
     * required.
     *
     * Safe from any thread at any time, as the class says. A [close] waits for an interrupt in
     * progress.
     *
     * A source opened over a [MediaByteSource] also calls [MediaByteSource.cancelRead] on the
     * calling thread, and [MediaByteOpener.cancelOpen] while its opener runs, so that a wait in the
     * caller's own code ends too (#380).
     *
     * On wasmJs the runtime is single threaded, so nothing can be blocked while this runs; the
     * flag is still set and later calls still fail fast.
     */
    public fun interrupt()

    /**
     * Whether reads can go on: [ReadState.Ready], [ReadState.NeedsSeek] after a [cancelRead] of a
     * source that [recoversFromCancel], or [ReadState.Stopped] after [interrupt] or a [cancelRead]
     * of a source that does not. Safe from any thread.
     */
    public val readState: ReadState

    /**
     * True when [cancelRead] leaves this source able to read again after a seek. It is fixed at
     * open: true only for a seekable input whose demuxer KiteFFmpeg has tested for it, and false
     * for every other input, a pipe among them. A live HLS playlist, whose length is unknown, is
     * tested too (#299). Any other live input is false.
     */
    public val recoversFromCancel: Boolean

    /**
     * Cuts the read or seek in flight short, so that a player can seek during a slow network read
     * without opening the input again (#284). Safe from any thread, never waits, and a second call
     * changes nothing.
     *
     * When [recoversFromCancel] is true, the source moves to [ReadState.NeedsSeek]. The read or seek
     * in flight fails with [FFmpegError.ReadCancelled]. When nothing is in flight, the next read
     * fails instead, because a caller cannot know for sure whether another thread is inside a read.
     * Every read then fails with [FFmpegError.ReadCancelled] until a seek succeeds, and a failed seek
     * keeps the state. Packets and frames read before the cancel stay valid. A read that finished
     * after the cancel is thrown away, even when it worked.
     *
     * When [recoversFromCancel] is false, this acts as [interrupt]: the source moves to
     * [ReadState.Stopped], which is final.
     *
     * A source opened over a [MediaByteSource] also calls [MediaByteSource.cancelRead] on the
     * calling thread, so that a read which waits for the network can return, and
     * [MediaByteOpener.cancelOpen] while its opener runs (#381). On wasmJs the runtime has one thread, so nothing waits while this runs: the call only marks the next read.
     */
    public fun cancelRead()

    /** The cut of [cancelRead] whatever the demuxer, for the test that decides which demuxers recover (#284). */
    internal fun cutRead()

    /** How many entries the demuxer has in its index of the stream with this [streamIndex] (#551). */
    internal fun indexCount(streamIndex: Int): Int

    /** What the `pssh` boxes read by now say on the stream with this [streamIndex], as FFmpeg packs it, or null (#538). */
    internal fun protectionInfo(streamIndex: Int): ByteArray?

    /** The first keyframe entry of that index at or after [from], or -1. [into] gets its time in ticks and its byte position. */
    internal fun nextKeyframe(streamIndex: Int, from: Int, into: LongArray): Int

    /** Up to [size] bytes of the input at [position], fewer at its end. The demuxer stays where it was. */
    internal fun readAt(position: Long, size: Int): ByteArray

    /** Runs [release] once, after [close] has freed the container context. */
    internal fun releaseAtClose(release: () -> Unit)

    /**
     * Closes an open [PacketReader], then frees the container and closes the connection, the file or
     * the [MediaByteSource] behind it (#448). A reader that this closed throws [IllegalStateException]
     * at its next call. Decoders, packets and frames live on, and each needs its own close. A second
     * call does nothing.
     *
     * Reading and closing must be serialized by the caller, as for [PacketReader.close]: end a read
     * that is running, for example with [interrupt], before this call.
     *
     * @throws IllegalStateException while a decode flow is collecting, because its thread can be inside
     *   FFmpeg. Nothing is freed then: cancel or finish the collection and close again.
     */
    override fun close()

    /** Opens sources. */
    public companion object {
        /**
         * Open a local file or URL.
         *
         * This is a blocking call. Network URLs perform I/O inside the native open, so call it
         * from a background dispatcher (`Dispatchers.IO` or your media dispatcher). Never call it
         * on the UI thread.
         *
         * Two kinds of file name need care, because FFmpeg reads [path] as an address when it can:
         *
         * - Hand over a path and not a `file:` address. FFmpeg does not decode `%20`, so the address
         *   `file:///videos/My%20Video.mp4` names a file that does not exist. `File.path` and
         *   `NSURL.path` give the path.
         * - Put `./` before a relative name that holds a colon, such as `./cam-10:30:00.mp4`. Without it,
         *   FFmpeg takes `cam-10` for a protocol and the open fails with [FFmpegError.ProtocolNotFound].
         */
        @Throws(FFmpegException::class)
        public fun open(path: String): MediaSource

        /**
         * Open with pre-open options: pairs applied between allocation and open, the only moment
         * probesize, fflags and format forcing can act. Keys FFmpeg does not consume are reported
         * through [unusedOpenOptions], never silently dropped.
         *
         * [interrupt] lets another thread stop this open while it runs, and then stays with the
         * returned source; see [OpenInterrupt]. The open fails with [FFmpegError.Interrupted].
         */
        @Throws(FFmpegException::class)
        public fun open(
            path: String,
            options: Map<String, String>,
            interrupt: OpenInterrupt? = null,
        ): MediaSource

        /**
         * Open over caller-supplied bytes: FFmpeg demuxes whatever [io] reads, with no path
         * involved. The open owns [io] from the call on. It closes [io] once when it fails, for any
         * reason, and the returned source closes [io] when it closes. Do not close [io] yourself,
         * also not after a failed open. Pre-open
         * [options] and [interrupt] behave exactly like the path overload's. Blocking, like every
         * open here: call it off the UI thread, and expect [io]'s own read latency to shape the
         * open time.
         *
         * Three optional parameters say where the bytes come from:
         *
         * - [url] is the address that [io] reads. The bytes still come from [io]. FFmpeg uses the
         *   address to recognise the format, as it uses a file name, and to resolve the relative
         *   addresses inside the media, unless [io] names its [MediaByteSource.location], which
         *   they then resolve against, as after a redirect.
         * - [mimeType] is the type the bytes arrived with, such as a server's `Content-Type`. The
         *   probe uses it. An HLS playlist whose [url] does not end in `.m3u8` or `.m3u` opens only
         *   with an HLS type, such as `application/vnd.apple.mpegurl`.
         * - [nestedOpener] opens the other addresses that the media names, such as the segments and
         *   keys of an HLS playlist, or the `.sub` file beside a VobSub index. Without it, such an
         *   address does not open, unless the option `protocol_whitelist` names its protocol. The same
         *   holds with it for an address that FFmpeg does not ask it for, such as one of an SDP text or
         *   an `ffconcat` script. An inline `data:` address always opens.
         *
         * An HLS stream over https needs [url] and [nestedOpener], and [mimeType] too when [url]
         * does not end in `.m3u8`:
         *
         * ```kotlin
         * val source = MediaSource.open(
         *     io = playlistBytes,
         *     url = "https://cdn.example/live/index",
         *     mimeType = "application/vnd.apple.mpegurl",
         *     nestedOpener = { address -> if (address.startsWith("https://cdn.example/")) fetch(address) else null },
         * )
         * ```
         *
         * On the web, [io] is read as FFmpeg asks for its bytes wherever a read may block, which is
         * a Worker, so it can answer with a synchronous range request, and it is closed when the
         * returned source closes. On a page's main thread, where nothing may block, it is read whole
         * into the codec module's memory during the open, up to 512 MB, and closed then. The sources
         * that [nestedOpener] returns follow the same rule. The opener has to answer at once as well,
         * which on a page means bytes it already holds, and in a Worker can mean a synchronous request.
         */
        @Throws(FFmpegException::class)
        public fun open(
            io: MediaByteSource,
            options: Map<String, String> = emptyMap(),
            interrupt: OpenInterrupt? = null,
            url: String? = null,
            mimeType: String? = null,
            nestedOpener: MediaByteOpener? = null,
        ): MediaSource

        /**
         * The byte-source open before `url`, `mimeType` and `nestedOpener`, kept so that compiled
         * callers still link. The defaults stay too, because a call that used them links to them.
         */
        @Deprecated("Use the overload with url, mimeType and nestedOpener.", level = DeprecationLevel.HIDDEN)
        @Throws(FFmpegException::class)
        public fun open(
            io: MediaByteSource,
            options: Map<String, String> = emptyMap(),
            interrupt: OpenInterrupt? = null,
        ): MediaSource
    }
}
