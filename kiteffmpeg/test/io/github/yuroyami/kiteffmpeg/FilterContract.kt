package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * What a [FilterGraph] does with frames in memory, on every backend: a callback's frame is on loan,
 * an early end of the flow leaves the frames it gave usable, and a spent graph says so. The web runs
 * it too (#349), so it asks for no encoder and only for filters that the web module carries. The
 * cases with `amix`, `overlay` and other filters are in the suites of the codec contract.
 */
abstract class FilterContract : BackendContract() {

    private companion object {
        const val SAMPLE_RATE = 48_000
        val MICROS = Rational(1, 1_000_000)
    }

    /** s16 mono samples all holding [value], so one frame's bytes cannot be mistaken for another's. */
    private fun samples(count: Int, value: Int) = ByteArray(count * 2).also { bytes ->
        for (s in 0 until count) {
            bytes[s * 2] = (value and 0xFF).toByte()
            bytes[s * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
    }

    @Test
    fun aVideoFrameDeclaresTheColourItIsBuiltWithAndNoGuess() = contract {
        val pixels = ByteArray(64 * 48 * 3 / 2) { 90 }
        val camera = ColorInfo(matrix = ColorMatrix.Smpte170m, matrixSpecified = true, fullRange = true, rangeSpecified = true)
        Frame.ofVideo(pixels, 64, 48, PixelFormat.Yuv420p, camera, Rational(4, 3), ptsMicros = 40L).use { frame ->
            val color = frame.info.color
            assertTrue(color.matrixSpecified && color.rangeSpecified && color.fullRange, "the frame declares $color")
            assertTrue(!color.primariesSpecified && !color.transferSpecified, "the frame declares $color")
            assertEquals(ColorMatrix.Smpte170m, color.matrix)
            assertEquals(Rational(4, 3), frame.info.sampleAspectRatio)
            assertEquals(40L, frame.info.pts)
        }
        val guessed = ColorInfo(ColorMatrix.Bt2020Ncl, ColorPrimaries.Bt2020, ColorTransfer.SmpteSt2084, fullRange = true)
        Frame.ofVideo(pixels, 64, 48, PixelFormat.Yuv420p, guessed).use { frame ->
            assertEquals(ColorInfo.guessFor(64, 48), frame.info.color)
        }
    }

    @Test
    fun aGraphSaysHowManyPicturesItGives() = contract {
        fun rateOf(description: String) = FilterGraph.buildVideo(description, 64, 48, PixelFormat.Yuv420p, MICROS, Rational(25, 1)).use { it.outputFrameRate }
        assertEquals(Rational(25, 1), rateOf("scale=32:24"))
        passthrough().use { assertEquals(null, it.outputFrameRate) }
    }

    private fun frame(bytes: ByteArray, ptsMicros: Long) = Frame.ofAudio(
        bytes = bytes,
        sampleCount = bytes.size / 2,
        sampleRate = SAMPLE_RATE,
        channels = 1,
        sampleFormat = SampleFormat.S16,
        ptsMicros = ptsMicros,
    )

    /** Empty description means `anull`, so samples come back out exactly as they went in. */
    private fun passthrough() = FilterGraph.buildAudio(
        description = "",
        sampleRate = SAMPLE_RATE,
        sampleFormat = SampleFormat.S16,
        channels = 1,
        timeBase = MICROS,
    )

    /** The frames count in microseconds, and the graph in samples. */
    @Test
    fun aFrameOnAnotherClockKeepsItsTime() = contract {
        FilterGraph.buildAudio("anull", SAMPLE_RATE, SampleFormat.S16, 1, Rational(1, SAMPLE_RATE)).use { graph ->
            val seen = mutableListOf<Long>()
            for (index in 0L until 3L) {
                frame(samples(480, 7), ptsMicros = index * 10_000 + 1_000_000).use { given ->
                    graph.feedInput(0, given) { out -> seen += rescaleQ(out.info.pts, out.info.timeBase, MICROS) }
                }
            }
            assertEquals(listOf(1_000_000L, 1_010_000L, 1_020_000L), seen)
        }
    }

    private fun assertRefusesAfterCallback(retained: Frame?, which: String) {
        val frame = requireNotNull(retained) { "$which never delivered a frame to its callback" }
        val refusal = assertFailsWith<IllegalStateException>(
            "$which left the wrapper open, so a callback that kept it is reading storage the graph reuses",
        ) { frame.info }
        assertTrue(
            "Frame is closed" in (refusal.message ?: ""),
            "the refusal must say the frame is closed, said: ${refusal.message}",
        )
    }

    /** Planar float silence, which is what `amix` mixes in the native suite's twin of this test. */
    private fun silence(count: Int, index: Int) = Frame.ofAudio(
        bytes = ByteArray(count * 4),
        sampleCount = count,
        sampleRate = SAMPLE_RATE,
        channels = 1,
        sampleFormat = SampleFormat.FltP,
        ptsMicros = index.toLong() * count * 1_000_000L / SAMPLE_RATE,
    )

    private fun s16Frame(samples: Int, value: Int, ptsMicros: Long) = Frame.ofAudio(
        bytes = ByteArray(samples * 2) { i -> if (i % 2 == 0) (value and 0xFF).toByte() else 0 },
        sampleCount = samples,
        sampleRate = SAMPLE_RATE,
        channels = 1,
        sampleFormat = SampleFormat.S16,
        ptsMicros = ptsMicros,
    )

    /** One frame for each of [values], made when the graph asks for it, so an early end leaves none open. */
    private fun inputOf(vararg values: Int) = flow { values.forEachIndexed { i, value -> emit(s16Frame(256, value, i * 5_333L)) } }

    @Test
    fun aFrameKeptPastAFeedCallbackRefusesEveryRead() = contract {
        val fed = listOf(samples(480, 4_000), samples(512, -9_000))
        val seen = mutableListOf<ByteArray>()
        var retained: Frame? = null

        passthrough().use { graph ->
            fed.forEachIndexed { index, bytes ->
                // A callback that takes no ownership at all: no copy(), no close(). Reading the
                // bytes inside the callback is legal, which is what makes the retention the only
                // thing under test here.
                graph.feedInput(0, frame(bytes, index * 20_000L)) { out ->
                    seen += out.copyPlanesToByteArray()
                    retained = out
                }
            }

            assertEquals(2, seen.size, "a passthrough graph emits one frame per fed frame")
            // Each output carries its OWN samples, which is the other half of the same rule: if the
            // landing frame were not released between callbacks the second output could not arrive.
            assertTrue(fed[0].contentEquals(seen[0]), "the first output is not the first frame's samples")
            assertTrue(fed[1].contentEquals(seen[1]), "the second output is not the second frame's samples")

            assertRefusesAfterCallback(retained, "feedInput")
        }
    }

    @Test
    fun theFrameFirstHandsBackIsStillOpen() = contract {
        passthrough().use { graph ->
            val input = inputOf(7, 9)
            val frame = graph.process(input).first()
            frame.use {
                // The whole point: readable. A closed frame refuses every one of these.
                assertEquals(256, it.info.sampleCount, "the frame first() returned was closed under the caller")
                assertTrue(it.info.sampleRate == SAMPLE_RATE)
            }
        }
    }

    @Test
    fun takeEndsTheFlowAndLeavesWhatItTookUsable() = contract {
        passthrough().use { graph ->
            val input = inputOf(1, 2, 3)
            val frames = graph.process(input).take(2).toList()
            assertEquals(2, frames.size)
            frames.forEach { frame ->
                frame.use { assertEquals(256, it.info.sampleCount, "take closed a frame it handed over") }
            }
        }
    }

    @Test
    fun closingTheGraphAfterAnEarlyEndIsSafe() = contract {
        // Closing twice, after an early end, is safe: close is idempotent on both sides and the
        // flow already closed the graph when it ended.
        val graph = passthrough()
        val input = inputOf(4, 5)
        val frame = graph.process(input).first()
        frame.close()
        graph.close()
        graph.close()
    }

    @Test
    fun aSingleInputGraphAlwaysAnswersReady() = contract {
        FilterGraph.buildAudio("anull", 48_000, SampleFormat.FltP, 1, MICROS).use { graph ->
            assertEquals(FeedResult.Ready(1), graph.feedInput(0, silence(1024, 0)) {})
            assertEquals(FeedResult.Ready(0), graph.flushInput(0) {})
        }
    }

    @Test
    fun aGraphThatProcessSpentSaysSoOnEveryLaterCall() = contract {
        val graph = FilterGraph.buildAudio("anull", 48_000, SampleFormat.FltP, 1, MICROS)
        try {
            val first = graph.process(flowOf(silence(1024, 0)))
            val early = assertFailsWith<IllegalStateException> { graph.process(emptyFlow()) }
            assertTrue("spent" in early.message.orEmpty(), "before the first flow runs: ${early.message}")
            first.collect { it.close() }
            val late = listOf<() -> Unit>(
                { graph.process(emptyFlow()) },
                { graph.feedInput(0, silence(1024, 1)) {} },
                { graph.flushInput(0) {} },
            )
            for (call in late) {
                val failure = assertFailsWith<IllegalStateException> { call() }
                assertTrue("spent" in failure.message.orEmpty(), "after the first flow ran: ${failure.message}")
            }
        } finally {
            graph.close()
        }
    }

    @Test
    fun aSecondCollectionOfTheProcessFlowFailsAndLeavesTheFirstRunning() = contract {
        coroutineScope {
            val graph = FilterGraph.buildAudio("anull", 48_000, SampleFormat.FltP, 1, MICROS)
            try {
                val gate = CompletableDeferred<Unit>()
                val firstOut = CompletableDeferred<Unit>()
                var upstreamCollections = 0
                val processed = graph.process(
                    flow {
                        upstreamCollections++
                        emit(silence(1024, 0))
                        gate.await()
                        emit(silence(1024, 1))
                    },
                )
                var firstOutputs = 0
                val first = async {
                    processed.collect {
                        it.close()
                        if (++firstOutputs == 1) firstOut.complete(Unit)
                    }
                }
                firstOut.await()
                // A time limit, so a second collection that drives the graph and waits on the gate
                // fails here instead of hanging the run.
                val second = assertFailsWith<IllegalStateException> {
                    withTimeout(5_000) { processed.collect { it.close() } }
                }
                assertTrue("spent" in second.message.orEmpty(), "a second collection: ${second.message}")
                assertEquals(1, upstreamCollections, "the second collection never read the input")
                gate.complete(Unit)
                first.await()
                assertTrue(firstOutputs >= 2, "the first collection received its remaining frames: $firstOutputs")
                val late = assertFailsWith<IllegalStateException> { processed.collect { it.close() } }
                assertTrue("spent" in late.message.orEmpty(), "a collection after the end: ${late.message}")
            } finally {
                graph.close()
            }
        }
    }

    @Test
    fun aCallbackMayCloseItsOwnGraphAndStillReadItsFrame() = contract {
        val graph = FilterGraph.buildAudio("anull", 48_000, SampleFormat.FltP, 1, Rational(1, 48_000))
        var samples = 0
        graph.feedInput(0, silence(1024, 0)) { frame ->
            graph.close()
            samples = frame.info.sampleCount
        }
        assertEquals(1024, samples, "the frame handed over is its own reference and outlives the graph")
    }

    /** FFmpeg reads the option first, and says for `nosuch=3` only that no option has a name near 3. */
    @Test
    fun aMissingFilterIsNamedWhateverItsOptions() = contract {
        for (text in listOf("nosuch", "nosuch=3", "aformat=sample_fmts='s16,nosuch',nosuch=3", "[in]anull[a];[a]nosuch@one=3[out]")) {
            val failure = assertFailsWith<FFmpegException>(text) { FilterGraph.buildAudio(text, 48_000, SampleFormat.FltP, 1, Rational(1, 48_000)).close() }
            assertIs<FFmpegError.FilterNotFound>(failure.error, "$text: $failure")
            assertTrue("nosuch" in failure.message.orEmpty(), "$text: $failure")
        }
        val failure = assertFailsWith<FFmpegException> { FilterGraph.buildAudio("anull=nosuch=3", 48_000, SampleFormat.FltP, 1, Rational(1, 48_000)).close() }
        assertTrue(failure.error !is FFmpegError.FilterNotFound, "$failure")
    }
}
