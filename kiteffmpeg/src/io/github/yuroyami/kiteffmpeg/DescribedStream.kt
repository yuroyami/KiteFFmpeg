package io.github.yuroyami.kiteffmpeg

/*
 * Streams that no demuxer read. An app that holds compressed packets describes their stream itself,
 * and the three backends hand the description to FFmpeg in one form (#530).
 */

/**
 * The stream that a caller describes for [StreamDecoder.open] and [MediaSink.addPacketStream]. Its type
 * is the one whose details are given, and a stream with neither is a subtitle stream.
 */
internal fun describedStream(
    codec: CodecId,
    codecExtradata: ByteArray?,
    video: VideoStreamInfo?,
    audio: AudioStreamInfo?,
    timeBase: Rational,
    streamIndex: Int,
): StreamInfo {
    requirePacketClock(timeBase, streamIndex)
    if (video != null && audio != null) refuse("A stream of packets has video details or audio details, not both.")
    return StreamInfo(
        index = streamIndex,
        type = if (video != null) MediaType.Video else if (audio != null) MediaType.Audio else MediaType.Subtitle,
        codec = codec,
        timeBase = timeBase,
        durationMicros = null,
        bitrateBps = null,
        video = video,
        audio = audio,
        // A copy, so that a later write to the caller's array changes nothing here.
        codecExtradata = codecExtradata?.takeIf { it.isNotEmpty() }?.copyOf(),
    )
}

/** Refuses what no packet can carry: a time base that is not positive, and a negative stream number. */
internal fun requirePacketClock(timeBase: Rational, streamIndex: Int) {
    if (timeBase.num <= 0 || timeBase.den <= 0) refuse("The time base of a packet must be positive, not ${timeBase.num}/${timeBase.den}.")
    if (streamIndex < 0) refuse("The stream index of a packet cannot be negative, got $streamIndex.")
}

/** Refuses what [Packet.of] cannot make a packet of. */
internal fun requirePacketParts(bytes: ByteArray, timeBase: Rational, duration: Long, streamIndex: Int) {
    requirePacketClock(timeBase, streamIndex)
    if (bytes.isEmpty()) refuse("A packet needs at least one byte.")
    if (duration < 0) refuse("The duration of a packet cannot be negative, got $duration.")
}

/** Refuses a packet whose times count on another clock than its described stream. FFmpeg would take them as they are. */
@OptIn(KiteFFmpegLowLevelApi::class)
internal fun requirePacketTimeBase(packet: Packet?, described: Rational?) {
    val own = packet?.timeBase ?: return
    if (described == null || own == described) return
    refuse("This packet has the time base ${own.num}/${own.den} and its stream has ${described.num}/${described.den}. Make both with the same one.")
}

private fun refuse(message: String): Nothing = throw FFmpegException(FFmpegError.InvalidArgument(0, message))

/** What FFmpeg says no to is what the caller described, so the answer names it. */
internal fun refusedDescription(stream: StreamInfo, code: Int): FFmpegException = FFmpegException(
    FFmpegError.InvalidArgument(
        code,
        "FFmpeg refused the description of a ${stream.type.name.lowercase()} stream of ${stream.codec.name}. A video codec " +
            "needs a VideoStreamInfo with a picture size, and an audio codec an AudioStreamInfo with a sample rate and a channel count.",
    ),
)

/** The places of `KC_FACTS` in `kitecodec_helpers.h`. */
private const val DESCRIBED_FACTS = 16

/**
 * What the C layer takes as the facts of this stream, in the order of its `KC_FACT_` places. [pixelFormat] and
 * [sampleFormat] answer FFmpeg's numbers, negative for a format that it does not know.
 */
internal fun StreamInfo.describedFacts(pixelFormat: (PixelFormat) -> Int, sampleFormat: (SampleFormat) -> Int): IntArray {
    val facts = IntArray(DESCRIBED_FACTS)
    video?.let { video ->
        val color = video.statedColor().encoderValues()
        facts[0] = video.width
        facts[1] = video.height
        facts[2] = pixelFormat(video.pixelFormat).coerceAtLeast(-1) + 1
        facts[3] = color[0]
        facts[4] = color[1]
        facts[5] = color[2] + 1
        facts[6] = color[3]
        facts[7] = color[4]
        facts[13] = when (video.fieldOrder) {
            FieldOrder.Unknown -> 0
            FieldOrder.Progressive -> 1
            FieldOrder.TopFirst -> 2
            FieldOrder.BottomFirst -> 3
        }
        facts[14] = video.sampleAspectRatio.num
        facts[15] = video.sampleAspectRatio.den
    }
    audio?.let { audio ->
        val mask = audio.channelLayoutMask ?: 0L
        facts[8] = audio.sampleRate
        facts[9] = audio.channels
        facts[10] = sampleFormat(audio.sampleFormat).coerceAtLeast(-1) + 1
        facts[11] = mask.toInt()
        facts[12] = (mask ushr 32).toInt()
    }
    return facts
}

/**
 * The colour of these pictures without what [ColorInfo.guessFor] put there, which a reader of the output guesses
 * too. A tag would make a fact of it.
 */
private fun VideoStreamInfo.statedColor(): ColorInfo {
    val guess = ColorInfo.guessFor(width, height)
    return color.copy(
        matrix = if (!color.matrixSpecified && color.matrix == guess.matrix) ColorMatrix.Unspecified else color.matrix,
        primaries = if (!color.primariesSpecified && color.primaries == guess.primaries) ColorPrimaries.Unspecified else color.primaries,
        transfer = if (!color.transferSpecified && color.transfer == guess.transfer) ColorTransfer.Unspecified else color.transfer,
    )
}
