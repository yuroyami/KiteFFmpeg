package io.github.yuroyami.kiteffmpeg

// An MP4 has no way to say that nothing plays. It counts a gap in the sound to the packet before it, so that a packet of 21 ms states
// many seconds. A Matroska file that was made from such an MP4 states them too.

/** How long this packet plays or shows, in microseconds, with the gap that can stand behind it. */
internal fun PacketHandle.statedMicros(stream: StreamInfo): Long = rescaleQ(duration, stream.timeBase, Rational.Microseconds)

/** How long this packet plays or shows, in microseconds, without that gap. */
internal fun PacketHandle.lastsMicros(stream: StreamInfo): Long = minOf(statedMicros(stream), stream.longestPacketMicros)

/** Whether this packet of sound, which shows at [shows], is over at [from], and only the gap behind it goes on. */
internal fun PacketHandle.isGapAt(from: Long, shows: Long, stream: StreamInfo): Boolean =
    stream.type == MediaType.Audio && shows != CopyTime.UNKNOWN && shows + lastsMicros(stream) <= from && shows + statedMicros(stream) > from

/** Ends the gap behind this packet, which shows at [shows], with the cut at [endMicros]. The output would last as long as the gap. */
internal fun PacketHandle.endGapAt(endMicros: Long, shows: Long, stream: StreamInfo) {
    if (stream.type != MediaType.Audio || endMicros == Long.MAX_VALUE || shows == CopyTime.UNKNOWN || shows >= endMicros) return
    if (statedMicros(stream) <= stream.longestPacketMicros) return
    duration = minOf(duration, rescaleQ(endMicros - shows, Rational.Microseconds, stream.timeBase).coerceAtLeast(1L))
}

/**
 * The longest that a packet of this stream can play, for the sounds that an MP4 holds, or `Long.MAX_VALUE`. A packet of the others is
 * as long as it states: one of TTA or WavPack plays for a second.
 */
private val StreamInfo.longestPacketMicros: Long
    get() {
        val rate = audio?.sampleRate ?: 0
        val samples = when (codec.name) {
            "aac", "ac3", "eac3", "mp3", "mp2", "opus", "vorbis", "dts", "truehd", "alac", "amr_nb", "amr_wb" -> 8_192L
            "flac" -> 65_535L
            else -> 0L
        }
        return if (samples == 0L || rate <= 0) Long.MAX_VALUE else samples * 1_000_000L / rate
    }
