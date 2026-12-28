package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Cuts of slides, of films with few pictures, of sound without an index, and of songs with a PNG cover. */
@OptIn(KiteFFmpegLowLevelApi::class)
class CutEdgesContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun generated(extension: String, vararg arguments: String): String =
        path(extension).also { MediaOracle.generate(listOf(*arguments), it) }

    /** Slides of one grey each, 40 apart, that stay for [seconds]. */
    private fun slides(extension: String, seconds: Int, vararg codec: String): String = generated(
        extension, "-f", "lavfi", "-i", "color=black:s=64x64:r=1/$seconds:d=${seconds * 6},geq=lum='20+40*N':cb=128:cr=128", "-c:v", *codec, "-pix_fmt", "yuvj420p",
    )

    /** The cover lies at time zero, before the start of every cut, and belongs to all of the song. */
    @Test
    fun aCutOfASongKeepsItsCover() {
        for ((extension, codec) in listOf("mp3" to "libmp3lame", "m4a" to "aac", "flac" to "flac")) {
            val cover = generated("png", "-f", "lavfi", "-i", "color=red:s=32x32", "-frames:v", "1")
            val song = generated(extension, "-f", "lavfi", "-i", "sine=d=3", "-i", cover, "-map", "0", "-map", "1", "-c:a", codec, "-c:v", "copy", "-disposition:v", "attached_pic")
            for (parts in 1..2) {
                val output = path(extension)
                runBlocking {
                    if (parts == 1) Remuxer.remux(song, output, startMicros = 1_000_000L)
                    else Remuxer.remux(listOf(RemuxInput(song, startMicros = 1_000_000L), RemuxInput(song, streamIndices = listOf(0), startMicros = 1_000_000L)).take(if (extension == "m4a") 2 else 1), MediaOutput.path(output))
                }
                MediaSource.open(output).use { source ->
                    val picture = source.streams.single { it.disposition.attachedPicture }
                    val size = source.openPacketReader(listOf(picture)).use { reader -> checkNotNull(reader.read()).use { it.sizeBytes } }
                    assertTrue(size > 0, extension)
                }
            }
        }
    }

    /** The decoder is at its full level where the caller asked the sound to start, and the file starts no earlier than that takes. */
    @Test
    fun aCutOfSoundIsHeardFromItsStart() {
        for ((extension, codec) in listOf("mka" to "libopus", "mka" to "libmp3lame", "mp3" to "libmp3lame", "mka" to "aac", "ogg" to "vorbis", "ogg" to "libopus")) {
            val song = generated(extension, "-f", "lavfi", "-i", "sine=r=48000:d=6", "-ac", "2", "-c:a", codec, "-strict", "-2", "-b:a", "96k")
            val runUp = MediaSource.open(song).use { checkNotNull(it.streams[0].audio?.seekPrerollMicros) }
            val output = path(extension)
            runBlocking { Remuxer.remux(song, output, startMicros = 3_000_000L) }
            MediaSource.open(output).use { source ->
                // Matroska rounds the length of each packet, so a sum of them can lack a frame.
                val length = source.openPacketReader(source.streams).use { reader ->
                    val times = generateSequence(reader::read).map { packet -> packet.use { checkNotNull(it.ptsMicros) to (it.durationMicros ?: 0L) } }.toList()
                    times.maxOf { it.first + it.second } - times.first().first
                }
                // The end of the song holds up to 50 ms that the encoder filled up.
                assertTrue(length in 3_000_000L + runUp - 30_000L..3_000_000L + runUp + 120_000L, "$codec in $extension lasts $length, with a run-up of $runUp")
            }
        }
    }

    /** When each new slide shows in [file], in tenths of a second, with its number. */
    private fun slidesIn(file: String): List<Pair<Long, Int>> = MediaSource.open(file).use { source ->
        val stream = checkNotNull(source.primaryVideo)
        val seen = mutableListOf<Pair<Long, Int>>()
        runBlocking {
            source.decodedFrames(stream).collect { frame ->
                frame.use {
                    val slide = ((it.copyPlanesToByteArray()[64 * 32 + 32].toInt() and 0xFF) - 0) / 40
                    val at = (rescaleQ(it.info.pts, it.info.timeBase, Rational.Microseconds) - source.startTimeMicros + 50_000) / 100_000
                    if (seen.lastOrNull()?.second != slide) seen += at to slide
                }
            }
        }
        seen
    }

    /** The time base of an AVI is one picture, so a cut starts inside a unit of it (#587). */
    @Test
    fun aCutOfSlidesStartsWithTheOneOnScreen() {
        val input = slides("avi", 5, "mjpeg", "-q:v", "2")
        for (filter in listOf(null, "hflip")) {
            val output = path("mp4")
            runBlocking {
                Transcoder.transcode(input, output, spec = VideoEncoderSpec(codec = CodecId.Mpeg4, frameRate = Rational(10, 1)), videoFilter = filter,
                    startMicros = 3_000_000L, endMicros = 12_000_000L)
            }
            assertEquals(listOf(0L to 0, 20L to 1, 70L to 2), slidesIn(output), "filter $filter")
        }
    }

    private fun showTimes(file: String): List<Long> = MediaSource.open(file).use { source ->
        source.openPacketReader(listOf(checkNotNull(source.primaryVideo))).use { reader ->
            generateSequence { reader.read() }.map { it.use { p -> (checkNotNull(p.ptsMicros) + 500) / 1000 } }.toList().sorted()
        }.let { times -> times.map { it - times.first() } }
    }

    /** Leaving out a group of pictures that stay for seconds would lose more than a hole does (#597). */
    @Test
    fun aCopyOfSlidesKeepsThemAll() {
        val input = slides("mp4", 5, "libx264", "-bf", "3", "-x264-params", "b-adapt=0")
        val output = path("mp4")
        runBlocking { Remuxer.remux(input, output, endMicros = 12_000_000L) }
        val times = showTimes(output)
        assertTrue(times.containsAll(listOf(0L, 5_000L, 10_000L)), "$times")
    }

    /** Pictures at 25 a second, and from 30 s on one each 1.5 s: the stream still states 25 (#597). */
    @Test
    fun aCopyOfPicturesAtAnyRateEndsWithoutAHole() {
        val input = generated(
            "ts", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=45,select='if(lt(t,10),1,not(mod(n,38)))'", "-fps_mode", "vfr",
            "-c:v", "libx264", "-bf", "3", "-x264-params", "b-adapt=0", "-g", "400", "-pix_fmt", "yuv420p",
        )
        val all = showTimes(input)
        for (end in listOf(9_900L, 10_020L, 11_000L, 13_000L, 20_000L)) {
            val output = path("mp4")
            runBlocking { Remuxer.remux(input, output, endMicros = end * 1000) }
            val times = showTimes(output)
            assertEquals(all.take(times.size), times, "a picture is missing before the last one, end $end")
        }
    }

    /** Behind the first picture past the end, Matroska still has those that show before it and need it. */
    @Test
    fun aVeryShortCopyFromMatroskaHoldsWholePictures() {
        val input = generated(
            "mkv", "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=2", "-c:v", "libx264", "-bf", "3", "-x264-params", "b-adapt=0", "-pix_fmt", "yuv420p",
        )
        for (end in listOf(40_000L, 120_000L, 200_000L)) {
            val output = path("mkv")
            runBlocking { Remuxer.remux(input, output, endMicros = end) }
            val count = showTimes(output).size
            assertEquals(count, TranscodeFixtures.decodedFrameTimes(output).size)
            assertTrue(count in 1..(end / 40_000).toInt(), "$count pictures to $end")
            assertEquals(pictures(input).take(count), pictures(output), "to $end")
        }
    }

    private fun pictures(file: String): List<Int> = MediaSource.open(file).use { source ->
        val hashes = mutableListOf<Int>()
        runBlocking { source.decodedFrames(checkNotNull(source.primaryVideo)).collect { frame -> frame.use { hashes += it.copyPlanesToByteArray().contentHashCode() } } }
        hashes
    }

    /**
     * Ten seconds of sound without what shows in [hole], and two seconds of pictures from 7 s on. The first two decode at the start: x264
     * gives the first ones behind a hole the decode times of the last ones before it, and a segment of HLS can start in the hole.
     */
    private fun filmWithLatePictures(hole: LongRange = LongRange.EMPTY): String {
        val pictures = path("mkv").also { TranscodeFixtures.writeConstantRateVideo(it, Rational(25, 1), 50) }
        val sounds = generated("m4a", "-f", "lavfi", "-i", "sine=r=48000:d=10", "-c:a", "aac")
        val film = path("ts")
        MediaSource.open(pictures).use { picture ->
            MediaSource.open(sounds).use { sound ->
                MediaSink.open(film).use { sink ->
                    val copies = listOf(picture, sound).map { sink.addCopyStream(it, it.streams.single()) }
                    val times = List(50) { 7_000L + it * 40L }
                    picture.openPacketReader(picture.streams).use { reader ->
                        for ((at, shows) in times.withIndex()) checkNotNull(reader.read()).use { read ->
                            val decodes = if (at < 2) at * 40L else times[at - 2]
                            Packet.of(read.copyBytes(), Rational(1, 1000), shows, decodes, read.isKeyframe, 40L).use(copies[0]::write)
                        }
                    }
                    sound.openPacketReader(sound.streams).use { reader ->
                        while (true) (reader.read() ?: break).use { if (checkNotNull(it.ptsMicros) !in hole) copies[1].write(it) }
                    }
                }
            }
        }
        return film
    }

    /** The first pictures of a stream can decode before the end of a cut and show behind it. Matroska does not even say when they decode. */
    @Test
    fun aCutThatEndsBeforeTheFirstPictureHasSoundAlone() {
        val matroska = generated(
            "mkv", "-itsoffset", "4", "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=4", "-f", "lavfi", "-i", "sine=r=48000:d=8", "-c:a", "aac",
            "-c:v", "libx264", "-bf", "2", "-pix_fmt", "yuv420p",
        )
        val cuts = listOf(filmWithLatePictures() to 7_000_000L, matroska to 4_000_000L).flatMap { (film, first) ->
            listOf(0L to 2_300_000L, 1_000_000L to 2_300_000L, 0L to first + 400_000L).map { (start, end) -> Triple(film, start, end) to if (end < first) 0..0 else 9..10 }
        }
        for ((cut, pictures) in cuts) {
            val (film, start, end) = cut
            val output = path("mp4")
            runBlocking { Remuxer.remux(film, output, startMicros = start, endMicros = end) }
            MediaSource.open(output).use { source ->
                val sound = checkNotNull(source.primaryAudio).index
                val packets = source.openPacketReader(source.streams).use { reader ->
                    generateSequence(reader::read).map { it.use { packet -> packet.streamIndex to checkNotNull(packet.ptsMicros) } }.toList()
                }
                val count = packets.count { it.first != sound }
                assertTrue(count in pictures, "$film, $start to $end: $count pictures")
                assertTrue(packets.maxOf { it.second } in end - start - 60_000L..end - start + 60_000L, "$film, $start to $end: the last packet shows at ${packets.maxOf { it.second }}")
            }
        }
    }

    /** The pictures behind a hole end the read before its sound comes, so nothing but the reach of the cut says that it is empty. */
    @Test
    fun aTranscodeOfAHoleIsRefused() {
        val film = filmWithLatePictures(hole = 500_000L..8_000_000L)
        for (spec in listOf(null, VideoEncoderSpec(codec = CodecId.Mpeg4))) {
            val failure = assertFailsWith<FFmpegException>("with pictures of $spec") {
                runBlocking {
                    Transcoder.transcode(
                        film, path("mp4"), spec = spec, videoCopy = spec == null, audioSpec = AudioEncoderSpec(codec = CodecId.Aac),
                        startMicros = 1_000_000L, endMicros = 2_300_000L,
                    )
                }
            }
            assertTrue("has nothing between 1.000 s and 2.300 s" in failure.message.orEmpty(), failure.message)
        }
    }

    /** Two seconds of pictures, and sound from 8 s on. The last picture stays on screen between them, and a copy cannot hold it. */
    @Test
    fun aPictureFillsAHole() {
        for (extension in listOf("mkv", "mp4")) {
            val film = generated(
                extension, "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=2", "-itsoffset", "8", "-f", "lavfi", "-i", "sine=r=48000:d=4",
                "-c:v", "mpeg4", "-c:a", "aac",
            )
            val output = path("mp4")
            runBlocking { Transcoder.transcode(film, output, spec = TranscodeFixtures.videoSpec(Rational(25, 1)), audioSpec = AudioEncoderSpec(codec = CodecId.Aac), startMicros = 3_000_000L, endMicros = 4_000_000L) }
            assertEquals(25, showTimes(output).size, extension)
            assertFailsWith<FFmpegException>(extension) {
                runBlocking { Transcoder.transcode(film, path("mp4"), videoCopy = true, audioSpec = AudioEncoderSpec(codec = CodecId.Aac), startMicros = 3_000_000L, endMicros = 4_000_000L) }
            }
        }
    }

    /** The picture is copied and the sound encoded: the end of the picture is as even as in a remux (#597). */
    @Test
    fun aCopiedPictureInATranscodeEndsWithoutAHole() {
        val input = generated(
            "mp4", "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=4", "-f", "lavfi", "-i", "sine=440:r=48000:d=4", "-c:a", "aac",
            "-c:v", "libx264", "-bf", "3", "-x264-params", "b-adapt=0", "-pix_fmt", "yuv420p",
        )
        for (end in listOf(1_800_000L, 2_300_000L, 2_500_000L)) {
            val output = path("mp4")
            runBlocking { Transcoder.transcode(input, output, videoCopy = true, audioSpec = AudioEncoderSpec(codec = CodecId.Aac), endMicros = end) }
            showTimes(output).zipWithNext().forEach { (a, b) -> assertEquals(40L, b - a, "a hole at $a, end $end") }
        }
    }

    /** A seek past the end of a file of samples leaves nothing to read (#592). */
    @Test
    fun aCutPastTheEndOfSamplesFails() {
        for (extension in listOf("wav", "aiff", "caf", "w64", "au")) {
            val input = generated(extension, "-f", "lavfi", "-i", "sine=440:r=48000:d=4", "-c:a", if (extension == "wav" || extension == "w64") "pcm_s16le" else "pcm_s16be")
            for (start in listOf(4_000_000L, 20_000_000L)) {
                val output = path("mkv")
                val failure = assertFailsWith<FFmpegException>("$extension from $start") { runBlocking { Remuxer.remux(input, output, startMicros = start) } }
                assertIs<FFmpegError.InvalidArgument>(failure.error, "$extension from $start")
                assertFailsWith<FFmpegException>("$extension from $start") {
                    runBlocking { Transcoder.transcode(input, output, audioSpec = AudioEncoderSpec(codec = CodecId.Aac), startMicros = start) }
                }
            }
        }
    }

    private fun spanMicros(file: String, type: MediaType): Long = MediaSource.open(file).use { source ->
        val stream = source.streams.first { it.type == type }
        source.openPacketReader(listOf(stream)).use { reader ->
            val packets = generateSequence { reader.read() }.map { it.use { p -> checkNotNull(p.ptsMicros) to (p.durationMicros ?: 0L) } }.toList()
            packets.maxOf { it.first + it.second } - maxOf(0L, packets.minOf { it.first })
        }
    }

    /** FFmpeg's PNG decoder gives its picture only at the end, and a filter changes how long either track is (#588). */
    @Test
    fun aSongWithAPngCoverBecomesAFilmOfItsLength() {
        val cover = generated("png", "-f", "lavfi", "-i", "testsrc2=s=64x64", "-frames:v", "1")
        val song = generated(
            "mp3", "-f", "lavfi", "-i", "sine=440:r=44100:d=6", "-i", cover, "-map", "0:a", "-map", "1:v", "-c:a", "libmp3lame", "-c:v", "copy", "-disposition:v", "attached_pic",
        )
        fun film(seconds: Double, videoFilter: String? = null, audioFilter: String? = null, startMicros: Long = 0, endMicros: Long = Long.MAX_VALUE) {
            val output = path("mp4")
            runBlocking {
                Transcoder.transcode(song, output, spec = VideoEncoderSpec(codec = CodecId.Mpeg4), audioSpec = AudioEncoderSpec(codec = CodecId.Aac),
                    videoFilter = videoFilter, audioFilter = audioFilter, startMicros = startMicros, endMicros = endMicros)
            }
            for (type in listOf(MediaType.Video, MediaType.Audio)) {
                val lasts = spanMicros(output, type) / 1e6
                assertTrue(abs(lasts - seconds) < 0.15, "$type lasts $lasts, not $seconds: $videoFilter $audioFilter from $startMicros")
            }
        }
        film(6.0)
        film(2.0, startMicros = 1_000_000, endMicros = 3_000_000)
        film(6.0, videoFilter = "fps=5")
        film(3.0, audioFilter = "atempo=2.0")
        film(4.0, audioFilter = "atempo=0.5", startMicros = 1_000_000, endMicros = 3_000_000)
    }

    /** At two pictures a second x264 gives the picture seconds after the sound that belongs to it. */
    @Test
    fun aCutWaitsForAPictureFarBehindTheSound() {
        val input = generated(
            "mkv", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=1:d=60", "-f", "lavfi", "-i", "sine=440:r=48000:d=60", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac",
        )
        val output = path("mp4")
        runBlocking {
            Transcoder.transcode(input, output, spec = VideoEncoderSpec(codec = CodecId.Mpeg4, frameRate = Rational(5, 1)), audioSpec = AudioEncoderSpec(codec = CodecId.Aac), endMicros = 20_000_000L)
        }
        assertTrue(abs(spanMicros(output, MediaType.Video) - 20_000_000L) < 300_000L)
    }

    /** The MPEG-TS [film] with each of its [count] pictures stored beside the sound of the one [late] places behind it. */
    private fun withLatePictures(film: ByteArray, count: Int, late: Int): ByteArray {
        val packets = (0..film.size - 188 step 188).map { film.copyOfRange(it, it + 188) }
        fun pid(packet: ByteArray) = (packet[1].toInt() and 0x1F shl 8) or (packet[2].toInt() and 0xFF)
        val sounds = packets.count { pid(it) == 0x101 }
        var picture = -1
        var sound = 0
        val placed = packets.map { packet ->
            when (pid(packet)) {
                0x100 -> {
                    if (packet[1].toInt() and 0x40 != 0) picture++
                    (picture + late) * sounds / count
                }
                0x101 -> sound++
                else -> -1
            } to packet
        }
        return placed.sortedBy { it.first }.flatMap { it.second.asList() }.toByteArray()
    }

    /** FFmpeg stores such a film with its sound seconds ahead. The part starts where its first picture shows, and not at the first sound behind it. */
    @Test
    fun aPartOfAFilmWithFewPicturesShowsItsFirstOnes() {
        val film = generated(
            "ts", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=2:d=16", "-f", "lavfi", "-i", "sine=440:r=48000:d=16",
            "-c:v", "libx264", "-bf", "3", "-x264-params", "b-adapt=0", "-pix_fmt", "yuv420p", "-c:a", "mp2", "-b:a", "64k",
        )
        val input = path("ts").also { writeContractBytes(it, withLatePictures(readContractBytes(film), count = 32, late = 4)) }
        val all = pictures(film)
        for (encodesSound in listOf(false, true)) for (extension in listOf("mp4", "mov", "mkv")) {
            val output = path(extension)
            runBlocking {
                if (encodesSound) {
                    Transcoder.transcode(input, output, videoCopy = true, audioSpec = AudioEncoderSpec(codec = CodecId.Aac), startMicros = 500_000L, endMicros = 8_000_000L)
                } else {
                    Remuxer.remux(input, output, startMicros = 500_000L, endMicros = 8_000_000L)
                }
            }
            val shown = pictures(output)
            assertEquals(all.take(shown.size), shown, "$extension, encodes sound: $encodesSound")
            assertTrue(shown.size in 16..18, "${shown.size} pictures in $extension")
        }
    }

    /** Only sound follows the one picture, and more of it than an output holds back. FLAC is decoded from the cut on, and AAC from a little before it. */
    @Test
    fun aPartOfASongWithOnePictureShowsIt() {
        for ((extension, codec) in listOf("mp4" to "aac", "mkv" to "flac")) {
            val film = generated(
                extension, "-f", "lavfi", "-i", "testsrc2=s=64x64:r=1:d=1", "-f", "lavfi", "-i", "sine=440:r=8000:d=700",
                "-c:v", "libx264", "-tune", "zerolatency", "-pix_fmt", "yuv420p", "-c:a", codec,
            )
            val output = path("mp4")
            runBlocking { Transcoder.transcode(film, output, videoCopy = true, audioSpec = AudioEncoderSpec(codec = CodecId.Aac), startMicros = 5_000_000L) }
            assertEquals(pictures(film), pictures(output), codec)
            assertTrue(abs(spanMicros(output, MediaType.Audio) - 695_000_000L) < 300_000L, codec)
        }
    }

    /** The packets that a seek reads need the times that MPEG-PS and AVI leave out (#396). */
    @Test
    fun aCutFromAFileThatStatesNoShowingTimesIsCopied() {
        for ((extension, codec) in listOf("mpg" to "mpeg2video", "avi" to "mpeg4")) {
            val input = generated(extension, "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=6", "-c:v", codec, "-bf", "2", "-g", "25")
            for (target in listOf("mkv", "ts")) {
                val output = path(target)
                runBlocking { Remuxer.remux(input, output, startMicros = 3_100_000L) }
                showTimes(output).zipWithNext().forEach { (a, b) -> assertTrue(b - a in 39L..41L, "$extension to $target: ${b - a} ms at $a") }
                assertTrue(TranscodeFixtures.decodedFrameTimes(output).size in 70..100, "$extension to $target")
            }
        }
    }
}
