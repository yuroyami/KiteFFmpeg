package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(KiteFFmpegLowLevelApi::class)
class ClockOriginTest {
    @Test
    fun aTimeBeyondEveryContentStaysThere() {
        assertEquals(1_500L, 1_000L.onClockFrom(500L))
        assertEquals(Long.MAX_VALUE, Long.MAX_VALUE.onClockFrom(500L))
        assertEquals(Long.MAX_VALUE - 500L, Long.MAX_VALUE.onClockFrom(-500L))
        assertEquals(Long.MIN_VALUE + 1, Long.MIN_VALUE.onClockFrom(-500L))
        assertEquals(Long.MAX_VALUE, seekWindow(Long.MAX_VALUE, SeekDirection.Backward, null, 1_400_000L).target)
    }
}
