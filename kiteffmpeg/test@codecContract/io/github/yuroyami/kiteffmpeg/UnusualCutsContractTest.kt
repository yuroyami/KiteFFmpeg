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

    /** A film whose one track of pictures is declared and empty is cut by its sound. The AVI came out empty, and the MP4 was refused. */
    @Test
    fun aCutOfAFilmWithoutItsPicturesHasTheSound() {
        for ((input, output) in listOf(
            generated("avi", *filmed, *encoded, "-bsf:v", "noise=drop=1") to "mkv",
            generated("mp4", *filmed, *encoded, "-bsf:v", "noise=drop=1", "-movflags", "+frag_keyframe+empty_moov") to "mkv",
            generated("mkv", *filmed, *encoded, "-bsf:v", "noise=drop=1") to "mkv",
        )) {
            val copy = contractOutput(output)
            runBlocking { Remuxer.remux(input, copy, startMicros = 5_200_000L, endMicros = 9_100_000L) }
            val span = span(copy, MediaType.Audio)
            assertTrue(abs(span.first) < 60 && span.last in 3_800L..3_950L, "$input: $span")
        }
    }

    /** A Matroska file of an attachment alone opens in no reader, so a cover that goes in alone is a film of one picture. */
    @Test
    fun aCoverThatIsCopiedAloneGivesAFileThatOpens() {
        val cover = generated("png", "-f", "lavfi", "-i", "color=red:s=32x32", "-frames:v", "1")
        val song = generated("m4a", "-f", "lavfi", "-i", "sine=440:r=48000:d=2", "-i", cover, "-map", "0", "-map", "1", "-c:a", "aac", "-c:v", "copy", "-disposition:v", "attached_pic")
        val picture = MediaSource.open(song).use { source -> source.streams.single { it.type == MediaType.Video }.index }
        val alone = contractOutput("mkv").also { runBlocking { Remuxer.remux(song, it, streamIndices = listOf(picture)) } }
        val merged = contractOutput("mkv").also { runBlocking { Remuxer.remux(listOf(RemuxInput(song, streamIndices = listOf(picture))), MediaOutput.path(it)) } }
        val cut = contractOutput("mkv").also { runBlocking { Remuxer.cut(RemuxInput(song, streamIndices = listOf(picture)), MediaOutput.path(it)) } }
        for (file in listOf(alone, merged, cut)) MediaSource.open(file).use { assertEquals(listOf(MediaType.Video), it.streams.map { stream -> stream.type }) }
    }

    /** An ID3 tag says whether a picture is the front or the back of the record. */
    @Test
    fun aCoverStaysTheFrontThroughMatroska() {
        val cover = generated("png", "-f", "lavfi", "-i", "color=red:s=32x32", "-frames:v", "1")
        val song = generated("mp3", "-f", "lavfi", "-i", "sine=440:r=48000:d=2", "-i", cover, "-map", "0", "-map", "1", "-c:a", "libmp3lame", "-c:v", "copy", "-metadata:s:v", "comment=Cover (front)")
        val last = listOf("mka", "mkv", "mp3").fold(song) { file, extension ->
            contractOutput(extension).also { runBlocking { Remuxer.remux(file, it) } }
        }
        assertEquals("Cover (front)", MediaSource.open(last).use { source -> source.streams.single { it.type == MediaType.Video }.metadata["comment"] })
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

    /** The headers of this film are damaged where they say how many pictures wait for others, so FFmpeg gives the first ones wrong times. */
    @Test
    fun aCopyThatFailsForItsTimesNamesTheStream() {
        val input = generated(
            "mkv", "-itsoffset", "12", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=2", "-f", "lavfi", "-i", "sine=440:r=48000:d=14", "-map", "0", "-map", "1",
            "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac",
        )
        val film = readContractBytes(input)
        // The parameter set behind the six bytes of an avcC and its length ends with that number.
        val headers = film.indices.first { film[it] == 1.toByte() && film[it + 4] == 0xFF.toByte() && film[it + 5] == 0xE1.toByte() && film[it + 8] == 0x67.toByte() }
        val end = headers + 8 + film[headers + 7]
        film.fill(0, end - 2, end)
        writeContractBytes(input, film)
        val output = contractOutput("mkv")
        val failure = assertFailsWith<FFmpegException> { runBlocking { Remuxer.remux(input, output) } }
        val message = assertIs<FFmpegError.InvalidArgument>(failure.error).message
        assertTrue("stream 0 of the input (video, h264)" in message && "decodes at 12." in message, message)
    }

    /** When the pictures of [file] show, in milliseconds from the first one, in their order on the screen. */
    private fun shown(file: String): List<Long> =
        readPackets(file, MediaType.Video).map { it.ptsMicros!! }.sorted().let { times -> times.map { (it - times.first() + 500) / 1000 } }

    /**
     * Matroska does not say when a picture decodes, and FFmpeg learns only from the first picture how many of them wait for others. When it
     * looks at the start of a film, the pictures of this one have not come yet, and it was refused.
     */
    @Test
    fun picturesThatStartLateAreCopiedOutOfMatroska() {
        val input = generated(
            "mkv", "-itsoffset", "12", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=4", "-f", "lavfi", "-i", "sine=440:r=48000:d=16", "-map", "0", "-map", "1",
            "-c:v", "libx264", "-pix_fmt", "yuv420p", "-g", "25", "-c:a", "aac",
        )
        for (extension in listOf("mkv", "mp4")) {
            val whole = contractOutput(extension).also { runBlocking { Remuxer.remux(input, it) } }
            assertEquals(List(100) { it * 40L }, shown(whole), extension)
            assertTrue(span(whole, MediaType.Video).first in 11_990L..12_030L, "${span(whole, MediaType.Video)}")
            val cut = contractOutput(extension).also { runBlocking { Remuxer.remux(input, it, startMicros = 13_500_000L, endMicros = 15_000_000L) } }
            assertEquals(List(shown(cut).size) { it * 40L }, shown(cut), extension)
        }
    }

    /** The same for slides, which lie behind their sound in the file. One of four came late there, at the time of the next one. */
    @Test
    fun aCutOfSlowSlidesKeepsTheirTimes() {
        val input = generated(
            "mkv", "-itsoffset", "6", "-f", "lavfi", "-i", "testsrc=s=320x240:r=1:d=50", "-f", "lavfi", "-i", "sine=440:r=48000:d=56", "-map", "0", "-map", "1",
            "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac",
        )
        for (extension in listOf("mkv", "mp4")) {
            val cut = contractOutput(extension).also { runBlocking { Remuxer.remux(input, it, startMicros = 20_000_000L, endMicros = 30_000_000L) } }
            assertEquals(List(24) { it * 1000L }, shown(cut).take(24), extension)
        }
    }

    /** Slides that have nothing in common wait for no other one, although their headers allow it. So the last one of a cut is the last one that shows in it. */
    @Test
    fun aCutOfSlidesThatShareNothingEndsWithItsLastOne() {
        val input = generated(
            "mkv", "-f", "lavfi", "-i", "nullsrc=s=64x64:r=1/5:d=50,geq=lum='random(1)*255':cb=128:cr=128", "-f", "lavfi", "-i", "sine=440:r=48000:d=50",
            "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac",
        )
        for (extension in listOf("mkv", "mp4")) {
            for ((range, slides) in listOf(2L to 5L to 1, 7L to 12L to 3, 11L to 20L to 4)) {
                val cut = contractOutput(extension).also { runBlocking { Remuxer.remux(input, it, startMicros = range.first * 1_000_000L, endMicros = range.second * 1_000_000L) } }
                assertEquals(List(slides) { it * 5_000L }, shown(cut), "$range into $extension")
            }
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

    /** The packet that holds the mark begins in the chapter before it, which was then listed for some milliseconds. */
    @Test
    fun aCopyThatStartsAtAMarkBeginsWithItsChapter() {
        val marks = contractOutput("txt")
        writeContractBytes(marks, ";FFMETADATA1\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=0\nEND=9412\ntitle=one\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=9412\nEND=20000\ntitle=two\n".encodeToByteArray())
        val book = generated("m4a", "-f", "lavfi", "-i", "sine=440:r=48000:d=20", "-i", marks, "-map", "0", "-map_metadata", "1", "-c:a", "aac")
        fun chapters(startMicros: Long): List<Pair<String?, Long>> {
            val output = contractOutput("mka")
            runBlocking { Remuxer.remux(book, output, startMicros = startMicros, endMicros = 14_750_000L) }
            return MediaSource.open(output).use { source -> source.chapters.map { it.title to it.startMicros / 1000 } }
        }
        assertEquals(listOf<Pair<String?, Long>>("two" to 0L), chapters(9_412_000L))
        // A listener who starts 90 ms before the mark asked for that chapter too.
        val both = chapters(9_322_000L)
        assertEquals(listOf<String?>("one", "two"), both.map { it.first })
        assertTrue(both[1].second in 80L..150L, "$both")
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

    /** The sound of [input] starts at 0, and its first picture shows at 8 s. */
    @Test
    fun aCutOfAHoleIsRefusedAndNamesIt() {
        val input = generated("mkv", "-f", "lavfi", "-i", "sine=440:r=48000:d=1", "-itsoffset", "8", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=2", "-map", "0", "-map", "1", *encoded)
        for (several in listOf(false, true)) {
            val output = contractOutput("mp4").also { writeContractBytes(it, "an earlier file".encodeToByteArray()) }
            val failure = assertFailsWith<FFmpegException> {
                runBlocking {
                    if (several) Remuxer.remux(RemuxInput(input, startMicros = 1_300_000L, endMicros = 4_100_000L), MediaOutput.path(output))
                    else Remuxer.remux(input, output, startMicros = 1_300_000L, endMicros = 4_100_000L)
                }
            }
            val message = assertIs<FFmpegError.InvalidArgument>(failure.error).message
            assertTrue("nothing between 1.300 s and 4.100 s" in message, message)
            assertContentEquals("an earlier file".encodeToByteArray(), readContractBytes(output))
        }
        // One picture that stays for 8 s is something.
        val slide = generated("mkv", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=1/8:d=24", "-c:v", "mpeg4", "-g", "1")
        val output = contractOutput("mkv")
        runBlocking { Remuxer.remux(slide, output, startMicros = 9_300_000L, endMicros = 12_100_000L) }
        assertEquals(1, readPackets(output, MediaType.Video).size)
    }

    @Test
    fun aJoinAndACutSayThatPicturesHaveNoKeyframeToo() {
        val whole = generated("mkv", *filmed, *encoded)
        val broken = generated("mkv", *filmed, *encoded, "-bsf:v", "noise=drop=key")
        val told = mutableListOf<LeftOutStream>()
        runBlocking { Remuxer.join(listOf(RemuxInput(whole), RemuxInput(broken)), MediaOutput.path(contractOutput("mkv")), onStreamLeftOut = told::add) }
        assertEquals(listOf(1 to MediaType.Video), told.map { it.input to it.stream.type })
        assertTrue("keyframe" in told.single().reason, told.single().reason)

        val refusal = assertFailsWith<FFmpegException> { runBlocking { Remuxer.cut(RemuxInput(broken, startMicros = 1_300_000L, endMicros = 3_000_000L), MediaOutput.path(contractOutput("mkv"))) } }
        assertTrue("keyframe" in refusal.message.orEmpty(), refusal.message)
    }

    @Test
    fun aRefusedTimeBeforeZeroHasOneSign() {
        val told = refusedTimes("the sound", Rational(1, 1000), shows = -20, decodes = -1020, before = -20)
        assertEquals("The times of the sound are out of order: a packet decodes at -1.020 s, and the one before it at -0.020 s", told)
    }
}
