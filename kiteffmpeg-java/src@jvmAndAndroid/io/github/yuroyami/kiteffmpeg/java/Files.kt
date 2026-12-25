package io.github.yuroyami.kiteffmpeg.java

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.time.Duration

/** The place of a cut in microseconds. */
internal val Duration.micros: Long get() = Math.addExact(Math.multiplyExact(seconds, 1_000_000L), (nano / 1000).toLong())

/** The outputs that a task writes now, each with the tasks that wait for it. */
private object Outputs {
    private class Entry {
        val mutex = Mutex()
        var users = 0
    }

    private val entries = HashMap<String, Entry>()

    suspend fun <T> alone(file: File, work: suspend () -> T): T {
        val key = try {
            file.canonicalPath
        } catch (_: IOException) {
            file.path
        }
        val entry = synchronized(entries) { entries.getOrPut(key, ::Entry).also { it.users++ } }
        try {
            return entry.mutex.withLock { work() }
        } finally {
            synchronized(entries) { if (--entry.users == 0) entries.remove(key) }
        }
    }
}

/**
 * Removes the file at [output] when [work] is cancelled, unless it was there before and nothing was written to it. A task
 * whose future was cancelled goes on until its next step, so a new one for the same file waits for it. Otherwise the old
 * one would remove the file of the new one.
 */
internal suspend fun <T> removingUnfinished(output: String, work: suspend () -> T): T {
    val file = File(output.removePrefix("file:"))
    return Outputs.alone(file) { removingOnCancel(file, work) }
}

private suspend fun <T> removingOnCancel(file: File, work: suspend () -> T): T {
    val before = file.lastModified() to file.length()
    return try {
        work()
    } catch (cancel: kotlinx.coroutines.CancellationException) {
        if (file.isFile && file.lastModified() to file.length() != before) file.delete()
        throw cancel
    }
}
