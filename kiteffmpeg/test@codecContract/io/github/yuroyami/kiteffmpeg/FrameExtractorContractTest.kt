package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.TimeSource

/**
 * A [FrameExtractor] keeps one decoder for many targets and answers, for each target, the picture
 * that [MediaSource.extractFrame] answers (#261). The targets go forward a little, which decodes
 * on without a seek, backward and far ahead, which seek, and onto the same frame twice. The clips
 * are H.264 with referenced and unreferenced B-frames, so the frames the decoder skips on its way
 * to a target are real.
 */
class FrameExtractorContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** Twenty seconds of H.264 at 25 fps, a keyframe every two seconds, three B-frames in a row. */
    private fun clip(extension: String): String? {
        val out = contractOutputPath(extension).also(paths::add)
        val made = MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=size=160x120:rate=25:duration=20",
                "-c:v", "libx264", "-g", "50", "-bf", "3", "-b_strategy", "0", "-x264-params", "b-pyramid=normal",
            ),
            out,
        )
        return out.takeIf { made }
    }

    private val targets = listOf(
        3_000_000L, 3_040_000L, 3_500_000L, 4_900_000L, // on from each answer, without a seek
        1_000_000L, // backward
        15_020_000L, // far ahead
        15_020_000L, // the same target again
        15_000_000L, // a little backward
        19_960_000L, // the last frame
        0L,
    )

    private fun answersLikeExtractFrame(extension: String) = runBlocking {
        val input = clip(extension) ?: return@runBlocking println("frame extractor contract degraded: no ffmpeg")
        val expected = MediaSource.open(input).use { source ->
            targets.map { target -> source.extractFrame(target).use { it.info.pts to it.copyPlanesToByteArray() } }
        }
        MediaSource.open(input).use { source ->
            source.openFrameExtractor().use { extractor ->
                targets.forEachIndexed { index, target ->
                    extractor.extract(target).use { frame ->
                        assertEquals(expected[index].first, frame.info.pts, "$extension at ${target}µs: the frame's time")
                        assertContentEquals(expected[index].second, frame.copyPlanesToByteArray(), "$extension at ${target}µs: the picture")
                    }
                }
            }
        }
    }

    @Test
    fun anMp4ClipAnswersLikeExtractFrame() = answersLikeExtractFrame("mp4")

    @Test
    fun aMatroskaClipAnswersLikeExtractFrame() = answersLikeExtractFrame("mkv")

    @Test
    fun anMpegTsClipAnswersLikeExtractFrame() = answersLikeExtractFrame("ts")

    @Test
    fun aStreamThatCannotSeekIsWalkedFromItsFirstByte() = runBlocking {
        val input = contractOutputPath("h264").also(paths::add)
        val made = MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc=size=160x120:rate=25:duration=4", "-c:v", "libx264", "-g", "25", "-bf", "0", "-f", "h264"),
            input,
        )
        if (!made) return@runBlocking println("frame extractor contract degraded: no ffmpeg")
        val pictures = MediaSource.open(input).use { source ->
            source.decodedFrames(checkNotNull(source.primaryVideo)).toList().map { frame -> frame.use { it.copyPlanesToByteArray() } }
        }
        MediaSource.open(input).use { source ->
            source.openFrameExtractor().use { extractor ->
                // Forward from the start, on without a seek, then backward to before the first answer.
                for (target in listOf(2_000_000L, 2_400_000L, 400_000L)) {
                    val index = (target / 40_000L).toInt()
                    extractor.extract(target).use { frame ->
                        assertContentEquals(pictures[index], frame.copyPlanesToByteArray(), "the picture at ${target}µs is frame $index")
                    }
                }
            }
        }
    }

    @Test
    fun aTargetPastTheEndFailsAndTheExtractorGoesOn() = runBlocking {
        val input = clip("mkv") ?: return@runBlocking println("frame extractor contract degraded: no ffmpeg")
        MediaSource.open(input).use { source ->
            source.openFrameExtractor().use { extractor ->
                extractor.extract(19_000_000L).close()
                assertFailsWith<FFmpegException> { extractor.extract(30_000_000L) }
                val expected = MediaSource.open(input).use { other -> other.extractFrame(5_000_000L).use { it.copyPlanesToByteArray() } }
                extractor.extract(5_000_000L).use { assertContentEquals(expected, it.copyPlanesToByteArray()) }
            }
        }
    }

    private fun shortGops(): String? {
        val out = contractOutputPath("mkv").also(paths::add)
        val made = MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25:duration=20", "-c:v", "libx264", "-g", "50", "-bf", "0"),
            out,
        )
        return out.takeIf { made }
    }

    /** A cancelled walk leaves the reader and the decoder ahead of the last answer (#365). */
    @Test
    @OptIn(KiteFFmpegLowLevelApi::class)
    fun aTargetAfterACancelledWalkAnswersLikeExtractFrame() = runBlocking {
        val input = shortGops() ?: return@runBlocking println("frame extractor contract degraded: no ffmpeg")
        val bytes = readContractBytes(input)
        val near = MediaSource.open(input).use { source ->
            source.openPacketReader(source.streams).use { reader ->
                generateSequence { reader.read() }.map { p -> p.use { checkNotNull(it.ptsMicros) to it.bytePosition } }.first { it.first >= 11_400_000L }.second
            }
        }
        var walk: Job? = null
        val cancelling = object : MediaByteSource by SyncBytes(bytes) {
            private val inner = SyncBytes(bytes)
            private var position = 0L
            override fun read(into: ByteArray, offset: Int, length: Int): Int =
                inner.read(into, offset, length).also { position += it; if (position > near) walk?.cancel() }
            override fun seek(position: Long) {
                this.position = position
                inner.seek(position)
            }
        }
        MediaSource.open(cancelling).use { source ->
            source.openFrameExtractor().use { extractor ->
                extractor.extract(10_000_000L).close()
                walk = launch(start = CoroutineStart.LAZY) { extractor.extract(11_900_000L).close() }
                walk?.join()
                assertEquals(true, walk?.isCancelled, "the walk reached its target")
                walk = null
                extractor.extract(10_200_000L).use { assertEquals(10_200_000L, it.ptsMicros) }
            }
        }
    }

    /** After cancelRead a source reads again only from a seek, so the next target seeks (#365). */
    @Test
    @OptIn(KiteFFmpegLowLevelApi::class)
    fun aTargetAfterACancelledReadSeeks() = runBlocking {
        val input = shortGops() ?: return@runBlocking println("frame extractor contract degraded: no ffmpeg")
        MediaSource.open(input).use { source ->
            source.openFrameExtractor().use { extractor ->
                extractor.extract(10_000_000L).close()
                source.cancelRead()
                assertFailsWith<FFmpegException> { extractor.extract(10_400_000L) }
                extractor.extract(10_800_000L).use { assertEquals(10_800_000L, it.ptsMicros) }
            }
        }
    }

    @Test
    fun anOpenExtractorHoldsTheSourcesReaderUntilItCloses() = runBlocking {
        val input = clip("mkv") ?: return@runBlocking println("frame extractor contract degraded: no ffmpeg")
        MediaSource.open(input).use { source ->
            val extractor = source.openFrameExtractor()
            assertFailsWith<IllegalStateException> { source.openFrameExtractor() }
            extractor.close()
            extractor.close()
            assertFailsWith<IllegalStateException> { extractor.extract(0L) }
            source.extractFrame(1_000_000L).close()
        }
    }

    @Test
    fun aStripOfThumbnailsCostsOneDecoder() = runBlocking {
        val input = clip("mp4") ?: return@runBlocking println("frame extractor contract degraded: no ffmpeg")
        val strip = (0 until 50).map { it * 390_000L }
        val oneByOne = MediaSource.open(input).use { source ->
            val started = TimeSource.Monotonic.markNow()
            strip.forEach { source.extractFrame(it).close() }
            started.elapsedNow()
        }
        val extractor = MediaSource.open(input).use { source ->
            source.openFrameExtractor().use { extractor ->
                val started = TimeSource.Monotonic.markNow()
                strip.forEach { extractor.extract(it).close() }
                started.elapsedNow()
            }
        }
        println("frame extractor contract: 50 thumbnails, extractFrame $oneByOne, extractor $extractor")
    }
}
