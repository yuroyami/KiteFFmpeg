package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.FilterChain
import io.github.yuroyami.kiteffmpeg.dsl.Scale
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The filters of the linked codec module, which a page reaches through [FilterGraph] (#349). */
@OptIn(KiteFFmpegLowLevelApi::class)
class WebFilterTest {

    @AfterTest fun finish() = forgetCodecModule()

    private fun onTheModule(body: suspend () -> Unit) = runTest { if (useLinkedCodecModule()) body() }

    @Test
    fun hasFilterAnswersWhatTheModuleCarries() = onTheModule {
        assertTrue(FFmpeg.hasFilter("bwdif"))
        assertTrue(FFmpeg.hasFilter("scale"))
        assertFalse(FFmpeg.hasFilter("overlay"))
        FFmpeg.components(FFmpegComponent.Filters).forEach { assertTrue(FFmpeg.hasFilter(it), "listed filter $it fails hasFilter") }
        FilterChain(listOf(Scale(16, 16))).requireAvailable()
    }

    @Test
    fun aGraphWithAFilterTheModuleLacksFailsTyped() = onTheModule {
        val failure = assertFailsWith<FFmpegException> {
            FilterGraph.buildVideo("hue=s=0", 32, 32, PixelFormat.Yuv420p, Rational(1, 25), Rational(25, 1))
        }
        assertIs<FFmpegError.FilterNotFound>(failure.error)
    }

    /** `send_field` makes a picture of each field, so an interlaced recording doubles its frame rate. */
    @Test
    fun anInterlacedClipGivesAPictureForEachField() = onTheModule {
        MediaSource.open(SyncBytes(clip)).use { source ->
            val video = source.primaryVideo!!
            val shape = video.video!!
            val frames = source.decodedFrames(video).toList()
            assertEquals(FRAMES, frames.size, "frames of the clip")
            val graph = FilterGraph.buildVideo(
                "bwdif=mode=send_field", shape.width, shape.height, frames.first().info.pixelFormat, video.timeBase, Rational(25, 1),
            )
            val times = ArrayList<Long?>()
            val pictures = ArrayList<ByteArray>()
            graph.use {
                val take = { out: Frame ->
                    assertEquals(64, out.info.width)
                    times += out.ptsMicros
                    pictures += out.copyPlanesToByteArray()
                    Unit
                }
                frames.forEach { frame -> it.feedInput(0, frame, take) }
                it.flushInput(0, take)
            }
            assertEquals(2 * FRAMES, times.size, "two pictures for each frame")
            assertEquals(List<Long?>(2 * FRAMES) { index -> index * 20_000L }, times, "one picture every 20 ms")
            assertTrue(pictures.zipWithNext().all { (a, b) -> !a.contentEquals(b) }, "each field is a moment of its own")
        }
    }

    @Test
    fun aGraphWithSeveralInputsReadsEachOne() = onTheModule {
        val inputs = listOf(
            VideoInput(64, 64, PixelFormat.Yuv420p, Rational.Microseconds, Rational(25, 1)),
        )
        FilterGraph.buildVideoMulti("[in0]scale=32:16[out]", inputs).use { graph ->
            val sizes = ArrayList<Pair<Int, Int>>()
            val picture = Frame.ofVideo(ByteArray(64 * 64 * 3 / 2), 64, 64, PixelFormat.Yuv420p, 0L)
            graph.feedInput(0, picture) { sizes += it.info.width to it.info.height }
            assertEquals(listOf(32 to 16), sizes)
        }
        val sound = listOf(AudioInput(48_000, SampleFormat.FltP, 2, Rational.Microseconds, channelLayoutMask = 3L))
        FilterGraph.buildAudioMulti("[in0]anull[out]", sound).use { graph ->
            var samples = 0
            graph.feedInput(0, Frame.ofAudio(ByteArray(480 * 8), 480, 48_000, 2, SampleFormat.FltP, 0L)) { samples += it.info.sampleCount }
            graph.flushInput(0) { samples += it.info.sampleCount }
            assertEquals(480, samples)
        }
    }

    @Test
    fun aFrameGivesBackTheBytesItWasMadeFrom() = onTheModule {
        val bytes = ByteArray(6 * 4 * 3 / 2) { (it * 7).toByte() }
        Frame.ofVideo(bytes, 6, 4, PixelFormat.Yuv420p, 40_000L).use { frame ->
            assertEquals(bytes.toList(), frame.copyPlanesToByteArray().toList())
            assertEquals(40_000L, frame.ptsMicros)
        }
        assertFailsWith<FFmpegException> { Frame.ofVideo(ByteArray(3), 6, 4, PixelFormat.Yuv420p, 0L) }
    }

    /** A graph is an object of the module, so [KiteFFmpegWeb.unload] refuses while one is open (#347). */
    @Test
    fun anOpenGraphOrResamplerKeepsTheModule() = onTheModule {
        val module = requireModule()
        // The page's tests share the module, and some leave a frame to the collector.
        val before = openObjects(module)
        val graph = FilterGraph.buildVideo("null", 32, 32, PixelFormat.Yuv420p, Rational(1, 25), Rational(25, 1))
        assertEquals(before + 1, openObjects(module), "with a graph open")
        assertFailsWith<IllegalStateException> { KiteFFmpegWeb.unload() }
        graph.close()
        val resampler = Resampler(AudioSpec(48_000, 2, SampleFormat.FltP), AudioSpec(44_100, 2, SampleFormat.S16))
        assertEquals(before + 1, openObjects(module), "with a resampler open")
        assertFailsWith<IllegalStateException> { KiteFFmpegWeb.unload() }
        resampler.close()
        assertEquals(before, openObjects(module), "with both closed")
    }

    private companion object {
        const val FRAMES = 10

        /**
         * Ten interlaced 64x64 H.264 frames at 25 fps, the top field first, each field a moment of its
         * own. Made by the ffmpeg command line:
         *
         * ```
         * ffmpeg -f lavfi -i testsrc2=size=64x64:rate=50:duration=0.4 \
         *   -vf tinterlace=interleave_top,fieldorder=tff -r 25 -c:v libx264 -preset slow -crf 30 -g 10 -bf 0 \
         *   -flags +ilme+ildct -x264opts tff=1 -pix_fmt yuv420p -bsf:v filter_units=remove_types=6 \
         *   -map_metadata -1 -fflags +bitexact -flags:v +bitexact -movflags +faststart interlaced.mp4
         * ```
         */
        val clip: ByteArray by lazy { decodeBase64(DATA.filterNot { it.isWhitespace() }) }

        const val DATA = """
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
936/x3vZuhJlsWF7uA==
"""
    }
}
