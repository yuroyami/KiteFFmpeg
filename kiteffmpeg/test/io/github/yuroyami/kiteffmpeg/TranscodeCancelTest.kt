package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * A cancel interrupts the FFmpeg call that the work waits in, and FFmpeg then answers an error.
 * The caller asked for the cancel, so it must see a cancel and not that error.
 */
class TranscodeCancelTest {

    /** Stands in for an FFmpeg call that a coroutine cancel cannot reach: only the interrupt ends it. */
    private suspend fun waitInFFmpeg(interrupt: OpenInterrupt, started: CompletableDeferred<Unit>): Nothing {
        started.complete(Unit)
        withContext(NonCancellable) { while (!interrupt.isInterrupted) delay(1) }
        throw FFmpegException(FFmpegError.Internal("Immediate exit requested"))
    }

    private fun aCancelEndsAsACancel(onProgress: ((Long) -> Unit)?) = runTest {
        val interrupt = OpenInterrupt()
        val started = CompletableDeferred<Unit>()
        // Red without the fix: the FFmpeg error fails this job, and runTest rethrows it.
        val transcode = launch(Dispatchers.Default) {
            runTranscode(Dispatchers.Default, onProgress, interrupt) { waitInFFmpeg(interrupt, started) }
        }
        started.await()
        transcode.cancel()
        transcode.join()
        assertTrue(transcode.isCancelled, "the cancelled transcode did not end as a cancel")
        assertTrue(interrupt.isInterrupted, "the cancel did not raise the interrupt")
    }

    @Test
    fun aCancelDuringAWaitInFFmpegEndsAsACancel() = aCancelEndsAsACancel(onProgress = null)

    @Test
    fun aCancelDuringAWaitInFFmpegEndsAsACancelWithProgressReports() = aCancelEndsAsACancel(onProgress = {})

    /** Runs each block inside the call that resumes it, but as a dispatch, which keeps an error that comes after a cancel. */
    private object InPlace : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable): Unit = block.run()
    }

    /**
     * A cancel reaches the interrupt before it reaches the work. With [InPlace] the interrupt is
     * raised inside [kotlinx.coroutines.Job.cancel], so a target that stays there keeps the work
     * without its own cancel until its FFmpeg error is out.
     */
    private fun anErrorThatOvertakesTheCancelEndsAsACancel(onProgress: ((Long) -> Unit)?) = runTest {
        val interrupt = OpenInterrupt()
        val started = CompletableDeferred<Unit>()
        val raised = CompletableDeferred<Unit>()
        interrupt.bind(OpenInterrupt.Target(raise = {
            raised.complete(Unit)
            val since = TimeSource.Monotonic.markNow()
            while (since.elapsedNow() < 200.milliseconds) Unit
        }))
        val transcode = launch(InPlace) {
            runTranscode(Dispatchers.Default, onProgress, interrupt) {
                started.complete(Unit)
                withContext(NonCancellable) { raised.await() }
                throw FFmpegException(FFmpegError.Internal("Immediate exit requested"))
            }
        }
        started.await()
        transcode.cancel()
        transcode.join()
        assertTrue(transcode.isCancelled, "the cancelled transcode did not end as a cancel")
    }

    @Test
    fun anErrorThatOvertakesTheCancelEndsAsACancel() = anErrorThatOvertakesTheCancelEndsAsACancel(onProgress = null)

    @Test
    fun anErrorThatOvertakesTheCancelEndsAsACancelWithProgressReports() = anErrorThatOvertakesTheCancelEndsAsACancel(onProgress = {})

    /** An exception of the progress callback stops the work as a cancel does, so it interrupts FFmpeg too. */
    @Test
    fun anExceptionOfTheProgressCallbackInterruptsFFmpeg() = runTest {
        val interrupt = OpenInterrupt()
        val limit = IllegalStateException("enough frames")
        val seen = assertFailsWith<IllegalStateException> {
            withContext(Dispatchers.Default) {
                runTranscode<Long>(Dispatchers.Default, onProgress = { throw limit }, interrupt) { publish ->
                    publish!!(1L)
                    val since = TimeSource.Monotonic.markNow()
                    withContext(NonCancellable) {
                        while (!interrupt.isInterrupted && since.elapsedNow() < 5_000.milliseconds) delay(1)
                    }
                    check(interrupt.isInterrupted) { "FFmpeg was not interrupted" }
                    throw FFmpegException(FFmpegError.Internal("Immediate exit requested"))
                }
            }
        }
        assertTrue(seen.message == limit.message, "the caller got $seen")
        assertTrue(interrupt.isInterrupted, "the exception did not raise the interrupt")
    }

    @Test
    fun aFailureWithoutACancelStaysAFailure() = runTest {
        val failure = assertFailsWith<FFmpegException> {
            runTranscode<Long>(Dispatchers.Default, onProgress = {}, OpenInterrupt()) {
                throw FFmpegException(FFmpegError.Internal("the input is broken"))
            }
        }
        assertTrue("the input is broken" in failure.message.orEmpty(), "the failure lost its message: ${failure.message}")
    }
}
