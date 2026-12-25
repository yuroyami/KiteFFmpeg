package io.github.yuroyami.kiteffmpeg.java

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.function.Consumer

/** How far a [MediaTask] is. */
public class MediaProgress internal constructor(
    /** How much of the work is done, from 0.0 to 1.0, or null when nothing states the length of the input. */
    public val fraction: Double?,
    /** Where the output ends so far, in microseconds. */
    public val outputMicros: Long,
) {
    override fun toString(): String = "MediaProgress(fraction=$fraction, outputMicros=$outputMicros)"
}

/**
 * One piece of work on media files, with its settings. Every method that sets one returns the task itself, so the calls
 * can follow each other. [run] does the work on the thread of the caller, and [start] on threads of the library.
 *
 * A failure is an `FFmpegException`, whose `getError()` says what went wrong. It can leave an output that is not finished,
 * and only a cancel removes that. Set everything before the first [run] or
 * [start], and set nothing afterwards. A task over files can run again, and then writes its output anew.
 *
 * @param T what the work gives, or `Void` when it only writes a file
 * @param S the task itself
 */
public abstract class MediaTask<T, S : MediaTask<T, S>> internal constructor() {
    private var listener: Consumer<MediaProgress>? = null

    /**
     * Calls [listener] while the work runs, on a thread of the library. An exception from it stops the work. A thumbnail and
     * a change of tags are too short to report anything.
     */
    @Suppress("UNCHECKED_CAST")
    public fun onProgress(listener: Consumer<MediaProgress>): S {
        this.listener = listener
        return this as S
    }

    /** What the work needs is checked here and read once, before the first step. */
    internal abstract fun prepare(): suspend ((Double?, Long) -> Unit) -> T

    private fun work(): suspend () -> T {
        val prepared = prepare()
        val told = listener
        return { prepared { fraction, micros -> told?.accept(MediaProgress(fraction, micros)) } }
    }

    /**
     * Does the work and returns when it is done. An interrupt of this thread stops it: the call then throws a
     * [CancellationException], and the thread stays interrupted.
     *
     * @throws io.github.yuroyami.kiteffmpeg.FFmpegException when the work fails
     */
    public fun run(): T = work().let { work ->
        try {
            runBlocking { work() }
        } catch (interrupt: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException("the thread was interrupted").apply { initCause(interrupt) }
        }
    }

    /**
     * Starts the work and returns at once. A failure completes the future with an `FFmpegException`. A cancel of the future
     * stops the work at its next step, and so does a time limit such as `orTimeout`. The work then removes the file that it
     * did not finish. Another task for the same file waits until that is done.
     */
    public fun start(): CompletableFuture<T> {
        val work = work()
        val future = CompletableFuture<T>()
        val job = SCOPE.launch {
            try {
                future.complete(work())
            } catch (failure: Throwable) {
                future.completeExceptionally(failure)
            }
        }
        // Whatever ends the future ends the work: a cancel, a time limit, or the caller who completes it.
        future.whenComplete { _, _ -> job.cancel() }
        return future
    }

    /** Takes the listener of [other] over, whose settings this task has. */
    internal fun listenLike(other: MediaTask<*, *>) {
        listener = other.listener
    }

    private companion object {
        val SCOPE = CoroutineScope(Dispatchers.Default)
    }
}
