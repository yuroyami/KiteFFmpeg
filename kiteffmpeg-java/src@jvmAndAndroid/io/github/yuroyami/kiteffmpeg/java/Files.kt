package io.github.yuroyami.kiteffmpeg.java

import java.io.File
import java.time.Duration

/** The place of a cut in microseconds. */
internal val Duration.micros: Long get() = Math.addExact(Math.multiplyExact(seconds, 1_000_000L), (nano / 1000).toLong())

/** Removes the file at [output] when [work] is cancelled, unless it was there before and nothing was written to it. */
internal suspend fun <T> removingUnfinished(output: String, work: suspend () -> T): T {
    val file = File(output.removePrefix("file:"))
    val before = file.lastModified() to file.length()
    return try {
        work()
    } catch (cancel: kotlinx.coroutines.CancellationException) {
        if (file.isFile && file.lastModified() to file.length() != before) file.delete()
        throw cancel
    }
}
