package io.github.yuroyami.kiteffmpeg

/** One packet of a file as the demuxer hands it out, with its times in microseconds or null. */
internal class ReadPacket(val ptsMicros: Long?, val dtsMicros: Long?, val duration: Long, val isKeyframe: Boolean)

/** Every packet of the first stream of [type] in [path], read without a decoder. */
@OptIn(KiteFFmpegLowLevelApi::class)
internal fun readPackets(path: String, type: MediaType): List<ReadPacket> = MediaSource.open(path).use { source ->
    val stream = checkNotNull(source.streams.firstOrNull { it.type == type }) { "$path has no $type stream" }
    fun micros(time: Long): Long? =
        if (time == FrameInfo.NOPTS) null else rescaleQ(time, stream.timeBase, Rational(1, 1_000_000))
    source.openPacketReader(listOf(stream)).use { reader ->
        buildList {
            while (true) {
                (reader.read() ?: break).use { add(ReadPacket(micros(it.pts), micros(it.dts), it.duration, it.isKeyframe)) }
            }
        }
    }
}
