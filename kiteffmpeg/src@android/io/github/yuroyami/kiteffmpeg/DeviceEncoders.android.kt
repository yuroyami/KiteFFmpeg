package io.github.yuroyami.kiteffmpeg

import android.media.MediaCodecList

/** Android asks MediaCodecList, because FFmpeg opens a MediaCodec encoder without checking it (#274). */
internal actual object DeviceEncoders {
    actual fun requireProfile(encoder: String, spec: VideoEncoderSpec) {
        if (!needsMain10Check(encoder, spec)) return
        main10Refusal(listedEncoders(), spec.options[CODEC_NAME_OPTION])?.let { throw FFmpegException(it) }
    }

    actual fun inputFormat(encoder: String, spec: VideoEncoderSpec): PixelFormat {
        val type = mediaCodecType(encoder) ?: return spec.pixelFormat
        if (spec.pixelFormat != PixelFormat.Yuv420p) return spec.pixelFormat
        return mediaCodecInputFormat(listedEncoders(), type, spec.options[CODEC_NAME_OPTION], spec.pixelFormat)
    }

    private fun listedEncoders(): List<ListedEncoder> = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { it.isEncoder }
        .map { info ->
            ListedEncoder(info.name, info.supportedTypes.toList()) { type ->
                val capabilities = info.getCapabilitiesForType(type)
                ListedCapabilities(
                    profiles = capabilities.profileLevels.map { it.profile }.toIntArray(),
                    colorFormats = capabilities.colorFormats,
                )
            }
        }
}

/** One encoder as MediaCodecList lists it, apart from Android's types so that a test can fake it. */
internal class ListedEncoder(
    val name: String,
    val types: List<String>,
    val capabilities: (type: String) -> ListedCapabilities,
)

/** The profiles and the input colour formats that an encoder lists for one type. */
internal class ListedCapabilities(val profiles: IntArray, val colorFormats: IntArray)

/** `MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar`, which FFmpeg gives a `yuv420p` context. */
internal const val COLOR_FORMAT_YUV420_PLANAR: Int = 0x13

/** `MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar`, which FFmpeg gives an `nv12` context. */
internal const val COLOR_FORMAT_YUV420_SEMI_PLANAR: Int = 0x15

/** `MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10`. */
internal const val HEVC_PROFILE_MAIN10: Int = 0x2

/** `MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010`, API 33. */
internal const val COLOR_FORMAT_YUV_P010: Int = 0x36

/** The `hevc_mediacodec` option that picks the device encoder by name. */
private const val CODEC_NAME_OPTION = "codec_name"

private const val HEVC_TYPE = "video/hevc"

/** The MIME type of the FFmpeg MediaCodec encoder [encoder], or null for any other encoder. */
internal fun mediaCodecType(encoder: String): String? = when (encoder) {
    "h264_mediacodec" -> "video/avc"
    "hevc_mediacodec" -> HEVC_TYPE
    "vp8_mediacodec" -> "video/x-vnd.on2.vp8"
    "vp9_mediacodec" -> "video/x-vnd.on2.vp9"
    "av1_mediacodec" -> "video/av01"
    "mpeg4_mediacodec" -> "video/mp4v-es"
    else -> null
}

/**
 * The device encoder that FFmpeg opens for [type]: the one named [requestedName] when the spec names
 * one, or else the first encoder of [encoders] for the type, as MediaCodec.createEncoderByType picks.
 */
private fun chosenEncoder(encoders: List<ListedEncoder>, type: String, requestedName: String?): ListedEncoder? =
    if (requestedName != null) {
        encoders.firstOrNull { it.name == requestedName }
    } else {
        encoders.firstOrNull { encoder -> encoder.types.any { it.equals(type, ignoreCase = true) } }
    }

/**
 * The context format for a [requested] `yuv420p` encode of [type] (#304). FFmpeg configures a
 * `yuv420p` context as planar input, and some device encoders list only the semi-planar form, so
 * those get `nv12`. Any other answer keeps [requested], and FFmpeg then reports its own refusal.
 */
internal fun mediaCodecInputFormat(
    encoders: List<ListedEncoder>,
    type: String,
    requestedName: String?,
    requested: PixelFormat,
): PixelFormat {
    if (requested != PixelFormat.Yuv420p) return requested
    val chosen = chosenEncoder(encoders, type, requestedName) ?: return requested
    val listedType = chosen.types.firstOrNull { it.equals(type, ignoreCase = true) } ?: return requested
    val formats = chosen.capabilities(listedType).colorFormats
    return if (COLOR_FORMAT_YUV420_PLANAR !in formats && COLOR_FORMAT_YUV420_SEMI_PLANAR in formats) PixelFormat.Nv12 else requested
}

/** Whether [spec] on [encoder] is a 10-bit HEVC encode that MediaCodecList must allow first. */
internal fun needsMain10Check(encoder: String, spec: VideoEncoderSpec): Boolean =
    encoder == "hevc_mediacodec" && spec.pixelFormat == PixelFormat.P010le

/**
 * The refusal of a 10-bit HEVC encode, or null when the encoder that FFmpeg opens lists the Main10
 * profile and P010 input. That encoder is [requestedName] when the spec names one. Otherwise it is
 * the first HEVC encoder of [encoders], the one that MediaCodec.createEncoderByType picks.
 */
internal fun main10Refusal(encoders: List<ListedEncoder>, requestedName: String?): FFmpegError.EncoderProfileUnsupported? {
    val chosen = chosenEncoder(encoders, HEVC_TYPE, requestedName)
    val type = chosen?.types?.firstOrNull { it.equals(HEVC_TYPE, ignoreCase = true) }
    if (chosen == null || type == null) {
        val name = requestedName ?: "hevc_mediacodec"
        return FFmpegError.EncoderProfileUnsupported(
            name,
            "main10",
            "This device has no HEVC encoder named $name, so it cannot encode the 10-bit spec.",
        )
    }
    val capabilities = chosen.capabilities(type)
    val missing = buildList {
        if (HEVC_PROFILE_MAIN10 !in capabilities.profiles) add("Main10 profile")
        if (COLOR_FORMAT_YUV_P010 !in capabilities.colorFormats) add("P010 input")
    }
    if (missing.isEmpty()) return null
    return FFmpegError.EncoderProfileUnsupported(
        chosen.name,
        "main10",
        "The HEVC encoder ${chosen.name} lists no ${missing.joinToString(" and no ")}, so it cannot " +
            "encode the 10-bit spec. Encode at 8 bits, with PixelFormat.Yuv420p, instead.",
    )
}
