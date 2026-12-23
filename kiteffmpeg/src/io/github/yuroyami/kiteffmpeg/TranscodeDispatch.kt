package io.github.yuroyami.kiteffmpeg

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs the blocking [work] of a transcode, a remux or an open on [dispatcher], and hands every progress
 * report [P] the work publishes to [onProgress] in the caller's own coroutine context.
 *
 * The reports travel through a conflated channel, so a busy caller gets the newest one, and the
 * last one reaches it before this returns. Cancelling the caller cancels the work, and this
 * returns only once the work has finished unwinding, so every native object it opened is closed
 * by then. An exception from [onProgress] cancels the work the same way before it is rethrown.
 *
 * A cancel also raises [interrupt], the one the work's inputs open with. A coroutine cancel
 * cannot reach an FFmpeg call that blocks, so without it a cancel waited for a stalled open or
 * read until FFmpeg gave up by itself, or for ever (#250).
 */
internal suspend fun <P> runTranscode(
    dispatcher: CoroutineDispatcher,
    onProgress: ((P) -> Unit)?,
    interrupt: OpenInterrupt? = null,
    work: suspend (publish: ((P) -> Unit)?) -> Unit,
): Unit = coroutineScope {
    val call = this
    val finished = atomic(false)
    val watcher = interrupt?.let { request ->
        launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.value) request.interrupt()
            }
        }
    }
    try {
        if (onProgress == null) {
            withContext(dispatcher) { call.cancelWins { work(null) } }
        } else {
            coroutineScope {
                val reports = Channel<P>(Channel.CONFLATED)
                val worker = launch(dispatcher) {
                    try {
                        call.cancelWins { work { report -> reports.trySend(report) } }
                    } finally {
                        reports.close()
                    }
                }
                try {
                    for (report in reports) onProgress(report)
                } catch (refusal: Throwable) {
                    // Cancelled first, so that the FFmpeg error of the interrupt ends as a cancel.
                    worker.cancel(CancellationException("onProgress stopped the work", refusal))
                    interrupt?.interrupt()
                    throw refusal
                }
            }
        }
    } finally {
        finished.value = true
        watcher?.cancel()
    }
}

/**
 * Runs [block], and turns a failure that ends it after a cancel into that cancel. The cancel
 * interrupts the FFmpeg call the work waits in, and FFmpeg then answers "Immediate exit requested".
 * Coroutines report such an error in place of the cancel, so the caller saw an [FFmpegException]
 * for a cancel it asked for.
 *
 * This scope is the whole call. A cancel reaches it first, then the watcher that interrupts FFmpeg,
 * and only then the coroutine of [block], so the error can arrive while that one is still active.
 */
internal suspend inline fun <T> CoroutineScope.cancelWins(block: () -> T): T {
    try {
        return block()
    } catch (failure: Throwable) {
        if (failure !is CancellationException && !(isActive && currentCoroutineContext().isActive)) {
            throw CancellationException("the call was cancelled", failure)
        }
        throw failure
    }
}
