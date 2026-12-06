package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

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
