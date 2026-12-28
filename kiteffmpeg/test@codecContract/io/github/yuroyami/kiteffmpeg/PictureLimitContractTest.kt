package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions
import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/** A few bytes that claim a large picture are refused before the memory for it is taken. */
@OptIn(KiteFFmpegLowLevelApi::class)
class PictureLimitContractTest : PictureLimitContract() {
    private val limit8K = DemuxOptions(maxPicturePixels = 8192 * 4320)

    /** A canvas of [width] x [height] with an image of one pixel, in 43 bytes. */
    private fun gif(width: Int, height: Int): ByteArray {
        fun le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
        return "GIF89a".encodeToByteArray() + le(width) + le(height) + byteArrayOf(-128, 0, 0, 0, 0, 0, -1, -1, -1) +
            byteArrayOf(0x21, 0xF9.toByte(), 4, 0, 5, 0, 0, 0, 0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, 0x44, 1, 0, 0x3B)
    }

    private fun assertTooLarge(maxPixels: Long, block: () -> Unit) {
        val failure = assertFailsWith<FFmpegException> { block() }
        val error = assertIs<FFmpegError.PictureTooLarge>(failure.error, failure.message)
        assertEquals(listOf(8000L, 8000L, maxPixels), listOf(error.width.toLong(), error.height.toLong(), error.maxPixels))
    }

    @Test
    fun aDecoderOfTheSourceHasTheLimitAndItsOwnOptionWins() {
        MediaSource.open(SyncBytes(gif(8000, 8000)), limit8K).use { source ->
            val stream = source.streams.single()
            assertEquals(8000 to 8000, stream.video!!.let { it.width to it.height })
            assertTooLarge(35_389_440) { source.openDecoder(stream).close() }
            source.openDecoder(stream, options = DecoderOptions(options = mapOf("max_pixels" to "64000000"))).close()
        }
    }

    /** The tools of 360 degree cameras write 3D films with one picture above the other, larger than any level of H.264 allows. */
    @Test
    fun aLargeFilmOfA360DegreeCameraDecodes() {
        val path = contractOutputPath("mp4")
        try {
            val picture = listOf("-f", "lavfi", "-i", "color=black:s=7680x7680:r=1", "-frames:v", "1", "-pix_fmt", "yuv420p")
            MediaOracle.generate(picture + listOf("-c:v", "libx264", "-preset", "ultrafast", "-threads", "1"), path)
            MediaSource.open(path).use { source ->
                val sizes = mutableListOf<Pair<Int, Int>>()
                runBlocking {
                    source.decodedFrames(source.streams.single()).collect { frame ->
                        frame.use { picked -> sizes += picked.info.let { it.width to it.height } }
                    }
                }
                assertEquals(listOf(7680 to 7680), sizes)
            }
        } finally {
            deleteContractPath(path)
        }
    }

    /** A black PNG of [width] x [height], which the open decodes to learn its size. */
    private fun png(width: Int, height: Int): ByteArray {
        val path = contractOutputPath("png")
        try {
            runMediaOracle(
                "ffmpeg",
                listOf("-v", "error", "-f", "lavfi", "-i", "color=black:s=${width}x$height", "-frames:v", "1", "-pix_fmt", "gray", path),
            )
            return readContractBytes(path)
        } finally {
            deleteContractPath(path)
        }
    }

    /** One display set: a canvas and its only object of [width] x [height], one run of one colour per line. */
    private fun pgs(width: Int, height: Int): ByteArray {
        fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
        fun u24(v: Int) = byteArrayOf((v shr 16).toByte()) + u16(v and 0xFFFF)
        fun segment(type: Int, payload: ByteArray) =
            "PG".encodeToByteArray() + byteArrayOf(0, 1, 0x5F, 0x90.toByte(), 0, 0, 0, 0, type.toByte()) + u16(payload.size) + payload
        val line = byteArrayOf(0, (0xC0 or (width shr 8)).toByte(), width.toByte(), 1, 0, 0)
        val runs = ByteArray(line.size * height) { line[it % line.size] }
        return segment(0x16, u16(width) + u16(height) + byteArrayOf(0x10, 0, 0, 0x80.toByte(), 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0)) +
            segment(0x14, byteArrayOf(0, 0, 1, 0xEB.toByte(), 0x80.toByte(), 0x80.toByte(), 0xFF.toByte())) +
            segment(0x15, byteArrayOf(0, 0, 0, 0xC0.toByte()) + u24(runs.size + 4) + u16(width) + u16(height) + runs) +
            segment(0x80, ByteArray(0))
    }

    private fun firstSubtitle(bytes: ByteArray, options: DemuxOptions = DemuxOptions()): Subtitle? = MediaSource.open(SyncBytes(bytes), options).use { source ->
        val stream = source.streams.single()
        source.openSubtitleDecoder(stream).use { decoder ->
            source.openPacketReader(listOf(stream)).use { reader ->
                while (true) {
                    val packet = reader.read() ?: break
                    packet.use { decoder.decode(it) }?.let { return@use it }
                }
                null
            }
        }
    }

    private fun firstPicture(bytes: ByteArray, options: DemuxOptions): Pair<Int, Int> = MediaSource.open(SyncBytes(bytes), options).use { source ->
        runBlocking { source.extractFrame(0) }.use { it.info.width to it.info.height }
    }

    @Test
    fun aPictureAboveTheLimitOfTheCallerIsRefused() {
        for (bytes in listOf(gif(8000, 8000), png(8000, 8000))) {
            assertTooLarge(35_389_440) { firstPicture(bytes, limit8K) }
        }
    }

    @Test
    fun aPictureJustUnderTheLimitDecodes() {
        for (bytes in listOf(gif(8192, 4320), png(8192, 4320))) assertEquals(8192 to 4320, firstPicture(bytes, limit8K))
        assertEquals(8000 to 8000, firstPicture(gif(8000, 8000), DemuxOptions()))
    }

    /** FFmpeg's decoder of HEVC says that memory is short, whatever the reason was that it got none. */
    @Test
    fun aStreamThatGrowsAboveTheLimitSaysSoInEveryCodec() {
        for ((encoder, format) in listOf("libx264" to "h264", "libx265" to "hevc")) {
            fun film(size: String): ByteArray {
                val path = contractOutputPath(format)
                try {
                    MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc=s=$size:d=1", "-pix_fmt", "yuv420p", "-c:v", encoder, "-f", format), path)
                    return readContractBytes(path)
                } finally {
                    deleteContractPath(path)
                }
            }
            val failure = assertFailsWith<FFmpegException>(format) {
                MediaSource.open(SyncBytes(film("320x240") + film("640x480")), DemuxOptions(maxPicturePixels = 100_000)).use { source ->
                    runBlocking { source.decodedFrames(source.streams.single()).collect { it.close() } }
                }
            }
            val error = assertIs<FFmpegError.PictureTooLarge>(failure.error, "$format: ${failure.message}")
            assertEquals(listOf(640, 480), listOf(error.width, error.height), format)
        }
    }

    /** The sizes of the pictures of a film in [extension] that [encoder] wrote in [size], at a limit of [maxPixels], and the error behind them. */
    private fun decodedSizes(encoder: String, extension: String, size: String, maxPixels: Int): Pair<List<Pair<Int, Int>>, FFmpegError?> {
        val path = contractOutputPath(extension)
        try {
            val picture = listOf("-f", "lavfi", "-i", "color=black:s=$size:r=1", "-frames:v", "1", "-pix_fmt", "yuv420p")
            MediaOracle.generate(picture + listOf("-c:v", encoder, "-threads", "1"), path)
            val sizes = mutableListOf<Pair<Int, Int>>()
            val failure = runCatching {
                MediaSource.open(path, DemuxOptions(maxPicturePixels = maxPixels)).use { source ->
                    runBlocking { source.decodedFrames(source.streams.single()).collect { frame -> frame.use { sizes += it.info.width to it.info.height } } }
                }
            }.exceptionOrNull()
            return sizes to (failure as FFmpegException?)?.error
        } finally {
            deleteContractPath(path)
        }
    }

    /** FFmpeg counts the width up to the next multiple of 16, 32 or 64, so it refused an upright film at its own size. */
    @Test
    fun anUprightFilmOfExactlyTheLimitDecodes() {
        for ((encoder, extension) in listOf("libx264" to "ts", "libx265" to "mp4", "libvpx" to "webm", "mpeg4" to "avi")) {
            assertEquals(listOf(1080 to 1920) to null, decodedSizes(encoder, extension, "1080x1920", 1920 * 1080), encoder)
            val (sizes, error) = decodedSizes(encoder, extension, "1080x1922", 1920 * 1080)
            assertEquals(emptyList(), sizes, encoder)
            val refused = assertIs<FFmpegError.PictureTooLarge>(error, "$encoder: $error")
            assertEquals(listOf(1922, 1920 * 1080), listOf(refused.height, refused.maxPixels.toInt()), encoder)
        }
    }

    /** The size that a stream claims can be small, and the pictures in it larger. The refusal is no damage to skip. */
    @Test
    fun aLargerPictureThanTheStreamClaimsIsRefusedInTheMiddle() {
        val path = contractOutputPath("mkv")
        try {
            runMediaOracle(
                "ffmpeg",
                listOf("-v", "error", "-f", "lavfi", "-i", "testsrc=s=320x240:d=1", "-pix_fmt", "yuv420p", "-c:v", "libx264", path),
            )
            for (open in listOf({ MediaSource.open(path) }, { MediaSource.open(SyncBytes(Av1RouteMedia.yuv420p.bytes)) })) open().use { source ->
                val stream = source.streams.first { it.type == MediaType.Video }
                val real = stream.video!!
                val claimed = real.copy(width = 16, height = 16)
                val options = DecoderOptions(options = mapOf("max_pixels" to "1000"))
                val failure = assertFailsWith<FFmpegException> {
                    StreamDecoder.open(stream.codec, stream.codecExtradata, claimed, timeBase = stream.timeBase, options = options, streamIndex = stream.index)
                        .use { decoder ->
                            source.openPacketReader(listOf(stream)).use { reader ->
                                while (true) {
                                    val packet = reader.read()
                                    if (packet == null) decoder.send(null) else packet.use { decoder.send(it) }
                                    while (true) (decoder.receive() ?: break).close()
                                    if (packet == null) break
                                }
                            }
                        }
                }
                val error = assertIs<FFmpegError.PictureTooLarge>(failure.error, "${stream.codec}: ${failure.message}")
                assertEquals(1000, error.maxPixels)
                assertEquals(real.width to real.height, error.width to error.height)
            }
        } finally {
            deleteContractPath(path)
        }
    }

    @Test
    fun aSubtitlePictureAboveTheDefaultLimitIsRefused() {
        assertTooLarge(35_389_440) { firstSubtitle(pgs(8000, 8000)) }
        assertTooLarge(1_000_000) { firstSubtitle(pgs(8000, 8000), DemuxOptions(maxPicturePixels = 1_000_000)) }
    }

    @Test
    fun aSubtitlePictureJustUnderTheLimitDecodes() {
        val image = firstSubtitle(pgs(8192, 4320))!!.images.single()
        assertEquals(listOf(8192, 4320, 8192 * 4320 * 4), listOf(image.width, image.height, image.rgba.size))
    }
}
