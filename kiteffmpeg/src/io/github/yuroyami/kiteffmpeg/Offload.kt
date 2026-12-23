package io.github.yuroyami.kiteffmpeg

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/**
 * Runs the blocking [work] of a call on [source] on [dispatcher], or on [blockingDispatcher], so that
 * the thread of the caller stays free (#498).
 *
 * A cancel cuts a read that waits, where the source can read again after that. Another source would be
 * stopped for good, so there the cancel waits until the read returns. What [work] made for a caller that
 * was cancelled before it could take it goes to [discard].
 */
internal suspend fun <T> offload(
    dispatcher: CoroutineDispatcher?,
    source: MediaSource,
    discard: (T) -> Unit = {},
    work: suspend () -> T,
): T {
    val context = dispatcher ?: blockingDispatcher
    val finished = atomic(false)
    var made: Result<T>? = null
    try {
        return coroutineScope {
            val call = this
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (!finished.value && source.recoversFromCancel) source.cancelRead()
                }
            }
            try {
                withContext(context) {
                    call.cancelWins {
                        work().also {
                            made = Result.success(it)
                            finished.value = true
                        }
                    }
                }
            } finally {
                finished.value = true
                watcher.cancel()
            }
        }
    } catch (failure: Throwable) {
        made?.onSuccess(discard)
        throw failure
    }
}

/** Runs [block], which has nothing to wait for, outside of any coroutine. */
internal fun <T> withoutSuspending(block: suspend () -> T): T {
    var outcome: Result<T>? = null
    block.startCoroutine(Continuation(EmptyCoroutineContext) { outcome = it })
    return checkNotNull(outcome) { "the block suspended" }.getOrThrow()
}
