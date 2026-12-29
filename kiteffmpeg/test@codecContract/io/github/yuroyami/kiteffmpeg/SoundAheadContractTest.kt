package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.math.roundToInt
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Cuts of songs with a picture a second, or with a slide every fifth one, in Matroska. An encoder holds forty of those pictures, and
 * a muxer waits ten seconds for them, so older FFmpeg commands put each one far behind the sound of its time.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class SoundAheadContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun generated(vararg arguments: String): String = path("mp4").also { MediaOracle.generate(listOf(*arguments), it) }

    /** Forty seconds with a keyframe every fifth one. */
    private val song: String by lazy { behindTheirSound(generated("-f", "lavfi", "-i", "testsrc2=s=64x64:r=1:d=40", "-c:v", "mpeg4", "-g", "5"), 22) }

    /** Eight slides of five seconds with one keyframe, in a film that states 25 pictures a second. All of them lie behind the whole sound. */
    private val slides: String by lazy {
        val oneKeyframe = TranscodeFixtures.videoSpec(Rational(25, 1)).copy(options = mapOf("sc_threshold" to "1000000000"))
        behindTheirSound(path("mkv").also { TranscodeFixtures.writeVideo(it, Rational(25, 1), List(8) { slide -> slide * 5_000_000L }, oneKeyframe) }, 60)
    }

    /** Five seconds of pictures with one keyframe, the last forty of them near the end of a hundred seconds of sound, as `ffmpeg -i clip -i song out.ts` leaves them. */
    private val clip: String by lazy { clipWithSong(250) }

    private fun clipWithSong(keyframes: Int): String {
        val pictures = generated("-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=5", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-g", "$keyframes")
        return behindTheirSound(pictures, 120, "ts", fromPicture = 85, length = 100)
    }

    /** A film of these pictures and [length] seconds of sound. Each picture from number [fromPicture] on comes [seconds] after the sound of its time, and the muxer waits for ten of them. */
    private fun behindTheirSound(film: String, seconds: Int, extension: String = "mkv", fromPicture: Int = 0, length: Int = 40, options: Map<String, String> = emptyMap()): String {
        val pictures = MediaSource.open(film)
        val sounds = MediaSource.open(generated("-f", "lavfi", "-i", "sine=r=48000:d=$length", "-c:a", "aac"))
        return path(extension).also { output ->
            MediaSink.open(output, options = options).use { sink ->
                val video = checkNotNull(pictures.primaryVideo)
                val audio = checkNotNull(sounds.primaryAudio)
                val pictureCopy = sink.addCopyStream(pictures, video)
                val soundCopy = sink.addCopyStream(sounds, audio)
                pictures.openPacketReader(listOf(video)).use { pictureReader ->
                    sounds.openPacketReader(listOf(audio)).use { soundReader ->
                        var next = pictureReader.read()
                        var written = 0
                        while (true) {
                            val sound = soundReader.read() ?: break
                            val at = checkNotNull(sound.ptsMicros)
                            sound.use(soundCopy::write)
                            while (true) {
                                val picture = next?.takeIf { checkNotNull(it.ptsMicros) + (if (written < fromPicture) 0L else seconds * 1_000_000L) <= at } ?: break
                                picture.use(pictureCopy::write)
                                written++
                                next = pictureReader.read()
                            }
                        }
                        while (true) {
                            (next ?: break).use(pictureCopy::write)
                            next = pictureReader.read()
                        }
                    }
                }
            }
            pictures.close()
            sounds.close()
        }
    }

    private class Pipe(private val bytes: ByteArray) : MediaByteSource {
        override val size: Long? = null
        override val seekable: Boolean = false
        private var at = 0

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (at == bytes.size) return -1
            val count = minOf(length, bytes.size - at)
            bytes.copyInto(into, offset, at, at + count)
            at += count
            return count
        }

        override fun seek(position: Long): Unit = error("a pipe cannot seek")

        override fun close() = Unit
    }

    /** When the packets of [type] start and end, in seconds and in the order of their times. */
    private fun spans(file: String, type: MediaType): List<Pair<Double, Double>> = MediaSource.open(file).use { source ->
        source.openPacketReader(listOf(source.streams.first { it.type == type })).use { reader ->
            generateSequence(reader::read).map { packet -> packet.use { checkNotNull(it.ptsMicros) / 1e6 to (checkNotNull(it.ptsMicros) + (it.durationMicros ?: 0L)) / 1e6 } }
                .toList().sortedBy { it.first }
        }
    }

    private fun assertWhole(file: String, seconds: Int, what: String) {
        val pictures = spans(file, MediaType.Video)
        assertTrue(pictures.first().first in 0.0..0.1, "$what: the first picture shows at ${pictures.first().first} s")
        assertHeard(file, 0, seconds, what)
    }

    private fun assertHeard(file: String, from: Int, to: Int, what: String) {
        val sound = spans(file, MediaType.Audio)
        assertTrue(sound.isNotEmpty() && sound.first().first < from + 0.1 && sound.last().second > to - 0.1, "$what: sound from ${sound.firstOrNull()} to ${sound.lastOrNull()}")
        val hole = sound.zipWithNext().maxOf { (one, other) -> other.first - one.second }
        assertTrue(hole < 0.05, "$what: a hole of $hole s in the sound")
    }

    private fun written(extension: String, copy: suspend (MediaOutput) -> Unit): String = path(extension).also { runBlocking { copy(MediaOutput.path(it)) } }

    /** A seek lands on the keyframe, and the sound of the first twelve seconds was not there. The last ten seconds lie beside their pictures. */
    @Test
    fun aCutHasTheSoundOfItsPictures() {
        val bytes = readContractBytes(song)
        for ((name, input) in listOf("a file" to MediaInput.path(song), "a pipe" to MediaInput.bytes { Pipe(bytes) })) {
            for ((start, end) in listOf(10 to 20, 25 to 35, 30 to 40)) {
                val part = RemuxInput(input, startMicros = start * 1_000_000L, endMicros = end * 1_000_000L)
                for (extension in listOf("mkv", "mp4")) assertWhole(written(extension) { Remuxer.remux(part, it) }, end - start, "$start to $end s of $name in $extension")
                val options = TranscodeOptions(videoCopy = true, audioSpec = AudioEncoderSpec(CodecId.Aac), startMicros = part.startMicros, endMicros = part.endMicros)
                assertWhole(written("mp4") { Transcoder.transcode(input, it, options) }, end - start, "$start to $end s of $name with new sound")
            }
        }
    }

    /** The sound passes the end of a cut long before the read comes to the pictures. A cut from the start had none of them. */
    @Test
    fun aCutHasTheSlidesOfItsSound() {
        for ((start, end) in listOf(0 to 14, 10 to 33)) {
            val shown = List(8) { it }.filter { it * 5 < end }
            val part = RemuxInput(MediaInput.path(slides), startMicros = start * 1_000_000L, endMicros = end * 1_000_000L)
            val copied = TranscodeOptions(videoCopy = true, audioSpec = AudioEncoderSpec(CodecId.Aac), startMicros = part.startMicros, endMicros = part.endMicros)
            val files = listOf("mkv", "mp4").associateWith { extension -> written(extension) { Remuxer.remux(part, it) } } +
                ("new sound" to written("mp4") { Transcoder.transcode(part.input, it, copied) })
            for ((name, file) in files) {
                val what = "$start to $end s, $name"
                assertEquals(shown, TranscodeFixtures.decodedFrameIndices(file), what)
                assertEquals(shown.map { it * 5 }, TranscodeFixtures.decodedFrameTimes(file).map { (it / 1e6).roundToInt() }, what)
                // The copy starts at the keyframe, and new sound at the cut.
                assertHeard(file, if (name == "new sound") start else 0, end, what)
            }
            val encoded = written("mp4") {
                Transcoder.transcode(part.input, it, TranscodeOptions(TranscodeFixtures.videoSpec(Rational(5, 1)), audioSpec = AudioEncoderSpec(CodecId.Aac), startMicros = part.startMicros, endMicros = part.endMicros))
            }
            assertEquals(List((end - start) * 5) { (start + it / 5) / 5 }, TranscodeFixtures.decodedFrameIndices(encoded), "$start to $end s, encoded")
            assertHeard(encoded, 0, end - start, "$start to $end s, encoded")
        }
    }

    /** A clip of five seconds with a longer song. The encoder gives its last pictures, with a keyframe among them, at the end of the song. */
    @Test
    fun aCutBehindTheLastPictureHasItsSound() {
        val film = behindTheirSound(generated("-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=5", "-c:v", "mpeg4", "-g", "50"), 60)
        val part = RemuxInput(MediaInput.path(film), startMicros = 20_000_000L, endMicros = 28_000_000L)
        // A copy starts at the last keyframe, at four seconds.
        for (extension in listOf("mkv", "mp4")) assertWhole(written(extension) { Remuxer.remux(part, it) }, 24, "a copy in $extension")
        val copied = TranscodeOptions(videoCopy = true, audioSpec = AudioEncoderSpec(CodecId.Aac), startMicros = part.startMicros, endMicros = part.endMicros)
        assertHeard(written("mp4") { Transcoder.transcode(part.input, it, copied) }, 16, 24, "new sound")
        val options = TranscodeOptions(TranscodeFixtures.videoSpec(Rational(5, 1)), audioSpec = AudioEncoderSpec(CodecId.Aac), startMicros = part.startMicros, endMicros = part.endMicros)
        val encoded = written("mp4") { Transcoder.transcode(part.input, it, options) }
        assertWhole(encoded, 8, "an encode")
        assertEquals(40, spans(encoded, MediaType.Video).size)
    }

    /** FFmpeg can put the pictures of a slow film four seconds behind their sound. A cut wrote that sound first, so an MP4 started with it and hid the pictures before it. */
    @Test
    fun aCutOfATransportStreamShowsItsFirstPictures() {
        val pictures = generated("-f", "lavfi", "-i", "testsrc2=s=64x64:r=1:d=40", "-c:v", "mpeg4", "-g", "5")
        val film = behindTheirSound(pictures, 4, "ts", options = mapOf("max_interleave_delta" to "100000"))
        for (start in listOf(6, 26)) {
            for (extension in listOf("mp4", "mkv")) {
                val part = written(extension) { Remuxer.remux(RemuxInput(MediaInput.path(film), startMicros = start * 1_000_000L, endMicros = (start + 6) * 1_000_000L), it) }
                // The keyframe lies a second before the start.
                assertEquals(List(7) { it }, TranscodeFixtures.decodedFrameTimes(part).map { (it / 1e6).roundToInt() }, "$start s into $extension")
                assertEquals(6.0, spans(part, MediaType.Audio).last().second, 1.1, "$start s into $extension")
            }
        }
    }

    /** From a pipe the names of the chapters come as texts before the first picture, and those behind the cut must not end the read. */
    @Test
    fun aPipedCutOfAFilmWithChaptersIsWhole() {
        val names = path("txt")
        val chapters = (0..3).joinToString("") { "[CHAPTER]\nTIMEBASE=1/1\nSTART=${it * 20}\nEND=${it * 20 + 20}\ntitle=part $it\n" }
        writeContractBytes(names, ";FFMETADATA1\n$chapters".encodeToByteArray())
        val film = generated(
            "-f", "lavfi", "-i", "testsrc2=s=64x64:r=10:d=80", "-f", "lavfi", "-i", "sine=r=48000:d=80", "-i", names,
            "-map", "0", "-map", "1", "-map_metadata", "2", "-c:v", "mpeg4", "-g", "10", "-c:a", "aac", "-movflags", "+faststart",
        )
        val bytes = readContractBytes(film)
        for ((start, end) in listOf(0 to 8, 0 to 25, 6 to 8, 25 to 45)) {
            val part = RemuxInput(MediaInput.bytes { Pipe(bytes) }, startMicros = start * 1_000_000L, endMicros = end * 1_000_000L)
            for (extension in listOf("mp4", "mkv")) assertWhole(written(extension) { Remuxer.remux(part, it) }, end - start, "$start to $end s in $extension")
        }
    }

    @Test
    fun aJoinAndAnEncodeHaveIt() {
        val parts = listOf(5 to 10, 25 to 30).map { (start, end) -> RemuxInput(MediaInput.path(song), startMicros = start * 1_000_000L, endMicros = end * 1_000_000L) }
        assertWhole(written("mp4") { Remuxer.join(parts, it) }, 10, "a join")
        val options = TranscodeOptions(VideoEncoderSpec(CodecId.Mpeg4), audioSpec = AudioEncoderSpec(CodecId.Aac), startMicros = 13_000_000L, endMicros = 18_000_000L)
        assertWhole(written("mp4") { Transcoder.transcode(MediaInput.path(song), it, options) }, 5, "an encode")
    }

    /** A copy starts with the sound of the cut, and not with that from where the seek landed. */
    @Test
    fun aCopiedCutBehindThePicturesOfATransportStreamHasItsSoundAndNoMore() {
        for ((start, end) in listOf(91 to 99, 91 to 95)) {
            val part = RemuxInput(MediaInput.path(clip), startMicros = start * 1_000_000L, endMicros = end * 1_000_000L)
            for (extension in listOf("mkv", "mp4")) {
                val output = written(extension) { Remuxer.remux(part, it) }
                val what = "$start to $end s in $extension"
                assertHeard(output, 0, end - start, what)
                val sound = spans(output, MediaType.Audio)
                assertTrue(sound.last().second - sound.first().first < end - start + 0.1, "$what: sound from ${sound.first()} to ${sound.last()}")
            }
        }
    }

    @Test
    fun aTranscodedCutBehindThePicturesOfATransportStreamHasItsSound() {
        // The seek lands among the pictures at the end of the file, behind their only keyframe, so none of them decodes. The second cut
        // ends long before the file does, and the third one with it.
        for ((start, end) in listOf(91 to 99, 91 to 95, 92 to 100)) {
            val options = TranscodeOptions(
                TranscodeFixtures.videoSpec(Rational(25, 1)), audioSpec = AudioEncoderSpec(CodecId.Aac),
                startMicros = start * 1_000_000L, endMicros = if (end == 100) Long.MAX_VALUE else end * 1_000_000L,
            )
            val output = written("mp4") { Transcoder.transcode(MediaInput.path(clip), it, options) }
            assertHeard(output, 0, end - start, "$start to $end s")
        }
    }

    /** A search by bytes for a time in the song finds the last picture, and a read from there passed over all of the song but its end. */
    @Test
    fun aCutInsideTheSongOfATransportStreamHasItsSoundAndNoPictures() {
        // The second clip has keyframes among its last pictures, and those would show at the end of the song.
        for ((film, name) in listOf(clip to "one keyframe", clipWithSong(10) to "many keyframes")) {
            for ((start, end) in listOf(20 to 30, 20 to 100)) {
                val part = RemuxInput(MediaInput.path(film), startMicros = start * 1_000_000L, endMicros = if (end == 100) Long.MAX_VALUE else end * 1_000_000L)
                val encode = TranscodeOptions(
                    TranscodeFixtures.videoSpec(Rational(25, 1)), audioSpec = AudioEncoderSpec(CodecId.Aac), startMicros = part.startMicros, endMicros = part.endMicros,
                )
                val copied = TranscodeOptions(videoCopy = true, audioSpec = AudioEncoderSpec(CodecId.Aac), startMicros = part.startMicros, endMicros = part.endMicros)
                val files = mapOf(
                    "a copy" to written("mp4") { Remuxer.remux(part, it) },
                    "an encode" to written("mp4") { Transcoder.transcode(part.input, it, encode) },
                    "new sound" to written("mp4") { Transcoder.transcode(part.input, it, copied) },
                )
                for ((kind, file) in files) {
                    val what = "$kind of $start to $end s with $name"
                    assertHeard(file, 0, end - start, what)
                    val sound = spans(file, MediaType.Audio)
                    assertTrue(sound.last().second - sound.first().first < end - start + 0.5, "$what: sound from ${sound.first()} to ${sound.last()}")
                    assertEquals(0, picturesOf(file), what)
                }
            }
        }
    }

    /** Five seconds of pictures and two minutes of sound. A program stream gives a time to one picture of a pack alone. */
    private fun programStream(keyframes: Int): String = path("mpg").also {
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=5", "-f", "lavfi", "-i", "sine=r=48000:d=120",
                "-c:v", "mpeg2video", "-g", "$keyframes", "-c:a", "mp2",
            ),
            it,
        )
    }

    /** Transcodes these seconds of [film], with the pictures through [filter]. */
    private fun transcoded(film: String, start: Int, end: Int, filter: String? = null): String {
        val options = TranscodeOptions(
            TranscodeFixtures.videoSpec(Rational(25, 1)).copy(width = 160, height = 120), audioSpec = AudioEncoderSpec(CodecId.Aac),
            startMicros = start * 1_000_000L, endMicros = end * 1_000_000L, videoFilter = filter?.let { videoFilters { raw(it) } },
        )
        return written("mp4") { withTimeout(30_000L) { Transcoder.transcode(MediaInput.path(film), it, options) } }
    }

    /** With keyframes alone the last pictures of the clip come out of the decoder without a time. The one on screen stays to the end of the cut. */
    @Test
    fun aTranscodedCutBehindThePicturesOfAProgramStreamHasItsSound() {
        val film = programStream(keyframes = 1)
        for ((start, end) in listOf(20 to 30, 60 to 70, 110 to 115)) {
            val output = transcoded(film, start, end)
            assertHeard(output, 0, end - start, "$start to $end s")
            assertEquals((end - start) * 25, picturesOf(output), "the pictures of $start to $end s")
        }
    }

    /** The filter counted on from the missing time of the last picture, and the encode wrote pictures without an end. */
    @Test
    fun aFilterThatHoldsTheLastPictureOfAProgramStreamComesToItsEnd() {
        val output = transcoded(programStream(keyframes = 1), 6, 10, "tpad=stop_mode=clone:stop_duration=2")
        assertHeard(output, 0, 4, "6 to 10 s")
        assertEquals(51, picturesOf(output))
    }

    /** The last picture of the clip is the only one of this cut. An output without any must not say OK. */
    @Test
    fun aFilterThatTakesTheTimeOfTheLastPictureIsRefused() {
        val failure = assertFailsWith<FFmpegException> { transcoded(programStream(keyframes = 12), 6, 10, "setpts=NAN") }
        assertTrue("states a time" in failure.message.orEmpty(), failure.message)
    }

    /** The second song has the PID of the first. The seek lands behind the first song there, because the clock starts again. An output with half of the sound must not say OK. */
    @Test
    fun aTranscodedCutThatWouldMissTheStartOfItsSoundIsRefused() {
        val song = path("ts")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=r=48000:d=60", "-c:a", "aac", "-mpegts_start_pid", "0x101"), song)
        val film = path("ts")
        writeContractBytes(film, readContractBytes(clip) + readContractBytes(song))
        val options = TranscodeOptions(
            TranscodeFixtures.videoSpec(Rational(25, 1)), audioSpec = AudioEncoderSpec(CodecId.Aac), startMicros = 20_000_000L,
        )
        val failure = assertFailsWith<FFmpegException> { written("mp4") { Transcoder.transcode(MediaInput.path(film), it, options) } }
        assertTrue("not one of them decodes" in failure.message.orEmpty(), failure.message)
    }

    private fun picturesOf(file: String): Int = MediaSource.open(file).use { source ->
        source.openPacketReader(source.streams).use { reader ->
            generateSequence(reader::read).count { packet -> packet.use { source.streams[it.streamIndex].type == MediaType.Video } }
        }
    }
}
