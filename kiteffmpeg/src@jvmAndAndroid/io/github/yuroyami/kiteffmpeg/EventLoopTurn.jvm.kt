package io.github.yuroyami.kiteffmpeg

import kotlin.time.TimeSource.Monotonic.ValueTimeMark

internal actual suspend fun letEventsRun(busySince: ValueTimeMark): ValueTimeMark = busySince

internal actual fun eventsWait(busySince: ValueTimeMark): Boolean = false
