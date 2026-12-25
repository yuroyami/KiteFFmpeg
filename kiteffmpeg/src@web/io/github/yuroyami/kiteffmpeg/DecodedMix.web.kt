package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_ch_layout_mask_of
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_ch_layout_mix
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_fmt_stream_groups
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_ch_layout_mask
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_fill_audio
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_format
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_nb_samples
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_sample_rate
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_scene_parameter
import kotlin.js.JsAny

/** The bytes of a C function that answers its size when it is given no room, or null for a size of 0. */
private inline fun sizedBytes(m: JsAny, what: String, write: (Int, Int) -> Int): ByteArray? {
    val size = write(0, 0)
    if (size < 0) throw FFmpegException(webAvError(m, size, what))
    if (size == 0) return null
    val buffer = wasmAlloc(m, size)
    try {
        val written = write(buffer, size)
        if (written < 0) throw FFmpegException(webAvError(m, written, what))
        return readBytes(m, buffer, size)
    } finally {
        wasmFree(m, buffer)
    }
}

internal fun readStreamGroups(m: JsAny, context: Int): List<StreamGroup> =
    streamGroupsOf(sizedBytes(m, "reading the stream groups") { to, size -> ffkmp_fmt_stream_groups(m, context, to, size) })

internal actual fun layoutMaskOf(layout: String): Long {
    val m = requireModule()
    return withCString(m, layout) { ffkmp_ch_layout_mask_of(m, it) }
}

internal actual fun channelMix(from: Long, to: Long): ByteArray {
    val m = requireModule()
    return sizedBytes(m, "mixing channels") { out, size -> ffkmp_ch_layout_mix(m, from, to, out, size) } ?: ByteArray(0)
}

@KiteFFmpegLowLevelApi
internal actual fun Packet.sceneParameter(kind: Int): ByteArray? = scene { m, packet ->
    sizedBytes(m, "reading a scene parameter") { to, size -> ffkmp_packet_scene_parameter(m, packet, kind, to, size) }
}

internal actual fun soundFrame(planes: ByteArray, sampleCount: Int, sampleRate: Int, mask: Long, ptsMicros: Long): Frame {
    val m = requireModule()
    return Frame.author(
        m, planes, ptsMicros, MediaType.Audio, "$sampleCount samples",
        shape = { frame ->
            ffkmp_frame_set_nb_samples(m, frame, sampleCount)
            ffkmp_frame_set_sample_rate(m, frame, sampleRate)
            ffkmp_frame_set_format(m, frame, sampleFormatId(m, SampleFormat.FltP))
            val named = ffkmp_frame_set_ch_layout_mask(m, frame, mask)
            if (named < 0) throw FFmpegException(webAvError(m, named, "naming the speakers of a frame"))
        },
        fill = { frame, from -> ffkmp_frame_fill_audio(m, frame, from, planes.size) },
    )
}
