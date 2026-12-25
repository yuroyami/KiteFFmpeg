package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** What work outside [Transcoder] needs: a graph that waits for its reader, and an output that is none of the inputs. */
class EndlessGraphContractTest {
    private fun picture() = Frame.ofVideo(ByteArray(64 * 64 * 3 / 2), 64, 64, PixelFormat.Yuv420p, 0L)

    private fun endless() = FilterGraph.buildVideo("tpad=stop=-1:stop_mode=clone", 64, 64, PixelFormat.Yuv420p, Rational(1, 1_000_000), Rational(25, 1))

    @Test
    fun aGraphWithoutAnEndGivesOneFrameAtATimeAndStopsWithItsCoroutine(): Unit = runBlocking {
        endless().use { graph ->
            var made = 0
            val taken = Channel<Frame>(1, onUndeliveredElement = { it.close() })
            val work = launch {
                graph.feed(0, picture()) { made++; taken.send(it) }
                graph.feed(0, null) { made++; taken.send(it) }
            }
            repeat(100) { taken.receive().close() }
            assertTrue(made in 100..103, "$made")
            work.cancelAndJoin()
            taken.cancel()
        }
    }

    @Test
    fun aThrowFromTheCallbackEndsTheCall(): Unit = runBlocking {
        endless().use { graph ->
            var made = 0
            assertFailsWith<CancellationException> {
                graph.feed(0, picture()) { it.close() }
                graph.feed(0, null) { it.close(); if (++made == 5) throw CancellationException("enough") }
            }
            assertEquals(5, made)
        }
    }

    @Test
    fun anOutputThatIsAnInputIsRefused() {
        val file = contractOutputPath("mp4")
        try {
            writeContractBytes(file, byteArrayOf(1))
            val inputs = listOf(MediaInput.path("$file.other"), MediaInput.path(file))
            assertFailsWith<FFmpegException> { MediaOutput.path("file:$file").requireApartFrom(inputs) }
            MediaOutput.path("$file.new").requireApartFrom(inputs)
        } finally {
            deleteContractPath(file)
        }
    }
}
