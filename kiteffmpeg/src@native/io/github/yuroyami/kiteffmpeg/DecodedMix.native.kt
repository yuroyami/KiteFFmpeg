package io.github.yuroyami.kiteffmpeg

import ffmpeg.ffkmp_ch_layout_mask_of
import ffmpeg.ffkmp_ch_layout_mix
import ffmpeg.ffkmp_fmt_stream_groups
import ffmpeg.ffkmp_frame_alloc
import ffmpeg.ffkmp_frame_fill_audio
import ffmpeg.ffkmp_frame_free
import ffmpeg.ffkmp_frame_get_buffer
import ffmpeg.ffkmp_frame_set_ch_layout_mask
import ffmpeg.ffkmp_frame_set_format
import ffmpeg.ffkmp_frame_set_nb_samples
import ffmpeg.ffkmp_frame_set_pts
import ffmpeg.ffkmp_frame_set_sample_rate
import ffmpeg.ffkmp_packet_scene_parameter
import ffmpeg.kc_fmt_ctx
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned

/** The bytes of a C function that answers its size when it is given no room, or null for a size of 0. */
@OptIn(ExperimentalForeignApi::class)
private inline fun sizedBytes(what: String, write: (CPointer<UByteVar>?, Int) -> Int): ByteArray? {
    val size = write(null, 0)
    check0(size, what)
    if (size == 0) return null
    val bytes = ByteArray(size)
    bytes.usePinned { check0(write(it.addressOf(0).reinterpret(), size), what) }
    return bytes
}

@OptIn(ExperimentalForeignApi::class)
internal fun readStreamGroups(context: CPointer<kc_fmt_ctx>): List<StreamGroup> =
    streamGroupsOf(sizedBytes("ffkmp_fmt_stream_groups") { to, size -> ffkmp_fmt_stream_groups(context, to, size) })

@OptIn(ExperimentalForeignApi::class)
internal actual fun layoutMaskOf(layout: String): Long = ffkmp_ch_layout_mask_of(layout)

@OptIn(ExperimentalForeignApi::class)
internal actual fun channelMix(from: Long, to: Long): ByteArray =
    sizedBytes("swr_build_matrix2") { out, size -> ffkmp_ch_layout_mix(from, to, out, size) } ?: ByteArray(0)

@KiteFFmpegLowLevelApi
@OptIn(ExperimentalForeignApi::class)
internal actual fun Packet.sceneParameter(kind: Int): ByteArray? = locked { packet ->
    sizedBytes("ffkmp_packet_scene_parameter") { to, size -> ffkmp_packet_scene_parameter(packet, kind, to, size) }
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun soundFrame(planes: ByteArray, sampleCount: Int, sampleRate: Int, mask: Long, ptsMicros: Long): Frame {
    val frame = ffkmp_frame_alloc() ?: throw FFmpegException(FFmpegError.OutOfMemory(0, "av_frame_alloc returned NULL"))
    try {
        ffkmp_frame_set_nb_samples(frame, sampleCount)
        ffkmp_frame_set_sample_rate(frame, sampleRate)
        ffkmp_frame_set_format(frame, sampleFormatToAv(SampleFormat.FltP))
        check0(ffkmp_frame_set_ch_layout_mask(frame, mask), "av_channel_layout_from_mask")
        check0(ffkmp_frame_get_buffer(frame, 0), "av_frame_get_buffer (audio)")
        planes.usePinned { check0(ffkmp_frame_fill_audio(frame, it.addressOf(0).reinterpret(), planes.size), "frame_fill_audio") }
        ffkmp_frame_set_pts(frame, ptsMicros)
        return Frame(frame, ownsPointer = true, streamIndex = -1, streamType = MediaType.Audio, streamTimeBase = Rational.Microseconds)
    } catch (failure: Throwable) {
        ffkmp_frame_free(frame)
        throw failure
    }
}
