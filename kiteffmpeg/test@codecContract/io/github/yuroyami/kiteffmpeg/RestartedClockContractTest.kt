package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A remux and a transcode hold the whole of an input whose clock starts again part way (#361). */
internal class RestartedClockContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** One clip of four seconds stored twice, as `cat a.ts a.ts` writes it. */
    private fun joined(vararg video: String): String {
        val clip = path("ts")
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=4", "-f", "lavfi", "-i", "sine=r=48000:d=4", "-c:v", *video, "-c:a", "aac", "-shortest"),
            clip,
        )
        val twice = path("ts")
        MediaOracle.generate(listOf("-f", "data", "-i", "concat:$clip|$clip", "-map", "0", "-c", "copy", "-f", "data"), twice)
        return twice
    }

    private fun assertHoldsBoth(output: String, input: String, packets: Boolean) {
        val times = TranscodeFixtures.decodedFrameTimes(output)
        assertTrue(times.size in 200..201, "$output shows ${times.size} pictures")
        assertTrue(times.last() in 7_900_000L..8_100_000L, "the last picture shows at ${times.last()} us")
        times.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue(b - a in 1L..85_000L, "picture ${i + 1} comes ${b - a} us after the one before it") }
        val samples = TranscodeFixtures.decodedSampleCount(output)
        assertTrue(abs(samples - 2 * 4 * 48_000L) <= 4 * 1024, "$output holds $samples samples")
        if (packets) {
            for (type in listOf(MediaType.Video, MediaType.Audio)) {
                assertEquals(readPackets(input, type).size, readPackets(output, type).size, "$type packets of $output")
            }
        }
    }

    @Test
    fun aRemuxOfJoinedFilesHoldsBoth() {
        for (bFrames in listOf("0", "2")) {
            val input = joined("libx264", "-g", "25", "-bf", bFrames)
            for (extension in listOf("mp4", "mkv")) {
                val output = path(extension)
                runBlocking { Remuxer.remux(input, output) }
                assertHoldsBoth(output, input, packets = true)
            }
        }
    }

    @Test
    fun aTranscodeOfJoinedFilesHoldsBoth() {
        val input = joined("libx264", "-g", "25", "-bf", "2")
        val output = path("mp4")
        runBlocking {
            Transcoder.transcode(input, output, spec = TranscodeFixtures.videoSpec(Rational(25, 1)), audioSpec = TranscodeFixtures.pcmSpec(48_000, 1))
        }
        assertHoldsBoth(output, input, packets = false)
    }

    /** The time from the first picture to the first sound of [output], in microseconds. */
    private fun soundBehindPictures(output: String): Long = readPackets(output, MediaType.Audio).mapNotNull { it.ptsMicros }.min() -
        readPackets(output, MediaType.Video).mapNotNull { it.ptsMicros }.min()

    /** An intro has no sound, and the sound of the film behind it begins a little before the pictures. */
    @Test
    fun theSoundOfAFilmBehindASilentIntroStaysWithItsPictures() {
        val intro = path("ts")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=6", "-c:v", "mpeg2video", "-g", "25"), intro)
        val film = path("ts")
        val sources = listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=8", "-f", "lavfi", "-i", "sine=r=48000:d=8")
        MediaOracle.generate(sources + listOf("-vf", "select='gte(t,0.6)'", "-c:v", "mpeg2video", "-g", "25", "-c:a", "mp2"), film)
        val input = path("ts").also { writeContractBytes(it, readContractBytes(intro) + readContractBytes(film)) }
        for (copies in listOf(true, false)) {
            val output = path("mkv")
            runBlocking {
                if (copies) Remuxer.remux(input, output) else Transcoder.transcode(input, output, VideoEncoderSpec(CodecId.Mpeg4), audioSpec = AudioEncoderSpec(CodecId.Aac))
            }
            // The film begins behind the intro, with its pictures there.
            assertTrue(abs(soundBehindPictures(output) - 5_400_000L) < 100_000L, "copies $copies: the sound is ${soundBehindPictures(output)} us behind")
        }
    }

    /** x264 looks far ahead, so with a picture every 10 s the first one stands behind all the sound. */
    @Test
    fun picturesThatStandFarBehindTheSoundStayWithIt() {
        val input = path("ts")
        val sources = listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=1/10:d=120", "-f", "lavfi", "-i", "sine=r=48000:d=120")
        MediaOracle.generate(sources + listOf("-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac"), input)
        val output = path("mkv")
        runBlocking { Transcoder.transcode(input, output, VideoEncoderSpec(CodecId.Mpeg4), audioSpec = AudioEncoderSpec(CodecId.Aac)) }
        // The output has a picture a second, so one can be half a second off.
        assertTrue(abs(soundBehindPictures(output)) < 600_000L, "the sound is ${soundBehindPictures(output)} us behind the pictures")
        assertTrue(readPackets(output, MediaType.Video).mapNotNull { it.ptsMicros }.max() < 121_000_000L)
    }

    /** A reader gives what the file says, for a caller with a clock of its own. */
    @Test
    fun aPacketReaderKeepsTheTimesOfTheFile() {
        val input = joined("libx264", "-g", "25", "-bf", "0")
        val times = readPackets(input, MediaType.Video).mapNotNull { it.dtsMicros }
        assertEquals(1, times.zipWithNext().count { (a, b) -> b < a })
    }

    /** Several sources of one file, each with one stream, agree about the time behind the restart. */
    @OptIn(KiteFFmpegLowLevelApi::class)
    @Test
    fun sourcesThatReadOneStreamEachMoveTogether() {
        // Its sound is half a second shorter than its picture, so each alone would find another shift.
        val clip = path("ts")
        val parts = listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=2", "-f", "lavfi", "-i", "sine=r=48000:d=1.5")
        MediaOracle.generate(parts + listOf("-c:v", "mpeg4", "-g", "25", "-c:a", "mp2"), clip)
        val input = path("ts")
        MediaOracle.generate(listOf("-f", "data", "-i", "concat:$clip|$clip", "-map", "0", "-c", "copy", "-f", "data"), input)
        fun times(vararg types: MediaType, mends: Boolean, startMicros: Long = 0L): Map<MediaType, List<Long>> = runBlocking {
            MediaSource.open(input).use { source ->
                val all = source.streams
                if (mends) source.mendClock(all)
                if (startMicros > 0) source.seekMicros(startMicros)
                val read = mutableMapOf<MediaType, MutableList<Long>>()
                source.decodeStreams(all.filter { it.type in types }).collect { frame ->
                    frame.use { read.getOrPut(source.streams[it.info.streamIndex].type) { mutableListOf() } += rescaleQ(it.info.pts, it.info.timeBase, Rational.Microseconds) - source.startTimeMicros }
                }
                read
            }
        }
        val both = times(MediaType.Video, MediaType.Audio, mends = true)
        assertEquals(both[MediaType.Video], times(MediaType.Video, mends = true)[MediaType.Video])
        assertEquals(both[MediaType.Audio], times(MediaType.Audio, mends = true)[MediaType.Audio])
        val pictures = both.getValue(MediaType.Video)
        assertEquals(100, pictures.size)
        assertTrue(pictures.zipWithNext().all { (a, b) -> b - a in 39_000L..41_000L }, "$pictures")
        // The sound of the second clip starts with its picture again.
        val behind = both.getValue(MediaType.Audio).first { it > 1_600_000L }
        assertTrue(abs(behind - pictures[50]) < 100_000L, "the sound goes on at $behind us, the picture at ${pictures[50]} us")
        // Behind a seek too, and without the call the times are those of the file.
        assertEquals(times(MediaType.Video, MediaType.Audio, mends = true, startMicros = 1_000_000L)[MediaType.Audio], times(MediaType.Audio, mends = true, startMicros = 1_000_000L)[MediaType.Audio])
        assertEquals(1, times(MediaType.Video, mends = false).getValue(MediaType.Video).zipWithNext().count { (a, b) -> b < a })
        runBlocking {
            MediaSource.open(input).use { source ->
                val packets = mutableListOf<Long>()
                source.mendClock(source.streams)
                source.openPacketReader(listOf(source.primaryVideo!!)).use { reader ->
                    assertFailsWith<IllegalStateException> { source.mendClock(emptyList()) }
                    while (true) packets += (reader.read() ?: break).use { it.ptsMicros!! - source.startTimeMicros }
                }
                assertEquals(pictures, packets)
                source.mendClock(emptyList())
                source.seekMicros(0)
                source.openPacketReader(listOf(source.primaryVideo!!)).use { reader ->
                    assertEquals(1, generateSequence { reader.read() }.map { packet -> packet.use { it.dtsMicros!! } }.zipWithNext().count { (a, b) -> b < a })
                }
            }
        }
    }

    /** One wrong bit in the time of a picture made the output hold the one before it for minutes, and lose those behind it. */
    @Test
    fun aTranscodeKeepsThePicturesBehindADamagedTime() {
        fun shown(film: ByteArray, endMicros: Long): List<Pair<Long, Byte>> {
            val input = path("ts").also { writeContractBytes(it, film) }
            val output = path("mkv")
            val options = TranscodeOptions(
                spec = VideoEncoderSpec(CodecId.Mpeg4, frameRate = Rational(25, 1)), audioSpec = AudioEncoderSpec(CodecId.Aac), endMicros = endMicros,
            )
            runBlocking { Transcoder.transcode(MediaInput.path(input), MediaOutput.path(output), options) }
            return MediaSource.open(output).use { source ->
                runBlocking { source.decodedFrames(checkNotNull(source.primaryVideo)).toList() }.map { frame -> frame.use { it.info.pts to it.copyPlanesToByteArray()[0] } }
            }
        }
        for ((endMicros, pictures) in listOf(Long.MAX_VALUE to SmallTs.PICTURES, 500_000L to 12)) {
            val whole = shown(SmallTs.bytes, endMicros)
            assertEquals(pictures, whole.size)
            for (bit in listOf(20, 24, 32)) assertEquals(whole, shown(SmallTs.damaged(bit), endMicros), "bit $bit up to $endMicros")
        }
    }

    /** No picture comes for 25 seconds and the sound goes on, so the pictures behind the pause stay beside their sound. */
    @Test
    fun aPauseOfThePicturesStaysInACopyAndATranscode() {
        val input = path("ts").also { writeContractBytes(it, SmallTs.paused) }
        fun times(file: String): List<Long> {
            val packets = readPackets(file, MediaType.Audio) + readPackets(file, MediaType.Video)
            return packets.map { it.ptsMicros!! - packets[0].ptsMicros!! }
        }
        val copy = path("mkv")
        runBlocking { Remuxer.remux(input, copy) }
        val (stated, copied) = times(input) to times(copy)
        assertEquals(9 + SmallTs.PICTURES, copied.size)
        // Matroska counts whole milliseconds.
        stated.zip(copied).forEachIndexed { i, (a, b) -> assertTrue(abs(a - b) <= 1_000L, "packet $i shows at $b us, not at $a us") }

        val output = path("mkv")
        val options = TranscodeOptions(spec = VideoEncoderSpec(CodecId.Mpeg4, frameRate = Rational(25, 1)), audioSpec = AudioEncoderSpec(CodecId.Aac))
        runBlocking { Transcoder.transcode(MediaInput.path(input), MediaOutput.path(output), options) }
        val greys = MediaSource.open(output).use { source ->
            runBlocking { source.decodedFrames(checkNotNull(source.primaryVideo)).toList() }.map { frame -> frame.use { it.copyPlanesToByteArray()[0].toInt() and 0xFF } }
        }
        assertEquals(SmallTs.PICTURES + 25 * 25, greys.size)
        val middle = (SmallTs.greyOf(SmallTs.AFTER_PAUSE - 1) + SmallTs.greyOf(SmallTs.AFTER_PAUSE)) / 2
        assertEquals(SmallTs.AFTER_PAUSE + 25 * 25, greys.indexOfFirst { it > middle })
    }

    /** Where two clips of a list join, the sound steps back, because it ended after the picture. */
    @Test
    fun aRemuxOfAListOfClipsHoldsAll() {
        val clips = listOf(2, 3).map { seconds ->
            val clip = path("mp4")
            MediaOracle.generate(
                listOf(
                    "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=$seconds", "-f", "lavfi", "-i", "sine=r=48000:d=$seconds.05",
                    "-c:v", "libx264", "-bf", "0", "-c:a", "aac",
                ),
                clip,
            )
            clip
        }
        val text = "ffconcat version 1.0\n" + clips.joinToString("") { "file '$it'\n" }
        val list = materializeContractMedia(text.encodeToByteArray(), sha256Hex(text.encodeToByteArray())).also(paths::add)
        val output = path("mp4")
        runBlocking { Remuxer.remux(list, mapOf("safe" to "0"), output) }
        assertEquals(125, TranscodeFixtures.decodedFrameTimes(output).size)
        assertEquals(clips.sumOf { readPackets(it, MediaType.Audio).size }, readPackets(output, MediaType.Audio).size)
    }
}
