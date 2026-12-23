package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * A stream that states no times, as raw H.264 and H.265 do, plays at the rate it declares (#362).
 * FFmpeg's reader leaves the times unset, so a transcode dropped every picture and a copy put all of
 * them into 40 ms, or failed at the first packet of a stream with B-frames.
 */
internal class UntimedStreamContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** Four seconds at 25 fps with a keyframe each second, or null without an `ffmpeg` that writes it. */
    private fun raw(codec: String, extension: String, bFrames: Int): String? {
        val file = path(extension)
        // Each picture has a grey level of its own, so a decoded one says which it was.
        val source = "color=c=black:s=64x64:r=25:d=4,format=yuv420p,geq=lum='8+4*mod(N\\,60)+8*mod(floor(X/8)+floor(Y/8)\\,2)':cb=128:cr=128"
        val options = when (codec) {
            "libx265" -> listOf("-x265-params", "log-level=none:keyint=25:min-keyint=25:bframes=$bFrames:open-gop=0")
            else -> listOf("-g", "25", "-bf", "$bFrames")
        }
        return file.takeIf { MediaOracle.generate(listOf("-f", "lavfi", "-i", source, "-c:v", codec) + options + listOf("-f", extension), it) }
    }

    private fun rawFiles(): List<String> = listOfNotNull(
        raw("libx264", "h264", bFrames = 0),
        raw("libx264", "h264", bFrames = 2),
        raw("libx265", "hevc", bFrames = 2),
    )

    /** What each decoded picture of [path] shows, as the mean of its luma. */
    private fun levels(path: String): List<Double> = MediaSource.open(path).use { source ->
        runBlocking { source.decodedFrames(checkNotNull(source.primaryVideo)).toList() }.map { frame ->
            frame.use { f -> f.copyPlanesToByteArray().take(64 * 64).map { it.toInt() and 0xFF }.average() }
        }
    }

    private fun assertShowsTheInput(input: String, output: String, pictures: IntRange) {
        val times = TranscodeFixtures.decodedFrameTimes(output)
        assertEquals(pictures.count(), times.size, "$input to $output")
        times.forEachIndexed { i, time -> assertTrue(abs(time - i * 40_000L) <= 1_000L, "picture $i of $output shows at $time us") }
        val before = levels(input).slice(pictures)
        val after = levels(output)
        for (i in before.indices) assertTrue(abs(before[i] - after[i]) < 2.5, "picture $i of $output shows another one: ${after[i]} for ${before[i]}")
    }

    @Test
    fun aTranscodeOfARawStreamKeepsEveryPicture() {
        val files = rawFiles().ifEmpty { return println("untimed contract degraded: no ffmpeg") }
        for (input in files) {
            val output = path("mp4")
            runBlocking { Transcoder.transcode(input, output, spec = TranscodeFixtures.videoSpec(Rational(25, 1))) }
            assertShowsTheInput(input, output, 0 until 100)
        }
    }

    @Test
    fun aCopyOfARawStreamKeepsEveryPictureInOrder() {
        for (input in rawFiles()) {
            for (extension in listOf("mp4", "mkv")) {
                val output = path(extension)
                runBlocking { Remuxer.remux(input, output) }
                assertShowsTheInput(input, output, 0 until 100)
            }
            val output = path("mp4")
            runBlocking { Transcoder.transcode(input, output, videoCopy = true) }
            assertShowsTheInput(input, output, 0 until 100)
        }
    }

    /** The cut lands inside the second group of pictures: a copy starts on its keyframe, an encode on the cut. */
    @Test
    fun aCutOfARawStreamStartsWhereItWasAsked() {
        for (input in rawFiles()) {
            val copied = path("mkv")
            runBlocking { Remuxer.remux(input, copied, startMicros = 1_500_000L) }
            assertShowsTheInput(input, copied, 25 until 100)
            val encoded = path("mkv")
            runBlocking {
                Transcoder.transcode(
                    input, encoded, spec = TranscodeFixtures.videoSpec(Rational(25, 1)), startMicros = 1_520_000L, endMicros = 2_520_000L,
                )
            }
            assertShowsTheInput(input, encoded, 38 until 63)
        }
    }

    @Test
    fun aCallersOwnCopyOfARawStreamIsTimedToo() {
        for (input in rawFiles()) {
            val output = path("mp4")
            copyWithAReader(input, output)
            assertShowsTheInput(input, output, 0 until 100)
        }
    }

    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun copyWithAReader(input: String, output: String): Unit = MediaSource.open(input).use { source ->
        val video = checkNotNull(source.primaryVideo)
        MediaSink.open(output).use { sink ->
            val copy = sink.addCopyStream(source, video)
            source.openPacketReader(listOf(video)).use { reader ->
                while (true) (reader.read() ?: break).use(copy::write)
            }
        }
    }

    @Test
    @OptIn(KiteFFmpegLowLevelApi::class)
    fun decodedFramesOfARawStreamCarryTheirTimes() {
        for (input in rawFiles()) {
            val times = MediaSource.open(input).use { source ->
                runBlocking { source.decodedFrames(checkNotNull(source.primaryVideo)).toList() }.map { it.use { f -> f.ptsMicros } }
            }
            assertEquals(List(100) { it * 40_000L }, times, input)
        }
    }

    @Test
    fun aTranscodeOfTheCoverOfASongShowsTheCover() {
        val sound = path("mp3")
        val cover = path("jpg")
        val song = path("mp3")
        val written = MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=duration=2", "-c:a", "libmp3lame"), sound) &&
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "color=c=red:s=64x64:d=1", "-frames:v", "1"), cover) &&
            MediaOracle.generate(listOf("-i", sound, "-i", cover, "-map", "0", "-map", "1", "-c", "copy", "-disposition:v", "attached_pic"), song)
        if (!written) return println("untimed contract degraded: no ffmpeg")
        for (start in listOf(0L, 1_000_000L)) {
            val output = path("mkv")
            runBlocking { Transcoder.transcode(song, output, spec = TranscodeFixtures.videoSpec(Rational(25, 1)), startMicros = start) }
            assertEquals(listOf(0L), TranscodeFixtures.decodedFrameTimes(output), "the cover of a song from $start us")
        }
    }

    @Test
    fun aTranscodeWhosePicturesHaveNoTimeFailsAndSaysSo() {
        val input = path("mp4").also { TranscodeFixtures.writeConstantRateVideo(it, Rational(25, 1), frames = 10) }
        val refused = assertFailsWith<FFmpegException> {
            runBlocking {
                Transcoder.transcode(input, path("mkv"), spec = TranscodeFixtures.videoSpec(Rational(25, 1)), videoFilter = "setpts=NAN")
            }
        }
        assertTrue(refused.error is FFmpegError.InvalidArgument, "${refused.error}")
        assertTrue("states a time" in refused.message.orEmpty(), refused.message)
    }
}
