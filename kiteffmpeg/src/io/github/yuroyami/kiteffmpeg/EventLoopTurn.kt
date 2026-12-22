package io.github.yuroyami.kiteffmpeg

import kotlin.time.TimeSource.Monotonic.ValueTimeMark

/**
 * Called between two steps of a long decode, with the moment the thread was last free. On the web,
 * after about 50 ms of work, it waits for one turn of the event loop, so that the page can paint,
 * answer a click, and fire the timer of a `withTimeout` (#339). Answers the moment to pass to the
 * next call. The other targets answer [busySince]: they decode on a thread of the caller's choice.
 */
internal expect suspend fun letEventsRun(busySince: ValueTimeMark): ValueTimeMark

/** True when [letEventsRun] with [busySince] would wait for a turn of the event loop. */
internal expect fun eventsWait(busySince: ValueTimeMark): Boolean
