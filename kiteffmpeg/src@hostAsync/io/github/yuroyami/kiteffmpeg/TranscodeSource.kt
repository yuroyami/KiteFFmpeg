package io.github.yuroyami.kiteffmpeg

/*
 * What a transcode and a remux read their input with, over the public face of a MediaSource.
 */

/** Refuses to start when the FFmpeg at run time is not the one this library was built for. */
internal expect fun requireCompatibleFFmpeg()

internal actual fun outputAt(path: String, format: String?, options: Map<String, String>): OutputEnd = OutputEnd(
    path,
    opener = { interrupt -> MediaSink.open(path, format, options, interrupt) },
    format = format,
    options = options,
)

/**
 * The one demuxer pass everything builds on. Packets for [decode] streams go through a decoder and
 * surface as [onFrame] callbacks. Packets for [copy] streams surface raw through [onPacket], and
 * are valid only during that callback. The decoders are flushed at the end of the container.
 * [how] says how the decoders of [decode] decode.
 * [onDecoding] gets each packet that goes to a decoder, valid only during that callback. Its times are those of the file, also where
 * the clock of the input starts again.
 * [neededUntil] is where the frames that the caller needs end, from the start of the content. The call fails when a packet
 * before it needs a key that nobody gave.
 */
internal expect suspend fun MediaSource.demux(
    decode: List<StreamInfo>,
    copy: List<StreamInfo>,
    how: DecodeOptions = DecodeOptions(),
    neededUntil: Long = Long.MAX_VALUE,
    onDecoding: (PacketHandle, StreamInfo) -> Unit = { _, _ -> },
    onFrame: suspend (Frame) -> Unit,
    onPacket: suspend (PacketHandle, StreamInfo) -> Unit,
)

/**
 * Ends a [demux] from inside one of its callbacks, which has everything it needs: the end of a trim
 * window, or the frame it looked for. [demux] catches it, so it never reaches the caller.
 */
internal class StopDemux(
    /** Whether the decoders give what they still hold first, because one of them can lag behind the read (#416). */
    val drainsDecoders: Boolean = false,
) : Throwable()

/**
 * [MediaSource.seekMicros], or a return to the first byte when the stream has no way to seek by time,
 * as raw H.264 has none (#362). Answers whether it landed by time. It lands on a keyframe of the stream [reference], and -1 leaves
 * the choice of that to FFmpeg.
 */
internal expect fun MediaSource.seekOrRewindMicros(micros: Long, reference: Int = -1): Boolean

/** Has FFmpeg work out the presentation times that the container leaves out (#396), for every packet read from now on. */
internal expect fun MediaSource.fillTimes()

/** The streams whose decoder refused something as damaged so far. */
internal expect val MediaSource.refusedStreams: Set<Int>

/** What the sound said at the first byte about how its channels lie, or null while no seek has left that place. See [readSoundLayouts]. */
internal expect var MediaSource.soundLayouts: LatestSoundLayouts?

/**
 * Reads on until [isDone], which gets each packet with its stream, or to the end of the input. The next reads give these packets
 * again, so that a run learns what the streams are of an input that cannot seek.
 */
internal expect suspend fun MediaSource.lookAhead(isDone: (PacketHandle, StreamInfo) -> Boolean)

/** Notes [packet] of [stream], which the decoder does not get. */
internal fun ClearStart.leaveOut(source: MediaSource, packet: PacketHandle, stream: StreamInfo) {
    fun micros(at: Long): Long? = if (at == FrameInfo.NOPTS) null else source.toRelativeMicros(at, stream.timeBase)
    leaveOut(shows = micros(packet.pts) ?: micros(packet.dts), decodes = micros(packet.dts))
}

/** [timestamp] in microseconds from the start of the content, which [MediaSource.startTimeMicros] names. */
internal fun MediaSource.toRelativeMicros(timestamp: Long, timeBase: Rational): Long =
    rescaleQ(timestamp, timeBase, Rational.Microseconds) - startTimeMicros

/**
 * Seek for a pipeline that will decode forward to the exact target.
 *
 * [MediaSource.seekMicros] asks libavformat for the keyframe at or before the target, but that is a
 * preference, not a guarantee. Indexless containers (MPEG-TS above all) resolve a seek by
 * binary-searching byte positions, so the demuxer can return a position slightly past the
 * keyframe it aimed at. The video decoder cannot output anything until it sees the next IDR,
 * so it then silently starts a whole GOP late. Landing early costs a few discarded frames.
 * Landing late is unrecoverable, because nothing downstream can rewind.
 *
 * So aim early by [decodeSeekBackoffMicros] for [stream], which is nothing when the C seek
 * checks that stream's landing itself, and let the caller's existing decode-and-discard loop
 * move forward to the frame it actually wants. [prerollMicros] earlier still, the sound that goes
 * along with a picture has what it needs for its full level at the target (#584). Callers that stream-copy instead of decoding
 * ([Remuxer]) must not use this, because for them the extra pre-roll would appear in the output
 * as real content.
 */
internal suspend fun MediaSource.seekForDecode(micros: Long, inputName: String, stream: StreamInfo?, prerollMicros: Long): Boolean =
    seekToCut(micros, inputName, emptyList(), (micros - prerollMicros - decodeSeekBackoffMicros(streams, stream)).coerceAtLeast(0L)) != null

/**
 * An owned copy that presents at [pts], counted in [timeBase], for a frame a constant-rate output
 * shows at a tick of its own. The pixels are shared, as with [Frame.copy].
 */
internal expect fun Frame.copyAt(pts: Long, timeBase: Rational): Frame

/**
 * Whether a copy of these streams takes pictures. AVI and MPEG-PS state no presentation time for a
 * B-frame's reference, and most output formats refuse a packet without one (#396).
 */
internal val List<StreamInfo>.copiesPictures: Boolean
    get() = any { it.type == MediaType.Video && !it.disposition.attachedPicture }

/** Where the content ends on the clock of this source, cut at [endMicros] from its start, or null when nothing says it. */
internal fun MediaSource.contentEndMicros(endMicros: Long): Long? =
    minOf(endMicros, durationMicros ?: Long.MAX_VALUE).takeIf { it != Long.MAX_VALUE }?.plus(startTimeMicros)
