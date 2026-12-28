package io.github.yuroyami.kiteffmpeg

/*
 * The backend half of a MediaSink: FFmpeg's own calls and nothing that decides anything, as
 * FilterBackend is for a FilterGraph. The JVM and Android implement it over their JNI handles, and
 * native over its pointers. The sink, its encoders and its copied streams stand on it.
 *
 * A call that answers an Int answers FFmpeg's return code, negative for a failure. Every other call
 * throws an FFmpegException when FFmpeg refuses.
 */

/** One output container. The sink makes every call under its mux lock. */
internal interface MuxerBackend {
    /** FFmpeg's name of the container format, such as `matroska`. */
    val name: String

    /** True for a muxer that opens its files itself, such as `hls`, or writes none, such as `null`. */
    val opensItsFiles: Boolean

    /** True for a container that wants its encoders' parameter sets in the header. */
    val wantsGlobalHeader: Boolean

    /**
     * How much a stream's decode time has to grow from one packet to the next: 1 unit of its time
     * base, 0 when equal times are taken, and -1 for a container that keeps no times.
     */
    val dtsStep: Int

    fun setOption(key: String, value: String): Int

    /** Sets a tag of the file that [ffmpegTagPairs] repaired, or removes it with null. */
    fun setMetadata(key: String, value: String?): Int

    /** Whether the open output can go back to what it has written. False before the header, which opens a file. */
    val canSeek: Boolean

    /** Repairs the tags of [chapter] with [ffmpegTagPairs]. */
    fun addChapter(chapter: Chapter): Int

    /** A configurable encoder of the FFmpeg name [encoder], or null when the build has none. */
    fun newEncoder(encoder: String): EncoderContext?

    /** A new stream in the container. FFmpeg cannot take one back out. */
    fun newStream(): MuxerStream

    /**
     * Makes [interrupt] end an open, a write or a close of the output that waits for its receiver. Before
     * the header, and at most once.
     */
    fun stopOn(interrupt: OpenInterrupt)

    /** Writes the header. It opens the output file first when there is one, and keeps the old file when it fails. */
    fun writeHeader(): Int

    /** The stream at [index] as an open of the output would list it. */
    fun readStream(index: Int): StreamInfo

    /** Writes [packet] and takes its payload. */
    fun writePacket(packet: PacketHandle): Int
    fun writeTrailer(): Int

    /** The first error that a file of [allocateStreamMuxer] met, or 0. FFmpeg drops the one of a close. */
    val filesError: Int

    /** How many bytes the output has, or -1 when it cannot tell. Behind the trailer. */
    val size: Long

    /** Closes the output and frees the container with its streams. Called once. */
    fun free(): Int
}

/** One stream of a [MuxerBackend]. */
internal interface MuxerStream {
    val index: Int

    /** The time base of the stream's packets, read fresh, because writing the header can change it. */
    var timeBase: Rational

    fun setSampleAspectRatio(ratio: Rational): Int
    fun setFrameRate(rate: Rational): Int

    /** Takes a tag that [ffmpegTagPairs] repaired. */
    fun setTag(key: String, value: String): Int

    /** Sets what the stream is for, as [Disposition.bits]. */
    fun setDisposition(bits: Int): Int

    /** Sets the number that the container gives the stream, as [StreamInfo.containerId]. */
    fun setContainerId(id: Int)

    /** Declares the field order of [picture], the first one of the stream. */
    fun setFieldOrder(picture: Frame): Int

    /** Describes the stream as what the opened [encoder] writes. */
    fun takeParameters(encoder: EncoderContext): Int

    /** Describes the stream as what comes out of [filter]. */
    fun takeParameters(filter: PacketFilter): Int

    /** Describes the stream as [other] is, with its tags, its disposition flags, its pixel shape and its rates. */
    fun describeAs(other: MuxerStream): Int

    /** Describes the stream as a copy of [source]. */
    fun copyParameters(source: SourceStream): Int

    /** Describes the stream as [described], which no demuxer read. */
    fun describe(described: StreamInfo): Int

    /** As [SourceStream.openPacketParser], for a stream that is described already. */
    fun openPacketParser(): PacketParser?

    /** The configuration of the codec, or null when nothing states it. */
    val codecHeaders: ByteArray?

    /** Replaces the configuration of the codec with [headers]. */
    fun setCodecHeaders(headers: ByteArray): Int

    /** Says how many samples at the start are the encoder's own. Matroska has its players leave out as many. */
    fun setInitialPadding(samples: Int): Int

    /** Copies the tags, the disposition flags, the pixel shape and the frame rates of [source]. */
    fun copyIdentity(source: SourceStream): Int
    fun copyDisplayMatrix(source: SourceStream): Int

    /** Describes the stream as a cover picture, whose one packet holds the image file. */
    fun describeCover(image: CoverImage): Int

    /** Describes the stream as an attached file, which it keeps a copy of. It gets no packet. */
    fun describeAttachment(name: String, mimeType: String, bytes: ByteArray): Int

    /** How many samples an audio packet of [bytes] bytes holds, or 0 when its codec does not say. */
    fun audioSamplesIn(bytes: Int): Int

    /** A converter from the text subtitle [stream] of [source] into [codec], which describes this stream too. */
    fun openSubtitleConverter(source: MediaSource, stream: StreamInfo, codec: CodecId, characterSet: String?): SubtitleConverter

    /** Lets go of the stream, which stays in the container. */
    fun release()
}

/** What writes a stream's packets once the output's origin is decided. The sink calls [write] under its mux lock. */
internal fun interface HeldPacketWriter {
    /** Moves [packet] onto the output's timeline and writes it. The packet stays the caller's. */
    fun write(packet: PacketHandle)
}

/** One encoder: configured, then opened once, then fed. */
internal interface EncoderContext {
    /** The sample format the encoder lists first, or null when it lists none. */
    val firstSampleFormat: SampleFormat?

    fun setVideo(width: Int, height: Int, format: PixelFormat, frameRate: Rational, bitrateBps: Long, keyframeInterval: Int)
    fun setAudio(sampleRate: Int, format: SampleFormat, channels: Int, bitrateBps: Long)

    /** Sets the colour from FFmpeg's numbers, in the order of [ColorInfo.encoderValues]. */
    fun setColor(values: IntArray): Int
    fun setSampleAspectRatio(ratio: Rational): Int

    /** Adds the mastering display that [MasteringDisplay.toInts] made. */
    fun addMasteringDisplay(values: IntArray, flags: Int): Int
    fun addContentLight(light: ContentLightLevel): Int
    fun setChannelLayout(mask: Long): Int
    fun setOption(key: String, value: String): Int

    /** Makes the encoder take VideoToolbox frames whose pixels are in [format]. */
    fun useVideoToolboxFrames(format: PixelFormat): Int

    /** Makes the encoder run on the [device] of the type [hardware], or fails with [FFmpegError.Unsupported]. */
    fun useDevice(hardware: HardwareAccel, device: String)

    /** Makes the encoder take the frames of [frames]. */
    fun useFrames(frames: DeviceFrames)
    fun setGlobalHeader()
    fun open(): Int

    // What the opened encoder settled on, which can differ from what it was asked for.
    val timeBase: Rational
    val width: Int
    val height: Int
    val pixelFormat: PixelFormat
    val frameSize: Int
    val sampleRate: Int
    val channels: Int

    /** The channel layout's mask, or 0 when it has none. */
    val channelLayoutMask: Long

    /** Sends [frame], to be written as a keyframe when [keyframe] says so, or the end of the input when it is null. [frame] stays the caller's. */
    fun send(frame: Frame?, keyframe: Boolean): Int

    /** Gives the open encoder another bit rate, which only some encoders follow. FFmpeg's return code. */
    fun changeBitrate(bitrateBps: Long): Int

    /** What a first pass wrote since the last packet, or null when there is nothing. */
    val passStatistics: String?

    /** Gives an encoder that is not open yet what its first pass wrote. */
    fun setPassStatistics(statistics: String): Int

    /** Fills [packet] with the next packet the encoder has. */
    fun receive(packet: PacketHandle): Int

    /** Whether the encoder takes [frame] as it is: the pixel format is its own, and so is every colour tag both declare. */
    fun suits(frame: Frame): Boolean

    /** [frame] in the encoder's pixel format, matrix and range, as a frame the caller closes. Throws when it cannot be converted. */
    fun converted(frame: Frame): Frame

    fun free()
}

/** A text subtitle decoder and an encoder behind it. */
internal interface SubtitleConverter : AutoCloseable {
    /**
     * What FFmpeg's helper `ffkmp_subtitle_converter_convert` answers: [SUBTITLE_CONVERTED] when
     * [output] now holds the subtitle that [packet] completed, 0 when it completed none, and
     * [SUBTITLE_DAMAGED] when it is damaged. A null [packet] asks for what the decoder still holds.
     */
    fun convert(packet: PacketHandle?, output: PacketHandle): Int
}

internal const val SUBTITLE_CONVERTED = 1

/** `KC_SUBTITLE_DAMAGED` of `kitecodec_helpers.h`. */
internal const val SUBTITLE_DAMAGED = 2

/** One stream of an input, as a [MuxerStream] copies from it. It lives as long as [withStream]'s block. */
internal expect class SourceStream

/** The frame rate that FFmpeg's command line would take for this stream, or null when nothing says it. */
internal expect val SourceStream.guessedFrameRate: Rational?

/** The shape of a pixel that the container or else the codec states, or null when nothing says it. */
internal expect val SourceStream.pixelShape: Rational?

/** What the audio encoder [name] takes. Anything, when this build has none of that name. */
internal expect fun audioEncoderTakes(name: String): AudioEncoderTakes

/** True for the text track in which an MP4 or a MOV file repeats its chapters. */
internal expect val SourceStream.isChapterText: Boolean

/** Runs [block] with [stream] of this source, which stays open until [block] ends. */
internal expect fun <T> MediaSource.withStream(stream: StreamInfo, block: (SourceStream) -> T): T

/** How many bytes the input has, or null when it does not say. */
internal expect fun MediaSource.sizeInBytes(): Long?

/** The tags that [from] has now, as the caller's [TagDecoder] reads them, or null when this source has none. */
internal expect fun MediaSource.decodedTags(from: SourceStream): Map<String, String>?

/** The image file of a cover picture, or null when this stream is none. */
internal expect fun SourceStream.coverBytes(): ByteArray?

/** How many pictures at most decode ahead of one that shows before them, as far as the stream info read. */
internal expect val SourceStream.videoDelay: Int

/** A reader of what this stream's packets say and its container does not, or null when FFmpeg has none for the codec. */
internal expect fun SourceStream.openPacketParser(): PacketParser?

/** The bitstream filter [name] for this stream's packets, whose times count in [timeBase], or for those of the filter [after]. */
internal expect fun SourceStream.openPacketFilter(name: String, options: String, timeBase: Rational, after: PacketFilter?): PacketFilter

/** FFmpeg's parser of one stream. It reads the packets in the order they decode, and changes none. */
internal interface PacketParser : AutoCloseable {
    fun read(packet: PacketHandle): PacketFacts
}

/** What a [PacketParser] read from one packet. */
internal class PacketFacts(
    /** The place of the packet's picture among the pictures shown since a keyframe began the count, with gaps, or null. */
    val order: Int?,
    /** How many samples an audio packet holds, or 0 when it does not say. */
    val samples: Int,
) {
    companion object {
        /** From the numbers of the C helper, where the least Int is `KC_NO_PICTURE_ORDER`. */
        fun of(order: Int, samples: Int): PacketFacts = PacketFacts(order.takeIf { it != Int.MIN_VALUE }, samples)
    }
}

/** The path this source reads, or null for a byte source. */
internal expect val MediaSource.path: String?

/** Treats damaged data that this source gave as [MediaSource.corruptData] says: counts it, or throws. */
internal expect fun MediaSource.noteDamage()

/** What FFmpeg's helper `ffkmp_muxer_holds` answers, which [muxerHolds] reads. */
internal expect fun muxerAnswer(format: String, codec: CodecId): Int

/**
 * Whether the container that FFmpeg names [format] can hold a stream of [codec], or null when FFmpeg
 * does not say. Fails with [FFmpegError.MuxerNotFound] when this build has no such muxer.
 */
internal fun muxerHolds(format: String, codec: CodecId): Boolean? = when (val answer = muxerAnswer(format, codec)) {
    0 -> false
    1 -> true
    MUXER_DOES_NOT_SAY -> null
    else -> throw FFmpegException(avError(answer))
}

/** `KC_MUXER_DOES_NOT_SAY` of `kitecodec_helpers.h`. */
private const val MUXER_DOES_NOT_SAY = 2

/** A container of [format], or of the extension of [path], that writes a file. Nothing is opened yet. */
internal expect fun allocateMuxer(path: String, format: String?): MuxerBackend

/** A container of [format] that writes into [sink]. */
internal expect fun allocateMuxer(sink: ByteSinkBridge, format: String): MuxerBackend

/** A container of [format] that writes many files: the first one at [path], or into [files], which knows them by name. */
internal expect fun allocateStreamMuxer(path: String, format: String, files: FileSinkBridge?): MuxerBackend

/** [packet] as one that the caller owns, whose times count in [timeBase]. */
@KiteFFmpegLowLevelApi
internal expect fun ownedPacket(packet: PacketHandle, timeBase: Rational): Packet

/** Restamps [frame] with [pts] on its encoder's time base. */
internal expect fun stampFrame(frame: Frame, pts: Long)

/** Runs [block] while a close of this frame waits. Throws when the frame is closed already. */
internal expect fun <R> Frame.leased(block: () -> R): R

/** Runs [block] with the payload of this packet, which a close waits for. Throws when it is closed. */
@KiteFFmpegLowLevelApi
internal expect fun <R> Packet.withHandle(block: (PacketHandle) -> R): R
