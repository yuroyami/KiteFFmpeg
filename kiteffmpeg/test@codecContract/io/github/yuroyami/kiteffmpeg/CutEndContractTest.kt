package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A cut stops reading once every stream with a timeline has passed its end (#233). A song's cover
 * picture, a video stream with one packet at the start, was the lead of the cut and never passed
 * the end, so trimming the first second of a song read the whole file.
 */
internal class CutEndContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** [bytes] read through, counting what was read. */
    private class CountingBytes(private val bytes: ByteArray) : MediaByteSource {
        private var position = 0
        var read = 0L
        override val size: Long get() = bytes.size.toLong()
        override val seekable: Boolean = true

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return -1
            val count = minOf(length, bytes.size - position)
            bytes.copyInto(into, offset, position, position + count)
            position += count
            read += count
            return count
        }

        override fun seek(position: Long) {
            this.position = position.toInt()
        }

        override fun close(): Unit = Unit
    }

    private class DiscardingSink : MediaByteSink {
        override val seekable: Boolean = false
        override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
        override fun seek(position: Long) = error("this sink cannot seek")
        override fun flush() = Unit
        override fun close() = Unit
    }

    @Test
    fun aCutOfASongWithACoverStopsReadingAtItsEnd() {
        // Sixty seconds of AAC in an M4A with a cover picture, made by the host's ffmpeg, which reads
        // the cover back as an attached picture.
        val song = path("m4a")
        val sound = path("m4a")
        val cover = path("jpg")
        // In three steps, because the ffmpeg command line ends the whole output with a one-frame cover.
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=60", "-c:a", "aac", "-b:a", "128k"),
            sound,
        )
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "color=c=red:s=64x64:d=1", "-frames:v", "1"), cover)
        MediaOracle.generate(
            listOf(
                "-i", sound, "-i", cover, "-map", "0", "-map", "1", "-c", "copy",
                "-disposition:v", "attached_pic", "-movflags", "+faststart",
            ),
            song,
        )
        val bytes = readContractBytes(song)
        val probe = MediaSource.open(song).use { source -> source.streams.map { it.type to it.disposition.attachedPicture } }
        assertTrue((MediaType.Video to true) in probe, "the song carries no cover, so this proves nothing: $probe")
        val input = CountingBytes(bytes)
        runBlocking {
            Remuxer.remux(input = { input }, output = DiscardingSink(), format = "matroska", endMicros = 1_000_000L)
        }
        assertTrue(input.read < bytes.size / 4, "a one second cut read ${input.read} of ${bytes.size} bytes")
    }

    /** The sound of this film ends long before the cut does, so it never passes the end (#416). */
    @Test
    fun aTranscodedCutStopsReadingWhereASoundIsMissing() {
        val film = path("mkv")
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=size=64x64:rate=25:duration=60", "-f", "lavfi", "-i", "sine=duration=2",
                "-c:v", "mpeg4", "-bf", "2", "-c:a", "aac",
            ),
            film,
        )
        val bytes = readContractBytes(film)
        val inputs = mutableListOf<CountingBytes>()
        var pictures = 0L
        runBlocking {
            Transcoder.transcode(
                input = { CountingBytes(bytes).also(inputs::add) }, output = DiscardingSink(), format = "matroska",
                spec = TranscodeFixtures.videoSpec(Rational(25, 1)), audioSpec = AudioEncoderSpec(CodecId.Aac), endMicros = 5_000_000L,
            ) { pictures = it.framesEncoded }
        }
        val read = inputs.sumOf { it.read }
        assertTrue(read < bytes.size / 4, "a 5 s cut of a 60 s film read $read of ${bytes.size} bytes")
        assertEquals(125, pictures)
    }

    /** The sound goes on behind the cut, so the last picture is on the screen to its end, also where the input ends soon after. */
    @Test
    fun theLastPictureStaysToTheEndOfTheCut() {
        for (extension in listOf("mkv", "ts", "mp4")) {
            val film = path(extension)
            MediaOracle.generate(
                listOf(
                    "-f", "lavfi", "-i", "testsrc2=size=64x64:rate=25:duration=5", "-f", "lavfi", "-i", "sine=sample_rate=48000:duration=10",
                    "-c:v", "mpeg4", "-c:a", "aac",
                ),
                film,
            )
            for ((start, end) in listOf(7 to 9, 2 to 9)) {
                val output = path("mp4")
                runBlocking {
                    Transcoder.transcode(
                        input = film, output = output, spec = TranscodeFixtures.videoSpec(Rational(25, 1)), audioSpec = AudioEncoderSpec(CodecId.Aac),
                        startMicros = start * 1_000_000L, endMicros = end * 1_000_000L,
                    )
                }
                assertEquals((end - start) * 25, TranscodeFixtures.decodedFrameTimes(output).size, "$start to $end s of $extension")
            }
        }
    }

    /**
     * [film] again, with its sound stored [lead] ahead of its pictures. The order in which the
     * `ffmpeg` command stores two streams depends on its threads, so this writes each packet itself.
     */
    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun withSoundAhead(film: String, lead: Double): String {
        val output = path("mkv")
        MediaSource.open(film).use { pictures ->
            MediaSource.open(film).use { sound ->
                MediaSink.open(output, options = mapOf("max_interleave_delta" to "1")).use { sink ->
                    val video = pictures.primaryVideo!!
                    val audio = sound.primaryAudio!!
                    val videoCopy = sink.addCopyStream(pictures, video)
                    val audioCopy = sink.addCopyStream(sound, audio)
                    pictures.openPacketReader(listOf(video)).use { videoPackets ->
                        sound.openPacketReader(listOf(audio)).use { audioPackets ->
                            var next = audioPackets.read()
                            fun soundUntil(seconds: Double) {
                                while (true) {
                                    val packet = next ?: return
                                    if (packet.pts * audio.timeBase.num.toDouble() / audio.timeBase.den > seconds) return
                                    packet.use(audioCopy::write)
                                    next = audioPackets.read()
                                }
                            }
                            var at = 0.0
                            while (true) {
                                val packet = videoPackets.read() ?: break
                                soundUntil(at + lead)
                                packet.use(videoCopy::write)
                                at += 0.8
                            }
                            soundUntil(Double.MAX_VALUE)
                        }
                    }
                }
            }
        }
        return output
    }

    /**
     * A decoder holds pictures back to put them in order. In this film the sound passes the end of
     * the cut by a second right after the fifth picture, while the decoder still holds the last
     * picture of the cut, and that ends the read.
     */
    @Test
    fun aPictureThatTheDecoderHoldsWhenTheReadStopsIsStillWritten() {
        val made = path("mkv")
        MediaOracle.generate(
            listOf(
                "-itsoffset", "1.6", "-f", "lavfi", "-i", "testsrc2=size=64x64:rate=5/4:duration=24",
                "-f", "lavfi", "-i", "sine=duration=26",
                "-c:v", "libx264", "-x264-params", "b-adapt=0:rc-lookahead=0:threads=1", "-bf", "3", "-c:a", "aac",
            ),
            made,
        )
        val film = withSoundAhead(made, lead = 2.8)
        val output = path("mkv")
        runBlocking {
            Transcoder.transcode(
                input = film, output = output, spec = TranscodeFixtures.videoSpec(Rational(5, 4)),
                audioSpec = AudioEncoderSpec(CodecId.Aac), endMicros = 5_500_000L,
            )
        }
        assertEquals(listOf(1_600_000L, 2_400_000L, 3_200_000L, 4_000_000L, 4_800_000L), TranscodeFixtures.decodedFrameTimes(output))
    }

    @Test
    fun eachStreamStopsAtItsOwnEndAndACoverIsNotWaitedFor() {
        val streams = listOf(
            StreamInfo(0, MediaType.Video, CodecId("mjpeg"), Rational(1, 90_000), null, null, disposition = Disposition(attachedPicture = true)),
            StreamInfo(1, MediaType.Video, CodecId("h264"), Rational(1, 90_000), null, null),
            StreamInfo(2, MediaType.Audio, CodecId("aac"), Rational(1, 48_000), null, null),
            StreamInfo(3, MediaType.Subtitle, CodecId("subrip"), Rational(1, 1000), null, null),
        )
        assertEquals(listOf(1, 2), CutEnd.waitingFor(streams))
        val cut = CutEnd(listOf(1, 2), endMicros = 10_000_000L)
        assertEquals(false, cut.passed(1, 10_100_000L), "the sound still owes packets before the end")
        assertEquals(true, cut.passed(2, 10_050_000L), "both have passed")
        assertEquals(true, CutEnd(listOf(1, 2), 10_000_000L).passed(1, 11_100_000L), "a window past the end stops the read")
    }

    /** In fragments of 6 s with the sound behind the pictures, the pictures run up to 6 s ahead. */
    @Test
    fun theReadGoesOnForAsLongAsAStreamLayBehind() {
        val cut = CutEnd(listOf(1, 2), endMicros = 8_000_000L)
        cut.note(1, 0L)
        cut.note(1, 5_960_000L)
        cut.note(2, 0L)
        cut.note(2, 5_980_000L)
        cut.note(1, 6_000_000L)
        assertEquals(false, cut.passed(1, 11_960_000L), "the sound of the second fragment comes next")
        assertEquals(false, cut.passed(1, 19_900_000L), "a fragment can be longer than the one before it")
        assertEquals(true, cut.passed(1, 20_000_000L), "no sound comes any more")
        // The order of a usual film changes nothing.
        val even = CutEnd(listOf(1, 2), endMicros = 8_000_000L)
        for (at in 0..7) for (stream in 1..2) even.note(stream, at * 1_000_000L + stream * 100_000L)
        assertEquals(true, even.passed(1, 9_100_000L))
        // Before a stream gave anything, nobody knows how far behind it lies.
        val first = CutEnd(listOf(1, 2), endMicros = 2_000_000L, firstWindowMicros = 10_000_000L)
        first.note(1, 0L)
        assertEquals(false, first.passed(1, 5_960_000L))
        assertEquals(true, first.passed(1, 12_100_000L))
    }

    /** The slides of a film can lie minutes behind their sound, so the sound ends the read late until one of them has passed the end. */
    @Test
    fun soundPastTheEndWaitsForThePictures() {
        fun cut() = CutEnd(listOf(1, 2), endMicros = 8_000_000L, pictures = listOf(1)).apply {
            note(1, 0L)
            note(2, 7_980_000L)
        }
        assertEquals(false, cut().passed(2, 700_000_000L))
        assertEquals(true, cut().passed(2, 730_000_000L), "the pictures ended before the cut does")
        val both = cut()
        assertEquals(false, both.passed(2, 200_000_000L))
        assertEquals(true, both.passed(1, 10_000_000L), "both have passed")
        // Nothing says how long the sound without a time goes on, so its packets are counted.
        val untimed = cut()
        repeat(32_768) { assertEquals(false, untimed.passed(2), "packet $it") }
        assertEquals(true, untimed.passed(2))
        // Sound does not wait as long behind the pictures.
        assertEquals(true, cut().passed(1, 25_000_000L))
    }
}
