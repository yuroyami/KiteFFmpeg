package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.cancellation.CancellationException

/** Progress snapshot delivered during [Remuxer.remux]. */
public class RemuxProgress(
    /** Packets written so far, of all streams. */
    public val packetsWritten: Long,
    /** Where the output timeline currently ends, in microseconds. */
    public val outputMicros: Long,
    /**
     * How much of the input is done, from 0.0 to 1.0: the time that the copied picture has reached in
     * it, or the sound without a picture, against the trim window or the length of the input. The last
     * report of a remux that ends normally holds 1.0. Null before that when nothing states the length
     * of the input.
     */
    public val fraction: Double?,
    /**
     * How many damaged packets of the input were left out so far, such as those that a [BitstreamFilter] could not read.
     * The last report always arrives, so it holds the number of the whole run.
     */
    public val corruptDataSkipped: Long = 0L,
) {
    @Deprecated("Kept for callers compiled before corruptDataSkipped existed.", level = DeprecationLevel.HIDDEN)
    public constructor(packetsWritten: Long, outputMicros: Long, fraction: Double?) : this(packetsWritten, outputMicros, fraction, 0L)

    override fun equals(other: Any?): Boolean =
        this === other || (
            other is RemuxProgress &&
                packetsWritten == other.packetsWritten &&
                outputMicros == other.outputMicros &&
                fraction == other.fraction &&
                corruptDataSkipped == other.corruptDataSkipped
        )

    override fun hashCode(): Int = 31 * (31 * (31 * packetsWritten.hashCode() + outputMicros.hashCode()) + fraction.hashCode()) + corruptDataSkipped.hashCode()

    override fun toString(): String =
        "RemuxProgress(packetsWritten=$packetsWritten, outputMicros=$outputMicros, fraction=$fraction, corruptDataSkipped=$corruptDataSkipped)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        packetsWritten: Long = this.packetsWritten,
        outputMicros: Long = this.outputMicros,
        fraction: Double? = this.fraction,
        corruptDataSkipped: Long = this.corruptDataSkipped,
    ): RemuxProgress = RemuxProgress(packetsWritten, outputMicros, fraction, corruptDataSkipped)

    @Deprecated("Kept for callers compiled before corruptDataSkipped existed.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        packetsWritten: Long = this.packetsWritten,
        outputMicros: Long = this.outputMicros,
        fraction: Double? = this.fraction,
    ): RemuxProgress = RemuxProgress(packetsWritten, outputMicros, fraction, corruptDataSkipped)
}

/**
 * Lossless container rewrite: `ffmpeg -c copy`. Packets move from input to output without
 * touching a decoder or encoder, so a full-length movie remuxes in seconds and bit-exact
 * quality is preserved. A stream that the new container cannot hold stays behind and is reported,
 * unless the caller asked for it by its index. Use it to change containers (mp4 → mkv), strip streams, cut on
 * keyframes, or re-wrap after a download.
 *
 * An encrypted MP4 needs its key in [DemuxOptions.decryptionKeys][io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions.decryptionKeys],
 * because no output says how the packets of its input were encrypted. Without the key every call here fails with
 * [FFmpegError.InvalidData] at the first encrypted packet and leaves no file. A part that ends inside the clear start of a film
 * needs no key.
 */
public expect object Remuxer {

    /**
     * Copy streams from [input] into a fresh container at [output]. Format inferred from the output
     * extension.
     *
     * Without [streamIndices] it copies every stream that the demuxer understands and the output can
     * hold. MP4 holds no SubRip subtitles, for example, and Matroska no time code track. Each stream
     * that stays behind goes to [onStreamLeftOut], with the reason. A stream named in [streamIndices]
     * is never left out: when the output cannot hold it, the call fails with
     * [FFmpegError.MuxerNotFound], which names it, and the file at [output] stays as it was.
     * [FFmpeg.canStore] answers for one codec before the call.
     *
     * The text track in which MP4 and MOV repeat their chapters is not copied and not reported,
     * because the output gets the chapters themselves and its muxer writes what it needs of them.
     *
     * The cut is keyframe-snapped, which is the price of not re-encoding: it starts at the last
     * keyframe at or before [startMicros] and stops once the first selected stream passes
     * [endMicros]. The pictures that follow that keyframe in decode order but show before it lean
     * on a picture the cut does not copy, so no decoder could show them, and they are left out.
     *
     * The output's timeline starts at zero where its media starts to show: the earliest picture,
     * and the first sound after the samples a stream hides at its start, such as an AAC encoder's
     * priming or what an MP4 edit list cuts, which is how FFmpeg reads where a stream starts. So a
     * whole remux plays exactly as the input does. An output of subtitles alone starts where the copied
     * part of the input does, however late the first of them shows, so an `.srt` fits its film.
     *
     * Each copied stream keeps its tags (language, title and the rest), its disposition flags and
     * its display matrix, and the output gets the input's chapters that overlap what it copies,
     * from the keyframe it starts on to [endMicros], moved by as much as the media so each still
     * starts on its own frame. What the target container cannot store is dropped by its muxer: MP4
     * keeps the language and the title of a track and none of its other tags. A language named by a BCP 47
     * tag such as `pt-BR` goes into MP4, MOV and MPEG-TS as the three-letter code of its language,
     * because their field holds only such a code; Matroska keeps the whole tag as well.
     *
     * A container pair that needs a bitstream filter, such as H.264 in MP4 to MPEG-TS, gets it
     * automatically: libavformat inserts the filter when the packets are written.
     *
     * The copy loop runs on [dispatcher], so a call from an app's main thread does not block it.
     * Cancelling the caller stops the loop before its next packet. Every native object is closed
     * before this function returns or throws, and the output is finished with whatever was
     * written up to that point.
     *
     * @param startMicros trim start, relative to the start of the content (see
     *                    [MediaSource.startTimeMicros])
     * @param endMicros trim end, on the same content-relative scale. A packet that decodes at it or
     *                  later is left out, and so are the last pictures when one that shows before them
     *                  is missing, so the picture can end a few frames before the sound
     * @param metadata container tags that add to the ones of the input or replace them (`title`,
     *                 `artist`, …). An empty value removes a tag. The tags of the input travel, except
     *                 the ones that describe the old file, such as `creation_time`.
     * @param onStreamLeftOut invoked once for each stream that the output cannot hold, in the order
     *                        of the input, in the caller's own coroutine context. The calls come
     *                        after the copy, before this function returns, and none comes when the
     *                        remux fails.
     * @param format the output container, such as `mp4`. Null takes it from the extension of
     *               [output], so a name such as `movie.mp4.part` needs it.
     * @param outputOptions muxer options, as [MediaSink.open] takes them. `"movflags" to
     *                      "+faststart"` puts the index of an MP4 at its front, so a web page plays
     *                      it before the whole file has arrived.
     * @param dispatcher where the blocking work runs. Null runs it on `Dispatchers.IO`, the pool
     *                   for blocking calls.
     * @param onProgress invoked every ~100 packets with how far the remux is, in the caller's
     *                   own coroutine context and never on [dispatcher]. A caller that is busy when
     *                   a report arrives gets only the newest one, and the last report arrives
     *                   before this function returns.
     * @throws FFmpegException when the input cannot be opened, the output cannot be written, or a
     *         packet cannot be copied, and with [FFmpegError.InvalidArgument] when [endMicros] is not
     *         after [startMicros]. Swift and Objective-C receive it as an error.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun remux(
        input: String,
        output: String,
        streamIndices: List<Int>? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        metadata: Map<String, String> = emptyMap(),
        onStreamLeftOut: ((LeftOutStream) -> Unit)? = null,
        format: String? = null,
        outputOptions: Map<String, String> = emptyMap(),
        dispatcher: CoroutineDispatcher? = null,
        onProgress: ((RemuxProgress) -> Unit)? = null,
    )

    @Deprecated("Kept for callers compiled before onStreamLeftOut existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun remux(
        input: String,
        output: String,
        streamIndices: List<Int>? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        metadata: Map<String, String> = emptyMap(),
        dispatcher: CoroutineDispatcher? = null,
        onProgress: ((packetsWritten: Long) -> Unit)? = null,
    )

    /**
     * [remux] with pre-open options for [input], applied the way [MediaSource.open] applies them. On
     * Android this reads a file the user picked without copying it: pass `"fd:"` as [input] and the
     * descriptor number as the `fd` option. Every other parameter is as in the path overload.
     *
     * @throws FFmpegException as the path overload does. Swift and Objective-C receive it as an error.
     */
    @Deprecated("The overload with MediaInput, MediaOutput and RemuxOptions has every setting.")
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun remux(
        input: String,
        inputOptions: Map<String, String>,
        output: String,
        streamIndices: List<Int>? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        metadata: Map<String, String> = emptyMap(),
        onStreamLeftOut: ((LeftOutStream) -> Unit)? = null,
        format: String? = null,
        outputOptions: Map<String, String> = emptyMap(),
        dispatcher: CoroutineDispatcher? = null,
        onProgress: ((RemuxProgress) -> Unit)? = null,
    )

    @Deprecated("Kept for callers compiled before onStreamLeftOut existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun remux(
        input: String,
        inputOptions: Map<String, String>,
        output: String,
        streamIndices: List<Int>? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        metadata: Map<String, String> = emptyMap(),
        dispatcher: CoroutineDispatcher? = null,
        onProgress: ((packetsWritten: Long) -> Unit)? = null,
    )

    /**
     * [remux] from bytes the caller supplies into bytes the caller keeps, with no path at either
     * end. Every other parameter is as in the path overload.
     *
     * @param input opens a fresh source at position zero. The remux calls it once and closes the source.
     * @param output receives the file. The remux owns it and closes it, as [MediaSink.open] does.
     * @param format the output container, such as `mp4` or `matroska`, because there is no file name
     *               to infer it from.
     * @param outputOptions muxer options, as [MediaSink.open] takes them. An output that cannot seek
     *                      needs a layout that never goes back, such as MP4 with `movflags` set to
     *                      `frag_keyframe+empty_moov`.
     * @throws FFmpegException as the path overload does. Swift and Objective-C receive it as an error.
     */
    @Deprecated("The overload with MediaInput, MediaOutput and RemuxOptions has every setting.")
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun remux(
        input: () -> MediaByteSource,
        output: MediaByteSink,
        format: String,
        outputOptions: Map<String, String> = emptyMap(),
        streamIndices: List<Int>? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        metadata: Map<String, String> = emptyMap(),
        onStreamLeftOut: ((LeftOutStream) -> Unit)? = null,
        dispatcher: CoroutineDispatcher? = null,
        onProgress: ((RemuxProgress) -> Unit)? = null,
    )

    @Deprecated("Kept for callers compiled before onStreamLeftOut existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun remux(
        input: () -> MediaByteSource,
        output: MediaByteSink,
        format: String,
        outputOptions: Map<String, String> = emptyMap(),
        streamIndices: List<Int>? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        metadata: Map<String, String> = emptyMap(),
        dispatcher: CoroutineDispatcher? = null,
        onProgress: ((packetsWritten: Long) -> Unit)? = null,
    )

    /**
     * [remux] from and to anything: [MediaInput] and [MediaOutput] name a path or bytes for each end, and
     * say what else belongs to that end, such as the opener that an HLS stream over https needs. It copies the
     * whole input. The overload with a [RemuxInput] cuts it and chooses its streams.
     *
     * @param onStreamLeftOut as in the path overload.
     * @param onProgress as in the path overload.
     * @throws FFmpegException as the path overload does. Swift and Objective-C receive it as an error.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun remux(
        input: MediaInput,
        output: MediaOutput,
        options: RemuxOptions = RemuxOptions(),
        onStreamLeftOut: ((LeftOutStream) -> Unit)? = null,
        onProgress: ((RemuxProgress) -> Unit)? = null,
    )

    /**
     * [remux] of the part of one input that [input] names. [RemuxInput.atMicros] moves subtitles that are alone in
     * the output. It changes nothing else here, because the output starts where its media starts to show.
     *
     * @param onStreamLeftOut as in the path overload.
     * @param onProgress as in the path overload.
     * @throws FFmpegException as the path overload does. Swift and Objective-C receive it as an error.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun remux(
        input: RemuxInput,
        output: MediaOutput,
        options: RemuxOptions = RemuxOptions(),
        onStreamLeftOut: ((LeftOutStream) -> Unit)? = null,
        onProgress: ((RemuxProgress) -> Unit)? = null,
    )

    /**
     * Copies streams of several inputs into one output: the picture of one file with the sound of another,
     * or a film with the subtitles that lie beside it.
     *
     * Each [RemuxInput] says which of its streams go in, which part of it, and where that part lies. The start
     * of every input falls on the same moment unless [RemuxInput.atMicros] moves it. The streams of the output
     * come in the order of [inputs], and it is as long as the longest of them, so give a longer input an
     * [RemuxInput.endMicros] to end it with the others.
     *
     * The tags of the file come from the first input, and the chapters from the first input that has any. The
     * rest is as in the call with one input, where [RemuxInput.startMicros] of an input without a picture is
     * exact to a packet.
     *
     * @param inputs what to read. All of them are open at the same time.
     * @param onStreamLeftOut as in the path overload. [LeftOutStream.input] says which input it is about.
     * @param onProgress as in the path overload. The fraction follows the input that has the picture.
     * @throws FFmpegException as the path overload does. Swift and Objective-C receive it as an error.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun remux(
        inputs: List<RemuxInput>,
        output: MediaOutput,
        options: RemuxOptions = RemuxOptions(),
        onStreamLeftOut: ((LeftOutStream) -> Unit)? = null,
        onProgress: ((RemuxProgress) -> Unit)? = null,
    )

    /**
     * Copies a part of [input] that starts and ends exactly where it is asked to, and encodes only the pictures that no copy can hold.
     *
     * A copy can start at a keyframe only. So this encodes the pictures from [RemuxInput.startMicros] up to the next keyframe, and
     * copies every packet behind it as it is. At the end it encodes the last few pictures where the source reorders them and they
     * need one from after the cut. The first picture is the one that is on the screen at the start, and the last one shows until the
     * end, however long it stays in the source. Everything beside the picture is cut as [remux] does it, sound to whole packets.
     *
     * The encoded pictures have the size, the pixel format, the colours and the times of the source, and take the place of its own in
     * one stream. That needs an encoder for the codec of the source, which for H.264 and HEVC is that of the system in most builds, and
     * it has to agree with the source in more than the codec. The call finds that out before it opens the output, and fails with
     * [FFmpegError.CutRefused], which names the reason. It never writes a stream that only some players take.
     *
     * - H.264: the keyframe behind the start has to be an IDR picture, and the source must not hold fields.
     * - HEVC: Main and Main 10, with coding tree blocks of the size that the encoder uses.
     * - VP8 and VP9: always, with an encoder of the same bit depth.
     * - MPEG-4 Part 2: only when the encoder writes the same headers, which the one that made the source does.
     * - Any other codec, such as ProRes or MJPEG: only where nothing has to be encoded, which is everywhere when each picture is a keyframe.
     *
     * Notes inside the encoded pictures, such as closed captions and the scenes of HDR10+, are lost there, and Dolby Vision is refused.
     *
     * The encoded pictures wait in memory until all of them are known to fit. A cut whose next keyframe is so far away that they take more
     * than 256 MB is refused too, and the reason says how far.
     *
     * @param input the part to copy. The input has to be able to seek. An input without a moving picture is remuxed. The three that convert
     *              subtitles and filter packets, and [RemuxInput.atMicros], do not apply here and have to keep their defaults.
     * @param onStreamLeftOut as in the path overload of [remux].
     * @param onProgress as in the path overload of [remux]. The encode reports first, every ten pictures, with a growing
     *              [RemuxProgress.fraction] and no packets written yet.
     * @throws FFmpegException with [FFmpegError.CutRefused] as described above, with [FFmpegError.EncoderUnavailable] or
     *         [FFmpegError.EncoderNotFound] when no encoder of the codec opens, and as [remux] does. Swift and Objective-C receive it as an error.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun cut(
        input: RemuxInput,
        output: MediaOutput,
        options: CutOptions = CutOptions(),
        onStreamLeftOut: ((LeftOutStream) -> Unit)? = null,
        onProgress: ((RemuxProgress) -> Unit)? = null,
    ): CutResult

    /**
     * Copies clips one behind the other into one output, without a new encode.
     *
     * The clips have to be of one kind: as many pictures, sounds and subtitles in each, with the same codecs,
     * the same size, the same sample rate and the same settings of their encoder. Files that one app made with
     * one encoder are, also when they lie in containers of different kinds. The call fails with [FFmpegError.InputsDiffer] when they are not, before it opens the
     * output, and names what differs.
     *
     * Each clip starts where the picture and the sound of the one before it have both ended. Compressed sound
     * comes in packets that a copy cannot cut, so a clip whose sound starts or ends inside one adds the rest of
     * that packet, which lasts 21 ms for AAC at 48 kHz. [Transcoder.join] has no such limit, and takes clips that differ.
     *
     * The tags of the file come from the first clip, and chapters are not joined.
     *
     * @param inputs the clips in their order. All of them are open at the same time. [RemuxInput.streamIndices]
     *               chooses the streams, in one order for all clips. Null takes every picture, sound and
     *               subtitle, and leaves out covers and data. [RemuxInput.atMicros] and
     *               the two that convert subtitles and [RemuxInput.bitstreamFilters] do not apply here and have to keep their defaults.
     * @param onStreamLeftOut as in the path overload. [LeftOutStream.input] says which clip it is about.
     * @param onProgress as in the path overload, over all clips.
     * @throws FFmpegException as the path overload does. Swift and Objective-C receive it as an error.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun join(
        inputs: List<RemuxInput>,
        output: MediaOutput,
        options: RemuxOptions = RemuxOptions(),
        onStreamLeftOut: ((LeftOutStream) -> Unit)? = null,
        onProgress: ((RemuxProgress) -> Unit)? = null,
    )
}
