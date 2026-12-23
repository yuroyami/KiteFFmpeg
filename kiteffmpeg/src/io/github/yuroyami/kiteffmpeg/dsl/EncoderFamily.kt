package io.github.yuroyami.kiteffmpeg.dsl

import io.github.yuroyami.kiteffmpeg.EncoderId
import io.github.yuroyami.kiteffmpeg.FFmpeg
import io.github.yuroyami.kiteffmpeg.FFmpegComponent
import io.github.yuroyami.kiteffmpeg.FFmpegException
import io.github.yuroyami.kiteffmpeg.FFmpegOption
import io.github.yuroyami.kiteffmpeg.FFmpegOptionType
import kotlin.math.roundToInt

/*
 * What the typed settings are for each encoder (#407). FFmpeg gives every encoder its own option names
 * and its own scale, so each family of encoders has one entry here. The names come from FFmpeg's sources.
 */

/** Encoders that share their option names. A setting that is null does not exist there, for the reason that goes with it. */
private class EncoderFamily(
    /** The options of each [EncoderPreset], fastest first. */
    val presets: List<Map<String, String>>? = null,
    val hasTune: Boolean = false,
    /** The options of one quality number, and the numbers that the encoder knows. */
    val quality: Quality? = null,
    /** The options that hold a bit rate, which the spec also carries. */
    val constantBitrate: ((Long) -> Map<String, String>)? = null,
    /** Why this encoder holds no bit rate. */
    val noConstantBitrate: String = "it has no mode that holds a bit rate",
)

private class Quality(val range: IntRange, val options: (Int) -> Map<String, String>)

private fun presets(option: String, vararg values: String): List<Map<String, String>> = values.map { mapOf(option to it) }

/** The limits that the rate control of FFmpeg and of libvpx, libaom and SVT-AV1 read as one steady rate. */
private fun steady(bitrate: Long): Map<String, String> =
    mapOf("maxrate" to "$bitrate", "minrate" to "$bitrate", "bufsize" to "${bitrate / 2}")

/** A buffer of half a second, for encoders with a switch of their own. */
private fun switched(bitrate: Long, vararg switches: Pair<String, String>): Map<String, String> =
    mapOf(*switches, "bufsize" to "${bitrate / 2}")

/** [crf] on the scale of 100, the best, to 1 that the encoders of the operating systems count in. */
private fun percent(crf: Int): Int = 100 - (crf * 99 / 63.0).roundToInt()

/** FFmpeg counts a quantizer in units of 1/118. */
private const val QP_TO_LAMBDA = 118

private val X26X = presets("preset", "ultrafast", "superfast", "veryfast", "faster", "fast", "medium", "slow", "slower", "veryslow")

private val NVENC = EncoderFamily(
    // Seven steps for nine names, and p4 is NVENC's own default.
    presets = presets("preset", "p1", "p1", "p2", "p3", "p3", "p4", "p5", "p6", "p7"),
    hasTune = true,
    quality = nvencQuality(51),
    constantBitrate = { switched(it, "rc" to "cbr", "cbr_padding" to "1") },
)

/** 0 leaves the choice to NVENC, so it is not a quality. */
private fun nvencQuality(worst: Int) = Quality(1..worst) { mapOf("rc" to "vbr", "cq" to "$it") }

private fun amf(quality: Quality) = EncoderFamily(
    presets = presets(
        "preset", "speed", "speed", "speed", "balanced", "balanced", "balanced", "quality", "quality", "high_quality",
    ),
    quality = quality,
    constantBitrate = { switched(it, "rc" to "cbr", "filler_data" to "1") },
)

private fun vaapi(scale: Int, worst: Int) = EncoderFamily(
    quality = Quality(1..worst) { mapOf("rc_mode" to "CQP", "global_quality" to "${it * scale}") },
    constantBitrate = { switched(it, "rc_mode" to "CBR", "maxrate" to "$it") },
)

private fun libvpx(quality: IntRange) = EncoderFamily(
    presets = listOf(
        mapOf("deadline" to "realtime", "cpu-used" to "8"), mapOf("deadline" to "realtime", "cpu-used" to "6"),
        mapOf("deadline" to "good", "cpu-used" to "5"), mapOf("deadline" to "good", "cpu-used" to "4"),
        mapOf("deadline" to "good", "cpu-used" to "3"), mapOf("deadline" to "good", "cpu-used" to "2"),
        mapOf("deadline" to "good", "cpu-used" to "1"), mapOf("deadline" to "good", "cpu-used" to "0"),
        mapOf("deadline" to "best", "cpu-used" to "0"),
    ),
    hasTune = true,
    quality = Quality(quality) { mapOf("crf" to "$it") },
    constantBitrate = ::steady,
)

/** FFmpeg's own MPEG family, whose quality is a quantizer. Only some of its formats have filler to hold a rate with. */
private fun mpeg(fills: Boolean) = EncoderFamily(
    quality = Quality(1..31) { mapOf("flags" to "+qscale", "global_quality" to "${it * QP_TO_LAMBDA}") },
    constantBitrate = if (fills) ::steady else null,
    noConstantBitrate = "its format has no filler that holds a bit rate",
)

private val VIDEOTOOLBOX = EncoderFamily(
    quality = Quality(0..63) { mapOf("flags" to "+qscale", "global_quality" to "${percent(it) * QP_TO_LAMBDA}") },
    constantBitrate = { mapOf("constant_bit_rate" to "1") },
)

private val MEDIACODEC = EncoderFamily(
    quality = Quality(0..63) { mapOf("bitrate_mode" to "cq", "global_quality" to "${percent(it)}") },
    constantBitrate = { mapOf("bitrate_mode" to "cbr") },
)

private val MEDIA_FOUNDATION = EncoderFamily(
    quality = Quality(0..63) { mapOf("rate_control" to "quality", "quality" to "${percent(it)}") },
    constantBitrate = { switched(it, "rate_control" to "cbr") },
)

private val FAMILIES: Map<EncoderId, EncoderFamily> = buildMap {
    put(EncoderId.Libx264, EncoderFamily(X26X, hasTune = true, Quality(0..51) { mapOf("crf" to "$it") }, { steady(it) + ("nal-hrd" to "cbr") }))
    put(
        EncoderId.Libx265,
        EncoderFamily(X26X, hasTune = true, Quality(0..51) { mapOf("crf" to "$it") }, { steady(it) + ("x265-params" to "strict-cbr=1") }),
    )
    put(
        EncoderId.LibSvtAv1,
        EncoderFamily(
            presets("preset", "12", "11", "10", "9", "8", "7", "5", "3", "2"),
            quality = Quality(0..63) { mapOf("crf" to "$it") }, constantBitrate = ::steady,
        ),
    )
    put(
        EncoderId.LibAomAv1,
        EncoderFamily(
            presets("cpu-used", "8", "7", "6", "5", "4", "3", "2", "1", "0"),
            hasTune = true, quality = Quality(0..63) { mapOf("crf" to "$it") }, constantBitrate = ::steady,
        ),
    )
    put(EncoderId("libvpx"), libvpx(4..63))
    put(EncoderId.LibVpxVp9, libvpx(0..63))
    put(EncoderId.H264Nvenc, NVENC)
    put(EncoderId.HevcNvenc, NVENC)
    put(EncoderId.Av1Nvenc, EncoderFamily(NVENC.presets, hasTune = true, nvencQuality(63), NVENC.constantBitrate))
    val quantizers = Quality(0..51) { mapOf("rc" to "cqp", "qp_i" to "$it", "qp_p" to "$it") }
    put(EncoderId.H264Amf, amf(Quality(0..51) { quantizers.options(it) + ("qp_b" to "$it") }))
    put(EncoderId.HevcAmf, amf(quantizers))
    // AV1 counts its quantizer to 255.
    put(EncoderId.Av1Amf, amf(Quality(0..63) { quantizers.options(it * 4) }))
    for (codec in listOf("h264", "hevc")) put(EncoderId("${codec}_vaapi"), vaapi(scale = 1, worst = 51))
    for (codec in listOf("av1", "vp9")) put(EncoderId("${codec}_vaapi"), vaapi(scale = 4, worst = 63))
    for (codec in listOf("h264", "hevc")) put(EncoderId("${codec}_videotoolbox"), VIDEOTOOLBOX)
    for (codec in listOf("h264", "hevc", "av1", "vp8", "vp9", "mpeg4")) put(EncoderId("${codec}_mediacodec"), MEDIACODEC)
    for (codec in listOf("h264", "hevc", "av1")) put(EncoderId("${codec}_mf"), MEDIA_FOUNDATION)
    for (name in listOf("mpeg4", "mpeg1video", "mpeg2video")) put(EncoderId(name), mpeg(fills = true))
    for (name in listOf("mjpeg", "h263", "h263p", "flv", "msmpeg4", "msmpeg4v2", "wmv1", "wmv2")) put(EncoderId(name), mpeg(fills = false))
}

private val NOTHING = EncoderFamily()

/** The encoders that have what [has] looks for, for a refusal that names them. */
private fun encodersWith(has: (EncoderFamily) -> Boolean): String =
    FAMILIES.filterValues(has).keys.map { it.name }.sorted().joinToString(", ") + "."

/**
 * The options of [tuning] for [encoder], or a refusal that says why there are none. [known] are the options
 * of the encoder in this build. They have the last word, so what passes here also opens.
 */
internal fun compileTuning(tuning: VideoEncoderTuning, encoder: EncoderId?, known: List<FFmpegOption>?): Map<String, String> = buildMap {
    // `profile` is a field of every codec context, so it needs no encoder by name.
    tuning.profile?.let { put("profile", it) }
    val family = encoder?.let { FAMILIES[it] } ?: NOTHING
    tuning.preset?.let { preset ->
        val presets = family.presets ?: refuse(encoder, "a preset", "it has no scale from fast to slow") { it.presets != null }
        putAll(presets[preset.ordinal])
    }
    tuning.tune?.let { tune ->
        if (!family.hasTune) refuse(encoder, "a tune", "it has no such setting") { it.hasTune }
        put("tune", tune)
    }
    when (val rate = tuning.rateControl) {
        is RateControl.ConstantQuality -> {
            val quality = family.quality ?: refuse(encoder, "a constant quality", "it has no mode for it") { it.quality != null }
            require(rate.crf in quality.range) { "the quality of '${encoder?.name}' lives in ${quality.range}, got ${rate.crf}" }
            putAll(quality.options(rate.crf))
        }
        is RateControl.ConstantBitrate -> {
            val held = family.constantBitrate
                ?: refuse(encoder, "a constant bit rate", family.noConstantBitrate) { it.constantBitrate != null }
            putAll(held(rate.bitrateBps))
        }
        is RateControl.AverageBitrate, null -> Unit
    }
    if (encoder != null && known != null) forEach { (key, value) -> requireAccepted(encoder, key, value, known) }
}

private fun refuse(encoder: EncoderId?, setting: String, reason: String, has: (EncoderFamily) -> Boolean): Nothing =
    throw IllegalArgumentException(
        if (encoder == null) {
            "$setting is another option in each encoder, so it needs VideoEncoderSpec.encoder to name one. " +
                "Encoders that have it: ${encodersWith(has)}"
        } else {
            "the encoder '${encoder.name}' cannot take $setting: $reason. Encoders that have it: ${encodersWith(has)}"
        },
    )

/** Refuses [value] when the encoder in this build has no option [key], or not this value of it. */
private fun requireAccepted(encoder: EncoderId, key: String, value: String, known: List<FFmpegOption>) {
    // The encoder's own option comes first in the list, and FFmpeg takes it before the one of the context.
    val option = requireNotNull(known.firstOrNull { it.name == key }) { "the encoder '${encoder.name}' of this build has no option '$key'" }
    require(option.accepts(value)) {
        "the encoder '${encoder.name}' of this build does not take $key=$value" +
            if (option.constants.isEmpty()) ", which goes from ${option.min} to ${option.max}" else ". It takes: " + option.constants.joinToString { it.name }
    }
}

private fun FFmpegOption.accepts(value: String): Boolean {
    if (type == FFmpegOptionType.String || type == FFmpegOptionType.Dictionary) return true
    if (constants.any { it.name == value.removePrefix("+") }) return true
    val number = value.toDoubleOrNull() ?: return false
    return number in min..max
}

/** The options of [encoder] in this build, or null when it carries no such encoder, or no FFmpeg yet. */
internal fun optionsInThisBuild(encoder: EncoderId): List<FFmpegOption>? = try {
    FFmpeg.options(FFmpegComponent.Encoders, encoder.name)
} catch (_: FFmpegException) {
    null
} catch (_: IllegalStateException) {
    // On the web, before the module is loaded.
    null
}
