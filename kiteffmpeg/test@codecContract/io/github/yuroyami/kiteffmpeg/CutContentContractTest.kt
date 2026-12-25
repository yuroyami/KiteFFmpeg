package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A cut holds what the input has between its two places, whatever starts late, lasts long or is not there at all. */
internal @OptIn(KiteFFmpegLowLevelApi::class)
class CutContentContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun generated(extension: String, vararg arguments: String): String =
        path(extension).also { MediaOracle.generate(arguments.toList(), it) }

    /** From where to where a track of [file] shows or sounds, in seconds from the start of the content, or null when it has nothing. */
    private fun span(file: String, type: MediaType): Pair<Double, Double>? = MediaSource.open(file).use { source ->
        val stream = source.streams.firstOrNull { it.type == type } ?: return null
        val frames = runBlocking {
            source.decodedFrames(stream).toList().map { frame ->
                frame.use {
                    val from = trackMicros(it.info, source)
                    val lasts = if (type == MediaType.Audio) it.info.sampleCount * 1_000_000L / it.info.sampleRate
                    else rescaleQ(it.info.duration, it.info.timeBase, Rational.Microseconds)
                    from to from + lasts
                }
            }
        }
        if (frames.isEmpty()) null else frames.minOf { it.first } / 1e6 to frames.maxOf { it.second } / 1e6
    }

    private fun trackMicros(info: FrameInfo, source: MediaSource): Long =
        rescaleQ(info.pts, info.timeBase, Rational.Microseconds) - source.startTimeMicros

    private fun assertSpan(from: Double, to: Double, got: Pair<Double, Double>?, what: String, off: Double = 0.11) {
        assertTrue(got != null && abs(got.first - from) <= off && abs(got.second - to) <= off, "$what: from $from to $to s, was $got")
    }

    private fun transcode(input: String, output: String, startMicros: Long = 0, endMicros: Long = Long.MAX_VALUE, video: Boolean = true) = runBlocking {
        Transcoder.transcode(
            input, output, startMicros = startMicros, endMicros = endMicros,
            spec = if (video) VideoEncoderSpec(codec = CodecId.Mpeg4) else null,
            audioSpec = AudioEncoderSpec(codec = CodecId.Aac),
        )
    }

    private fun remux(input: String, output: String, startMicros: Long, endMicros: Long) =
        runBlocking { Remuxer.remux(input, output, startMicros = startMicros, endMicros = endMicros) }

    /** Twelve seconds of sound, and a picture from 4 s on (#586). */
    private fun lateFilm(extension: String, vararg codec: String = arrayOf("mpeg4")): String = generated(
        extension, "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=8", "-f", "lavfi", "-i", "sine=440:d=12",
        "-filter_complex", "[0:v]setpts=PTS+4/TB[v]", "-map", "[v]", "-map", "1:a", "-fps_mode", "vfr", "-c:v", *codec, "-c:a", "aac",
    )

    @Test
    fun aCutBeforeTheFirstPictureKeepsTheSound() {
        // Matroska does not say when the first of reordered pictures decodes.
        for ((extension, codec) in listOf("mkv", "mp4", "ts").flatMap { listOf(it to arrayOf("mpeg4"), it to arrayOf("libx264", "-pix_fmt", "yuv420p")) }) {
            val input = lateFilm(extension, *codec)
            val both = path("mkv").also { transcode(input, it, 1_000_000, 6_000_000) }
            assertSpan(0.0, 5.0, span(both, MediaType.Audio), "$extension, the sound of a cut")
            assertSpan(3.0, 5.0, span(both, MediaType.Video), "$extension, the picture of a cut")
            val sound = path("mkv").also { transcode(input, it, 1_000_000, 6_000_000, video = false) }
            assertSpan(0.0, 5.0, span(sound, MediaType.Audio), "$extension, sound alone")
            val early = path("mkv").also { transcode(input, it, 1_000_000, 3_000_000) }
            assertSpan(0.0, 2.0, span(early, MediaType.Audio), "$extension, a cut that ends before the picture")
            val copied = path("mkv").also { remux(input, it, 1_000_000, 3_000_000) }
            assertSpan(0.0, 2.0, span(copied, MediaType.Audio), "$extension, a copy", off = 0.2)
        }
    }

    /** A seek that finds its keyframe as before stays where it was. */
    @Test
    fun aSeekPastTheFirstPictureLandsOnItsKeyframe() {
        for (extension in listOf("mkv", "mp4", "ts")) {
            val output = path("mkv").also { transcode(lateFilm(extension), it, 7_000_000, 9_000_000) }
            assertSpan(0.0, 2.0, span(output, MediaType.Audio), extension)
            assertSpan(0.0, 2.0, span(output, MediaType.Video), extension)
        }
    }

    private fun slides(rate: String): String = generated(
        "mkv", "-f", "lavfi", "-i", "testsrc2=s=160x120:r=$rate:d=20", "-f", "lavfi", "-i", "sine=440:d=20", "-c:v", "mpeg4", "-r", rate, "-c:a", "aac",
    )

    @Test
    fun aCutOfASlideVideoStartsWithItsPicture() {
        val slow = slides("1/5")
        for ((from, to) in listOf(1_000_000L to 3_000_000L, 3_000_000L to 12_000_000L)) {
            val output = path("mkv").also { transcode(slow, it, from, to) }
            assertSpan(0.0, (to - from) / 1e6, span(output, MediaType.Video), "a picture every 5 s, from $from")
            assertSpan(0.0, (to - from) / 1e6, span(output, MediaType.Audio), "the sound from $from")
        }
        val output = path("mkv").also { transcode(slides("1"), it, 1_400_000L, 3_400_000L) }
        assertSpan(0.0, 2.0, span(output, MediaType.Video), "a picture a second")
    }

    /** A rate that the caller asked for is kept, and its first tick is the start of the cut. */
    @Test
    fun aSlowRateOfTheCallersOwnStartsAtTheCut() {
        val output = path("mkv")
        runBlocking {
            Transcoder.transcode(
                slides("1"), output, spec = VideoEncoderSpec(codec = CodecId.Mpeg4, frameRate = Rational(1, 1)),
                audioSpec = AudioEncoderSpec(codec = CodecId.Aac), startMicros = 1_400_000L, endMicros = 3_400_000L,
            )
        }
        assertSpan(0.0, 2.0, span(output, MediaType.Video), "one picture a second")
    }


    @Test
    fun aSongWithACoverBecomesAFilmOfItsCover() {
        val song = generated("m4a", "-f", "lavfi", "-i", "sine=440:d=6", "-c:a", "aac")
        val bytes = readContractBytes(generated("jpg", "-f", "lavfi", "-i", "testsrc=size=160x120:rate=1:duration=1", "-frames:v", "1"))
        val covered = path("m4a")
        MediaSource.open(song).use { source ->
            MediaSink.open(covered).use { sink ->
                sink.addCoverPicture(bytes)
                val copy = sink.addCopyStream(source, source.streams.single())
                @OptIn(KiteFFmpegLowLevelApi::class)
                source.openPacketReader(source.streams).use { reader -> while (true) (reader.read() ?: break).use(copy::write) }
            }
        }
        for ((from, to) in listOf(0L to Long.MAX_VALUE, 1_000_000L to 3_000_000L, 5_000_000L to 9_000_000L)) {
            val output = path("mkv").also { transcode(covered, it, from, to) }
            val length = (minOf(to, 6_000_000L) - from) / 1e6
            assertSpan(0.0, length, span(output, MediaType.Audio), "the sound from $from")
            assertSpan(0.0, length, span(output, MediaType.Video), "the cover from $from")
            val rate = MediaSource.open(output).use { source -> source.primaryVideo?.video?.frameRate }
            assertEquals(Rational(10, 1), rate)
        }
    }

    /** An AVI rounds the time of a seek to the nearest picture, which can be the one after it (#593). */
    @Test
    fun aQuickThumbnailOfAnAviIsTheKeyframeBeforeTheTime() {
        val input = generated(
            "avi", "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=20", "-f", "lavfi", "-i", "sine=440:d=20", "-c:v", "mjpeg", "-c:a", "pcm_s16le",
        )
        MediaSource.open(input).use { source ->
            for (at in listOf(5_000L, 35_000L, 10_025_000L, 10_035_000L, 15_030_000L, 19_039_000L)) {
                for (pick in listOf(FramePick.Keyframe, FramePick.Shown)) {
                    val shows = runBlocking { source.extractFrame(at, pick = pick) }.use { trackMicros(it.info, source) }
                    assertEquals(at / 40_000 * 40_000, shows, "$pick at $at")
                }
            }
        }
    }

    /** A plain row of pictures has no times to seek by, so a call that needs a place reads from the first byte (#594). */
    @Test
    fun aRowOfJpegPicturesGivesThumbnailsAndCuts() {
        run {
            val input = generated("mjpeg", "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=4", "-c:v", "mjpeg")
            MediaSource.open(input).use { source ->
                assertEquals(false, source.isSeekable)
                for (pick in FramePick.entries) {
                    val shows = runBlocking { source.extractFrame(1_300_000L, pick = pick) }.use { trackMicros(it.info, source) }
                    assertEquals(if (pick == FramePick.AtOrAfter) 1_320_000L else 1_280_000L, shows, "$pick")
                }
            }
            val output = path("mkv")
            runBlocking { Transcoder.transcode(input, output, spec = VideoEncoderSpec(codec = CodecId.Mpeg4), startMicros = 1_000_000L) }
            assertSpan(0.0, 3.0, span(output, MediaType.Video), "a cut")
        }
    }

    /** FFmpeg counts the pictures of these raw streams, so a seek by time works in them. */
    @Test
    fun aRawStreamWhosePicturesFFmpegCountsStillSeeks() {
        for ((extension, codec) in listOf("m2v" to "mpeg2video", "m4v" to "mpeg4", "h263" to "h263")) {
            val format = if (extension == "m4v") arrayOf("-f", "m4v") else emptyArray()
            val input = generated(extension, "-f", "lavfi", "-i", "testsrc2=s=352x288:r=25:d=8", "-c:v", codec, "-g", "25", *format)
            MediaSource.open(input).use { source ->
                assertTrue(source.isSeekable, extension)
                source.openPacketReader(source.streams).use { reader ->
                    reader.seek(6_030_000L)
                    checkNotNull(reader.read()).use { packet ->
                        val decodes = checkNotNull(packet.dtsMicros)
                        assertTrue(packet.isKeyframe && decodes in 4_500_000L..6_030_000L, "$extension landed at $decodes")
                    }
                }
            }
        }
    }

    /** Whichever way a seek goes, a file without times refuses it and stays where it is (#581). */
    @Test
    fun aRawStreamWithoutTimesRefusesEverySeekAndReadsOn() {
        for ((extension, codec) in listOf("h264" to "libx264", "hevc" to "libx265", "mjpeg" to "mjpeg")) {
            val input = generated(extension, "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=2", "-c:v", codec)
            MediaSource.open(input).use { source ->
                source.openPacketReader(source.streams).use { reader ->
                    for (direction in SeekDirection.entries) {
                        checkNotNull(reader.read()).close()
                        val refusal = assertFailsWith<FFmpegException>("$extension $direction") { reader.seek(1_000_000L, direction) }
                        assertIs<FFmpegError.SeekRefused>(refusal.error, "$extension $direction")
                    }
                    assertEquals(50 - SeekDirection.entries.size, generateSequence { reader.read() }.onEach { it.close() }.count(), extension)
                }
            }
        }
    }

    /** What the header says, says more than there is, or does not say of the length of a file (#592). */
    @Test
    fun aCutPastTheEndOfTheContentIsRefused() {
        val film = arrayOf(
            "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=8", "-f", "lavfi", "-i", "sine=440:d=8", "-c:v", "mpeg4", "-c:a", "aac",
        )
        val stated = generated("mkv", *film)
        val live = generated("mkv", *film, "-live", "1")
        val boasting = path("mkv").also { writeContractBytes(it, readContractBytes(stated).let { all -> all.copyOf(all.size / 2) }) }
        for ((name, input) in listOf("stated" to stated, "live" to live, "cut short" to boasting)) {
            val start = if (name == "cut short") 6_500_000L else 20_000_000L
            for (call in listOf<(String) -> Unit>({ transcode(input, it, start, start + 5_000_000) }, { remux(input, it, start, start + 5_000_000) })) {
                val output = path("mkv").also { writeContractBytes(it, "an earlier file".encodeToByteArray()) }
                val failure = assertFailsWith<FFmpegException>(name) { call(output) }
                val error = assertIs<FFmpegError.InvalidArgument>(failure.error, "$name: ${failure.error}")
                assertTrue("ends at" in error.message, error.message)
                assertContentEquals("an earlier file".encodeToByteArray(), readContractBytes(output), name)
            }
        }
        val output = path("mkv").also { transcode(stated, it, 7_000_000, 12_000_000) }
        assertSpan(0.0, 1.0, span(output, MediaType.Audio), "a cut that ends outside")
    }
}
