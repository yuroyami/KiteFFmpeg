package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A graph that a filter such as `trim` has ended. FFmpeg keeps every frame that such a graph is fed, so a thumbnail of a long film
 * read all of it and held every picture in memory.
 */
internal class EndedGraphContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private class CountingBackend(private val real: FilterBackend) : FilterBackend by real {
        var sent = 0
        override fun send(index: Int, frame: Frame?): Int = real.send(index, frame).also { sent++ }
    }

    private fun picture(index: Int) = Frame.ofVideo(ByteArray(64 * 64 * 3 / 2), 64, 64, PixelFormat.Yuv420p, index * 40_000L)

    private fun graph(description: String) = CountingBackend(
        buildVideoBackend(description, 64, 64, PixelFormat.Yuv420p, Rational(1, 1_000_000), Rational(25, 1), Rational(1, 1)),
    )

    @Test
    fun anEndedGraphSaysSoAndKeepsNothing() {
        val before = contractLiveHandleCount()
        for (description in listOf("trim=end_frame=3", "trim=end_frame=3,setpts=PTS+1,scale=32:32")) {
            val backend = graph(description)
            FilterGraph(backend).use { graph ->
                var given = 0
                repeat(3) { graph.feedInput(0, picture(it)) { given++ } }
                assertFalse(graph.hasEnded, "$description still wants a picture")
                repeat(100) { assertEquals(0, graph.feedInput(0, picture(3 + it)) { given++ }.produced) }
                assertTrue(graph.hasEnded, description)
                assertEquals(4, backend.sent, "$description: pictures that went into the graph")
                graph.flushInput(0) { given++ }
                assertEquals(3, given, description)
            }
        }
        assertEquals(before, contractLiveHandleCount(), "a frame was left open")
    }

    @Test
    fun aFlushEndsAGraph() {
        FilterGraph(graph("null")).use { graph ->
            graph.feedInput(0, picture(0)) {}
            assertFalse(graph.hasEnded)
            graph.flushInput(0) {}
            assertTrue(graph.hasEnded)
        }
    }

    @Test
    fun theFlowOfAnEndedGraphReadsNoFurther() {
        val before = contractLiveHandleCount()
        var read = 0
        val given = runBlocking {
            FilterGraph(graph("trim=end_frame=3")).process(flow { while (true) emit(picture(read++)) }).toList().onEach { it.close() }
        }
        assertEquals(3, given.size)
        assertEquals(4, read)
        assertEquals(before, contractLiveHandleCount(), "a frame was left open")
    }

    /** kotlinx.coroutines copies an exception where a flow crosses a coroutine, so the end must not be told by an exception of ours. */
    @Test
    fun theFlowOfAnEndedGraphEndsAlsoAcrossACoroutine() {
        val before = contractLiveHandleCount()
        var given = 0
        runBlocking {
            val collecting = launch(Dispatchers.Default) {
                // A plain flow that is cancelled drops the picture that it is about to give.
                val pictures = frameFlow { while (true) handOver(picture(0)) }.bufferFrames(4)
                FilterGraph(graph("trim=end_frame=3")).process(pictures).collect { it.close(); given++ }
                given += 100
            }
            collecting.join()
            assertFalse(collecting.isCancelled, "the end of the graph cancelled its collector")
        }
        assertEquals(103, given)
        assertEquals(before, contractLiveHandleCount(), "a frame was left open")
    }

    @Test
    fun aGraphSaysTheRateThatItsFiltersMake() {
        for ((filters, rate) in listOf("fps=10" to Rational(10, 1), "fps=30000/1001" to Rational(30_000, 1_001))) {
            val backend = buildVideoBackend(filters, 64, 64, PixelFormat.Yuv420p, Rational(1, 1_000_000), Rational(25, 1), Rational(1, 1))
            FilterGraph(backend).use { assertEquals(rate, it.outputFrameRate, filters) }
        }
    }

    /** Bytes of a file, counting what was read. */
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

    private object Discard : MediaByteSink {
        override val seekable: Boolean = false
        override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
        override fun seek(position: Long) = error("this sink cannot seek")
        override fun flush() = Unit
        override fun close() = Unit
    }

    /** The read of a transcode ends where the filters of all its streams end, and goes on while one of them still gives something. */
    @Test
    fun aTranscodeStopsReadingWhenItsFiltersHaveEnded() {
        val film = path("mkv")
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=size=64x64:rate=25:duration=60", "-f", "lavfi", "-i", "sine=duration=60",
                "-c:v", "mpeg4", "-c:a", "aac",
            ),
            film,
        )
        val bytes = readContractBytes(film)
        fun transcode(videoFilter: String?, audioFilter: String?, sound: Boolean): Pair<Long, Long> {
            val inputs = mutableListOf<CountingBytes>()
            var pictures = 0L
            runBlocking {
                Transcoder.transcode(
                    input = { CountingBytes(bytes).also(inputs::add) }, output = Discard, format = "matroska",
                    spec = TranscodeFixtures.videoSpec(Rational(25, 1)), audioSpec = if (sound) AudioEncoderSpec(CodecId.Aac) else null,
                    videoFilter = videoFilter, audioFilter = audioFilter,
                ) { pictures = it.framesEncoded }
            }
            return inputs.sumOf { it.read } to pictures
        }
        for ((read, pictures) in listOf(transcode("trim=0:2,setpts=PTS-STARTPTS", null, sound = false), transcode("trim=0:2", "atrim=0:2", sound = true))) {
            assertEquals(50, pictures)
            assertTrue(read < bytes.size / 4, "two seconds of a 60 s film read $read of ${bytes.size} bytes")
        }
        val (read, pictures) = transcode("trim=0:2", null, sound = true)
        assertEquals(50, pictures)
        assertTrue(read >= bytes.size * 9 / 10, "the sound goes on, and the read gave $read of ${bytes.size} bytes")
    }
}
