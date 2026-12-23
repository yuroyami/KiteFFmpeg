package io.github.yuroyami.kiteffmpeg

import java.io.File

// A thread can end between the listing and the read.
internal actual fun runningThreadNames(): List<String>? = File("/proc/self/task").listFiles()
    ?.mapNotNull { task -> runCatching { File(task, "comm").readText().trim() }.getOrNull() }
