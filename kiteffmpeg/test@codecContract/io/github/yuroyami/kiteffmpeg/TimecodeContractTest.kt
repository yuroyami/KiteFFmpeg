package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.Mp4Layout
import io.github.yuroyami.kiteffmpeg.dsl.MuxOptions
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The timecode that a MOV and an MP4 state for their first picture (#567). */
class TimecodeContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun startOf(file: String): Timecode? = MediaSource.open(file).use { checkNotNull(it.primaryVideo).startTimecode }

    @Test
    fun aCopyStatesTheTimecodeOfItsInput() {
        val input = path("mov")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=30000/1001:d=1", "-c:v", "mpeg4", "-timecode", "01:02:03;12"), input)
        val expected = Timecode.of(1, 2, 3, 12, Rational.Fps2997, dropFrame = true)
        assertEquals(expected, startOf(input))
        for (extension in listOf("mov", "mp4")) {
            val copy = path(extension)
            runBlocking { Remuxer.remux(input, copy) }
            assertEquals(expected, startOf(copy), extension)
        }
    }

    /** The first picture of a cut has a later timecode than the one of the file. */
    @Test
    fun aCutStatesTheTimecodeOfItsFirstPicture() {
        val input = path("mov")
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=30000/1001:d=6", "-f", "lavfi", "-i", "sine=d=6", "-c:v", "mpeg4", "-g", "30", "-bf", "2", "-c:a", "aac", "-timecode", "01:02:03;12"),
            input,
        )
        val start = checkNotNull(startOf(input))
        val keyframe = start + 60
        val exact = start + 75
        for (extension in listOf("mov", "mp4", "mkv")) {
            val copy = path(extension)
            // Picture 75 shows at 2.5025 s, and the keyframe before it is picture 60.
            runBlocking { Remuxer.remux(input, copy, startMicros = 2_502_500L) }
            assertEquals(keyframe, startOf(copy), "copy into $extension")
            val merged = path(extension)
            runBlocking { Remuxer.remux(listOf(RemuxInput(MediaInput.path(input), startMicros = 2_502_500L)), MediaOutput.path(merged)) }
            assertEquals(keyframe, startOf(merged), "several inputs into $extension")
            val joined = path(extension)
            runBlocking { Remuxer.join(listOf(RemuxInput(MediaInput.path(input), startMicros = 2_502_500L), RemuxInput(MediaInput.path(input))), MediaOutput.path(joined)) }
            assertEquals(keyframe.frameNumber, startOf(joined)?.frameNumber, "join into $extension")
            val encoded = path(extension)
            runBlocking { Transcoder.transcode(input, encoded, spec = VideoEncoderSpec(codec = CodecId.Mpeg4), startMicros = 2_502_500L) }
            assertEquals(exact, startOf(encoded), "encode into $extension")
            val named = path(extension)
            runBlocking { Remuxer.remux(input, named, startMicros = 2_502_500L, metadata = mapOf("timecode" to "05:00:00;00")) }
            assertEquals("05:00:00;00", MediaSource.open(named).use { it.startTimecode }.toString(), "named in $extension")
        }
    }

    private fun remux(input: String, extension: String, startMicros: Long, streams: List<Int>? = null, metadata: Map<String, String> = emptyMap()): String =
        path(extension).also { runBlocking { Remuxer.remux(input, it, streams, startMicros, metadata = metadata) } }

    private fun picturesOf(file: String): List<Timecode?> =
        MediaSource.open(file).use { source -> source.streams.filter { it.type == MediaType.Video }.map { it.startTimecode } }

    /** The header waits for the picture whose timecode it states. */
    @Test
    fun aPictureThatBeginsLateKeepsItsTimecode() {
        val input = path("mov")
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "sine=d=8", "-itsoffset", "4", "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=4",
                "-fps_mode", "passthrough", "-c:v", "mpeg4", "-g", "25", "-c:a", "aac", "-timecode", "10:00:00:00",
            ),
            input,
        )
        assertEquals(4_000_000L, MediaSource.open(input).use { checkNotNull(it.primaryVideo).startTimeMicros })
        for (extension in listOf("mov", "mkv")) assertEquals("10:00:00:00", startOf(remux(input, extension, 1_000_000L)).toString(), extension)
    }

    @Test
    fun eachCameraKeepsItsOwnTimecode() {
        val input = path("mov")
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=6", "-f", "lavfi", "-i", "testsrc=s=160x120:r=25:d=6", "-map", "0", "-map", "1",
                "-c:v", "mpeg4", "-g", "25", "-metadata:s:v:0", "timecode=01:00:00:00", "-metadata:s:v:1", "timecode=02:00:00:00",
            ),
            input,
        )
        assertEquals(listOf("01:00:00:00", "02:00:00:00"), picturesOf(input).map { it.toString() })
        for (extension in listOf("mov", "mkv")) {
            assertEquals(listOf("02:00:03:00"), picturesOf(remux(input, extension, 3_000_000L, listOf(1))).map { it.toString() }, extension)
            assertEquals(listOf("01:00:03:00", "02:00:03:00"), picturesOf(remux(input, extension, 3_000_000L, listOf(0, 1))).map { it.toString() }, extension)
        }
    }

    /** A MOV gives a timecode of the file to every picture in it, so the file must not state one for two cameras. */
    @Test
    fun theTimecodeOfAFileDoesNotReachItsSecondCamera() {
        val input = path("mkv")
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=6", "-f", "lavfi", "-i", "testsrc=s=160x120:r=25:d=6", "-map", "0", "-map", "1",
                "-c:v", "mpeg4", "-g", "25", "-metadata", "timecode=01:00:00:00",
                "-metadata:s:v:0", "timecode=01:00:00:00", "-metadata:s:v:1", "timecode=02:00:00:00",
            ),
            input,
        )
        for (extension in listOf("mov", "mkv")) {
            assertEquals(listOf("01:00:00:00", "02:00:00:00"), picturesOf(remux(input, extension, 0L, listOf(0, 1))).map { it.toString() }, extension)
            assertEquals(listOf("01:00:03:00", "02:00:03:00"), picturesOf(remux(input, extension, 3_000_000L, listOf(0, 1))).map { it.toString() }, extension)
            assertEquals("02:00:00:00", startOf(remux(input, extension, 0L, listOf(1))).toString(), extension)
        }
    }

    /** FFmpeg gives a copied track of timecodes to the first picture, whichever film it belongs to. */
    @Test
    fun eachFilmOfAMergeKeepsItsOwnTimecode() {
        fun film(extension: String, timecode: String?) = path(extension).also {
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=3", "-c:v", "mpeg4", "-g", "25") + (if (timecode == null) emptyList() else listOf("-timecode", timecode)), it)
        }
        val (three, four) = film("mov", "03:00:00:00") to film("mov", "04:00:00:00")
        val none = film("mov", null)
        val matroska = film("mkv", "01:00:00:00")
        fun merged(extension: String, vararg films: Pair<String, Long>): List<String?> {
            val output = path(extension)
            runBlocking { Remuxer.remux(films.map { (film, start) -> RemuxInput(MediaInput.path(film), startMicros = start) }, MediaOutput.path(output)) }
            return picturesOf(output).map { it?.toString() }
        }
        assertEquals(listOf("03:00:01:00", "04:00:00:00"), merged("mov", three to 1_000_000L, four to 0L))
        assertEquals(listOf("03:00:00:00", "04:00:00:00"), merged("mov", three to 0L, four to 0L))
        assertEquals(listOf("03:00:00:00", "04:00:01:00"), merged("mov", three to 0L, four to 1_000_000L))
        assertEquals(listOf(null, "03:00:00:00"), merged("mov", none to 0L, three to 0L))
        assertEquals(listOf("01:00:00:00", "03:00:00:00"), merged("mov", matroska to 0L, three to 0L))
        assertEquals(listOf("01:00:00:00", null), merged("mov", matroska to 0L, none to 0L))
        assertEquals(listOf(null, "01:00:00:00"), merged("mov", none to 0L, matroska to 0L))
        val twoCameras = path("mov").also { runBlocking { Remuxer.remux(listOf(three, four).map { film -> RemuxInput(MediaInput.path(film)) }, MediaOutput.path(it)) } }
        assertEquals(listOf("03:00:00:00", "04:00:00:00"), picturesOf(remux(twoCameras, "mov", 0L)).map { it?.toString() })
    }

    @Test
    fun aNamedTimecodeWinsInAWholeCopyToo() {
        val input = path("mov")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=1", "-c:v", "mpeg4", "-timecode", "01:02:03:12"), input)
        for (extension in listOf("mov", "mkv")) {
            assertEquals("05:00:00:00", startOf(remux(input, extension, 0L, metadata = mapOf("timecode" to "05:00:00:00"))).toString(), extension)
            assertNull(startOf(remux(input, extension, 0L, metadata = mapOf("timecode" to ""))), extension)
        }
    }

    /** At another rate the same second has other numbers. */
    @Test
    fun anotherFrameRateHasOtherNumbers() {
        val input = path("mov")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=5", "-c:v", "mpeg4", "-g", "25", "-timecode", "10:00:00:00"), input)
        for (start in listOf(0L to "10:00:00:00", 3_800_000L to "10:00:03:40")) {
            val output = path("mov")
            runBlocking { Transcoder.transcode(input, output, spec = VideoEncoderSpec(codec = CodecId.Mpeg4, frameRate = Rational(50, 1)), startMicros = start.first) }
            assertEquals(start.second, startOf(output).toString())
        }
        val drop = path("mov")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=30000/1001:d=2", "-c:v", "mpeg4", "-timecode", "01:02:03;12"), drop)
        val slower = path("mov")
        runBlocking { Transcoder.transcode(drop, slower, spec = VideoEncoderSpec(codec = CodecId.Mpeg4, frameRate = Rational.Fps25)) }
        assertEquals("01:02:03:10", startOf(slower).toString())
    }

    /** FFmpeg's reader states the clock of the file as the rate of its pictures. */
    @Test
    fun rawDvHasATimecode() {
        val input = path("dv")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=720x576:r=25:d=2", "-pix_fmt", "yuv420p", "-c:v", "dvvideo", "-timecode", "10:00:00:00"), input)
        MediaSource.open(input).use { source ->
            assertEquals(Rational.Fps25, source.primaryVideo?.video?.frameRate)
            assertEquals("10:00:00:00", source.startTimecode.toString())
        }
        val output = path("mp4")
        runBlocking { Transcoder.transcode(input, output, spec = VideoEncoderSpec(codec = CodecId.Mpeg4), startMicros = 1_000_000L) }
        assertEquals("10:00:01:00", startOf(output).toString())
    }

    /** MXF states it for the file, and at ten pictures a second FFmpeg writes one digit. */
    @Test
    fun aTimecodeIsFoundWhereverTheFileKeepsIt() {
        val film = path("mxf")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=720x576:r=25:d=1", "-c:v", "mpeg2video", "-timecode", "10:00:00:05"), film)
        assertEquals(Timecode.of(10, 0, 0, 5, Rational.Fps25), MediaSource.open(film).use { it.startTimecode })
        val slow = path("mov")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=10:d=1", "-c:v", "mpeg4", "-timecode", "10:00:00:05"), slow)
        assertEquals(Timecode.of(10, 0, 0, 5, Rational(10, 1)), startOf(slow))
    }

    /** A second of pictures, and another one after each 10 hours. Matroska states their rate, whatever lies between them. */
    private fun longFilm(hours: Int, vararg options: String): String = path("mkv").also {
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=64x64:r=30000/1001:d=${1 + hours / 10},setpts=PTS+floor(N/30)*36000/TB",
                "-fps_mode", "passthrough", "-c:v", "mpeg4", "-g", "15", "-timecode", "01:00:00;00", *options,
            ),
            it,
        )
    }

    /** What [file] states as its timecode. The rate of so few pictures in so many hours is too low to read it at. */
    private fun textIn(file: String): String? = MediaSource.open(file).use { checkNotNull(it.primaryVideo).metadata["timecode"] }

    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun countPictures(file: String): Int = MediaSource.open(file).use { source ->
        source.openPacketReader(listOf(checkNotNull(source.primaryVideo))).use { reader -> generateSequence { reader.read() }.onEach { it.close() }.count() }
    }

    /** FFmpeg counts the length of that track in 31 bits, which are 19.9 hours at this rate, and ends the process on more. */
    @Test
    fun aFilmThatItsTimecodeTrackCannotCountGoesWithoutOne() {
        val film = longFilm(hours = 20)
        for (extension in listOf("mov", "mp4")) {
            val left = ArrayList<LeftOutStream>()
            val copy = path(extension).also { runBlocking { Remuxer.remux(film, it, onStreamLeftOut = left::add) } }
            assertNull(textIn(copy), extension)
            assertEquals(90, countPictures(copy), extension)
            assertEquals(listOf(MediaType.Data to "01:00:00;00"), left.map { it.stream.type to it.stream.metadata["timecode"] }, extension)
            assertTrue("timecode" in left.single().reason, left.single().reason)
            val merged = path(extension).also { runBlocking { Remuxer.remux(listOf(RemuxInput(MediaInput.path(film))), MediaOutput.path(it), onStreamLeftOut = left::add) } }
            assertNull(textIn(merged), extension)
            assertEquals(left[0], left[1], extension)
            val transcoded = path(extension).also { runBlocking { Transcoder.transcode(MediaInput.path(film), MediaOutput.path(it), TranscodeOptions(videoCopy = true)) } }
            assertNull(textIn(transcoded), extension)
            assertNull(textIn(remux(film, extension, 0L, metadata = mapOf("timecode" to "05:00:00;00"))), extension)
            // The index of fragments goes out before their pictures, so nothing there says how long the film is.
            val split = path(extension).also { runBlocking { Remuxer.remux(MediaInput.path(film), MediaOutput.path(it, MuxOptions(Mp4Layout.Fragmented)), onStreamLeftOut = left::add) } }
            assertEquals("01:00:00;00", textIn(split), extension)
            assertEquals(2, left.size, extension)
        }
    }

    /** Each film is short enough for the track, and both together are not. */
    @Test
    fun aJoinThatItsTimecodeTrackCannotCountGoesWithoutOne() {
        val film = longFilm(hours = 10)
        val left = ArrayList<LeftOutStream>()
        val joined = path("mov").also { runBlocking { Remuxer.join(listOf(film, film).map { film -> RemuxInput(MediaInput.path(film)) }, MediaOutput.path(it), onStreamLeftOut = left::add) } }
        assertNull(textIn(joined))
        assertEquals(120, countPictures(joined))
        assertEquals(listOf(0 to "01:00:00;00"), left.map { it.input to it.stream.metadata["timecode"] })
        assertEquals("01:00:00;00", textIn(remux(film, "mov", 0L)))
    }

    /** Nothing says how long a recording is that still runs, so the copy stops where the track is full. */
    @Test
    fun aFilmOfUnknownLengthStopsWhereItsTimecodeTrackIsFull() {
        val film = longFilm(hours = 20, "-live", "1")
        for (extension in listOf("mov", "mp4")) {
            for (layout in listOf(null, Mp4Layout.CrashSafe)) {
                val copy = path(extension)
                val failure = assertFailsWith<FFmpegException> { runBlocking { Remuxer.remux(MediaInput.path(film), MediaOutput.path(copy, MuxOptions(layout))) } }
                assertIs<FFmpegError.Unsupported>(failure.error)
                assertTrue("write_tmcd=0" in failure.error.message, failure.error.message)
                assertEquals("01:00:00;00", textIn(copy), "$extension $layout")
                assertEquals(60, countPictures(copy), "$extension $layout")
                val without = path(extension)
                runBlocking { Remuxer.remux(MediaInput.path(film), MediaOutput.path(without, MuxOptions(layout, options = mapOf("write_tmcd" to "0")))) }
                assertNull(textIn(without), "$extension $layout")
                assertEquals(90, countPictures(without), "$extension $layout")
            }
        }
    }

    @Test
    fun aSinkWritesATimecode() {
        for (extension in listOf("mov", "mp4")) {
            val timecode = Timecode.of(10, 0, 59, 24, Rational.Fps25)
            val output = path(extension)
            MediaSink.open(output).use { sink ->
                sink.setStartTimecode(timecode)
                val video = sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational.Fps25))
                repeat(5) { i -> TranscodeFixtures.texturedPicture(i, i * 40_000L).use { video.encode(it) } }
            }
            assertEquals(timecode, startOf(output), extension)
            assertEquals("10:01:00:00", (timecode + 1).toString())
        }
        val without = path("mp4")
        MediaSink.open(without).use { sink ->
            val video = sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational.Fps25))
            TranscodeFixtures.texturedPicture(0, 0L).use { video.encode(it) }
        }
        assertNull(startOf(without))
    }
}
