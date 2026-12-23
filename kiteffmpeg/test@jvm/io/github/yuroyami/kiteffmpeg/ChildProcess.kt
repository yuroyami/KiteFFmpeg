package io.github.yuroyami.kiteffmpeg

import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.fail

/** What a child process printed, and its exit code. */
internal class ChildResult(val output: String, val exitCode: Int)

/**
 * Starts this process, waits up to [seconds] and answers what it printed. A second thread reads the
 * output, so a child that hangs with its output open, or fills the pipe, still meets the time limit.
 * [name] says in the failure which child it was.
 */
internal fun ProcessBuilder.runWithin(seconds: Long, name: String): ChildResult {
    val process = redirectErrorStream(true).start()
    val text = StringBuffer()
    val reader = thread(isDaemon = true) {
        runCatching {
            process.inputStream.bufferedReader().use { stream -> stream.forEachLine { text.append(it).append('\n') } }
        }
    }
    if (!process.waitFor(seconds, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        reader.join(1_000)
        fail("$name did not finish within $seconds s:\n$text")
    }
    reader.join(10_000)
    return ChildResult(text.toString(), process.exitValue())
}
