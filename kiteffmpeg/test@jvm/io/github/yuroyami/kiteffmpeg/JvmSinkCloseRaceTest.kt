package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Two closes at once, and work arriving while a close runs.
 *
 * The JVM sink flushes its encoders OUTSIDE the mux lock, which used to leave a window where the
 * sink looked open: a second close could start its own trailer under the first one's flush, and an
 * add could append an encoder the close's snapshot had already passed, leaking it. The `closing`
 * state is what shut the window; these tests drive the window directly.
 */
class JvmSinkCloseRaceTest {

    private val files = mutableListOf<File>()

    private fun tmp(name: String): File =
        File.createTempFile("kiteffmpeg-close-race-$name", ".mkv").also { files += it }

    @AfterTest
    fun cleanup() {
        files.forEach { it.delete() }
        files.clear()
    }

    private fun yuv(w: Int, h: Int, i: Int): ByteArray {
        val y = ByteArray(w * h) { ((it + i * 3) % 200).toByte() }
        val u = ByteArray(w * h / 4) { 100.toByte() }
        val v = ByteArray(w * h / 4) { (140 + i % 40).toByte() }
        return y + u + v
    }

    private fun sinkWithFrames(file: File): MediaSink {
        val sink = MediaSink.open(file.absolutePath)
        val enc = sink.addVideoEncoder(SPEC)
        runBlocking { enc.drive(frames()) }
        return sink
    }

    private fun frames() = (0 until 50).asFlow().map { i ->
        Frame.ofVideo(yuv(64, 64, i), 64, 64, PixelFormat.Yuv420p, i * 40_000L)
    }

    @Test
    fun `two simultaneous closes write exactly one container`() {
        repeat(50) { round ->
            val file = tmp("double-$round")
            val sink = sinkWithFrames(file)
            val start = CountDownLatch(1)
            val failures = mutableListOf<Throwable>()
            val closers = (0 until 2).map {
                thread {
                    start.await()
                    try {
                        sink.close()
                    } catch (failure: Throwable) {
                        synchronized(failures) { failures += failure }
                    }
                }
            }
            start.countDown()
            closers.forEach { it.join() }
            assertEquals(emptyList(), failures, "round $round: a losing close must return, not throw")
            // One trailer, one valid container: the file must open and carry the stream.
            MediaSource.open(file.absolutePath).use { source ->
                assertEquals(1, source.streams.size, "round $round produced a broken container")
            }
        }
    }

    /** The close flushes each encoder under that encoder's lock, so a test that holds it holds the close there. */
    @Test
    fun `adding an encoder after a close began is refused, never leaked`() {
        val file = tmp("add-during-close")
        val sink = MediaSink.open(file.absolutePath)
        val encoder = sink.addVideoEncoder(SPEC)
        runBlocking { encoder.drive(frames()) }
        val failure = AtomicReference<Throwable>()
        val closer = synchronized(encoder.core.lock) {
            thread {
                try {
                    sink.close()
                } catch (thrown: Throwable) {
                    failure.set(thrown)
                }
            }.also { closer ->
                val limit = System.nanoTime() + 10_000_000_000
                while (closer.state != Thread.State.BLOCKED && closer.state != Thread.State.WAITING) {
                    check(closer.isAlive && System.nanoTime() < limit) { "the close did not stop inside its flush: ${closer.state}" }
                    Thread.sleep(5)
                }
                val refusal = assertFailsWith<IllegalStateException>("an add during the close") { sink.addVideoEncoder(SPEC) }
                assertEquals("MediaSink is closed", refusal.message, "the close is the reason, not the written header")
                assertTrue(closer.isAlive, "the close ended before the add")
            }
        }
        closer.join()
        assertNull(failure.get(), "the close failed")
        MediaSource.open(file.absolutePath).use { assertEquals(1, it.streams.size, "the refused encoder left a stream") }
        assertFailsWith<IllegalStateException>("an add after the close") { sink.addVideoEncoder(SPEC) }
    }

    private companion object {
        val SPEC = VideoEncoderSpec(
            codec = CodecId("mpeg4"),
            width = 64, height = 64,
            frameRate = Rational(25, 1),
            bitrateBps = 400_000,
        )
    }
}
