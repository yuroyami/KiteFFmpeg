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

/**
 * Three AV1 pictures of 64x64 in an IVF file, which holds each as an encoder wrote it. With [isApart] the header of a picture and its
 * tiles are units of their own, as FFmpeg's encoders for VAAPI and Vulkan write them, and otherwise they are one.
 */
internal fun av1Ivf(isApart: Boolean): ByteArray {
    val pictures = if (isApart) {
        listOf(
            "12000a0a00000002afff9b5f20081a04100080012208c1b4c8187fd856aa",
            "12001a1030038080fdf806d1808a28a22820420122029530",
            "12001a10300401057df806d800aaaaaa2824420122029140",
        )
    } else {
        listOf(
            "12000a0a00000002afff9b5f2008320c10008000c1b4c8187fd856aa",
            "1200321230038080fdf806d1808a28a2282042009530",
            "12003212300401057df806d800aaaaaa282442009140",
        )
    }
    fun number(value: Int, bytes: Int) = ByteArray(bytes) { (value ushr 8 * it).toByte() }
    val header = "DKIF".encodeToByteArray() + number(32 shl 16, 4) + "AV01".encodeToByteArray() + number(64, 2) + number(64, 2) + number(25, 4) + number(1, 4) + number(pictures.size, 8)
    return pictures.foldIndexed(header) { i, file, digits ->
        val picture = digits.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        file + number(picture.size, 4) + number(i, 4) + number(0, 4) + picture
    }
}
