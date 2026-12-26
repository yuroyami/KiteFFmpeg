package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.Mp4Layout
import io.github.yuroyami.kiteffmpeg.dsl.MuxOptions
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Joins of clips from other programs, with reordered pictures, at any end, and into a FLAC file. */
@OptIn(KiteFFmpegLowLevelApi::class)
class JoinedClipsContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun generated(extension: String, vararg arguments: String): String =
        path(extension).also { MediaOracle.generate(listOf(*arguments), it) }

    private fun film(extension: String, seconds: Int, codec: String = "libx264", sound: Boolean = true): String = generated(
        extension, "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=$seconds",
        *(if (sound) arrayOf("-f", "lavfi", "-i", "sine=440:r=48000:d=$seconds", "-c:a", "aac") else emptyArray()),
        "-c:v", codec, "-g", "25", "-bf", "3", "-pix_fmt", "yuv420p",
    )

    private fun join(clips: List<RemuxInput>, output: String, options: MuxOptions = MuxOptions()): Unit =
        runBlocking { Remuxer.join(clips, MediaOutput.path(output, options)); Unit }

    private class Piece(val shows: Long, val lasts: Long, val decodes: Long)

    private fun pieces(file: String, type: MediaType): List<Piece> = MediaSource.open(file).use { source ->
        val stream = source.streams.first { it.type == type }
        fun micros(time: Long) = rescaleQ(time, stream.timeBase, Rational.Microseconds)
        source.openPacketReader(listOf(stream)).use { reader ->
            generateSequence { reader.read() }.map { it.use { p -> Piece(micros(p.pts), micros(p.duration), micros(p.dts)) } }.toList()
        }
    }

    /** Matroska states no time of decoding for the first packets of a clip (#595). */
    @Test
    fun matroskaClipsWithReorderedPicturesAreJoined() {
        for (codec in listOf("libx264", "libx265")) for (sound in listOf(true, false)) {
            val clip = film("mkv", 2, codec, sound)
            for (extension in listOf("mp4", "mkv", "ts")) {
                val name = "$codec into $extension, sound $sound"
                val output = path(extension)
                join(listOf(RemuxInput(clip), RemuxInput(clip), RemuxInput(clip)), output)
                val pictures = pieces(output, MediaType.Video)
                assertEquals(150, pictures.size, name)
                val shows = pictures.map { it.shows }.sorted()
                shows.zipWithNext().forEachIndexed { at, (a, b) -> assertTrue(abs(b - a - 40_000) <= 25_000, "$name: ${b - a} us behind picture $at") }
                assertEquals(150, TranscodeFixtures.decodedFrameTimes(output).size, name)
            }
        }
    }

    /** These containers keep sound of up to two seconds before a picture beside it, which froze the picture at each joint (#597). */
    @Test
    fun soundFromBeforeTheFirstPictureIsLeftOut() {
        for ((extension, sound) in listOf("ts" to "aac", "m2ts" to "ac3", "mpg" to "mp2", "vob" to "ac3")) {
            val clip = generated(
                extension, "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=12", "-f", "lavfi", "-i", "sine=440:r=48000:d=12",
                "-c:v", "mpeg2video", "-b:v", "400k", "-maxrate", "400k", "-bufsize", "1M", "-g", "50", "-bf", "2", "-c:a", sound, "-b:a", "64k",
            )
            val cut = path("mkv")
            runBlocking { Remuxer.remux(clip, cut, startMicros = 5_100_000L) }
            val lead = pieces(cut, MediaType.Video).minOf { it.shows } - pieces(cut, MediaType.Audio).minOf { it.shows }
            assertTrue(lead <= 60_000L, "$extension: $lead us of sound before the first picture")
            for (output in listOf("mkv", "mp4")) {
                val joined = path(output)
                join(listOf(RemuxInput(clip, endMicros = 3_000_000L), RemuxInput(clip, startMicros = 5_100_000L, endMicros = 9_000_000L), RemuxInput(clip, startMicros = 7_100_000L)), joined)
                val gap = pieces(joined, MediaType.Video).map { it.shows }.sorted().zipWithNext { a, b -> b - a }.max()
                assertTrue(gap <= 200_000L, "$extension into $output: a picture stands for $gap us")
            }
        }
    }

    /** The probe of one container decodes MP2 as s16 and that of the other as float, and the packets are the same. */
    @Test
    fun oneSoundInTwoContainersIsJoined() {
        val first = generated("ts", "-f", "lavfi", "-i", "sine=440:r=48000:d=1", "-c:a", "mp2")
        val second = generated("mkv", "-i", first, "-c", "copy")
        val joined = path("mkv")
        join(listOf(RemuxInput(first), RemuxInput(second)), joined)
        assertTrue(MediaSource.open(joined).use { it.durationMicros!! } > 1_900_000L)
    }

    /** TrueHD has 1200 packets a second, so a wait that counts packets ended before the first picture came. */
    @Test
    fun manySmallSoundPacketsWaitForThePictureToo() {
        val clip = generated(
            "m2ts", "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=12", "-f", "lavfi", "-i", "sine=440:r=48000:d=12",
            "-c:v", "mpeg2video", "-b:v", "400k", "-maxrate", "400k", "-bufsize", "1M", "-g", "50", "-bf", "2", "-c:a", "truehd", "-strict", "-2",
        )
        val cut = path("mkv")
        runBlocking { Remuxer.remux(clip, cut, startMicros = 5_100_000L) }
        val lead = pieces(cut, MediaType.Video).minOf { it.shows } - pieces(cut, MediaType.Audio).minOf { it.shows }
        assertTrue(lead <= 60_000L, "$lead us of sound before the first picture")
        val joined = path("mkv")
        join(listOf(RemuxInput(clip, startMicros = 5_100_000L, endMicros = 7_000_000L), RemuxInput(clip, startMicros = 7_300_000L)), joined)
        val gap = pieces(joined, MediaType.Video).map { it.shows }.sorted().zipWithNext { a, b -> b - a }.max()
        assertTrue(gap <= 200_000L, "a picture stands for $gap us")
    }

    /** MPEG-PS dates some pictures only, and FFmpeg gives those before the first dated one its time after a seek. */
    @Test
    fun aCutOfAProgramStreamStartsWithWellDatedPictures() {
        val clip = generated(
            "mpg", "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=8", "-f", "lavfi", "-i", "sine=440:r=48000:d=8",
            "-c:v", "mpeg2video", "-g", "15", "-bf", "2", "-c:a", "mp2",
        )
        val wrong = (0 until 110).map { 1_002_000L + it * 50_000L }.filter { start ->
            val cut = path("mkv")
            runBlocking { Remuxer.remux(clip, cut, startMicros = start, endMicros = start + 600_000L) }
            pieces(cut, MediaType.Video).map { it.shows }.sorted().zipWithNext { a, b -> b - a }.any { it !in 39_000L..41_000L }
        }
        assertEquals(emptyList(), wrong)
    }

    /** FFmpeg guesses the length of raw AAC from its first packets, and quiet ones are small (#592). */
    @Test
    fun aLengthThatIsTooLongDoesNotHideAStartAfterTheEnd() {
        val clip = generated("aac", "-f", "lavfi", "-i", "aevalsrc=if(lt(t\\,4)\\,0\\,random(0)-0.5):s=48000:d=10", "-c:a", "aac", "-b:a", "192k")
        val start = 12_000_000L
        assertTrue(MediaSource.open(clip).use { checkNotNull(it.durationMicros) } > start, "the length is not too long, so this says nothing")
        val joined = path("mkv")
        val merged = path("mkv")
        val refusals = listOf(
            assertFailsWith<FFmpegException> { join(listOf(RemuxInput(clip), RemuxInput(clip, startMicros = start)), joined) },
            assertFailsWith<FFmpegException> { runBlocking { Remuxer.remux(listOf(RemuxInput(clip), RemuxInput(clip, startMicros = start)), MediaOutput.path(merged)) } },
        )
        for (refusal in refusals) assertIs<FFmpegError.InvalidArgument>(refusal.error)
        for (output in listOf(joined, merged)) assertFailsWith<FFmpegException>(output) { MediaSource.open(output).close() }
    }

    /** The last packet of a cut in order of decoding can show long after the end, with pictures missing before it (#597). */
    @Test
    fun cutClipsAreJoinedWithoutAHole() {
        for (codec in listOf("libx264", "libx265")) {
            val clip = film("mp4", 4, codec)
            for (end in listOf(1_200_000L, 1_800_000L, 2_040_000L, 2_300_000L, 2_500_000L)) {
                val output = path("mp4")
                join(listOf(RemuxInput(clip, endMicros = end), RemuxInput(clip, endMicros = end)), output)
                val sound = pieces(output, MediaType.Audio).filter { it.shows >= 0 }
                sound.zipWithNext().forEach { (a, b) -> assertTrue(b.shows - a.shows - a.lasts <= 21_400, "$codec to $end: a silence of ${b.shows - a.shows - a.lasts} us at ${b.shows}") }
                assertEven(output, end, "$codec joined at $end")

                val alone = path("mp4")
                runBlocking { Remuxer.remux(clip, alone, endMicros = end) }
                val shows = pieces(alone, MediaType.Video).map { it.shows }.sorted()
                assertEquals(shows.indices.map { it * 40_000L }, shows, "$codec cut at $end")
                assertTrue(shows.last() < end && end - shows.last() <= 200_000, "$codec cut at $end shows its last picture at ${shows.last()}")
                assertEquals(shows.size, TranscodeFixtures.decodedFrameTimes(alone).size)
            }
        }
    }

    /** Each clip of [file] has its pictures 40 ms apart, and the next one starts where the sound of the first ends. */
    private fun assertEven(file: String, end: Long, name: String) {
        val shows = pieces(file, MediaType.Video).map { it.shows }.sorted()
        val apart = shows.zipWithNext { a, b -> b - a }
        assertTrue(apart.count { it > 41_000 } <= 1, "$name: more than the joint is uneven, $apart")
        assertTrue(apart.max() <= 240_000, "$name: ${apart.max()} us without a new picture")
        assertTrue(abs(shows[apart.indexOf(apart.max()) + 1] - end) <= 22_000 || apart.max() <= 41_000, "$name: the second clip starts at ${shows[apart.indexOf(apart.max()) + 1]}")
    }

    /** A cut at a keyframe holds every picture before it, and not the keyframe, which the next piece starts with (#597). */
    @Test
    fun piecesCutAtAKeyframeHoldEachPictureOnce() {
        val clip = film("mp4", 3)
        val pieces = listOf(0L to 1_000_000L, 1_000_000L to 2_000_000L, 2_000_000L to Long.MAX_VALUE)
        val output = path("mp4")
        join(pieces.map { (from, to) -> RemuxInput(clip, startMicros = from, endMicros = to) }, output)
        assertEquals(75, pieces(output, MediaType.Video).size)
        assertEquals(75, TranscodeFixtures.decodedFrameTimes(output).size)
    }

    /** The ffmpeg program counts the text of an MP4 in microseconds. FFmpeg gives the time between two of them 31 bits, and put later ones right behind the last (#86). */
    @Test
    fun subtitlesBehindALongPauseKeepTheirTimes() {
        val text = path("srt").also { writeContractBytes(it, "1\n00:00:01,000 --> 00:00:03,000\nOne\n\n2\n00:01:00,250 --> 00:01:02,000\nTwo\n".encodeToByteArray()) }
        val clip = generated("mp4", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=1:d=2700", "-i", text, "-c:v", "mpeg4", "-g", "30", "-c:s", "mov_text")
        for (layout in listOf(null, Mp4Layout.CrashSafe, Mp4Layout.Fragmented)) {
            val output = path("mp4")
            join(listOf(RemuxInput(clip), RemuxInput(clip)), output, MuxOptions(layout))
            // An empty sample stands for each pause, and the others have a text behind its length.
            val shows = MediaSource.open(output).use { source ->
                val stream = source.streams.single { it.type == MediaType.Subtitle }
                source.openPacketReader(listOf(stream)).use { reader ->
                    generateSequence { reader.read() }.map { it.use { p -> rescaleQ(p.pts, stream.timeBase, Rational.Microseconds) to p.copyBytes().size } }.filter { it.second > 2 }.map { it.first }.toList()
                }
            }
            assertEquals(listOf(1_000_000L, 60_250_000L, 2_701_000_000L, 2_760_250_000L), shows, "$layout")
        }
    }

    /** Each frame of FLAC holds its own place in the file, and the head of the file its length (#596). */
    @Test
    fun joinedFlacPlaysToItsEnd() {
        fun song(frequency: Int, seconds: Int) =
            generated("flac", "-f", "lavfi", "-i", "sine=$frequency:r=44100:d=$seconds", "-c:a", "flac", "-sample_fmt", "s16")
        val songs = listOf(song(300, 3), song(500, 2), song(700, 4))
        for (cut in listOf(false, true)) {
            val inputs = songs.map { if (cut) RemuxInput(it, endMicros = 1_500_000L) else RemuxInput(it) }
            val output = path("flac")
            join(inputs, output)
            var next = 0L
            for (piece in pieces(output, MediaType.Audio)) {
                assertTrue(abs(piece.shows - next) <= 2, "a frame at ${piece.shows}, not $next, cut $cut")
                next = piece.shows + piece.lasts
            }
            MediaSource.open(output).use { source ->
                assertTrue(abs(checkNotNull(source.durationMicros) - next) <= 100, "it states ${source.durationMicros}, and holds $next us")
                val headers = assertNotNull(source.streams.single().codecExtradata)
                assertTrue(headers.drop(18).all { it == 0.toByte() }, "nothing knows the digest of a joined file")
            }
            val samples = TranscodeFixtures.decodedS16Samples(output)
            if (!cut) {
                assertContentEquals(songs.flatMap { TranscodeFixtures.decodedS16Samples(it).toList() }, samples.toList())
                MediaSource.open(output).use { source ->
                    runBlocking { source.seekMicros(6_000_000L) }
                    source.openPacketReader(source.streams).use { reader -> checkNotNull(reader.read()).use { assertTrue(it.pts in 5 * 44_100L..6 * 44_100L, "a seek landed at ${it.pts}") } }
                }
            }
        }
    }

    /** A broadcast changes its encoder for a while: the later pictures need the first parameter sets again. */
    @Test
    fun aClipThatChangesItsParameterSetsAndChangesBackIsJoinedWhole() {
        fun take(cabac: Int) = generated("h264", "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=1", "-c:v", "libx264", "-bf", "0", "-x264-params", "keyint=25:cabac=$cabac:ref=2")
        val (a, b) = take(1) to take(0)
        val mixed = contractOutputPath("h264").also(paths::add)
        writeContractBytes(mixed, readContractBytes(a) + readContractBytes(b) + readContractBytes(a))
        val clips = listOf(generated("mp4", "-r", "25", "-i", a, "-c", "copy"), generated("ts", "-r", "25", "-i", mixed, "-c", "copy"))
        for (extension in listOf("mp4", "mkv")) {
            val output = path(extension)
            join(clips.map(::RemuxInput), output)
            MediaSource.open(output).use { source ->
                source.corruptData = CorruptData.Fail
                var pictures = 0
                runBlocking { source.decodedFrames(assertNotNull(source.primaryVideo)).collect { pictures++; it.close() } }
                assertEquals(100, pictures, extension)
            }
        }
    }

    /** One stream in three containers: they pack its packets, its headers and its colours in different ways (#598). */
    @Test
    fun clipsThatDifferInTheirPackagingOnlyAreJoined() {
        for (codec in listOf("libx264", "libx265")) {
            val first = film("mp4", 2, codec)
            val clips = listOf("mp4", "mkv", "ts").associateWith { extension -> generated(extension, "-i", first, "-c", "copy") }
            for (start in clips.keys) for (extension in listOf("mp4", "mkv", "ts")) {
                val name = "$codec from $start into $extension"
                val output = path(extension)
                join((listOf(start) + (clips.keys - start)).map { RemuxInput(clips.getValue(it)) }, output)
                assertEquals(150, TranscodeFixtures.decodedFrameTimes(output).size, name)
                if (extension != "ts") assertEquals(150, MediaOracle.videoFrameCount(output), name)
                val (keyframes, sound) = MediaSource.open(output).use { source ->
                    source.openPacketReader(listOf(assertNotNull(source.primaryVideo))).use { reader -> generateSequence { reader.read() }.count { it.use { p -> p.isKeyframe } } }
                } to pieces(output, MediaType.Audio)
                assertEquals(6, keyframes, name)
                val lasts = sound.last().shows - sound.first().shows
                assertTrue(lasts in 5_900_000..6_150_000, "$name: $lasts")
                MediaSource.open(output).use { source ->
                    source.corruptData = CorruptData.Fail
                    runBlocking { source.decodedFrames(assertNotNull(source.primaryAudio)).collect { it.close() } }
                }
            }
        }
        val other = generated("ts", "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=1", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-refs", "1", "-bf", "0", "-coder", "0")
        val refusal = assertFailsWith<FFmpegException> { join(listOf(RemuxInput(film("mp4", 1, sound = false)), RemuxInput(other)), path("mp4")) }
        assertEquals(listOf("video codec headers"), assertIs<FFmpegError.InputsDiffer>(refusal.error).differences)
    }
}
