package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * Opens a source from a coroutine: runs [open] on [dispatcher], stops it when the caller is
 * cancelled, and closes a source that arrives after the cancel (#390).
 *
 * [MediaSource.open] blocks, so `withContext(Dispatchers.IO) { MediaSource.open(url) }` keeps a
 * cancelled coroutine waiting until the server answers, and it loses a source that arrives in the
 * moment of the cancel, with its connection. This function does neither:
 *
 * ```kotlin
 * val source = MediaSource.openIn { interrupt -> MediaSource.open(url, options, interrupt) }
 * ```
 *
 * [open] gets an [OpenInterrupt] and has to pass it to the [MediaSource.open] it calls, whichever
 * overload that is. Without it, the coroutine still waits for the open to end. The returned source is
 * the caller's to close. A cancel after this function returned does not reach it.
 *
 * @param dispatcher where [open] runs. Null runs it on `Dispatchers.IO`, the pool for blocking work.
 *   The web has no such pool, and the open blocks its one thread there on every dispatcher.
 * @throws FFmpegException when the open fails, the same way [MediaSource.open] does
 */
@Throws(FFmpegException::class, CancellationException::class)
public suspend fun MediaSource.Companion.openIn(
    dispatcher: CoroutineDispatcher? = null,
    open: (OpenInterrupt) -> MediaSource,
): MediaSource = withContext(dispatcher ?: blockingDispatcher) { open(OpenInterrupt()) }

/**
 * [probe] from a coroutine, as [openIn] opens: it runs [probe] on [dispatcher] and stops it when the
 * caller is cancelled (#390).
 *
 * ```kotlin
 * val facts = MediaSource.probeIn { interrupt -> MediaSource.probe(path, interrupt = interrupt) }
 * ```
 *
 * [probe] has to pass the [OpenInterrupt] it gets on to the probe it calls.
 *
 * @param dispatcher where [probe] runs. Null runs it on `Dispatchers.IO`, as for [openIn].
 * @throws FFmpegException when the probe fails
 */
@Throws(FFmpegException::class, CancellationException::class)
public suspend fun MediaSource.Companion.probeIn(
    dispatcher: CoroutineDispatcher? = null,
    probe: (OpenInterrupt) -> MediaProbe,
): MediaProbe = withContext(dispatcher ?: blockingDispatcher) { probe(OpenInterrupt()) }

/** Where a blocking call runs when its caller names no dispatcher. */
internal expect val blockingDispatcher: CoroutineDispatcher
