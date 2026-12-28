package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.Flow
import kotlin.coroutines.cancellation.CancellationException

/**
 * An open output file (muxer). Add every encoder first, video and audio, because the muxer's
 * header freezes the stream list. Then push frames through the encoders. Close the sink to
 * write the trailer and flush buffers.
 */
public expect class MediaSink : AutoCloseable {

    /**
     * Add a video encoder. Must be called before any frame is written.
     *
     * Frames whose pixel format differs from [VideoEncoderSpec.pixelFormat] are converted on the
     * way in. This handles a decoder that produces 10-bit frames, or a filter chain that does
     * not end in `format=`, rather than rejecting it. Frame dimensions are not touched: a size
     * mismatch is a configuration error and throws, since silently rescaling would hide it.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun addVideoEncoder(spec: VideoEncoderSpec): VideoEncoder

    /** Add an audio encoder. Must be called before any frame is written. */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun addAudioEncoder(spec: AudioEncoderSpec): AudioEncoder

    /**
     * Adds an audio encoder for frames such as the one that [like] describes. What [spec] leaves open comes from there, as near as
     * the encoder takes it: the rate, the channels with their speakers, and the sample format. Use it for what a [FilterGraph]
     * hands out. A 5.1 film with its rear speakers at the side then goes into Opus, which knows them at the back only.
     *
     * @throws IllegalArgumentException when [like] describes a picture
     */
    @Throws(FFmpegException::class, IllegalStateException::class, IllegalArgumentException::class)
    public fun addAudioEncoder(spec: AudioEncoderSpec, like: FrameInfo): AudioEncoder

    /**
     * Add an output stream that copies [stream]'s packets verbatim from [source]: no decode,
     * no re-encode, only timestamp rescaling into the output's time-base (`ffmpeg -c copy`).
     * A format pair that needs a bitstream filter, such as H.264 in MP4 to MPEG-TS, gets it
     * automatically when the packets are written.
     *
     * Must be called before any frame/packet is written. Packets are pulled by [Remuxer] or
     * [Transcoder], or come from [CopyStream.write]; this only declares the mapping.
     *
     * Streams of several sources can go into one output. Each source then counts from its own start,
     * [MediaSource.startTimeMicros], as each `-i` of `ffmpeg` does, so the picture of an MPEG-TS and
     * the sound of an MP4 start together (#356).
     *
     * @param atMicros where the start of [source] lies in the output, in microseconds, counted from the
     *        start of the other sources: 2,000,000 lets it start two seconds later. Give the same value
     *        for each stream of one source, or its picture and its sound come apart. The output still
     *        begins at the first thing that any stream shows, so with one source the value moves only subtitles
     *        that are alone in the output, which count from the start of the source.
     * @param containerId the number of the track in the output, as [VideoEncoderSpec.containerId]. The number
     *        that it had in [source] is [StreamInfo.containerId], and only a caller that passes it keeps it.
     * @param bitstreamFilters what to change in the compressed packets, one filter behind the other, such as a wrong
     *        colour tag: see [BitstreamFilter].
     *
     * @throws FFmpegException with [FFmpegError.InvalidArgument] when one of [bitstreamFilters] does not take the
     *         stream, and when this sink writes the file
     *         [source] was opened from, through any link or spelling of its path, because writing
     *         the header would truncate the media being copied. Nothing is added and the file is
     *         not touched, so the sink stays usable.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun addCopyStream(
        source: MediaSource,
        stream: StreamInfo,
        atMicros: Long = 0L,
        containerId: Int? = null,
        bitstreamFilters: List<BitstreamFilter> = emptyList(),
    ): CopyStream

    @Deprecated("Kept for callers compiled before bitstreamFilters existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun addCopyStream(source: MediaSource, stream: StreamInfo, atMicros: Long = 0L, containerId: Int? = null): CopyStream

    @Deprecated("Kept for callers compiled before atMicros and containerId existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun addCopyStream(source: MediaSource, stream: StreamInfo): CopyStream

    /**
     * Adds an output stream for compressed packets that the app holds itself, made with [Packet.of]:
     * the pictures of a platform encoder, or the sound of a call. [CopyStream.write] takes them as they are.
     *
     * Call this before any frame or packet is written. The times of the packets count on the clock that
     * encoded frames count on, so all the streams of an output start together when their times do. The
     * output starts at the first picture or sound. Subtitles that are alone in it keep the times they have. A
     * packet's times must fit [timeBase], and a packet with another time base is refused.
     *
     * The description says no more than the parameters do. What else [video] can hold, such as HDR metadata, a
     * crop or a rotation, is not written.
     *
     * @param codecExtradata the headers of the codec, as [StreamInfo.codecExtradata] gives them. A container
     *        such as MP4 or Matroska needs them for most codecs, for example H.264, AAC and Opus.
     * @param video what is known of the pictures. A video codec needs it, with the coded size.
     * @param audio what is known of the sound. An audio codec needs it, with the sample rate and the
     *        channel count.
     * @param streamIndex the [Packet.streamIndex] of the packets, for an app that holds several streams.
     * @param language the language of the track, as [VideoEncoderSpec.language]. Null and empty write none.
     * @param title the name of the track, such as "Commentary". Null and empty write none.
     * @param disposition what the track is for, as [VideoEncoderSpec.disposition]. Null sets no flag.
     * @throws FFmpegException with [FFmpegError.InvalidArgument] when the description does not fit [codec].
     *         A stream that FFmpeg refused cannot be taken out again, so this sink is then finished.
     */
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun addPacketStream(
        codec: CodecId,
        codecExtradata: ByteArray? = null,
        video: VideoStreamInfo? = null,
        audio: AudioStreamInfo? = null,
        timeBase: Rational,
        streamIndex: Int = 0,
        language: String? = null,
        title: String? = null,
        disposition: Disposition? = null,
    ): CopyStream

    @Deprecated("Kept for callers compiled before language, title and disposition existed.", level = DeprecationLevel.HIDDEN)
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun addPacketStream(
        codec: CodecId,
        codecExtradata: ByteArray? = null,
        video: VideoStreamInfo? = null,
        audio: AudioStreamInfo? = null,
        timeBase: Rational,
        streamIndex: Int = 0,
    ): CopyStream

    /**
     * Container-level metadata tags (`title`, `artist`, `comment`, …). Call this before any
     * frame or packet is written, because the tags are stored in the header.
     *
     * A tag may hold any text. FFmpeg gets each key and value up to its first NUL character, with
     * half of a surrogate pair, as from a text cut inside an emoji, replaced by U+FFFD. A tag
     * whose key is then empty is left out.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun setMetadata(metadata: Map<String, String>)

    /**
     * Chapters for the output, each with its title and its other tags. Before the first frame or packet every
     * output takes this call. The bounds are on the output's own timeline, whose zero is the
     * earliest source time the output shows: the earliest presentation time of the copied audio
     * and video, counting the samples a stream skips at its start, or the first encoded frame when
     * that is earlier. A caller copying chapters from a [MediaSource] subtracts that time. For a
     * copy cut between keyframes it is the keyframe before the cut, not the cut itself. A chapter
     * [Chapter.id] only has to be unique within the list. The tags follow the text rule of [setMetadata].
     *
     * A format without a place for chapters, such as WAV or MPEG-TS, leaves them out. FLAC and Ogg hold
     * the first thousand, as tags of the names `CHAPTER000` to `CHAPTER999`, in place of those in the metadata.
     *
     * A recording can name its chapters later, until this sink closes, where the file has them at its end: in Matroska
     * and WebM on an output that can seek, and in MP4, MOV, 3GP and AIFF. The chapters of several calls add up. Every
     * other output is refused then, and the sink stays usable: an MP4 of fragments, a Matroska with its index in front, MP3, FLAC, Ogg, a format without
     * chapters, and a file whose chapters were set before the first frame. Players that read a Matroska file or a
     * faststart MP4 from the network find such chapters too.
     *
     * @throws FFmpegException after the first frame or packet, with [FFmpegError.Unsupported] when the output takes no
     *         more chapters, and with [FFmpegError.InvalidArgument] when one starts before zero or ends before it starts.
     *         None of [chapters] is added then.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun setChapters(chapters: List<Chapter>)

    /**
     * Puts [image], the bytes of a JPEG or a PNG file, into the output as its cover: the picture that a
     * player shows for a song or a film. It is written as it is. Call this before any frame or packet is
     * written, and once at most.
     *
     * MP4, M4A, MP3 and FLAC get an attached picture, Matroska an attachment with the name `cover`, and
     * Ogg and Opus the picture tag. Every one of them comes back as a video stream whose
     * [Disposition.attachedPicture] is true.
     *
     * @throws FFmpegException with [FFmpegError.InvalidArgument] when [image] is neither a JPEG nor a
     *         PNG, and with [FFmpegError.Unsupported] when the output cannot hold a cover: MOV,
     *         WebM, WAV or MPEG-TS, or an MP4 whose `movflags` write the index before the media.
     *         Nothing is added then, and the sink stays usable.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun addCoverPicture(image: ByteArray)

    /**
     * Attaches a file to a Matroska output, such as a font that its styled subtitles use. Call this
     * before any frame or packet is written.
     *
     * @param name the file name, such as `Inter.ttf`.
     * @param mimeType the type of [bytes], such as `font/ttf`.
     * @param bytes the file.
     * @throws FFmpegException with [FFmpegError.Unsupported] when the output is not Matroska, the one
     *         container that holds files. Nothing is added then, and the sink stays usable.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun addAttachment(name: String, mimeType: String, bytes: ByteArray)

    /**
     * Flushes every encoder, writes the trailer, and frees the muxer.
     *
     * The flush matters: encoders buffer (x264's lookahead holds tens of frames), so closing
     * without draining them would silently truncate the end of the output. The flush is
     * best-effort (if an encoder fails here, a trailer is still written for the data already
     * muxed). It writes the samples that the converter of [AudioEncoder.encode] still holds too. It
     * does nothing for an encoder that is finished or closed already.
     *
     * A close waits for an encode or a copy-stream write that already started on another thread,
     * and a second close waits for the first to finish. Once a close starts, a new encode or copy
     * write fails with [IllegalStateException]. A close from inside this sink's own
     * [MediaByteSink] call fails with [IllegalStateException] too, which fails that write.
     *
     * An RTSP server that stops answering holds a close for 10 seconds. The close then gives it up, ends a write that waits for it
     * on another thread, and fails with [FFmpegError.Interrupted]. Another receiver, such as one at `tcp://` or `http://`, can hold
     * a close for as long as it takes nothing. A [discard] from another thread ends such a close after one second.
     *
     * @throws FFmpegException when the trailer fails. The file on disk is then broken, for
     *         example an mp4 whose moov atom was never written.
     */
    override fun close()

    /**
     * Frees this sink without finishing the output, for an export that failed or was cancelled. It
     * drains no encoder and writes no trailer, so it does not take the time that [close] can.
     *
     * An output that holds nothing yet stays as it was: a path keeps the file that was there, or
     * stays empty. The header is written with the first packet, so this holds until then. An output
     * that did begin is left unfinished, and most players refuse such a file, so delete it. A
     * [MediaByteSink] is closed without a flush.
     *
     * Like [close] it waits for an encode or a copy-stream write that already started on another
     * thread, frees the encoders and refuses a call from inside this sink's own [MediaByteSink]
     * call. Whichever of the two comes first decides how the output ends, and the other does
     * nothing.
     *
     * @throws FFmpegException when the output file does not close. An exception of
     *         [MediaByteSink.close] passes through.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun discard()

    /** Opens sinks. */
    public companion object {
        /**
         * Open a sink writing to [path]. Hand over a path and not a `file:` address, and put `./` before a
         * relative name that holds a colon, as for [MediaSource.open]. A `file:` address with `%20` makes a
         * file with `%20` in its name.
         *
         * An MPEG-TS leaves 0.7 s between its clock and its decode times, so a receiver has each picture in
         * time. The option `max_delay` sets another delay, in microseconds.
         *
         * A path that ends in `.m3u8` or `.mpd` gives a finished HLS or DASH stream of one quality, whose segments lie beside
         * it and start with its name. [openStream] writes a live stream and several qualities.
         *
         * An `rtsp://` address publishes to that RTSP server (#543), and `rtsp://user:password@host/path` signs in. The
         * header connects, so the server's refusal is a failure of the first write. The media goes over the same TCP
         * connection, or over UDP with the option `rtsp_transport` set to `udp`. A write after the server ended the
         * connection fails with [FFmpegError.ConnectionReset], and [close] and [discard] end the session on the server.
         * A write waits as long as the server does. [close] gives the server up when it takes nothing for 10 seconds, and
         * [discard] after one, and a write that waits on another thread then fails with [FFmpegError.Interrupted].
         *
         * @param format container short name (`mp4`, `matroska`, `mpegts`, …). Null infers the
         *               format from the [path] extension, and is `rtsp` for an `rtsp://` address.
         * @param options muxer private options applied before the header is written, such as
         *                `"movflags" to "+faststart"` (mp4 web-ready) or `"movie_timescale"`
         */
        @Throws(FFmpegException::class)
        public fun open(path: String, format: String? = null, options: Map<String, String> = emptyMap()): MediaSink

        /**
         * Open a sink writing into [sink], application-owned bytes, instead of a path.
         *
         * This call owns [sink] from the start. The returned [MediaSink] closes it, and an open that
         * fails closes it once before it throws, with an error of that close as a suppressed
         * exception. A container that has to seek on a sink that cannot is refused when the header
         * is written, with [FFmpegError.InvalidArgument].
         *
         * @param format container short name (`mp4`, `matroska`, `mpegts`, …). There is no path
         *               to infer it from, so it is required.
         * @param options muxer private options, as for the path variant, except those that open the
         *                finished output again to move data inside it: `faststart` and `global_sidx` in
         *                `movflags`, and `cues_to_front` of Matroska and WebM. A byte sink cannot be
         *                opened again, so they are refused here with [FFmpegError.InvalidArgument] (#234,
         *                #436). So is a [format] that opens its files itself, such as `image2` or `hls`.
         */
        @Throws(FFmpegException::class)
        public fun open(sink: MediaByteSink, format: String, options: Map<String, String> = emptyMap()): MediaSink

        /**
         * Open a sink that writes [stream], HLS or DASH, into [folder], which has to be there. Files of an earlier stream with
         * the same names are replaced, and the others stay.
         *
         * Add one video encoder for each quality. Their keyframes fall together at the start of every segment, except on
         * Android, where MediaCodec takes no such request. There give each spec the same rate and the same
         * [VideoEncoderSpec.keyframeIntervalFrames].
         *
         * The close ends the stream: it writes the last segments and says in the playlists that no more will come. A segment or
         * a playlist that cannot be written fails the write that caused it, or the close.
         */
        @Throws(FFmpegException::class)
        public fun openStream(folder: String, stream: SegmentedStream = SegmentedStream()): MediaSink

        /**
         * Open a sink that hands each file of [stream] to [files]. [files] has no close of its own, so it can serve several
         * streams one after the other.
         */
        @Throws(FFmpegException::class)
        public fun openStream(files: MediaFileSink, stream: SegmentedStream = SegmentedStream()): MediaSink
    }
}

/** An output stream fed by stream-copy. Opaque handle; packets flow through [Remuxer]/[Transcoder]. */
public expect class CopyStream {
    /**
     * How many packets had a time that the output format does not take, and were moved by the smallest
     * step that it takes (#361). That happens where the clips of a list join, because the sound of a clip
     * ends after its picture, and in a damaged file. 0 for a file in order.
     */
    public val adjustedTimestamps: Long

    /**
     * Writes one demuxed packet through to the muxer, rebasing and rescaling its timestamps the
     * way [Remuxer] does. For a caller driving its own read loop: a tee, a recording taken while
     * something else plays, a split on the caller's own boundaries.
     *
     * The packet stays the caller's, unchanged and open. A REFERENCE is what reaches the muxer,
     * because `av_interleaved_write_frame` takes ownership of the payload it is given and the
     * rebase rewrites the stream index and the timestamps: handing it the caller's packet would
     * blank the very thing a tee still needs.
     *
     * A copy begins on the next keyframe of its stream. Packets before it are taken and left out,
     * because no decoder can show them, so a recording started between two keyframes waits for the
     * second one. [Packet.isKeyframe] says when that comes, for an app that shows that it waits.
     *
     * Ordering is the caller's to get right. Packets must arrive in the order the muxer expects
     * for the stream, which for a copy of a demuxed stream means the order they were read in.
     *
     * The output starts at zero where its media starts to show, which a stream's first packet
     * does not always say: B-frames show before the keyframe they follow, and audio can skip its
     * first samples. So the sink keeps a reference to each packet written until every
     * audio and video stream, copied or encoded, has shown where it starts, or a second of decode
     * time has gone by past the earliest start found, or the sink closes, and then writes them in
     * the order they came. Subtitle and data streams are not
     * waited for, and an output that holds nothing else starts where their source does.
     *
     * @throws FFmpegException with [FFmpegError.InvalidArgument], which names both stream numbers,
     *         when [packet] belongs to another stream than the one this copies, and with
     *         [FFmpegError.InvalidData] when it is encrypted, because its source has no key and no output
     *         says how it was encrypted. Nothing is written, and the sink stays usable.
     * @throws IllegalStateException when [packet] is closed, or when this stream's sink is.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    @KiteFFmpegLowLevelApi
    public fun write(packet: Packet)
}

/**
 * What a video encoder writes: the format, the picture size and pixel format, the rate, and the
 * colour, pixel shape and HDR metadata the output declares. [MediaSink.addVideoEncoder] opens an
 * encoder from it, and [Transcoder.transcode] takes one as its video spec.
 */
public class VideoEncoderSpec(
    /** The format to write. */
    public val codec: CodecId,
    /**
     * The output width in pixels. Null follows the source in a [Transcoder]: it is the width of the
     * first picture that leaves the filter. A [MediaSink] has no source, so
     * [MediaSink.addVideoEncoder] refuses null with [FFmpegError.InvalidArgument].
     */
    public val width: Int? = null,
    /** The output height in pixels. Null means what it means for [width]. */
    public val height: Int? = null,
    /** The pixel format the encoder writes. */
    public val pixelFormat: PixelFormat = PixelFormat.Yuv420p,
    /**
     * The constant rate of the output. The encoder's time-base has one tick per frame at this
     * rate, so it holds at most one frame per tick. [Transcoder] drops or repeats input frames to
     * reach it, the way FFmpeg's `fps` filter does. Null is the frame rate of the source stream in a
     * [Transcoder], as FFmpeg's `av_guess_frame_rate` reads it, and is refused by a [MediaSink], as
     * for [width].
     */
    public val frameRate: Rational? = null,
    /**
     * The target bit rate in bits per second, for encoders that take one. Null picks one from the
     * size and the rate of the picture: 4 Mbit/s for 1280x720 at 30 frames per second, about
     * 7 Mbit/s for 1920x1080 and about 20 Mbit/s for 3840x2160.
     */
    public val bitrateBps: Long? = null,
    /** Frames from one keyframe to the next. Null is two seconds of frames at the final rate. */
    public val keyframeIntervalFrames: Int? = null,
    /**
     * Encoder-specific options, passed through as `av_opt_set` strings: `"preset" to "veryfast"`,
     * `"crf" to "23"` (libx264), `"allow_sw" to "1"` (videotoolbox), etc. A key that sets the same
     * thing as a field, such as `b` for [bitrateBps], is refused with [FFmpegError.InvalidArgument].
     */
    public val options: Map<String, String> = emptyMap(),
    /**
     * The colour the output declares: primaries, transfer, matrix, range and chroma location.
     * Every field that is not unspecified is written, and the range when [ColorInfo.fullRange] or
     * [ColorInfo.rangeSpecified] says so. A colour read from a stream or a frame fills its silences
     * with guesses, so pass its [ColorInfo.withoutGuesses] to write only what the source declared.
     * Null declares nothing, except that [Transcoder] then copies it from the source.
     *
     * The encoder's samples are made with the declared matrix, range and chroma location: a software
     * frame that declares another one is converted, whatever its pixel format is. A value that the
     * frame or this colour leaves unspecified changes no samples, except in a JPEG ([CodecId.Mjpeg]),
     * whose readers know one matrix and the full range alone. Primaries and transfer are labels
     * only, so an HDR picture needs a filter to become SDR. A hardware frame that goes straight to a
     * hardware encoder keeps its samples and gets the label.
     */
    public val color: ColorInfo? = null,
    /**
     * The shape of one pixel, for anamorphic video. Null writes none, which players read as
     * square, except that [Transcoder] then copies it from the source.
     */
    public val sampleAspectRatio: Rational? = null,
    /**
     * The HDR metadata the output carries, as stream side data and, for an encoder that reads it,
     * in the bitstream too. Null writes none, except that [Transcoder] then copies it from the
     * source. An empty [HdrMetadata] writes none in both cases.
     */
    public val hdr: HdrMetadata? = null,
    /**
     * The encoder that writes [codec]. Null takes the one FFmpeg picks for the format, the first of
     * [FFmpeg.encodersFor]. On Linux and Windows, null for H.264, HEVC and AV1 instead tries the
     * hardware encoders of the system in a fixed order and keeps the first that opens. When none
     * does, the spec is refused with [FFmpegError.EncoderUnavailable]. [FFmpeg.usableEncoders] lists
     * the ones that open. An encoder that writes another format is refused with
     * [FFmpegError.InvalidArgument]. A VA-API encoder takes 4:2:0 pictures of 8 or 10 bits, and the
     * encoder uploads each one to the GPU before it encodes it.
     */
    public val encoder: EncoderId? = null,
    /**
     * The largest picture a [Transcoder] writes. A picture that leaves the filter larger than this is
     * scaled down to fit inside it, keeps its shape, and gets an even width and height. A smaller
     * picture is never enlarged. It is for a spec that leaves [width] and [height] null, and is
     * refused beside either of them. A [MediaSink] scales nothing and refuses it.
     */
    public val maxSize: VideoSize? = null,
    /**
     * The device a hardware encoder runs on, on a computer with several: a render node such as
     * `/dev/dri/renderD129` for a VA-API encoder, or a number such as `1` for an NVENC or an AMF
     * encoder. Null takes the default of the device type, which [HardwareAccel] describes. A name
     * that opens no device, or that the [encoder] cannot take, is refused with
     * [FFmpegError.Unsupported], or with [FFmpegError.EncoderUnavailable] where that is the answer
     * for an encoder that does not open. The device a [Transcoder] decodes on is a parameter of its own.
     */
    public val hardwareDevice: String? = null,
    /**
     * The language of the track, as a BCP 47 tag such as `pt-BR` or a three-letter code such as `por`.
     * Null writes none, except that [Transcoder] then copies it from the source. Empty writes none in
     * both cases. MP4, MOV and MPEG-TS store a three-letter code only.
     */
    public val language: String? = null,
    /** The name of the track, such as "Commentary". Null and empty mean what they mean for [language]. */
    public val title: String? = null,
    /**
     * What the track is for, such as the default one or a commentary. Null sets no flag, except that
     * [Transcoder] then copies the flags of the source. A flag that the container has no place for is
     * left out by its muxer.
     */
    public val disposition: Disposition? = null,
    /**
     * The container's own number for the track: the PID of an MPEG-TS, from 16 to 8190, or the track id of an
     * MP4 whose muxer option `use_stream_ids_as_track_ids` is on. Null lets the container number the
     * tracks, and so does a container without such numbers.
     */
    public val containerId: Int? = null,
) {
    @Deprecated("Kept for callers compiled before the size and the rate could be null.", level = DeprecationLevel.HIDDEN)
    public constructor(
        codec: CodecId,
        width: Int,
        height: Int,
        pixelFormat: PixelFormat = PixelFormat.Yuv420p,
        frameRate: Rational,
        bitrateBps: Long = 4_000_000L,
        keyframeIntervalFrames: Int = (frameRate.asDouble * 2).toInt().coerceAtLeast(1),
        options: Map<String, String> = emptyMap(),
        color: ColorInfo? = null,
        sampleAspectRatio: Rational? = null,
        hdr: HdrMetadata? = null,
        encoder: EncoderId? = null,
    ) : this(codec, width, height, pixelFormat, frameRate, bitrateBps, keyframeIntervalFrames, options, color, sampleAspectRatio, hdr, encoder, null, null)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VideoEncoderSpec) return false
        return codec == other.codec &&
            width == other.width &&
            height == other.height &&
            pixelFormat == other.pixelFormat &&
            frameRate == other.frameRate &&
            bitrateBps == other.bitrateBps &&
            keyframeIntervalFrames == other.keyframeIntervalFrames &&
            options == other.options &&
            color == other.color &&
            sampleAspectRatio == other.sampleAspectRatio &&
            hdr == other.hdr &&
            encoder == other.encoder &&
            maxSize == other.maxSize &&
            hardwareDevice == other.hardwareDevice &&
            language == other.language &&
            title == other.title &&
            disposition == other.disposition &&
            containerId == other.containerId
    }

    override fun hashCode(): Int {
        var result = codec.hashCode()
        result = 31 * result + width.hashCode()
        result = 31 * result + height.hashCode()
        result = 31 * result + pixelFormat.hashCode()
        result = 31 * result + frameRate.hashCode()
        result = 31 * result + bitrateBps.hashCode()
        result = 31 * result + keyframeIntervalFrames.hashCode()
        result = 31 * result + options.hashCode()
        result = 31 * result + color.hashCode()
        result = 31 * result + sampleAspectRatio.hashCode()
        result = 31 * result + hdr.hashCode()
        result = 31 * result + encoder.hashCode()
        result = 31 * result + maxSize.hashCode()
        result = 31 * result + hardwareDevice.hashCode()
        result = 31 * result + language.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + disposition.hashCode()
        result = 31 * result + containerId.hashCode()
        return result
    }

    override fun toString(): String =
        "VideoEncoderSpec(codec=$codec, width=$width, height=$height, pixelFormat=$pixelFormat, frameRate=$frameRate, bitrateBps=$bitrateBps, keyframeIntervalFrames=$keyframeIntervalFrames, options=$options, color=$color, sampleAspectRatio=$sampleAspectRatio, hdr=$hdr, encoder=$encoder, maxSize=$maxSize, hardwareDevice=$hardwareDevice, language=$language, title=$title, disposition=$disposition, containerId=$containerId)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        codec: CodecId = this.codec,
        width: Int? = this.width,
        height: Int? = this.height,
        pixelFormat: PixelFormat = this.pixelFormat,
        frameRate: Rational? = this.frameRate,
        bitrateBps: Long? = this.bitrateBps,
        keyframeIntervalFrames: Int? = this.keyframeIntervalFrames,
        options: Map<String, String> = this.options,
        color: ColorInfo? = this.color,
        sampleAspectRatio: Rational? = this.sampleAspectRatio,
        hdr: HdrMetadata? = this.hdr,
        encoder: EncoderId? = this.encoder,
        maxSize: VideoSize? = this.maxSize,
        hardwareDevice: String? = this.hardwareDevice,
        language: String? = this.language,
        title: String? = this.title,
        disposition: Disposition? = this.disposition,
        containerId: Int? = this.containerId,
    ): VideoEncoderSpec = VideoEncoderSpec(codec, width, height, pixelFormat, frameRate, bitrateBps, keyframeIntervalFrames, options, color, sampleAspectRatio, hdr, encoder, maxSize, hardwareDevice, language, title, disposition, containerId)

    @Deprecated("Kept for callers compiled before the size and the rate could be null.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        codec: CodecId = this.codec,
        width: Int = this.width ?: 0,
        height: Int = this.height ?: 0,
        pixelFormat: PixelFormat = this.pixelFormat,
        frameRate: Rational = this.frameRate ?: Rational(0, 1),
        bitrateBps: Long = this.bitrateBps ?: 0L,
        keyframeIntervalFrames: Int = this.keyframeIntervalFrames ?: 0,
        options: Map<String, String> = this.options,
        color: ColorInfo? = this.color,
        sampleAspectRatio: Rational? = this.sampleAspectRatio,
        hdr: HdrMetadata? = this.hdr,
        encoder: EncoderId? = this.encoder,
    ): VideoEncoderSpec = VideoEncoderSpec(codec, width, height, pixelFormat, frameRate, bitrateBps, keyframeIntervalFrames, options, color, sampleAspectRatio, hdr, encoder, maxSize, hardwareDevice, language, title, disposition, containerId)
}

/**
 * What an audio encoder writes: the format, the rate, the channels and the sample format.
 * [MediaSink.addAudioEncoder] opens an encoder from it, and [Transcoder.transcode] takes one as its
 * audio spec.
 */
public class AudioEncoderSpec(
    /** The format to write. */
    public val codec: CodecId,
    /**
     * Samples per second, for each channel. Null follows the source stream in a [Transcoder], and is
     * 48,000 in a [MediaSink], which has no source. When the encoder does not take that rate, null
     * becomes the nearest one it takes. The rate a sink opened with is [AudioEncoder.sampleRate].
     */
    public val sampleRate: Int? = null,
    /**
     * The channel count. Null follows the source stream in a [Transcoder], and is 2 in a [MediaSink].
     * When the encoder does not take that many, as MP3 takes two at most, null becomes the largest
     * count below it that the encoder takes.
     */
    public val channels: Int? = null,
    /**
     * The format of the samples the encoder takes. [SampleFormat.None] picks the one that keeps
     * the most of the source in a [Transcoder], so 24-bit sound stays 24-bit in FLAC, and the
     * encoder's first one in a [MediaSink].
     */
    public val sampleFormat: SampleFormat = SampleFormat.None,
    /**
     * The target bit rate in bits per second, for encoders that take one. Null is 128 kbit/s for one
     * or two channels and 64 kbit/s more for each further one. With [AacProfile.He] it is 32 kbit/s
     * for each channel, and with [AacProfile.HeV2] 32 kbit/s in all.
     */
    public val bitrateBps: Long? = null,
    /**
     * Encoder-specific options, passed through as `av_opt_set` strings. A key that sets the same
     * thing as a field, such as `ar` for [sampleRate], is refused with [FFmpegError.InvalidArgument].
     */
    public val options: Map<String, String> = emptyMap(),
    /**
     * The exact channel layout, as an FFmpeg channel mask, when [channels] alone is ambiguous: six
     * channels are 5.1 with back surrounds or 5.1 with side surrounds. Its channel count must equal
     * [channels], which may stay null beside it. Null uses that of the source in [Transcoder],
     * or one with as many channels that the encoder takes, and elsewhere the usual layout of the encoder or of FFmpeg for the count.
     */
    public val channelLayoutMask: Long? = null,
    /** The encoder that writes [codec]; null takes FFmpeg's default for the format. See [VideoEncoderSpec.encoder]. */
    public val encoder: EncoderId? = null,
    /**
     * The language of the track, as a BCP 47 tag such as `pt-BR` or a three-letter code such as `por`.
     * Null writes none, except that [Transcoder] then copies it from the source. Empty writes none in
     * both cases. MP4, MOV and MPEG-TS store a three-letter code only.
     */
    public val language: String? = null,
    /** The name of the track, such as "Commentary". Null and empty mean what they mean for [language]. */
    public val title: String? = null,
    /**
     * What the track is for, such as the default one or a commentary. Null sets no flag, except that
     * [Transcoder] then copies the flags of the source. A flag that the container has no place for is
     * left out by its muxer.
     */
    public val disposition: Disposition? = null,
    /**
     * The container's own number for the track: the PID of an MPEG-TS, from 16 to 8190, or the track id of an
     * MP4 whose muxer option `use_stream_ids_as_track_ids` is on. Null lets the container number the
     * tracks, and so does a container without such numbers.
     */
    public val containerId: Int? = null,
    /**
     * The kind of AAC to write, for a [codec] of AAC alone. With [AacProfile.He] and [encoder] null, the spec gets an encoder
     * that writes it, and a build that has none refuses the spec with [FFmpegError.EncoderNotFound]. Ask
     * [FFmpeg.encodersFor] beforehand. Null leaves the choice to the encoder, which is [AacProfile.Lc].
     */
    public val aacProfile: AacProfile? = null,
) {
    @Deprecated("Kept for callers compiled before aacProfile existed.", level = DeprecationLevel.HIDDEN)
    public constructor(
        codec: CodecId,
        sampleRate: Int? = null,
        channels: Int? = null,
        sampleFormat: SampleFormat = SampleFormat.None,
        bitrateBps: Long? = null,
        options: Map<String, String> = emptyMap(),
        channelLayoutMask: Long? = null,
        encoder: EncoderId? = null,
        language: String? = null,
        title: String? = null,
        disposition: Disposition? = null,
        containerId: Int? = null,
    ) : this(codec, sampleRate, channels, sampleFormat, bitrateBps, options, channelLayoutMask, encoder, language, title, disposition, containerId, null)

    @Deprecated("Kept for callers compiled before the rate and the channels could be null.", level = DeprecationLevel.HIDDEN)
    public constructor(
        codec: CodecId,
        sampleRate: Int = 44_100,
        channels: Int = 2,
        sampleFormat: SampleFormat = SampleFormat.None,
        bitrateBps: Long = 128_000L,
        options: Map<String, String> = emptyMap(),
        channelLayoutMask: Long? = null,
        encoder: EncoderId? = null,
    ) : this(codec, sampleRate as Int?, channels as Int?, sampleFormat, bitrateBps as Long?, options, channelLayoutMask, encoder)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioEncoderSpec) return false
        return codec == other.codec &&
            sampleRate == other.sampleRate &&
            channels == other.channels &&
            sampleFormat == other.sampleFormat &&
            bitrateBps == other.bitrateBps &&
            options == other.options &&
            channelLayoutMask == other.channelLayoutMask &&
            encoder == other.encoder &&
            language == other.language &&
            title == other.title &&
            disposition == other.disposition &&
            containerId == other.containerId &&
            aacProfile == other.aacProfile
    }

    override fun hashCode(): Int {
        var result = codec.hashCode()
        result = 31 * result + sampleRate.hashCode()
        result = 31 * result + channels.hashCode()
        result = 31 * result + sampleFormat.hashCode()
        result = 31 * result + bitrateBps.hashCode()
        result = 31 * result + options.hashCode()
        result = 31 * result + channelLayoutMask.hashCode()
        result = 31 * result + encoder.hashCode()
        result = 31 * result + language.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + disposition.hashCode()
        result = 31 * result + containerId.hashCode()
        result = 31 * result + aacProfile.hashCode()
        return result
    }

    override fun toString(): String =
        "AudioEncoderSpec(codec=$codec, sampleRate=$sampleRate, channels=$channels, sampleFormat=$sampleFormat, bitrateBps=$bitrateBps, options=$options, channelLayoutMask=$channelLayoutMask, encoder=$encoder, language=$language, title=$title, disposition=$disposition, containerId=$containerId, aacProfile=$aacProfile)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        codec: CodecId = this.codec,
        sampleRate: Int? = this.sampleRate,
        channels: Int? = this.channels,
        sampleFormat: SampleFormat = this.sampleFormat,
        bitrateBps: Long? = this.bitrateBps,
        options: Map<String, String> = this.options,
        channelLayoutMask: Long? = this.channelLayoutMask,
        encoder: EncoderId? = this.encoder,
        language: String? = this.language,
        title: String? = this.title,
        disposition: Disposition? = this.disposition,
        containerId: Int? = this.containerId,
        aacProfile: AacProfile? = this.aacProfile,
    ): AudioEncoderSpec = AudioEncoderSpec(codec, sampleRate, channels, sampleFormat, bitrateBps, options, channelLayoutMask, encoder, language, title, disposition, containerId, aacProfile)

    @Deprecated("Kept for callers compiled before aacProfile existed.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        codec: CodecId = this.codec,
        sampleRate: Int? = this.sampleRate,
        channels: Int? = this.channels,
        sampleFormat: SampleFormat = this.sampleFormat,
        bitrateBps: Long? = this.bitrateBps,
        options: Map<String, String> = this.options,
        channelLayoutMask: Long? = this.channelLayoutMask,
        encoder: EncoderId? = this.encoder,
        language: String? = this.language,
        title: String? = this.title,
        disposition: Disposition? = this.disposition,
        containerId: Int? = this.containerId,
    ): AudioEncoderSpec = AudioEncoderSpec(codec, sampleRate, channels, sampleFormat, bitrateBps, options, channelLayoutMask, encoder, language, title, disposition, containerId, aacProfile)

    @Deprecated("Kept for callers compiled before the rate and the channels could be null.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        codec: CodecId = this.codec,
        sampleRate: Int = this.sampleRate ?: 44_100,
        channels: Int = this.channels ?: 2,
        sampleFormat: SampleFormat = this.sampleFormat,
        bitrateBps: Long = this.bitrateBps ?: 128_000L,
        options: Map<String, String> = this.options,
        channelLayoutMask: Long? = this.channelLayoutMask,
        encoder: EncoderId? = this.encoder,
    ): AudioEncoderSpec = AudioEncoderSpec(codec, sampleRate as Int?, channels as Int?, sampleFormat, bitrateBps as Long?, options, channelLayoutMask, encoder, language, title, disposition, containerId, aacProfile)
}

/**
 * One configured and opened video encoder. Pull from a `Flow<Frame>` via [drive]. That call
 * pushes each frame into the encoder, pulls packets, hands them to the sink's muxer, and
 * flushes when the flow completes.
 *
 * Incoming frame pts are rescaled from the frame's own time-base onto the encoder's, which has
 * one tick per frame at [VideoEncoderSpec.frameRate]. A frame whose pts lands on or before the
 * tick of the frame before it is refused with [FFmpegException], because moving it later would
 * slow the video down: feed frames at the encoder's rate, dropping or repeating them first when
 * the source is faster or slower, as [Transcoder] does. Frames without pts fall back to a frame
 * counter.
 */
public expect class VideoEncoder : AutoCloseable {
    /**
     * Drain [input] into this encoder + the parent muxer. Returns when the flow completes.
     * Reports progress every [progressEveryNFrames] via [onProgress] (the encoded-frame count).
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun drive(input: Flow<Frame>, onProgress: ((framesEncoded: Long) -> Unit)? = null, progressEveryNFrames: Int = 30)

    /**
     * Encodes one [frame] and writes the packets it gives to the parent muxer. Closes [frame].
     *
     * Use it to feed two encoders of one sink from one coroutine, each frame in time order, so the
     * muxer can interleave them. [drive] cannot do that: two drives one after the other write all of
     * the first stream before the second. Call [finish] after the last frame. An encoder takes
     * either [drive] or [encode], never both.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun encode(frame: Frame)

    /**
     * [encode], and with [keyframe] true the frame becomes a keyframe that a decoder can start from,
     * wherever [VideoEncoderSpec.keyframeIntervalFrames] puts the others. Use it where a segment or a
     * chapter starts, or when a viewer joins a live stream.
     *
     * An encoder that cannot take the request, such as Android's MediaCodec encoders, refuses it with
     * [FFmpegError.Unsupported] and stays usable. [frame] is closed then too.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun encode(frame: Frame, keyframe: Boolean)

    /**
     * Writes out what the codec still holds after the last [encode]. The encoder then takes no more
     * frames. A second call does nothing.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun finish()

    /**
     * Finishes the encoder as [finish] does when it took frames, and then frees it, so the file
     * keeps every frame whichever of the encoder and its [MediaSink] is closed first. Closing the
     * sink alone does the same. An encoder whose codec or muxer failed is only freed, because the
     * call that met the failure threw it. A second call does nothing.
     *
     * @throws FFmpegException when the rest cannot be written. The encoder is freed all the same.
     * @throws IllegalStateException from inside the sink's own [MediaByteSink] call.
     */
    override fun close()
}

/**
 * One configured and opened audio encoder. It takes frames of any length, at any sample rate and in
 * any sample format, and converts and cuts them to what the codec needs (#373).
 */
public expect class AudioEncoder : AutoCloseable {
    /**
     * The samples in each block the codec takes, such as 1024 for AAC, or 0 when it takes blocks of any
     * length. The encoder cuts the frames it is given to this size itself.
     */
    public val frameSize: Int
    /** The sample format actually negotiated (resolves [AudioEncoderSpec.sampleFormat] = None). */
    public val sampleFormat: SampleFormat
    /** The sample rate the encoder opened with. */
    public val sampleRate: Int
    /** The channel count the encoder opened with. */
    public val channels: Int

    /**
     * The channel layout the encoder opened with, as an FFmpeg channel mask: the spec's
     * [AudioEncoderSpec.channelLayoutMask], or FFmpeg's default layout for [channels].
     */
    public val channelLayoutMask: Long?

    /**
     * Drain [input] into this encoder + the parent muxer. Returns when the flow completes.
     *
     * A frame in another sample format, with another channel count or with another channel layout
     * is converted with a [Resampler] first, and so is a frame at another sample rate. Frames of any
     * length are joined and cut to [frameSize].
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun drive(input: Flow<Frame>)

    /**
     * Encodes one [frame] and writes the packets it gives to the parent muxer. Closes [frame].
     *
     * The frame is converted and cut as in [drive]. Samples that do not fill a block wait for the next
     * frame, so call [finish] after the last one. Use it to feed this encoder and a [VideoEncoder] of the same sink from
     * one coroutine in time order. An encoder takes either [drive] or [encode], never both.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun encode(frame: Frame)

    /**
     * Encodes the samples that wait for a full block, then writes out what the codec still holds. The
     * encoder then takes no more frames. A second call does nothing.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun finish()

    /**
     * Finishes the encoder as [finish] does when it took frames, and then frees it, so the file keeps
     * every frame whichever of the encoder and its [MediaSink] is closed first. Closing the
     * sink alone does the same. An encoder whose codec or muxer failed is only freed, because the
     * call that met the failure threw it. A second call does nothing.
     *
     * @throws FFmpegException when the rest cannot be written. The encoder is freed all the same.
     * @throws IllegalStateException from inside the sink's own [MediaByteSink] call.
     */
    override fun close()
}

/**
 * Refuses a byte sink for a muxer that opens its output by an address, which a byte sink does not have:
 * [muxer] itself when it [opensItsFiles], and [options] that move data inside a finished file, because
 * the muxer opens that file again to read it back (#234, #436). A crash-safe MP4 goes back when it is closed, so
 * it needs a sink that is [seekable].
 */
internal fun refuseReopenedByteSink(muxer: String, opensItsFiles: Boolean, seekable: Boolean, options: Map<String, String>) {
    val reason = when {
        opensItsFiles -> "the $muxer muxer opens its files itself by name, and a byte sink has none, so nothing would reach it. " +
            "Write to a path, or an HLS or DASH stream to a MediaFileSink with MediaSink.openStream."
        !seekable && HYBRID in movflags(options) ->
            "$HYBRID writes the index into the finished file, and this byte sink cannot seek. Take Mp4Layout.Fragmented instead."
        else -> {
            val asked = secondPassOption(options) ?: return
            "$asked needs the muxer to read its output back in a second pass, which a byte sink cannot do, so the " +
                "file would lose its index. Write to a path, or leave $asked out."
        }
    }
    throw FFmpegException(FFmpegError.InvalidArgument(0, reason))
}

/** [options] without what moves data inside the finished file, for a trial that ends with the header. */
internal fun withoutSecondPass(options: Map<String, String>): Map<String, String> {
    val flags = MOVFLAG.replace(options["movflags"] ?: return options - CUES_TO_FRONT) { flag ->
        if (flag.groupValues[2] in SECOND_PASS_MOVFLAGS) "" else flag.value
    }
    return options - CUES_TO_FRONT - "movflags" + if (flags.isEmpty()) emptyMap() else mapOf("movflags" to flags)
}

/** The option of [options] that moves data inside the finished file, as a refusal names it, or null. */
private fun secondPassOption(options: Map<String, String>): String? {
    val asked = movflags(options).firstOrNull { it in SECOND_PASS_MOVFLAGS }
    if (asked != null) return "movflags=$asked"
    val cues = options[CUES_TO_FRONT] ?: return null
    return CUES_TO_FRONT.takeUnless { cues.lowercase() in FFMPEG_FALSE }
}

/** The flags that [options] ask an MP4 for. */
internal fun movflags(options: Map<String, String>): List<String> =
    MOVFLAG.findAll(options["movflags"].orEmpty()).filter { it.groupValues[1] != "-" }.map { it.groupValues[2] }.toList()

private const val HYBRID = "hybrid_fragmented"
private val MOVFLAG = Regex("([+-]?)([A-Za-z0-9_]+)")
private val SECOND_PASS_MOVFLAGS = setOf("faststart", "global_sidx")
internal const val CUES_TO_FRONT = "cues_to_front"

/** Every spelling of false that FFmpeg's boolean options take. */
internal val FFMPEG_FALSE = setOf("0", "false", "n", "no", "disable", "disabled", "off")
