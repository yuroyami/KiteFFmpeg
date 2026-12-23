package io.github.yuroyami.kiteffmpeg

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** An open and a probe that end with the coroutine that asked for them (#390, #452). */
class OpenInContractTest : ContractFiles() {

    private fun mediaPath(): String = contractMedia(ContractMedia.bytes, ContractMedia.sha256)

    @Test
    fun anOpenAnswersItsSourceAndTheSourceLivesOn() = runBlocking {
        val request = CompletableDeferred<OpenInterrupt>()
        val job = async(Dispatchers.Default) {
            MediaSource.openIn { interrupt ->
                request.complete(interrupt)
                MediaSource.open(mediaPath(), emptyMap(), interrupt)
            }
        }
        job.await().use { source ->
            assertFalse(request.await().isInterrupted, "an open that worked raises nothing")
            assertEquals(ReadState.Ready, source.readState)
            assertEquals(2, source.streams.size)
        }
    }

    @Test
    fun aFailedOpenThrowsItsOwnError() = runBlocking {
        val failure = assertFailsWith<FFmpegException> { MediaSource.openIn { MediaSource.open("/nonexistent/kiteffmpeg.mkv", emptyMap(), it) } }
        assertIs<FFmpegError.FileNotFound>(failure.error)
        val refusal = IllegalStateException("the caller's own")
        assertSame(refusal, assertFailsWith<IllegalStateException> { MediaSource.openIn { throw refusal } }.let { it.cause ?: it })
        Unit
    }

    /** The server accepts the connection and never answers. */
    @Test
    fun aCancelEndsAnOpenAndAProbeOfAServerThatNeverAnswers() {
        for (probes in listOf(false, true)) {
            val listener = listenOnLoopback() ?: return println("open in degraded: cannot listen on the loopback")
            listener.use {
                val url = "http://127.0.0.1:${listener.port}/stall.mkv"
                runBlocking {
                    val job = launch(Dispatchers.Default) {
                        if (probes) {
                            MediaSource.probeIn { MediaSource.probe(url, interrupt = it) }
                        } else {
                            MediaSource.openIn { MediaSource.open(url, emptyMap(), it) }.close()
                        }
                    }
                    delay(200)
                    assertTrue(job.isActive, "the open ended before the cancel")
                    val start = TimeSource.Monotonic.markNow()
                    job.cancelAndJoin()
                    assertTrue(start.elapsedNow() < 5.seconds, "the cancel returned after ${start.elapsedNow()}")
                }
            }
        }
    }

    /** The cancel comes while the finished open is still on its way back to the caller. */
    @Test
    fun aSourceThatArrivesAfterTheCancelIsClosedOnce() {
        val closes = atomic(0)
        val io = BytesSource(ContractMedia.bytes) { closes.incrementAndGet() }
        val opened = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        runBlocking {
            val job = launch(Dispatchers.Default) {
                MediaSource.openIn {
                    // Without the interrupt, so that the open works although the caller is gone.
                    val source = MediaSource.open(io)
                    opened.complete(Unit)
                    runBlocking { cancelled.await() }
                    source
                }
            }
            opened.await()
            job.cancel()
            cancelled.complete(Unit)
            job.join()
        }
        assertEquals(1, closes.value, "the late source must be closed, once")
    }

    @Test
    fun anInterruptedProbeOfASilentServerFailsTyped() {
        val listener = listenOnLoopback() ?: return println("probe interrupt degraded: cannot listen on the loopback")
        listener.use {
            val request = OpenInterrupt()
            runBlocking {
                launch(Dispatchers.Default) {
                    delay(200)
                    request.interrupt()
                }
                val start = TimeSource.Monotonic.markNow()
                val failure = assertFailsWith<FFmpegException> {
                    MediaSource.probe("http://127.0.0.1:${listener.port}/stall.mkv", interrupt = request)
                }
                assertIs<FFmpegError.Interrupted>(failure.error)
                assertTrue(start.elapsedNow() < 5.seconds, "the probe returned after ${start.elapsedNow()}")
            }
        }
    }

    private class BytesSource(private val bytes: ByteArray, private val onClose: () -> Unit) : MediaByteSource {
        private var position = 0
        override val size: Long get() = bytes.size.toLong()
        override val seekable: Boolean = true

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return -1
            val count = minOf(length, bytes.size - position)
            bytes.copyInto(into, offset, position, position + count)
            position += count
            return count
        }

        override fun seek(position: Long) {
            this.position = position.toInt()
        }

        override fun close() = onClose()
    }
}
