package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A text subtitle track can be written to its own file (#86). */
@OptIn(KiteFFmpegLowLevelApi::class)
class SubtitleWritingTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    @Test
    fun theTextSubtitleEncodersAndMuxersAreCompiledIn() {
        assertEquals(emptyList(), listOf("mov_text", "srt", "subrip", "ass", "webvtt").filterNot(FFmpeg::hasEncoder))
        val muxers = FFmpeg.components(FFmpegComponent.Muxers)
        assertEquals(emptyList(), listOf("srt", "ass", "webvtt").filterNot { it in muxers })
    }

    @Test
    fun aSubRipTrackInMatroskaRemuxesToAnSrtFileWithTheSameCues() = runTest {
        val srt = materializeContractMedia(CUE, sha256Hex(CUE)).also(paths::add)
        val mkv = contractOutputPath("mkv").also(paths::add)
        MediaOracle.generate(listOf("-i", srt, "-c:s", "subrip"), mkv)
        val written = contractOutputPath("srt").also(paths::add)
        Remuxer.remux(mkv, written)
        val text = readContractBytes(written).decodeToString()
        assertTrue("00:00:00,000 --> 00:00:00,900\nFirst" in text, "the first cue keeps its times and text: $text")
        assertTrue("00:00:01,000 --> 00:00:02,500\nHello there" in text, "the second cue keeps its times and text: $text")
    }

    /** Four seconds of picture and sound that begin at [from], with the first line at 2 s. */
    private fun film(extension: String, from: Int = 0): String {
        val lines = contractOutputPath("srt").also(paths::add)
        writeContractBytes(lines, LATE)
        return contractOutputPath(extension).also(paths::add).also {
            MediaOracle.generate(
                listOf(
                    "-itsoffset", "$from", "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=4",
                    "-itsoffset", "$from", "-f", "lavfi", "-i", "sine=r=48000:d=4", "-i", lines,
                    "-map", "0", "-map", "1", "-map", "2", "-c:v", "mpeg4", "-c:a", "aac", "-c:s", if (extension == "mp4") "mov_text" else "subrip",
                ),
                it,
            )
        }
    }

    /** The times of the lines that [write] puts into a file of their own. */
    private suspend fun written(extension: String, write: suspend (String) -> Unit): List<String> {
        val output = contractOutputPath(extension).also(paths::add)
        write(output)
        return readContractBytes(output).decodeToString().lines().filter { "-->" in it }
    }

    /** The first line of a film can come after minutes, and the file has to fit the film. */
    @Test
    fun theSubtitlesOfAFilmKeepTheirTimesInAFileOfTheirOwn() = runTest {
        for (film in listOf(film("mkv"), film("mp4"))) {
            val text = MediaSource.probe(film).streams.first { it.type == MediaType.Subtitle }
            val converted = written("vtt") { Transcoder.transcode(film, it, subtitleCodec = CodecId.WebVtt, streamIndices = listOf(text.index)) }
            assertEquals(listOf("00:02.000 --> 00:02.800", "00:03.000 --> 00:03.500"), converted, film)
            if (text.codec != CodecId.SubRip) continue
            assertEquals(listOf("00:00:02,000 --> 00:00:02,800", "00:00:03,000 --> 00:00:03,500"), written("srt") { Remuxer.remux(film, it) })
            assertEquals(listOf("00:00:00,500 --> 00:00:01,300"), written("srt") { Remuxer.remux(film, it, startMicros = 1_500_000, endMicros = 2_900_000) })
            assertEquals(
                listOf("00:00:00,500 --> 00:00:01,300", "00:00:01,500 --> 00:00:02,000"),
                written("srt") { Transcoder.transcode(film, it, subtitleCodec = CodecId.SubRip, streamIndices = listOf(text.index), startMicros = 1_500_000) },
            )
        }
    }

    /** The film begins at 5 s here, behind both of its lines. */
    @Test
    fun aLineFromBeforeTheFilmIsNotLost() = runTest {
        val film = film("mkv", from = 5)
        assertEquals(listOf("00:00:00,000 --> 00:00:00,800", "00:00:01,000 --> 00:00:01,500"), written("srt") { Remuxer.remux(film, it) })
    }

    @Test
    fun aSubtitleFileKeepsItsTimesAndMovesByWhatIsAsked() = runTest {
        val lines = contractOutputPath("srt").also(paths::add)
        writeContractBytes(lines, LATE)
        assertEquals(listOf("00:00:02,000 --> 00:00:02,800", "00:00:03,000 --> 00:00:03,500"), written("srt") { Remuxer.remux(lines, it) })
        for ((atMicros, expected) in listOf(
            60_000_000L to listOf("01:02.000 --> 01:02.800", "01:03.000 --> 01:03.500"),
            // The first line has 0.3 s left then, and is over in the second case.
            -2_500_000L to listOf("00:00.000 --> 00:00.300", "00:00.500 --> 00:01.000"),
            -2_900_000L to listOf("00:00.100 --> 00:00.600"),
        )) {
            assertEquals(expected, written("vtt") { Remuxer.remux(RemuxInput(lines, atMicros = atMicros, subtitleCodec = CodecId.WebVtt), MediaOutput.path(it)) })
            val copied = written("srt") { Remuxer.remux(RemuxInput(lines, atMicros = atMicros), MediaOutput.path(it)) }
            assertEquals(expected.map { "00:" + it.replace("--> ", "--> 00:").replace('.', ',') }, copied)
        }
    }

    /** FFmpeg says that the file of a Blu-ray's subtitles starts with the first of them, which shows from 1 to 2 s here. */
    @Test
    fun aFileOfPicturesForSubtitlesKeepsItsTimes() = runTest {
        val pictures = contractOutputPath("sup").also(paths::add)
        writeContractBytes(pictures, SubtitleConversionContractTest.PGS)
        val output = contractOutputPath("mkv").also(paths::add)
        Remuxer.remux(pictures, output)
        val times = MediaSource.open(output).use { source ->
            source.openPacketReader(source.streams).use { reader -> generateSequence { reader.read() }.map { packet -> packet.use { it.ptsMicros } }.toList() }
        }
        assertEquals(listOf<Long?>(1_000_000, 2_000_000), times)
    }

    /** The lines of an app that made them itself. */
    @Test
    fun theLinesOfAnAppKeepTheirTimes() = runTest {
        val written = written("srt") { path ->
            MediaSink.open(path).use { sink ->
                val milliseconds = Rational(1, 1_000)
                val lines = sink.addPacketStream(CodecId.SubRip, timeBase = milliseconds)
                Packet.of("Hello".encodeToByteArray(), milliseconds, pts = 3_200, duration = 900, isKeyframe = true).use(lines::write)
            }
        }
        assertEquals(listOf("00:00:03,200 --> 00:00:04,100"), written)
    }

    private companion object {
        val CUE: ByteArray =
            "1\n00:00:00,000 --> 00:00:00,900\nFirst\n\n2\n00:00:01,000 --> 00:00:02,500\nHello there\n\n".encodeToByteArray()

        val LATE: ByteArray =
            "1\n00:00:02,000 --> 00:00:02,800\nFirst\n\n2\n00:00:03,000 --> 00:00:03,500\nSecond\n\n".encodeToByteArray()
    }
}
