package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * A nested opener learns the byte range of each HLS segment and initialization section it opens
 * (#282), and an opener that ignores the range reads the same bytes.
 *
 * The media is one WAV file: its header is the initialization section, and two pieces of its PCM
 * are the segments, with a gap of other bytes before each piece. The gaps keep FFmpeg from joining
 * the two segments into one read, and the demuxer hands out the PCM bytes as they are, so a read
 * from the wrong place shows.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class NestedByteRangeContractTest {

    private val url = "https://media.example/live/all.wav"
    private val pcm = ByteArray(PCM_BYTES) { (it * 7 + 3).toByte() }
    private val half = PCM_BYTES / 2 + 7
    private val file = wavHeader() + ByteArray(GAP) { 0x55 } + pcm.copyOfRange(0, half) +
        ByteArray(GAP) { 0x66 } + pcm.copyOfRange(half, PCM_BYTES)
    private val firstAt = HEADER + GAP.toLong()
    private val secondAt = firstAt + half + GAP

    /** The ranges FFmpeg reads: the header, then each piece of PCM. */
    private val expectedRanges: List<Triple<String, Long, Long?>> = listOf(
        Triple(url, 0L, HEADER.toLong()),
        Triple(url, firstAt, half.toLong()),
        Triple(url, secondAt, (PCM_BYTES - half).toLong()),
    )

    private val playlist = """
        #EXTM3U
        #EXT-X-VERSION:6
        #EXT-X-TARGETDURATION:1
        #EXT-X-MEDIA-SEQUENCE:0
        #EXT-X-PLAYLIST-TYPE:VOD
        #EXT-X-MAP:URI="all.wav",BYTERANGE="$HEADER@0"
        #EXTINF:0.5,
        #EXT-X-BYTERANGE:$half@$firstAt
        all.wav
        #EXTINF:0.5,
        #EXT-X-BYTERANGE:${PCM_BYTES - half}@$secondAt
        all.wav
        #EXT-X-ENDLIST
    """.trimIndent() + "\n"

    /** An opener that records each range it is told and serves the whole file from byte 0. */
    private inner class RangeOpener : MediaByteOpener {
        val ranges = mutableListOf<Triple<String, Long, Long?>>()
        val plainOpens = mutableListOf<String>()

        override fun open(url: String): MediaByteSource? {
            plainOpens += url
            return if (url == this@NestedByteRangeContractTest.url) SyncBytes(file) else null
        }

        override fun open(url: String, offset: Long, length: Long?): MediaByteSource? {
            ranges += Triple(url, offset, length)
            return if (url == this@NestedByteRangeContractTest.url) SyncBytes(file) else null
        }
    }

    /** The PCM the playlist reads through [opener], or null when the linked FFmpeg lacks the patch. */
    private fun readPcm(opener: MediaByteOpener): ByteArray? {
        val media = try {
            MediaSource.open(
                SyncBytes(playlist.encodeToByteArray()),
                // The WAV demuxer declares no extension, so FFmpeg's segment check would refuse it.
                options = mapOf("extension_picky" to "0"),
                url = "https://media.example/live/index.m3u8",
                mimeType = "application/vnd.apple.mpegurl",
                nestedOpener = opener,
            )
        } catch (error: FFmpegException) {
            if (error.error is FFmpegError.Unsupported && "trust_io_open" in error.message.orEmpty()) return null
            throw error
        }
        return media.use {
            val audio = checkNotNull(media.primaryAudio) { "the playlist has no audio stream" }
            var out = ByteArray(0)
            media.openPacketReader(listOf(audio)).use { reader ->
                while (true) {
                    val packet = reader.read() ?: break
                    packet.use { out += it.copyBytes() }
                }
            }
            out
        }
    }

    @Test
    fun eachRangedOpenCarriesItsRangeAndTheBytesAreTheSame() {
        val opener = RangeOpener()
        val read = readPcm(opener) ?: return skipped("the linked FFmpeg lacks the trust_io_open patch")
        assertEquals(expectedRanges, opener.ranges)
        assertEquals(emptyList(), opener.plainOpens, "a ranged URL reached open(url)")
        assertContentEquals(pcm, read)
    }

    @Test
    fun anOpenerThatIgnoresTheRangeReadsTheSameBytes() {
        val opens = mutableListOf<String>()
        val opener = MediaByteOpener { asked ->
            opens += asked
            if (asked == url) SyncBytes(file) else null
        }
        val read = readPcm(opener) ?: return skipped("the linked FFmpeg lacks the trust_io_open patch")
        assertEquals(List(3) { url }, opens)
        assertContentEquals(pcm, read)
    }

    @Test
    fun anAsyncOpenerLearnsTheSameRanges() = runTest {
        val ranges = mutableListOf<Triple<String, Long, Long?>>()
        val opener = object : AsyncMediaByteOpener {
            override suspend fun open(url: String): AsyncMediaByteSource? = error("a ranged URL reached open(url)")

            override suspend fun open(url: String, offset: Long, length: Long?): AsyncMediaByteSource? {
                ranges += Triple(url, offset, length)
                return if (url == this@NestedByteRangeContractTest.url) AsyncBytes(file) else null
            }
        }
        val runtime = FFmpeg.createAsyncRuntime()
        val read = runtime.useAsync {
            val media = try {
                runtime.open(
                    AsyncBytes(playlist.encodeToByteArray()),
                    options = mapOf("extension_picky" to "0"),
                    url = "https://media.example/live/index.m3u8",
                    mimeType = "application/vnd.apple.mpegurl",
                    nestedOpener = opener,
                )
            } catch (error: FFmpegException) {
                if (error.error is FFmpegError.Unsupported && "trust_io_open" in error.message.orEmpty()) {
                    return@useAsync null
                }
                throw error
            }
            media.useAsync {
                var out = ByteArray(0)
                media.openPacketReader(media.info.streams).useAsync { reader ->
                    while (true) {
                        val packet = reader.read() ?: break
                        packet.useAsync { out += it.copyBytes() }
                    }
                }
                out
            }
        } ?: return@runTest skipped("the linked FFmpeg lacks the trust_io_open patch")
        assertEquals(expectedRanges, ranges)
        assertContentEquals(pcm, read)
    }

    /** A 48 kHz stereo 16-bit WAV header for [PCM_BYTES] bytes of PCM. */
    private fun wavHeader(): ByteArray {
        val header = ByteArray(HEADER)
        fun text(at: Int, value: String) = value.encodeToByteArray().copyInto(header, at)
        fun le(at: Int, value: Int, bytes: Int) = repeat(bytes) { header[at + it] = (value ushr (8 * it)).toByte() }
        text(0, "RIFF")
        le(4, 36 + PCM_BYTES, 4)
        text(8, "WAVEfmt ")
        le(16, 16, 4)
        le(20, 1, 2)
        le(22, 2, 2)
        le(24, 48_000, 4)
        le(28, 192_000, 4)
        le(32, 4, 2)
        le(34, 16, 2)
        text(36, "data")
        le(40, PCM_BYTES, 4)
        return header
    }

    private companion object {
        const val HEADER = 44
        const val GAP = 16
        const val PCM_BYTES = 96_000
    }
}
