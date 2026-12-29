package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a copy makes of the text that is on the screen where a cut starts, and of the data that holds there. */
@OptIn(KiteFFmpegLowLevelApi::class)
class CutTextContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** Six seconds with a keyframe every two, and a text from 1.5 to 2.5 s. */
    private class Film(val path: String, val textCodec: CodecId?, val statesLength: Boolean)

    private fun film(extension: String, texts: String, isPicture: Boolean, vararg output: String): String {
        val subtitles = path(if (isPicture) "sup" else "srt")
        writeContractBytes(subtitles, if (isPicture) SubtitleConversionContractTest.PGS else texts.encodeToByteArray())
        val fromPicture = if (isPicture) arrayOf("-fix_sub_duration", "-itsoffset", "1.5") else emptyArray()
        return path(extension).also {
            MediaOracle.generate(
                listOf(
                    "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=6", "-f", "lavfi", "-i", "sine=r=48000:d=6", *fromPicture, "-i", subtitles,
                    "-map", "0", "-map", "1", "-map", "2", "-g", "50", "-sc_threshold", "0", "-pix_fmt", "yuv420p", *output,
                ),
                it,
            )
        }
    }

    private fun films(): List<Film> {
        val line = "1\n00:00:01,500 --> 00:00:02,500\nstays\n\n"
        return listOf(
            Film(film("m2ts", "", true, "-c:v", "mpeg2video", "-c:a", "ac3", "-c:s", "copy"), null, statesLength = false),
            Film(film("ts", "", true, "-c:v", "mpeg2video", "-c:a", "aac", "-c:s", "dvbsub"), null, statesLength = false),
            Film(film("vob", "", true, "-c:v", "mpeg2video", "-c:a", "mp2", "-c:s", "dvdsub", "-s:s", "720x480"), null, statesLength = true),
            Film(film("mp4", line, false, "-c:v", "mpeg4", "-c:a", "aac", "-c:s", "mov_text"), CodecId.SubRip, statesLength = true),
        )
    }

    /** The start and the length of every packet of [type], in seconds. */
    private fun times(file: String, type: MediaType): List<Pair<Double, Double>> = MediaSource.open(file).use { source ->
        val stream = source.streams.first { it.type == type }
        fun seconds(time: Long) = time * stream.timeBase.num.toDouble() / stream.timeBase.den
        source.openPacketReader(listOf(stream)).use { reader ->
            generateSequence { reader.read() }.map { packet -> packet.use { seconds(it.pts) to seconds(it.duration) } }.toList()
        }
    }

    /** FFmpeg moves everything later for a packet with a time before the start, so the output began with nothing on the screen. */
    @Test
    fun aCutStartsWithItsPictureAndTheTextThatIsOnTheScreen() {
        for (film in films()) {
            val cut = RemuxInput(MediaInput.path(film.path), startMicros = START, endMicros = 5_000_000L, subtitleCodec = film.textCodec)
            for ((way, remux) in listOf<Pair<String, suspend (MediaOutput) -> Unit>>(
                "one input" to { Remuxer.remux(cut, it) },
                "a list of inputs" to { Remuxer.remux(listOf(cut), it) },
            )) {
                val output = path("mkv")
                runBlocking { remux(MediaOutput.path(output)) }
                val what = "${film.path.substringAfterLast('.')}, $way"
                val first = times(output, MediaType.Video).minOf { it.first }
                val texts = times(output, MediaType.Subtitle)
                assertTrue(first < 0.05, "$what: the first picture shows at $first s")
                assertTrue(abs(texts.first().first - first) < 0.03, "$what: $texts beside a picture at $first s")
                // The keyframe lies at 2 s.
                val until = if (film.statesLength) texts.first().let { it.first + it.second } else texts.last().first
                assertTrue(abs(until - first - 0.5) < 0.05, "$what: $texts")
                assertEquals(if (film.statesLength) 1 else 2, texts.size, "$what: $texts")
            }
        }
    }

    /** The texts from before the second clip came on the screen over the end of the first one. */
    @Test
    fun theTextsOfAJoinedClipStartWithIt() {
        for (film in films().filter { it.textCodec == null }) {
            val parts = listOf(0L to 1_000_000L, START to 5_000_000L).map { (start, end) -> RemuxInput(MediaInput.path(film.path), startMicros = start, endMicros = end) }
            val output = path("mkv")
            runBlocking { Remuxer.join(parts, MediaOutput.path(output)) }
            val what = film.path.substringAfterLast('.')
            val texts = times(output, MediaType.Subtitle)
            assertTrue(abs(texts.first().first - 1.0) < 0.1, "$what: $texts")
            val pictures = times(output, MediaType.Video).map { it.first }.sorted()
            assertTrue(pictures.zipWithNext().all { (a, b) -> b - a < 0.13 }, "$what: a hole in the pictures")
        }
    }

    /** The pictures of a Blu-ray, one text from [start] to [end] in seconds. */
    private fun pageOf(start: Int, end: Int): ByteArray {
        val bytes = SubtitleConversionContractTest.PGS.copyOf()
        var at = 0
        while (at < bytes.size) {
            // Two letters, the time that shows it in four bytes and the other one, a type and a size. The sample has a text from 1 to 2 s.
            val isEnd = bytes[at + 3].toInt() == 2
            repeat(4) { bytes[at + 2 + it] = ((if (isEnd) end else start) * 90_000 shr (24 - 8 * it)).toByte() }
            at += 13 + (bytes[at + 11].toInt() and 0xFF shl 8) + (bytes[at + 12].toInt() and 0xFF)
        }
        return bytes
    }

    /** Twenty seconds with a keyframe every two, and texts from 1 to 2 s, from 4 to 11 s and from 12 to 13 s. */
    private fun longFilm(extension: String, isPicture: Boolean, vararg output: String): String {
        val texts = listOf(1 to 2, 4 to 11, 12 to 13)
        val subtitles = path(if (isPicture) "sup" else "srt")
        fun line(at: Int) = "00:00:${at.toString().padStart(2, '0')},000"
        writeContractBytes(
            subtitles,
            if (isPicture) texts.map { (start, end) -> pageOf(start, end) }.reduce(ByteArray::plus)
            else texts.withIndex().joinToString("") { (number, text) -> "${number + 1}\n${line(text.first)} --> ${line(text.second)}\ntext $number\n\n" }.encodeToByteArray(),
        )
        // FFmpeg counts from the first page.
        val fromPicture = if (isPicture) arrayOf("-fix_sub_duration", "-itsoffset", "1") else emptyArray()
        return path(extension).also {
            MediaOracle.generate(
                listOf(
                    "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=20", "-f", "lavfi", "-i", "sine=r=48000:d=20", *fromPicture, "-i", subtitles,
                    "-map", "0", "-map", "1", "-map", "2", "-g", "50", "-sc_threshold", "0", "-pix_fmt", "yuv420p", *output,
                ),
                it,
            )
        }
    }

    /** The read of a cut starts near its keyframe, so it never met a text that came long before that one. */
    @Test
    fun aTextFromLongBeforeTheCutIsOnTheScreenAtItsStart() {
        for (film in listOf(
            Film(longFilm("mkv", false, "-c:v", "mpeg4", "-c:a", "aac", "-c:s", "srt"), null, statesLength = true),
            Film(longFilm("webm", false, "-c:v", "libvpx", "-deadline", "realtime", "-cpu-used", "8", "-c:a", "libopus", "-c:s", "webvtt"), null, statesLength = true),
            Film(longFilm("mkv", true, "-c:v", "mpeg4", "-c:a", "aac", "-c:s", "copy"), null, statesLength = false),
            Film(longFilm("m2ts", true, "-c:v", "mpeg2video", "-c:a", "ac3", "-c:s", "copy"), null, statesLength = false),
            Film(longFilm("ts", true, "-c:v", "mpeg2video", "-c:a", "aac", "-c:s", "dvbsub"), null, statesLength = false),
        )) {
            // The keyframes lie at 8, at 10 and at 18 s. An end is a packet of its own where a text does not state its length.
            for ((range, expected) in listOf(
                9_500_000L to 12_500_000L to if (film.statesLength) listOf(0.0 to 3.0, 4.0 to 1.0) else listOf(0.0 to 0.0, 3.0 to 0.0, 4.0 to 0.0),
                10_500_000L to 11_500_000L to if (film.statesLength) listOf(0.0 to 1.0) else listOf(0.0 to 0.0, 1.0 to 0.0),
                18_500_000L to 19_500_000L to emptyList(),
            )) {
                val cut = RemuxInput(MediaInput.path(film.path), startMicros = range.first, endMicros = range.second)
                for ((way, remux) in listOf<Pair<String, suspend (MediaOutput) -> Unit>>(
                    "one input" to { Remuxer.remux(cut, it) },
                    "a list of inputs" to { Remuxer.remux(listOf(cut), it) },
                )) {
                    val output = path("mkv")
                    runBlocking { remux(MediaOutput.path(output)) }
                    val what = "${film.path.substringAfterLast('.')}, $way, $range"
                    val first = times(output, MediaType.Video).minOf { it.first }
                    val texts = times(output, MediaType.Subtitle)
                    assertEquals(expected.size, texts.size, "$what: $texts")
                    for ((text, wanted) in texts.zip(expected)) {
                        assertTrue(abs(text.first - first - wanted.first) < 0.05, "$what: $texts beside a picture at $first s")
                        if (film.statesLength) assertTrue(abs(text.second - wanted.second) < 0.05, "$what: $texts")
                    }
                }
            }
        }
    }

    /** The title of a song in a live stream holds until the next one, as such a text does. */
    @Test
    fun theDataFromBeforeACutStartsWithIt() {
        val recording = path("ts")
        writeContractBytes(recording, asTags(readContractBytes(film("ts", "", true, "-c:v", "mpeg2video", "-c:a", "aac", "-c:s", "dvbsub"))))
        val output = path("ts")
        runBlocking { Remuxer.remux(recording, output, startMicros = START, endMicros = 5_000_000L) }
        val first = times(output, MediaType.Video).minOf { it.first }
        val data = times(output, MediaType.Data).map { it.first - first }
        assertTrue(data.size == 2 && abs(data[0]) < 0.03 && abs(data[1] - 0.5) < 0.05, "$data")
    }

    /** Names the texts of a transport stream its ID3 tags, for which one descriptor of the programme table is enough. */
    private fun asTags(film: ByteArray): ByteArray {
        for (packet in film.indices step 188) {
            if (film[packet + 1].toInt() and 0x1F != 0x10 || film[packet + 2].toInt() != 0) continue
            val table = packet + 5
            val end = table + 3 + (film[table + 1].toInt() and 0x0F shl 8) + (film[table + 2].toInt() and 0xFF) - 4
            val dvb = (table until end).first { film[it].toInt() == 0x59 && film[it + 1].toInt() == 8 }
            (byteArrayOf(5, 8) + "ID3 ".encodeToByteArray() + ByteArray(4)).copyInto(film, dvb)
            val crc = TagChangesContractTest.crc32Mpeg(film.copyOfRange(table, end))
            repeat(4) { film[end + it] = (crc shr (24 - 8 * it)).toByte() }
        }
        return film
    }

    private companion object {
        /** So far behind the keyframe at 2 s that the seek in a transport stream lands before the text. */
        const val START = 3_500_000L
    }
}
