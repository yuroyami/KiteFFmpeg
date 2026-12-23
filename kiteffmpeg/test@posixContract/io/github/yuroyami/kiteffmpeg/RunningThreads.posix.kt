@file:OptIn(ExperimentalForeignApi::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.toKString
import platform.posix.closedir
import platform.posix.fclose
import platform.posix.fgets
import platform.posix.fopen
import platform.posix.opendir
import platform.posix.readdir

private const val TASKS = "/proc/self/task"

/** Linux names them under /proc, and macOS has no such folder. */
internal actual fun runningThreadNames(): List<String>? {
    val folder = opendir(TASKS) ?: return null
    try {
        return generateSequence { readdir(folder)?.pointed?.d_name?.toKString() }
            .filterNot { it.startsWith(".") }
            .mapNotNull(::nameOfThread)
            .toList()
    } finally {
        closedir(folder)
    }
}

/** The name of thread [id], or null when it ended after the listing. */
private fun nameOfThread(id: String): String? = memScoped {
    val file = fopen("$TASKS/$id/comm", "r") ?: return null
    try {
        val line = allocArray<ByteVar>(64)
        fgets(line, 64, file)?.toKString()?.trim()
    } finally {
        fclose(file)
    }
}
