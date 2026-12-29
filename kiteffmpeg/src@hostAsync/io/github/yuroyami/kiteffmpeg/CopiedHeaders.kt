package io.github.yuroyami.kiteffmpeg

/*
 * Copies of a track whose codec headers change inside. A copy can start behind the change, so the first packet that it keeps
 * says what the output is. And sound has no place in its packets for headers, as the pictures of H.264 have.
 */

/**
 * This stream as it is from [packet] on, which states the codec [headers]. FFmpeg describes a track by its first headers only, so the
 * size of the pictures and the shape of the sound come from decoding that one packet. They stay as they were when it does not decode.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
internal fun StreamInfo.startingWith(packet: PacketHandle, headers: ByteArray): StreamInfo {
    val shown = try {
        StreamDecoder.open(codec, headers, video, audio, timeBase, index, threadCount = 1).use { decoder ->
            Packet.of(packet.bytes(), timeBase, packet.pts, packet.dts, isKeyframe = true, streamIndex = index).use(decoder::send)
            val first = decoder.receive() ?: run {
                decoder.send(null)
                decoder.receive()
            }
            first?.use { it.info }
        }
    } catch (_: FFmpegException) {
        null
    }
    return copy(
        codecExtradata = headers,
        video = if (shown == null || shown.width <= 0) video else video?.copy(
            width = shown.width, height = shown.height, pixelFormat = shown.pixelFormat, color = shown.color,
            sampleAspectRatio = shown.sampleAspectRatio, fieldOrder = shown.fieldOrder,
        ),
        audio = if (shown == null || shown.channelCount <= 0) audio else audio?.copy(
            sampleRate = shown.sampleRate, channels = shown.channelCount, channelLayoutMask = shown.channelLayoutMask,
        ),
    )
}

/**
 * Puts the headers that count for each packet of a sound on that packet, once they changed. FFmpeg says them with one packet only, and a
 * cut can leave that one out. [SoundHeaders] takes off what the output knows already.
 */
internal class LatestSoundHeaders {
    private val latest = HashMap<Int, ByteArray>()

    fun remind(packet: PacketHandle, stream: StreamInfo) {
        if (!SoundHeaders.follows(stream.codec)) return
        val stated = packet.statedHeaders
        if (stated != null) latest[stream.index] = stated else latest[stream.index]?.let { check0(packet.setHeaders(it), "the headers of the sound") }
    }
}

/** Whether this is AAC whose packets have the headers of ADTS, as in MPEG-TS and in a raw `.aac` file. */
internal val StreamInfo.isAdts: Boolean get() = codec == CodecId.Aac && codecExtradata?.isNotEmpty() != true

/**
 * Puts on the first packet of a copy what the sound said about how its channels lie. The headers of ADTS have no number for a layout
 * such as 5.1(side), so the sound says it, and FFmpeg writes that into the first packet of an MPEG-TS alone. A cut can leave it out.
 */
internal class LatestSoundLayouts {
    private val latest = HashMap<Int, ByteArray>()

    /** Reads [packet], which the copy may leave out. */
    fun note(packet: PacketHandle, stream: StreamInfo) {
        if (stream.isAdts) AdtsFrame.of(packet.bytes())?.layout?.let { latest[stream.index] = it }
    }

    /** Completes [packet], the first one of [stream] that stays. */
    fun complete(packet: PacketHandle, stream: StreamInfo) {
        val layout = latest[stream.index] ?: return
        AdtsFrame.withLayout(packet.bytes(), layout)?.let { replaceData(packet, it, "a sound with its layout") }
    }
}

/**
 * Reads what the first packets say about how the channels of an ADTS lie, for a run that seeks behind them. FFmpeg read them for its
 * analysis and still has them, so this reads nothing more. Mono and stereo have a number in every header.
 */
internal suspend fun MediaSource.readSoundLayouts() {
    if (soundLayouts != null) return
    val layouts = LatestSoundLayouts().also { soundLayouts = it }
    val asked = streams.filter { it.isAdts && (it.audio?.channels ?: 0) > 2 }.mapTo(HashSet()) { it.index }
    if (asked.isEmpty() || !isSeekable) return
    var packets = 0
    var bytes = 0L
    lookAhead { packet, stream ->
        bytes += packet.size
        if (asked.remove(stream.index)) layouts.note(packet, stream)
        asked.isEmpty() || ++packets >= HeldUntilReached.MAX_HELD || bytes >= HeldUntilReached.MAX_HELD_BYTES
    }
}

/** Where an output keeps headers of sound that change inside its stream. */
internal enum class SoundPlace {
    /** Beside the packets: another sample entry of MP4, or another sequence header of FLV. */
    Beside,

    /** In each packet of MPEG-TS, in front of the sound, as ADTS. */
    InPackets,

    /** The same, in a raw `.aac` file, whose muxer writes ADTS itself. */
    ByMuxer,

    /** Nowhere, because the output states them once at its start. */
    Nowhere;

    companion object {
        /** The place in the container [format] with these [options]. [keepsHeaders] is true for an MP4 whose index comes last. */
        fun of(format: String, options: Map<String, String>, keepsHeaders: Boolean): SoundPlace = when {
            format == "adts" -> ByMuxer
            format == "mpegts" -> if ("latm" in options["mpegts_flags"].orEmpty()) Nowhere else InPackets
            format == "flv" || keepsHeaders -> Beside
            else -> Nowhere
        }
    }
}

/** Follows the headers of copied sound whose packets need the right ones, through all the clips of one output stream. */
internal class SoundHeaders private constructor(private val codec: CodecId, private var written: ByteArray, private val place: SoundPlace, private val format: String) {
    /** The headers that count for the latest packet. */
    private var current = written

    /** Says that the output starts with [headers]. */
    fun startsWith(headers: ByteArray) {
        written = headers
        current = headers
    }

    /** What the output starts with, for a clip that does not say its own. */
    val first: ByteArray get() = written

    /**
     * What the header of ADTS in [packet] says, or null when the output needs no word about it: its packets keep that header, or this
     * is the first one. [isTakenOff] is true where the copy takes the header off, and not FFmpeg.
     */
    fun readAdts(packet: PacketHandle, isTakenOff: Boolean): ByteArray? {
        if (!isTakenOff && (place == SoundPlace.InPackets || place == SoundPlace.ByMuxer)) return null
        val config = AdtsFrame.of(packet.bytes())?.config ?: return null
        if (written.isNotEmpty()) return config
        startsWith(config)
        return null
    }

    /**
     * Takes the headers [stated] of [packet], or null when it states none, and puts them where the output keeps them. Answers a new
     * payload for the packet, or null when it keeps its own. [forget] takes the headers off the stream of the output, which makes the
     * `.aac` muxer read those of the packet. Headers that are [fromAdts] cannot speak of a high band. Fails with
     * [FFmpegError.Unsupported] when the output cannot say that they change.
     */
    fun put(packet: PacketHandle, stated: ByteArray?, fromAdts: Boolean, forget: () -> Unit): ByteArray? {
        if (stated != null) {
            if (areSame(stated, current, fromAdts)) {
                check0(packet.setHeaders(ByteArray(0)), "the headers of the sound")
            } else {
                if (place == SoundPlace.Nowhere) refuse("$format states the headers of its sound once")
                if (place != SoundPlace.Beside) {
                    val _ = requireAdts(stated)
                }
                if (place == SoundPlace.ByMuxer) forget()
                if (place != SoundPlace.InPackets) check0(packet.setHeaders(stated), "the headers of the sound")
                current = stated
            }
        }
        if (place != SoundPlace.InPackets || areSame(current, written)) return null
        return requireAdts(current).inFrontOf(packet.bytes()) ?: refuse("a packet is too long for ADTS")
    }

    private fun requireAdts(headers: ByteArray): AacHeaders =
        AacHeaders.of(headers)?.takeIf { it.fitsAdts } ?: refuse("$format has no way to say the new ones")

    private fun refuse(why: String): Nothing = throw FFmpegException(
        FFmpegError.Unsupported(0, "The ${codec.name} of the source changes its headers inside the copied part, and $why. Copy it into MP4, or encode it"),
    )

    private fun areSame(one: ByteArray, other: ByteArray, fromAdts: Boolean = false): Boolean {
        if (one.contentEquals(other)) return true
        if (codec != CodecId.Aac) return sharedHeaders(codec, one).contentEquals(sharedHeaders(codec, other))
        return AacHeaders.of(one)?.decodesLike(AacHeaders.of(other), fromAdts) == true
    }

    companion object {
        /** Whether packets of [codec] mean something else behind other headers. */
        fun follows(codec: CodecId): Boolean = codec == CodecId.Aac || codec == CodecId("alac")

        /** What follows the sound of [stream] into [format], or null for a stream whose packets say enough themselves. */
        fun of(stream: StreamInfo, format: String, options: Map<String, String>, keepsHeaders: Boolean): SoundHeaders? {
            if (!follows(stream.codec)) return null
            return SoundHeaders(stream.codec, stream.codecExtradata ?: ByteArray(0), SoundPlace.of(format, options, keepsHeaders), format)
        }
    }
}

/** What an AudioSpecificConfig says (ISO/IEC 14496-3, 1.6.2.1). */
internal class AacHeaders private constructor(
    private val type: Int,
    private val rate: Int,
    private val channels: Int,
    /** Whether the high band is coded apart, or null when that is not said. */
    private val hasHighBand: Boolean?,
    /** Three bits: a short frame, a core coder and an extension. */
    private val flags: Int,
) {
    /** Whether the header of ADTS can say all of this. */
    val fitsAdts: Boolean get() = type in 1..4 && AdtsFrame.RATES.indexOf(rate) >= 0 && channels in 1..7 && flags == 0

    /** False also when the sound itself says how its channels lie, because that is not read here. */
    fun decodesLike(other: AacHeaders?, ignoresHighBand: Boolean): Boolean =
        other != null && channels != 0 && type == other.type && rate == other.rate && channels == other.channels && flags == other.flags &&
            (ignoresHighBand || hasHighBand == other.hasHighBand)

    /** [sound] behind a header of ADTS, or null when it is too long for one. */
    fun inFrontOf(sound: ByteArray): ByteArray? {
        val size = sound.size + ADTS_BYTES
        if (size > MOST_ADTS_BYTES) return null
        val header = byteArrayOf(
            0xFF.toByte(),
            0xF1.toByte(),
            ((type - 1 shl 6) or (AdtsFrame.RATES.indexOf(rate) shl 2) or (channels shr 2)).toByte(),
            ((channels and 3 shl 6) or (size shr 11)).toByte(),
            (size shr 3).toByte(),
            ((size and 7 shl 5) or 0x1F).toByte(),
            0xFC.toByte(),
        )
        return header + sound
    }

    companion object {
        private const val ADTS_BYTES = 7
        private const val MOST_ADTS_BYTES = 0x1FFF
        private const val HIGH_BAND = 5
        private const val HIGH_BAND_STEREO = 29
        private const val EXTENSION_MARK = 0x2B7L

        /** Reads [config], or answers null when it is cut off. */
        fun of(config: ByteArray): AacHeaders? = try {
            read(BitReader(config))
        } catch (_: PartsDiffer) {
            null
        }

        private fun read(reader: BitReader): AacHeaders {
            fun type(): Int = reader.bits(5).toInt().let { if (it == 31) 32 + reader.bits(6).toInt() else it }
            fun rate(): Int = reader.bits(4).toInt().let { if (it == 15) reader.bits(24).toInt() else AdtsFrame.RATES.getOrElse(it) { 0 } }
            var type = type()
            val rate = rate()
            val channels = reader.bits(4).toInt()
            var hasHighBand: Boolean? = if (type == HIGH_BAND || type == HIGH_BAND_STEREO) true else null
            if (hasHighBand == true) {
                rate()
                type = type()
            }
            val flags = reader.bits(3).toInt()
            // A layout of its own stands between here and the mark.
            if (hasHighBand == null && channels != 0 && reader.size - reader.at >= 17 && reader.bits(11) == EXTENSION_MARK && type() == HIGH_BAND) hasHighBand = reader.flag()
            return AacHeaders(type, rate, channels, hasHighBand, flags)
        }
    }
}
