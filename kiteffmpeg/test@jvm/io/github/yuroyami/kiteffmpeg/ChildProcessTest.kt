package io.github.yuroyami.kiteffmpeg

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The time limit of [runWithin] works on a child that prints and then hangs (#325). */
class ChildProcessTest {
    private fun child(mode: String) = ProcessBuilder(
        ProcessHandle.current().info().command().orElseThrow(), "-cp", System.getProperty("java.class.path"), HangingMain::class.java.name, mode,
    )

    @Test
    fun aChildThatHangsFailsAtTheLimitWithWhatItPrinted() {
        val started = TimeSource.Monotonic.markNow()
        val failure = assertFailsWith<AssertionError> { child("hang").runWithin(5, "the hanging child") }
        assertTrue(started.elapsedNow() < 30.seconds, "the limit of 5 s came after ${started.elapsedNow()}")
        assertTrue("the hanging child did not finish" in failure.message.orEmpty() && "still here" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun aChildThatEndsGivesItsOutputAndItsExitCode() {
        val result = child("end").runWithin(60, "the child")
        assertEquals(3, result.exitCode)
        assertTrue("still here" in result.output, result.output)
    }

    /** Its warnings filled one pipe while the test read the other, and a run on Windows stood still until its time was up. */
    @Test
    fun anOracleWithManyWarningsEnds() {
        val answer = CompletableFuture.supplyAsync { runMediaOracle("ffmpeg", listOf("-v", "info", "-f", "lavfi", "-i", "testsrc=d=60:s=64x48", "-vf", "showinfo", "-f", "null", "-")) }
        answer.get(60, TimeUnit.SECONDS)
    }
}

internal object HangingMain {
    @JvmStatic
    fun main(args: Array<String>) {
        println("still here")
        if (args.single() == "hang") Thread.sleep(60_000)
        kotlin.system.exitProcess(3)
    }
}
