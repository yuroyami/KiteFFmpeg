package io.github.yuroyami.kiteffmpeg

import ffmpeg.ffkmp_codec_has_hwaccel
import ffmpeg.ffkmp_codec_id
import ffmpeg.ffkmp_codec_id_by_name
import ffmpeg.ffkmp_codec_id_name
import ffmpeg.ffkmp_codec_name
import ffmpeg.ffkmp_find_decoder_by_id
import ffmpeg.ffkmp_find_decoder_by_name
import ffmpeg.ffkmp_find_encoder_by_id
import ffmpeg.ffkmp_find_encoder_by_name
import ffmpeg.ffkmp_hw_decode_support
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString

@OptIn(ExperimentalForeignApi::class)
internal actual val codecLookups: CodecLookups = object : CodecLookups {
    override fun formatId(name: String): Int = ffkmp_codec_id_by_name(name.forCArgument())
    override fun formatName(id: Int): String = ffkmp_codec_id_name(id)?.toKString() ?: "none"
    override fun encoderFormat(name: String): Int? = ffkmp_find_encoder_by_name(name.forCArgument())?.let(::ffkmp_codec_id)
    override fun decoderFormat(name: String): Int? = ffkmp_find_decoder_by_name(name.forCArgument())?.let(::ffkmp_codec_id)
    override fun defaultEncoder(id: Int): String? = ffkmp_find_encoder_by_id(id)?.let { ffkmp_codec_name(it)?.toKString() }
    override fun defaultDecoder(id: Int): String? = ffkmp_find_decoder_by_id(id)?.let { ffkmp_codec_name(it)?.toKString() }
    override fun encoderNames(): List<String> = FFmpeg.components(FFmpegComponent.Encoders)
    override fun decoderNames(): List<String> = FFmpeg.components(FFmpegComponent.Decoders)
    override fun attaches(name: String, type: String): Boolean =
        ffkmp_codec_has_hwaccel(ffkmp_find_decoder_by_name(name.forCArgument()), type.forCArgument()) != 0
    override fun decodeSupport(id: Int, type: String, width: Int, height: Int, profile: String?): Int =
        ffkmp_hw_decode_support(id, type.forCArgument(), width, height, profile?.forCArgument())
}
