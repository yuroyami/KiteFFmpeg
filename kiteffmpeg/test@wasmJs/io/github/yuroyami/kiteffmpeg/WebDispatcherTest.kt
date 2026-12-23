package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The dispatcher of a Web Worker, which no test of this module runs in (#354). The Worker test reads through it. */
class WebDispatcherTest {

    @Test
    fun tasksRunInTheirOrderAndATimerGetsItsTurn() = runTest {
        withContext(MessageDispatcher()) {
            val seen = ArrayList<Int>()
            repeat(50) { launch { seen += it } }
            yield()
            assertEquals(List(50) { it }, seen)

            var rang = false
            launch {
                delay(5)
                rang = true
            }
            var turns = 0
            withTimeout(10_000) {
                while (!rang) {
                    yield()
                    turns++
                }
            }
            assertTrue(turns > 5, "only $turns turns in 5 ms, so something held them")
        }
    }

    @Test
    fun aPageKeepsTheDispatcherOfTheCoroutinesLibrary() {
        assertSame<Any>(Dispatchers.Default, KiteFFmpegWeb.dispatcher)
    }
}
