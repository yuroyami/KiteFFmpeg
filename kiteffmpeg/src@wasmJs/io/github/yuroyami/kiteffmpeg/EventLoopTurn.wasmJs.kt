@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlin.time.TimeSource.Monotonic.ValueTimeMark

/** How long a decode keeps the thread before it lets the event loop turn. */
private val LONGEST_TURN = 50.milliseconds

/*
 * A message rather than a timer: a browser slows the timers of a hidden page down to one a second,
 * and a decode that waited for one would do 50 ms of work in each second. A yield() is not enough,
 * because the browser dispatchers run a batch of tasks before they go back to the event loop.
 */
internal actual suspend fun letEventsRun(busySince: ValueTimeMark): ValueTimeMark {
    if (!eventsWait(busySince)) return busySince
    suspendCancellableCoroutine { continuation -> afterOneTurn { continuation.resume(Unit) } }
    return TimeSource.Monotonic.markNow()
}

internal actual fun eventsWait(busySince: ValueTimeMark): Boolean = busySince.elapsedNow() >= LONGEST_TURN

/** Calls [then] from a task of its own. The port is closed after it, because an open one keeps Node alive. */
@JsFun(
    """(then) => {
        const channel = new MessageChannel();
        channel.port1.onmessage = () => { channel.port1.close(); then(); };
        channel.port2.postMessage(0);
    }""",
)
private external fun afterOneTurn(then: () -> Unit)
