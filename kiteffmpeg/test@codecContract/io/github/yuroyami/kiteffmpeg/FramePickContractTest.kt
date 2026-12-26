package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions
import io.github.yuroyami.kiteffmpeg.dsl.DecoderSkip
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What each [FramePick] answers, against the times and the pixels of a full decode (#486, #489). */
@OptIn(KiteFFmpegLowLevelApi::class)
class FramePickContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun clip(extension: String, vararg options: String): String {
        val out = contractOutputPath(extension).also(paths::add)
        MediaOracle.generate(options.toList(), out)
        return out
    }

    private fun source(filter: String) = arrayOf("-f", "lavfi", "-i", filter)

    private class Picture(val micros: Long, val key: Boolean, val pixels: ByteArray)

    /** Every frame of a full decode, in the order that it shows. */
    private suspend fun picturesOf(input: String): List<Picture> = MediaSource.open(input).use { source ->
        val video = checkNotNull(source.primaryVideo)
        source.decodedFrames(video).toList().map { frame ->
            frame.use { Picture(checkNotNull(it.ptsMicros) - source.startTimeMicros, it.info.isKeyframe, it.copyPlanesToByteArray()) }
        }
    }

    /** Asks every way to extract for [targets] with [pick], and expects the picture that [expected] finds. */
    private suspend fun check(input: String, pick: FramePick, targets: List<Long>, expected: (Long) -> Picture) {
        suspend fun checkOne(way: String, target: Long, info: FrameInfo, startMicros: Long, pixels: ByteArray) {
            val wanted = expected(target)
            assertEquals(wanted.micros, rescaleQ(info.pts, info.timeBase, Rational.Microseconds) - startMicros, "$way, $pick at $target")
            assertContentEquals(wanted.pixels, pixels, "$way, $pick at $target: the picture")
        }
        MediaSource.open(input).use { source ->
            for (target in targets) {
                source.extractFrame(target, pick = pick).use {
                    checkOne("extractFrame", target, it.info, source.startTimeMicros, it.copyPlanesToByteArray())
                }
            }
            source.openFrameExtractor().use { extractor ->
                // Forward goes on from the last answer, and the mix seeks.
                for (target in targets.sorted() + targets.sorted().reversed() + targets) {
                    extractor.extract(target, pick).use {
                        checkOne("extractor", target, it.info, source.startTimeMicros, it.copyPlanesToByteArray())
                    }
                }
            }
        }
        val runtime = FFmpeg.createAsyncRuntime()
        try {
            runtime.open(AsyncBytes(readContractBytes(input))).useAsync { source ->
                source.extractFrame(targets[1], pick = pick).useAsync {
                    checkOne("asynchronous extractFrame", targets[1], it.info, source.info.startTimeMicros, it.copyPlanesToByteArray())
                }
                source.openFrameExtractor().useAsync { extractor ->
                    for (target in targets) {
                        extractor.extract(target, pick).useAsync {
                            checkOne("asynchronous extractor", target, it.info, source.info.startTimeMicros, it.copyPlanesToByteArray())
                        }
                    }
                }
            }
        } finally {
            runtime.close()
        }
    }

    private fun answersTheKeyframeBefore(extension: String, vararg codec: String) = runBlocking {
        val input = clip(extension, *source("testsrc2=size=160x120:rate=25:duration=8"), *codec)
        val pictures = picturesOf(input)
        val keys = pictures.filter { it.key }
        assertTrue(keys.size in 7..9, "a keyframe every second: ${keys.map { it.micros }}")
        val targets = listOf(0L, 40_000L, 990_000L, 1_000_000L, 2_480_000L, 3_960_000L, 5_500_000L, 7_960_000L, 60_000_000L, 1_500_000L)
        check(input, FramePick.Keyframe, targets) { target -> keys.last { it.micros <= target } }
    }

    @Test
    fun aKeyframeOfH264WithBFramesIsTheOneBeforeTheTime() =
        answersTheKeyframeBefore("mp4", "-c:v", "libx264", "-g", "25", "-keyint_min", "25", "-sc_threshold", "0", "-bf", "3")

    @Test
    fun aKeyframeOfAnMpegTsClipIsTheOneBeforeTheTime() =
        answersTheKeyframeBefore("ts", "-c:v", "libx264", "-g", "25", "-keyint_min", "25", "-sc_threshold", "0", "-bf", "3")

    @Test
    fun aKeyframeOfHevcWithAnOpenGroupOfPicturesIsTheOneBeforeTheTime() = answersTheKeyframeBefore(
        "mkv", "-c:v", "libx265", "-x265-params", "keyint=25:min-keyint=25:scenecut=0:open-gop=1:bframes=3:log-level=error",
    )

    @Test
    fun aKeyframeOfVp9IsTheOneBeforeTheTime() =
        answersTheKeyframeBefore("webm", "-c:v", "libvpx-vp9", "-g", "25", "-b:v", "200k", "-deadline", "realtime", "-cpu-used", "8")

    @Test
    fun aKeyframeOfInterlacedMpeg2IsTheOneBeforeTheTime() =
        answersTheKeyframeBefore("ts", "-c:v", "mpeg2video", "-g", "25", "-bf", "2", "-flags", "+ildct+ilme", "-vf", "setfield=tff", "-b:v", "1M")

    @Test
    fun aStreamThatCannotSeekAnswersItsPicturesToo() = runBlocking {
        val input = clip("h264", *source("testsrc2=size=160x120:rate=25:duration=4"), "-c:v", "libx264", "-g", "25", "-bf", "0", "-f", "h264")
        val pixels = MediaSource.open(input).use { source ->
            source.decodedFrames(checkNotNull(source.primaryVideo)).toList().map { frame -> frame.use { it.info.isKeyframe to it.copyPlanesToByteArray() } }
        }
        MediaSource.open(input).use { source ->
            source.openFrameExtractor().use { extractor ->
                for (target in listOf(1_990_000L, 2_010_000L, 500_000L, 90_000_000L)) {
                    val at = (target / 40_000L).toInt().coerceAtMost(pixels.lastIndex)
                    extractor.extract(target, FramePick.Shown).use { assertContentEquals(pixels[at].second, it.copyPlanesToByteArray(), "shown at $target") }
                    val key = (0..at).last { pixels[it].first }
                    extractor.extract(target, FramePick.Keyframe).use { assertContentEquals(pixels[key].second, it.copyPlanesToByteArray(), "keyframe at $target") }
                }
            }
        }
    }

    /** Runs of 25 frames a second between long gaps, so that a frame lasts from 40 ms to more than a second. */
    private val uneven = "testsrc2=size=160x120:rate=25:duration=20,select='lt(mod(n\\,60)\\,12)+not(mod(n\\,29))'"

    private fun answersTheShownFrame(extension: String, vararg codec: String) = runBlocking {
        val input = clip(extension, *source(uneven), "-fps_mode", "vfr", *codec)
        val pictures = picturesOf(input)
        assertTrue(pictures.size > 50 && pictures.zipWithNext().any { (a, b) -> b.micros - a.micros > 500_000L }, "the clip is uneven")
        val last = pictures.last()
        val end = MediaSource.open(input).use { checkNotNull(it.durationMicros) }
        val fixed = listOf(0L, last.micros + 10_000L, end, end + 60_000_000L)
        // Steps of a third of a second and a bit, in an order that goes on and jumps.
        val spread = (0 until 46).map { (it * 7 % 46) * 431_000L }
        check(input, FramePick.Shown, fixed + spread) { target -> pictures.lastOrNull { it.micros <= target } ?: pictures.first() }
    }

    private val h264 = arrayOf("-c:v", "libx264", "-g", "50", "-bf", "3", "-b_strategy", "0")

    @Test
    fun theShownFrameOfAnUnevenMp4ClipIsTheLastOneByTheTime() = answersTheShownFrame("mp4", *h264)

    @Test
    fun theShownFrameOfAnUnevenMatroskaClipIsTheLastOneByTheTime() = answersTheShownFrame("mkv", *h264)

    @Test
    fun theShownFrameOfAnUnevenMpegTsClipIsTheLastOneByTheTime() = answersTheShownFrame("ts", *h264)

    @Test
    fun aTimeBeforeTheFirstPictureAnswersTheFirstOne() = runBlocking {
        val input = clip(
            "mkv", *source("sine=duration=6"), "-itsoffset", "2", *source("testsrc2=size=160x120:rate=25:duration=2"),
            "-map", "0", "-map", "1", "-c:v", "libx264", "-g", "10",
        )
        val pictures = picturesOf(input)
        assertTrue(pictures.first().micros >= 1_900_000L, "the picture starts late")
        // Four seconds after the start of the sound the picture is over, and the sound goes on.
        check(input, FramePick.Shown, listOf(0L, 1_000_000L, 5_500_000L, 2_500_000L)) { target ->
            pictures.lastOrNull { it.micros <= target } ?: pictures.first()
        }
        check(input, FramePick.Keyframe, listOf(500_000L, 0L)) { pictures.first() }
    }

    @Test
    fun aMixOfPicksOnOneExtractorAnswersEachAsAlone() = runBlocking {
        val input = clip("mkv", *source(uneven), "-fps_mode", "vfr", *h264)
        val pictures = picturesOf(input)
        val keys = pictures.filter { it.key }
        MediaSource.open(input).use { source ->
            source.openFrameExtractor().use { extractor ->
                var target = 100_000L
                for (step in 0 until 60) {
                    val pick = listOf(FramePick.Shown, FramePick.AtOrAfter, FramePick.AtOrAfter, FramePick.Shown, FramePick.Shown, FramePick.Keyframe)[step % 6]
                    val wanted = when (pick) {
                        FramePick.Shown -> pictures.last { it.micros <= target }
                        FramePick.AtOrAfter -> pictures.first { it.micros >= target }
                        FramePick.Keyframe -> keys.last { it.micros <= target }
                    }
                    extractor.extract(target, pick).use {
                        assertEquals(wanted.micros, checkNotNull(it.ptsMicros) - source.startTimeMicros, "$pick at $target, step $step")
                        assertContentEquals(wanted.pixels, it.copyPlanesToByteArray(), "$pick at $target, step $step")
                    }
                    target += if (step % 5 == 0) 0L else 290_000L
                }
            }
        }
    }

    /** A frame handed out belongs to the caller, also while the extractor keeps it for the next answer. */
    @Test
    fun aShownFrameOutlivesItsExtractor() = runBlocking {
        val input = clip("mkv", *source(uneven), "-fps_mode", "vfr", *h264)
        MediaSource.open(input).use { source ->
            val extractor = source.openFrameExtractor()
            val first = extractor.extract(3_000_000L, FramePick.Shown)
            val again = extractor.extract(3_000_000L, FramePick.Shown)
            val pixels = first.copyPlanesToByteArray()
            first.close()
            extractor.close()
            again.use { assertContentEquals(pixels, it.copyPlanesToByteArray()) }
        }
    }

    @Test
    fun decodeOptionsReachEveryCall() = runBlocking {
        val input = clip("mp4", *source("testsrc2=size=160x120:rate=25:duration=4"), "-c:v", "libx264", "-g", "25", "-bf", "0")
        val keysOnly = DecodeOptions(options = DecoderOptions(skipFrame = DecoderSkip.NonKey), threadCount = 1)
        val wrong = DecodeOptions(decoder = DecoderId("vp9"))
        MediaSource.open(input).use { source ->
            val video = checkNotNull(source.primaryVideo)
            assertEquals(4, source.decodedFrames(video, keysOnly).toList().onEach(Frame::close).size)
            // The next picture after 1.2 s that decodes at all is the keyframe at 2 s.
            source.extractFrame(1_200_000L, decode = keysOnly).use { assertEquals(2_000_000L, it.ptsMicros) }
            source.openFrameExtractor(decode = keysOnly).use { extractor ->
                extractor.extract(1_200_000L).use { assertEquals(2_000_000L, it.ptsMicros) }
                extractor.extract(1_200_000L, FramePick.Shown).use { assertEquals(1_000_000L, it.ptsMicros) }
            }
            assertFailsWith<FFmpegException> { source.decodedFrames(video, wrong).toList() }
            assertFailsWith<FFmpegException> { source.extractFrame(0L, decode = wrong) }
            assertFailsWith<FFmpegException> { source.openFrameExtractor(decode = wrong) }
            source.seekMicros(0L)
            source.decodedFrames(video, DecodeOptions(decoder = DecoderId("h264"))).toList().also { assertEquals(100, it.size) }.forEach(Frame::close)
            // No hardware here or a hardware decoder: the pictures come either way.
            val hardware = DecodeOptions(VideoDecoding.Hardware)
            source.seekMicros(0L)
            assertEquals(100, source.decodedFrames(video, hardware).toList().onEach(Frame::close).size)
            source.openFrameExtractor(decode = hardware).use { extractor -> extractor.extract(1_200_000L).use { assertEquals(1_200_000L, it.ptsMicros) } }
        }
        val runtime = FFmpeg.createAsyncRuntime()
        try {
            runtime.open(AsyncBytes(readContractBytes(input))).useAsync { source ->
                val video = checkNotNull(source.info.primaryVideo)
                var frames = 0
                source.decodedFrames(video, keysOnly).collect { frames++; it.close() }
                assertEquals(4, frames)
                source.extractFrame(1_200_000L, decode = keysOnly).useAsync { assertEquals(2_000_000L, it.ptsMicros) }
                assertFailsWith<FFmpegException> { source.openFrameExtractor(decode = wrong) }
                // The refused open gave the reader back.
                source.openFrameExtractor(decode = keysOnly).useAsync { extractor ->
                    extractor.extract(1_200_000L, FramePick.Shown).useAsync { assertEquals(1_000_000L, it.ptsMicros) }
                }
            }
        } finally {
            runtime.close()
        }
    }

    /** The sound of an MP3 from LAME starts at 23 ms, and its cover has the time 0. */
    @Test
    fun aCoverAnswersEveryTimeAndEveryPick() = runBlocking {
        val cover = clip("png", *source("color=red:s=64x48"), "-frames:v", "1")
        for ((extension, encoder) in listOf("mp3" to "libmp3lame", "m4a" to "aac", "flac" to "flac")) {
            val song = clip(extension, *source("sine=440:d=2"), "-i", cover, "-map", "0", "-map", "1", "-c:a", encoder, "-c:v", "copy", "-disposition:v", "attached_pic")
            MediaSource.open(song).use { source ->
                for (pick in FramePick.entries) for (at in listOf(0L, 1_000_000L, 0L)) {
                    source.extractFrame(at, pick = pick).use { assertEquals(64, it.info.width, "$extension $pick $at") }
                }
                source.openFrameExtractor().use { extractor ->
                    for (pick in FramePick.entries) for (at in listOf(0L, 1_000_000L, 0L)) {
                        extractor.extract(at, pick).use { assertEquals(64, it.info.width, "extractor: $extension $pick $at") }
                    }
                }
            }
        }
    }

    /** The thread of the caller stays free while the picture decodes (#498). */
    @Test
    fun anExtractionLeavesTheThreadOfItsCallerFree() = runBlocking {
        val input = clip("mkv", *source("testsrc2=size=640x480:rate=25:duration=12"), "-c:v", "libx264", "-preset", "ultrafast", "-g", "300", "-bf", "0")
        MediaSource.open(input).use { source ->
            // This test runs on one thread, so nothing ticks while that thread decodes. A yield and not a delay:
            // the shortest delay is about 15 ms on Windows, and the decode is over after a few of them.
            // A thread that is held gets 2 ticks. A free one gets thousands, or 94 on a machine that is short of processors.
            var ticks = 0
            val ticker = launch { while (true) { ticks++; kotlinx.coroutines.yield() } }
            source.extractFrame(11_000_000L).close()
            assertTrue(ticks > 20, "extractFrame let the thread run $ticks times")
            ticks = 0
            source.openFrameExtractor().use { it.extract(11_000_000L).close() }
            assertTrue(ticks > 20, "extract let the thread run $ticks times")
            ticker.cancel()
        }
    }

    /** A byte source whose reads wait after [stallAfter], until something cuts them. */
    private class Stalling(private val bytes: SyncBytes) : MediaByteSource by bytes {
        @kotlin.concurrent.Volatile var stalls = false
        @kotlin.concurrent.Volatile var waiting = false
        @kotlin.concurrent.Volatile private var cut = false

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            while (stalls && !cut) waiting = true
            if (cut) {
                cut = false
                stalls = false
                throw IllegalStateException("the read was cut")
            }
            return bytes.read(into, offset, length)
        }

        override fun cancelRead() {
            if (stalls) cut = true
        }
    }

    /** A cancel ends a read that waits, and the source reads on after the next seek (#498). */
    @Test
    fun aCancelEndsAnExtractionThatWaitsForItsBytes() = runBlocking {
        val input = clip("mkv", *source("testsrc2=size=320x240:rate=25:duration=12"), "-c:v", "libx264", "-g", "25", "-bf", "0")
        val bytes = Stalling(SyncBytes(readContractBytes(input)))
        MediaSource.open(bytes).use { source ->
            assertTrue(source.recoversFromCancel)
            source.openFrameExtractor().use { extractor ->
                extractor.extract(1_000_000L).close()
                bytes.stalls = true
                val before = FFmpeg.nativeObjectCounts()
                val job = launch(start = CoroutineStart.UNDISPATCHED) { extractor.extract(9_000_000L).close() }
                withTimeout(20_000) {
                    while (!bytes.waiting) kotlinx.coroutines.delay(1)
                    job.cancelAndJoin()
                }
                assertTrue(job.isCancelled)
                assertEquals(before.liveFrames, FFmpeg.nativeObjectCounts().liveFrames, "the cancelled call left a frame")
                extractor.extract(9_000_000L).use { assertEquals(9_000_000L, it.ptsMicros) }
            }
        }
    }

    @Test
    fun aTimeAfterTheEndStillFailsWithTheDefaultPick() = runBlocking {
        val input = clip("mkv", *source("testsrc2=size=160x120:rate=25:duration=2"), "-c:v", "libx264")
        MediaSource.open(input).use { source ->
            assertIs<FFmpegError.EndOfFile>(assertFailsWith<FFmpegException> { source.extractFrame(9_000_000L) }.error)
            assertNotNull(source.extractFrame(9_000_000L, pick = FramePick.Shown)).use { assertEquals(1_960_000L, it.ptsMicros) }
        }
    }

    @Test
    fun soundAnswersTheFrameThatPlays() = runBlocking {
        val input = clip("flac", *source("sine=duration=5:sample_rate=48000"), "-ac", "1")
        MediaSource.open(input).use { source ->
            val sound = source.streams.single()
            for (pick in listOf(FramePick.Shown, FramePick.Keyframe)) {
                source.extractFrame(3_000_000L, sound, pick).use {
                    val start = checkNotNull(it.ptsMicros)
                    val length = it.info.sampleCount * 1_000_000L / it.info.sampleRate
                    assertTrue(3_000_000L in start until start + length + 2, "$pick answered ${start}µs for $length")
                }
            }
        }
    }
}
