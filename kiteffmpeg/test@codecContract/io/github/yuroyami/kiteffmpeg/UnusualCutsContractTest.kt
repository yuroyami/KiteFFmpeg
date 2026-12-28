package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Copies and cuts of films that lack something: pictures, keyframes, or anything at all where the cut is. */
@OptIn(KiteFFmpegLowLevelApi::class)
class UnusualCutsContractTest : ContractFiles() {
    private fun generated(extension: String, vararg arguments: String): String =
        contractOutput(extension).also { MediaOracle.generate(listOf(*arguments), it) }

    private val filmed = arrayOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=20", "-f", "lavfi", "-i", "sine=440:r=48000:d=20")
    private val encoded = arrayOf("-c:v", "libx264", "-pix_fmt", "yuv420p", "-bf", "0", "-g", "50", "-sc_threshold", "0", "-c:a", "aac")

    /** When the first packet of [type] in [file] shows and the last one, in milliseconds of the clock of the file. */
    private fun span(file: String, type: MediaType): LongRange {
        val packets = readPackets(file, type)
        return packets.minOf { it.ptsMicros!! } / 1000..packets.maxOf { it.ptsMicros!! } / 1000
    }

    /** A cover was copied into Matroska as a film of one picture, and every cut of that file began at its keyframe, at 0. */
    @Test
    fun aCopiedCoverLeadsNoCutOfAMatroskaFile() {
        val cover = generated("png", "-f", "lavfi", "-i", "color=red:s=32x32", "-frames:v", "1")
        val song = generated("m4a", "-f", "lavfi", "-i", "sine=440:r=48000:d=20", "-i", cover, "-map", "0", "-map", "1", "-c:a", "aac", "-c:v", "copy", "-disposition:v", "attached_pic")
        for (extension in listOf("mka", "mkv")) {
            val copy = contractOutput(extension)
            val told = mutableListOf<LeftOutStream>()
            runBlocking { Remuxer.remux(song, copy, onStreamLeftOut = told::add) }
            assertTrue(told.isEmpty(), "$told")
            MediaSource.open(copy).use { source ->
                val picture = source.streams.single { it.type == MediaType.Video }
                assertTrue(picture.disposition.attachedPicture)
                assertContentEquals(readContractBytes(cover), source.withStream(picture) { it.coverBytes() })
            }
            // Again, as a file that has its cover so.
            val again = contractOutput(extension).also { runBlocking { Remuxer.remux(copy, it) } }
            val cut = contractOutput("mp4")
            runBlocking { Remuxer.remux(again, cut, startMicros = 6_200_000L, endMicros = 13_900_000L) }
            val span = span(cut, MediaType.Audio)
            assertTrue(span.last in 7_600L..7_800L, "$extension: $span")
        }
    }

    @Test
    fun aFilmWithoutAKeyframeSaysThatItsPicturesAreLeftOut() {
        val input = generated("mkv", *filmed, *encoded, "-bsf:v", "noise=drop=key")
        for (several in listOf(false, true)) {
            val told = mutableListOf<LeftOutStream>()
            val output = contractOutput("mp4")
            runBlocking {
                if (several) Remuxer.remux(listOf(RemuxInput(input)), MediaOutput.path(output), onStreamLeftOut = told::add)
                else Remuxer.remux(input, output, onStreamLeftOut = told::add)
            }
            assertEquals(listOf(MediaType.Video), told.map { it.stream.type })
            assertTrue("keyframe" in told.single().reason, told.single().reason)
            assertTrue(readPackets(output, MediaType.Audio).size > 900)
        }
    }

    /** The timecode of a MOV is one packet that lasts as long as the film, and AVI stated that length for every cut. */
    @Test
    fun aCutIntoAnAviStatesItsOwnLength() {
        val input = generated("mov", *filmed, *encoded, "-timecode", "10:00:00:00", "-video_track_timescale", "25")
        val output = contractOutput("avi")
        val told = mutableListOf<LeftOutStream>()
        runBlocking { Remuxer.remux(input, output, endMicros = 8_000_000L, onStreamLeftOut = told::add) }
        val length = MediaSource.open(output).use { checkNotNull(it.durationMicros) }
        assertTrue(length in 7_900_000L..8_100_000L, "$length us")
        assertEquals(listOf(MediaType.Data), told.map { it.stream.type })
    }

    /** An app that seeks and feeds the packets itself. */
    @Test
    fun aFlacFileFromTheMiddleOfAnotherStatesItsOwnLength() {
        val input = generated("flac", "-f", "lavfi", "-i", "sine=440:r=48000:d=20")
        val output = contractOutput("flac")
        MediaSource.open(input).use { source ->
            runBlocking { source.seekMicros(12_000_000L) }
            MediaSink.open(output).use { sink ->
                val copy = sink.addCopyStream(source, source.streams.single())
                source.openPacketReader(source.streams).use { reader -> while (true) (reader.read() ?: break).use(copy::write) }
            }
        }
        val length = MediaSource.open(output).use { checkNotNull(it.durationMicros) }
        assertTrue(length in 7_800_000L..8_400_000L, "$length us")
    }
}
