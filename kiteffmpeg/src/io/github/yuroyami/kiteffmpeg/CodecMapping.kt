package io.github.yuroyami.kiteffmpeg

/** The lookups the format and implementation mapping needs, over FFmpeg's own tables. */
internal interface CodecLookups {
    /** The codec id of format [name], or 0 when FFmpeg has no such format. */
    fun formatId(name: String): Int

    /** The format name of codec id [id]. */
    fun formatName(id: Int): String

    /** The codec id encoder [name] writes, or null when this build has no such encoder. */
    fun encoderFormat(name: String): Int?

    /** The codec id decoder [name] reads, or null when this build has no such decoder. */
    fun decoderFormat(name: String): Int?

    /** The name of the encoder FFmpeg picks for codec id [id], or null when there is none. */
    fun defaultEncoder(id: Int): String?

    /** The name of the decoder FFmpeg picks for codec id [id], or null when there is none. */
    fun defaultDecoder(id: Int): String?

    /** Every encoder name this build links. */
    fun encoderNames(): List<String>

    /** Every decoder name this build links. */
    fun decoderNames(): List<String>

    /** Whether decoder [name] of this build takes a device of [type]. */
    fun attaches(name: String, type: String): Boolean

    /** The driver's answer for codec id [id], a KC_HW_DECODE_* value, or a negative AVERROR. */
    fun decodeSupport(id: Int, type: String, width: Int, height: Int, profile: String?): Int
}

/** This backend's lookups. */
internal expect val codecLookups: CodecLookups

internal fun CodecLookups.codecOf(encoder: EncoderId): CodecId? =
    encoderFormat(encoder.name)?.let { CodecId(formatName(it)) }

internal fun CodecLookups.codecOf(decoder: DecoderId): CodecId? =
    decoderFormat(decoder.name)?.let { CodecId(formatName(it)) }

internal fun CodecLookups.encodersFor(codec: CodecId): List<EncoderId> {
    val id = formatId(codec.name).takeIf { it != 0 } ?: return emptyList()
    val preferred = defaultEncoder(id) ?: return emptyList()
    return (listOf(preferred) + encoderNames().filter { it != preferred && encoderFormat(it) == id }).map(::EncoderId)
}

internal fun CodecLookups.encodersFor(profile: AacProfile): List<EncoderId> =
    encodersFor(CodecId.Aac).filter { profile in AAC_ENCODER_PROFILES[it.name].orEmpty() }

internal fun CodecLookups.decodersFor(codec: CodecId): List<DecoderId> {
    val id = formatId(codec.name).takeIf { it != 0 } ?: return emptyList()
    val preferred = defaultDecoder(id) ?: return emptyList()
    return (listOf(preferred) + decoderNames().filter { it != preferred && decoderFormat(it) == id }).map(::DecoderId)
}

/** Every device type that KiteFFmpeg attaches. */
internal val ATTACHABLE_HARDWARE: List<HardwareAccel> =
    listOf(HardwareAccel.VideoToolbox, HardwareAccel.D3d11va, HardwareAccel.Cuda, HardwareAccel.Vaapi)

internal fun CodecLookups.accelsFor(decoder: DecoderId): List<HardwareAccel> =
    ATTACHABLE_HARDWARE.filter { attaches(decoder.name, it.name) }

internal fun CodecLookups.decodeSupport(
    codec: CodecId,
    accel: HardwareAccel,
    width: Int,
    height: Int,
    profile: String?,
): HardwareSupport {
    if (width <= 0 || height <= 0) {
        throw FFmpegException(FFmpegError.InvalidArgument(0, "The size of a picture must be positive, and is ${width}x$height."))
    }
    val id = formatId(codec.name)
    if (id == 0) return HardwareSupport.No
    val answer = decodeSupport(id, accel.name, width, height, profile)
    return when {
        answer < 0 -> throw FFmpegException(FFmpegError.fromCode(answer, "asking ${accel.name} about ${codec.name}"))
        // KC_HW_DECODE_NO and KC_HW_DECODE_YES.
        answer == 0 -> HardwareSupport.No
        answer == 1 -> HardwareSupport.Yes
        else -> HardwareSupport.Unknown
    }
}

/**
 * The name of the encoder an encoder spec opens for [codec]: [encoder] when it writes that format,
 * or FFmpeg's default encoder for the format when [encoder] is null.
 *
 * @throws FFmpegException with [FFmpegError.InvalidArgument] for a name that is not a format, or
 *         an encoder that writes another format, and [FFmpegError.EncoderNotFound] when this build
 *         has no such encoder or none for the format.
 */
internal fun CodecLookups.encoderFor(codec: CodecId, encoder: EncoderId?): String {
    val id = formatId(codec.name)
    if (id == 0) {
        throw FFmpegException(
            FFmpegError.InvalidArgument(
                0,
                "'${codec.name}' is not a format FFmpeg knows. If it names an encoder, pass it as " +
                    "encoder = EncoderId(\"${codec.name}\") and set codec to the format it writes.",
            ),
        )
    }
    if (encoder == null) {
        return defaultEncoder(id) ?: throw FFmpegException(
            FFmpegError.EncoderNotFound(0, "This build has no encoder for '${codec.name}'." + formatEncodersElsewhere(codec)),
        )
    }
    val writes = encoderFormat(encoder.name) ?: throw FFmpegException(
        FFmpegError.EncoderNotFound(
            0,
            "No encoder named '${encoder.name}' in this build. FFmpeg.encodersFor(CodecId(\"${codec.name}\")) " +
                "lists the ones it has for that format." + encoderElsewhere(encoder.name),
        ),
    )
    if (writes != id) {
        throw FFmpegException(
            FFmpegError.InvalidArgument(
                0,
                "The encoder '${encoder.name}' writes '${formatName(writes)}', not '${codec.name}'. Set " +
                    "codec to CodecId(\"${formatName(writes)}\"), or pick an encoder from FFmpeg.encodersFor.",
            ),
        )
    }
    return encoder.name
}

/**
 * What each AAC encoder of the builds writes. FFmpeg's own lists every profile that AAC has and refuses most of them when it
 * opens, so the answer comes from the sources of the two.
 */
private val AAC_ENCODER_PROFILES: Map<String, List<AacProfile>> = mapOf(
    "aac" to listOf(AacProfile.Lc),
    "aac_at" to listOf(AacProfile.Lc, AacProfile.He, AacProfile.HeV2, AacProfile.Ld, AacProfile.Eld),
)

/**
 * The encoder that [spec] opens, as the other [encoderFor] picks it, and with an [AudioEncoderSpec.aacProfile] the first one
 * that writes it (#566).
 *
 * @throws FFmpegException also with [FFmpegError.EncoderNotFound] when no encoder of this build writes the profile,
 *         and [FFmpegError.Unsupported] when the named one does not.
 */
internal fun CodecLookups.encoderFor(spec: AudioEncoderSpec): String {
    val profile = spec.aacProfile ?: return encoderFor(spec.codec, spec.encoder)
    if (spec.codec != CodecId.Aac) {
        throw FFmpegException(FFmpegError.InvalidArgument(0, "AudioEncoderSpec.aacProfile is for AAC, and the codec is '${spec.codec.name}'."))
    }
    val writers = encodersFor(profile)
    if (spec.encoder == null) {
        return writers.firstOrNull()?.name ?: throw FFmpegException(
            FFmpegError.EncoderNotFound(0, "This build has no encoder for ${profile.title}." + encoderElsewhere("aac_at")),
        )
    }
    val name = encoderFor(spec.codec, spec.encoder)
    if (name in AAC_ENCODER_PROFILES && EncoderId(name) !in writers) {
        val others = if (writers.isEmpty()) encoderElsewhere("aac_at") else " These do: ${writers.joinToString { it.name }}."
        throw FFmpegException(FFmpegError.Unsupported(0, "The encoder '$name' does not write ${profile.title}.$others"))
    }
    return name
}

private val AacProfile.title: String
    get() = when (this) {
        AacProfile.Lc -> "AAC LC"
        AacProfile.He -> "HE-AAC"
        AacProfile.HeV2 -> "HE-AAC version 2"
        AacProfile.Ld -> "AAC LD"
        AacProfile.Eld -> "AAC ELD"
        else -> "the AAC profile $number"
    }

/** The builds that carry an encoder that only some builds link, by encoder name (#219). */
private val ENCODER_PLATFORMS: Map<String, String> = run {
    val desktop = "the desktop builds only: the JVM and Kotlin/Native on macOS, Linux and Windows"
    val apple = "the Apple builds only: macOS, iOS and tvOS, and the JVM on a Mac"
    val android = "the Android builds only, on a device that has that hardware encoder"
    // The Linux and Windows hardware encoders (#218).
    val nvenc = "the Linux and Windows builds only, on a machine with an NVIDIA GPU and its driver"
    val vaapi = "the Linux builds only, on a machine with a VA-API driver"
    val amf = "the Windows builds only, on a machine with an AMD GPU and its driver"
    val mf = "the Windows builds only, on a Windows edition with Media Foundation"
    mapOf(
        EncoderId.LibVpxVp9.name to desktop,
        "aac_at" to apple,
        "alac_at" to apple,
        EncoderId.Vp8MediaCodec.name to android,
        EncoderId.Vp9MediaCodec.name to android,
        EncoderId.Av1MediaCodec.name to android,
    ) + listOf("h264", "hevc", "av1").flatMap { codec ->
        listOf("${codec}_nvenc" to nvenc, "${codec}_vaapi" to vaapi, "${codec}_amf" to amf, "${codec}_mf" to mf)
    }
}

/** The encoders of [ENCODER_PLATFORMS] for each format they write. */
private val FORMAT_ENCODERS: Map<String, List<EncoderId>> = mapOf(
    "vp8" to listOf(EncoderId.Vp8MediaCodec),
    "vp9" to listOf(EncoderId.LibVpxVp9, EncoderId.Vp9MediaCodec),
    "av1" to listOf(EncoderId.Av1MediaCodec, EncoderId.Av1Nvenc, EncoderId.Av1Vaapi, EncoderId.Av1Amf, EncoderId.Av1Mf),
)

/** A sentence that names the builds carrying encoder [name], or an empty string when all or none do. */
internal fun encoderElsewhere(name: String): String =
    ENCODER_PLATFORMS[name]?.let { " The encoder '$name' is in $it." }.orEmpty()

/** Sentences that name the builds carrying an encoder for [codec], or an empty string. */
internal fun formatEncodersElsewhere(codec: CodecId): String =
    FORMAT_ENCODERS[codec.name].orEmpty().joinToString("") { encoderElsewhere(it.name) }
