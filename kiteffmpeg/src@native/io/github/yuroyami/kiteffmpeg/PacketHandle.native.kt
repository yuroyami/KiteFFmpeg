package io.github.yuroyami.kiteffmpeg

import ffmpeg.ffkmp_packet_alloc
import ffmpeg.ffkmp_packet_clone
import ffmpeg.ffkmp_packet_dts
import ffmpeg.ffkmp_packet_duration
import ffmpeg.ffkmp_packet_free
import ffmpeg.ffkmp_packet_is_damaged
import ffmpeg.ffkmp_packet_is_discard
import ffmpeg.ffkmp_packet_is_keyframe
import ffmpeg.ffkmp_packet_pts
import ffmpeg.ffkmp_packet_rescale_ts
import ffmpeg.ffkmp_packet_data
import ffmpeg.ffkmp_packet_set_data
import ffmpeg.ffkmp_packet_set_headers
import ffmpeg.ffkmp_packet_set_dts
import ffmpeg.ffkmp_packet_set_duration
import ffmpeg.ffkmp_packet_set_keyframe
import ffmpeg.ffkmp_packet_set_pts
import ffmpeg.ffkmp_packet_set_skip_start
import ffmpeg.ffkmp_packet_set_stream_index
import ffmpeg.ffkmp_packet_size
import ffmpeg.ffkmp_packet_skip_start
import ffmpeg.ffkmp_packet_unref
import ffmpeg.kc_packet
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned

internal actual class PacketHandle(val pointer: CPointer<kc_packet>) {
    actual var pts: Long
        get() = ffkmp_packet_pts(pointer)
        set(value) = ffkmp_packet_set_pts(pointer, value)
    actual var dts: Long
        get() = ffkmp_packet_dts(pointer)
        set(value) = ffkmp_packet_set_dts(pointer, value)
    actual var duration: Long
        get() = ffkmp_packet_duration(pointer)
        set(value) = ffkmp_packet_set_duration(pointer, value)
    actual val size: Int get() = ffkmp_packet_size(pointer)
    actual val isKeyframe: Boolean get() = ffkmp_packet_is_keyframe(pointer) != 0
    actual val isDamaged: Boolean get() = ffkmp_packet_is_damaged(pointer) != 0
    actual val isDiscard: Boolean get() = ffkmp_packet_is_discard(pointer) != 0
    actual val skippedAtStart: Long get() = ffkmp_packet_skip_start(pointer)

    actual fun setSkippedAtStart(samples: Int): Int = ffkmp_packet_set_skip_start(pointer, samples)
    actual fun setStreamIndex(index: Int): Unit = ffkmp_packet_set_stream_index(pointer, index)
    actual fun setKeyframe(keyframe: Boolean): Unit = ffkmp_packet_set_keyframe(pointer, if (keyframe) 1 else 0)
    actual fun setData(bytes: ByteArray): Int = bytes.pinnedBytes { data, size -> ffkmp_packet_set_data(pointer, data, size) }
    actual val statedHeaders: ByteArray? get() = sideDataOf(pointer, NEW_HEADERS)
    actual fun setHeaders(headers: ByteArray): Int = headers.pinnedBytes { data, size -> ffkmp_packet_set_headers(pointer, data, size) }
    actual fun bytes(): ByteArray {
        val size = ffkmp_packet_size(pointer)
        val data = ffkmp_packet_data(pointer)
        return if (size <= 0 || data == null) ByteArray(0) else data.toByteArray(size)
    }

    actual fun rescale(from: Rational, to: Rational): Unit =
        ffkmp_packet_rescale_ts(pointer, from.num, from.den, to.num, to.den)

    actual fun reference(): PacketHandle = PacketHandle(
        ffkmp_packet_clone(pointer) ?: throw FFmpegException(FFmpegError.OutOfMemory(0, "no packet for a second reference")),
    )

    actual fun clear(): Unit = ffkmp_packet_unref(pointer)
    actual fun free(): Unit = ffkmp_packet_free(pointer)
}

/** Runs [block] with the address and the size of these bytes. An empty array has no address of its own to give. */
internal inline fun <R> ByteArray?.pinnedBytes(block: (CPointer<UByteVar>, Int) -> R): R =
    (if (this == null || isEmpty()) ByteArray(1) else this).usePinned { block(it.addressOf(0).reinterpret(), this?.size ?: 0) }

internal actual fun allocatePacket(): PacketHandle =
    PacketHandle(ffkmp_packet_alloc() ?: throw FFmpegException(FFmpegError.OutOfMemory(0, "av_packet_alloc returned NULL")))
