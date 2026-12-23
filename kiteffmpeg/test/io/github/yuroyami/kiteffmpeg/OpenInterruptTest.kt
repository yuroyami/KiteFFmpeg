package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The request's own bookkeeping, without any media. */
class OpenInterruptTest {

    @Test
    fun aBoundTargetRunsOnceWhenTheRequestIsRaised() {
        val request = OpenInterrupt()
        var runs = 0
        request.bind(OpenInterrupt.Target(raise = { runs++ }))
        assertFalse(request.isInterrupted)
        request.interrupt()
        request.interrupt()
        assertTrue(request.isInterrupted)
        assertEquals(1, runs, "a second interrupt must not run the target again")
    }

    @Test
    fun aTargetBoundAfterTheRequestWasRaisedRunsAtOnce() {
        val request = OpenInterrupt().apply { interrupt() }
        var runs = 0
        request.bind(OpenInterrupt.Target(raise = { runs++ }))
        assertEquals(1, runs)
    }

    @Test
    fun anUnboundTargetDoesNotRun() {
        val request = OpenInterrupt()
        var runs = 0
        val target = OpenInterrupt.Target(raise = { runs++ })
        request.bind(target)
        request.unbind(target)
        request.interrupt()
        assertEquals(0, runs)
    }

    /** The second half is the caller's code, which may take locks and read the request itself (#380). */
    @Test
    fun aTargetsSecondHalfRunsOutsideTheLockAfterEveryFlag() {
        val request = OpenInterrupt()
        val order = mutableListOf<String>()
        fun target(name: String) = OpenInterrupt.Target(raise = { order += "raise $name" }, afterwards = {
            assertTrue(request.isInterrupted)
            order += "end $name"
        })
        val first = target("a")
        request.bind(first)
        request.bind(target("b"))
        request.interrupt()
        request.interrupt()
        assertEquals(listOf("raise a", "raise b", "end a", "end b"), order)
        request.unbind(first)
        assertEquals(1, request.boundCount)
    }
}
