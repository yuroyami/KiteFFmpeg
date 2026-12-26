package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An HEVC track in MP4 or MOV plays on Apple's players only as hvc1. A copied stream keeps its
 * source's tag where the output maps it to the same codec, as ffmpeg's command line does (#232),
 * and a stream with no tag, as every encoded one is, is written as hvc1 rather than the muxer's
 * first choice, hev1 (#271).
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class HevcTagContractTest {

    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** One second of HEVC from the host's libx265 into [extension], with [tag] when given. */
    private fun fixture(extension: String, tag: String?): String {
        val output = path(extension)
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc=size=160x120:rate=10:duration=1", "-c:v", "libx265", "-x265-params", "log-level=none") +
                (tag?.let { listOf("-tag:v", it) } ?: emptyList()),
            output,
        )
        return output
    }

    /** Copies every stream of [input] into a new file of [extension] and answers its HEVC sample entry. */
    private fun remuxedTag(input: String, extension: String, options: Map<String, String> = emptyMap(), entryIn: (String) -> String = { it }): String {
        val output = path(extension)
        MediaSink.open(output, options = options).use { sink ->
            MediaSource.open(input).use { source ->
                val copies = source.streams.associate { it.index to sink.addCopyStream(source, it) }
                source.openPacketReader(source.streams).use { reader ->
                    while (true) {
                        val packet = reader.read() ?: break
                        packet.use { copies.getValue(it.streamIndex).write(it) }
                    }
                }
            }
        }
        val text = readContractBytes(entryIn(output)).decodeToString()
        return listOf("hvc1", "hev1").filter { it in text }.joinToString("+").ifEmpty { "none" }
    }

    @Test
    fun anHvc1TrackStaysHvc1() {
        val input = fixture("mp4", "hvc1")
        assertEquals("hvc1", remuxedTag(input, "mp4"))
        assertEquals("hvc1", remuxedTag(input, "mov"))
    }

    @Test
    fun anUntaggedHevcTrackIsWrittenAsHvc1() {
        val input = fixture("mkv", null)
        assertEquals("hvc1", remuxedTag(input, "mp4"))
    }

    /** The segments of a stream are MP4 files too, and Safari takes only hvc1 there. */
    @Test
    fun anUntaggedHevcTrackIsWrittenAsHvc1IntoAStream() {
        val input = fixture("mkv", null)
        fun init(end: String): (String) -> String = { main ->
            val stem = main.substringBeforeLast('.')
            paths += listOf("${stem}_00000.m4s", "${stem}_00001.m4s", "${stem}_0_00001.m4s", "${stem}_0_00002.m4s")
            (stem + end).also { paths += it }
        }
        assertEquals("hvc1", remuxedTag(input, "m3u8", mapOf("hls_segment_type" to "fmp4"), init("_init.mp4")))
        assertEquals("hvc1", remuxedTag(input, "mpd", entryIn = init("_0_init.m4s")))
    }

    @Test
    fun anHev1TrackStaysHev1AsFFmpegKeepsIt() {
        val input = fixture("mp4", "hev1")
        assertEquals("hev1", remuxedTag(input, "mp4"))
    }
}
